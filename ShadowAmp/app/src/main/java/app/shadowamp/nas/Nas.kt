@file:OptIn(UnstableApi::class)

package app.shadowamp.nas

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import app.shadowamp.FoundFile
import okhttp3.Call
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Talks to a personal server: a QNAP NAS through its File Station, any WebDAV server, or any
 * SMB (Windows file sharing) server. Sign-in details are kept encrypted on the device.
 * QNAP keeps a "remember me" token rather than the password where it can.
 */
object Nas {
    const val SCHEME = "qnap"

    data class Settings(
        val name: String,
        val host: String,
        val port: Int,
        val ssl: Boolean,
        val user: String,
        val certSha256: String,
        val remote: String,
        val remotePort: Int,
        val useRemote: Boolean,
        /** "qnap", "webdav" or "smb". */
        val kind: String = KIND_QNAP,
        /** WebDAV only: the folder the server's address points at, e.g. "/remote.php/dav/files/me". */
        val root: String = ""
    ) {
        val activeHost: String get() = when {
            useRemote && remote.isNotEmpty() -> remote
            else -> host
        }
        val activePort: Int get() = if (useRemote && remote.isNotEmpty()) remotePort else port
        val route: String get() = if (useRemote && remote.isNotEmpty()) "remote" else "lan"
    }

    data class Entry(val name: String, val path: String, val isFolder: Boolean, val size: Long)

    sealed class LoginResult {
        object Ok : LoginResult()
        object Need2sv : LoginResult()
        class Untrusted(val fingerprint: String, val sha256: String) : LoginResult()
        class Failed(val message: String) : LoginResult()
    }

    /** Not saved: means "try each kind until one connects". */
    const val KIND_AUTO = "auto"
    const val KIND_QNAP = "qnap"
    const val KIND_WEBDAV = "webdav"
    const val KIND_SMB = "smb"

    private const val PREFS = "nas"
    private val AUDIO_EXT = setOf("mp3", "flac", "ogg", "oga", "opus", "m4a", "aac", "wav", "mka")

    @Volatile private var sid: String? = null
    @Volatile private var sidAt = 0L
    @Volatile private var triedStoredSid = false
    @Volatile private var cachedClient: OkHttpClient? = null
    @Volatile private var cachedFor = ""

    // ---------- Settings ----------

