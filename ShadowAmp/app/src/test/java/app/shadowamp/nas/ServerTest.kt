package app.shadowamp.nas

import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Checks the WebDAV and SMB code. The parsing tests always run; the live tests run in the
 * build against real WebDAV and Samba servers that the build starts (see the workflow).
 */
class ServerTest {
    // The test file the workflow writes: bytes 0..255 repeated 400 times.
    private val song = ByteArray(256 * 400) { (it % 256).toByte() }

    @Test fun splitsAddresses() {
        assertEquals(Triple("192.168.1.20", null, ""), Nas.splitAddress("192.168.1.20"))
        assertEquals(Triple("nas.local", 5006, "/music"), Nas.splitAddress("https://nas.local:5006/music/"))
        assertEquals(Triple("SERVER", null, "/Music"), Nas.splitAddress("\\\\SERVER\\Music"))
        assertEquals(Triple("cloud.me", null, "/remote.php/dav/files/me"), Nas.splitAddress("cloud.me/remote.php/dav/files/me"))
        assertEquals(Triple("host", null, "/My Music"), Nas.splitAddress("smb://host/My%20Music"))
        assertEquals(Triple("fd00::5", 445, ""), Nas.splitAddress("[fd00::5]:445"))
    }

    @Test fun picksWhatToTry() {
        assertEquals(listOf(Nas.KIND_SMB, Nas.KIND_QNAP, Nas.KIND_WEBDAV), Nas.autoOrder("192.168.1.20"))
        assertEquals(listOf(Nas.KIND_SMB, Nas.KIND_QNAP, Nas.KIND_WEBDAV), Nas.autoOrder("nas.local:8080"))
        assertEquals(listOf(Nas.KIND_SMB), Nas.autoOrder("\\\\PC\\Music"))
        assertEquals(listOf(Nas.KIND_SMB), Nas.autoOrder("smb://pc/Music"))
        assertEquals(listOf(Nas.KIND_WEBDAV), Nas.autoOrder("https://cloud.me/remote.php/dav/files/me"))
        assertEquals(listOf(Nas.KIND_WEBDAV, Nas.KIND_QNAP), Nas.autoOrder("https://nas.local:5001"))
        assertEquals(listOf(Nas.KIND_SMB, Nas.KIND_WEBDAV), Nas.autoOrder("nas.local/Music"))
    }

    @Test fun readsWebDavListing() {
        val dir = "http://nas:5005/music/".toHttpUrl()
        val xml = """<?xml version="1.0"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/music/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
              <D:response><D:href>/music/Album%20One/</D:href><D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat></D:response>
              <D:response><D:href>http://nas:5005/music/Caf%C3%A9%20%231.flac</D:href><D:propstat><D:prop><D:resourcetype/><D:getcontentlength>1234</D:getcontentlength></D:prop></D:propstat></D:response>
              <D:response><D:href>/music/.hidden</D:href><D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat></D:response>
            </D:multistatus>"""
        val items = Dav.parse(xml, dir)
        assertEquals(2, items.size)
        assertEquals(Dav.Item("Album One", "/music/Album One", true, 0L), items[0])
        assertEquals(Dav.Item("Café #1.flac", "/music/Café #1.flac", false, 1234L), items[1])
        assertEquals("http://nas:5005/music/Caf%C3%A9%20%231.flac", Dav.url(dir, "/music/Café #1.flac", false).toString())
        assertEquals("http://nas:5005/music/Album%20One/", Dav.url(dir, "/music/Album One", true).toString())
        assertEquals("http://nas:5005/", Dav.url(dir, "/", true).toString())
    }

    @Test fun liveWebDav() {
        val url = System.getenv("DAV_URL")
        assumeTrue("no test WebDAV server", !url.isNullOrEmpty())
        val auth = Credentials.basic(System.getenv("DAV_USER")!!, System.getenv("DAV_PASS")!!)
        val client = OkHttpClient.Builder().addInterceptor { c -> c.proceed(c.request().newBuilder().header("Authorization", auth).build()) }.build()
        val base = url!!.toHttpUrl()
        assertEquals(207, Dav.probe(client, base, "/music"))
        assertEquals(401, Dav.probe(OkHttpClient(), base, "/music"))
        val top = Dav.list(client, base, "/music")
        println("WebDAV /music: $top")
        assertTrue(top.any { it.name == "Album One" && it.isFolder })
        assertTrue(top.any { it.name == "Café #1" && it.isFolder })
        val files = Dav.list(client, base, "/music/Café #1")
        println("WebDAV /music/Café #1: $files")
        val f = files.single { it.name == "02 Other #2.flac" }
        assertEquals(song.size.toLong(), f.size)
        val bytes = client.newCall(Request.Builder().url(Dav.url(base, f.path, false)).header("Range", "bytes=1000-").build())
            .execute().use { it.body!!.bytes() }
        assertArrayEquals(song.copyOfRange(1000, song.size), bytes)
    }

    @Test fun liveSmb() {
        val host = System.getenv("SMB_HOST")
        assumeTrue("no test SMB server", !host.isNullOrEmpty())
        val ctx = Smb.context(System.getenv("SMB_USER")!!, System.getenv("SMB_PASS")!!)
        assertTrue(Smb.probe(host!!, 445, 3000))
        val shares = Smb.list(ctx, host, 445, "/")
        println("SMB shares: $shares")
        assertTrue(shares.any { it.name == "music" && it.isFolder && it.path == "/music" })
        val top = Smb.list(ctx, host, 445, "/music")
        println("SMB /music: $top")
        assertTrue(top.any { it.name == "Album One" && it.isFolder })
        val files = Smb.list(ctx, host, 445, "/music/Café #1")
        println("SMB /music/Café #1: $files")
        val f = files.single { it.name == "02 Other #2.flac" }
        assertEquals(song.size.toLong(), f.size)
        val (input, length) = Smb.open(ctx, host, 445, f.path, 1000L)
        assertEquals(song.size.toLong(), length)
        assertArrayEquals(song.copyOfRange(1000, song.size), input.use { it.readBytes() })
        val wrong = runCatching { Smb.list(Smb.context(System.getenv("SMB_USER")!!, "wrong password"), host, 445, "/music") }
        println("SMB wrong password: ${wrong.exceptionOrNull()?.message}")
        assertTrue(wrong.isFailure && wrong.exceptionOrNull()!!.message!!.contains("user name or password"))
    }
}
