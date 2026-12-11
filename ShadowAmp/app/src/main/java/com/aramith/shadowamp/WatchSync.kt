package com.aramith.shadowamp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.nas.Nas
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.json.JSONObject
import java.io.File

/**
 * Phone → watch: the NAS sign-in, folders, song list, playlist and EQ, sent in one go
 * over the Wear OS connection (which Google encrypts between the paired devices).
 */
object WatchSync {
    const val PATH = "/shadowamp/settings"

    private val _updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** Fires on the watch when new settings arrive from the phone. */
    val updates = _updates.asSharedFlow()

    /** Names of watches paired with this phone. Blocking: call off the main thread. */
    fun watches(ctx: Context): List<String> = try {
        Tasks.await(Wearable.getNodeClient(ctx).connectedNodes).map { it.displayName }
    } catch (e: Exception) {
        emptyList()
    }

    /** Sends everything to the watch. Blocking: call off the main thread. */
    fun send(ctx: Context): String {
        val nodes = watches(ctx)
        if (nodes.isEmpty()) return "NO WATCH CONNECTED · CHECK THE GALAXY WEARABLE APP"
        val prefs = ctx.getSharedPreferences("shadowamp", Context.MODE_PRIVATE)
        val fx = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE)
        val o = JSONObject()
        o.put("nas", Nas.exportForWatch(ctx))
        o.put("folders", prefs.getString("folders", "[]"))
        o.put("tracks", runCatching { File(ctx.filesDir, "library.json").readText() }.getOrDefault("[]"))
        o.put("queue", runCatching { File(ctx.filesDir, "queue.json").readText() }.getOrDefault("[]"))
        o.put("prefs", JSONObject()
            .put("shuffle", prefs.getBoolean("shuffle", false))
            .put("repeat", prefs.getInt("repeat", 2))
            .put("preset", prefs.getString("preset", "FLAT"))
            .put("subfolders", prefs.getBoolean("subfolders", true))
            .put("skipShort", prefs.getBoolean("skipShort", true)))
        o.put("fx", JSONObject()
            .put("on", fx.getBoolean("on", true)).put("auto", fx.getBoolean("auto", false))
            .put("pre", fx.getFloat("pre", 0f).toDouble())
            .put("bands", org.json.JSONArray((0 until 10).map { fx.getFloat("b$it", 0f).toDouble() }))
            .put("bal", fx.getFloat("bal", 0f).toDouble()).put("rg", fx.getBoolean("rg", true)).put("xf", fx.getInt("xf", 0)))
        o.put("sentAt", System.currentTimeMillis())

        val req = PutDataMapRequest.create(PATH).apply {
            dataMap.putAsset("payload", Asset.createFromBytes(o.toString().toByteArray(Charsets.UTF_8)))
            dataMap.putLong("t", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        return try {
            Tasks.await(Wearable.getDataClient(ctx).putDataItem(req))
            "SENT TO ${nodes.first().uppercase()}"
        } catch (e: Exception) {
            "COULDN'T SEND: ${e.message ?: "unknown error"}".uppercase()
        }
    }

    /** On the watch: store what the phone sent, then tell the app to reload. */
    fun apply(ctx: Context, json: String) {
        val o = JSONObject(json)
        o.optJSONObject("nas")?.let { Nas.importFromPhone(ctx, it) }
        val p = o.optJSONObject("prefs") ?: JSONObject()
        ctx.getSharedPreferences("shadowamp", Context.MODE_PRIVATE).edit()
            .putString("folders", o.optString("folders", "[]"))
            .putBoolean("shuffle", p.optBoolean("shuffle"))
            .putInt("repeat", p.optInt("repeat", 2))
            .putString("preset", p.optString("preset", "FLAT"))
            .putBoolean("subfolders", p.optBoolean("subfolders", true))
            .putBoolean("skipShort", p.optBoolean("skipShort", true))
            .putLong("fromPhoneAt", o.optLong("sentAt", System.currentTimeMillis()))
            .putInt("qIndex", 0).putLong("qPos", 0L)
            .commit()
        runCatching { File(ctx.filesDir, "library.json").writeText(o.optString("tracks", "[]")) }
        runCatching { File(ctx.filesDir, "queue.json").writeText(o.optString("queue", "[]")) }
        o.optJSONObject("fx")?.let { f ->
            val e = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE).edit()
                .putBoolean("on", f.optBoolean("on", true)).putBoolean("auto", f.optBoolean("auto"))
                .putFloat("pre", f.optDouble("pre", 0.0).toFloat())
                .putFloat("bal", f.optDouble("bal", 0.0).toFloat()).putBoolean("rg", f.optBoolean("rg", true))
                .putInt("xf", f.optInt("xf", 0))
            val bands = f.optJSONArray("bands")
            for (i in 0 until 10) e.putFloat("b$i", bands?.optDouble(i, 0.0)?.toFloat() ?: 0f)
            e.commit()
        }
        AudioFx.load(ctx)
        _updates.tryEmit(Unit)
    }
}

/**
 * On the watch, ask for its own Wi-Fi or LTE connection: the Bluetooth link to the phone
 * is too slow for streaming music and can't reach the home network.
 */
object WatchNet {
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start(ctx: Context) {
        if (!BuildConfig.IS_WATCH || callback != null) return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cm.bindProcessToNetwork(network)
                Nas.recheckRoute()
            }
            override fun onLost(network: Network) {
                cm.bindProcessToNetwork(null)
            }
        }
        runCatching { cm.requestNetwork(req, cb) }.onSuccess { callback = cb }
    }

    @Synchronized
    fun stop(ctx: Context) {
        val cb = callback ?: return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
        cm.bindProcessToNetwork(null)
        callback = null
    }
}
