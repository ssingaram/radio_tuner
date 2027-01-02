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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.audio.OtherSound
import com.ssingaram.radiotuner.core.BuiltInPresets
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.EqSettings.Companion.MAX_GAIN
import com.ssingaram.radiotuner.core.FilterType
import com.ssingaram.radiotuner.core.ParamBand
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.service.SystemEqService
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt

private const val RANGE = 15f

fun hzText(f: Float) = if (f >= 1000) (if (f >= 10000) "%.1f kHz" else "%.2f kHz").format(f / 1000) else if (f >= 100) "%.0f Hz".format(f) else "%.1f Hz".format(f)
fun dbText(g: Float) = if (abs(g) < 0.05f) "0 dB" else "%+.1f dB".format(g)
private fun step(v: Float, s: Float) = (v / s).roundToInt() * s

@Composable
fun MiniCurve(s: EqSettings, modifier: Modifier) {
    val c = rememberCurve(s)
    Canvas(modifier.clip(MaterialTheme.shapes.extraSmall).background(Deck.glass).clearAndSetSemantics { }) {
        drawLine(Deck.line, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)
        eqCurve(c, RANGE, size.height, true)
    }
}

@Composable
fun EqScreen(vm: TunerViewModel, now: Now, wide: Boolean) {
    val eq by vm.store.eq.flow.collectAsStateWithLifecycle()
    var parametric by rememberSaveable { mutableStateOf(eq.parametricOn && !eq.graphicOn) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val sel = selected.coerceIn(0, (eq.bands.size - 1).coerceAtLeast(0))

    LaunchedEffect(Unit) { vm.loadHeadphones() }

    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
        PresetBar(vm, eq)
        val mode by vm.store.systemEq.flow.collectAsStateWithLifecycle()
        val others = mode != SystemEqMode.OFF && !now.playing
        var mayListen by remember { mutableStateOf(vm.otherSound.allowed) }
        LifecycleResumeEffect(Unit) { mayListen = vm.otherSound.allowed; onPauseOrDispose { } }
        CurveEditor(vm, eq, now, vm.otherSound.takeIf { others && mayListen }, parametric, sel, if (wide) 300 else 220) { selected = it }
        if (others) OtherAppsSpectrum(vm, mayListen) { mayListen = vm.otherSound.allowed }
        Segments(listOf(false to "10-band", true to "Parametric"), parametric, { parametric = it })
        AutoTuneCard(vm, parametric)
        MicTuneCard(vm, parametric)
        if (!parametric) {
            SwitchLine("10-band section", eq.graphicOn, { on -> vm.eq.edit { it.copy(graphicOn = on) } })
            Faders(eq.graphic, eq.enabled && eq.graphicOn) { i, g -> vm.eq.edit { s -> s.copy(graphicOn = true, graphic = s.graphic.toMutableList().also { it[i] = g }) } }
        } else {
            SwitchLine("Parametric section", eq.parametricOn, { on -> vm.eq.edit { it.copy(parametricOn = on) } })
            BandEditor(vm, eq, sel) { selected = it }
        }
        HorizontalDivider(color = Deck.line)
        SurroundLine(vm, eq)
        HorizontalDivider(color = Deck.line)
        VolumeLine(vm, eq)
        HorizontalDivider(color = Deck.line)
        InTheCar(vm)
        HorizontalDivider(color = Deck.line)
        OtherApps(vm)
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun PresetBar(vm: TunerViewModel, eq: EqSettings) {
    val name by vm.store.eqName.flow.collectAsStateWithLifecycle()
    val saved by vm.store.savedEqs.flow.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var save by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).background(Deck.panel).border(1.dp, Deck.line, MaterialTheme.shapes.small)
                .clickable(onClickLabel = "Choose a setting") { menu = true }.padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name.ifBlank { "Custom" }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, null, tint = Deck.muted)
            }
            DropdownMenu(menu, { menu = false }) {
                saved.forEach { e -> DropdownMenuItem({ Text(e.name, color = Deck.lamp) }, { menu = false; vm.eq.load(e.name) }) }
                if (saved.isNotEmpty()) HorizontalDivider(color = Deck.line)
                BuiltInPresets.all.filter { b -> saved.none { it.name == b.first } }.forEach { (n, _) -> DropdownMenuItem({ Text(n) }, { menu = false; vm.eq.load(n) }) }
            }
        }
        OutlinedButton({ save = true }, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save") }
        Switch(eq.enabled, { on -> vm.eq.edit { it.copy(enabled = on) } }, Modifier.semantics { contentDescription = "Equalizer" }, colors = SwitchDefaults.colors(
            checkedThumbColor = Deck.glass, checkedTrackColor = Deck.lamp, uncheckedThumbColor = Deck.muted, uncheckedTrackColor = Deck.glass, uncheckedBorderColor = Deck.line))
    }
    if (save) AskDialog("Save equalizer setting", name.takeIf { n -> BuiltInPresets.all.none { it.first == n } } ?: "", "Save", { save = false },
        note = "Kept under Favourites. Using an existing name replaces it.") { n ->
        vm.store.saveEq(n, vm.store.eq.value.copy(enabled = true)); vm.store.eqName.set(n); vm.messages.value = "“$n” saved to Favourites"; save = false
    }
}

