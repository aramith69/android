package com.aramith.shadowamp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.PlayerViewModel
import com.aramith.shadowamp.audio.AudioFx
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun EqScreen(vm: PlayerViewModel, go: (Int) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ScreenHeader("EQUALIZER") { go(0) }
        Panel("SHADOWAMP EQUALIZER") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val m = Modifier.weight(1f).height(40.dp)
                Bevel({ vm.toggleEq() }, m, "Equalizer ${if (vm.eqOn) "on" else "off"}") {
                    Led(vm.eqOn); T("ON", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp)
                }
                Bevel({ vm.toggleAuto() }, m, "Auto preamp ${if (vm.eqAuto) "on" else "off"}") {
                    Led(vm.eqAuto); T("AUTO", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp)
                }
                Bevel({ vm.resetEq() }, m) { T("RESET", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp) }
            }

            LcdBox(Modifier.fillMaxWidth().height(72.dp), padding = 0.dp) {
                val color = if (vm.eqOn) Pal.Cyan else Pal.PanelHi
                val values = vm.bands.toList()
                Canvas(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp)) {
                    val mid = size.height / 2
                    drawLine(Pal.LcdDim, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
                    val slot = size.width / values.size
                    val w = 6.dp.toPx()
                    values.forEachIndexed { i, v ->
                        val h = maxOf(2.dp.toPx(), abs(v) / 12f * mid)
                        val top = if (v >= 0) mid - h else mid
                        drawRoundRect(color.copy(alpha = 0.45f), Offset(slot * i + slot / 2 - w / 2, top), Size(w, h), CornerRadius(2.dp.toPx()))
                    }
                    // the EQ curve through the band settings
                    val curve = androidx.compose.ui.graphics.Path()
                    values.forEachIndexed { i, v ->
                        val x = slot * i + slot / 2
                        val y = mid - v / 12f * mid
                        if (i == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
                    }
                    val line = if (vm.eqOn) Pal.Magenta else Pal.PanelHi
                    drawPath(curve, line.copy(alpha = 0.3f), style = androidx.compose.ui.graphics.drawscope.Stroke(5.dp.toPx()))
                    drawPath(curve, line, style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                BandColumn("PRE", vm.preamp, "Preamp") { vm.setPreampDb(it) }
                Box(Modifier.width(1.dp).height(190.dp).background(Pal.PanelHi))
                for (i in 0 until 10) {
                    BandColumn(AudioFx.LABELS[i], vm.bands[i], "${AudioFx.LABELS[i]} hertz") { vm.setBand(i, it) }
                }
            }
        }

        Panel("PRESETS", gap = 8.dp) {
            val names = PlayerViewModel.PRESETS.keys.toList()
            for (row in names.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (name in row) {
                        val on = vm.preset == name
                        Bevel({ vm.applyPreset(name) }, Modifier.weight(1f).height(38.dp), "$name preset") {
                            T(name, 12.sp, if (on) Pal.Cyan else Pal.Text, FontWeight.Bold, spacing = 1.sp)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }

        Panel("OUTPUT", gap = 6.dp) {
            Column {
                T(if (vm.crossfade == 0) "FADE BETWEEN TRACKS · OFF" else "FADE BETWEEN TRACKS · ${vm.crossfade} SEC", 11.sp, Pal.Muted, spacing = 2.sp)
                HSlider(vm.crossfade / 12f, { vm.setCrossfadeSec((it * 12f).roundToInt()) }, "Fade between tracks")
            }
            OptionRow("Replay gain (even out loudness)", vm.replayGain) { vm.toggleReplayGain() }
        }
    }
}

@Composable
private fun Led(on: Boolean) = ButtonLed(on)

@Composable
private fun BandColumn(label: String, value: Float, desc: String, onChange: (Float) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val txt = when {
            value > 0f -> "+" + fmt(value)
            else -> fmt(value)
        }
        T(txt, 16.sp, Pal.Cyan, lcd = true)
        VSlider(value, onChange, desc)
        T(label, 10.sp, Pal.Muted)
    }
}

private fun fmt(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)
