@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.nas.NasCache
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** On the phone: answers the watch (remote control commands, and songs for "play on watch"). */
class PhoneLinkService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WatchLink.CMD) {
            PhoneRemote.command(applicationContext, event.sourceNodeId, String(event.data, Charsets.UTF_8))
        }
    }

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        if (channel.path == WatchLink.STREAM) PhoneStreamer.serve(applicationContext, channel)
    }
}

/** The phone side of "Phone remote": runs the watch's commands and tells it what's playing. */
object PhoneRemote {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var controller: MediaController? = null
    private var future: ListenableFuture<MediaController>? = null
    private val pending = ArrayList<(MediaController) -> Unit>()
    private var watchNode: String? = null
    private var subscribedUntil = 0L
    private var lastQueueSig = ""
    private var ticking = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = stateSoon()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (System.currentTimeMillis() > subscribedUntil) {
                ticking = false
                return
            }
            sendState(false)
            main.postDelayed(this, if (controller?.isPlaying == true) 1000L else 4000L)
        }
    }

    private val stateNow = Runnable { sendState(false) }

    private fun stateSoon() {
        if (System.currentTimeMillis() > subscribedUntil) return
        main.removeCallbacks(stateNow)
        main.postDelayed(stateNow, 150)
    }

    fun command(ctx: Context, node: String, json: String) {
        main.post {
            app = ctx.applicationContext
            watchNode = node
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            withController { c -> handle(c, o) }
        }
    }

    /** A command from the phone itself (the home screen widget). */
    fun local(ctx: Context, json: String) {
        main.post {
            app = ctx.applicationContext
            val o = runCatching { JSONObject(json) }.getOrNull() ?: return@post
            withController { c -> handle(c, o) }
        }
    }

    private fun withController(block: (MediaController) -> Unit) {
        controller?.let {
            if (it.isConnected) {
                block(it)
                return
            }
            it.release()
            controller = null
        }
        pending.add(block)
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val f = MediaController.Builder(app, token).buildAsync()
        future = f
        f.addListener({
            future = null
            val c = runCatching { f.get() }.getOrNull()
            if (c == null) {
                pending.clear()
                return@addListener
            }
            controller = c
            c.addListener(listener)
            restoreIfEmpty(c)
            val todo = pending.toList()
            pending.clear()
            todo.forEach { it(c) }
        }, ContextCompat.getMainExecutor(app))
    }

    /** The phone app isn't playing anything yet: load its saved playlist, as opening the app would. */
    private fun restoreIfEmpty(c: MediaController) {
        if (c.mediaItemCount > 0) return
        val prefs = app.getSharedPreferences("shadowamp", Context.MODE_PRIVATE)
        val byUri = Library.loadTracks(app).associateBy { it.uri }
        val saved = runCatching {
            val arr = JSONArray(java.io.File(app.filesDir, "queue.json").readText())
            List(arr.length()) { arr.getString(it) }.mapNotNull { byUri[it] }
        }.getOrNull().orEmpty()
        if (saved.isEmpty()) return
        val items = saved.map { t ->
            MediaItem.Builder().setMediaId(t.uri).setUri(t.uri)
                .setMediaMetadata(
                    MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist.ifBlank { null }).setDisplayTitle(t.display)
                        .setExtras(android.os.Bundle().apply { if (t.durationMs > 0) putLong("dur", t.durationMs) }).build()
                ).build()
        }
        val idx = prefs.getInt("qIndex", 0).coerceIn(0, items.size - 1)
        c.setMediaItems(items, idx, prefs.getLong("qPos", 0L))
        c.shuffleModeEnabled = prefs.getBoolean("shuffle", false)
        c.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_ALL)
        c.prepare()
    }

    private fun play(c: MediaController) {
        if (c.mediaItemCount == 0) return
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        if (c.playbackState == Player.STATE_ENDED) c.seekTo(0, 0)
        c.play()
    }

    private fun handle(c: MediaController, o: JSONObject) {
        val prefs = app.getSharedPreferences("shadowamp", Context.MODE_PRIVATE)
        when (o.optString("c")) {
            "sub" -> {
                subscribedUntil = System.currentTimeMillis() + 45_000
                if (o.optBoolean("full")) lastQueueSig = ""
                if (!ticking) {
                    ticking = true
                    main.post(tick)
                }
            }
            "toggle" -> if (c.isPlaying) c.pause() else play(c)
            "pause" -> c.pause()
            "next" -> if (c.hasNextMediaItem()) c.seekToNextMediaItem()
            "prev" -> if (c.hasPreviousMediaItem() && c.currentPosition < 4000) c.seekToPreviousMediaItem() else c.seekTo(0)
            "seek" -> c.seekTo(o.optLong("ms"))
            "index" -> {
                val i = o.optInt("i", -1)
                if (i in 0 until c.mediaItemCount) {
                    c.seekTo(i, 0)
                    play(c)
                }
            }
            "shuffle" -> {
                c.shuffleModeEnabled = !c.shuffleModeEnabled
                prefs.edit().putBoolean("shuffle", c.shuffleModeEnabled).apply()
            }
            "repeat" -> {
                c.repeatMode = when (c.repeatMode) {
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                    else -> Player.REPEAT_MODE_ALL
                }
                prefs.edit().putInt("repeat", c.repeatMode).apply()
            }
            "vol" -> {
                val am = app.getSystemService(AudioManager::class.java)
                am?.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (o.optInt("d") > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0
                )
            }
            "eqOn" -> { AudioFx.eqOn = !AudioFx.eqOn; fxChanged() }
            "eqAuto" -> { AudioFx.autoPreamp = !AudioFx.autoPreamp; fxChanged() }
            "preset" -> {
                val name = o.optString("name")
                PlayerViewModel.PRESETS[name]?.let {
                    AudioFx.bands = it.copyOf()
                    prefs.edit().putString("preset", name).apply()
                    fxChanged()
                }
            }
            "band" -> {
                val i = o.optInt("i", -1)
                if (i in 0 until 10) {
                    val b = AudioFx.bands.copyOf()
                    b[i] = o.optDouble("v", 0.0).toFloat().coerceIn(-12f, 12f)
                    AudioFx.bands = b
                    prefs.edit().putString("preset", "").apply()
                    fxChanged()
                }
            }
        }
        stateSoon()
    }

    private fun fxChanged() {
        AudioFx.changed()
        AudioFx.save(app)
    }

    private fun sendState(@Suppress("UNUSED_PARAMETER") full: Boolean) {
        val c = controller ?: return
        val node = watchNode ?: return
        if (!c.isConnected) return
        val am = app.getSystemService(AudioManager::class.java)
        val prefs = app.getSharedPreferences("shadowamp", Context.MODE_PRIVATE)
        val item = c.currentMediaItem
        val title = item?.mediaMetadata?.displayTitle?.toString() ?: item?.mediaMetadata?.title?.toString()
        val dur = c.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it }
        val o = JSONObject()
            .put("playing", c.isPlaying)
            .put("pos", c.currentPosition.coerceAtLeast(0L))
            .put("dur", dur)
            .put("idx", if (c.mediaItemCount == 0) -1 else c.currentMediaItemIndex)
            .put("n", c.mediaItemCount)
            .put("title", title ?: "")
            .put("shuffle", c.shuffleModeEnabled)
            .put("repeat", c.repeatMode)
            .put("vol", am?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0)
            .put("volMax", am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15)
            .put("eqOn", AudioFx.eqOn)
            .put("eqAuto", AudioFx.autoPreamp)
            .put("preset", prefs.getString("preset", "FLAT") ?: "")
            .put("bands", JSONArray(AudioFx.bands.map { it.toDouble() }))
            .put("err", c.playerError?.let { it.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ') } ?: "")
        Wearable.getMessageClient(app).sendMessage(node, WatchLink.STATE, o.toString().toByteArray(Charsets.UTF_8))
        sendQueueIfChanged(c)
    }

    private fun sendQueueIfChanged(c: MediaController) {
        val n = c.mediaItemCount
        val sig = if (n == 0) "0" else "$n|${c.getMediaItemAt(0).mediaId}|${c.getMediaItemAt(n - 1).mediaId}"
        if (sig == lastQueueSig) return
        lastQueueSig = sig
        val arr = JSONArray()
        for (i in 0 until n) {
            val m = c.getMediaItemAt(i).mediaMetadata
            arr.put((m.displayTitle ?: m.title ?: "").toString())
        }
        val req = PutDataMapRequest.create(WatchLink.QUEUE).apply {
            dataMap.putAsset("payload", Asset.createFromBytes(arr.toString().toByteArray(Charsets.UTF_8)))
            dataMap.putLong("t", System.currentTimeMillis())
        }.asPutDataRequest().setUrgent()
        Wearable.getDataClient(app).putDataItem(req)
    }
}