@Composable
private fun CurveEditor(vm: TunerViewModel, eq: EqSettings, now: Now, other: OtherSound?, parametric: Boolean, sel: Int, heightDp: Int, onSelect: (Int) -> Unit) {
    val curve = rememberCurve(eq)
    val r = rememberReadings(vm.eq, now.playing, other, eq)
    val m = rememberTextMeasurer()
    val live by rememberUpdatedState(eq)
    val pick by rememberUpdatedState(onSelect)
    val gestures = if (!parametric) Modifier else Modifier.pointerInput(Unit) {
        val plotH = size.height - 20.dp.toPx(); val w = size.width.toFloat()
        fun at(b: ParamBand) = Offset(xOf(b.freq.toDouble(), w), plotH / 2 - (if (b.type.usesGain) b.gainDb else 0f) / RANGE * plotH / 2)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val hit = live.bands.indices.minByOrNull { (at(live.bands[it]) - down.position).getDistance() }
                ?.takeIf { (at(live.bands[it]) - down.position).getDistance() < 34.dp.toPx() } ?: return@awaitEachGesture
            down.consume()
            pick(hit)
            var p = at(live.bands[hit])
            drag(down.id) { ch ->
                p += ch.positionChange(); ch.consume()
                val f = hzOf(p.x, w).toFloat().coerceIn(EqSettings.MIN_FREQ, EqSettings.MAX_FREQ)
                val g = step((plotH / 2 - p.y) / (plotH / 2) * RANGE, 0.1f).coerceIn(-MAX_GAIN, MAX_GAIN)
                vm.eq.edit { s -> s.copy(parametricOn = true, bands = s.bands.toMutableList().also { l -> if (hit < l.size) l[hit] = l[hit].let { b -> b.copy(freq = f, gainDb = if (b.type.usesGain) g else b.gainDb) } }) }
            }
        }
    }
    Canvas(Modifier.fillMaxWidth().height(heightDp.dp).clip(MaterialTheme.shapes.medium).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.medium)
        .then(gestures).semantics { contentDescription = "Equalizer curve" }) {
        val h = size.height - 20.dp.toPx()
        frequencyGrid(m, h)
        for (db in listOf(-10, -5, 0, 5, 10)) {
            val y = h / 2 - db / RANGE * h / 2
            drawLine(Deck.line.copy(alpha = if (db == 0) 1f else 0.4f), Offset(0f, y), Offset(size.width, y), 1f)
            if (db != 0) drawText(m.measure("%+d".format(db), axisStyle), topLeft = Offset(5.dp.toPx(), y - 15.dp.toPx()))
        }
        spectrumBars(r, h, 0.3f)
        eqCurve(curve, RANGE, h, eq.enabled)
        if (parametric) eq.bands.forEachIndexed { i, b ->
            val c = Offset(xOf(b.freq.toDouble(), size.width), (h / 2 - (if (b.type.usesGain) b.gainDb else 0f) / RANGE * h / 2))
            val col = if (b.enabled && eq.parametricOn) Deck.cap(b.freq) else Deck.muted
            drawCircle(Deck.glass, 12.dp.toPx(), c)
            drawCircle(col, 11.dp.toPx(), c, style = if (i == sel) androidx.compose.ui.graphics.drawscope.Fill else Stroke(2.dp.toPx()))
            val t = m.measure("${i + 1}", axisStyle.copy(color = if (i == sel) Deck.glass else col))
            drawText(t, topLeft = c - Offset(t.size.width / 2f, t.size.height / 2f))
        }
    }
}

