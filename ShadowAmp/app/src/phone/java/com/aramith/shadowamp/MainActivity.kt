package com.aramith.shadowamp

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aramith.shadowamp.ui.EqScreen
import com.aramith.shadowamp.ui.FoldersScreen
import com.aramith.shadowamp.ui.Ico
import com.aramith.shadowamp.ui.Icons
import com.aramith.shadowamp.ui.NasBrowseScreen
import com.aramith.shadowamp.ui.NasLoginScreen
import com.aramith.shadowamp.ui.NasRelayScreen
import com.aramith.shadowamp.ui.Pal
import com.aramith.shadowamp.ui.PlayerScreen
import com.aramith.shadowamp.ui.PlaylistScreen
import com.aramith.shadowamp.ui.T

class MainActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        setContent { ShadowAmpApp(vm) }
    }
}

@Composable
fun ShadowAmpApp(vm: PlayerViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = tab != 0 && vm.nasScreen == null) { tab = 0 }
    BackHandler(enabled = vm.nasScreen == "browse" && vm.nasPath != null) { vm.nasUp() }
    BackHandler(enabled = vm.nasScreen == "relay") { vm.nasScreen = "browse" }
    BackHandler(enabled = vm.nasScreen != null && vm.nasScreen != "relay" && !(vm.nasScreen == "browse" && vm.nasPath != null)) { vm.nasScreen = null }
    // safeDrawing keeps everything clear of the status bar, camera cut-out and Android's navigation buttons.
    BoxWithConstraints(Modifier.fillMaxSize().background(Pal.Bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        // A big screen held wide (a tablet like the Galaxy Tab in landscape): the player stays on the left,
        // and the playlist, EQ and library share the right side.
        val wide = maxWidth > maxHeight
        if (wide && maxWidth >= 900.dp) {
            // Tablet held sideways: player on the left, the rest on the right.
            TabletLayout(vm, tab, sideBySide = true) { tab = it }
        } else if (!wide && maxWidth >= 600.dp) {
            // Tablet held upright: player on top, the rest underneath.
            TabletLayout(vm, tab, sideBySide = false) { tab = it }
        } else {
    // On a tablet held upright, keep the phone layout to a comfortable width in the middle.
    Column(Modifier.fillMaxHeight().widthIn(max = 680.dp).fillMaxWidth().align(Alignment.TopCenter)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val go: (Int) -> Unit = { tab = it }
            when {
                vm.nasScreen == "login" -> NasLoginScreen(vm)
                vm.nasScreen == "browse" -> NasBrowseScreen(vm)
                vm.nasScreen == "relay" -> NasRelayScreen(vm)
                else -> when (tab) {
                0 -> PlayerScreen(vm, go)
                1 -> PlaylistScreen(vm, go)
                2 -> EqScreen(vm, go)
                else -> FoldersScreen(vm, go)
                }
            }
        }
        BottomNav(tab) { vm.nasScreen = null; tab = it }
    }
        }
    }
}

@Composable
private fun TabletLayout(vm: PlayerViewModel, tab: Int, sideBySide: Boolean, setTab: (Int) -> Unit) {
    // The second pane shows the playlist unless another tab was picked.
    val right = if (tab == 0) 1 else tab
    val player: @Composable () -> Unit = { PlayerScreen(vm, { if (it != 0) { vm.nasScreen = null; setTab(it) } }, tablet = true) }
    val rest: @Composable () -> Unit = { TabletRest(vm, right, setTab) }
    if (sideBySide) {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxHeight().weight(0.44f)) { player() }
            Box(Modifier.fillMaxHeight().width(1.dp).background(Pal.Panel))
            Box(Modifier.fillMaxHeight().weight(0.56f)) { rest() }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(0.48f)) { player() }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.Panel))
            Box(Modifier.fillMaxWidth().weight(0.52f)) { rest() }
        }
    }
}

@Composable
private fun TabletRest(vm: PlayerViewModel, right: Int, setTab: (Int) -> Unit) {
    run {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val go: (Int) -> Unit = { if (it != 0) setTab(it) }
                when {
                    vm.nasScreen == "login" -> NasLoginScreen(vm)
                    vm.nasScreen == "browse" -> NasBrowseScreen(vm)
                    vm.nasScreen == "relay" -> NasRelayScreen(vm)
                    else -> when (right) {
                        1 -> PlaylistScreen(vm, go)
                        2 -> EqScreen(vm, go)
                        else -> FoldersScreen(vm, go)
                    }
                }
            }
            SideNav(right) { vm.nasScreen = null; setTab(it) }
        }
    }
}

@Composable
private fun SideNav(tab: Int, onTab: (Int) -> Unit) {
    val items = listOf(
        1 to ("PLAYLIST" to Icons.List),
        2 to ("EQ" to Icons.Eq),
        3 to ("LIBRARY" to Icons.Folder)
    )
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.Panel))
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceAround) {
            items.forEach { (i, item) ->
                val (label, icon) = item
                val color = if (i == tab) Pal.Magenta else Pal.Muted
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Tab) { onTab(i) }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Ico(icon, color, 20.dp)
                    T(label, 10.sp, color, spacing = 1.sp)
                }
            }
        }
    }
}

@Composable
private fun BottomNav(tab: Int, onTab: (Int) -> Unit) {
    val items = listOf(
        "PLAYER" to Icons.PlayCircle,
        "PLAYLIST" to Icons.List,
        "EQ" to Icons.Eq,
        "LIBRARY" to Icons.Folder
    )
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Pal.Panel))
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceAround) {
            items.forEachIndexed { i, (label, icon) ->
                val color = if (i == tab) Pal.Magenta else Pal.Muted
                Column(
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.Tab) { onTab(i) }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Ico(icon, color, 20.dp)
                    T(label, 10.sp, color, spacing = 1.sp)
                }
            }
        }
    }
}
