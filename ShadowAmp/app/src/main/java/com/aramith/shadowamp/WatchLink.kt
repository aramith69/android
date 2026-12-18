@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * The watch running off the phone app, over the Wear OS link:
 * - "Phone remote": the watch shows and controls what the phone is playing.
 * - "Play on watch": the watch plays, and the phone fetches each song from the NAS for it
 *   (so the watch gets in wherever the phone can: at home or through the away address).
 */
object WatchLink {
    const val CMD = "/shadowamp/remote/cmd"
    const val STATE = "/shadowamp/remote/state"
    const val QUEUE = "/shadowamp/remote/queue"
    const val STREAM = "/shadowamp/stream"

    const val MODE_REMOTE = "remote"
    const val MODE_WATCH = "watch"

    fun mode(ctx: Context): String =
        ctx.getSharedPreferences("shadowamp", Context.MODE_PRIVATE).getString("watchMode", MODE_REMOTE) ?: MODE_REMOTE

    fun setMode(ctx: Context, mode: String) {
        ctx.getSharedPreferences("shadowamp", Context.MODE_PRIVATE).edit().putString("watchMode", mode).apply()
    }

    @Volatile private var node: String? = null
    @Volatile private var nodeAt = 0L

    /** The paired phone, if it's connected. Blocking: call off the main thread. */
    fun phoneNode(ctx: Context): String? {
        val now = System.currentTimeMillis()
        if (node != null && now - nodeAt < 30_000) return node
        val nodes = runCatching { Tasks.await(Wearable.getNodeClient(ctx).connectedNodes, 5, TimeUnit.SECONDS) }.getOrNull()
        node = (nodes?.firstOrNull { it.isNearby } ?: nodes?.firstOrNull())?.id
        nodeAt = now
        return node
    }

    fun forgetNode() {
        node = null
    }

    /** On the watch: should this song come through the phone? */
    fun streamViaPhone(ctx: Context, uri: Uri): Boolean {
        if (!BuildConfig.IS_WATCH) return false
        if (uri.scheme == "content") return phoneNode(ctx) != null // a song stored on the phone itself
        return mode(ctx) == MODE_WATCH && phoneNode(ctx) != null
    }
}

/** On the watch: reads a song through the phone (the phone fetches it from the NAS or its own storage). */
class PhoneStreamDataSource(private val ctx: Context) : BaseDataSource(true) {
    private var channel: ChannelClient.Channel? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var uri: Uri? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val node = WatchLink.phoneNode(ctx) ?: throw IOException("The phone isn't connected")
        val cc = Wearable.getChannelClient(ctx)
        try {
            val ch = Tasks.await(cc.openChannel(node, WatchLink.STREAM), 15, TimeUnit.SECONDS)
            channel = ch
            val out = Tasks.await(cc.getOutputStream(ch), 15, TimeUnit.SECONDS)
            output = out
            val header = JSONObject()
                .put("uri", dataSpec.uri.toString())
                .put("pos", dataSpec.position)
                .put("len", dataSpec.length)
                .toString() + "\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            out.flush()
            val inp = DataInputStream(BufferedInputStream(Tasks.await(cc.getInputStream(ch), 15, TimeUnit.SECONDS), 64 * 1024))
            input = inp
            if (inp.readByte().toInt() != 0) throw IOException("Phone: " + inp.readUTF())
            remaining = inp.readLong()
        } catch (e: IOException) {
            WatchLink.forgetNode()
            throw e
        } catch (e: Exception) {
            WatchLink.forgetNode()
            throw IOException("Couldn't get the song through the phone: ${e.message ?: e.javaClass.simpleName}", e)
        }
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val want = if (remaining == C.LENGTH_UNSET.toLong()) length else min(remaining, length.toLong()).toInt()
        val n = input?.read(buffer, offset, want) ?: throw IOException("Not open")
        if (n == -1) {
            if (remaining != C.LENGTH_UNSET.toLong()) throw IOException("The phone stopped sending the song")
            return C.RESULT_END_OF_INPUT
        }
        if (remaining != C.LENGTH_UNSET.toLong()) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        runCatching { input?.close() }
        runCatching { output?.close() }
        channel?.let { ch -> runCatching { Wearable.getChannelClient(ctx).close(ch) } }
        input = null
        output = null
        channel = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
