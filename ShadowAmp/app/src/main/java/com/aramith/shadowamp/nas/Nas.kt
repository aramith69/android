@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp.nas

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
import com.aramith.shadowamp.FoundFile
import okhttp3.Call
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
 * Talks to a QNAP NAS the same way Qfile does: File Station sign-in, folder listing and file download.
 * Sign-in keeps a "remember me" token (encrypted on the phone), not the password.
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
        val relay: String,
        val useRelay: Boolean
    ) {
        val onRelay: Boolean get() = useRelay && relay.isNotEmpty()
        val activeHost: String get() = when {
            onRelay -> relay.toHttpUrlOrNull()?.host ?: relay
            useRemote && remote.isNotEmpty() -> remote
            else -> host
        }
        val activePort: Int get() = if (useRemote && remote.isNotEmpty()) remotePort else port
        val route: String get() = if (onRelay) "relay" else if (useRemote && remote.isNotEmpty()) "remote" else "lan"
    }

    data class Entry(val name: String, val path: String, val isFolder: Boolean, val size: Long)

    sealed class LoginResult {
        object Ok : LoginResult()
        object Need2sv : LoginResult()
        class Untrusted(val fingerprint: String, val sha256: String) : LoginResult()
        class Failed(val message: String) : LoginResult()
    }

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
            p.getString("relay", "") ?: "", p.getBoolean("useRelay", false)
        )
    }

    fun isSignedIn(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return settings(ctx) != null && (p.contains("token") || p.contains("pw"))
    }

    /** The sign-in through the saved QNAP relay. Null if the relay didn't answer as the NAS. */
    private fun loginViaRelay(
        ctx: Context, name: String, h: String, r: String, ssl: Boolean,
        user: String, password: String, code: String, pin: String
    ): LoginResult? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val relay = p.getString("relay", "").orEmpty().trimEnd('/')
        val base = relay.toHttpUrlOrNull() ?: return null
        val app = ctx.applicationContext
        val client = buildClient(true, "", base.host, null).newBuilder().addInterceptor { chain ->
            val req = chain.request()
            val b = req.newBuilder().header("User-Agent", DESKTOP_UA)
            relayCookies(app, req.url.toString())?.let { b.header("Cookie", it) }
            chain.proceed(b.build())
        }.callTimeout(20, TimeUnit.SECONDS).build()
        val url = base.newBuilder().addPathSegments("cgi-bin/authLogin.cgi")
            .addQueryParameter("user", user.trim())
            .addQueryParameter("pwd", b64(password))
            .addQueryParameter("remme", "1")
            .addQueryParameter("serviceKey", "1")
            .addQueryParameter("r", Math.random().toString())
            .apply { if (code.isNotBlank()) addQueryParameter("security_code", code.trim().replace(" ", "")) }
            .build()
        val body = try {
            client.newCall(Request.Builder().url(url).build()).execute().use { it.body?.string() ?: "" }
        } catch (e: Exception) {
            return null
        }
        if (!body.contains("authPassed") && !body.contains("authSid")) return null
        if (tag(body, "need_2sv") == "1" && tag(body, "authPassed") != "1") {
            return if (code.isBlank()) LoginResult.Need2sv
            else LoginResult.Failed("The NAS didn't accept that code. Codes change every 30 seconds: type the newest one and tap CONNECT straight away.")
        }
        val newSid = tag(body, "authSid")
        if (tag(body, "authPassed") != "1" || newSid.isNullOrEmpty()) {
            return LoginResult.Failed(if (code.isNotBlank()) "That code or the password was wrong." else "Wrong user name or password.")
        }
        val token = tag(body, "qtoken")
        val e = p.edit()
            .putString("name", name.ifBlank { "NAS" }).putString("host", h).putString("remote", r)
            .putBoolean("useRemote", false).putBoolean("useRelay", true)
            .putBoolean("ssl", ssl).putString("user", user.trim()).putString("cert", pin)
            .putBoolean("wifi", false)
        if (!p.contains("port")) e.putInt("port", if (ssl) 443 else 8080)
        if (!token.isNullOrEmpty()) e.putString("token", encrypt(token)).remove("pw")
        else e.putString("pw", encrypt(password)).remove("token")
        e.putString("sid", encrypt(newSid))
        triedStoredSid = false
        e.apply()
        sid = newSid
        sidAt = System.currentTimeMillis()
        cachedClient = null
        needsSignIn = false
        routeCheck = false // the route just used to sign in works
        return LoginResult.Ok
    }

    fun signOut(ctx: Context) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().remove("token").remove("pw").remove("sid").apply()
        invalidate()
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
        if (s.relay.isNotEmpty()) {
            o.put("relay", s.relay)
            (relayCookies(ctx, s.relay) ?: "").let { o.put("relayCookies", it) }
        }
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
            .putBoolean("useRemote", false).putBoolean("wifi", false)
            .putString("relay", o.optString("relay")).putString("relayCookies", o.optString("relayCookies"))
            .putBoolean("useRelay", false)
        o.optString("token").takeIf { it.isNotEmpty() }?.let { e.putString("token", encrypt(it)) }
        o.optString("pw").takeIf { it.isNotEmpty() }?.let { e.putString("pw", encrypt(it)) }
        o.optString("sid").takeIf { it.isNotEmpty() }?.let { e.putString("sid", encrypt(it)) }
        e.commit()
        invalidate()
        triedStoredSid = false
        needsSignIn = false
        cachedClient = null
    }

    // ---------- Connection ----------

    private fun base(s: Settings): HttpUrl.Builder =
        if (s.onRelay) s.relay.toHttpUrl().newBuilder()
        else HttpUrl.Builder().scheme(if (s.ssl) "https" else "http").host(s.activeHost).port(s.activePort)

    // ---------- QNAP relay (SmartURL) ----------

    const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    /** Cookies for the relay: the phone's web sign-in, or the copy the phone sent to the watch. */
    private fun relayCookies(ctx: Context, url: String): String? {
        val live = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
        if (!live.isNullOrEmpty()) return live
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("relayCookies", null)
    }

    /**
     * Saves the relay address found after the QNAP-account sign-in, and checks that the NAS
     * answers through it. Blocking: call off the main thread.
     */
    fun smartUrl(ctx: Context): String? {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("smart", null)?.takeIf { it.length > 10 }?.let { return it }
        // Set up before this was saved: work it out from the myQNAPcloud address.
        val id = settings(ctx)?.remote?.substringBefore(".myqnapcloud.com", "") ?: ""
        return if (id.isNotEmpty()) "qlink.to/$id" else null
    }

    /** A fresh relay route from the hidden browser (see RelayRefresher). */
    fun saveRelay(ctx: Context, relayBase: String, cookies: String?) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("relay", relayBase.trimEnd('/')).putString("relayCookies", cookies ?: "").commit()
        cachedClient = null
    }

    fun setRelay(ctx: Context, relayBase: String, cookies: String?, smart: String? = null): String? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!smart.isNullOrBlank()) p.edit().putString("smart", smart.trim()).commit()
        val before = settings(ctx) ?: return "Sign in to your NAS at home first."
        p.edit().putString("relay", relayBase.trimEnd('/')).putString("relayCookies", cookies ?: "")
            .putBoolean("useRelay", true).commit()
        cachedClient = null
        return try {
            if (!reachable(ctx)) throw IOException("no sign-in page through the relay")
            p.edit().putBoolean("useRelay", before.onRelay).commit()
            cachedClient = null
            null
        } catch (e: Exception) {
            p.edit().putBoolean("useRelay", before.onRelay).commit()
            cachedClient = null
            "The relay opened, but the NAS didn't answer ShadowAmp through it.\nRELAY: ${relayBase.take(300)}\nAPP GOT: ${relayProbe(ctx, relayBase, cookies)}"
        }
    }

    fun hasRelay(ctx: Context) = !settings(ctx)?.relay.isNullOrEmpty()

    fun clearRelay(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("relay").remove("relayCookies").putBoolean("useRelay", false).commit()
        cachedClient = null
    }

    fun client(ctx: Context): OkHttpClient {
        val s = settings(ctx)
        val wifi = if (s != null && s.route == "lan" &&
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("wifi", false)) wifiNetwork(ctx) else null
        val key = "${s?.route}|${s?.activeHost}|${s?.ssl}|${s?.certSha256}|$wifi"
        cachedClient?.let { if (cachedFor == key) return it }
        var c = buildClient(s?.ssl == true || s?.onRelay == true, s?.certSha256 ?: "", s?.activeHost ?: "", wifi)
        if (s?.onRelay == true) {
            val app = ctx.applicationContext
            c = c.newBuilder().addInterceptor { chain ->
                val req = chain.request()
                val b = req.newBuilder().header("User-Agent", DESKTOP_UA)
                relayCookies(app, req.url.toString())?.let { b.header("Cookie", it) }
                val resp = chain.proceed(b.build())
                // Keep the relay's cookies fresh, as a browser would.
                resp.headers("Set-Cookie").forEach { sc ->
                    runCatching { android.webkit.CookieManager.getInstance().setCookie(req.url.toString(), sc) }
                }
                resp
            }.build()
        }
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

    private fun buildClient(ssl: Boolean, pinSha: String, host: String, network: Network? = null, probe: Boolean = false): OkHttpClient {
        val b = OkHttpClient.Builder()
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
            // Accept a normally trusted certificate (e.g. the myQNAPcloud one), or exactly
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
        progress: (String) -> Unit = {}
    ): LoginResult {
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
        val hasRelay = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("relay", "").orEmpty().isNotEmpty()
        if (wifi == null && hasRelay && !isTailscale(r)) {
            // On mobile data the relay is the way in (no ports are open at home): try it first.
            progress("TRYING THE QNAP RELAY")
            loginViaRelay(ctx, name, h, r, ssl, user, password, code, pin)?.let { return it }
        }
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
        // Away from home with no open ports: sign in through the QNAP relay, if it was set up before.
        if (hasRelay) {
            if (wifi != null) {
                progress("TRYING THE QNAP RELAY")
                loginViaRelay(ctx, name, h, r, ssl, user, password, code, pin)?.let { return it }
            }
            progress("RENEWING THE QNAP RELAY")
            if (RelayRefresher.refresh(ctx)) loginViaRelay(ctx, name, h, r, ssl, user, password, code, pin)?.let { return it }
            tried.add("QNAP relay: no answer (it may need REDO, with Wi-Fi off)")
        }
        val hint = if (!ssl) "" else " If Qfile connects with SSL off, or uses a different port, enter that port above."
        val vpnHint = if (wifi != null && tried.any { it.contains("normal route") && it.contains("timed out") })
            "\nThe home address times out through the VPN. In your VPN app, allow local network (LAN) access or exclude ShadowAmp." else ""
        return LoginResult.Failed("Couldn't reach the NAS.\n" + tried.joinToString("\n") + vpnHint + "\n$hint".trimEnd())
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

    /** For diagnosis: what the relay sends back for the sign-in page, as status and the start of the reply. */
    fun relayProbe(ctx: Context, relayBase: String, cookies: String?): String = try {
        val url = (relayBase.trimEnd('/') + "/cgi-bin/authLogin.cgi").toHttpUrl()
        val b = Request.Builder().url(url).header("User-Agent", DESKTOP_UA)
        if (!cookies.isNullOrEmpty()) b.header("Cookie", cookies)
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).followRedirects(false).build()
            .newCall(b.build()).execute().use { r ->
                val body = (r.body?.string() ?: "").replace(Regex("\\s+"), " ").take(160)
                "${r.code} ${r.header("Location")?.let { "→ $it " } ?: ""}$body"
            }
    } catch (e: Exception) {
        "ERROR ${e.message ?: e.javaClass.simpleName}"
    }

    /** Does the NAS answer on this route? (Just the sign-in page, no password sent.) */
    /** What the last failed connection check ran into, for the error message. */
    private val routeNotes = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun reachable(ctx: Context): Boolean {
        val s = settings(ctx) ?: return false
        val label = when {
            s.onRelay -> "QNAP relay"
            s.route == "remote" -> (if (isTailscale(s.remote)) "Tailscale " else "away ") + s.activeHost + ":" + s.remotePort
            else -> "home " + s.activeHost + ":" + s.port
        }
        return try {
            val url = base(s).addPathSegments("cgi-bin/authLogin.cgi").build()
            // The relay goes through QNAP's servers and can take a while to answer.
            val relay = s.onRelay
            val c = client(ctx).newBuilder().callTimeout(if (relay) 25L else 9L, TimeUnit.SECONDS)
                .connectTimeout(if (relay) 12L else 5L, TimeUnit.SECONDS).build()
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

    /** Moved between home Wi-Fi and mobile data: use home, away or the QNAP relay, whichever answers. */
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
            for (port in (listOf(s.port) + (if (s.ssl) listOf(443, 8081, 5001) else listOf(8080, 80))).filter { it > 0 }.distinct()) {
                setRoute(p0, "lan", port)
                if (reachable(ctx)) return
            }
            setRoute(p0, s.route, if (s.route == "remote") s.remotePort else s.port)
        }
        if (fitsNetwork && (reachable(ctx) || (!moved && reachable(ctx)))) return
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val defaults = if (s.ssl) listOf(443, 8081, 5001) else listOf(8080, 80)
        // On Wi-Fi: home first. On mobile data: the relay first (no ports are open at home), never the home address.
        // A Tailscale away address (100.x) is a direct private link: better than the relay whenever it's set.
        val tailscale = isTailscale(s.remote)
        val preferred = when {
            wifiNow && tailscale -> listOf("lan", "remote", "relay")
            wifiNow -> listOf("lan", "relay", "remote")
            tailscale -> listOf("remote", "relay")
            else -> listOf("relay", "remote")
        }
        val order = preferred.filter {
            it != s.route && (it == "lan" || (it == "remote" && s.remote.isNotEmpty()) || (it == "relay" && s.relay.isNotEmpty()))
        }
        for (r in order) {
            val ports: List<Int> = when (r) {
                "relay" -> listOf(0)
                "lan" -> (listOf(s.port) + defaults).filter { it > 0 }.distinct()
                else -> (listOf(s.remotePort) + defaults).filter { it > 0 }.distinct()
            }
            for (port in ports) {
                setRoute(p, r, port)
                if (reachable(ctx)) return
            }
        }
        // The relay route may simply have expired: ask QNAP for a fresh one and try it.
        if (s.relay.isNotEmpty() && RelayRefresher.refresh(ctx)) {
            setRoute(p, "relay", 0)
            if (reachable(ctx)) return
        }
        setRoute(p, s.route, if (s.route == "remote") s.remotePort else s.port)
        if (RelayRefresher.needsAccountSignIn) {
            throw IOException("The QNAP relay needs your QNAP account again: Library › NAS FOLDER › REDO (with Wi-Fi off)")
        }
        val tried = routeNotes.toList().distinct().take(8)
        val hint = when {
            !isTailscale(s.remote) -> "\nFor a steady link away from home, put the NAS's Tailscale 100.x address in Away address."
            else -> "\nCheck the Tailscale app says Connected on this phone."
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
        val e = p.edit().putBoolean("useRemote", route == "remote").putBoolean("useRelay", route == "relay")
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
            // An expired relay answers with a web page instead of the NAS's JSON: find the route again.
            val t = body.trimStart()
            if (!t.startsWith("{") && !t.startsWith("[")) {
                if (attempt == 1) throw IOException("The NAS connection dropped (the QNAP relay may have expired). Try again")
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
     * A web page or a JSON message is never a song: it is an expired relay or a NAS error.
     * Refusing it keeps it out of the cache, and the next try finds the route again.
     */
    fun isSongContentType(type: String?): Boolean {
        val t = type?.lowercase() ?: return true
        val bad = t.startsWith("text/") || t.contains("json") || t.contains("html")
        if (bad) invalidate() // an ended session or an expired relay: sign in again / find the route
        return !bad
    }

    fun resolve(ctx: Context, spec: DataSpec): DataSpec {
        val path = spec.uri.path ?: throw IOException("Bad NAS address")
        val s = settings(ctx) ?: throw IOException("Not signed in to the NAS")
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
        val url = resolve(ctx, DataSpec(Uri.parse(trackUri(path)))).uri.toString()
        client(ctx).newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("NAS answered ${r.code}")
            if (!isSongContentType(r.header("Content-Type"))) throw IOException("The NAS connection dropped")
            val input = r.body?.byteStream() ?: return null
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
        return if (s.onRelay) "${s.name} · QNAP relay" else "${s.name} · ${s.activeHost}"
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
