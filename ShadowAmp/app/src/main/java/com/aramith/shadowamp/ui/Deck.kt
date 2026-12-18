package com.aramith.shadowamp.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.audio.AudioFx
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Extra colours for the detailed deck look. */
object Deck {
    val Ghost = Color(0xFF0D2A31)       // unlit LCD segments
    val LcdText2 = Color(0xFF4D8E99)    // secondary LCD text
    val Violet = Color(0xFFB06BFF)
    val Blue = Color(0xFF6A7BFF)
    val SegOff = Color(0xFF101820)
    val LedOff = Color(0xFF2A2733)
    val BadgeCyan = Color(0xFF0D4A55)
    val BadgePink = Color(0xFF5A1A46)
    val BadgeViolet = Color(0xFF3E2A5C)
    val Record = Color(0xFF0D0C12)
    val RecordRing = Color(0xFF1B1A22)
}

/** Glowing LCD text. */
@Composable
fun Lit(text: String, size: TextUnit, color: Color = Pal.Cyan, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier,
        style = TextStyle(
            color = color, fontSize = size, fontFamily = LcdFont,
            shadow = Shadow(color.copy(alpha = 0.55f), Offset.Zero, 12f)
        ),
        maxLines = 1
    )
}

/** An LCD clock: faint "88:88" segments with the lit time over them. */
@Composable
fun LedClock(time: String, size: TextUnit) {
    Box {
        BasicText(
            time.map { if (it.isDigit()) '8' else it }.joinToString(""),
            style = TextStyle(color = Deck.Ghost, fontSize = size, fontFamily = LcdFont), maxLines = 1
        )
        Lit(time, size)
    }
}

/** A small framed label on the display, like 320 KBPS. */
@Composable
fun Badge(text: String, color: Color, frame: Color, size: TextUnit = 15.sp) {
    Box(Modifier.border(1.dp, frame).padding(horizontal = 4.dp)) {
        BasicText(text, style = TextStyle(color = color, fontSize = size, fontFamily = LcdFont), maxLines = 1)
    }
}

/** A little light, lit or not. */
@Composable
fun LedDot(on: Boolean, color: Color = Pal.Cyan, size: Dp = 7.dp) {
    Canvas(Modifier.size(size * 1.8f)) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val r = size.toPx() / 2
        if (on) drawCircle(color.copy(alpha = 0.3f), r * 1.8f, c)
        drawCircle(if (on) color else Deck.LedOff, r, c)
    }
}

/** A screw head, for the panel corners. */
@Composable
fun Rivet() {
    Canvas(Modifier.size(6.dp)) {
        drawCircle(Color.Black, this.size.width / 2)
        drawCircle(
            Brush.radialGradient(listOf(Color(0xFF7A7588), Color(0xFF2A2733)), Offset(this.size.width * 0.35f, this.size.height * 0.35f), this.size.width * 0.6f),
            this.size.width / 2 - 1f
        )
    }
}

/** The record, turning while music plays. */
@Composable
fun SpinningRecord(playing: Boolean, size: Dp) {
    val angle = remember { Animatable(0f) }
    LaunchedEffect(playing) {
        while (playing && isActive) {
            angle.animateTo(angle.value + 360f, tween(2200, easing = LinearEasing))
            angle.snapTo(angle.value % 360f)
        }
    }
    Canvas(Modifier.size(size).rotate(angle.value)) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val r = this.size.width / 2
        drawCircle(Deck.Record, r, c)
        drawCircle(Pal.Track, r, c, style = Stroke(1.dp.toPx()))
        var ring = r * 0.86f
        while (ring > r * 0.45f) {
            drawCircle(Deck.RecordRing, ring, c, style = Stroke(0.8.dp.toPx()))
            ring -= r * 0.1f
        }
        // the shine across the grooves
        drawArc(Pal.Groove, 200f, 45f, false, Offset(c.x - r * 0.8f, c.y - r * 0.8f), Size(r * 1.6f, r * 1.6f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(Pal.Magenta, r * 0.4f, c)
        drawArc(Pal.Lcd, -90f, 90f, false, Offset(c.x - r * 0.32f, c.y - r * 0.32f), Size(r * 0.64f, r * 0.64f), style = Stroke(1.5.dp.toPx()))
        drawCircle(Pal.Lcd, r * 0.07f, c)
    }
}

/** Segmented spectrum bars, cyan to magenta, with falling peak marks. */
@Composable
fun SpectrumDeck(playing: Boolean, modifier: Modifier, bars: Int = 28) {
    var levels by remember { mutableStateOf(FloatArray(bars)) }
    var peaks by remember { mutableStateOf(FloatArray(bars)) }
    val playingNow by rememberUpdatedState(playing)
    LaunchedEffect(bars) {
        val buf = FloatArray(bars)
        val pk = FloatArray(bars)
        while (true) {
            AudioFx.spectrum(buf, playingNow)
            for (i in 0 until bars) pk[i] = max(buf[i], pk[i] - 0.025f)
            levels = buf.copyOf()
            peaks = pk.copyOf()
            delay(40)
        }
    }
    Canvas(modifier) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (bars - 1)) / bars
        val seg = 3.dp.toPx()
        val segGap = 1.dp.toPx()
        val brush = Brush.verticalGradient(listOf(Pal.Magenta, Deck.Blue, Pal.Cyan), 0f, size.height)
        for (i in 0 until bars) {
            val x = i * (w + gap)
            val h = max(2.dp.toPx(), levels[i] * size.height)
            // draw the lit bar as stacked segments
            var y = size.height
            while (y > size.height - h) {
                val top = max(size.height - h, y - seg)
                drawRect(brush, Offset(x, top), Size(w, y - top))
                y -= seg + segGap
            }
            val py = size.height - max(levels[i], peaks[i]) * size.height - 3.dp.toPx()
            if (peaks[i] > 0.03f) {
                drawRect(Pal.Magenta.copy(alpha = 0.4f), Offset(x, py - 1.dp.toPx()), Size(w, 4.dp.toPx()))
                drawRect(Color.White, Offset(x, py), Size(w, 2.dp.toPx()))
            }
        }
    }
}

