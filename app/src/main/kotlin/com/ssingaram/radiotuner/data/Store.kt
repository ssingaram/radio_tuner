package com.ssingaram.radiotuner.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.ssingaram.radiotuner.core.BuiltInPresets
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.SyncEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class RecordFormat { ORIGINAL, WITH_EQ }
enum class SystemEqMode { OFF, ALL_SOUND, PER_APP }

/** A value that is kept in memory and written through to preferences. */
class Saved<T>(private val p: SharedPreferences, private val key: String, default: T, read: (String) -> T, private val write: (T) -> String) {
    private val state = MutableStateFlow(p.getString(key, null)?.let { runCatching { read(it) }.getOrNull() } ?: default)
    val flow: StateFlow<T> = state.asStateFlow()
    val value: T get() = state.value
    fun set(v: T) { state.value = v; p.edit { putString(key, write(v)) } }
    inline fun update(f: (T) -> T) = set(f(value))
}

class Store(context: Context, name: String = "tuner") {
    private val p = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun stations(s: String) = JSONArray(s).let { a -> List(a.length()) { Station.fromJson(a.getJSONObject(it)) } }
    private fun json(l: List<Station>) = JSONArray(l.map { it.toJson() }).toString()

    val favourites = Saved(p, "favourites", emptyList(), ::stations, ::json)
    val recents = Saved(p, "recents", emptyList(), ::stations, ::json)

    val eq = Saved(p, "eq", EqSettings(), { eqFromJson(JSONObject(it)) }, { it.toJson().toString() })
    /** Name of the preset the current EQ came from; blank once it has been changed by hand. */
    val eqName = Saved(p, "eqName", "Flat", { it }, { it })
    /** The listener's own EQ, kept aside while a station's attached EQ is playing. */
    val eqAside = maybeEq("eqAside", null)

    val carEqOn = Saved(p, "carEqOn", true, { it.toBoolean() }, { it.toString() })
    /** What plays through Android Auto, including any changes made while in the car. */
    val carEq = maybeEq("carEq", SavedEq(BuiltInPresets.CAR, BuiltInPresets.all.first { it.first == BuiltInPresets.CAR }.second))
    /** The setting from before the car connected; null when not in the car. */
    val carAside = maybeEq("carAside", null)

    private fun maybeEq(key: String, default: SavedEq?) = Saved<SavedEq?>(p, key, default,
        { s -> if (s.isEmpty()) null else JSONObject(s).let { SavedEq(it.getString("name"), eqFromJson(it.getJSONObject("eq"))) } },
        { it?.let { v -> JSONObject().put("name", v.name).put("eq", v.settings.toJson()).toString() } ?: "" })
    val savedEqs = Saved(p, "savedEqs", emptyList<SavedEq>(),
        { s -> JSONArray(s).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { SavedEq(it.getString("name"), eqFromJson(it.getJSONObject("eq"))) } } } },
        { l -> JSONArray(l.map { JSONObject().put("name", it.name).put("eq", it.settings.toJson()) }).toString() })
    /** Station id to saved EQ name. */
    val stationEq = Saved(p, "stationEq", emptyMap<String, String>(),
        { s -> JSONObject(s).let { o -> o.keys().asSequence().associateWith { k -> o.getString(k) } } },
        { m -> JSONObject(m).toString() })

    val recordFormat = Saved(p, "recordFormat", RecordFormat.ORIGINAL, { RecordFormat.valueOf(it) }, { it.name })
    val systemEq = Saved(p, "systemEq", SystemEqMode.OFF, { SystemEqMode.valueOf(it) }, { it.name })
    val country = Saved(p, "country", "", { it }, { it })
    /** Show only HD stations in search. */
    val hdOnly = Saved(p, "hdOnly", false, { it.toBoolean() }, { it.toString() })
    /** Headphone model picked by hand for each connected device; the blank name stands for the phone or a plain wire. */
    val tunePicks = Saved(p, "tunePicks", emptyMap<String, String>(),
        { s -> JSONObject(s).let { o -> o.keys().asSequence().associateWith { k -> o.getString(k) } } }, { m -> JSONObject(m).toString() })
    val tuneWide = Saved(p, "tuneWide", false, { it.toBoolean() }, { it.toString() })
    val lastPlayed = Saved(p, "lastPlayed", "", { it }, { it })

    /** Address of the shared file; blank when this device is not syncing. */
    val syncFile = Saved(p, "syncFile", "", { it }, { it })
    /** Also sync the EQ in use, the other-apps equalizer and recently played. */
    val syncAll = Saved(p, "syncAll", false, { it.toBoolean() }, { it.toString() })
    /** Set when [syncAll] has just been turned on: take over what other devices already share before sharing our own. */
    val syncAdopt = Saved(p, "syncAdopt", false, { it.toBoolean() }, { it.toString() })
    /** Every synced item as it was after the last sync, to tell what has changed here since. */
    val syncShadow = Saved(p, "syncShadow", emptyMap<String, SyncEntry>(), { entriesFromJson(JSONObject(it)) }, { entriesToJson(it).toString() })
    val syncedAt = Saved(p, "syncedAt", 0L, { it.toLong() }, { it.toString() })

    fun isFavourite(id: String) = favourites.value.any { it.id == id }

    fun toggleFavourite(s: Station) = favourites.update { l -> if (l.any { it.id == s.id }) l.filter { it.id != s.id } else l + s }

    fun addRecent(s: Station) = recents.update { l -> (listOf(s) + l.filter { it.id != s.id }).take(30) }

    fun saveEq(name: String, settings: EqSettings) =
        savedEqs.update { l -> if (l.any { it.name == name }) l.map { if (it.name == name) SavedEq(name, settings) else it } else l + SavedEq(name, settings) }

    fun deleteEq(name: String) {
        savedEqs.update { l -> l.filter { it.name != name } }
        stationEq.update { m -> m.filterValues { it != name } }
    }

    fun attachEq(stationId: String, name: String?) =
        stationEq.update { m -> if (name == null) m - stationId else m + (stationId to name) }
}
