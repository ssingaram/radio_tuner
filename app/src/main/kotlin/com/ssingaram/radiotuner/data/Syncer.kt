package com.ssingaram.radiotuner.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.ssingaram.radiotuner.audio.EqHub
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.Sync
import com.ssingaram.radiotuner.core.SyncEntry
import com.ssingaram.radiotuner.service.SystemEqService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException

/** Where the shared settings live. */
interface SyncFile {
    fun read(): String
    fun write(text: String)
}

/** A file picked through Android's own file chooser, so the app needs no Google sign-in of its own. */
class PickedFile(private val context: Context, val uri: Uri) : SyncFile {
    override fun read(): String = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: throw IOException("Could not open the sync file")
    override fun write(text: String) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the sync file")
        out.use { it.write(text.encodeToByteArray()) }
    }
}

data class SyncStatus(val busy: Boolean = false, val lastAt: Long = 0, val problem: String? = null)

class Syncer(private val context: Context, private val store: Store, private val hub: EqHub, private val scope: CoroutineScope) {
    companion object {
        const val FILE_NAME = "Radio Tuner sync.json"
        private const val KIND = "radio-tuner-sync"
        private const val VERSION = 1
        private val PERSONAL = setOf("now", "systemEq", "recents")
        private val ON_DEVICE = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents")
    }

    private class WrongFile(message: String) : IOException(message)

    private val state = MutableStateFlow(SyncStatus(lastAt = store.syncedAt.value))
    val status = state.asStateFlow()
    private val lock = Mutex()
    private var ticking: Job? = null

    init { scope.launch { watch() } }

    @OptIn(FlowPreview::class)
    private suspend fun watch() = merge(store.favourites.flow, store.savedEqs.flow, store.stationEq.flow, store.tunePicks.flow, store.tuneWide.flow, store.carEqOn.flow,
        store.carEq.flow, store.country.flow, store.recordFormat.flow, store.eq.flow, store.systemEq.flow, store.recents.flow, store.syncAll.flow)
        .debounce(3000).collect { syncNow() }

    /** While the app is on screen, look for changes from other devices every couple of minutes. */
    fun onVisible(visible: Boolean) {
        ticking?.cancel()
        if (visible) ticking = scope.launch { while (true) { syncNow(); delay(120_000) } } else scope.launch { syncNow() }
    }

    private fun file(): SyncFile? = store.syncFile.value.takeIf { it.isNotEmpty() }?.let { PickedFile(context, Uri.parse(it)) }

    /** Null when accepted, otherwise what is wrong with the choice. */
    fun choose(uri: Uri): String? {
        if (uri.authority in ON_DEVICE) return "That file is stored on this device only. Open the ☰ menu in the file chooser and pick Drive."
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (e: SecurityException) { return "That app doesn't let Radio Tuner keep using the file. Pick Drive in the ☰ menu." }
        store.syncShadow.set(emptyMap()); store.syncedAt.set(0)
        store.syncFile.set(uri.toString())
        state.value = SyncStatus(busy = true)
        scope.launch { syncNow() }
        return null
    }

    fun setAll(on: Boolean) { store.syncAdopt.set(on); store.syncAll.set(on) }

    fun turnOff() {
        store.syncFile.value.takeIf { it.isNotEmpty() }?.let {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        }
        store.syncFile.set(""); store.syncShadow.set(emptyMap()); store.syncedAt.set(0)
        state.value = SyncStatus()
    }

    suspend fun syncNow() { file()?.let { syncWith(it) } }

    suspend fun syncWith(f: SyncFile): Unit = lock.withLock {
        state.value = state.value.copy(busy = true)
        try {
            // A file that can't be read or isn't ours is never written to.
            val text = withContext(Dispatchers.IO) { f.read() }
            val remote = decode(text)
            val time = System.currentTimeMillis()
            val last = store.syncShadow.value
            val joining = last.isEmpty() && remote.isNotEmpty()
            if (joining) keepBothVersions(remote)
            val adopt = if (store.syncAdopt.value) PERSONAL.filter { remote[it]?.value != null }.toSet() else emptySet()
            val here = snapshot() - adopt
            val mine = if (joining) Sync.joining(here) else Sync.stamp(last, here, time) { managed(it) && it !in adopt }
            apply(Sync.merge(mine, remote))
            // Applying can settle details such as the order of newly merged favourites; record the settled state.
            val done = Sync.tidy(Sync.stamp(Sync.merge(mine, remote), snapshot(), time, ::managed), time)
            if (done != remote) withContext(Dispatchers.IO) { f.write(encode(done)) }
            store.syncShadow.set(done); store.syncAdopt.set(false)
            store.syncedAt.set(time)
            state.value = SyncStatus(lastAt = time)
        } catch (e: CancellationException) { state.value = state.value.copy(busy = false); throw e } catch (e: Exception) {
            Log.w("RadioTuner", "Sync failed", e)
            state.value = SyncStatus(lastAt = store.syncedAt.value, problem = when (e) {
                is WrongFile -> e.message
                is SecurityException, is FileNotFoundException -> "The sync file can't be opened. Check that Drive is signed in and online, or choose the file again."
                else -> "Drive didn't answer. Radio Tuner will try again."
            })
        }
    }

    private fun managed(k: String) = store.syncAll.value || k !in PERSONAL

    // ---- settings to items and back ----

    private fun json(e: SavedEq) = JSONObject().put("name", e.name).put("eq", e.settings.toJson()).toString()
    private fun savedEq(s: String) = JSONObject(s).let { SavedEq(it.getString("name"), eqFromJson(it.getJSONObject("eq"))) }

