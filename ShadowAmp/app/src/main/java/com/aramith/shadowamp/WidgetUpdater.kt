package com.aramith.shadowamp

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.media3.common.C
import androidx.media3.common.Player

/**
 * The ShadowAmp home screen widget (phone and tablet). The playback service calls [update]
 * whenever something changes; the widget's own clock (a Chronometer) counts every second
 * by itself, so the time is exact without waking the app.
 */
object WidgetUpdater {
    const val ACTION = "com.aramith.shadowamp.WIDGET"
    const val EXTRA = "cmd"
    private const val PREFS = "widget"
    /** The phone app's receiver for the widget (declared only in the phone build). */
    private const val PROVIDER = "com.aramith.shadowamp.ShadowWidget"

    data class Now(
        val title: String,
        val artist: String,
        val playing: Boolean,
        val posMs: Long,
        val durMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
        val upNext: List<String>
    )

    /** Called by the playback service on every change. */
    fun update(ctx: Context, p: Player) {
        if (BuildConfig.IS_WATCH || !hasWidgets(ctx)) return
        val item = p.currentMediaItem
        val md = item?.mediaMetadata
        val upNext = ArrayList<String>()
        val tl = p.currentTimeline
        if (!tl.isEmpty && p.currentMediaItemIndex in 0 until tl.windowCount) {
            var i = p.currentMediaItemIndex
            val window = androidx.media3.common.Timeline.Window()
            while (upNext.size < 3) {
                i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
                if (i == C.INDEX_UNSET) break
                tl.getWindow(i, window)
                val m = window.mediaItem.mediaMetadata
                upNext.add((m.displayTitle ?: m.title ?: "").toString())
            }
        }
        val now = Now(
            title = (md?.title ?: md?.displayTitle ?: "").toString(),
            artist = (md?.artist ?: "").toString(),
            playing = p.isPlaying,
            posMs = p.currentPosition.coerceAtLeast(0L),
            durMs = p.duration.let { if (it == C.TIME_UNSET || it < 0) 0L else it },
            shuffle = p.shuffleModeEnabled,
            repeat = p.repeatMode,
            upNext = upNext
        )
        // Remember the song, so the widget still shows it after the app has closed.
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title", now.title).putString("artist", now.artist)
            .putLong("pos", now.posMs).putLong("dur", now.durMs)
            .putBoolean("shuffle", now.shuffle).putInt("repeat", now.repeat)
            .putString("next", now.upNext.joinToString("\n"))
            .apply()
        push(ctx, now)
    }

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

    /** Forget the cached answer (a widget was just added). */
    fun widgetsChanged() {
        known = null
    }

    /** The last song the widget showed (paused), for when the app isn't running. */
    fun saved(ctx: Context): Now {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Now(
            p.getString("title", "") ?: "", p.getString("artist", "") ?: "", false,
            p.getLong("pos", 0L), p.getLong("dur", 0L), p.getBoolean("shuffle", false),
            p.getInt("repeat", Player.REPEAT_MODE_ALL),
            (p.getString("next", "") ?: "").split("\n").filter { it.isNotBlank() }
        )
    }

    fun push(ctx: Context, now: Now) {
        val mgr = AppWidgetManager.getInstance(ctx) ?: return
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx.packageName, PROVIDER)) }.getOrNull() ?: return
        if (ids.isEmpty()) return
        for (id in ids) {
            val views = if (Build.VERSION.SDK_INT >= 31) {
                // The launcher picks the layout that fits the size the widget is set to.
                RemoteViews(
                    mapOf(
                        SizeF(100f, 40f) to build(ctx, R.layout.widget_small, now),
                        SizeF(250f, 100f) to build(ctx, R.layout.widget_medium, now),
                        SizeF(250f, 230f) to build(ctx, R.layout.widget_large, now)
                    )
                )
            } else {
                val opts = mgr.getAppWidgetOptions(id)
                val h = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
                val w = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
                val layout = when {
                    w < 200 -> R.layout.widget_small
                    h >= 230 -> R.layout.widget_large
                    else -> R.layout.widget_medium
                }
                build(ctx, layout, now)
            }
            runCatching { mgr.updateAppWidget(id, views) }
        }
    }

    private fun build(ctx: Context, layout: Int, n: Now): RemoteViews {
        val v = RemoteViews(ctx.packageName, layout)
        val hasSong = n.title.isNotBlank()
        v.setTextViewText(R.id.w_title, if (hasSong) n.title else "ShadowAmp")
        v.setTextViewText(R.id.w_artist, if (hasSong) n.artist.ifBlank { " " } else "Tap play to carry on")

        // Exact running time: the Chronometer counts from (now - position) while playing.
        val base = SystemClock.elapsedRealtime() - n.posMs
        v.setChronometer(R.id.w_time, base, null, n.playing)

        v.setImageViewResource(R.id.w_play_icon, if (n.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
        v.setContentDescription(R.id.w_play, if (n.playing) "Pause" else "Play")
        v.setOnClickPendingIntent(R.id.w_play, cmd(ctx, "toggle", 1))

        if (layout != R.layout.widget_small) {
            v.setProgressBar(R.id.w_progress, 1000, if (n.durMs > 0) (n.posMs * 1000 / n.durMs).toInt() else 0, false)
            v.setTextViewText(R.id.w_total, if (n.durMs > 0) Library.formatTime(n.durMs) else "--:--")
            v.setOnClickPendingIntent(R.id.w_prev, cmd(ctx, "prev", 2))
            v.setOnClickPendingIntent(R.id.w_next, cmd(ctx, "next", 3))
            v.setOnClickPendingIntent(R.id.w_shuffle, cmd(ctx, "shuffle", 4))
            v.setOnClickPendingIntent(R.id.w_repeat, cmd(ctx, "repeat", 5))
            v.setImageViewResource(R.id.w_shuffle_led, if (n.shuffle) R.drawable.w_led_on else R.drawable.w_led_off)
            v.setImageViewResource(
                R.id.w_repeat_led,
                when (n.repeat) {
                    Player.REPEAT_MODE_ONE -> R.drawable.w_led_pink
                    Player.REPEAT_MODE_ALL -> R.drawable.w_led_on
                    else -> R.drawable.w_led_off
                }
            )
            v.setTextViewText(R.id.w_repeat_text, if (n.repeat == Player.REPEAT_MODE_ONE) "REPEAT 1" else "REPEAT")
        }
        if (layout == R.layout.widget_large) {
            val rows = listOf(R.id.w_next1, R.id.w_next2, R.id.w_next3)
            rows.forEachIndexed { i, id ->
                val t = n.upNext.getOrNull(i)
                v.setViewVisibility(id, if (t == null) View.GONE else View.VISIBLE)
                if (t != null) v.setTextViewText(id, "${i + 1}. $t")
            }
            v.setViewVisibility(R.id.w_next_empty, if (n.upNext.isEmpty()) View.VISIBLE else View.GONE)
        }

        // Tapping the song opens the app.
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { launch ->
            val open = PendingIntent.getActivity(ctx, 10, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.w_info, open)
        }
        return v
    }

    private fun cmd(ctx: Context, c: String, code: Int): PendingIntent {
        val i = Intent(ACTION).setClassName(ctx.packageName, PROVIDER).putExtra(EXTRA, c)
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
