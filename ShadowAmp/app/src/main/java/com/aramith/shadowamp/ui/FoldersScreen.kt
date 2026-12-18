package com.aramith.shadowamp.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.PlayerViewModel

@Composable
fun FoldersScreen(vm: PlayerViewModel, go: (Int) -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addFolder(uri)
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ScreenHeader("MUSIC FOLDERS") { go(0) }

        Panel("LIBRARY STATUS", gap = 8.dp) {
            if (vm.nasSignedIn) LcdBox(Modifier.fillMaxWidth(), padding = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Ico("M6 3h12a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM8 7h8M8 11h8", Pal.Cyan, 34.dp, 1.6f)
                    Column(Modifier.weight(1f)) {
                        Lit(vm.nasLabel.uppercase(), 22.sp)
                        T(if (vm.scanning) "SCANNING THE NAS…" else "CONNECTED · ${vm.libraryCount} SONGS", 16.sp, Deck.LcdText2, lcd = true)
                    }
                    LedDot(true)
                }
            }
            LcdBox(Modifier.fillMaxWidth()) {
                Row {
                    T("${vm.libraryCount} TRACKS", 22.sp, Pal.Cyan, lcd = true, modifier = Modifier.weight(1f))
                    T("${vm.folders.count { it.enabled }} FOLDERS", 22.sp, Pal.Cyan, lcd = true)
                }
                val status = when {
                    vm.scanning && vm.scanTotal == 0 -> vm.scanText.ifEmpty { "LOOKING FOR MUSIC…" }
                    vm.scanning -> "READING TAGS… ${vm.scanDone} / ${vm.scanTotal}"
                    vm.folders.isEmpty() -> "NO FOLDERS YET · TAP ADD FOLDER"
                    else -> "LIBRARY UP TO DATE"
                }
                T(status, 18.sp, if (vm.scanning) Pal.Magenta else Pal.Cyan, lcd = true)
                vm.scanMessage?.let { T(it, 16.sp, Pal.Magenta, lcd = true, maxLines = 8) }
                if (vm.detailsText.isNotEmpty()) T(vm.detailsText, 16.sp, Pal.Cyan, lcd = true, maxLines = 2)
                val frac = when {
                    !vm.scanning -> if (vm.folders.isEmpty()) 0f else 1f
                    vm.scanTotal == 0 -> 0.05f
                    else -> vm.scanDone.toFloat() / vm.scanTotal
                }
                Canvas(Modifier.fillMaxWidth().padding(top = 4.dp).height(8.dp)) {
                    drawRect(Pal.LcdDim, Offset.Zero, size)
                    drawRect(Pal.Cyan, Offset.Zero, Size(size.width * frac, size.height))
                }
            }
        }

        Panel("SCAN THESE FOLDERS", gap = 8.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (vm.folders.isEmpty()) {
                    run {
                        T(
                            "Tap PHONE FOLDER to pick music on this phone or its SD card, or NAS FOLDER to sign in to your QNAP and pick a folder there. Add as many as you like.",
                            14.sp, Pal.Muted, maxLines = 5, modifier = Modifier.padding(8.dp)
                        )
                    }
                }
                vm.folders.forEachIndexed { i, f ->
                    val shape = RoundedCornerShape(3.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .clip(shape)
                            .background(Pal.Row)
                            .border(1.dp, Pal.Edge, shape)
                            .clickable { vm.toggleFolder(i) }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Ico(Icons.Folder, if (f.enabled) Pal.Magenta else Pal.Groove, 22.dp)
                        Column(Modifier.weight(1f)) {
                            T(f.name, 15.sp, Pal.Text, FontWeight.SemiBold)
                            T(f.path, 11.sp, Pal.Muted)
                            T(if (f.enabled) "${f.count} tracks" else "Skipped", 11.sp, if (f.enabled) Pal.Cyan else Pal.Dim)
                        }
                        Tick(f.enabled, { vm.toggleFolder(i) }, "Scan ${f.name}")
                        Bevel({ vm.removeFolder(i) }, Modifier.size(40.dp), "Remove ${f.name}") { Ico(Icons.Close, Pal.Muted, 16.dp) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val m = Modifier.weight(1f).height(44.dp)
                Bevel({ pick.launch(null) }, m) {
                    Ico(Icons.Plus, Pal.Magenta, 16.dp)
                    T("PHONE FOLDER", 12.sp, Pal.Magenta, FontWeight.Bold, spacing = 1.sp)
                }
                Bevel({ vm.openNas() }, m) {
                    Ico(Icons.Plus, Pal.Cyan, 16.dp)
                    T("NAS FOLDER", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Bevel({ vm.rescan() }, Modifier.weight(1f).height(44.dp)) {
                    Ico(Icons.Rescan, Pal.Text, 16.dp)
                    T("RESCAN", 12.sp, Pal.Text, FontWeight.Bold, spacing = 1.sp)
                }
                Bevel({ vm.readSongDetails() }, Modifier.weight(1f).height(44.dp)) {
                    T(if (vm.detailsRunning) "STOP READING" else "READ SONG DETAILS", 12.sp,
                        if (vm.detailsRunning) Pal.Magenta else Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                }
            }
            if (vm.nasSignedIn) {
                T("NAS: ${vm.nasLabel}", 12.sp, Pal.Muted, modifier = Modifier.clickable { vm.openNas() })
            }
        }

        Panel("WATCH", gap = 8.dp) {
            T(vm.watchStatus.ifEmpty { "LOOKING FOR YOUR WATCH…" }, 18.sp, Pal.Cyan, lcd = true, maxLines = 2)
            T("Sends your NAS sign-in, folders, songs, playlist and EQ, so the watch needs no password or code.", 12.sp, Pal.Muted, maxLines = 3)
            Bevel({ vm.sendToWatch() }, Modifier.fillMaxWidth().height(44.dp)) {
                T(if (vm.watchBusy) "SENDING…" else "SEND TO WATCH", 13.sp, Pal.Magenta, FontWeight.Bold, spacing = 2.sp)
            }
        }

        Panel("OPTIONS", gap = 2.dp) {
            OptionRow("Include subfolders", vm.includeSubfolders) { vm.changeIncludeSubfolders(!vm.includeSubfolders) }
            OptionRow("Skip clips under 30 seconds", vm.skipShort) { vm.changeSkipShort(!vm.skipShort) }
            T("MP3 · FLAC · OGG · OPUS · M4A · AAC · WAV  ·  rescan after changing options", 15.sp, Pal.Muted, lcd = true, maxLines = 2)
        }
    }
}