    private fun snapshot(): Map<String, String> = buildMap {
        store.favourites.value.forEach { put("fav:${it.id}", it.toJson().toString()) }
        put("order", JSONArray(store.favourites.value.map { it.id }).toString())
        store.savedEqs.value.forEach { put("eq:${it.name}", it.settings.toJson().toString()) }
        store.stationEq.value.forEach { (k, v) -> put("link:$k", v) }
        store.tunePicks.value.forEach { (k, v) -> put("pick:$k", v) }
        put("tuneWide", store.tuneWide.value.toString())
        put("carEqOn", store.carEqOn.value.toString())
        store.carEq.value?.let { put("carEq", json(it)) }
        put("country", store.country.value)
        put("recordFormat", store.recordFormat.value.name)
        if (store.syncAll.value) {
            put("now", json(hub.base()))
            put("systemEq", store.systemEq.value.name)
            put("recents", JSONArray(store.recents.value.map { it.toJson() }).toString())
        }
    }

    private fun apply(m: Map<String, SyncEntry>) {
        fun group(p: String) = m.entries.filter { it.key.startsWith(p) && it.value.value != null }.map { Triple(it.key.removePrefix(p), it.value.value!!, it.value.at) }
        fun one(k: String) = m[k]?.value
        fun <T> put(s: Saved<T>, v: T) { if (s.value != v) s.set(v) }
        // One damaged item must not stop the rest.
        fun <T> safe(f: () -> T): T? = try { f() } catch (e: JSONException) { null } catch (e: IllegalArgumentException) { null }

        val order = one("order")?.let { o -> safe { JSONArray(o).let { a -> List(a.length()) { a.getString(it) } } } }.orEmpty()
        val favs = group("fav:").sortedWith(compareBy({ it.third }, { it.first })).mapNotNull { t -> safe { Station.fromJson(JSONObject(t.second)) } }
        put(store.favourites, favs.sortedBy { f -> order.indexOf(f.id).let { if (it < 0) Int.MAX_VALUE else it } })
        val had = store.savedEqs.value.map { it.name }
        put(store.savedEqs, group("eq:").mapNotNull { t -> safe { SavedEq(t.first, eqFromJson(JSONObject(t.second))) } }
            .sortedWith(compareBy({ e -> had.indexOf(e.name).let { if (it < 0) Int.MAX_VALUE else it } }, { it.name })))
        put(store.stationEq, group("link:").associate { it.first to it.second })
        put(store.tunePicks, group("pick:").associate { it.first to it.second })
        one("tuneWide")?.let { put(store.tuneWide, it.toBoolean()) }
        one("carEq")?.let { c -> safe { savedEq(c) }?.let { put(store.carEq, it) } }
        one("carEqOn")?.let { put(store.carEqOn, it.toBoolean()) }
        one("country")?.let { put(store.country, it) }
        one("recordFormat")?.let { r -> safe { RecordFormat.valueOf(r) }?.let { put(store.recordFormat, it) } }
        if (store.syncAll.value) {
            one("now")?.let { n -> safe { savedEq(n) }?.let { if (it != hub.base()) hub.setBase(it) } }
            one("systemEq")?.let { s -> safe { SystemEqMode.valueOf(s) }?.let { v ->
                if (store.systemEq.value != v) { store.systemEq.set(v); runCatching { SystemEqService.sync(context) } } // From the background Android may say no; opening the app does it.
            } }
            one("recents")?.let { r -> safe { JSONArray(r).let { a -> List(a.length()) { Station.fromJson(a.getJSONObject(it)) } } }?.let { put(store.recents, it) } }
        }
    }

    /** Two devices may each have a "Living room"; when they differ, this device's gets a new name instead of vanishing. */
    private fun keepBothVersions(remote: Map<String, SyncEntry>) {
        val taken = store.savedEqs.value.map { it.name }.toMutableSet().apply { addAll(remote.filter { it.value.value != null }.keys.filter { it.startsWith("eq:") }.map { it.removePrefix("eq:") }) }
        for (e in store.savedEqs.value) {
            val other = remote["eq:${e.name}"]?.value ?: continue
            if (other == e.settings.toJson().toString()) continue
            var n = 2; while ("${e.name} ($n)" in taken) n++
            val name = "${e.name} ($n)"; taken += name
            store.savedEqs.update { l -> l.map { if (it.name == e.name) it.copy(name = name) else it } }
            store.stationEq.update { l -> l.mapValues { if (it.value == e.name) name else it.value } }
        }
    }

    private fun encode(m: Map<String, SyncEntry>) = JSONObject().put("kind", KIND).put("version", VERSION).put("items", entriesToJson(m)).toString()

    private fun decode(text: String): Map<String, SyncEntry> {
        if (text.isBlank()) return emptyMap()
        val o = try { JSONObject(text) } catch (e: JSONException) { throw WrongFile("That isn't a Radio Tuner sync file. Choose “$FILE_NAME”.") }
        if (o.optString("kind") != KIND) throw WrongFile("That isn't a Radio Tuner sync file. Choose “$FILE_NAME”.")
        if (o.optInt("version") > VERSION) throw WrongFile("Another device has a newer Radio Tuner. Update this one to sync.")
        return entriesFromJson(o.getJSONObject("items"))
    }
}

fun entriesToJson(m: Map<String, SyncEntry>) = JSONObject().also { o -> m.forEach { (k, e) -> o.put(k, JSONObject().put("v", e.value ?: JSONObject.NULL).put("t", e.at)) } }
fun entriesFromJson(o: JSONObject): Map<String, SyncEntry> = o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { SyncEntry(if (it.isNull("v")) null else it.getString("v"), it.getLong("t")) } }
