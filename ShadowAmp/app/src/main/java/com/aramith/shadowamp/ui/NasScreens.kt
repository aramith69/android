package com.aramith.shadowamp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.PlayerViewModel

@Composable
fun NasLoginScreen(vm: PlayerViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ScreenHeader("CONNECT TO NAS") { vm.nasScreen = null }
        Panel("QNAP SIGN-IN", gap = 8.dp) {
            T("Use the same details as Qfile Pro.", 13.sp, Pal.Muted, maxLines = 2)
            Field("Connection name", vm.nasName, { vm.nasName = it })
            Field("Home address (LAN IP)", vm.nasHost, { vm.nasHost = it }, KeyboardType.Uri)
            Field("Away address (Tailscale 100.x or myQNAPcloud, optional)", vm.nasRemote, { vm.nasRemote = it }, KeyboardType.Uri)
            T("Qfile shows both under Connection Information: LAN IP, and DDNS (yourname.myqnapcloud.com). ShadowAmp tries home first and switches by itself.", 12.sp, Pal.Muted, maxLines = 4)
            Field("User name", vm.nasUser, { vm.nasUser = it })
            Field("NAS password", vm.nasPassword, { vm.nasPassword = it }, KeyboardType.Password, password = true)
            Field("Port (leave blank to detect)", vm.nasPort, { vm.nasPort = it.filter(Char::isDigit) }, KeyboardType.Number)
            OptionRow("Secure login (SSL)", vm.nasSsl) { vm.nasSsl = !vm.nasSsl }
            if (!vm.nasSsl) T("Without SSL your password is sent unencrypted. Keep it on when using mobile data.", 12.sp, Pal.Magenta, maxLines = 3)
            if (vm.nasNeedCode) Field("2-step verification code", vm.nasCode, { vm.nasCode = it.filter(Char::isDigit).take(8) }, KeyboardType.Number)

            vm.nasCertPrompt?.let { fp ->
                LcdBox(Modifier.fillMaxWidth()) {
                    T("THE NAS USES ITS OWN SECURITY CERTIFICATE", 18.sp, Pal.Magenta, lcd = true, maxLines = 2)
                    T("FINGERPRINT $fp", 16.sp, Pal.Cyan, lcd = true, maxLines = 2)
                    T("Qfile accepts this too. Only trust it if this is your NAS.", 12.sp, Pal.Muted, maxLines = 3)
                }
                Bevel({ vm.nasTrustCertificate() }, Modifier.fillMaxWidth().height(48.dp)) {
                    T("TRUST THIS NAS AND CONNECT", 12.sp, Pal.Magenta, FontWeight.Bold, spacing = 1.sp)
                }
            }

            vm.nasError?.let { T(it, 13.sp, Pal.Magenta, maxLines = 30) }
            if (vm.nasBusy && vm.nasProgress.isNotEmpty()) T(vm.nasProgress, 18.sp, Pal.Cyan, lcd = true, maxLines = 2)

            Bevel({ vm.nasLogin() }, Modifier.fillMaxWidth().height(50.dp)) {
                T(if (vm.nasBusy) "CONNECTING…" else "CONNECT", 13.sp, Pal.Cyan, FontWeight.Bold, spacing = 2.sp)
            }
        }
        Panel("ON MOBILE DATA", gap = 6.dp) {
            T(
                "At home ShadowAmp uses the LAN address, going straight over Wi-Fi if a VPN is in the way. Away from home it switches to the DDNS address, like Qfile. " +
                    "Songs you've played are kept on the phone (up to 1 GB), so replays don't use data.",
                13.sp, Pal.Muted, maxLines = 8
            )
        }
    }
}

@Composable
fun NasBrowseScreen(vm: PlayerViewModel) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ScreenHeader("NAS FOLDERS") { vm.nasScreen = null }
        Panel("PICK A MUSIC FOLDER", Modifier.weight(1f), gap = 8.dp) {
            LcdBox(Modifier.fillMaxWidth()) {
                T(vm.nasLabel.uppercase(), 16.sp, Pal.Muted, lcd = true)
                T(vm.nasPath ?: "SHARED FOLDERS", 20.sp, Pal.Cyan, lcd = true, maxLines = 2)
            }
            vm.nasError?.let { T(it, 13.sp, Pal.Magenta, maxLines = 14) }
            LcdBox(Modifier.weight(1f).fillMaxWidth(), padding = 4.dp) {
                LazyColumn {
                    if (vm.nasPath != null) {
                        item { FolderRow(".. UP ONE LEVEL") { vm.nasUp() } }
                    }
                    if (vm.nasBusy) {
                        item { T("LOADING…", 20.sp, Pal.Magenta, lcd = true, modifier = Modifier.padding(8.dp)) }
                    } else if (vm.nasEntries.isEmpty()) {
                        item { T("NO FOLDERS HERE", 20.sp, Pal.LcdDim, lcd = true, modifier = Modifier.padding(8.dp)) }
                    }
                    items(vm.nasEntries) { e -> FolderRow(e.name) { vm.nasOpen(e.path) } }
                }
            }
            Bevel({ vm.nasUseFolder() }, Modifier.fillMaxWidth().height(50.dp)) {
                val ok = vm.nasPath != null
                T(
                    if (ok) "USE THIS FOLDER" else "OPEN A SHARED FOLDER FIRST",
                    13.sp, if (ok) Pal.Magenta else Pal.Dim, FontWeight.Bold, spacing = 2.sp
                )
            }
            if (vm.nasHasRelay) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T("AWAY ACCESS: QNAP RELAY ✓", 16.sp, Pal.Cyan, lcd = true, modifier = Modifier.weight(1f))
                    Bevel({ vm.openRelaySetup() }, Modifier.height(40.dp).weight(0.6f)) { T("REDO", 11.sp, Pal.Text, FontWeight.Bold) }
                }
            } else {
                Bevel({ vm.openRelaySetup() }, Modifier.fillMaxWidth().height(48.dp)) {
                    T("SET UP AWAY ACCESS (QNAP ACCOUNT)", 12.sp, Pal.Cyan, FontWeight.Bold, spacing = 1.sp)
                }
            }
            Bevel({ vm.nasSignOut() }, Modifier.fillMaxWidth().height(44.dp)) {
                T("SIGN OUT OF NAS", 12.sp, Pal.Muted, FontWeight.Bold, spacing = 1.sp)
            }
        }
    }
}

@Composable
private fun FolderRow(name: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Ico(Icons.Folder, Pal.Magenta, 20.dp)
        T(name, 20.sp, Pal.Cyan, lcd = true, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    keyboard: KeyboardType = KeyboardType.Text,
    password: Boolean = false
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        T(label.uppercase(), 11.sp, Pal.Muted, spacing = 1.sp)
        val shape = RoundedCornerShape(3.dp)
        Box(
            Modifier.fillMaxWidth().height(46.dp).clip(shape).background(Pal.Lcd).border(1.dp, Pal.Groove, shape)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = TextStyle(color = Pal.Cyan, fontSize = 22.sp, fontFamily = LcdFont),
                cursorBrush = SolidColor(Pal.Cyan),
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