/** Under the curve while other apps are equalized: asks for the permission the spectrum needs, or says why it is empty. */
@Composable
private fun OtherAppsSpectrum(vm: TunerViewModel, allowed: Boolean, onAnswer: () -> Unit) {
    val context = LocalContext.current
    val state by vm.otherSound.state.collectAsStateWithLifecycle()
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> refused = !ok; onAnswer() }
    if (!allowed) Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("See the spectrum of other apps", style = MaterialTheme.typography.titleSmall)
            Text(if (refused) "Android needs the Microphone permission for this. Turn it on under Permissions." else "Android asks for the microphone permission. Radio Tuner only reads the phone's own sound and keeps none of it.",
                style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        }
        TextButton({
            if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            else ask.launch(Manifest.permission.RECORD_AUDIO)
        }) { Text(if (refused) "Settings" else "Allow") }
    } else Text(when (state) {
        OtherSound.State.LIVE -> "Showing sound from other apps"
        OtherSound.State.WAITING -> "Play something in another app to see its spectrum here."
        OtherSound.State.NOT_SHARED -> "Something is playing, but this phone doesn't share its sound, so there is no spectrum."
    }, style = MaterialTheme.typography.bodySmall, color = if (state == OtherSound.State.LIVE) Deck.trace else Deck.muted)
}

@Composable
private fun Faders(gains: List<Float>, on: Boolean, onChange: (Int, Float) -> Unit) {
    val names = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(horizontal = 4.dp, vertical = 10.dp)) {
        gains.forEachIndexed { i, g ->
            val cur by rememberUpdatedState(g)
            val change by rememberUpdatedState(onChange)
            val hz = EqSettings.GRAPHIC_FREQS[i].toFloat()
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (abs(g) < 0.05f) "0" else "%+.1f".format(g), style = MaterialTheme.typography.labelSmall, color = if (on) Deck.text else Deck.muted, maxLines = 1, softWrap = false)
                Canvas(
                    Modifier.fillMaxWidth().height(210.dp)
                        .semantics {
                            contentDescription = "${hzText(hz)}, ${dbText(g)}"
                            progressBarRangeInfo = ProgressBarRangeInfo(g, -MAX_GAIN..MAX_GAIN)
                            setProgress { v -> change(i, v.coerceIn(-MAX_GAIN, MAX_GAIN)); true }
                        }
                        .pointerInput(i) { detectTapGestures(onDoubleTap = { change(i, 0f) }) }
                        .pointerInput(i) {
                            var v = 0f
                            detectVerticalDragGestures(onDragStart = { v = cur }) { ch, dy ->
                                ch.consume()
                                v = (v - dy / (size.height - 34.dp.toPx()) * 2 * MAX_GAIN).coerceIn(-MAX_GAIN, MAX_GAIN)
                                val s = step(v, 0.5f)
                                if (s != cur) change(i, s)
                            }
                        },
                ) {
                    val pad = 17.dp.toPx(); val cx = size.width / 2; val travel = size.height - 2 * pad
                    fun y(db: Float) = pad + (1 - (db + MAX_GAIN) / (2 * MAX_GAIN)) * travel
                    for (db in listOf(-12f, -6f, 0f, 6f, 12f)) {
                        val half = if (db == 0f) 11.dp.toPx() else 7.dp.toPx()
                        drawLine(Deck.line, Offset(cx - half, y(db)), Offset(cx + half, y(db)), 1.dp.toPx())
                    }
                    drawLine(Deck.glass, Offset(cx, pad), Offset(cx, size.height - pad), 4.dp.toPx())
                    val col = if (on) Deck.cap(hz) else Deck.muted
                    drawLine(col, Offset(cx, y(0f)), Offset(cx, y(g)), 4.dp.toPx())
                    val w = minOf(size.width - 6.dp.toPx(), 26.dp.toPx()); val h = 30.dp.toPx()
                    drawRoundRect(Deck.glass, Offset(cx - w / 2, y(g) - h / 2 + 2.dp.toPx()), Size(w, h), CornerRadius(4.dp.toPx()))
                    drawRoundRect(col, Offset(cx - w / 2, y(g) - h / 2), Size(w, h), CornerRadius(4.dp.toPx()))
                    drawLine(Deck.glass, Offset(cx - w / 2, y(g)), Offset(cx + w / 2, y(g)), 2.dp.toPx())
                }
                Text(names[i], style = MaterialTheme.typography.labelSmall, color = Deck.muted, maxLines = 1)
            }
        }
    }
    Text("Drag a fader. Double-tap it to return to 0.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
}

