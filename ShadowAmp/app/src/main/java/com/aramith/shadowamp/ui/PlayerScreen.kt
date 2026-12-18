package com.aramith.shadowamp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.aramith.shadowamp.Library
import com.aramith.shadowamp.PlayerViewModel
import com.aramith.shadowamp.audio.AudioFx
import kotlinx.coroutines.delay
import kotlin.math.max

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(vm: PlayerViewModel, go: (Int) -> Unit, tablet: Boolean = false) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // On a tablet the deck gets bigger dials, a bigger record and clock, and the visualiser fills the space.
    val big = tablet && maxWidth >= 520.dp
    val gap = if (big) 12.dp else 8.dp
    Column(
        Modifier.fillMaxSize().padding(horizontal = if (big) 14.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LogoMark(if (big) 40.dp else 30.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row {
                    T("SHADOW", if (big) 26.sp else 20.sp, Pal.Text, FontWeight.Bold, spacing = if (big) 6.sp else 4.sp)
                    T("AMP", if (big) 26.sp else 20.sp, Pal.Magenta, FontWeight.Bold, spacing = if (big) 6.sp else 4.sp)
                }
                val build = "BUILD " + (com.aramith.shadowamp.BuildConfig.VERSION_CODE - 100)
                T(if (vm.nasSignedIn) "DJ EDITION · $build · " + vm.nasLabel.uppercase() else "DJ EDITION · $build", if (big) 11.sp else 10.sp, Pal.Dim, spacing = 3.sp)
            }
            Bevel({ go(3) }, Modifier.size(44.dp), desc = "Music folders") { Ico(Icons.Folder, Pal.Magenta, 22.dp) }
        }

        val track = vm.queue.getOrNull(vm.currentIndex)

        Panel("MAIN DECK", if (tablet) Modifier.weight(1f).padding(bottom = 4.dp) else Modifier, gap = gap) {
            LcdBox(if (tablet) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth(), padding = if (big) 12.dp else 8.dp) {
                Column(
                    if (tablet) Modifier.weight(1f).fillMaxWidth() else Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(if (big) 10.dp else 7.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (big) 16.dp else 10.dp)) {
                        SpinningRecord(vm.isPlaying, if (big) 120.dp else 62.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                Modifier.clickable { vm.showRemaining = !vm.showRemaining }
                                    .semantics { contentDescription = "Time. Tap to switch between played and remaining" },
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val icon = when {
                                    vm.isPlaying -> "▶"
                                    vm.positionMs == 0L -> "■"
                                    else -> "II"
                                }
                                Lit(icon, if (big) 26.sp else 18.sp)
                                val left = Library.formatTime(max(0L, vm.durationMs - vm.positionMs))
                                LedClock(if (vm.showRemaining) left else Library.formatTime(vm.positionMs), if (big) 76.sp else 46.sp)
                                T((if (vm.showRemaining) "+" + Library.formatTime(vm.positionMs) else "-$left"), if (big) 22.sp else 16.sp, Deck.LcdText2, lcd = true)
                            }
                            val err = vm.playError
                            val title = if (err != null) "$err  ***  "
                            else if (track == null) "SHADOWAMP  ***  PICK YOUR MUSIC FOLDERS IN LIBRARY  ***"
                            else "${vm.currentIndex + 1}. ${track.display} (${Library.formatTime(track.durationMs.takeIf { it > 0 } ?: vm.durationMs)})  ***  "
                            Lit(
                                title, if (big) 28.sp else 21.sp, if (err != null) Pal.Magenta else Pal.Cyan,
                                Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Badge((if (vm.kbps > 0) "${vm.kbps}" else "---") + " KBPS", Pal.Cyan, Deck.BadgeCyan, if (big) 18.sp else 15.sp)
                                Badge((if (vm.khz > 0) "${vm.khz}" else "--") + " KHZ", Pal.Cyan, Deck.BadgeCyan, if (big) 18.sp else 15.sp)
                                Badge(if (vm.stereo) "STEREO" else "MONO", Pal.Magenta, Deck.BadgePink, if (big) 18.sp else 15.sp)
                                if (big && vm.eqOn) Badge("EQ ON", Deck.Violet, Deck.BadgeViolet, 18.sp)
                            }
                        }
                    }
                    SpectrumDeck(
                        vm.isPlaying,
                        if (tablet) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(54.dp),
                        bars = if (big) 40 else 28
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (big) 14.dp else 8.dp)) {
                        Waveform(vm.isPlaying, Modifier.weight(1f).height(if (big) 44.dp else 30.dp))
                        VuMeters(vm.isPlaying, Modifier.width(if (big) 170.dp else 92.dp), if (big) 16 else 12, if (big) 16.sp else 13.sp)
                    }
                }
            }

            var dragSeek by remember { mutableStateOf<Float?>(null) }
            val frac = if (vm.durationMs > 0) vm.positionMs.toFloat() / vm.durationMs else 0f
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T("SEEK", 10.sp, Pal.Muted, spacing = 2.sp, modifier = Modifier.weight(1f))
                    val shown = dragSeek?.let { (it * vm.durationMs).toLong() } ?: vm.positionMs
                    T("${Library.formatTime(shown)} / ${Library.formatTime(vm.durationMs)}", 15.sp, Pal.Cyan, lcd = true)
                }
                HSlider(
                    value = dragSeek ?: frac,
                    onChange = { dragSeek = it },
                    desc = "Seek",
                    color = Pal.Magenta,
                    onDone = { vm.seekTo((it * vm.durationMs).toLong()); dragSeek = null }
                )
            }

            val knobSize = if (big) 64.dp else 52.dp
            val knobs: @Composable (Modifier) -> Unit = { m ->
                Knob("VOL", "${(vm.volume * 100).toInt()}%", vm.volume, Pal.Cyan, "Volume", { vm.setVol(it) }, size = knobSize, modifier = m)
                val b = vm.balance
                Knob(
                    "BAL", if (kotlin.math.abs(b) < 0.02f) "C" else (if (b < 0) "L" else "R") + (kotlin.math.abs(b) * 50).toInt(),
                    (b + 1f) / 2f, Deck.Violet, "Balance",
                    { v -> val x = v * 2f - 1f; vm.setBalanceValue(if (kotlin.math.abs(x) < 0.04f) 0f else x) },
                    size = knobSize, modifier = m
                )
                val pre = vm.preamp
                Knob(
                    "GAIN", (if (pre > 0) "+" else "") + pre.toInt() + "dB", (pre + 12f) / 24f, Pal.Magenta, "Gain",
                    { v -> vm.setPreampDb((Math.round((v * 24f - 12f) * 2f) / 2f)) },
                    size = knobSize, modifier = m
                )
            }
            val transport: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val m = Modifier.weight(1f).height(if (big) 52.dp else 48.dp)
                    Bevel({ vm.previous() }, m, "Previous track") { Ico(Icons.Prev, Pal.Text) }
                    Bevel({ vm.playPause() }, Modifier.weight(1.4f).height(if (big) 52.dp else 48.dp), if (vm.isPlaying) "Pause" else "Play",
                        glow = if (vm.isPlaying) Pal.Cyan else null) {
                        if (vm.isPlaying) Ico(Icons.Pause, Pal.Cyan, 24.dp, 2.6f) else Ico(Icons.Play, Pal.Cyan, 24.dp)
                    }
                    if (!big) Bevel({ vm.stop() }, m, "Stop") { Ico(Icons.Stop, Pal.Text, 18.dp) }
                    Bevel({ vm.next() }, m, "Next track") { Ico(Icons.Next, Pal.Text) }
                }
            }
            val toggles: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val h = Modifier.height(if (big) 40.dp else 38.dp)
                    val shufColor = if (vm.shuffle) Pal.Cyan else Pal.Dim
                    Bevel({ vm.toggleShuffle() }, h.weight(3f), "Shuffle ${if (vm.shuffle) "on" else "off"}") {
                        ButtonLed(vm.shuffle)
                        T("SHUFFLE", 11.sp, shufColor, FontWeight.SemiBold, spacing = 1.sp)
                    }
                    val (repLabel, repColor) = when (vm.repeatMode) {
                        Player.REPEAT_MODE_ALL -> "REPEAT" to Pal.Cyan
                        Player.REPEAT_MODE_ONE -> "REPEAT 1" to Pal.Magenta
                        else -> "REPEAT" to Pal.Dim
                    }
                    Bevel({ vm.cycleRepeat() }, h.weight(3f), "Repeat mode") {
                        ButtonLed(vm.repeatMode != Player.REPEAT_MODE_OFF, repColor)
                        T(repLabel, 11.sp, repColor, FontWeight.SemiBold, spacing = 1.sp)
                    }
                    if (!tablet) {
                        Bevel({ go(2) }, h.weight(2f), "Equalizer") { T("EQ", 12.sp, Pal.Text, FontWeight.SemiBold) }
                        Bevel({ go(1) }, h.weight(2f), "Playlist") { T("PL", 12.sp, Pal.Text, FontWeight.SemiBold) }
                    }
                }
            }
            if (big) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    knobs(Modifier.weight(1f))
                    Column(Modifier.weight(2.2f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        transport()
                        toggles()
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { knobs(Modifier.weight(1f)) }
                transport()
                toggles()
            }
        }

        if (!tablet) Panel("UP NEXT", Modifier.weight(1f).padding(bottom = 4.dp), gap = 6.dp) {
            LcdBox(Modifier.weight(1f).fillMaxWidth(), padding = 3.dp) {
                if (vm.queue.isEmpty()) {
                    T(
                        "NO MUSIC YET. TAP HERE TO PICK THE FOLDERS YOUR MUSIC IS IN.",
                        20.sp, Pal.Cyan, lcd = true, maxLines = 4,
                        modifier = Modifier.fillMaxWidth().clickable { go(3) }.padding(8.dp)
                    )
                } else {
                    val list = rememberLazyListState()
                    LaunchedEffect(vm.currentIndex) {
                        if (vm.currentIndex >= 0) list.animateScrollToItem(max(0, vm.currentIndex - 1))
                    }
                    LazyColumn(state = list) {
                        itemsIndexed(vm.queue) { i, t ->
                            TrackRow(i, t.display, Library.lengthText(t.durationMs), i == vm.currentIndex, false, playing = vm.isPlaying) { vm.playIndex(i) }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
fun TrackRow(
    index: Int,
    name: String,
    time: String,
    current: Boolean,
    selected: Boolean,
    modifier: Modifier = Modifier,
    sub: String? = null,
    playing: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val bg = when {
        selected -> androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Pal.Selected, Pal.Selected))
        current -> androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(androidx.compose.ui.graphics.Color(0xFF4A0F43), androidx.compose.ui.graphics.Color(0xFF1A0A1A)))
        else -> androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Pal.Lcd, Pal.Lcd))
    }
    val fg = if (current || selected) androidx.compose.ui.graphics.Color.White else Pal.Cyan
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (sub != null) 50.dp else 38.dp)
            .background(bg)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        T("${index + 1}", if (sub != null) 18.sp else 19.sp, if (current) Pal.Magenta else androidx.compose.ui.graphics.Color(0xFF2C6D78), lcd = true)
        Column(Modifier.weight(1f)) {
            T(name, if (sub != null) 22.sp else 19.sp, fg, lcd = true)
            if (sub != null) T(sub, 16.sp, if (current) androidx.compose.ui.graphics.Color(0xFFE2A8D8) else Deck.LcdText2, lcd = true)
        }
        if (current) MiniBars(playing)
        T(time, 19.sp, fg, lcd = true)
    }
}

@Composable
private fun Spectrum(playing: Boolean) {
    var bars by remember { mutableStateOf(FloatArray(16)) }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(playing)
    LaunchedEffect(Unit) {
        val buf = FloatArray(16)
        while (true) {
            AudioFx.spectrum(buf, playingNow)
            bars = buf.copyOf()
            delay(40)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(34.dp)) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (bars.size - 1)) / bars.size
        bars.forEachIndexed { i, v ->
            val h = max(2.dp.toPx(), v * size.height)
            drawRect(
                if (v > 0.8f) Pal.Magenta else Pal.Cyan,
                Offset(i * (w + gap), size.height - h),
                Size(w, h)
            )
        }
    }
}
