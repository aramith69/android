package com.aramith.shadowamp

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.nas.Nas
import kotlin.math.max

/**
 * The ShadowAmp home screen widget (phone and tablet). The playback service calls [update]
 * whenever something changes and every few seconds while playing. The clocks are Chronometers,
 * which the home screen counts itself, so the time is exact to the second.
 */
object WidgetUpdater {
    const val ACTION = "com.aramith.shadowamp.WIDGET"
    const val EXTRA = "cmd"
    const val EXTRA_INDEX = "i"
    private const val PREFS = "widget"
    /** The phone app's receiver for the widget (declared only in the phone build). */
    private const val PROVIDER = "com.aramith.shadowamp.ShadowWidget"

    data class Next(val index: Int, val title: String, val durMs: Long)

    data class Now(
        val title: String,
        val artist: String,
        val playing: Boolean,
        val posMs: Long,
        val durMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
        val upNext: List<Next>,
        val kbps: Int = 0,
        val khz: Int = 0,
        val stereo: Boolean = true
    )

    @Volatile private var known: Boolean? = null
    @Volatile private var knownAt = 0L

    /** Whether any ShadowAmp widget is on a home screen (checked at most once a minute). */
    fun hasWidgets(ctx: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        known?.let { if (now - knownAt < 60_000) return it }
        val ids = runCatching {
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx.packageName, PROVIDER))
        }.getOrNull()
        known = ids != null && ids.isNotEmpty()
        knownAt = now
        return known == true
    }

    /** Forget the cached answer (a widget was just added or removed). */
    fun widgetsChanged() {
        known = null
    }

    private fun durOf(m: androidx.media3.common.MediaMetadata): Long = m.extras?.getLong("dur", 0L) ?: 0L

    /** Called by the playback service on every change. */
    fun update(ctx: Context, p: Player) {
        if (BuildConfig.IS_WATCH || !hasWidgets(ctx)) return
        val md = p.currentMediaItem?.mediaMetadata
        val upNext = ArrayList<Next>()
        val tl = p.currentTimeline
        if (!tl.isEmpty && p.currentMediaItemIndex in 0 until tl.windowCount) {
            var i = p.currentMediaItemIndex
            val window = Timeline.Window()
            while (upNext.size < 4) {
                i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
                if (i == C.INDEX_UNSET) break
                tl.getWindow(i, window)
                val m = window.mediaItem.mediaMetadata
                upNext.add(Next(i, (m.displayTitle ?: m.title ?: "").toString(), durOf(m)))
            }
        }
        val fmt = (p as? ExoPlayer)?.audioFormat
        val now = Now(
            title = (md?.title ?: md?.displayTitle ?: "").toString(),
            artist = (md?.artist ?: "").toString(),
            playing = p.isPlaying,
            posMs = p.currentPosition.coerceAtLeast(0L),
            durMs = p.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it },
            shuffle = p.shuffleModeEnabled,
            repeat = p.repeatMode,
            upNext = upNext,
            kbps = fmt?.bitrate?.takeIf { it > 0 }?.let { it / 1000 } ?: 0,
            khz = fmt?.sampleRate?.takeIf { it > 0 }?.let { it / 1000 } ?: 0,
            stereo = (fmt?.channelCount ?: 2) >= 2
        )
        // Remember the song, so the widget still shows it after the app has closed.
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", now.title).putString("artist", now.artist)
            .putLong("pos", now.posMs).putLong("dur", now.durMs)
            .putBoolean("shuffle", now.shuffle).putInt("repeat", now.repeat)
            .putString("next", now.upNext.joinToString("\n") { "${it.index}\t${it.durMs}\t${it.title.replace('\n', ' ').replace('\t', ' ')}" })
            .apply()
        push(ctx, now)
    }

    /** The last song the widget showed (paused), for when the app isn't running. */
    fun saved(ctx: Context): Now {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = (p.getString("next", "") ?: "").split("\n").mapNotNull { line ->
            val parts = line.split("\t", limit = 3)
            val idx = parts.getOrNull(0)?.toIntOrNull()
            if (parts.size < 3 || idx == null) null else Next(idx, parts[2], parts[1].toLongOrNull() ?: 0L)
        }
        return Now(
            p.getString("title", "") ?: "", p.getString("artist", "") ?: "", false,
            p.getLong("pos", 0L), p.getLong("dur", 0L), p.getBoolean("shuffle", false),
            p.getInt("repeat", Player.REPEAT_MODE_ALL), next
        )
    }

    fun push(ctx: Context, now: Now) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx.packageName, PROVIDER)) }.getOrNull() ?: return
        if (ids.isEmpty()) return
        // The visualiser pictures, drawn once for all widgets.
        val vizSmall = viz(ctx, 8, 42, 42, now.playing, smallLevels)
        val vizLarge = viz(ctx, 24, 260, 40, now.playing, largeLevels)
        for (id in ids) {
            val views = if (Build.VERSION.SDK_INT >= 31) {
                // The home screen picks the layout that fits the size the widget is set to.
                RemoteViews(
                    mapOf(
                        SizeF(100f, 40f) to build(ctx, R.layout.widget_small, now, null),
                        SizeF(250f, 100f) to build(ctx, R.layout.widget_medium, now, vizSmall),
                        SizeF(250f, 320f) to build(ctx, R.layout.widget_large, now, vizLarge)
                    )
                )
            } else {
                val opts = mgr.getAppWidgetOptions(id)
                val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
                val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
                when {
                    w < 200 -> build(ctx, R.layout.widget_small, now, null)
                    h >= 320 -> build(ctx, R.layout.widget_large, now, vizLarge)
                    else -> build(ctx, R.layout.widget_medium, now, vizSmall)
                }
            }
            runCatching { mgr.updateAppWidget(id, views) }
        }
    }

    private val smallLevels = FloatArray(8)
    private val largeLevels = FloatArray(24)

    /** A still picture of the visualiser: segmented bars, cyan to magenta. */
    private fun viz(ctx: Context, bars: Int, wDp: Int, hDp: Int, playing: Boolean, levels: FloatArray): Bitmap {
        val d = ctx.resources.displayMetrics.density.coerceAtMost(2f)
        val w = (wDp * d).toInt().coerceAtLeast(1)
        val h = (hDp * d).toInt().coerceAtLeast(1)
        if (playing) AudioFx.spectrum(levels, true) else levels.fill(0f)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, h.toFloat(), 0f, 0f,
            intArrayOf(0xFF00E5FF.toInt(), 0xFF6A7BFF.toInt(), 0xFFFF2BD6.toInt()), null, Shader.TileMode.CLAMP
        )
        val gap = max(1f, 2f * d)
        val bw = (w - gap * (bars - 1)) / bars
        val seg = 3f * d
        val segGap = 1f * d
        for (i in 0 until bars) {
            val x = i * (bw + gap)
            val bh = max(2f * d, levels[i] * h)
            var y = h.toFloat()
            while (y > h - bh) {
                val top = max(h - bh, y - seg)
                c.drawRect(x, top, x + bw, y, paint)
                y -= seg + segGap
            }
        }
        return bmp
    }

    private fun fmt(ms: Long): String = Library.formatTime(ms)

    private fun build(ctx: Context, layout: Int, n: Now, viz: Bitmap?): RemoteViews {
        val v = RemoteViews(ctx.packageName, layout)
        val hasSong = n.title.isNotBlank()
        v.setTextViewText(R.id.w_title, if (hasSong) n.title else "ShadowAmp")
        v.setTextViewText(R.id.w_artist, if (hasSong) n.artist.ifBlank { " " } else "Tap play to carry on")

        // Exact running time: the Chronometer counts from (now - position) while playing.
        val nowClock = SystemClock.elapsedRealtime()
        v.setChronometer(R.id.w_time, nowClock - n.posMs, null, n.playing)

        v.setImageViewResource(R.id.w_play_icon, if (n.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
        v.setContentDescription(R.id.w_play, if (n.playing) "Pause" else "Play")
        v.setOnClickPendingIntent(R.id.w_play, cmd(ctx, "toggle", 1))

        if (layout != R.layout.widget_small) {
            v.setTextViewText(R.id.w_state, if (n.playing) "▶" else "II")
            // Time left, counting down by itself.
            if (n.durMs > 0) {
                v.setViewVisibility(R.id.w_left, View.VISIBLE)
                v.setChronometer(R.id.w_left, nowClock + (n.durMs - n.posMs).coerceAtLeast(0L), "-%s", n.playing)
                v.setChronometerCountDown(R.id.w_left, true)
            } else {
                v.setViewVisibility(R.id.w_left, View.GONE)
            }
            if (viz != null) v.setImageViewBitmap(R.id.w_viz, viz)
            v.setProgressBar(R.id.w_progress, 1000, if (n.durMs > 0) (n.posMs * 1000 / n.durMs).toInt().coerceIn(0, 1000) else 0, false)
            v.setTextViewText(R.id.w_total, if (n.durMs > 0) fmt(n.durMs) else "--:--")
            v.setOnClickPendingIntent(R.id.w_prev, cmd(ctx, "prev", 2))
            v.setOnClickPendingIntent(R.id.w_next, cmd(ctx, "next", 3))
            v.setOnClickPendingIntent(R.id.w_shuffle, cmd(ctx, "shuffle", 4))
            v.setOnClickPendingIntent(R.id.w_repeat, cmd(ctx, "repeat", 5))
            v.setImageViewResource(R.id.w_shuffle_led, if (n.shuffle) R.drawable.w_led_on else R.drawable.w_led_off)
            v.setTextColor(R.id.w_shuffle_text, if (n.shuffle) 0xFF00E5FF.toInt() else 0xFF7A7588.toInt())
            v.setImageViewResource(
                R.id.w_repeat_led,
                when (n.repeat) {
                    Player.REPEAT_MODE_ONE -> R.drawable.w_led_pink
                    Player.REPEAT_MODE_ALL -> R.drawable.w_led_on
                    else -> R.drawable.w_led_off
                }
            )
            v.setTextViewText(R.id.w_repeat_text, if (n.repeat == Player.REPEAT_MODE_ONE) "REP 1" else "REP")
            v.setTextColor(
                R.id.w_repeat_text,
                when (n.repeat) {
                    Player.REPEAT_MODE_ONE -> 0xFFFF2BD6.toInt()
                    Player.REPEAT_MODE_ALL -> 0xFF00E5FF.toInt()
                    else -> 0xFF7A7588.toInt()
                }
            )
        }
        if (layout == R.layout.widget_large) {
            v.setChronometer(R.id.w_elapsed, nowClock - n.posMs, null, n.playing)
            v.setTextViewText(R.id.w_kbps, (if (n.kbps > 0) "${n.kbps}" else "---") + " KBPS")
            v.setTextViewText(R.id.w_khz, (if (n.khz > 0) "${n.khz}" else "--") + " KHZ")
            v.setTextViewText(R.id.w_stereo, if (n.stereo) "STEREO" else "MONO")
            v.setViewVisibility(R.id.w_eq, if (AudioFx.eqOn) View.VISIBLE else View.GONE)
            val rows = listOf(
                Triple(R.id.w_up1, R.id.w_up1_title, R.id.w_up1_dur),
                Triple(R.id.w_up2, R.id.w_up2_title, R.id.w_up2_dur),
                Triple(R.id.w_up3, R.id.w_up3_title, R.id.w_up3_dur),
                Triple(R.id.w_up4, R.id.w_up4_title, R.id.w_up4_dur)
            )
            rows.forEachIndexed { k, (row, title, dur) ->
                val t = n.upNext.getOrNull(k)
                v.setViewVisibility(row, if (t == null) View.GONE else View.VISIBLE)
                if (t != null) {
                    v.setTextViewText(title, t.title)
                    v.setTextViewText(dur, if (t.durMs > 0) fmt(t.durMs) else "")
                    v.setOnClickPendingIntent(row, cmd(ctx, "index", 20 + k, t.index))
                }
            }
            v.setViewVisibility(R.id.w_up_empty, if (n.upNext.isEmpty()) View.VISIBLE else View.GONE)
            val label = runCatching { Nas.activeLabel(ctx) }.getOrDefault("").ifBlank { "THIS PHONE" }
            v.setTextViewText(R.id.w_status, label.uppercase())
            v.setTextViewText(R.id.w_build, "BUILD " + (BuildConfig.VERSION_CODE - 100))
        }

        // Tapping the song opens the app.
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { launch ->
            val open = PendingIntent.getActivity(ctx, 10, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.w_info, open)
        }
        return v
    }

    private fun cmd(ctx: Context, c: String, code: Int, index: Int = -1): PendingIntent {
        val i = Intent(ACTION).setClassName(ctx.packageName, PROVIDER).putExtra(EXTRA, c)
        if (index >= 0) i.putExtra(EXTRA_INDEX, index)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
