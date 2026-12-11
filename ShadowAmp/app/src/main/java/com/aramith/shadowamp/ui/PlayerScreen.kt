package com.aramith.shadowamp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
fun PlayerScreen(vm: PlayerViewModel, go: (Int) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Ico(Icons.Logo, Pal.Magenta, 26.dp)
            Spacer(Modifier.width(10.dp))
            T("SHADOW", 20.sp, Pal.Text, FontWeight.Bold, spacing = 4.sp)
            T("AMP", 20.sp, Pal.Magenta, FontWeight.Bold, spacing = 4.sp, modifier = Modifier.weight(1f))
            Bevel({ go(3) }, Modifier.size(44.dp), desc = "Music folders") { Ico(Icons.Folder, Pal.Magenta, 22.dp) }
        }

        val track = vm.queue.getOrNull(vm.currentIndex)

        Panel("SHADOWAMP") {
            LcdBox {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.width(132.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            Modifier.clickable { vm.showRemaining = !vm.showRemaining }
                                .semantics { contentDescription = "Time. Tap to switch between played and remaining" },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val icon = when {
                                vm.isPlaying -> "▶"
                                vm.positionMs == 0L -> "■"
                                else -> "II"
                            }
                            T(icon, 18.sp, Pal.Cyan, lcd = true)
                            Spacer(Modifier.width(6.dp))
                            val t = if (vm.showRemaining) "-" + Library.formatTime(max(0L, vm.durationMs - vm.positionMs))
                            else Library.formatTime(vm.positionMs)
                            T(t, 40.sp, Pal.Cyan, lcd = true)
                        }
                        Spectrum(vm.isPlaying)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val err = vm.playError
                        val title = if (err != null) "$err  ***  "
                        else if (track == null) "SHADOWAMP  ***  PICK YOUR MUSIC FOLDERS IN LIBRARY  ***"
                        else "${vm.currentIndex + 1}. ${track.display} (${Library.formatTime(track.durationMs.takeIf { it > 0 } ?: vm.durationMs)})  ***  "
                        T(
                            title, 22.sp, Pal.Cyan, lcd = true,
                            modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE)
                        )
                        val kb = if (vm.kbps > 0) "${vm.kbps}" else "---"
                        val kh = if (vm.khz > 0) "${vm.khz}" else "--"
                        T("$kb KBPS · $kh KHZ", 18.sp, Pal.Cyan, lcd = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            T("MONO", 18.sp, if (vm.stereo) Pal.LcdDim else Pal.Cyan, lcd = true)
                            T("STEREO", 18.sp, if (vm.stereo) Pal.Cyan else Pal.LcdDim, lcd = true)
                        }
                    }
                }
            }

            var dragSeek by remember { mutableStateOf<Float?>(null) }
            val frac = if (vm.durationMs > 0) vm.positionMs.toFloat() / vm.durationMs else 0f
            Column {
                T("SEEK", 11.sp, Pal.Muted, spacing = 2.sp)
                HSlider(
                    value = dragSeek ?: frac,
                    onChange = { dragSeek = it },
                    desc = "Seek",
                    color = Pal.Magenta,
                    onDone = { vm.seekTo((it * vm.durationMs).toLong()); dragSeek = null }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(2f)) {
                    T("VOLUME", 11.sp, Pal.Muted, spacing = 2.sp)
                    HSlider(vm.volume, { vm.setVol(it) }, "Volume")
                }
                Column(Modifier.weight(1f)) {
                    T("BALANCE", 11.sp, Pal.Muted, spacing = 2.sp)
                    HSlider((vm.balance + 1f) / 2f, { vm.setBalanceValue(it * 2f - 1f) }, "Balance")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val m = Modifier.weight(1f).height(46.dp)
                Bevel({ vm.previous() }, m, "Previous track") { Ico(Icons.Prev, Pal.Text) }
                Bevel({ vm.play() }, m, "Play") { Ico(Icons.Play, Pal.Cyan) }
                Bevel({ vm.pause() }, m, "Pause") { Ico(Icons.Pause, Pal.Text, stroke = 2.4f) }
                Bevel({ vm.stop() }, m, "Stop") { Ico(Icons.Stop, Pal.Text, 18.dp) }
                Bevel({ vm.next() }, m, "Next track") { Ico(Icons.Next, Pal.Text) }
                Bevel({ go(3) }, m, "Open folders") { Ico(Icons.Eject, Pal.Text) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val h = Modifier.height(40.dp)
                val shufColor = if (vm.shuffle) Pal.Cyan else Pal.Dim
                Bevel({ vm.toggleShuffle() }, h.weight(3f), "Shuffle ${if (vm.shuffle) "on" else "off"}") {
                    Ico(Icons.Shuffle, shufColor, 16.dp)
                    T("SHUFFLE", 12.sp, shufColor, FontWeight.SemiBold, spacing = 1.sp)
                }
                val (repLabel, repColor) = when (vm.repeatMode) {
                    Player.REPEAT_MODE_ALL -> "REPEAT" to Pal.Cyan
                    Player.REPEAT_MODE_ONE -> "REPEAT 1" to Pal.Magenta
                    else -> "REPEAT" to Pal.Dim
                }
                Bevel({ vm.cycleRepeat() }, h.weight(3f), "Repeat mode") {
                    Ico(Icons.Repeat, repColor, 16.dp)
                    T(repLabel, 12.sp, repColor, FontWeight.SemiBold, spacing = 1.sp)
                }
                Bevel({ go(2) }, h.weight(2f), "Equalizer") { T("EQ", 12.sp, Pal.Text, FontWeight.SemiBold) }
                Bevel({ go(1) }, h.weight(2f), "Playlist") { T("PL", 12.sp, Pal.Text, FontWeight.SemiBold) }
            }
        }

        Panel("PLAYLIST", Modifier.weight(1f).padding(bottom = 4.dp), gap = 6.dp) {
            LcdBox(Modifier.weight(1f).fillMaxWidth(), padding = 4.dp) {
                if (vm.queue.isEmpty()) {
                    T(
                        "NO MUSIC YET. TAP HERE TO PICK THE FOLDERS YOUR MUSIC IS IN.",
                        20.sp, Pal.Cyan, lcd = true, maxLines = 4,
                        modifier = Modifier.fillMaxWidth().clickable { go(3) }.padding(8.dp)
                    )
                } else {
                    val list = rememberLazyListState()
                    LaunchedEffect(vm.currentIndex) {
                        if (vm.currentIndex >= 0) list.animateScrollToItem(max(0, vm.currentIndex - 2))
                    }
                    LazyColumn(state = list) {
                        itemsIndexed(vm.queue) { i, t ->
                            TrackRow(i, t.display, Library.formatTime(t.durationMs), i == vm.currentIndex, false) { vm.playIndex(i) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TrackRow(index: Int, name: String, time: String, current: Boolean, selected: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val bg = when {
        selected -> Pal.Selected
        current -> Pal.Current
        else -> Pal.Lcd
    }
    val fg = if (current || selected) androidx.compose.ui.graphics.Color.White else Pal.Cyan
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .background(bg)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        T("${index + 1}. $name", 20.sp, fg, lcd = true, modifier = Modifier.weight(1f))
        T(time, 20.sp, fg, lcd = true)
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