/** The phone side of "Play on watch": sends the watch a song, fetched as the phone app would fetch it. */
object PhoneStreamer {
    fun serve(ctx: Context, channel: ChannelClient.Channel) {
        thread(name = "watch-stream") {
            val cc = Wearable.getChannelClient(ctx)
            var out: DataOutputStream? = null
            var input: InputStream? = null
            val ds = NasCache.factory(ctx).createDataSource()
            try {
                val inp = Tasks.await(cc.getInputStream(channel), 15, TimeUnit.SECONDS)
                input = inp
                val o2 = DataOutputStream(Tasks.await(cc.getOutputStream(channel), 15, TimeUnit.SECONDS).buffered(64 * 1024))
                out = o2
                val header = readLine(inp)
                val o = JSONObject(header)
                val len = o.optLong("len", C.LENGTH_UNSET.toLong())
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(o.getString("uri")))
                    .setPosition(o.optLong("pos", 0L))
                    .setLength(if (len > 0) len else C.LENGTH_UNSET.toLong())
                    .build()
                val total = try {
                    ds.open(spec)
                } catch (e: Exception) {
                    o2.writeByte(1)
                    o2.writeUTF((e.message ?: e.javaClass.simpleName).take(200))
                    o2.flush()
                    return@thread
                }
                o2.writeByte(0)
                o2.writeLong(total)
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    o2.write(buf, 0, n)
                }
                o2.flush()
            } catch (e: Exception) {
                // The watch moved on (skipped, seeked or went out of range): nothing to do.
            } finally {
                runCatching { ds.close() }
                runCatching { out?.close() }
                runCatching { input?.close() }
                runCatching { cc.close(channel) }
            }
        }
    }

    private fun readLine(input: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c == -1 || c == '\n'.code) break
            b.write(c)
            if (b.size() > 16_000) break
        }
        return b.toString("UTF-8")
    }
}
