package com.ssingaram.radiotuner.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.core.RoomTune

@Composable
fun MicTuneCard(vm: TunerViewModel, parametric: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(14.dp), Arrangement.spacedBy(8.dp)) {
        SectionTitle("Tune with the microphone")
        Text("Plays a test sound on your speakers, listens where you sit, and sets the equalizer to suit that room or car.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        OutlinedButton({ vm.openMicTune(); open = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Measure my speakers") }
    }
    if (open) Dialog({ vm.closeMicTune(); open = false }, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { MicTunePage(vm, parametric) { vm.closeMicTune(); open = false } }
    }
}

@Composable
private fun MicTunePage(vm: TunerViewModel, startParametric: Boolean, close: () -> Unit) {
    val s by vm.mic.state.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    // Android lets only the app on screen use the microphone.
    LifecycleStartEffect(Unit) { onStopOrDispose { vm.mic.stop() } }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Tune with the microphone", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(close) { Icon(Icons.Rounded.Close, "Close", tint = Deck.text) }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp)) {
            val r = s.result
            when { r != null -> Found(vm, r, s, startParametric, close); s.started -> Measure(vm, s); else -> Prepare(vm, s) }
        }
    }
}

@Composable
private fun Prepare(vm: TunerViewModel, s: MicTuner.State) {
    val context = LocalContext.current
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> refused = !ok; if (ok) vm.mic.start() }
    Segments(RoomTune.Place.entries.map { it to it.label }, s.place, vm.mic::setPlace)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val lines = if (s.place == RoomTune.Place.CAR) listOf(
            "Park somewhere quiet. Close the windows and turn off the fan.",
            "Connect as usual, by Android Auto or Bluetooth, and set the car's own tone controls to the middle.",
            "Set the volume to where you normally play music, or slightly louder.",
            "Use the phone's own microphone: Android Auto stops the car's sound while the car's microphone is on, so that one can't hear the test.",
        ) else listOf(
            "Connect the phone to your speakers. Turn off other equalizers on them.",
            "Make the room quiet: fan, air conditioner and TV off.",
            "Set the volume to where you normally play music, or slightly louder.",
        )
        lines.forEachIndexed { i, t -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Text("${i + 1}", color = Deck.lamp, style = MaterialTheme.typography.titleMedium); Text(t) } }
    }
    Text("Listening with: ${s.micName}", style = MaterialTheme.typography.labelLarge, color = Deck.trace)
    if (vm.mic.ownSpeaker) Text("Nothing is connected right now, so the sound would come from this device's own speaker.", color = Deck.lamp, style = MaterialTheme.typography.bodyMedium)
    if (refused) Text("Android needs the Microphone permission for this. Turn it on under Permissions.", color = Deck.record)
    Button({
        if (vm.mic.allowed) vm.mic.start()
        else if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
        else ask.launch(Manifest.permission.RECORD_AUDIO)
    }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.small) { Text(if (refused && !vm.mic.allowed) "Open settings" else "Start") }
    Text("The recordings are used only to work out the setting, then discarded.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
}

@Composable
private fun Measure(vm: TunerViewModel, s: MicTuner.State) {
    val n = s.spots.size.coerceAtMost(s.steps.size - 1)
    Text("Spot ${n + 1} of ${s.steps.size}", style = MaterialTheme.typography.labelLarge, color = Deck.lamp)
    Text(s.steps[n], style = MaterialTheme.typography.headlineSmall)
    Text("Hold the phone upright and away from your body, with its bottom edge uncovered. Keep still and quiet for about 13 seconds. You'll hear a rising tone on the left, then on the right.", color = Deck.muted)
    if (s.problem != null) Text(s.problem, color = Deck.record)
    if (s.busy) {
        LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth())
        OutlinedButton(vm.mic::stop, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.small) { Text("Stop") }
    } else {
        Button(vm.mic::measure, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.small) { Text("Play the test sound") }
        if (s.spots.isNotEmpty()) OutlinedButton(vm.mic::finish, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Finish with ${s.spots.size} ${if (s.spots.size == 1) "spot" else "spots"}") }
    }
}

@Composable
private fun Found(vm: TunerViewModel, r: RoomTune.Result, s: MicTuner.State, startParametric: Boolean, close: () -> Unit) {
    var parametric by rememberSaveable { mutableStateOf(startParametric) }
    val eq by vm.store.eq.flow.collectAsStateWithLifecycle()
    val after = remember(r, parametric, eq) { RoomTune.expected(r, RoomTune.apply(eq, r, parametric)) }
    ResponsePlot(r, after)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) { Key("Measured", Deck.trace); Key("Target", Deck.muted); Key("Expected", Deck.lamp) }
    if (s.spots.any { it.speakers.size < 2 }) Text("Only one speaker could be heard in some spots. If you expected two, check the balance setting.", color = Deck.lamp)
    Text(if (s.usb) "Corrected from about 30 Hz to 16 kHz." else "Corrected from about 45 Hz to 6 kHz, easing off towards 12 kHz. Phone microphones aren't reliable in deep bass and high treble, so those are mostly left alone. A USB measurement microphone will reach further.",
        style = MaterialTheme.typography.bodySmall, color = Deck.muted)
    Segments(listOf(false to "10-band", true to "Parametric"), parametric, { parametric = it })
    Button({ vm.useMicTune(parametric); close() }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = MaterialTheme.shapes.small) { Text("Use this tuning") }
    OutlinedButton(vm.mic::again, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Measure again") }
}

@Composable
private fun Key(name: String, color: Color) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Box(Modifier.size(14.dp, 3.dp).background(color)); Text(name, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun ResponsePlot(r: RoomTune.Result, after: FloatArray) {
    val m = rememberTextMeasurer()
    Canvas(Modifier.fillMaxWidth().height(240.dp).clip(MaterialTheme.shapes.medium).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.medium)
        .semantics { contentDescription = "Measured sound against the target" }) {
        val h = size.height - 20.dp.toPx(); val range = 18f
        fun y(db: Float) = (h / 2 - db / range * h / 2).coerceIn(0f, h)
        // Shade what this microphone can't judge.
        val a = xOf(r.trusted.start / 2, size.width); val b = xOf(r.trusted.endInclusive * 2, size.width)
        drawRect(Deck.line.copy(alpha = 0.35f), Offset.Zero, Size(a, h)); drawRect(Deck.line.copy(alpha = 0.35f), Offset(b, 0f), Size(size.width - b, h))
        frequencyGrid(m, h)
        for (db in listOf(-12, -6, 0, 6, 12)) {
            drawLine(Deck.line.copy(alpha = if (db == 0) 1f else 0.4f), Offset(0f, y(db.toFloat())), Offset(size.width, y(db.toFloat())), 1f)
            if (db != 0) drawText(m.measure("%+d".format(db), axisStyle), topLeft = Offset(5.dp.toPx(), y(db.toFloat()) - 15.dp.toPx()))
        }
        fun line(v: FloatArray, c: Color, width: Float, dashed: Boolean = false) {
            val p = Path(); v.forEachIndexed { i, db -> val x = size.width * i / (v.size - 1); if (i == 0) p.moveTo(x, y(db)) else p.lineTo(x, y(db)) }
            drawPath(p, c, style = Stroke(width.dp.toPx(), pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx())) else null))
        }
        line(r.target, Deck.muted, 1.5f, true); line(r.measured, Deck.trace, 2f); line(after, Deck.lamp, 2.5f)
    }
}
