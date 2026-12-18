package com.aramith.shadowamp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.R

object Pal {
    val Bg = Color(0xFF07070A)
    val Panel = Color(0xFF16141C)
    val PanelHi = Color(0xFF2E2A38)
    val Edge = Color(0xFF050407)
    val Lcd = Color(0xFF05060A)
    val Cyan = Color(0xFF00E5FF)
    val Magenta = Color(0xFFFF2BD6)
    val Text = Color(0xFFE2DFEA)
    val Muted = Color(0xFFA29DB0)
    val Dim = Color(0xFF7A7588)
    val LcdDim = Color(0xFF0B3A44)
    val Current = Color(0xFF3A0F36)
    val Selected = Color(0xFF1D3FA8)
    val Groove = Color(0xFF3E3A4A)
    val BtnTop = Color(0xFF2A2733)
    val BtnBottom = Color(0xFF18161E)
    val Hi = Color(0xFF3E3A4A)
    val Shadow = Color(0xFF0C0B10)
    val Track = Color(0xFF26232E)
    val Row = Color(0xFF121018)
}

val LcdFont = FontFamily(Font(R.font.vt323))
val UiFont = FontFamily(
    Font(R.font.chakra_petch_regular, FontWeight.Normal),
    Font(R.font.chakra_petch_semibold, FontWeight.SemiBold),
    Font(R.font.chakra_petch_bold, FontWeight.Bold)
)

/** Line icons, drawn from 24x24 SVG-style paths. */
object Icons {
    const val Prev = "M6 5v14M18 5l-9 7 9 7z"
    const val Play = "M7 5l12 7-12 7z"
    const val Pause = "M8 5v14M16 5v14"
    const val Stop = "M6 6h12v12H6z"
    const val Next = "M18 5v14M6 5l9 7-9 7z"
    const val Eject = "M5 14h14L12 6zM5 18h14"
    const val Folder = "M3 6h6l2 2h10v11H3z"
    const val Shuffle = "M3 7h4l10 10h4M3 17h4l3-3M14 10l3-3h4M18 4l3 3-3 3M18 14l3 3-3 3"
    const val Repeat = "M4 12V9a2 2 0 0 1 2-2h13l-3-3M20 12v3a2 2 0 0 1-2 2H5l3 3"
    const val List = "M4 6h16M4 12h16M4 18h10"
    const val Eq = "M6 4v16M12 4v16M18 4v16M3 9h6M9 15h6M15 7h6"
    const val PlayCircle = "M12 3a9 9 0 1 0 0.01 0zM10 8l6 4-6 4z"
    const val Back = "M15 5l-7 7 7 7"
    const val Plus = "M12 5v14M5 12h14"
    const val Minus = "M5 12h14"
    const val Check = "M4 12l5 5L20 6"
    const val Sort = "M7 4v16M4 17l3 3 3-3M17 20V4M14 7l3-3 3 3"
    const val Search = "M11 4a7 7 0 1 0 0.01 0zM20 20l-4-4"
    const val Rescan = "M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5"
    const val Close = "M6 6l12 12M18 6L6 18"
    const val Logo = "M3 12h2M7 7v10M11 4v16M15 8v8M19 10v4"
}

