package app.shadowamp.nas

import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory

/**
 * WebDAV: the file sharing that Synology, Nextcloud, many other NAS boxes and routers offer.
 * Plain JVM code (no Android), so it can be tested against a real WebDAV server.
 * Paths are the server's own decoded paths, like "/music/Album One".
 */
object Dav {
    data class Item(val name: String, val path: String, val isFolder: Boolean, val size: Long)

    private val BODY = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>")
        .toRequestBody("application/xml; charset=utf-8".toMediaType())

    /** The address of a folder (ending in /) or a file at [path] on the server at [base]. */
    fun url(base: HttpUrl, path: String, folder: Boolean): HttpUrl {
        val b = base.newBuilder().encodedPath("/")
        val segs = path.split('/').filter { it.isNotEmpty() }
        segs.forEach { b.addPathSegment(it) }
        if (folder && segs.isNotEmpty()) b.addPathSegment("")
        return b.build()
    }

    private fun propfind(url: HttpUrl, depth: String) = Request.Builder().url(url)
        .method("PROPFIND", BODY).header("Depth", depth).build()

    /** HTTP status of a short check on [path]: 207 means a WebDAV folder answered. */
    fun probe(client: OkHttpClient, base: HttpUrl, path: String): Int =
        client.newCall(propfind(url(base, path, true), "0")).execute().use { it.code }

    /** The folders and files directly inside [path]. */
    fun list(client: OkHttpClient, base: HttpUrl, path: String): List<Item> {
        val dir = url(base, path, true)
        val xml = client.newCall(propfind(dir, "1")).execute().use { r ->
            when (r.code) {
                207 -> r.body?.string() ?: ""
                401, 403 -> throw IOException("The server didn't accept the user name or password (HTTP ${r.code}).")
                404 -> throw IOException("That folder isn't on the server (HTTP 404).")
                405, 501 -> throw IOException("This address doesn't offer WebDAV (HTTP ${r.code}). Check the port, or turn WebDAV on in the server's settings.")
                else -> throw IOException("The server answered HTTP ${r.code} instead of listing the folder.")
            }
        }
        return parse(xml, dir)
    }

    /** Reads a WebDAV multistatus answer. Entries are made relative to [dir]'s server. */
    fun parse(xml: String, dir: HttpUrl): List<Item> {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        f.isExpandEntityReferences = false
        val doc = try {
            f.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        } catch (e: Exception) {
            throw IOException("The server's folder list couldn't be read.")
        }
        val self = clean(dir.pathSegments)
        val out = ArrayList<Item>()
        val responses = doc.getElementsByTagNameNS("DAV:", "response")
        for (i in 0 until responses.length) {
            val resp = responses.item(i) as Element
            val href = first(resp, "href")?.textContent?.trim() ?: continue
            val target = dir.resolve(href) ?: continue
            val segs = clean(target.pathSegments)
            if (segs == self) continue // the folder itself
            val name = segs.lastOrNull() ?: continue
            if (name.startsWith(".") || name.startsWith("@") || name.startsWith("#")) continue
            val isFolder = first(resp, "collection") != null
            val size = first(resp, "getcontentlength")?.textContent?.trim()?.toLongOrNull() ?: 0L
            out.add(Item(name, "/" + segs.joinToString("/"), isFolder, size))
        }
        return out
    }

    private fun clean(segs: List<String>) = segs.filter { it.isNotEmpty() }

    private fun first(e: Element, local: String): Element? =
        e.getElementsByTagNameNS("DAV:", local).let { if (it.length > 0) it.item(0) as Element else null }
}
