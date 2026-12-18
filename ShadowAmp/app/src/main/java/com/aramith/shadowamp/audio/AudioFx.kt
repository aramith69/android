package com.aramith.shadowamp.audio

import android.content.Context
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Shared sound settings and the visualiser feed. The player screen writes these,
 * the audio processor (running on the playback thread) reads them.
 */
object AudioFx {
    val FREQS = floatArrayOf(60f, 170f, 310f, 600f, 1000f, 3000f, 6000f, 12000f, 14000f, 16000f)
    val LABELS = listOf("60", "170", "310", "600", "1K", "3K", "6K", "12K", "14K", "16K")

    @Volatile var eqOn = true
    @Volatile var autoPreamp = false
    @Volatile var preampDb = 0f
    @Volatile var bands = FloatArray(10)
    @Volatile var balance = 0f            // -1 = left only, +1 = right only
    @Volatile var replayGainOn = true
    @Volatile var replayGainDb = 0f
    @Volatile var crossfadeSec = 0
    @Volatile var fade = 1f               // set by the playback service for fade in / out
    @Volatile var version = 0

    fun changed() {
        version++
    }

    /** The preamp actually applied: with AUTO on, boosted bands are pulled back so they don't clip. */
    fun effectivePreampDb(): Float {
        if (!eqOn) return 0f
        val boost = if (autoPreamp) max(0f, bands.maxOrNull() ?: 0f) else 0f
        return preampDb - boost
    }

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE)
        eqOn = p.getBoolean("on", true)
        autoPreamp = p.getBoolean("auto", false)
        preampDb = p.getFloat("pre", 0f)
        bands = FloatArray(10) { p.getFloat("b$it", 0f) }
        balance = p.getFloat("bal", 0f)
        replayGainOn = p.getBoolean("rg", true)
        crossfadeSec = p.getInt("xf", 0)
        changed()
    }

    fun save(ctx: Context) {
        val e = ctx.getSharedPreferences("fx", Context.MODE_PRIVATE).edit()
        e.putBoolean("on", eqOn).putBoolean("auto", autoPreamp).putFloat("pre", preampDb)
        bands.forEachIndexed { i, v -> e.putFloat("b$i", v) }
        e.putFloat("bal", balance).putBoolean("rg", replayGainOn).putInt("xf", crossfadeSec)
        e.apply()
    }

    // ---- Visualiser feed: the processor writes a mono copy of what it plays ----

    /** Loudest sample per channel since the meters last read them (0..1). */
    @Volatile var peakL = 0f
    @Volatile var peakR = 0f

    const val RING = 4096
    val ring = FloatArray(RING)
    @Volatile var ringPos = 0
    @Volatile var ringRate = 44100

    private const val N = 1024
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val window = FloatArray(N) { (0.5 - 0.5 * cos(2.0 * PI * it / (N - 1))).toFloat() }

    /** Fills [out] with 0..1 bar heights (log-spaced bands). When not playing, bars just fall. */
    fun spectrum(out: FloatArray, playing: Boolean) {
        if (!playing) {
            for (i in out.indices) out[i] = out[i] * 0.8f
            return
        }
        val p = ringPos
        for (i in 0 until N) {
            re[i] = ring[(p - N + i + RING) % RING] * window[i]
            im[i] = 0f
        }
        fft(re, im)
        val fs = ringRate.toFloat()
        val lo = 50f
        val hi = min(16000f, fs / 2f)
        val n = out.size
        for (b in 0 until n) {
            val f1 = lo * (hi / lo).pow(b / n.toFloat())
            val f2 = lo * (hi / lo).pow((b + 1) / n.toFloat())
            val k1 = (f1 * N / fs).toInt().coerceIn(1, N / 2 - 1)
            val k2 = (f2 * N / fs).toInt().coerceIn(k1 + 1, N / 2)
            var m = 0f
            for (k in k1 until k2) {
                val mag = re[k] * re[k] + im[k] * im[k]
                if (mag > m) m = mag
            }
            val db = 10f * log10(m + 1e-9f) + b * 0.8f   // small tilt so treble shows
            val v = ((db + 6f) / 52f).coerceIn(0f, 1f)
            out[b] = max(v, out[b] * 0.82f)
        }
    }

    private fun fft(x: FloatArray, y: FloatArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tx = x[i]; x[i] = x[j]; x[j] = tx
                val ty = y[i]; y[i] = y[j]; y[j] = ty
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wr = cos(ang).toFloat()
            val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