@Composable
private fun BandEditor(vm: TunerViewModel, eq: EqSettings, sel: Int, onSelect: (Int) -> Unit) {
    fun change(f: (ParamBand) -> ParamBand) = vm.eq.edit { s -> s.copy(parametricOn = true, bands = s.bands.mapIndexed { i, b -> if (i == sel) f(b) else b }) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
        eq.bands.forEachIndexed { i, b ->
            DeckKey("Band ${i + 1}, ${hzText(b.freq)}", { onSelect(i) }, Modifier.width(52.dp).height(52.dp), lit = i == sel, lamp = Deck.cap(b.freq), face = "${i + 1}")
        }
        if (eq.bands.size < EqSettings.MAX_BANDS) DeckKey("Add a band", {
            vm.eq.edit { s -> s.copy(parametricOn = true, bands = s.bands + ParamBand(freq = 2000f)) }; onSelect(eq.bands.size)
        }, Modifier.width(52.dp).height(52.dp), icon = Icons.Rounded.Add)
    }
    val b = eq.bands.getOrNull(sel) ?: return
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(14.dp), Arrangement.spacedBy(6.dp)) {
        SwitchLine("Band ${sel + 1}", b.enabled, { on -> change { it.copy(enabled = on) } })
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
            FilterType.entries.forEach { t -> FilterChip(b.type == t, { change { it.copy(type = t) } }, { Text(t.label) }) }
        }
        val lo = ln(EqSettings.MIN_FREQ); val hi = ln(EqSettings.MAX_FREQ)
        Knob("Frequency", hzText(b.freq), (ln(b.freq) - lo) / (hi - lo), { x -> change { it.copy(freq = kotlin.math.exp(lo + x * (hi - lo))) } }, "Hz", "%.1f".format(b.freq)) { v -> change { it.copy(freq = v.coerceIn(EqSettings.MIN_FREQ, EqSettings.MAX_FREQ)) } }
        if (b.type.usesGain) Knob("Gain", dbText(b.gainDb), (b.gainDb + MAX_GAIN) / (2 * MAX_GAIN), { x -> change { it.copy(gainDb = step(x * 2 * MAX_GAIN - MAX_GAIN, 0.1f)) } }, "dB, from −12 to +12", "%.1f".format(b.gainDb), true) { v -> change { it.copy(gainDb = v.coerceIn(-MAX_GAIN, MAX_GAIN)) } }
        val ql = ln(EqSettings.MIN_Q); val qh = ln(EqSettings.MAX_Q)
        Knob("Q (width)", "%.2f".format(b.q), (ln(b.q) - ql) / (qh - ql), { x -> change { it.copy(q = kotlin.math.exp(ql + x * (qh - ql))) } }, "From 0.2 (wide) to 12 (narrow)", "%.2f".format(b.q)) { v -> change { it.copy(q = v.coerceIn(EqSettings.MIN_Q, EqSettings.MAX_Q)) } }
        if (eq.bands.size > 1) TextButton({ vm.eq.edit { s -> s.copy(bands = s.bands.filterIndexed { i, _ -> i != sel }) }; onSelect((sel - 1).coerceAtLeast(0)) }) { Text("Remove band", color = Deck.muted) }
    }
}

/** A labelled slider whose value can also be tapped and typed. */
@Composable
private fun Knob(label: String, value: String, pos: Float, onSlide: (Float) -> Unit, hint: String, typed: String, signed: Boolean = false, onType: (Float) -> Unit) {
    var ask by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(78.dp), style = MaterialTheme.typography.labelMedium, color = Deck.muted)
        Slider(pos.coerceIn(0f, 1f), onSlide, Modifier.weight(1f).semantics { contentDescription = label })
        Text(value, Modifier.width(86.dp).clip(MaterialTheme.shapes.extraSmall).clickable(onClickLabel = "Type a value") { ask = true }.background(Deck.glass).padding(horizontal = 8.dp, vertical = 10.dp),
            style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End, maxLines = 1)
    }
    if (ask) AskDialog(label, typed, "Set", { ask = false }, number = !signed, note = hint, valid = { it.replace(',', '.').replace('−', '-').toFloatOrNull() != null }) { onType(it.replace(',', '.').replace('−', '-').toFloat()); ask = false }
}