@Composable
fun Ico(d: String, color: Color, size: Dp = 20.dp, stroke: Float = 2f, modifier: Modifier = Modifier) {
    val path = remember(d) { PathParser().parsePathString(d).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun T(
    text: String,
    size: TextUnit = 13.sp,
    color: Color = Pal.Text,
    weight: FontWeight = FontWeight.Normal,
    lcd: Boolean = false,
    spacing: TextUnit = 0.sp,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    align: TextAlign = TextAlign.Start,
    shrink: Boolean = !lcd && maxLines == 1
) {
    // Labels shrink a little (down to 70%) to fit their space instead of being cut off,
    // e.g. with a larger phone font size. Song names keep the "…" instead.
    var scale by remember(text, size) { mutableFloatStateOf(1f) }
    var ready by remember(text, size) { mutableStateOf(!shrink) }
    BasicText(
        text = text,
        modifier = modifier.drawWithContent { if (ready) drawContent() },
        style = TextStyle(
            color = color,
            fontSize = size * scale,
            fontWeight = weight,
            fontFamily = if (lcd) LcdFont else UiFont,
            letterSpacing = spacing * scale,
            textAlign = align
        ),
        overflow = TextOverflow.Ellipsis,
        softWrap = !shrink,
        maxLines = maxLines,
        onTextLayout = { r ->
            if (shrink) {
                if (r.hasVisualOverflow && scale > 0.7f) scale *= 0.9f else ready = true
            }
        }
    )
}

/** A raised metal button that looks pushed in while pressed. */
@Composable
fun Bevel(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    desc: String? = null,
    glow: Color? = null,
    content: @Composable RowScope.() -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier
            .let { if (glow != null) it.shadow(10.dp, shape, ambientColor = glow, spotColor = glow) else it }
            .clip(shape)
            .background(
                if (pressed) Brush.verticalGradient(listOf(Color(0xFF15131B), Color(0xFF1F1D26)))
                else Brush.verticalGradient(listOf(Color(0xFF34303F), Color(0xFF1A1821), Color(0xFF15131B)))
            )
            .border(1.dp, Pal.Edge, shape)
            .drawBehind {
                val top = if (pressed) Pal.Shadow else Color(0xFF55506A)
                val bottom = if (pressed) Pal.Hi else Pal.Shadow
                val w = 1.5.dp.toPx()
                drawLine(top, Offset(w, w), Offset(size.width - w, w), w)
                drawLine(top, Offset(w, w), Offset(w, size.height - w), w)
                drawLine(bottom, Offset(w, size.height - w), Offset(size.width - w, size.height - w), w)
                drawLine(bottom, Offset(size.width - w, w), Offset(size.width - w, size.height - w), w)
            }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .semantics { if (desc != null) contentDescription = desc },
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun Grooves(modifier: Modifier) {
    Canvas(modifier.height(8.dp)) {
        var y = 0.5f
        while (y < size.height) {
            drawLine(Pal.Groove, Offset(0f, y), Offset(size.width, y), 1f)
            y += 3f * density / 1.5f
        }
    }
}

@Composable
fun GrooveTitle(title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Rivet()
        Grooves(Modifier.weight(1f))
        T(title, 11.sp, Pal.Muted, FontWeight.SemiBold, spacing = 3.sp)
        Grooves(Modifier.weight(1f))
        Rivet()
    }
}

/** A metal panel with the grooved title strip along the top. */
@Composable
fun Panel(title: String, modifier: Modifier = Modifier, gap: Dp = 10.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF2B2833), 0.48f to Color(0xFF1B1922), 0.52f to Color(0xFF15131A), 1f to Color(0xFF1D1B24)
                )
            )
            .border(1.dp, Pal.Edge, shape)
            .drawBehind {
                drawLine(Color(0xFF4A4558), Offset(0f, 1f), Offset(size.width, 1f), 1.5f)
                drawLine(Color(0xFF4A4558), Offset(1f, 0f), Offset(1f, size.height), 1.5f)
            }
            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        GrooveTitle(title)
        content()
    }
}

