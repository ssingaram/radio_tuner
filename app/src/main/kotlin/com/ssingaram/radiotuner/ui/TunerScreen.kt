package com.ssingaram.radiotuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.BuildConfig
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.data.RecordFormat
import com.ssingaram.radiotuner.service.PlaybackService
import kotlinx.coroutines.delay
import kotlin.math.pow

const val CURVE_POINTS = 240

@Composable
fun rememberCurve(eq: EqSettings): FloatArray = remember(eq) {
    val d = EqDesign.of(eq.copy(enabled = true), 48000.0)
    FloatArray(CURVE_POINTS) { d.curveDb(20.0 * 1000.0.pow(it / (CURVE_POINTS - 1.0))).toFloat() }
}

fun clock(ms: Long): String = (ms / 1000).let { s -> if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

@Composable
fun TunerScreen(vm: TunerViewModel, now: Now, wide: Boolean, go: (Tab) -> Unit) {
    var settings by remember { mutableStateOf(false) }
    val rec by vm.recorder.status.collectAsStateWithLifecycle()
    val favs by vm.store.favourites.flow.collectAsStateWithLifecycle()
    val recents by vm.store.recents.flow.collectAsStateWithLifecycle()
    val favourite = favs.any { "st:${it.id}" == now.mediaId }

    val display: @Composable ColumnScope.() -> Unit = {
        DisplayPanel(vm, now, if (rec.active) rec.startedAt else 0)
        Transport(now, rec.active, favourite, vm)
        EqStrip(vm, go)
    }
    val keys: @Composable ColumnScope.() -> Unit = {
        val list = favs.ifEmpty { recents }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(if (favs.isNotEmpty() || recents.isEmpty()) "Favourites" else "Recent", Modifier.weight(1f))
            if (list.isNotEmpty()) TextButton({ go(if (favs.isNotEmpty()) Tab.FAVOURITES else Tab.STATIONS) }) { Text(if (favs.isNotEmpty()) "See all" else "Find more") }
        }
        if (list.isEmpty()) Notice("No stations saved yet", "Find a station, then tap its star. It will get its own button here.", "Search stations") { go(Tab.STATIONS) }
        else list.take(12).chunked(if (wide) 2 else 3).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                row.forEach { s ->
                    DeckKey(s.name, { vm.playStation(list, s) }, Modifier.weight(1f).height(92.dp), lit = "st:${s.id}" == now.mediaId, art = s.logo)
                }
                repeat((if (wide) 2 else 3) - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Radio Tuner", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Text("v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelMedium, color = Deck.muted)
            IconButton({ settings = true }, Modifier.offset(x = 12.dp)) { Icon(Icons.Rounded.Settings, "Settings", tint = Deck.muted) }
        }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.6f), Arrangement.spacedBy(12.dp), content = display)
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp), content = keys)
        } else { display(); Column(verticalArrangement = Arrangement.spacedBy(8.dp), content = keys) }
        Spacer(Modifier.height(16.dp))
    }
    if (settings) SettingsDialog(vm) { settings = false }
}

