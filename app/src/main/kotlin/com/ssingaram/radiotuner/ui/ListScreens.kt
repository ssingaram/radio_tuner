package com.ssingaram.radiotuner.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.core.BuiltInPresets
import com.ssingaram.radiotuner.core.Quality
import com.ssingaram.radiotuner.data.SavedEq
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.Track

private val GENRES = listOf("news", "talk", "pop", "rock", "jazz", "classical", "tamil", "bollywood", "chinese", "oldies", "electronic", "country", "ambient", "sports")

@Composable
fun StationsScreen(vm: TunerViewModel, now: Now) {
    val f by vm.finder.collectAsStateWithLifecycle()
    val favs by vm.store.favourites.flow.collectAsStateWithLifecycle()
    var pickCountry by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SearchField(f.text, "Station name or genre", vm::setText, Modifier.weight(1f))
            IconButton({ add = true }) { Icon(Icons.Rounded.Add, "Add a station by address", tint = Deck.text) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(f.country.isNotEmpty(), { pickCountry = true }, { Text(f.countryName.ifBlank { f.country.ifBlank { "All countries" } }) }, trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null) })
            FilterChip(f.hd, { vm.setHd(!f.hd) }, { Text("HD audio") })
            GENRES.forEach { g -> FilterChip(f.tag == g, { vm.setTag(g) }, { Text(g.replaceFirstChar(Char::uppercase)) }) }
        }
        if (f.hd) Text("Lossless, or ${Quality.HD_KBPS} kbps and above", Modifier.padding(horizontal = 16.dp), color = Deck.muted, style = MaterialTheme.typography.bodySmall)
        if (f.loading) LinearProgressIndicator(Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
        when {
            f.error -> Notice("The station list didn't load", "Check your connection and try again. Your favourites still work.", "Try again", vm::retry)
            f.results.isEmpty() && !f.loading && f.hd -> Notice("No HD stations found", if (f.country.isNotEmpty()) "Search every country, or turn off HD audio to see the rest." else "Try another word, or turn off HD audio to see the rest.",
                if (f.country.isNotEmpty()) "Search all countries" else "Turn off HD audio") { if (f.country.isNotEmpty()) vm.setCountry(null) else vm.setHd(false) }
            f.results.isEmpty() && !f.loading -> Notice("No stations found", if (f.country.isNotEmpty()) "Try another word, or search every country." else "Try a shorter name or a different genre.",
                if (f.country.isNotEmpty()) "Search all countries" else null) { vm.setCountry(null) }
            else -> LazyColumn(Modifier.fillMaxSize(), remember(f.results) { LazyListState() }, contentPadding = PaddingValues(8.dp)) {
                items(f.results, { it.id }) { s ->
                    ListRow(s.name, s.describe(f.country.isEmpty()), s.logo, true, now.mediaId == s.mediaId, { vm.playStation(f.results, s) }) {
                        FavouriteButton(favs.any { it.id == s.id }, s.name) { vm.store.toggleFavourite(s) }
                    }
                }
            }
        }
    }
    if (pickCountry) CountryDialog(vm) { pickCountry = false }
    if (add) AddStationDialog(vm) { add = false }
}

