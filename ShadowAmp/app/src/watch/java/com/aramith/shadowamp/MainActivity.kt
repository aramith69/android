package com.aramith.shadowamp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.aramith.shadowamp.audio.AudioFx
import com.aramith.shadowamp.ui.Bevel
import com.aramith.shadowamp.ui.Ico
import com.aramith.shadowamp.ui.Icons
import com.aramith.shadowamp.ui.LcdBox
import com.aramith.shadowamp.ui.Pal
import com.aramith.shadowamp.ui.T
import com.aramith.shadowamp.ui.Tick
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.max

class MainActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent {
            // Use ShadowAmp's own text size, not the watch's font-size setting, so screens keep their layout.
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1f)
            ) { WatchApp(vm) }
        }
    }
}

/** What the watch screens control: the watch's own player, or ShadowAmp on the phone. */
interface Ctl {
    val remote: Boolean
    val isPlaying: Boolean
    val positionMs: Long
    val durationMs: Long
    val currentIndex: Int
    val count: Int
    fun titleAt(i: Int): String
    fun durAt(i: Int): Long
    val nowTitle: String?
    val error: String?
    val shuffle: Boolean
    val repeatMode: Int
    val vol: Int
    val volMax: Int
    fun volStep(d: Int)
    fun playPause()
    fun previous()
    fun next()
    fun playIndex(i: Int)
    fun toggleShuffle()
    fun cycleRepeat()
    val eqOn: Boolean
    val eqAuto: Boolean
    val preset: String
    fun band(i: Int): Float
    fun toggleEq()
    fun toggleAuto()
    fun applyPreset(n: String)
    fun setBand(i: Int, v: Float)
}

/** Plays on the watch itself (songs come through the phone when it's nearby, see WatchLink). */
class LocalCtl(private val vm: PlayerViewModel, private val audio: AudioManager, private val volState: MutableIntState) : Ctl {
    override val remote = false
    override val isPlaying get() = vm.isPlaying
    override val positionMs get() = vm.positionMs
    override val durationMs get() = vm.durationMs
    override val currentIndex get() = vm.currentIndex
    override val count get() = vm.queue.size
    override fun titleAt(i: Int) = vm.queue.getOrNull(i)?.display ?: ""
    override fun durAt(i: Int) = vm.queue.getOrNull(i)?.durationMs ?: 0L
    override val nowTitle get() = vm.queue.getOrNull(vm.currentIndex)?.display
    override val error get() = vm.playError
    override val shuffle get() = vm.shuffle
    override val repeatMode get() = vm.repeatMode
    override val vol get() = volState.intValue
    override val volMax = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    override fun volStep(d: Int) {
        volState.intValue = (volState.intValue + d).coerceIn(0, volMax)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volState.intValue, 0)
    }
    override fun playPause() = vm.playPause()
    override fun previous() = vm.previous()
    override fun next() = vm.next()
    override fun playIndex(i: Int) = vm.playIndex(i)
    override fun toggleShuffle() = vm.toggleShuffle()
    override fun cycleRepeat() = vm.cycleRepeat()
    override val eqOn get() = vm.eqOn
    override val eqAuto get() = vm.eqAuto
    override val preset get() = vm.preset
    override fun band(i: Int) = vm.bands[i]
    override fun toggleEq() = vm.toggleEq()
    override fun toggleAuto() = vm.toggleAuto()
    override fun applyPreset(n: String) = vm.applyPreset(n)
    override fun setBand(i: Int, v: Float) = vm.setBand(i, v)
}

