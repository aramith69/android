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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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

@Composable
fun WatchApp(vm: PlayerViewModel) {
    val pager = rememberPagerState(pageCount = { 4 })
    Box(Modifier.fillMaxSize().background(Pal.Bg)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val current = pager.currentPage == page
            when (page) {
                0 -> WatchPlayer(vm, current)
                1 -> WatchPlaylist(vm, current)
                2 -> WatchEq(vm)
                else -> WatchLibrary(vm)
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
private fun WatchPlayer(vm: PlayerViewModel, active: Boolean) {
    val ctx = LocalContext.current
    val audio = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) }
    var vol by remember { mutableIntStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    val track = vm.queue.getOrNull(vm.currentIndex)
    val frac = if (vm.durationMs > 0) vm.positionMs.toFloat() / vm.durationMs else 0f

    Box(
        Modifier.fillMaxSize().bezel(active) { d ->
            vol = (vol + d).coerceIn(0, maxVol)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol, 0)
        }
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
            }
            LcdBox(Modifier.fillMaxWidth(0.66f), padding = 6.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    T(if (vm.isPlaying) "▶" else "II", 14.sp, Pal.Cyan, lcd = true)
                    Spacer(Modifier.width(6.dp))
                    T(com.aramith.shadowamp.Library.formatTime(vm.positionMs), 34.sp, Pal.Cyan, lcd = true)
                }
                val title = vm.playError ?: (track?.let { "${vm.currentIndex + 1}. ${it.display}  ***  " }
                    ?: "SEND YOUR MUSIC FROM THE PHONE APP  ***  ")
                T(
                    title, 17.sp, if (vm.playError != null) Pal.Magenta else Pal.Cyan, lcd = true,
                    modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE)
                )
                WatchSpectrum(vm.isPlaying)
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
                T("VOL ${vol * 100 / maxVol}", 15.sp, Pal.Muted, lcd = true)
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
private fun WatchPlaylist(vm: PlayerViewModel, active: Boolean) {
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
        T("PLAYLIST · ${vm.queue.size} SONGS", 11.sp, Pal.Muted, FontWeight.Bold, spacing = 2.sp)
        val labels = listOf("BY FOLDER", "BY ARTIST", "BY TITLE")
        Pill(labels[sortMode], null, {
            sortMode = (sortMode + 1) % 3
            when (sortMode) {
                0 -> vm.sortByFolder()
                1 -> vm.sortByArtist()
                else -> vm.sortByTitle()
            }
        }, Pal.Cyan)
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth().weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            contentPadding = PaddingValues(bottom = 40.dp)
        ) {
            if (vm.queue.isEmpty()) {
                item { T("NOTHING HERE YET. ON YOUR PHONE: LIBRARY › SEND TO WATCH", 16.sp, Pal.Cyan, lcd = true, maxLines = 4, modifier = Modifier.fillMaxWidth(0.75f)) }
            }
            itemsIndexed(vm.queue) { i, t ->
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
                    T("${i + 1}. ${t.display}", 17.sp, fg, lcd = true, modifier = Modifier.weight(1f))
                    if (t.durationMs > 0) T(com.aramith.shadowamp.Library.formatTime(t.durationMs), 15.sp, if (cur) Pal.Magenta else Pal.Muted, lcd = true)
                }
            }
        }
    }
}

// ---------------- Equalizer ----------------

@Composable
private fun WatchEq(vm: PlayerViewModel) {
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
                    val v = vm.bands[i]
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
        val v = vm.bands[sel]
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
private fun WatchLibrary(vm: PlayerViewModel) {
    Column(
        Modifier.fillMaxSize().padding(top = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        T("LIBRARY", 11.sp, Pal.Muted, FontWeight.Bold, spacing = 3.sp)
        LcdBox(Modifier.fillMaxWidth(0.7f), padding = 6.dp) {
            T("${vm.libraryCount} SONGS", 20.sp, Pal.Cyan, lcd = true, modifier = Modifier.fillMaxWidth(), align = androidx.compose.ui.text.style.TextAlign.Center)
            val status = when {
                vm.scanning -> vm.scanText.ifEmpty { "SCANNING NAS…" }
                vm.scanMessage != null -> vm.scanMessage!!
                vm.nasSignedIn -> vm.nasLabel.uppercase()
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
