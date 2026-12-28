package com.ssingaram.radiotuner.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.service.PlayerAccessService
import com.ssingaram.radiotuner.service.PlayerRemote
import com.ssingaram.radiotuner.service.SystemEqService

private fun Context.show(vararg options: Intent) {
    for (i in options) try { startActivity(i); return } catch (e: ActivityNotFoundException) { } catch (e: SecurityException) { }
}

/** TIDAL plays in its own app; this page searches it, controls it and puts the equalizer on it. */
@Composable
fun TidalPage(vm: TunerViewModel) {
    val context = LocalContext.current
    val remote = vm.tidal
    var installed by remember { mutableStateOf(remote.installed) }
    var allowed by remember { mutableStateOf(remote.allowed) }
    LifecycleResumeEffect(remote) {
        installed = remote.installed; allowed = remote.allowed; remote.start()
        onPauseOrDispose { remote.stop() }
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
        if (allowed) RemoteDeck(vm) else AccessCard(context)
        OutlinedButton({ if (!remote.open(context)) vm.messages.value = "TIDAL didn't open" }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Open TIDAL") }
        HorizontalDivider(color = Deck.line)
        TidalEq(vm)
    }
}

@Composable
fun RemoteDeck(vm: TunerViewModel) {
    val now by vm.tidal.now.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.medium).padding(14.dp), Arrangement.spacedBy(14.dp)) {
        val n = now
        if (n == null) {
            Text("Nothing playing in TIDAL", style = MaterialTheme.typography.titleMedium)
            Text("Start a song in TIDAL and its controls appear here.", style = MaterialTheme.typography.bodyMedium, color = Deck.muted)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp)) {
                Artwork(null, false, 84.dp)
                n.art?.let { a -> Image(remember(a) { a.asImageBitmap() }, null, Modifier.fillMaxSize().clip(MaterialTheme.shapes.small)) }
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(if (n.playing) "Playing in TIDAL" else "Paused in TIDAL", style = MaterialTheme.typography.labelMedium, color = if (n.playing) Deck.trace else Deck.muted)
                Text(n.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (n.artist.isNotBlank()) Text(n.artist, style = MaterialTheme.typography.titleSmall, color = Deck.lamp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(Modifier.fillMaxWidth().height(60.dp), Arrangement.spacedBy(8.dp)) {
            DeckKey("Previous in TIDAL", vm.tidal::previous, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipPrevious)
            DeckKey(if (n.playing) "Pause TIDAL" else "Play TIDAL", vm.tidal::toggle, Modifier.weight(1.7f).fillMaxHeight(), lit = n.playing,
                icon = if (n.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, iconSize = 34.dp)
            DeckKey("Next in TIDAL", vm.tidal::next, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipNext)
        }
    }
}

@Composable
private fun AccessCard(context: Context) =
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        SectionTitle("Control TIDAL from here")
        Text("Android allows this through its notification access switch. Radio Tuner uses it only to show and control the song. It never reads your notifications.",
            style = MaterialTheme.typography.bodyMedium, color = Deck.muted)
        Button({
            val name = ComponentName(context, PlayerAccessService::class.java).flattenToString()
            val general = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            if (Build.VERSION.SDK_INT >= 30) context.show(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, name), general)
            else context.show(general)
        }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Turn on access") }
        if (Build.VERSION.SDK_INT >= 33) {
            Text("If Android says the setting is restricted, open App info, tap ⋮ at the top, choose “Allow restricted settings”, then try again.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
            TextButton({ context.show(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }) { Text("App info") }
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