/** "Phone remote": shows and controls what ShadowAmp on the phone is playing. */
class RemoteCtl(private val ctx: Context) : Ctl {
    private val s get() = RemoteClient.state
    private fun cmd(c: String) = RemoteClient.cmd(ctx, c)
    override val remote = true
    override val isPlaying get() = s.playing
    override val positionMs get() = s.pos
    override val durationMs get() = s.dur
    override val currentIndex get() = s.idx
    override val count get() = maxOf(s.count, RemoteClient.titles.size)
    override fun titleAt(i: Int) = RemoteClient.titles.getOrNull(i) ?: "${i + 1}"
    override fun durAt(i: Int) = 0L
    override val nowTitle get() = s.title.ifEmpty { null }
    override val error get() = s.err.ifEmpty { null }?.let { "PHONE: $it" }
    override val shuffle get() = s.shuffle
    override val repeatMode get() = s.repeat
    override val vol get() = s.vol
    override val volMax get() = s.volMax.coerceAtLeast(1)
    override fun volStep(d: Int) = RemoteClient.send(ctx, JSONObject().put("c", "vol").put("d", d))
    override fun playPause() = cmd("toggle")
    override fun previous() = cmd("prev")
    override fun next() = cmd("next")
    override fun playIndex(i: Int) = RemoteClient.send(ctx, JSONObject().put("c", "index").put("i", i))
    override fun toggleShuffle() = cmd("shuffle")
    override fun cycleRepeat() = cmd("repeat")
    override val eqOn get() = s.eqOn
    override val eqAuto get() = s.eqAuto
    override val preset get() = s.preset
    override fun band(i: Int) = s.bands.getOrElse(i) { 0f }
    override fun toggleEq() = cmd("eqOn")
    override fun toggleAuto() = cmd("eqAuto")
    override fun applyPreset(n: String) = RemoteClient.send(ctx, JSONObject().put("c", "preset").put("name", n))
    override fun setBand(i: Int, v: Float) = RemoteClient.send(ctx, JSONObject().put("c", "band").put("i", i).put("v", v.toDouble()))
}

@Composable
fun WatchApp(vm: PlayerViewModel) {
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val localVol = remember { androidx.compose.runtime.mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    var mode by remember { mutableStateOf(WatchLink.mode(ctx)) }
    val ctl: Ctl = remember(mode) { if (mode == WatchLink.MODE_REMOTE) RemoteCtl(ctx) else LocalCtl(vm, audio, localVol) }

    // In remote mode, keep asking the phone for updates while the watch app is open.
    DisposableEffect(mode) {
        if (mode == WatchLink.MODE_REMOTE) RemoteClient.start(ctx)
        onDispose { RemoteClient.stop(ctx) }
    }
    LaunchedEffect(mode) {
        if (mode != WatchLink.MODE_REMOTE) return@LaunchedEffect
        var first = true
        while (true) {
            RemoteClient.send(ctx, JSONObject().put("c", "sub").put("full", first))
            first = false
            delay(20_000)
        }
    }
    val switchMode: () -> Unit = {
        val next = if (mode == WatchLink.MODE_REMOTE) WatchLink.MODE_WATCH else WatchLink.MODE_REMOTE
        // Only one of them plays at a time.
        if (next == WatchLink.MODE_WATCH) RemoteClient.cmd(ctx, "pause") else if (vm.isPlaying) vm.playPause()
        WatchLink.setMode(ctx, next)
        mode = next
    }

    val pager = rememberPagerState(pageCount = { 4 })
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val current = pager.currentPage == page
            when (page) {
                0 -> WatchPlayer(ctl, current)
                1 -> WatchPlaylist(vm, ctl, current)
                2 -> WatchEq(ctl)
                else -> WatchLibrary(vm, ctl, switchMode)
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            repeat(4) { i ->
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (pager.currentPage == i) Pal.Magenta else Pal.Groove))
            }
        }
    }
}

/**
 * Shows [content] at full size if it fits, otherwise shrinks it evenly until it does,
 * so nothing is cut off on smaller or rounder screens.
 */
@Composable
private fun FitToScreen(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content = content, modifier = modifier) { measurables, constraints ->
        val p = measurables.first().measure(
            constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
        )
        val s = if (constraints.hasBoundedHeight && p.height > constraints.maxHeight) {
            constraints.maxHeight.toFloat() / p.height
        } else 1f
        val w = if (constraints.hasBoundedWidth) constraints.maxWidth else p.width
        val h = if (constraints.hasBoundedHeight) constraints.maxHeight else p.height
        layout(w, h) {
            p.placeWithLayer((w - p.width) / 2, 0) {
                scaleX = s
                scaleY = s
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
            }
        }
    }
}

/** Turns the touch bezel (rotary input) into steps while this screen is showing. */
@Composable
private fun Modifier.bezel(active: Boolean, onStep: (Int) -> Unit): Modifier {
    val fr = remember { FocusRequester() }
    val step by rememberUpdatedState(onStep)
    var acc by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) { if (active) runCatching { fr.requestFocus() } }
    return this
        .onRotaryScrollEvent { e ->
            acc += e.verticalScrollPixels
            if (abs(acc) > 40f) {
                step(if (acc > 0) 1 else -1)
                acc = 0f
            }
            true
        }
        .focusRequester(fr)
        .focusable()
}

@Composable
private fun RoundButton(size: Dp, desc: String, onClick: () -> Unit, content: @Composable () -> Unit) {
    Bevel(onClick, Modifier.size(size).clip(CircleShape), desc) { content() }
}