/** A live trace of the sound wave, like an oscilloscope. */
@Composable
fun Waveform(playing: Boolean, modifier: Modifier) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            tick++
            delay(40)
        }
    }
    Canvas(modifier) {
        if (tick < 0) return@Canvas // read so it redraws every tick
        val mid = size.height / 2
        drawLine(Deck.Ghost, Offset(0f, mid), Offset(size.width, mid), 1f)
        for (k in 1..3) {
            val x = size.width * k / 4
            drawLine(Color(0xFF0A1D22), Offset(x, 0f), Offset(x, size.height), 1f)
        }
        val n = 256
        val p = AudioFx.ringPos
        val path = Path()
        for (i in 0 until n) {
            val v = if (playing) AudioFx.ring[(p - n + i + AudioFx.RING) % AudioFx.RING] else 0f
            val x = size.width * i / (n - 1)
            val y = mid - (v * 1.6f).coerceIn(-1f, 1f) * mid * 0.9f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, Pal.Cyan.copy(alpha = 0.25f), style = Stroke(4.dp.toPx(), join = StrokeJoin.Round))
        drawPath(path, Pal.Cyan, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))
    }
}

/** Left and right level meters. */
@Composable
fun VuMeters(playing: Boolean, modifier: Modifier, segments: Int = 12, labelSize: TextUnit = 13.sp) {
    var l by remember { mutableFloatStateOf(0f) }
    var r by remember { mutableFloatStateOf(0f) }
    val playingNow by rememberUpdatedState(playing)
    LaunchedEffect(Unit) {
        while (true) {
            val nl = if (playingNow) AudioFx.peakL else 0f
            val nr = if (playingNow) AudioFx.peakR else 0f
            AudioFx.peakL = 0f
            AudioFx.peakR = 0f
            l = max(nl, l * 0.85f)
            r = max(nr, r * 0.85f)
            delay(50)
        }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((label, v) in listOf("L" to l, "R" to r)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(label, style = TextStyle(color = Deck.LcdText2, fontSize = labelSize, fontFamily = LcdFont))
                Canvas(Modifier.weight(1f).height(9.dp)) {
                    val gap = 1.dp.toPx()
                    val w = (size.width - gap * (segments - 1)) / segments
                    // dB-ish scale so quiet music still moves the meter
                    val lit = (segments * min(1f, (20f * kotlin.math.log10(v + 1e-4f) + 40f) / 40f)).toInt()
                    for (i in 0 until segments) {
                        val c = when {
                            i >= lit -> Deck.SegOff
                            i >= segments * 5 / 6 -> Pal.Magenta
                            i >= segments * 2 / 3 -> Deck.Violet
                            else -> Pal.Cyan
                        }
                        drawRect(c, Offset(i * (w + gap), 0f), Size(w, size.height))
                    }
                }
            }
        }
    }
}

/**
 * A dial: drag up or down to turn it. [value] is 0..1.
 * Shows a glowing arc for how far it's turned.
 */
