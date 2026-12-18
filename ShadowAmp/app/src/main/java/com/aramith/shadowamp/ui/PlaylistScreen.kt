package com.aramith.shadowamp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.Library
import com.aramith.shadowamp.PlayerViewModel

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaylistScreen(vm: PlayerViewModel, go: (Int) -> Unit) {
    var showSort by remember { mutableStateOf(false) }
    val saveM3u = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        if (uri != null) vm.saveM3u(uri)
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenHeader("PLAYLIST") { go(0) }
        Panel("SHADOWAMP PLAYLIST EDITOR", Modifier.weight(1f).padding(bottom = 4.dp), gap = 8.dp) {
            LcdBox(Modifier.fillMaxWidth().height(44.dp), padding = 0.dp) {
                Row(
                    Modifier.fillMaxSize().padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Ico(Icons.Search, Pal.Cyan, 16.dp)
                    Box(Modifier.weight(1f).padding(start = 8.dp)) {
                        if (vm.search.isEmpty()) T("Jump to file…", 20.sp, Pal.LcdDim, lcd = true)
                        BasicTextField(
                            value = vm.search,
                            onValueChange = { vm.search = it },
                            singleLine = true,
                            textStyle = TextStyle(color = Pal.Cyan, fontSize = 20.sp, fontFamily = LcdFont),
                            cursorBrush = SolidColor(Pal.Cyan),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            val rows by remember {
                derivedStateOf {
                    val q = vm.search.trim().lowercase()
                    vm.queue.withIndex().filter { q.isEmpty() || it.value.display.lowercase().contains(q) }
                }
            }
            LcdBox(Modifier.weight(1f).fillMaxWidth(), padding = 4.dp) {
                if (vm.queue.isEmpty()) {
                    T("THE PLAYLIST IS EMPTY. TAP ADD TO PICK YOUR MUSIC FOLDERS.", 20.sp, Pal.Cyan, lcd = true, maxLines = 4, modifier = Modifier.padding(8.dp))
                }
                LazyColumn {
                    items(rows) { (i, t) ->
                        TrackRow(
                            i, t.title.ifBlank { t.display }, Library.lengthText(t.durationMs),
                            current = i == vm.currentIndex,
                            selected = t.uri in vm.selected,
                            sub = listOf(t.artist, t.directory.substringAfterLast('/')).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null },
                            playing = vm.isPlaying,
                            modifier = Modifier.combinedClickable(
                                onClick = { vm.toggleSelect(t.uri) },
                                onDoubleClick = { vm.playIndex(i) },
                                onLongClick = { vm.playIndex(i) }
                            )
                        )
                    }
                }
            }

            LcdBox(Modifier.fillMaxWidth(), padding = 6.dp) {
                Row {
                    T("${vm.selected.size} / ${vm.queue.size} SELECTED", 20.sp, Pal.Cyan, lcd = true, modifier = Modifier.weight(1f))
                    T(vm.totalTime(), 20.sp, Pal.Cyan, lcd = true)
                }
            }
            T("Tap to select · double-tap or hold to play", 11.sp, Pal.Muted)

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val m = Modifier.weight(1f).height(44.dp)
                PlButton("ADD", Icons.Plus, m) { go(3) }
                PlButton("REM", Icons.Minus, m) { vm.removeSelected() }
                PlButton("SEL", Icons.Check, m) { vm.selectAllOrNone() }
                PlButton(if (showSort) "CLOSE" else "SORT", Icons.Sort, m) { showSort = !showSort }
            }
            if (showSort) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val m = Modifier.weight(1f).height(44.dp)
                    Bevel({ vm.sortByFolder(); showSort = false }, m, "Sort by folder") {
                        T("BY FOLDER", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                    }
                    Bevel({ vm.sortByArtist(); showSort = false }, m, "Sort by artist") {
                        T("BY ARTIST", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                    }
                    Bevel({ vm.sortByTitle(); showSort = false }, m, "Sort by title") {
                        T("BY TITLE", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val m = Modifier.weight(1f).height(40.dp)
                Bevel({ vm.randomiseQueue() }, m) { T("RANDOMISE LIST", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp) }
                Bevel({ saveM3u.launch("ShadowAmp playlist.m3u") }, m) { T("SAVE .M3U", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp) }
            }
        }
    }
}

@Composable
private fun PlButton(label: String, icon: String, modifier: Modifier, onClick: () -> Unit) {
    Bevel(onClick, modifier) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Ico(icon, Pal.Text, 16.dp)
            T(label, 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp)
        }
    }
}