/** The dark recessed display. */
@Composable
fun LcdBox(modifier: Modifier = Modifier, padding: Dp = 8.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    Column(
        modifier
            .clip(shape)
            .background(Color(0xFF04050A))
            .border(1.dp, Color.Black, shape)
            .drawBehind {
                drawLine(Color.Black, Offset(0f, 1f), Offset(size.width, 1f), 3f)
                drawLine(Color.Black, Offset(1f, 0f), Offset(1f, size.height), 3f)
            }
            .drawWithContent {
                drawContent()
                // faint scanlines, like an old display
                val step = 3.dp.toPx() / 1.5f
                var y = step
                val line = Color.Black.copy(alpha = 0.22f)
                while (y < size.height) {
                    drawLine(line, Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
            .padding(padding),
        content = content
    )
}

/** Horizontal slider, value 0..1. [onDone] fires when a drag or tap ends. */
@Composable
fun HSlider(
    value: Float,
    onChange: (Float) -> Unit,
    desc: String,
    modifier: Modifier = Modifier,
    color: Color = Pal.Cyan,
    onDone: (Float) -> Unit = {}
) {
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    var last by remember { mutableFloatStateOf(value) }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(30.dp)
            .semantics {
                contentDescription = desc
                progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
                setProgress { v -> change(v); done(v); true }
            }
            .pointerInput(Unit) {
                detectTapGestures { o ->
                    val v = (o.x / size.width).coerceIn(0f, 1f)
                    change(v); done(v)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> last = (o.x / size.width).coerceIn(0f, 1f); change(last) },
                    onDragEnd = { done(last) },
                    onDragCancel = { done(last) }
                ) { ch, _ ->
                    ch.consume()
                    last = (ch.position.x / size.width).coerceIn(0f, 1f)
                    change(last)
                }
            }
    ) {
        val cy = size.height / 2
        val r = 8.dp.toPx()
        val h = 6.dp.toPx()
        val x = r + (size.width - 2 * r) * value.coerceIn(0f, 1f)
        drawRoundRect(Pal.Track, Offset(0f, cy - h / 2), Size(size.width, h), CornerRadius(h / 2))
        drawRoundRect(color, Offset(0f, cy - h / 2), Size(x, h), CornerRadius(h / 2))
        drawCircle(color, r, Offset(x, cy))
        drawCircle(Pal.Bg, r * 0.35f, Offset(x, cy))
    }
}

/** Vertical EQ slider, value -12..+12 dB. */
@Composable
fun VSlider(value: Float, onChange: (Float) -> Unit, desc: String, modifier: Modifier = Modifier, color: Color = Pal.Magenta) {
    val change by rememberUpdatedState(onChange)
    fun toDb(y: Float, h: Int): Float {
        val db = (1f - y / h).coerceIn(0f, 1f) * 24f - 12f
        return (Math.round(db * 2f) / 2f)
    }
    Canvas(
        modifier
            .width(26.dp)
            .height(150.dp)
            .semantics {
                contentDescription = desc
                stateDescription = "${value} dB"
                progressBarRangeInfo = ProgressBarRangeInfo(value, -12f..12f)
                setProgress { v -> change(v.coerceIn(-12f, 12f)); true }
            }
            .pointerInput(Unit) { detectTapGestures { o -> change(toDb(o.y, size.height)) } }
            .pointerInput(Unit) {
                detectVerticalDragGestures(onDragStart = { o -> change(toDb(o.y, size.height)) }) { ch, _ ->
                    ch.consume()
                    change(toDb(ch.position.y, size.height))
                }
            }
    ) {
        val cx = size.width / 2
        val r = 8.dp.toPx()
        val w = 6.dp.toPx()
        val frac = (value + 12f) / 24f
        val y = r + (size.height - 2 * r) * (1f - frac)
        drawRoundRect(Pal.Track, Offset(cx - w / 2, 0f), Size(w, size.height), CornerRadius(w / 2))
        drawLine(Pal.Groove, Offset(cx - w, size.height / 2), Offset(cx + w, size.height / 2), 1.dp.toPx())
        drawRoundRect(color, Offset(cx - w / 2, y), Size(w, size.height - y), CornerRadius(w / 2))
        drawCircle(color, r, Offset(cx, y))
        drawCircle(Pal.Bg, r * 0.35f, Offset(cx, y))
    }
}

/** A tick box. */
@Composable
fun Tick(on: Boolean, onToggle: () -> Unit, desc: String) {
    Box(
        Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(if (on) Pal.Cyan else Pal.Lcd)
            .border(1.5.dp, if (on) Pal.Cyan else Pal.Groove, RoundedCornerShape(4.dp))
            .clickable(role = Role.Checkbox, onClick = onToggle)
            .semantics {
                contentDescription = desc
                stateDescription = if (on) "On" else "Off"
            },
        contentAlignment = Alignment.Center
    ) {
        if (on) Ico(Icons.Check, Pal.Bg, 18.dp, 3f)
    }
}

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Bevel(onBack, Modifier.size(44.dp), desc = "Back to player") { Ico(Icons.Back, Pal.Text) }
        T(title, 20.sp, Pal.Text, FontWeight.Bold, spacing = 4.sp)
    }
}

/** A labelled on/off row. */
@Composable
fun OptionRow(label: String, on: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(40.dp).clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically
    ) {
        T(label, 14.sp, Pal.Text, modifier = Modifier.weight(1f))
        Tick(on, onToggle, label)
    }
}