@Composable
private fun Pill(label: String, on: Boolean?, onClick: () -> Unit, color: Color = Pal.Text) {
    Bevel(onClick, Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).padding(horizontal = 2.dp), label) {
        Spacer(Modifier.width(10.dp))
        if (on != null) Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) Pal.Cyan else Pal.LcdDim))
        T(label, 11.sp, color, FontWeight.Bold, spacing = 1.sp)
        Spacer(Modifier.width(10.dp))
    }
}

// ---------------- Player ----------------

@Composable
private fun WatchPlayer(vm: Ctl, active: Boolean) {
    val frac = if (vm.durationMs > 0) vm.positionMs.toFloat() / vm.durationMs else 0f

    Box(
        Modifier.fillMaxSize().bezel(active) { d -> vm.volStep(d) }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 6.dp.toPx()
            drawArc(Pal.Panel, 0f, 360f, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
            drawArc(Pal.Magenta, -90f, 360f * frac, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
        }
        FitToScreen(Modifier.fillMaxSize().padding(top = 16.dp, bottom = 26.dp)) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row {
                T("SHADOW", 11.sp, Pal.Text, FontWeight.Bold, spacing = 3.sp)
                T("AMP", 11.sp, Pal.Magenta, FontWeight.Bold, spacing = 3.sp)
                if (vm.remote) T(" · PHONE", 11.sp, Pal.Cyan, FontWeight.Bold, spacing = 2.sp)
            }
            LcdBox(Modifier.fillMaxWidth(0.66f), padding = 6.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    T(if (vm.isPlaying) "▶" else "II", 14.sp, Pal.Cyan, lcd = true)
                    Spacer(Modifier.width(6.dp))
                    T(com.aramith.shadowamp.Library.formatTime(vm.positionMs), 34.sp, Pal.Cyan, lcd = true)
                }
                val empty = if (vm.remote) {
                    if (RemoteClient.noPhone) "PHONE NOT FOUND · CHECK BLUETOOTH  ***  " else "WAITING FOR THE PHONE…  ***  "
                } else "SEND YOUR MUSIC FROM THE PHONE APP  ***  "
                val title = vm.error ?: (vm.nowTitle?.let { "${vm.currentIndex + 1}. $it  ***  " } ?: empty)
                T(
                    title, 17.sp, if (vm.error != null) Pal.Magenta else Pal.Cyan, lcd = true,
                    modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE)
                )
                if (vm.remote) T("PLAYING ON PHONE", 12.sp, Pal.Muted, lcd = true, modifier = Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
                else WatchSpectrum(vm.isPlaying)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundButton(44.dp, "Previous track", { vm.previous() }) { Ico(Icons.Prev, Pal.Text, 20.dp) }
                RoundButton(58.dp, if (vm.isPlaying) "Pause" else "Play", { vm.playPause() }) {
                    if (vm.isPlaying) Ico(Icons.Pause, Pal.Cyan, 28.dp, 2.4f) else Ico(Icons.Play, Pal.Cyan, 28.dp)
                }
                RoundButton(44.dp, "Next track", { vm.next() }) { Ico(Icons.Next, Pal.Text, 20.dp) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoundButton(38.dp, "Shuffle ${if (vm.shuffle) "on" else "off"}", { vm.toggleShuffle() }) {
                    Ico(Icons.Shuffle, if (vm.shuffle) Pal.Cyan else Pal.Dim, 16.dp)
                }
                T("VOL ${vm.vol * 100 / vm.volMax}", 15.sp, Pal.Muted, lcd = true)
                val repColor = when (vm.repeatMode) {
                    Player.REPEAT_MODE_ALL -> Pal.Cyan
                    Player.REPEAT_MODE_ONE -> Pal.Magenta
                    else -> Pal.Dim
                }
                RoundButton(38.dp, "Repeat mode", { vm.cycleRepeat() }) { Ico(Icons.Repeat, repColor, 16.dp) }
            }
        }
        }
    }
}

@Composable
private fun WatchSpectrum(playing: Boolean) {
    var bars by remember { mutableStateOf(FloatArray(16)) }
    val playingNow by rememberUpdatedState(playing)
    LaunchedEffect(Unit) {
        val buf = FloatArray(16)
        while (true) {
            AudioFx.spectrum(buf, playingNow)
            bars = buf.copyOf()
            delay(50)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (bars.size - 1)) / bars.size
        bars.forEachIndexed { i, v ->
            val h = max(2.dp.toPx(), v * size.height)
            drawRect(if (v > 0.8f) Pal.Magenta else Pal.Cyan, Offset(i * (w + gap), size.height - h), Size(w, h))
        }
    }
}

