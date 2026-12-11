package com.aramith.shadowamp.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.aramith.shadowamp.PlayerViewModel
import com.aramith.shadowamp.nas.Nas
import com.aramith.shadowamp.nas.PORTAL_HOSTS
import com.aramith.shadowamp.nas.isHomeAddress
import com.aramith.shadowamp.nas.relayBaseOf


@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NasRelayScreen(vm: PlayerViewModel) {
    var current by remember { mutableStateOf("") }
    var web by remember { mutableStateOf<WebView?>(null) }
    var pageGot by remember { mutableStateOf("") }
    // When the check fails, ask the page itself for the same thing, to compare with what the app got.
    androidx.compose.runtime.LaunchedEffect(vm.relayMessage) {
        val msg = vm.relayMessage ?: return@LaunchedEffect
        val base = msg.substringAfter("RELAY: ", "").substringBefore("\n").trim()
        if (base.isEmpty()) return@LaunchedEffect
        val w = web ?: return@LaunchedEffect
        pageGot = "PAGE: checking…"
        w.evaluateJavascript(
            "window.__sa='…';fetch('" + base + "/cgi-bin/authLogin.cgi',{credentials:'include'})" +
                ".then(r=>r.text().then(t=>{window.__sa=r.status+' '+t.replace(/\\s+/g,' ').slice(0,160)}))" +
                ".catch(e=>{window.__sa='ERROR '+e});", null
        )
        kotlinx.coroutines.delay(4000)
        w.evaluateJavascript("String(window.__sa)") { v -> pageGot = "PAGE GOT: " + v.trim('"') }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScreenHeader("AWAY ACCESS") { vm.nasScreen = "browse" }
        T(
            "Sign in with your QNAP account (your myQNAPcloud email). When your NAS page appears, ShadowAmp saves the route. " +
                "You don't need to sign in to the NAS here.",
            12.sp, Pal.Muted, maxLines = 4
        )
        vm.relayMessage?.let { T(it, 12.sp, Pal.Magenta, maxLines = 12) }
        if (pageGot.isNotEmpty()) T(pageGot, 12.sp, Pal.Cyan, maxLines = 6)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        settings.userAgentString = Nas.DESKTOP_UA
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                if (isHomeAddress(Uri.parse(url).host ?: "")) {
                                    vm.relayHint("You're on home Wi-Fi, so QNAP sent you to the home address. Turn Wi-Fi off and try again.")
                                }
                            }
                            override fun onPageFinished(view: WebView, url: String) {
                                current = url
                                CookieManager.getInstance().flush()
                                relayBaseOf(url)?.let { vm.relayFound(it) }
                            }
                        }
                        val target = vm.nasSmartUrl.trim().let { if (it.startsWith("http")) it else "https://$it" }
                        loadUrl(target)
                        web = this
                    }
                }
            )
        }
        T(Uri.parse(current).host ?: "LOADING…", 14.sp, Pal.Muted, lcd = true)
        Bevel(
            {
                val base = relayBaseOf(current) ?: current.substringBefore("/cgi-bin").trimEnd('/')
                val h = Uri.parse(base).host ?: ""
                if (isHomeAddress(h)) vm.relayHint("That's your home address. Turn Wi-Fi off and try again, so QNAP uses its relay.")
                else if (base.startsWith("https://") && h !in PORTAL_HOSTS) vm.relayFound(base, force = true)
            },
            Modifier.fillMaxWidth().height(46.dp).padding(bottom = 6.dp)
        ) {
            T(if (vm.relayBusy) "CHECKING…" else "MY NAS PAGE IS SHOWING", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
        }
    }
}
