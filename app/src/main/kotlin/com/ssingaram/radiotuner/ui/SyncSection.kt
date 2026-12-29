package com.ssingaram.radiotuner.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ssingaram.radiotuner.data.Syncer
import kotlinx.coroutines.delay

private fun ago(at: Long, now: Long): String = ((now - at) / 60_000).let { m ->
    when { m < 1 -> "just now"; m < 60 -> "$m min ago"; m < 48 * 60 -> "${m / 60} h ago"; else -> "${m / 1440} days ago" }
}

/** Sync between devices, set up by picking one shared file in Google Drive. */
@Composable
fun SyncSection(vm: TunerViewModel) {
    val file by vm.store.syncFile.flow.collectAsStateWithLifecycle()
    val s by vm.syncer.status.collectAsStateWithLifecycle()
    val all by vm.store.syncAll.flow.collectAsStateWithLifecycle()
    var wrong by remember { mutableStateOf<String?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u -> u?.let { wrong = vm.syncer.choose(it) } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { wrong = vm.syncer.choose(it) } }
    fun join() = open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("Sync my devices")
        if (file.isEmpty()) {
            Text("Keeps favourites, saved equalizer settings, and headphone and car choices the same everywhere, using one file in your Google Drive.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
            Button({ create.launch(Syncer.FILE_NAME) }, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Set up on first device") }
            OutlinedButton(::join, Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) { Text("Join from another device") }
            Text("In the file chooser, open the ☰ menu and pick Drive. To join, open “${Syncer.FILE_NAME}”.", style = MaterialTheme.typography.bodySmall, color = Deck.muted)
        } else {
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(s.lastAt) { while (true) { now = System.currentTimeMillis(); delay(20_000) } }
            Text(when { s.busy -> "Syncing…"; s.problem != null -> s.problem!!; s.lastAt > 0 -> "Synced ${ago(s.lastAt, now)}"; else -> "Waiting to sync" },
                style = MaterialTheme.typography.titleSmall, color = if (s.problem != null && !s.busy) Deck.record else Deck.trace)
            SwitchLine("Sync everything", all, vm.store.syncAll::set, details = "Adds the equalizer in use, the other apps switch and recently played")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (s.problem != null) OutlinedButton(::join, shape = MaterialTheme.shapes.small) { Text("Choose file") }
                else OutlinedButton(vm::syncNow, enabled = !s.busy, shape = MaterialTheme.shapes.small) { Text("Sync now") }
                TextButton(vm.syncer::turnOff) { Text("Turn off", color = Deck.muted) }
            }
        }
        wrong?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Deck.record) }
    }
}