    fun settings(ctx: Context): Settings? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = p.getString("host", null) ?: return null
        return Settings(
            p.getString("name", "NAS") ?: "NAS", host, p.getInt("port", 443),
            p.getBoolean("ssl", true), p.getString("user", "") ?: "", p.getString("cert", "") ?: "",
            p.getString("remote", "") ?: "", p.getInt("rport", 0), p.getBoolean("useRemote", false),
            p.getString("kind", KIND_QNAP) ?: KIND_QNAP, p.getString("root", "") ?: ""
        )
    }

    /** The highest folder the browser should go up to ("" = the server's top). */
    fun rootPath(ctx: Context): String = settings(ctx)?.takeIf { it.kind != KIND_QNAP }?.root ?: ""

    /** The default ports to try for this kind of server. */
    private fun defaultPorts(kind: String, ssl: Boolean): List<Int> = when (kind) {
        KIND_SMB -> listOf(445)
        KIND_WEBDAV -> if (ssl) listOf(443, 5006, 8443) else listOf(80, 5005, 8080)
        else -> if (ssl) listOf(443, 8081, 5001) else listOf(8080, 80)
    }

    fun isSignedIn(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return settings(ctx) != null && (p.contains("token") || p.contains("pw"))
    }

    fun signOut(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().remove("token").remove("pw").remove("sid").apply()
        invalidate()
        smbCtx = null
        cachedClient = null
    }

    fun invalidate() {
        if (sid != null) lastSid = sid
        sid = null
        sidAt = 0L
        routeCheck = true
    }

    /** Re-check which route works, keeping the session (e.g. after a network error). */
    fun recheckRoute() {
        routeCheck = true
    }

    // ---------- Phone → watch ----------

    /** The sign-in for the watch, readable (it is sent over the encrypted Wear OS link). */
    fun exportForWatch(ctx: Context): JSONObject {
        val o = JSONObject()
        val s = settings(ctx) ?: return o
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        o.put("name", s.name).put("host", s.host).put("port", s.port).put("ssl", s.ssl).put("user", s.user)
            .put("cert", s.certSha256).put("remote", s.remote).put("rport", s.remotePort)
            .put("kind", s.kind).put("root", s.root)
        p.getString("token", null)?.let { decrypt(it) }?.let { o.put("token", it) }
        p.getString("pw", null)?.let { decrypt(it) }?.let { o.put("pw", it) }
        (sid ?: p.getString("sid", null)?.let { decrypt(it) })?.let { o.put("sid", it) }
        return o
    }

    /** On the watch: store the phone's sign-in, encrypted with the watch's own key. */
    fun importFromPhone(ctx: Context, o: JSONObject) {
        if (!o.has("host")) return
        val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
            .putString("name", o.optString("name", "NAS")).putString("host", o.optString("host"))
            .putInt("port", o.optInt("port", 443)).putBoolean("ssl", o.optBoolean("ssl", true))
            .putString("user", o.optString("user")).putString("cert", o.optString("cert"))
            .putString("remote", o.optString("remote")).putInt("rport", o.optInt("rport", 0))
            .putString("kind", o.optString("kind", KIND_QNAP).ifEmpty { KIND_QNAP }).putString("root", o.optString("root"))
            .putBoolean("useRemote", false).putBoolean("wifi", false)
        o.optString("token").takeIf { it.isNotEmpty() }?.let { e.putString("token", encrypt(it)) }
        o.optString("pw").takeIf { it.isNotEmpty() }?.let { e.putString("pw", encrypt(it)) }
        o.optString("sid").takeIf { it.isNotEmpty() }?.let { e.putString("sid", encrypt(it)) }
        e.commit()
        invalidate()
        triedStoredSid = false
        needsSignIn = false
        cachedClient = null
        smbCtx = null
    }

    // ---------- Connection ----------

    private fun base(s: Settings): HttpUrl.Builder =
        HttpUrl.Builder().scheme(if (s.ssl) "https" else "http").host(s.activeHost).port(s.activePort)

    fun client(ctx: Context): OkHttpClient {
        val s = settings(ctx)
        val wifi = if (s != null && s.route == "lan" &&
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("wifi", false)) wifiNetwork(ctx) else null
        val key = "${s?.kind}|${s?.route}|${s?.activeHost}|${s?.ssl}|${s?.certSha256}|$wifi"
        cachedClient?.let { if (cachedFor == key) return it }
        val auth = if (s?.kind == KIND_WEBDAV) davAuth(ctx, s) else null
        val c = buildClient(s?.ssl == true, s?.certSha256 ?: "", s?.activeHost ?: "", wifi, auth = auth)
        cachedClient = c
        cachedFor = key
        return c
    }

    /** The phone's Wi-Fi connection itself, so the NAS on the home network can be reached around a VPN. */
    private fun wifiNetwork(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private fun reason(e: Exception): String {
        val m = e.message ?: ""
        return when {
            e is SocketTimeoutException -> "no answer (timed out)"
            e is NoRouteToHostException || m.contains("EHOSTUNREACH") || m.contains("ENETUNREACH") -> "can't reach that address from this network"
            m.contains("ECONNREFUSED") -> "port closed"
            e is ConnectException -> "couldn't connect"
            else -> m.ifEmpty { e.javaClass.simpleName }
        }
    }

    /** Lets the player use whatever the current NAS settings are, even after a new sign-in. */
    fun callFactory(ctx: Context): Call.Factory {
        val app = ctx.applicationContext
        return object : Call.Factory {
            override fun newCall(request: Request): Call = client(app).newCall(request)
        }
    }

    /** The WebDAV sign-in, sent with each request (only to this server). Null = no account. */
    private fun davAuth(ctx: Context, s: Settings): String? {
        if (s.user.isBlank()) return null
        val pw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("pw", null)?.let { decrypt(it) } ?: return null
        return Credentials.basic(s.user, pw, Charsets.UTF_8)
    }

    private fun buildClient(
        ssl: Boolean, pinSha: String, host: String, network: Network? = null, probe: Boolean = false, auth: String? = null
    ): OkHttpClient {
        val b = OkHttpClient.Builder()
        if (auth != null) b.addInterceptor { chain ->
            val r = chain.request()
            chain.proceed(if (r.header("Authorization") == null && r.url.host.equals(host, true))
                r.newBuilder().header("Authorization", auth).build() else r)
        }
            .connectTimeout(if (probe) 4 else 6, TimeUnit.SECONDS)
            .readTimeout(if (probe) 8 else 30, TimeUnit.SECONDS)
        if (probe) b.callTimeout(9, TimeUnit.SECONDS)
        if (network != null) {
            b.socketFactory(network.socketFactory)
            b.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            })
        }
        if (ssl && pinSha.isNotEmpty()) {
            // Accept a normally trusted certificate, or exactly
            // the NAS's own certificate that the person chose to trust.
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val system = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    if (chain.isNotEmpty() && sha256(chain[0].encoded) == pinSha) return
                    try {
                        system.checkServerTrusted(chain, authType)
                    } catch (e: CertificateException) {
                        throw CertificateException("The NAS certificate has changed")
                    }
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
            }
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, arrayOf(tm), SecureRandom())
            val normal = HttpsURLConnection.getDefaultHostnameVerifier()
            b.sslSocketFactory(sc.socketFactory, tm).hostnameVerifier { h, session ->
                val leaf = runCatching { session.peerCertificates.firstOrNull()?.encoded }.getOrNull()
                (leaf != null && sha256(leaf) == pinSha) || normal.verify(h, session)
            }
        }
        return b.build()
    }

    /** Reads the certificate the NAS presents, without trusting it, so the person can decide. */
    private fun fetchCert(host: String, port: Int, network: Network?): Pair<String?, String> {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        return try {
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, arrayOf(tm), SecureRandom())
            val raw = network?.socketFactory?.createSocket() ?: Socket()
            raw.connect(InetSocketAddress(host, port), 5000)
            raw.soTimeout = 8000
            val ssl = sc.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            ssl.use {
                it.startHandshake()
                val cert = it.session.peerCertificates.firstOrNull()
                (cert?.let { c -> sha256(c.encoded) }) to "no certificate"
            }
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }

    // ---------- Sign-in ----------

    fun login(
        ctx: Context, name: String, host: String, remoteHost: String, portText: String, ssl: Boolean,
        user: String, password: String, code: String, trustSha: String?,
        kind: String = KIND_QNAP,
        progress: (String) -> Unit = {}
    ): LoginResult {
        if (kind != KIND_QNAP) return loginOther(ctx, kind, name, host, remoteHost, portText, ssl, user, password, trustSha, progress)
        val h = clean(host)
        val r = clean(remoteHost)
        if (h.isEmpty() || user.isBlank() || password.isEmpty()) return LoginResult.Failed("Fill in the address, user name and password.")
        val ports = portText.trim().toIntOrNull()?.let { listOf(it) }
            ?: if (ssl) listOf(443, 8081, 5001) else listOf(8080, 80)
        val pin = trustSha ?: ""
        val tried = ArrayList<String>()
        var lastError = ""
        val wifi = wifiNetwork(ctx)
        // Local address directly, then over the Wi-Fi itself (around a VPN), then the remote address.
        // On Wi-Fi: straight over the Wi-Fi first (gets around a VPN), then the normal route, then the away address.
        // On mobile data: the away address first, as the home address can't work there.
        val routes = ArrayList<Triple<String, Network?, String>>()
        val hasRemote = r.isNotEmpty() && !r.equals(h, true)
        if (wifi != null) {
            routes.add(Triple(h, wifi, " over Wi-Fi"))
            routes.add(Triple(h, null, " (normal route)"))
            if (hasRemote) routes.add(Triple(r, null, ""))
        } else {
            if (hasRemote) routes.add(Triple(r, null, ""))
            routes.add(Triple(h, null, ""))
        }
        for ((target, route, via0) in routes) for (port in ports) {
            val via = if (target == h) via0 else " ($target)"
            progress("TRYING ${target.uppercase()} : $port${via.uppercase()}")
            val client = buildClient(ssl, pin, target, route, probe = true)
            val url = HttpUrl.Builder().scheme(if (ssl) "https" else "http").host(target).port(port)
                .addPathSegments("cgi-bin/authLogin.cgi")
                .addQueryParameter("user", user.trim())
                .addQueryParameter("pwd", b64(password))
                .addQueryParameter("remme", "1")
                .addQueryParameter("serviceKey", "1")
                .addQueryParameter("r", Math.random().toString())
                .apply { if (code.isNotBlank()) addQueryParameter("security_code", code.trim().replace(" ", "")) }
                .build()
            try {
                val body = client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
                if (!body.contains("authPassed") && !body.contains("authSid")) {
                    tried.add("$port$via: something answered, but not the NAS sign-in")
                    continue
                }
                if (tag(body, "need_2sv") == "1" && tag(body, "authPassed") != "1") {
                    return if (code.isBlank()) LoginResult.Need2sv
                    else LoginResult.Failed("The NAS didn't accept that code. Codes change every 30 seconds: type the newest one and tap CONNECT straight away.")
                }
                val newSid = tag(body, "authSid")
                if (tag(body, "authPassed") != "1" || newSid.isNullOrEmpty()) {
                    return LoginResult.Failed(
                        if (code.isNotBlank()) "That code or the password was wrong." else "Wrong user name or password."
                    )
                }
                val token = tag(body, "qtoken")
                val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("name", name.ifBlank { "NAS" }).putString("host", h).putString("remote", r)
                    .putBoolean("useRemote", target != h)
                    .putBoolean("ssl", ssl).putString("user", user.trim()).putString("cert", pin)
                    .putBoolean("wifi", route != null)
                if (target == h) e.putInt("port", port) else e.putInt("rport", port)
                if (!token.isNullOrEmpty()) e.putString("token", encrypt(token)).remove("pw")
                else e.putString("pw", encrypt(password)).remove("token")
                // With 2-step verification the password alone can't sign in again, so keep the session too.
                e.putString("sid", encrypt(newSid))
                triedStoredSid = false
                e.apply()
                sid = newSid
                sidAt = System.currentTimeMillis()
                cachedClient = null
                needsSignIn = false
                routeCheck = false // the route just used to sign in works
                return LoginResult.Ok
            } catch (e: SSLException) {
                var detail = e.message ?: e.javaClass.simpleName
                if (ssl && pin.isEmpty()) {
                    val (sha, why) = fetchCert(target, port, route)
                    if (sha != null) return LoginResult.Untrusted(pretty(sha), sha)
                    detail += " / reading certificate: $why"
                }
                tried.add("$port$via: secure connection failed ($detail)")
            } catch (e: IOException) {
                tried.add("$port$via: ${reason(e)}")
            }
        }
        if (lastError.isNotEmpty()) tried.add(lastError)
        val hint = if (!ssl) "" else " If your NAS uses a different port, or no SSL, enter that above."
        val vpnHint = if (wifi != null && tried.any { it.contains("normal route") && it.contains("timed out") })
            "\nThe home address times out through the VPN. In your VPN app, allow local network (LAN) access or exclude ShadowAmp." else ""
        return LoginResult.Failed("Couldn't reach the NAS.\n" + tried.joinToString("\n") + vpnHint + "\n$hint".trimEnd())
    }

    /**
     * Splits what the person typed ("192.168.1.20", "nas.local:5006", "https://cloud.me/dav/music",
     * "\\\\SERVER\\Music") into the host, a port if one was given, and a folder path ("" for none).
     */
    fun splitAddress(text: String): Triple<String, Int?, String> {
        var t = text.trim()
        for (pre in listOf("https://", "http://", "smb://", "davs://", "dav://", "webdavs://", "webdav://")) {
            if (t.startsWith(pre, true)) { t = t.substring(pre.length); break }
        }
        t = t.replace('\\', '/').trimStart('/')
        val slash = t.indexOf('/')
        val hostPort = if (slash >= 0) t.substring(0, slash) else t
        val rawPath = if (slash >= 0) t.substring(slash + 1).trim('/') else ""
        var host = hostPort
        var port: Int? = null
        if (hostPort.startsWith("[")) {
            val end = hostPort.indexOf(']')
            if (end > 0) {
                host = hostPort.substring(1, end)
                port = hostPort.substring(end + 1).removePrefix(":").toIntOrNull()
            }
        } else if (hostPort.count { it == ':' } == 1) {
            host = hostPort.substringBefore(':')
            port = hostPort.substringAfter(':').toIntOrNull()
        }
        // A pasted address can have %20 and the like in it.
        val path = if (rawPath.isEmpty()) "" else
            ("http://x/" + rawPath).toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() }?.joinToString("/", "/")
                ?: "/$rawPath"
        return Triple(host.trim(), port, path)
    }

    /** Sign-in for a WebDAV or SMB server: checks the address and account, then saves them. */
    private fun loginOther(
        ctx: Context, kind: String, name: String, host: String, remoteHost: String, portText: String, ssl0: Boolean,
        user: String, password: String, trustSha: String?, progress: (String) -> Unit
    ): LoginResult {
        val (h, hPort, hPath) = splitAddress(host)
        val (r0, rPort, _) = splitAddress(remoteHost)
        if (h.isEmpty()) return LoginResult.Failed("Fill in the server's address.")
        if (user.isNotBlank() && password.isEmpty()) return LoginResult.Failed("Fill in the password, or leave the user name blank to connect as a guest.")
        val ssl = kind == KIND_WEBDAV && ssl0
        val r = if (r0.equals(h, true)) "" else r0
        val typed = portText.trim().toIntOrNull()
        val homePorts = listOfNotNull(typed ?: hPort).ifEmpty { defaultPorts(kind, ssl) }
        val awayPorts = listOfNotNull(typed ?: rPort).ifEmpty { defaultPorts(kind, ssl) }
        val pin = trustSha ?: ""
        val root = hPath
        val tried = ArrayList<String>()
        val wifi = if (kind == KIND_WEBDAV) wifiNetwork(ctx) else null
        // Same order as for QNAP: on Wi-Fi the home address first; on mobile data the away address first.
        val routes = ArrayList<Triple<String, Network?, String>>()
        if (onWifi(ctx)) {
            if (wifi != null) routes.add(Triple(h, wifi, " over Wi-Fi"))
            routes.add(Triple(h, null, ""))
            if (r.isNotEmpty()) routes.add(Triple(r, null, ""))
        } else {
            if (r.isNotEmpty()) routes.add(Triple(r, null, ""))
            routes.add(Triple(h, null, ""))
        }
        val auth = if (user.isBlank()) null else Credentials.basic(user.trim(), password, Charsets.UTF_8)
        for ((target, route, via0) in routes) for (port in (if (target == h) homePorts else awayPorts)) {
            val via = if (target == h) via0 else " ($target)"
            progress("TRYING ${target.uppercase()} : $port${via.uppercase()}")
            if (kind == KIND_SMB) {
                if (!Smb.probe(target, port, 5000)) {
                    tried.add("$port$via: no answer from file sharing")
                    continue
                }
                try {
                    Smb.list(Smb.context(user, password), target, port, root.ifEmpty { "/" })
                } catch (e: IOException) {
                    return LoginResult.Failed(e.message ?: "The server refused the connection.")
                }
            } else {
                val client = buildClient(ssl, pin, target, route, probe = true, auth = auth)
                val base = HttpUrl.Builder().scheme(if (ssl) "https" else "http").host(target).port(port).build()
                try {
                    val code = Dav.probe(client, base, root)
                    when (code) {
                        207 -> Unit
                        401, 403 -> return LoginResult.Failed(
                            if (user.isBlank()) "The server needs a user name and password." else "The server didn't accept the user name or password."
                        )
                        404 -> { tried.add("$port$via: that folder isn't on the server (HTTP 404)"); continue }
                        else -> { tried.add("$port$via: answered, but not as WebDAV (HTTP $code)"); continue }
                    }
                } catch (e: SSLException) {
                    var detail = e.message ?: e.javaClass.simpleName
                    if (ssl && pin.isEmpty()) {
                        val (sha, why) = fetchCert(target, port, route)
                        if (sha != null) return LoginResult.Untrusted(pretty(sha), sha)
                        detail += " / reading certificate: $why"
                    }
                    tried.add("$port$via: secure connection failed ($detail)")
                    continue
                } catch (e: IOException) {
                    tried.add("$port$via: ${reason(e)}")
                    continue
                }
            }
            val e = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("kind", kind).putString("root", root)
                .putString("name", name.ifBlank { "My server" }).putString("host", h).putString("remote", r)
                .putBoolean("useRemote", target != h)
                .putBoolean("ssl", ssl).putString("user", user.trim()).putString("cert", pin)
                .putBoolean("wifi", route != null)
                .putString("pw", encrypt(password)).remove("token").remove("sid")
            if (target == h) e.putInt("port", port) else e.putInt("rport", port)
            if (target != h && homePorts.size == 1) e.putInt("port", homePorts[0])
            if (target == h && r.isNotEmpty() && awayPorts.size == 1) e.putInt("rport", awayPorts[0])
            e.commit()
            sid = null
            cachedClient = null
            smbCtx = null
            needsSignIn = false
            routeCheck = false
            lastOnWifi = onWifi(ctx)
            return LoginResult.Ok
        }
        val what = if (kind == KIND_SMB) "file sharing (SMB)" else "WebDAV"
        val hint = if (kind == KIND_SMB) "\nCheck that file sharing (SMB) is turned on for the server, and that this device is on the same network or connected through Tailscale or a VPN."
            else "\nCheck that WebDAV is turned on in the server's settings and which port it uses."
        return LoginResult.Failed("Couldn't reach the server's $what.\n" + tried.distinct().joinToString("\n") + hint)
    }

    /** For WebDAV and SMB: makes sure the home or away address that works is in use. */
    @Synchronized
    fun prepare(ctx: Context) {
        if (lastOnWifi != null && lastOnWifi != onWifi(ctx)) routeCheck = true
        if (routeCheck) {
            routeCheck = false
            ensureRoute(ctx)
        }
    }

    @Volatile private var smbCtx: jcifs.CIFSContext? = null
    @Volatile private var smbFor = ""

    private fun smbContext(ctx: Context, s: Settings): jcifs.CIFSContext {
        smbCtx?.let { if (smbFor == s.user) return it }
        val pw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("pw", null)?.let { decrypt(it) }
            ?: throw AuthException("Sign in to the server again")
        return Smb.context(s.user, pw).also { smbCtx = it; smbFor = s.user }
    }

    /** Runs a WebDAV or SMB request on the address that works, finding it again once if it fails. */
    private fun <T> other(ctx: Context, block: (Settings) -> T): T {
        for (attempt in 0..1) {
            prepare(ctx)
            val s = settings(ctx) ?: throw IOException("Not signed in to the server")
            try {
                return block(s)
            } catch (e: IOException) {
                val auth = e.message?.contains("user name or password") == true
                if (attempt == 1 || auth) throw e
                recheckRoute()
            }
        }
        throw IOException("Server request failed")
    }

    /** SMB: a stream of [path] from [position], and the file's length. */
    fun smbOpen(ctx: Context, path: String, position: Long): Pair<java.io.InputStream, Long> =
        other(ctx) { s -> Smb.open(smbContext(ctx, s), s.activeHost, s.activePort, path, position) }

    /** The kind that last asked for a 2-step code or a certificate check, so the retry goes straight to it. */
    @Volatile var lastAskingKind: String = KIND_QNAP
        private set

    /** Which kinds to try, in order, for what the person typed as the address. */
    fun autoOrder(host: String): List<String> {
        val t = host.trim().lowercase()
        val path = splitAddress(host).third.isNotEmpty()
        return when {
            t.startsWith("smb://") || t.startsWith("\\\\") -> listOf(KIND_SMB)
            t.startsWith("http://") || t.startsWith("https://") || t.startsWith("dav") || t.startsWith("webdav") ->
                if (path) listOf(KIND_WEBDAV) else listOf(KIND_WEBDAV, KIND_QNAP)
            path -> listOf(KIND_SMB, KIND_WEBDAV)
            // File sharing first: nearly every server has it. Then QNAP's own sign-in, then WebDAV.
            else -> listOf(KIND_SMB, KIND_QNAP, KIND_WEBDAV)
        }
    }

    private fun kindLabel(kind: String) = when (kind) {
        KIND_SMB -> "File sharing (SMB)"
        KIND_WEBDAV -> "WebDAV"
        else -> "QNAP File Station"
    }

    /** Tries each way of connecting until one works. Stops to ask for a 2-step code or certificate. */
    fun loginAuto(
        ctx: Context, name: String, host: String, remoteHost: String, portText: String, ssl: Boolean,
        user: String, password: String, code: String, trustSha: String?, only: String? = null,
        progress: (String) -> Unit = {}
    ): LoginResult {
        if (splitAddress(host).first.isEmpty()) return LoginResult.Failed("Fill in the server's address.")
        val notes = ArrayList<String>()
        for (kind in (if (only != null) listOf(only) else autoOrder(host))) {
            progress(kindLabel(kind).uppercase() + "…")
            val r = if (kind == KIND_QNAP) {
                // QNAP's sign-in wants just the host; a typed port goes in the port box.
                val (h, hp, _) = splitAddress(host)
                val (rh, _, _) = splitAddress(remoteHost)
                if (user.isBlank() || password.isEmpty()) {
                    notes.add("${kindLabel(kind)}: needs a user name and password"); continue
                }
                login(ctx, name, h, rh, portText.ifBlank { hp?.toString() ?: "" }, ssl, user, password, code, trustSha, KIND_QNAP, progress)
            } else {
                login(ctx, name, host, remoteHost, portText, ssl, user, password, code, trustSha, kind, progress)
            }
            when (r) {
                is LoginResult.Ok -> return r
                is LoginResult.Need2sv, is LoginResult.Untrusted -> { lastAskingKind = kind; return r }
                is LoginResult.Failed -> notes.add("${kindLabel(kind)}: " + r.message.lineSequence().first().trim())
            }
        }
        return LoginResult.Failed(
            "Couldn't connect to the server.\n" + notes.joinToString("\n") +
                "\nCheck the address, user name and password, and that file sharing (SMB) is turned on in the server's settings."
        )
    }

    /** A valid session id, signing in again with the saved token when needed. */
    @Synchronized
    fun ensureSid(ctx: Context): String {
        // One refused sign-in is enough: trying again (from several songs at once) would look like
        // someone guessing passwords, and NetWatch would block this phone. Wait for a fresh sign-in.
        if (needsSignIn) throw IOException("The NAS sign-in has expired. Sign in again in Library › NAS folder.")
        if (lastOnWifi != null && lastOnWifi != onWifi(ctx)) routeCheck = true // moved between Wi-Fi and mobile data
        if (routeCheck) {
            routeCheck = false
            ensureRoute(ctx)
        }
        val now = System.currentTimeMillis()
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Keep using the session until the NAS says it has ended: fewer sign-ins, so NetWatch
        // isn't sent a login alert every few minutes while you're away from home.
        sid?.let { return it }
        if (sid == null && !triedStoredSid) {
            triedStoredSid = true
            prefs.getString("sid", null)?.let { decrypt(it) }?.let {
                sid = it
                sidAt = now
                return it
            }
        }
        val s = settings(ctx) ?: throw IOException("Not signed in to the NAS")
        if (!prefs.contains("token") && !prefs.contains("pw")) {
            // Nothing to sign in with (2-step account without a saved token): keep the old session.
            lastSid?.let { sid = it; sidAt = now; return it }
        }
        return try {
            tokenLogin(ctx, s)
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            ensureRoute(ctx)
            tokenLogin(ctx, settings(ctx)!!)
        }
    }

    @Volatile private var routeCheck = true
    @Volatile private var lastOnWifi: Boolean? = null
    /** The session before the last reset: reused when there is nothing to sign in again with. */
    @Volatile private var lastSid: String? = null

    /** Does the NAS answer on this route? (Just the sign-in page, no password sent.) */
    /** What the last failed connection check ran into, for the error message. */
    private val routeNotes = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun reachable(ctx: Context): Boolean {
        val s = settings(ctx) ?: return false
        val label = when {
            s.route == "remote" -> (if (isTailscale(s.remote)) "Tailscale " else "away ") + s.activeHost + ":" + s.remotePort
            else -> "home " + s.activeHost + ":" + s.port
        }
        val away = s.route == "remote"
        if (s.kind == KIND_SMB) {
            val ok = Smb.probe(s.activeHost, s.activePort, if (away) 8000 else 5000)
            if (!ok) routeNotes.add("$label: no answer from file sharing")
            return ok
        }
        if (s.kind == KIND_WEBDAV) return try {
            val c = client(ctx).newBuilder().callTimeout(if (away) 15L else 9L, TimeUnit.SECONDS)
                .connectTimeout(if (away) 8L else 5L, TimeUnit.SECONDS).build()
            val code = Dav.probe(c, base(s).build(), s.root)
            // 401/403: the server is there, the sign-in is checked when listing.
            val ok = code == 207 || code == 401 || code == 403
            if (!ok) routeNotes.add("$label: answered, but not as WebDAV (HTTP $code)")
            ok
        } catch (e: Exception) {
            routeNotes.add("$label: " + (if (e is SocketTimeoutException || e is java.io.InterruptedIOException) "no answer (timed out)" else e.message?.take(60) ?: e.javaClass.simpleName))
            false
        }
        return try {
            val url = base(s).addPathSegments("cgi-bin/authLogin.cgi").build()
            // An away address (e.g. Tailscale) can take a little longer to answer than the home one.
            val c = client(ctx).newBuilder().callTimeout(if (away) 15L else 9L, TimeUnit.SECONDS)
                .connectTimeout(if (away) 8L else 5L, TimeUnit.SECONDS).build()
            val ok = c.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body?.string() ?: ""
                // QTS answers authLogin.cgi with its QDocRoot XML (authPassed etc.).
                val good = body.contains("authPassed") || body.contains("QDocRoot")
                if (!good) {
                    val peek = body.replace(Regex("\\s+"), " ").trim().take(90)
                    routeNotes.add("$label: answered, but not as the NAS (HTTP ${r.code}) «$peek»")
                }
                good
            }
            ok
        } catch (e: Exception) {
            val why = when (e) {
                is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "no answer (timed out)"
                is java.net.ConnectException -> "refused"
                is java.net.UnknownHostException -> "address not found"
                is javax.net.ssl.SSLException -> "secure connection failed"
                is java.net.SocketException -> "blocked (${e.message?.take(40)})"
                else -> e.message?.take(60) ?: e.javaClass.simpleName
            }
            routeNotes.add("$label: $why")
            false
        }
    }

    /** Moved between home Wi-Fi and mobile data: use the home or the away address, whichever answers. */
    private fun ensureRoute(ctx: Context) {
        val s = settings(ctx) ?: throw IOException("Not signed in to the NAS")
        routeNotes.clear()
        // Stick with the connection that works: a slow answer or a one-off drop isn't a reason to switch.
        // Only look elsewhere if it fails twice in a row, or if the phone moved between Wi-Fi and mobile data.
        val wifiNow = onWifi(ctx)
        // The first check after the app starts counts as a move, so on Wi-Fi the home address is tried first.
        val moved = lastOnWifi != wifiNow
        lastOnWifi = wifiNow
        val fitsNetwork = if (wifiNow) true else s.route != "lan" // the home address can't work on mobile data
        val p0 = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (moved && wifiNow && s.route != "lan") {
            // Just got home: the home address is faster and never expires, so use it if it answers.
            for (port in (listOf(s.port) + defaultPorts(s.kind, s.ssl)).filter { it > 0 }.distinct()) {
                setRoute(p0, "lan", port)
                if (reachable(ctx)) return
            }
            setRoute(p0, s.route, if (s.route == "remote") s.remotePort else s.port)
        }
        if (fitsNetwork && (reachable(ctx) || (!moved && reachable(ctx)))) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val defaults = defaultPorts(s.kind, s.ssl)
        // On Wi-Fi: home first, then the away address. On mobile data: only the away address.
        val preferred = if (wifiNow) listOf("lan", "remote") else listOf("remote")
        val order = preferred.filter {
            it != s.route && (it == "lan" || (it == "remote" && s.remote.isNotEmpty()))
        }
        for (r in order) {
            val ports: List<Int> = when (r) {
                "lan" -> (listOf(s.port) + defaults).filter { it > 0 }.distinct()
                else -> (listOf(s.remotePort) + defaults).filter { it > 0 }.distinct()
            }
            for (port in ports) {
                setRoute(p, r, port)
                if (reachable(ctx)) return
            }
        }
        setRoute(p, s.route, if (s.route == "remote") s.remotePort else s.port)
        val tried = routeNotes.toList().distinct().take(8)
        val hint = when {
            s.remote.isEmpty() -> "\nTo listen away from home, add an away address (for example your NAS's Tailscale or VPN address) when you sign in."
            isTailscale(s.remote) -> "\nCheck that Tailscale says Connected on this device."
            else -> ""
        }
        throw IOException("Can't reach the NAS (" + (if (onWifi(ctx)) "on Wi-Fi" else "on mobile data") + "):\n" +
            tried.joinToString("\n") + hint)
    }

    /** A Tailscale address (100.64.0.0/10) or MagicDNS name: a private link straight to the NAS. */
    fun isTailscale(host: String): Boolean {
        if (host.endsWith(".ts.net")) return true
        val p = host.split('.').mapNotNull { it.toIntOrNull() }
        return p.size == 4 && p[0] == 100 && p[1] in 64..127
    }

    private fun onWifi(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.allNetworks.any { n -> cm.getNetworkCapabilities(n)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true }
    }.getOrDefault(false)

    private fun setRoute(p: android.content.SharedPreferences, route: String, port: Int) {
        val e = p.edit().putBoolean("useRemote", route == "remote")
        if (route == "lan" && port > 0) e.putInt("port", port)
        if (route == "remote" && port > 0) e.putInt("rport", port)
        e.commit()
        cachedClient = null
    }

    class AuthException(message: String) : IOException(message) {
        init { needsSignIn = true }
    }

    /** Set when the NAS wants a fresh sign-in (e.g. a new 2-step code), so the app can say so. */
    @Volatile var needsSignIn = false

    private fun tokenLogin(ctx: Context, s: Settings): String {
        val now = System.currentTimeMillis()
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val token = p.getString("token", null)?.let { decrypt(it) }
        val pw = p.getString("pw", null)?.let { decrypt(it) }
        if (token == null && pw == null) throw AuthException("Sign in to the NAS again")
        val url = base(s).addPathSegments("cgi-bin/authLogin.cgi")
            .addQueryParameter("user", s.user)
            .addQueryParameter("remme", "1")
            .apply { if (token != null) addQueryParameter("qtoken", token) else addQueryParameter("pwd", b64(pw!!)) }
            .build()
        val body = client(ctx).newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
        val newSid = tag(body, "authSid")
        if (tag(body, "authPassed") != "1" || newSid.isNullOrEmpty()) {
            if (tag(body, "need_2sv") == "1") throw AuthException("The NAS needs a new 2-step code: sign in again in Library › NAS folder.")
            if (body.contains("authPassed")) throw AuthException("The NAS sign-in has expired. Sign in again.")
            throw IOException("Unexpected answer from the NAS")
        }
        tag(body, "qtoken")?.takeIf { it.isNotEmpty() && it != token }?.let {
            p.edit().putString("token", encrypt(it)).apply()
        }
        p.edit().putString("sid", encrypt(newSid)).apply()
        sid = newSid
        sidAt = now
        return newSid
    }

    // ---------- Browsing ----------

    private fun util(ctx: Context, build: HttpUrl.Builder.() -> Unit): String {
        for (attempt in 0..1) {
            val s = settings(ctx) ?: throw IOException("Not signed in to the NAS")
            val url = base(s).addPathSegments("cgi-bin/filemanager/utilRequest.cgi")
                .addQueryParameter("sid", ensureSid(ctx)).apply(build).build()
            val body = try {
                client(ctx).newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
            } catch (e: IOException) {
                if (attempt == 1) throw e
                recheckRoute()
                continue
            }
            // A web page instead of the NAS's JSON (a login portal, a proxy): find the route again.
            val t = body.trimStart()
            if (!t.startsWith("{") && !t.startsWith("[")) {
                if (attempt == 1) throw IOException("The NAS connection dropped. Try again")
                recheckRoute()
                continue
            }
            val expired = body.trimStart().startsWith("{") &&
                JSONObject(body).let { it.has("status") && !it.has("datas") && it.optInt("status") != 1 }
            if (!expired || attempt == 1) return body
            invalidate()
        }
        throw IOException("NAS request failed")
    }

    /** The shared folders at the top of the NAS (Music, Multimedia, Public…). */
    fun shares(ctx: Context): List<Entry> {
        val s0 = settings(ctx) ?: throw IOException("Not signed in to the server")
        if (s0.kind != KIND_QNAP) return list(ctx, s0.root.ifEmpty { "/" }).filter { it.isFolder }
        val body = util(ctx) {
            addQueryParameter("func", "get_tree")
            addQueryParameter("is_iso", "0")
            addQueryParameter("node", "share_root")
        }
        val arr = try { JSONArray(body) } catch (e: Exception) { throw IOException("The NAS didn't list its folders") }
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Entry(o.optString("text"), o.optString("id"), true, 0L)
        }.filter { it.path.isNotEmpty() && !it.name.startsWith("@") && !it.name.startsWith(".") }
    }

    fun list(ctx: Context, path: String): List<Entry> {
        when (settings(ctx)?.kind) {
            KIND_WEBDAV -> return other(ctx) { s ->
                Dav.list(client(ctx), base(s).build(), path).map { Entry(it.name, it.path, it.isFolder, it.size) }
            }
            KIND_SMB -> return other(ctx) { s ->
                Smb.list(smbContext(ctx, s), s.activeHost, s.activePort, path).map { Entry(it.name, it.path, it.isFolder, it.size) }
            }
        }
        val out = ArrayList<Entry>()
        var start = 0
        while (true) {
            val body = util(ctx) {
                addQueryParameter("func", "get_list")
                addQueryParameter("is_iso", "0")
                addQueryParameter("list_mode", "all")
                addQueryParameter("path", path)
                addQueryParameter("dir", "ASC")
                addQueryParameter("sort", "filename")
                addQueryParameter("hidden_file", "0")
                addQueryParameter("limit", "1000")
                addQueryParameter("start", start.toString())
            }
            val o = try { JSONObject(body) } catch (e: Exception) { throw IOException("The NAS didn't list $path") }
            val datas = o.optJSONArray("datas") ?: break
            for (i in 0 until datas.length()) {
                val d = datas.getJSONObject(i)
                val name = d.optString("filename")
                if (name.isEmpty() || name.startsWith(".") || name.startsWith("@")) continue
                out.add(Entry(name, "$path/$name", d.optInt("isfolder") == 1, d.optLong("filesize")))
            }
            start += datas.length()
            if (datas.length() == 0 || start >= o.optInt("total", start)) break
        }
        return out
    }

    /** Every music file in [path] (and its subfolders if [recursive]), asking about 6 folders at a time. */
    fun listAudio(
        ctx: Context, path: String, recursive: Boolean,
        progress: (folders: Int, files: Int) -> Unit = { _, _ -> }
    ): List<FoundFile> {
        val out = ArrayList<FoundFile>()
        val pool = Executors.newFixedThreadPool(6)
        var folders = 0
        try {
            var level = listOf(path)
            while (level.isNotEmpty()) {
                val results = pool.invokeAll(level.map { dir -> Callable { list(ctx, dir) } })
                val next = ArrayList<String>()
                results.forEachIndexed { i, f ->
                    val entries = try {
                        f.get()
                    } catch (e: ExecutionException) {
                        // The chosen folder itself must work; a broken subfolder is skipped.
                        if (level[i] == path) throw (e.cause as? IOException ?: IOException(e.cause?.message ?: "NAS error"))
                        emptyList()
                    }
                    folders++
                    for (e in entries) {
                        if (e.isFolder) {
                            if (recursive) next.add(e.path)
                        } else if (e.name.substringAfterLast('.', "").lowercase() in AUDIO_EXT) {
                            out.add(FoundFile(trackUri(e.path), e.name, e.size))
                        }
                    }
                }
                progress(folders, out.size)
                level = next
            }
        } finally {
            pool.shutdownNow()
        }
        return out
    }

    fun trackUri(path: String): String = Uri.Builder().scheme(SCHEME).authority("nas").path(path).build().toString()

    fun folderUri(path: String): String = trackUri(path)

    // ---------- Playback ----------

    /**
     * Turns a qnap:// address into a File Station download. Seeking uses a normal Range request;
     * if the NAS ignores it and sends the whole file, the player skips ahead itself.
     */
    /**
     * A web page or a JSON message is never a song: it is a login portal, a proxy or a NAS error.
     * Refusing it keeps it out of the cache, and the next try finds the route again.
     */
    fun isSongContentType(type: String?): Boolean {
        val t = type?.lowercase() ?: return true
        val bad = t.startsWith("text/") || t.contains("json") || t.contains("html")
        if (bad) invalidate() // an ended session or a dropped route: sign in again / find the route
        return !bad
    }

    fun resolve(ctx: Context, spec: DataSpec): DataSpec {
        val path = spec.uri.path ?: throw IOException("Bad NAS address")
        val s0 = settings(ctx) ?: throw IOException("Not signed in to the NAS")
        if (s0.kind == KIND_SMB) throw IOException("SMB songs are read directly, not over the web")
        if (s0.kind == KIND_WEBDAV) {
            prepare(ctx)
            val s = settings(ctx) ?: throw IOException("Not signed in to the server")
            return spec.buildUpon().setUri(Uri.parse(Dav.url(base(s).build(), path, false).toString())).build()
        }
        val s = s0
        val parent = path.substringBeforeLast('/', "")
        val file = path.substringAfterLast('/')
        val url = base(s).addPathSegments("cgi-bin/filemanager/utilRequest.cgi")
            .addQueryParameter("func", "download")
            .addQueryParameter("sid", ensureSid(ctx))
            .addQueryParameter("isfolder", "0")
            .addQueryParameter("compress", "0")
            .addQueryParameter("source_path", parent)
            .addQueryParameter("source_file", file)
            .addQueryParameter("source_total", "1")
            .build()
        return spec.buildUpon().setUri(Uri.parse(url.toString())).build()
    }

    /**
     * Just the start of a NAS song: enough for its tags and length (the ID3 tag of an MP3,
     * or the index of an M4A), not the music. Returns null if that would mean the whole file.
     */
    fun fetchHead(ctx: Context, path: String, max: Int = 3_000_000): ByteArray? {
        if (settings(ctx)?.kind == KIND_SMB) {
            val (input, _) = smbOpen(ctx, path, 0L)
            return input.use { readHead(it, max) }
        }
        val url = resolve(ctx, DataSpec(Uri.parse(trackUri(path)))).uri.toString()
        client(ctx).newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("NAS answered ${r.code}")
            if (!isSongContentType(r.header("Content-Type"))) throw IOException("The NAS connection dropped")
            val input = r.body?.byteStream() ?: return null
            return readHead(input, max)
        }
    }

    private fun readHead(input: java.io.InputStream, max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val tmp = ByteArray(16384)
        fun readTo(target: Int): Boolean {
            while (out.size() < target) {
                val n = input.read(tmp, 0, minOf(tmp.size, target - out.size()))
                if (n < 0) return false
                out.write(tmp, 0, n)
            }
            return true
        }
        readTo(65536)
        repeat(6) {
            val need = neededBytes(out.toByteArray())
            if (need < 0) return null
            if (need <= out.size()) return out.toByteArray()
            if (need > max) return null
            if (!readTo(need)) return out.toByteArray()
        }
        return out.toByteArray()
    }

    /** How many bytes from the start hold the details; -1 if they're at the end of the file. */
    private fun neededBytes(b: ByteArray): Int {
        fun ascii(off: Int) = if (off + 4 <= b.size) String(b, off, 4, Charsets.ISO_8859_1) else ""
        if (b.size >= 10 && ascii(0).startsWith("ID3")) {
            val sz = ((b[6].toInt() and 0x7f) shl 21) or ((b[7].toInt() and 0x7f) shl 14) or
                ((b[8].toInt() and 0x7f) shl 7) or (b[9].toInt() and 0x7f)
            return sz + 10 + 8192
        }
        if (ascii(0) == "fLaC") {
            var off = 4
            while (true) {
                if (off + 4 > b.size) return off + 4
                val hdr = b[off].toInt() and 0xff
                val len = ((b[off + 1].toInt() and 0xff) shl 16) or ((b[off + 2].toInt() and 0xff) shl 8) or (b[off + 3].toInt() and 0xff)
                off += 4 + len
                if (hdr and 0x80 != 0) return off
            }
        }
        if (ascii(4) == "ftyp") {
            var off = 0L
            while (true) {
                if (off + 8 > b.size) return (off + 8).toInt()
                val i = off.toInt()
                var size = ((b[i].toLong() and 0xff) shl 24) or ((b[i + 1].toLong() and 0xff) shl 16) or
                    ((b[i + 2].toLong() and 0xff) shl 8) or (b[i + 3].toLong() and 0xff)
                val type = ascii(i + 4)
                if (size == 1L && i + 16 <= b.size) {
                    size = 0L
                    for (k in 0 until 8) size = (size shl 8) or (b[i + 8 + k].toLong() and 0xff)
                }
                if (type == "moov") return (off + size).toInt()
                if (type == "mdat" || size < 8) return -1
                off += size
                if (off > Int.MAX_VALUE) return -1
            }
        }
        return b.size
    }

    // ---------- Helpers ----------

    private fun tag(xml: String, name: String): String? =
        Regex("<$name>\\s*(?:<!\\[CDATA\\[)?(.*?)(?:]]>)?\\s*</$name>", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)?.trim()

    private fun clean(s: String) = s.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')

    fun activeLabel(ctx: Context): String {
        val s = settings(ctx) ?: return ""
        return "${s.name} · ${s.activeHost}"
    }

    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02X".format(it) }

    private fun pretty(sha: String) = sha.chunked(2).take(8).joinToString(":") + "…"

    private const val KEY = "shadowamp_nas"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return kg.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.doFinal(s.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String? = try {
        val (iv, data) = s.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}
