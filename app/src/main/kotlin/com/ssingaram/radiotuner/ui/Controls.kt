package com.ssingaram.radiotuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import coil3.compose.AsyncImage

/** A console push button. Its lamp bar lights when it is engaged. */
@Composable
fun DeckKey(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, lit: Boolean = false, lamp: Color = Deck.lamp, icon: ImageVector? = null,
            iconSize: Dp = 26.dp, enabled: Boolean = true, face: String? = null, art: String? = null) {
    Column(
        modifier.clip(MaterialTheme.shapes.small).background(if (lit) Deck.raised else Deck.panel).border(1.dp, Deck.line, MaterialTheme.shapes.small)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label; if (lit) selected = true }
            .defaultMinSize(48.dp, 52.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(3.dp).background(if (lit) lamp else Color.Transparent))
        Column(Modifier.weight(1f, false).fillMaxHeight().padding(horizontal = 6.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            val tint = if (!enabled) Deck.muted.copy(alpha = 0.4f) else if (lit) lamp else Deck.text
            if (icon != null) Icon(icon, null, Modifier.size(iconSize), tint)
            if (art != null) Artwork(art, true, 40.dp, Modifier.padding(bottom = 5.dp))
            if (icon == null) Text(face ?: label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = if (art != null) 1 else 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Transport(now: Now, recording: Boolean, favourite: Boolean, vm: TunerViewModel, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().height(64.dp), Arrangement.spacedBy(8.dp)) {
        DeckKey("Previous", vm::previous, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipPrevious, enabled = now.hasPrevious)
        DeckKey(if (now.wantsToPlay) "Pause" else "Play", vm::togglePlay, Modifier.weight(1.7f).fillMaxHeight(), lit = now.wantsToPlay,
            icon = if (now.wantsToPlay) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, iconSize = 36.dp)
        DeckKey("Next", vm::next, Modifier.weight(1f).fillMaxHeight(), icon = Icons.Rounded.SkipNext, enabled = now.hasNext)
        if (now.isStation) {
            DeckKey(if (recording) "Stop recording" else "Record", vm::toggleRecord, Modifier.weight(1f).fillMaxHeight(), lit = recording, lamp = Deck.record,
                icon = if (recording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord, enabled = recording || now.playing)
            DeckKey(if (favourite) "Remove from favourites" else "Add to favourites", { vm.currentStation()?.let(vm.store::toggleFavourite) },
                Modifier.weight(1f).fillMaxHeight(), lit = favourite, icon = if (favourite) Icons.Rounded.Star else Icons.Rounded.StarBorder)
        }
    }
}

@Composable
fun Artwork(url: String?, station: Boolean, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(MaterialTheme.shapes.small).background(Deck.glass), Alignment.Center) {
        Icon(if (station) Icons.Rounded.Radio else Icons.Rounded.MusicNote, null, Modifier.size(size * 0.5f), Deck.line)
        if (!url.isNullOrBlank()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
fun SearchField(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value, onChange, modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton({ onChange("") }) { Icon(Icons.Rounded.Clear, "Clear search") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Deck.glass, focusedContainerColor = Deck.glass), shape = MaterialTheme.shapes.small)
}

/** One line in any station or track list. */
@Composable
fun ListRow(title: String, details: String, art: String?, station: Boolean, active: Boolean, onClick: () -> Unit, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(if (active) Deck.panel else Color.Transparent).clickable(onClick = onClick)
        .padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(art, station, 46.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (active) Deck.lamp else Deck.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall, color = Deck.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
fun FavouriteButton(on: Boolean, name: String, onClick: () -> Unit) = IconButton(onClick) {
    Icon(if (on) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (on) "Remove $name from favourites" else "Add $name to favourites", tint = if (on) Deck.lamp else Deck.muted)
}

@Composable
fun Notice(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) =
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Deck.muted, textAlign = TextAlign.Center)
        if (action != null) Button(onAction, Modifier.padding(top = 8.dp), shape = MaterialTheme.shapes.small) { Text(action) }
    }

@Composable
fun <T> Segments(options: List<Pair<T, String>>, value: T, onPick: (T) -> Unit, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(Deck.glass).padding(3.dp), Arrangement.spacedBy(3.dp)) {
        options.forEach { (v, label) ->
            val on = v == value
            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(MaterialTheme.shapes.extraSmall).background(if (on) Deck.raised else Color.Transparent)
                .clickable(role = Role.Tab) { onPick(v) }.semantics { selected = on }.padding(4.dp), Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) Deck.lamp else Deck.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

/** Asks for one line of text or a number. */
@Composable
fun AskDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, number: Boolean = false, note: String? = null, valid: (String) -> Boolean = { it.isNotBlank() }, onDone: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(onDismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(v, { v = it }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text))
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        }
    }, confirmButton = { TextButton({ onDone(v.trim()) }, enabled = valid(v.trim())) { Text(confirm) } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun SwitchLine(title: String, on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, details: String? = null) =
    Row(modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (details != null) Text(details, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        }
        Switch(on, onChange, Modifier.semantics { contentDescription = title }, colors = SwitchDefaults.colors(
            checkedThumbColor = Deck.glass, checkedTrackColor = Deck.lamp, uncheckedThumbColor = Deck.muted, uncheckedTrackColor = Deck.glass, uncheckedBorderColor = Deck.line))
    }

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
