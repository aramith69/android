package com.aramith.shadowamp.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * 10-band graphic EQ (peaking filters), preamp, replay gain, fade and balance,
 * applied to the decoded audio before it reaches the speaker.
 */
@UnstableApi
class EqProcessor : BaseAudioProcessor() {
    private var rate = 44100
    private var channels = 2
    private var isFloat = false
    private var seenVersion = -1

    private val active = BooleanArray(10)
    private val b0 = DoubleArray(10)
    private val b1 = DoubleArray(10)
    private val b2 = DoubleArray(10)
    private val a1 = DoubleArray(10)
    private val a2 = DoubleArray(10)
    private var z1 = Array(2) { DoubleArray(10) }
    private var z2 = Array(2) { DoubleArray(10) }
    private var gainNow = 1.0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        val f = inputAudioFormat
        if (f.sampleRate > 0) rate = f.sampleRate
        if (f.channelCount > 0) channels = f.channelCount
        isFloat = f.encoding == C.ENCODING_PCM_FLOAT
        z1 = Array(channels) { DoubleArray(10) }
        z2 = Array(channels) { DoubleArray(10) }
        seenVersion = -1
    }

    override fun onReset() {
        gainNow = 1.0
    }

    private fun recompute() {
        val gains = AudioFx.bands
        for (b in 0 until 10) {
            val g = gains[b].toDouble()
            val f = AudioFx.FREQS[b].toDouble()
            val wasActive = active[b]
            active[b] = g != 0.0 && f < rate * 0.45
            if (!active[b]) continue
            if (!wasActive) for (c in 0 until channels) { z1[c][b] = 0.0; z2[c][b] = 0.0 }
            val a = 10.0.pow(g / 40.0)
            val w0 = 2.0 * PI * f / rate
            val alpha = sin(w0) / (2.0 * 1.41)
            val cw = cos(w0)
            val a0 = 1.0 + alpha / a
            b0[b] = (1.0 + alpha * a) / a0
            b1[b] = (-2.0 * cw) / a0
            b2[b] = (1.0 - alpha * a) / a0
            a1[b] = (-2.0 * cw) / a0
            a2[b] = (1.0 - alpha / a) / a0
        }
        seenVersion = AudioFx.version
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val start = inputBuffer.position()
        val limit = inputBuffer.limit()
        val size = limit - start
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        if (seenVersion != AudioFx.version) recompute()

        val eq = AudioFx.eqOn
        val rg = if (AudioFx.replayGainOn) AudioFx.replayGainDb else 0f
        val targetDb = AudioFx.effectivePreampDb() + rg
        val target = 10.0.pow(targetDb / 20.0) * AudioFx.fade
        val bal = AudioFx.balance
        val bytes = if (isFloat) 4 else 2
        val frames = size / (bytes * channels)
        val step = (target - gainNow) / max(1, frames)
        var g = gainNow
        var idx = start
        var rp = AudioFx.ringPos
        val ring = AudioFx.ring
        val mask = AudioFx.RING - 1

        var pkL = 0.0
        var pkR = 0.0
        for (f in 0 until frames) {
            g += step
            var mono = 0.0
            for (c in 0 until channels) {
                var x = if (isFloat) inputBuffer.getFloat(idx).toDouble() else inputBuffer.getShort(idx) / 32768.0
                idx += bytes
                x *= g
                if (eq) {
                    val s1 = z1[c]
                    val s2 = z2[c]
                    for (b in 0 until 10) {
                        if (!active[b]) continue
                        val y = b0[b] * x + s1[b]
                        s1[b] = b1[b] * x - a1[b] * y + s2[b]
                        s2[b] = b2[b] * x - a2[b] * y
                        x = y
                    }
                }
                if (channels == 2) {
                    if (c == 0 && bal > 0f) x *= (1.0 - bal)
                    if (c == 1 && bal < 0f) x *= (1.0 + bal)
                }
                if (x > 1.0) x = 1.0 else if (x < -1.0) x = -1.0
                if (isFloat) out.putFloat(x.toFloat()) else out.putShort((x * 32767.0).toInt().toShort())
                mono += x
                val ax = if (x < 0) -x else x
                if (c == 0) { if (ax > pkL) pkL = ax } else if (ax > pkR) pkR = ax
            }
            ring[rp] = (mono / channels).toFloat()
            rp = (rp + 1) and mask
        }
        gainNow = target
        if (channels == 1) pkR = pkL
        if (pkL > AudioFx.peakL) AudioFx.peakL = pkL.toFloat()
        if (pkR > AudioFx.peakR) AudioFx.peakR = pkR.toFloat()
        AudioFx.ringPos = rp
        AudioFx.ringRate = rate
        inputBuffer.position(limit)
        out.flip()
    }
}