@Composable
private fun DisplayPanel(vm: TunerViewModel, now: Now, recordingSince: Long) {
    val fmt by PlaybackService.format.collectAsStateWithLifecycle()
    val eq by vm.store.eq.flow.collectAsStateWithLifecycle()
    val curve = rememberCurve(eq)
    val r = rememberReadings(vm.eq, now.playing)
    val m = rememberTextMeasurer()
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.medium).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val (lamp, state) = when {
                now.error != null -> Deck.record to "Stopped"
                now.buffering -> Deck.lamp to "Connecting"
                now.playing && now.isStation -> Deck.trace to "On air"
                now.playing -> Deck.trace to "Playing"
                now.mediaId != null -> Deck.muted to "Paused"
                else -> Deck.muted to "Ready"
            }
            Box(Modifier.size(9.dp).clip(CircleShape).background(lamp))
            Text(state, Modifier.padding(start = 7.dp), style = MaterialTheme.typography.labelMedium, color = lamp)
            if (recordingSince > 0) {
                var t by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(recordingSince) { while (true) { t = System.currentTimeMillis(); delay(500) } }
                Box(Modifier.padding(start = 16.dp).size(9.dp).clip(CircleShape).background(Deck.record))
                Text("Recording ${clock((t - recordingSince).coerceAtLeast(0))}", Modifier.padding(start = 7.dp), style = MaterialTheme.typography.labelMedium, color = Deck.record)
            }
            Spacer(Modifier.weight(1f))
            fmt?.takeIf { now.mediaId != null }?.let { f ->
                val kbps = if (f.kbps > 0) f.kbps else vm.currentStation()?.bitrate ?: 0
                Text(listOfNotNull(f.codec, if (kbps > 0) "$kbps kbps" else null, if (f.sampleRate > 0) "%.1f kHz".format(f.sampleRate / 1000.0) else null).joinToString("  "),
                    style = MaterialTheme.typography.labelMedium, color = Deck.muted)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (now.mediaId != null) Artwork(now.artwork, now.isStation, 76.dp, Modifier.padding(end = 14.dp))
            Column(Modifier.weight(1f).heightIn(min = 76.dp), Arrangement.Center) {
            Text(now.name.ifBlank { "Nothing playing" }, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = now.error ?: now.song.ifBlank { if (now.mediaId == null) "Pick a station or a track to start" else "" }
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.titleMedium, color = if (now.error != null) Deck.record else Deck.lamp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(if (LocalConfiguration.current.screenHeightDp < 480) 84.dp else 170.dp).clearAndSetSemantics { }) {
            val h = size.height - 20.dp.toPx()
            frequencyGrid(m, h)
            spectrumBars(r, h, 0.75f)
            eqCurve(curve, 15f, h, eq.enabled)
        }
        LevelMeters(r)
        if (!now.isStation && now.durationMs > 0) SeekLine(vm, now)
    }
}

@Composable
private fun SeekLine(vm: TunerViewModel, now: Now) {
    var pos by remember(now.mediaId) { mutableLongStateOf(vm.positionMs) }
    var drag by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(now.mediaId, now.playing) { while (true) { pos = vm.positionMs; delay(500) } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(clock(drag?.let { (it * now.durationMs).toLong() } ?: pos), Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium, color = Deck.muted)
        Slider(drag ?: (pos.toFloat() / now.durationMs).coerceIn(0f, 1f), { drag = it }, Modifier.weight(1f),
            onValueChangeFinished = { drag?.let { pos = (it * now.durationMs).toLong(); vm.seek(pos) }; drag = null })
        Text(clock(now.durationMs), Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium, color = Deck.muted, textAlign = TextAlign.End)
    }
}

@Composable
private fun EqStrip(vm: TunerViewModel, go: (Tab) -> Unit) {
    val eq by vm.store.eq.flow.collectAsStateWithLifecycle()
    val name by vm.store.eqName.flow.collectAsStateWithLifecycle()
    Row(verticalAlignment = Alignment.CenterVertically) {
        SwitchLine("Equalizer", eq.enabled, { on -> vm.eq.edit { it.copy(enabled = on) } }, Modifier.weight(1f), if (eq.enabled) name.ifBlank { "Custom, not saved" } else "Off")
        TextButton({ go(Tab.EQ) }, Modifier.padding(start = 8.dp)) { Text("Adjust") }
    }
}

@Composable
private fun SettingsDialog(vm: TunerViewModel, onDismiss: () -> Unit) {
    val fmt by vm.store.recordFormat.flow.collectAsStateWithLifecycle()
    AlertDialog(onDismiss, title = { Text("Settings") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            SyncSection(vm)
            SectionTitle("Record stations as", Modifier.padding(top = 8.dp))
            Segments(listOf(RecordFormat.ORIGINAL to "Original", RecordFormat.WITH_EQ to "With equalizer"), fmt, vm.store.recordFormat::set)
            Text(if (fmt == RecordFormat.ORIGINAL) "MP3 and AAC stations are saved exactly as broadcast. Other formats are saved as WAV." else "Saves what you hear as a 24-bit WAV file. About 16 MB a minute.",
                style = MaterialTheme.typography.bodySmall, color = Deck.muted)
            SectionTitle("Android Auto", Modifier.padding(top = 8.dp))
            Text("Because this app is not from the Play Store, open Android Auto's settings, tap Version ten times, then turn on “Unknown sources” in its developer settings.",
                style = MaterialTheme.typography.bodySmall, color = Deck.muted)
            Text("Version ${BuildConfig.VERSION_NAME}. Station list from radio-browser.info. Headphone data from AutoEq by Jaakko Pasanen, MIT licence.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        }
    }, confirmButton = { TextButton(onDismiss) { Text("Close") } })
}