@Composable
private fun SurroundLine(vm: TunerViewModel, eq: EqSettings) = Column {
    SectionTitle("Surround")
    Knob("Width", if (eq.surround < 0.005f) "Off" else "%.0f %%".format(eq.surround * 100), eq.surround, { x -> vm.eq.edit { it.copy(surround = step(x, 0.05f)) } },
        "Percent, from 0 to 100", "%.0f".format(eq.surround * 100)) { v -> vm.eq.edit { it.copy(surround = (v / 100).coerceIn(0f, 1f)) } }
    Text("Opens up the space around the music. Voices stay in the centre.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
}

@Composable
private fun VolumeLine(vm: TunerViewModel, eq: EqSettings) {
    val matched = remember(eq) { EqDesign.of(eq.copy(enabled = true, keepVolume = true), 48000.0).preampDb.toFloat() }
    SwitchLine("Keep volume steady", eq.keepVolume, { on -> vm.eq.edit { it.copy(keepVolume = on, preampDb = if (on) it.preampDb else step(matched, 0.5f).coerceIn(-24f, 12f)) } },
        details = if (eq.keepVolume) "Matches the original loudness, so only the tone changes" else "Set the level yourself. The limiter still catches peaks.")
    if (!eq.keepVolume) Knob("Preamp", dbText(eq.preampDb), (eq.preampDb + 24f) / 36f, { x -> vm.eq.edit { it.copy(preampDb = step(x * 36 - 24, 0.5f)) } }, "dB, from −24 to +12", "%.1f".format(eq.preampDb), true) { v -> vm.eq.edit { it.copy(preampDb = v.coerceIn(-24f, 12f)) } }
}

@Composable
private fun InTheCar(vm: TunerViewModel) {
    val on by vm.store.carEqOn.flow.collectAsStateWithLifecycle()
    val car by vm.store.carEq.flow.collectAsStateWithLifecycle()
    val connected by vm.inCar.collectAsStateWithLifecycle()
    val saved by vm.store.savedEqs.flow.collectAsStateWithLifecycle()
    var pick by remember { mutableStateOf(false) }
    val name = car?.name.orEmpty()
    SwitchLine("Android Auto setting", on, vm.store.carEqOn::set, details = when {
        !on -> "The car uses whatever is set here"
        connected -> "In the car now, using $name. Changes you make now are kept for the car."
        else -> "Switches to $name in the car, then back again afterwards"
    })
    if (on) OutlinedButton({ pick = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Change car setting") }
    if (pick) AlertDialog({ pick = false }, title = { Text("Car setting") }, text = {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(saved.map { it.name } + BuiltInPresets.all.map { it.first }.filter { n -> saved.none { it.name == n } }) { n ->
                Row(Modifier.fillMaxWidth().clickable { vm.eq.setCarEq(n); pick = false }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(name == n, null, Modifier.padding(8.dp)); Text(n)
                }
            }
        }
    }, confirmButton = { TextButton({ pick = false }) { Text("Cancel") } })
}

@Composable
private fun OtherApps(vm: TunerViewModel) {
    val context = LocalContext.current
    val mode by vm.store.systemEq.flow.collectAsStateWithLifecycle()
    val status by SystemEqService.status.collectAsStateWithLifecycle()
    SectionTitle("Other apps")
    Segments(listOf(SystemEqMode.OFF to "Off", SystemEqMode.ALL_SOUND to "All sound", SystemEqMode.PER_APP to "Per app"), mode, { vm.store.systemEq.set(it); SystemEqService.sync(context) })
    Text(when (mode) {
        SystemEqMode.OFF -> "Use this equalizer for music and video apps too. Turn off any other equalizer first, such as Samsung's."
        SystemEqMode.ALL_SOUND -> "Uses Android's own audio effects, so it is a little less precise than inside Radio Tuner. Surround is not included."
        SystemEqMode.PER_APP -> "Works with apps that announce their playback, as most music players do. If the app was already playing, restart it."
    }, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.labelLarge, color = if ("refused" in status) Deck.record else Deck.trace)
}