@Composable
fun Knob(
    label: String,
    valueText: String,
    value: Float,
    color: Color,
    desc: String,
    onChange: (Float) -> Unit,
    onDone: (Float) -> Unit = {},
    size: Dp = 56.dp,
    modifier: Modifier = Modifier
) {
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val current by rememberUpdatedState(value)
    var drag by remember { mutableFloatStateOf(value) }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(
            Modifier
                .size(size, size * 0.85f)
                .semantics {
                    contentDescription = desc
                    stateDescription = valueText
                    progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
                    setProgress { v -> change(v.coerceIn(0f, 1f)); done(v.coerceIn(0f, 1f)); true }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { drag = current },
                        onDragEnd = { done(drag) },
                        onDragCancel = { done(drag) }
                    ) { ch, dy ->
                        ch.consume()
                        drag = (drag - dy / (this.size.height * 2.5f)).coerceIn(0f, 1f)
                        change(drag)
                    }
                }
        ) {
            val w = this.size.width
            val cx = w / 2
            val cy = this.size.height * 0.57f
            val r = w * 0.4f
            val sw = w * 0.09f
            val tl = Offset(cx - r, cy - r)
            val box = Size(r * 2, r * 2)
            drawArc(Pal.Track, 135f, 270f, false, tl, box, style = Stroke(sw, cap = StrokeCap.Round))
            val sweep = 270f * value.coerceIn(0f, 1f)
            drawArc(color.copy(alpha = 0.3f), 135f, sweep, false, tl, box, style = Stroke(sw * 2f, cap = StrokeCap.Round))
            drawArc(color, 135f, sweep, false, tl, box, style = Stroke(sw, cap = StrokeCap.Round))
            val face = r * 0.62f
            drawCircle(Color.Black, face + 1.5f, Offset(cx, cy))
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFF4A4558), Color(0xFF15131A)), Offset(cx - face * 0.3f, cy - face * 0.35f), face * 1.4f),
                face, Offset(cx, cy)
            )
            val a = (135.0 + sweep) * PI / 180.0
            drawLine(
                Pal.Text, Offset(cx, cy),
                Offset(cx + (face * 0.85f * cos(a)).toFloat(), cy + (face * 0.85f * sin(a)).toFloat()),
                2.dp.toPx(), cap = StrokeCap.Round
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            T(label, 10.sp, Pal.Muted, FontWeight.SemiBold, spacing = 2.sp)
            BasicText(valueText, style = TextStyle(color = color, fontSize = 15.sp, fontFamily = LcdFont), maxLines = 1)
        }
    }
}

/** Tiny bouncing bars, shown beside the song that's playing. */
@Composable
fun MiniBars(playing: Boolean) {
    var t by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(playing) {
        while (playing) {
            t += 1f
            delay(120)
        }
    }
    Canvas(Modifier.size(20.dp, 16.dp)) {
        val w = 3.dp.toPx()
        for (i in 0 until 4) {
            val f = if (playing) 0.3f + 0.7f * ((sin(t * (0.9f + i * 0.37f) + i) + 1f) / 2f) else 0.2f
            val h = size.height * f
            drawRect(Pal.Magenta, Offset(i * (w + 2.dp.toPx()), size.height - h), Size(w, h))
        }
    }
}

/** A round "on" light for buttons, e.g. SHUFFLE. */
@Composable
fun ButtonLed(on: Boolean, color: Color = Pal.Cyan) = LedDot(on, color, 6.dp)

/** A rounded framed chip. */
@Composable
fun Chip(text: String, color: Color, frame: Color, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(3.dp)).border(1.dp, frame, RoundedCornerShape(3.dp)).background(Color.Transparent).padding(horizontal = 6.dp, vertical = 1.dp)) {
        BasicText(text, style = TextStyle(color = color, fontSize = 15.sp, fontFamily = LcdFont), maxLines = 1)
    }
}

/** The ShadowAmp logo mark: a circle with sound bars. */
@Composable
fun LogoMark(size: Dp) {
    Canvas(Modifier.size(size).clip(CircleShape)) {
        val s = this.size.width / 32f
        drawCircle(Color(0xFF0B0A10), 14f * s, Offset(16f * s, 16f * s))
        drawCircle(Pal.Magenta, 14f * s, Offset(16f * s, 16f * s), style = Stroke(2f * s))
        val bars = listOf(8f to 16f to 16f, 11f to 11f to 21f, 14f to 8f to 24f, 17f to 12f to 20f, 20f to 10f to 22f, 23f to 14f to 18f)
        for ((xy, y2) in bars) {
            val (x, y1) = xy
            drawLine(Pal.Cyan, Offset(x * s, y1 * s), Offset(x * s, y2 * s), 2f * s, cap = StrokeCap.Round)
        }
    }
}
