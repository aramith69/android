package com.aramith.shadowamp

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

/** What the phone is playing, as it last told the watch. */
data class PhoneState(
    val playing: Boolean = false,
    val pos: Long = 0,
    val dur: Long = 0,
    val idx: Int = -1,
    val count: Int = 0,
    val title: String = "",
    val shuffle: Boolean = false,
    val repeat: Int = 2,
    val vol: Int = 0,
    val volMax: Int = 15,
    val eqOn: Boolean = true,
    val eqAuto: Boolean = false,
    val preset: String = "FLAT",
    val bands: List<Float> = List(10) { 0f },
    val err: String = ""
)

/** On the watch, in "Phone remote" mode: shows and controls ShadowAmp on the phone. */
object RemoteClient {
    private val main = Handler(Looper.getMainLooper())
    var state by mutableStateOf(PhoneState())
        private set
    /** When the phone last answered (0 = not yet). */
    var heardAt by mutableLongStateOf(0L)
        private set
    var noPhone by mutableStateOf(false)
        private set
    val titles = mutableStateListOf<String>()

    private val listener = MessageClient.OnMessageReceivedListener { e ->
        if (e.path != WatchLink.STATE) return@OnMessageReceivedListener
        val o = runCatching { JSONObject(String(e.data, Charsets.UTF_8)) }.getOrNull() ?: return@OnMessageReceivedListener
        val b = o.optJSONArray("bands")
        val s = PhoneState(
            o.optBoolean("playing"), o.optLong("pos"), o.optLong("dur"), o.optInt("idx", -1), o.optInt("n"),
            o.optString("title"), o.optBoolean("shuffle"), o.optInt("repeat", 2), o.optInt("vol"), o.optInt("volMax", 15),
            o.optBoolean("eqOn", true), o.optBoolean("eqAuto"), o.optString("preset"),
            List(10) { (b?.optDouble(it, 0.0) ?: 0.0).toFloat() }, o.optString("err")
        )
        main.post {
            state = s
            heardAt = System.currentTimeMillis()
            noPhone = false
        }
    }

    private var started = false

    fun start(ctx: Context) {
        if (started) return
        started = true
        Wearable.getMessageClient(ctx).addListener(listener)
        val saved = runCatching { File(ctx.filesDir, "phone-queue.json").readText() }.getOrNull()
        if (saved != null) applyQueue(saved)
    }

    fun stop(ctx: Context) {
        if (!started) return
        started = false
        Wearable.getMessageClient(ctx).removeListener(listener)
    }

    /** The phone's playlist (sent as a data item; see WatchSyncService). */
    fun applyQueue(json: String) {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return
        val list = List(arr.length()) { arr.optString(it) }
        main.post {
            titles.clear()
            titles.addAll(list)
        }
    }

    fun send(ctx: Context, o: JSONObject) {
        val app = ctx.applicationContext
        thread(name = "remote-cmd") {
            val node = WatchLink.phoneNode(app)
            if (node == null) {
                main.post { noPhone = true }
                return@thread
            }
            runCatching {
                Wearable.getMessageClient(app).sendMessage(node, WatchLink.CMD, o.toString().toByteArray(Charsets.UTF_8))
            }
        }
    }

    fun cmd(ctx: Context, c: String) = send(ctx, JSONObject().put("c", c))
}
