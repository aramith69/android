@file:OptIn(UnstableApi::class)

package com.aramith.shadowamp

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.audio.EqProcessor
import com.aramith.shadowamp.nas.Nas
import com.aramith.shadowamp.nas.NasCache
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.min

/** Plays music in the background, with the notification and lock-screen controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var retries = 0
    private val widgetNow = Runnable { session?.player?.let { WidgetUpdater.update(this, it) } }

    /** While playing, nudge the widget's progress bar along every 5 seconds (its clock ticks by itself). */
    private val widgetTick: Runnable = object : Runnable {
        override fun run() {
            val p = session?.player
            if (p != null && p.isPlaying) WidgetUpdater.update(this@PlaybackService, p)
            handler.postDelayed(this, 5_000)
        }
    }

    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val handler = Handler(Looper.getMainLooper())

    private val fadeTick = object : Runnable {
        override fun run() {
            val p = session?.player
            AudioFx.fade = if (p != null) fadeFor(p) else 1f
            handler.postDelayed(this, 50)
        }
    }

    override fun onCreate() {
        super.onCreate()
        AudioFx.load(this)
        WatchNet.start(this)

        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf<AudioProcessor>(EqProcessor()))
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        }

        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(NasCache.factory(this)))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                AudioFx.replayGainDb = replayGain(tracks)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retries = 0
            }

            // Keep the home screen widget up to date (song, play/pause, shuffle, repeat).
            override fun onEvents(player: Player, events: Player.Events) {
                handler.removeCallbacks(widgetNow)
                handler.postDelayed(widgetNow, 200)
            }

            override fun onPlaybackStateChanged(state: Int) {
                // Playing again: the next drop gets the full set of retries.
                if (state == Player.STATE_READY) retries = 0
            }

            // A NAS song stops when the relay expires, the session ends or the phone changes network.
            // Find the connection again and carry on from the same spot: up to 4 tries, a little apart.
            override fun onPlayerError(error: PlaybackException) {
                val p = session?.player ?: return
                val id = p.currentMediaItem?.mediaId ?: return
                if (!id.startsWith(Nas.SCHEME + ":") || retries >= 4 || Nas.needsSignIn) return
                retries++
                val pos = p.currentPosition
                Nas.recheckRoute()
                retryHandler.postDelayed({
                    val q = session?.player ?: return@postDelayed
                    if (q.currentMediaItem?.mediaId != id) return@postDelayed
                    q.seekTo(pos)
                    q.prepare()
                    q.play()
                }, longArrayOf(1_000, 4_000, 10_000, 20_000)[retries - 1])
            }
        })

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                // Items arrive from the app without their file address; it is kept in mediaId.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>
                ): ListenableFuture<MutableList<MediaItem>> =
                    Futures.immediateFuture(
                        mediaItems.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList()
                    )
            })
            .build()

        handler.post(fadeTick)
        handler.post(widgetTick)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(fadeTick)
        handler.removeCallbacks(widgetTick)
        handler.removeCallbacks(widgetNow)
        // Show the widget paused, so its clock doesn't keep running after the player has gone.
        if (!BuildConfig.IS_WATCH) runCatching { WidgetUpdater.push(this, WidgetUpdater.saved(this)) }
        WatchNet.stop(this)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private fun fadeFor(p: Player): Float {
        val xf = AudioFx.crossfadeSec * 1000L
        if (xf <= 0 || !p.isPlaying) return 1f
        val pos = p.currentPosition
        val dur = p.duration
        var g = 1f
        val fadeIn = xf / 2
        if (pos < fadeIn) g = min(g, pos.toFloat() / fadeIn)
        if (dur != C.TIME_UNSET && dur > xf * 2) {
            val left = dur - pos
            if (left < xf) g = min(g, left.toFloat() / xf)
        }
        return g.coerceIn(0.05f, 1f)
    }

    private fun replayGain(tracks: Tracks): Float {
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val md = group.getTrackFormat(i).metadata ?: continue
                for (j in 0 until md.length()) {
                    val e = md.get(j)
                    var key = ""
                    var value = ""
                    if (e is VorbisComment) {
                        key = e.key; value = e.value
                    } else if (e is TextInformationFrame) {
                        key = e.description ?: ""; value = e.values.firstOrNull() ?: ""
                    }
                    if (key.equals("REPLAYGAIN_TRACK_GAIN", ignoreCase = true)) {
                        return value.replace("dB", "", ignoreCase = true).trim().toFloatOrNull()?.coerceIn(-20f, 12f) ?: 0f
                    }
                }
            }
        }
        return 0f
    }
}
