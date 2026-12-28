package com.ssingaram.radiotuner.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.service.PlayerRemote
import com.ssingaram.radiotuner.service.SystemEqService
import kotlinx.coroutines.delay

private fun Context.show(vararg options: Intent) {
    for (i in options) try { startActivity(i); return } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
}

/** TIDAL plays in its own app; this page searches it, controls it and puts the equalizer on it. */
@Composable
fun TidalPage(vm: TunerViewModel) {
    val context = LocalContext.current
    val remote = vm.tidal
    var installed by remember { mutableStateOf(remote.installed) }
    LifecycleResumeEffect(remote) {
        installed = remote.installed
        onPauseOrDispose { }
    }
    if (!installed) {
        Notice("TIDAL isn't on this phone", "Install the TIDAL app and sign in there. Then you can search it, control it and use your equalizer on it from here.", "Get TIDAL") {
            context.show(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${PlayerRemote.TIDAL}")),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${PlayerRemote.TIDAL}")))
        }
        return
    }
    var q by rememberSaveable { mutableStateOf("") }
    fun find() { if (q.isNotBlank() && !remote.openLink(context, PlayerRemote.tidalSearch(q))) vm.messages.value = "TIDAL didn't open" }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OutlinedTextField(q, { q = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Search TIDAL") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { find() }),
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Deck.glass, focusedContainerColor = Deck.glass), shape = MaterialTheme.shapes.small)
            Button(::find, Modifier.heightIn(min = 52.dp), enabled = q.isNotBlank(), shape = MaterialTheme.shapes.small) { Text("Search") }
        }
        RemoteDeck(vm)
        OutlinedButton({ if (!remote.open(context)) vm.messages.value = "TIDAL didn't open" }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Open TIDAL") }
        HorizontalDivider(color = Deck.line)
        TidalEq(vm)
    }
}

@Composable
private fun RemoteDeck(vm: TunerViewModel) {
    val own by vm.now.collectAsStateWithLifecycle()
    val remote = vm.tidal
    var active by remember { mutableStateOf(remote.somethingPlaying) }
    // Remembered so that Play still works after pausing from here.
    var pausedHere by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(remote) { while (true) { active = remote.somethingPlaying; if (active) pausedHere = false; delay(700) } }
    // Media buttons go to whichever app played last, so leave them off while that is Radio Tuner itself.
    val playing = active && !own.playing
    val usable = playing || pausedHere && !own.playing
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.medium).padding(14.dp), Arrangement.spacedBy(12.dp)) {
        Text(when { playing -> "Playing"; usable -> "Paused"; else -> "Nothing playing in TIDAL" }, style = MaterialTheme.typography.titleMedium, color = if (playing) Deck.trace else Deck.text)
        Row(Modifier.fillMaxWidth().height(60.dp), Arrangement.spacedBy(8.dp)) {
            DeckKey("Previous in TIDAL", remote::previous, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipPrevious, enabled = usable)
            DeckKey(if (playing) "Pause TIDAL" else "Play TIDAL", { if (playing) { remote.pause(); pausedHere = true; active = false } else remote.play() },
                Modifier.weight(1.7f).fillMaxHeight(), lit = playing, icon = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, iconSize = 34.dp, enabled = usable)
            DeckKey("Next in TIDAL", remote::next, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipNext, enabled = usable)
        }
        Text(if (usable) "These buttons work the music app that played last." else "Start a song in TIDAL, then control it from here.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
    }
}

@Composable
private fun TidalEq(vm: TunerViewModel) {
    val context = LocalContext.current
    val mode by vm.store.systemEq.flow.collectAsStateWithLifecycle()
    val eq by vm.store.eq.flow.collectAsStateWithLifecycle()
    val name by vm.store.eqName.flow.collectAsStateWithLifecycle()
    val status by SystemEqService.status.collectAsStateWithLifecycle()
    val on = mode != SystemEqMode.OFF && eq.enabled
    SwitchLine("Equalizer on TIDAL", on, { want ->
        if (want) { vm.eq.edit { it.copy(enabled = true) }; if (mode == SystemEqMode.OFF) vm.store.systemEq.set(SystemEqMode.ALL_SOUND) }
        else vm.store.systemEq.set(SystemEqMode.OFF)
        SystemEqService.sync(context)
    }, details = if (on) "Using ${name.ifBlank { "your custom setting" }}. Other apps are included too." else "Uses your current setting from the Equalizer tab")
    if (on && status.isNotBlank()) Text(status, style = MaterialTheme.typography.labelLarge, color = if ("refused" in status) Deck.record else Deck.trace)
}