// ---------------- Playlist ----------------

@Composable
private fun WatchPlaylist(model: PlayerViewModel, vm: Ctl, active: Boolean) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var sortMode by remember { mutableIntStateOf(0) }
    LaunchedEffect(vm.currentIndex, active) {
        if (active && vm.currentIndex >= 0) list.scrollToItem(max(0, vm.currentIndex - 1))
    }
    Column(
        Modifier.fillMaxSize().padding(top = 18.dp).bezel(active) { d ->
            scope.launch { list.animateScrollBy(d * 120f) }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        T((if (vm.remote) "PHONE PLAYLIST · " else "PLAYLIST · ") + "${vm.count} SONGS", 11.sp, Pal.Muted, FontWeight.Bold, spacing = 2.sp)
        if (!vm.remote) {
            val labels = listOf("BY FOLDER", "BY ARTIST", "BY TITLE")
            Pill(labels[sortMode], null, {
                sortMode = (sortMode + 1) % 3
                when (sortMode) {
                    0 -> model.sortByFolder()
                    1 -> model.sortByArtist()
                    else -> model.sortByTitle()
                }
            }, Pal.Cyan)
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(bottom = 40.dp)
        ) {
            if (vm.count == 0) {
                val msg = if (vm.remote) "NOTHING PLAYING ON THE PHONE YET" else "NOTHING HERE YET. ON YOUR PHONE: LIBRARY › SEND TO WATCH"
                item { T(msg, 16.sp, Pal.Cyan, lcd = true, maxLines = 4, modifier = Modifier.fillMaxWidth(0.75f)) }
            }
            items(vm.count) { i ->
                val cur = i == vm.currentIndex
                Row(
                    Modifier
                        .fillMaxWidth(0.82f)
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (cur) Pal.Current else Pal.Lcd)
                        .clickable { vm.playIndex(i) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val fg = if (cur) Color.White else Pal.Cyan
                    T("${i + 1}. ${vm.titleAt(i)}", 17.sp, fg, lcd = true, modifier = Modifier.weight(1f))
                    val d = vm.durAt(i)
                    if (d > 0) T(com.aramith.shadowamp.Library.formatTime(d), 15.sp, if (cur) Pal.Magenta else Pal.Muted, lcd = true)
                }
            }
        }
    }
}

// ---------------- Equalizer ----------------

@Composable
private fun WatchEq(vm: Ctl) {
    var sel by remember { mutableIntStateOf(6) }
    val names = remember { PlayerViewModel.PRESETS.keys.toList() }
    FitToScreen(Modifier.fillMaxSize().padding(top = 16.dp, bottom = 26.dp)) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        T("EQUALIZER", 11.sp, Pal.Muted, FontWeight.Bold, spacing = 3.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Pill("ON", vm.eqOn, { vm.toggleEq() })
            Pill("AUTO", vm.eqAuto, { vm.toggleAuto() })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val idx = names.indexOf(vm.preset)
            RoundButton(36.dp, "Previous preset", { vm.applyPreset(names[if (idx <= 0) names.size - 1 else idx - 1]) }) { Ico(Icons.Back, Pal.Text, 14.dp, 2.4f) }
            T(vm.preset.ifEmpty { "CUSTOM" }, 22.sp, Pal.Magenta, lcd = true, modifier = Modifier.width(110.dp), align = androidx.compose.ui.text.style.TextAlign.Center)
            RoundButton(36.dp, "Next preset", { vm.applyPreset(names[(idx + 1) % names.size]) }) { Ico("M9 5l7 7-7 7", Pal.Text, 14.dp, 2.4f) }
        }
        LcdBox(Modifier.fillMaxWidth(0.7f).height(70.dp), padding = 0.dp) {
            Row(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
                for (i in 0 until 10) {
                    val v = vm.band(i)
                    Box(
                        Modifier.weight(1f).fillMaxSize().clickable { sel = i }
                            .semantics { contentDescription = "${AudioFx.LABELS[i]} hertz, ${v.toInt()} dB" }
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val mid = size.height / 2
                            val h = max(3.dp.toPx(), abs(v) / 12f * (mid - 3.dp.toPx()))
                            val top = if (v >= 0) mid - h else mid
                            val w = 8.dp.toPx()
                            val c = if (!vm.eqOn) Pal.PanelHi else if (i == sel) Pal.Magenta else Pal.Cyan
                            drawRoundRect(c, Offset(size.width / 2 - w / 2, top), Size(w, h), CornerRadius(2.dp.toPx()))
                        }
                    }
                }
            }
        }
        val v = vm.band(sel)
        T("${AudioFx.LABELS[sel]} HZ  ${if (v > 0) "+" else ""}${v.toInt()} DB", 20.sp, Pal.Cyan, lcd = true)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            RoundButton(46.dp, "Lower this band", { vm.setBand(sel, (v - 1f).coerceAtLeast(-12f)) }) { Ico(Icons.Minus, Pal.Text, 18.dp, 2.4f) }
            RoundButton(46.dp, "Raise this band", { vm.setBand(sel, (v + 1f).coerceAtMost(12f)) }) { Ico(Icons.Plus, Pal.Magenta, 18.dp, 2.4f) }
        }
    }
    }
}

