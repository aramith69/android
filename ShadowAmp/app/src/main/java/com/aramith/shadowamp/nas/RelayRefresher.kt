package com.aramith.shadowamp.nas

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.aramith.shadowamp.BuildConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** QNAP's own pages, used to sign in with the QNAP account and find the SmartURL relay. */
val PORTAL_HOSTS = setOf("qlink.to", "www.myqnapcloud.com", "myqnapcloud.com", "account.qnap.com", "static.myqnapcloud.com")

/** A home-network address (192.168.x.x, 10.x.x.x, 172.16-31.x.x, *.local): not the relay. */
fun isHomeAddress(host: String): Boolean {
    if (host.endsWith(".local") || host == "localhost") return true
    val p = host.split('.').mapNotNull { it.toIntOrNull() }
    if (p.size != 4) return false
    return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || p[0] == 127
}

/** Where the NAS's own pages start on the relay, if this page is one of them. */
fun relayBaseOf(url: String): String? {
    val host = Uri.parse(url).host ?: return null
    if (host in PORTAL_HOSTS || !url.startsWith("https://") || isHomeAddress(host)) return null
    val i = url.indexOf("/cgi-bin")
    return if (i > 0) url.substring(0, i) else null
}

/**
 * The relay route only lasts a while. This opens the SmartURL again in a hidden browser:
 * while the QNAP account sign-in is still remembered, QNAP hands out a fresh relay route.
 */
object RelayRefresher {
    @Volatile private var lastTry = 0L
    @Volatile var needsAccountSignIn = false

    /** Blocking (up to ~40 s). Never call on the main thread. Returns true if a fresh route was saved. */
    fun refresh(ctx: Context): Boolean {
        if (BuildConfig.IS_WATCH || Looper.myLooper() == Looper.getMainLooper()) return false
        val smart = Nas.smartUrl(ctx) ?: return false
        val now = System.currentTimeMillis()
        if (now - lastTry < 60_000) return false
        lastTry = now
        val app = ctx.applicationContext
        val latch = CountDownLatch(1)
        var found: String? = null
        var sawSignIn = false
        var web: WebView? = null
        val main = Handler(Looper.getMainLooper())
        main.post {
            try {
                val w = WebView(app)
                web = w
                w.settings.javaScriptEnabled = true
                w.settings.domStorageEnabled = true
                w.settings.userAgentString = Nas.DESKTOP_UA
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
                w.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (Uri.parse(url).host == "account.qnap.com" && url.contains("signin")) {
                            sawSignIn = true
                            latch.countDown()
                            return
                        }
                        // On home Wi-Fi QNAP sends us to the home address, which the VPN blocks: stop at once.
                        if (isHomeAddress(Uri.parse(url).host ?: "")) {
                            latch.countDown()
                            return
                        }
                        relayBaseOf(url)?.let {
                            found = it
                            latch.countDown()
                        }
                    }
                }
                w.loadUrl(if (smart.startsWith("http")) smart else "https://$smart")
            } catch (e: Exception) {
                latch.countDown()
            }
        }
        latch.await(25, TimeUnit.SECONDS)
        main.post {
            web?.stopLoading()
            web?.destroy()
        }
        val base = found
        if (base == null) {
            if (sawSignIn) needsAccountSignIn = true
            return false
        }
        CookieManager.getInstance().flush()
        Nas.saveRelay(app, base, runCatching { CookieManager.getInstance().getCookie(base) }.getOrNull())
        needsAccountSignIn = false
        return true
    }
}
