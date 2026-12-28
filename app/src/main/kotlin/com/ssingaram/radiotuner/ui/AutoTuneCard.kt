package com.ssingaram.radiotuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.core.AutoTune
import com.ssingaram.radiotuner.core.Headphone

/** One-tap tuning of the section on screen towards the Harman curve, with or without a wider stage. */
@Composable
fun AutoTuneCard(vm: TunerViewModel, parametric: Boolean) {
    val all by vm.headphones.collectAsStateWithLifecycle()
    val device by vm.connected.collectAsStateWithLifecycle()
    val picks by vm.store.tunePicks.flow.collectAsStateWithLifecycle()
    val wide by vm.store.tuneWide.flow.collectAsStateWithLifecycle()
    val undo by vm.beforeTune.collectAsStateWithLifecycle()
    var pick by remember { mutableStateOf(false) }
    val found = remember(device, all) { device?.let { AutoTune.match(it, all) } }
    // Your own pick for this device wins, then the device's name. Never a model picked for something else.
    val target = remember(all, picks, found, device) {
        val mine = picks[device.orEmpty()]
        all.firstOrNull { it.name == mine } ?: if (mine == AutoTune.general.name) AutoTune.general else found ?: AutoTune.general
    }

    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Deck.panel).padding(14.dp), Arrangement.spacedBy(10.dp)) {
        SectionTitle("Auto tune")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Listening on", style = MaterialTheme.typography.labelMedium, color = Deck.muted)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small).background(Deck.glass).border(1.dp, Deck.line, MaterialTheme.shapes.small)
                .clickable(onClickLabel = "Choose headphones") { pick = true }.padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(target.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, null, tint = Deck.muted)
            }
            Text(when {
                target === AutoTune.general && device != null && found == null -> "“$device” is connected but not in the list. Pick the closest model, or use this general balance."
                target === AutoTune.general -> "A general Harman-style balance. Pick your headphones for a true match."
                else -> (if (target === found) "Connected now. " else "") +
                    if (target.kind == Headphone.Kind.STYLE) "Tunes to a Harman-style curve." else "Tunes to the ${target.kind.target} target."
            }, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        }
        Segments(listOf(false to "Harman", true to "Harman + surround"), wide, vm.store.tuneWide::set)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({ vm.autoTune(target, parametric, wide) }, Modifier.weight(1f).heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) {
                Text(if (parametric) "Tune the parametric" else "Tune the 10-band")
            }
            if (undo != null) OutlinedButton(vm::undoTune, Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Undo") }
        }
    }
    if (pick) HeadphoneDialog(all, { pick = false }) { h -> vm.pickHeadphone(h, device); pick = false }
}

@Composable
private fun HeadphoneDialog(all: List<Headphone>, onDismiss: () -> Unit, onPick: (Headphone) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, all) { AutoTune.search(q, all) }
    AlertDialog(onDismiss, title = { Text("Listening on") }, text = {
        Column {
            SearchField(q, "Brand or model", { q = it })
            LazyColumn(Modifier.height(380.dp).padding(top = 8.dp)) {
                item { PickLine(AutoTune.general.name, "Also for headphones that aren't listed", Deck.lamp) { onPick(AutoTune.general) } }
                items(shown) { h -> PickLine(h.name, h.kind.target, Deck.text) { onPick(h) } }
                if (shown.isEmpty() && all.isNotEmpty()) item { Text("No model matches “$q”.", Modifier.padding(12.dp), color = Deck.muted) }
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
private fun PickLine(name: String, details: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) =
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp)) {
        Text(name, style = MaterialTheme.typography.titleSmall, color = color)
        Text(details, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
    }