@Composable
private fun CountryDialog(vm: TunerViewModel, onDismiss: () -> Unit) {
    val all by vm.countries.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    AlertDialog(onDismiss, title = { Text("Country") }, text = {
        Column {
            SearchField(q, "Find a country", { q = it })
            LazyColumn(Modifier.height(360.dp).padding(top = 8.dp)) {
                if (q.isBlank()) item { Text("All countries", Modifier.fillMaxWidth().clickable { vm.setCountry(null); onDismiss() }.padding(12.dp), color = Deck.lamp) }
                items(all.filter { it.name.contains(q, true) }, { it.code }) { c ->
                    Row(Modifier.fillMaxWidth().clickable { vm.setCountry(c); onDismiss() }.padding(12.dp)) {
                        Text(c.name, Modifier.weight(1f)); Text("${c.count}", color = Deck.muted)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
private fun AddStationDialog(vm: TunerViewModel, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismiss, title = { Text("Add a station") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            OutlinedTextField(url, { url = it; problem = null }, label = { Text("Stream address") }, singleLine = true, isError = problem != null, supportingText = problem?.let { { Text(it) } })
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = {
        TextButton({ busy = true; vm.addByAddress(name, url) { e -> busy = false; if (e == null) onDismiss() else problem = e } }, enabled = url.isNotBlank() && !busy) { Text("Add and play") }
    }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun FavouritesScreen(vm: TunerViewModel, now: Now, go: (Tab) -> Unit) {
    var eqs by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Segments(listOf(false to "Stations", true to "Equalizer settings"), eqs, { eqs = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp))
        if (eqs) SavedEqList(vm, go) else FavouriteStations(vm, now, go)
    }
}

@Composable
private fun FavouriteStations(vm: TunerViewModel, now: Now, go: (Tab) -> Unit) {
    val favs by vm.store.favourites.flow.collectAsStateWithLifecycle()
    val linked by vm.store.stationEq.flow.collectAsStateWithLifecycle()
    var q by rememberSaveable { mutableStateOf("") }
    var attachTo by remember { mutableStateOf<Station?>(null) }
    var rename by remember { mutableStateOf<Station?>(null) }
    if (favs.isEmpty()) { Notice("No favourite stations yet", "Tap the star beside any station to keep it here.", "Search stations") { go(Tab.STATIONS) }; return }
    if (favs.size > 6) SearchField(q, "Search favourites", { q = it }, Modifier.padding(horizontal = 16.dp))
    val shown = favs.filter { it.name.contains(q, true) }
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(8.dp)) {
        items(shown, { it.id }) { s ->
            var menu by remember { mutableStateOf(false) }
            ListRow(s.name, linked[s.id]?.let { "Equalizer: $it" } ?: s.details, s.logo, true, now.mediaId == s.mediaId, { vm.playStation(favs, s) }) {
                FavouriteButton(true, s.name) { vm.store.toggleFavourite(s) }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More for ${s.name}", tint = Deck.muted) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Attach an equalizer setting") }, { menu = false; attachTo = s }, leadingIcon = { Icon(Icons.Rounded.GraphicEq, null) })
                        DropdownMenuItem({ Text("Move up") }, { menu = false; vm.store.favourites.update { l -> val i = l.indexOf(s); if (i > 0) l.toMutableList().apply { add(i - 1, removeAt(i)) } else l } },
                            leadingIcon = { Icon(Icons.Rounded.KeyboardArrowUp, null) }, enabled = favs.firstOrNull() != s)
                        DropdownMenuItem({ Text("Rename") }, { menu = false; rename = s }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    }
                }
            }
        }
    }
    attachTo?.let { s ->
        val saved by vm.store.savedEqs.flow.collectAsStateWithLifecycle()
        AlertDialog({ attachTo = null }, title = { Text("Equalizer for ${s.name}") }, text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                val names = listOf<String?>(null) + saved.map { it.name } + BuiltInPresets.all.map { it.first }.filter { n -> saved.none { it.name == n } }
                items(names) { n ->
                    Row(Modifier.fillMaxWidth().clickable {
                        vm.store.attachEq(s.id, n); attachTo = null
                        if (now.mediaId == s.mediaId) vm.eq.onStation(s.id)
                    }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(linked[s.id] == n, null, Modifier.padding(8.dp)); Text(n ?: "None. Keep my current setting")
                    }
                }
            }
        }, confirmButton = { TextButton({ attachTo = null }) { Text("Cancel") } })
    }
    rename?.let { s ->
        AskDialog("Rename station", s.name, "Rename", { rename = null }) { n -> vm.store.favourites.update { l -> l.map { if (it.id == s.id) it.copy(name = n) else it } }; rename = null }
    }
}

@Composable
private fun SavedEqList(vm: TunerViewModel, go: (Tab) -> Unit) {
    val saved by vm.store.savedEqs.flow.collectAsStateWithLifecycle()
    val current by vm.store.eqName.flow.collectAsStateWithLifecycle()
    var remove by remember { mutableStateOf<SavedEq?>(null) }
    if (saved.isEmpty()) { Notice("No saved equalizer settings yet", "Shape the sound in Equalizer, then tap Save to keep it here.", "Open equalizer") { go(Tab.EQ) }; return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        items(saved, { it.name }) { e ->
            val s = e.settings
            val parts = listOfNotNull("10-band".takeIf { s.graphicOn && s.graphic.any { it != 0f } }, "${s.bands.count { it.enabled }} parametric bands".takeIf { s.parametricOn })
            Row(Modifier.fillMaxWidth().clickable { vm.eq.load(e.name) }.padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                MiniCurve(s, Modifier.size(84.dp, 46.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(e.name, style = MaterialTheme.typography.titleSmall, color = if (current == e.name) Deck.lamp else Deck.text)
                    Text(parts.joinToString(" + ").ifBlank { "Flat" }, style = MaterialTheme.typography.bodySmall, color = Deck.muted)
                }
                IconButton({ remove = e }) { Icon(Icons.Rounded.Delete, "Delete ${e.name}", tint = Deck.muted) }
            }
        }
    }
    remove?.let { e ->
        AlertDialog({ remove = null }, title = { Text("Delete “${e.name}”?") }, text = { Text("Stations using it go back to your current setting.") },
            confirmButton = { TextButton({ vm.store.deleteEq(e.name); remove = null }) { Text("Delete") } }, dismissButton = { TextButton({ remove = null }) { Text("Cancel") } })
    }
}

@Composable
fun MusicScreen(vm: TunerViewModel, now: Now) {
    val context = LocalContext.current
    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; vm.refreshMusic() }
    val approve = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { vm.refreshMusic() }
    val tracks by vm.music.tracks.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableIntStateOf(0) }
    val recs = page == 1
    var q by rememberSaveable { mutableStateOf("") }
    var remove by remember { mutableStateOf<Track?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        Segments(listOf(0 to "Files", 1 to "Recordings", 2 to "TIDAL"), page, { page = it }, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp))
        if (page == 2) { TidalPage(vm); return@Column }
        SearchField(q, if (recs) "Search recordings" else "Title, artist or album", { q = it }, Modifier.padding(horizontal = 16.dp))
        val list = remember(tracks, recs, q) { tracks.filter { it.isRecording == recs && (it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true)) } }
        when {
            !recs && !allowed -> Notice("Your music is private until you allow it", "Radio Tuner needs permission to read the audio files on this phone.", "Allow access") { ask.launch(perm) }
            list.isEmpty() && q.isNotBlank() -> Notice("Nothing matches “$q”", "Try a shorter word.")
            list.isEmpty() -> Notice(if (recs) "No recordings yet" else "No music on this phone", if (recs) "Press Record while a station is playing. Files are saved in Music, Radio Tuner." else "Copy audio files to the Music folder and they will appear here.")
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
                items(list, { it.id }) { x ->
                    ListRow(x.title, listOfNotNull(x.artist.ifBlank { null }?.takeIf { !recs }, x.album.ifBlank { null }, if (x.durationMs > 0) clock(x.durationMs) else null).joinToString("  ·  "),
                        x.artwork?.toString(), false, now.mediaId == x.mediaId, { vm.playTrack(list, x) }) {
                        if (recs) {
                            IconButton({
                                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, x.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                            }) { Icon(Icons.Rounded.Share, "Share ${x.title}", tint = Deck.muted) }
                            IconButton({ remove = x }) { Icon(Icons.Rounded.Delete, "Delete ${x.title}", tint = Deck.muted) }
                        }
                    }
                }
            }
        }
    }
    remove?.let { x ->
        AlertDialog({ remove = null }, title = { Text("Delete this recording?") }, text = { Text("${x.fileName} will be removed from this phone. This can't be undone.") },
            confirmButton = { TextButton({ vm.delete(x) { approve.launch(IntentSenderRequest.Builder(it).build()) }; remove = null }) { Text("Delete") } }, dismissButton = { TextButton({ remove = null }) { Text("Cancel") } })
    }
}
