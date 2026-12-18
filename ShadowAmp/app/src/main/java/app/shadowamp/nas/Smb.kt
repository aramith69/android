package app.shadowamp.nas

import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbFile
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Properties

/**
 * SMB: Windows file sharing, which nearly every NAS, Windows PC, Mac and Linux server offers.
 * Plain JVM code (no Android), so it can be tested against a real SMB server.
 * Paths start with the shared folder: "/Music/Album One/01 Song.flac".
 */
object Smb {
    data class Item(val name: String, val path: String, val isFolder: Boolean, val size: Long)

    /** A connection setup for one server and account. Blank user = guest / no password. */
    fun context(user: String, password: String): CIFSContext {
        val p = Properties()
        p["jcifs.smb.client.minVersion"] = "SMB202"
        p["jcifs.smb.client.maxVersion"] = "SMB311"
        p["jcifs.smb.client.connTimeout"] = "8000"
        p["jcifs.smb.client.responseTimeout"] = "20000"
        p["jcifs.smb.client.soTimeout"] = "35000"
        p["jcifs.smb.client.sessionTimeout"] = "35000"
        p["jcifs.resolveOrder"] = "DNS"
        p["jcifs.smb.client.dfs.disabled"] = "true"
        val base = BaseContext(PropertyConfiguration(p))
        if (user.isBlank()) return base.withAnonymousCredentials()
        // "DOMAIN\user" or "user@domain" are both accepted.
        val u = user.trim()
        val (domain, name) = when {
            u.contains('\\') -> u.substringBefore('\\') to u.substringAfter('\\')
            else -> "" to u
        }
        return base.withCredentials(NtlmPasswordAuthenticator(domain, name, password))
    }

    private fun root(host: String, port: Int): String {
        val h = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host // IPv6
        return if (port > 0 && port != 445) "smb://$h:$port/" else "smb://$h/"
    }

    /** The file or folder at [path]; folders get the trailing / that SMB needs. */
    fun file(ctx: CIFSContext, host: String, port: Int, path: String, folder: Boolean): SmbFile {
        var f = SmbFile(root(host, port), ctx)
        val segs = path.split('/').filter { it.isNotEmpty() }
        segs.forEachIndexed { i, s ->
            f = SmbFile(f, if (folder || i < segs.size - 1) "$s/" else s)
        }
        return f
    }

    /** Does anything answer on the SMB port? (No sign-in.) */
    fun probe(host: String, port: Int, timeoutMs: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, if (port > 0) port else 445), timeoutMs); true }
    } catch (e: IOException) {
        false
    }

    /** The shared folders when [path] is "/", otherwise the folders and files inside [path]. */
    fun list(ctx: CIFSContext, host: String, port: Int, path: String): List<Item> {
        val top = path.split('/').none { it.isNotEmpty() }
        val dir = file(ctx, host, port, path, true)
        val kids = try {
            dir.listFiles()
        } catch (e: IOException) {
            throw IOException(explain(e))
        }
        val base = "/" + path.split('/').filter { it.isNotEmpty() }.joinToString("/")
        return kids.mapNotNull { k ->
            val name = k.name.trimEnd('/')
            if (name.isEmpty() || name.endsWith("$") || name.startsWith(".") || name.startsWith("@") || name.startsWith("#")) return@mapNotNull null
            val folder = top || name.isNotEmpty() && runCatching { k.isDirectory }.getOrDefault(false)
            val size = if (folder) 0L else runCatching { k.length() }.getOrDefault(0L)
            Item(name, (if (base == "/") "" else base) + "/" + name, folder, size)
        }
    }

    /** Reads a file from [position]; returns the stream and the file's full length. */
    fun open(ctx: CIFSContext, host: String, port: Int, path: String, position: Long): Pair<InputStream, Long> {
        val f = file(ctx, host, port, path, false)
        try {
            val length = f.length()
            val input = f.openInputStream()
            var left = position
            while (left > 0) {
                val n = input.skip(left)
                if (n <= 0) {
                    if (input.read() < 0) break
                    left--
                } else left -= n
            }
            return input to length
        } catch (e: IOException) {
            throw IOException(explain(e))
        }
    }

    /** A plain-words reason for an SMB error. */
    fun explain(e: Exception): String {
        val m = (e.message ?: e.javaClass.simpleName)
        return when {
            m.contains("Logon failure", true) || m.contains("LOGON_FAILURE", true) ||
                m.contains("password", true) -> "The server didn't accept the user name or password."
            m.contains("Access is denied", true) || m.contains("ACCESS_DENIED", true) -> "This account isn't allowed to open that folder."
            m.contains("cannot find", true) || m.contains("NOT_FOUND", true) || m.contains("BAD_NETWORK_NAME", true) -> "That shared folder or file wasn't found."
            m.contains("timed out", true) || m.contains("timeout", true) -> "The server didn't answer (timed out)."
            m.contains("Failed to connect", true) || m.contains("refused", true) -> "Couldn't connect to the server's file sharing (port 445)."
            else -> "File sharing error: $m"
        }
    }
}
