package com.ssingaram.radiotuner.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.service.SystemEqService
import com.ssingaram.radiotuner.tuner

enum class Tab(val label: String, val icon: ImageVector) {
    TUNER("Tuner", Icons.Rounded.Radio), STATIONS("Search", Icons.Rounded.Search), FAVOURITES("Favourites", Icons.Rounded.Star),
    MUSIC("Music", Icons.Rounded.LibraryMusic), EQ("Equalizer", Icons.Rounded.GraphicEq)
}

class MainActivity : ComponentActivity() {
    private val vm: TunerViewModel by viewModels()
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        val first = intent.getStringExtra("tab")?.let { n -> Tab.entries.firstOrNull { it.name == n } } ?: Tab.TUNER
        setContent { DeckTheme { TunerRoot(vm, first) } }
    }

    override fun onStart() {
        super.onStart()
        if (tuner.store.systemEq.value != SystemEqMode.OFF) SystemEqService.sync(this)
        vm.refreshMusic()
        tuner.syncer.onVisible(true)
    }

    override fun onStop() {
        super.onStop()
        tuner.syncer.onVisible(false)
    }
}

@Composable
private fun TunerRoot(vm: TunerViewModel, first: Tab) {
    var tab by rememberSaveable { mutableStateOf(first) }
    val now by vm.now.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    val message by vm.messages.collectAsStateWithLifecycle()
    LaunchedEffect(message) { message?.let { vm.messages.value = null; snack.showSnackbar(it) } }

    BackHandler(tab != Tab.TUNER) { tab = Tab.TUNER }

    BoxWithConstraints(Modifier.fillMaxSize().background(Deck.chassis)) {
        val wide = maxWidth >= 720.dp
        Row(Modifier.fillMaxSize()) {
            if (wide) NavigationRail(containerColor = Deck.panel) {
                Spacer(Modifier.weight(1f))
                Tab.entries.forEach { t ->
                    NavigationRailItem(tab == t, { tab = t }, { Icon(t.icon, null) }, label = { Text(t.label) }, colors = NavigationRailItemDefaults.colors(
                        selectedIconColor = Deck.lamp, selectedTextColor = Deck.lamp, indicatorColor = Deck.raised, unselectedIconColor = Deck.muted, unselectedTextColor = Deck.muted))
                }
                Spacer(Modifier.weight(1f))
            }
            Scaffold(Modifier.weight(1f), containerColor = Deck.chassis,
                // The side rail already clears the camera cutout on its edge.
                contentWindowInsets = if (wide) WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom) else ScaffoldDefaults.contentWindowInsets,
                snackbarHost = { SnackbarHost(snack) }, bottomBar = {
                Column(Modifier.background(Deck.panel)) {
                    if (tab != Tab.TUNER && now.mediaId != null) MiniPlayer(now, vm) { tab = Tab.TUNER }
                    if (!wide) NavigationBar(containerColor = Deck.panel, tonalElevation = 0.dp) {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(tab == t, { tab = t }, { Icon(t.icon, null) }, label = { Text(t.label, maxLines = 1) }, colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Deck.lamp, selectedTextColor = Deck.lamp, indicatorColor = Deck.raised, unselectedIconColor = Deck.muted, unselectedTextColor = Deck.muted))
                        }
                    } else Spacer(Modifier.navigationBarsPadding())
                }
            }) { pad ->
                Box(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad)) {
                    when (tab) {
                        Tab.TUNER -> TunerScreen(vm, now, wide) { tab = it }
                        Tab.STATIONS -> StationsScreen(vm, now)
                        Tab.FAVOURITES -> FavouritesScreen(vm, now) { tab = it }
                        Tab.MUSIC -> MusicScreen(vm, now)
                        Tab.EQ -> EqScreen(vm, now, wide)
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(now: Now, vm: TunerViewModel, onOpen: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open tuner", onClick = onOpen).padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(now.artwork, now.isStation, 42.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(now.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = now.error ?: if (now.buffering) "Connecting…" else now.song
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = if (now.error != null) Deck.record else Deck.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(vm::togglePlay, Modifier.size(52.dp)) {
            Icon(if (now.wantsToPlay) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (now.wantsToPlay) "Pause" else "Play", Modifier.size(32.dp), Deck.lamp)
        }
    }