// ---------------- Library ----------------

@Composable
private fun WatchLibrary(vm: PlayerViewModel, ctl: Ctl, switchMode: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(top = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        T("LIBRARY", 11.sp, Pal.Muted, FontWeight.Bold, spacing = 3.sp)
        // How the watch runs off the phone: tap to switch.
        Pill(if (ctl.remote) "PHONE REMOTE" else "PLAY ON WATCH", null, switchMode, Pal.Magenta)
        if (ctl.remote) {
            LcdBox(Modifier.fillMaxWidth(0.7f), padding = 6.dp) {
                val heard = RemoteClient.heardAt
                val status = when {
                    RemoteClient.noPhone -> "PHONE NOT FOUND · CHECK BLUETOOTH"
                    heard == 0L -> "LOOKING FOR THE PHONE…"
                    else -> "PHONE CONNECTED · ${ctl.count} SONGS"
                }
                T(status, 15.sp, if (RemoteClient.noPhone) Pal.Magenta else Pal.Cyan, lcd = true, maxLines = 3,
                    modifier = Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
            }
            T("The phone plays and connects to the NAS. Tap above to play on the watch instead.", 12.sp, Pal.Muted,
                maxLines = 4, modifier = Modifier.fillMaxWidth(0.72f), align = androidx.compose.ui.text.style.TextAlign.Center)
        } else {
        LcdBox(Modifier.fillMaxWidth(0.7f), padding = 6.dp) {
            T("${vm.libraryCount} SONGS", 20.sp, Pal.Cyan, lcd = true, modifier = Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
            val status = when {
                vm.scanning -> vm.scanText.ifEmpty { "SCANNING NAS…" }
                vm.scanMessage != null -> vm.scanMessage!!
                vm.nasSignedIn -> "SONGS COME THROUGH THE PHONE"
                else -> "NOT SET UP YET"
            }
            T(status, 15.sp, if (vm.scanning || vm.scanMessage != null) Pal.Magenta else Pal.Cyan, lcd = true, maxLines = 3,
                modifier = Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 36.dp)
        ) {
            itemsIndexed(vm.folders) { i, f ->
                Row(
                    Modifier.fillMaxWidth(0.8f).heightIn(min = 52.dp).clip(RoundedCornerShape(10.dp))
                        .background(Pal.Row).border(1.dp, Pal.Edge, RoundedCornerShape(10.dp))
                        .clickable(role = Role.Checkbox) { vm.toggleFolder(i) }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Ico(Icons.Folder, if (f.enabled) Pal.Magenta else Pal.Groove, 18.dp)
                    Column(Modifier.weight(1f)) {
                        T(f.name, 14.sp, Pal.Text, FontWeight.SemiBold)
                        T(if (f.enabled) "${f.count} songs" else "Skipped", 11.sp, if (f.enabled) Pal.Cyan else Pal.Dim)
                    }
                    Tick(f.enabled, { vm.toggleFolder(i) }, "Play ${f.name}")
                }
            }
            item {
                val from = if (vm.fromPhoneAt > 0) "Settings from phone · " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(vm.fromPhoneAt))
                else "On your phone: Library › SEND TO WATCH"
                T(from, 12.sp, Pal.Muted, maxLines = 2, modifier = Modifier.padding(top = 4.dp))
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("RESCAN", null, { vm.rescan() })
                    Pill("OFFLINE", null, { vm.saveOffline() }, Pal.Cyan)
                }
            }
            item {
                val mb = vm.savedBytes / (1024 * 1024)
                T(vm.offlineText.ifEmpty { "$mb MB SAVED ON WATCH" }, 15.sp, Pal.Muted, lcd = true, maxLines = 2)
            }
        }
        }
    }
}
