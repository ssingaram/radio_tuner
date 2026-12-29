package com.ssingaram.radiotuner.audio

import com.ssingaram.radiotuner.core.BuiltInPresets
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.core.EqEngine
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.ScopeBuffer
import com.ssingaram.radiotuner.data.SavedEq
import com.ssingaram.radiotuner.data.Store
import com.ssingaram.radiotuner.data.SystemEqMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class NowFormat(val codec: String, val kbps: Int, val sampleRate: Int, val channels: Int)

/** Connects the stored EQ settings to whichever engine is currently playing. */
class EqHub(private val store: Store, scope: CoroutineScope) {
    val scope = ScopeBuffer()
    /** How far the written audio is ahead of what is being heard. */
    @Volatile var aheadUs = 0L
    @Volatile private var engine: EqEngine? = null
    /** True while Android's whole output is being equalized, so our own audio is not processed twice. */
    // Surround stays here: Android's own effects have nothing like it.
    @Volatile private var bypass = false
    val reductionDb: Float get() = engine?.reductionDb ?: 0f

    init {
        scope.launch(Dispatchers.Default) {
            combine(store.eq.flow, store.systemEq.flow) { s, m -> s to m }.collect { (_, m) ->
                bypass = m == SystemEqMode.ALL_SOUND
                engine?.let { it.submit(design(it.fs)) }
            }
        }
    }

    private fun design(fs: Int): EqDesign {
        val s = store.eq.value
        return EqDesign.of(if (bypass) s.copy(graphicOn = false, parametricOn = false, preampDb = 0f) else s, fs.toDouble())
    }

    fun attach(e: EqEngine) { engine = e; scope.sampleRate = e.fs; e.submit(design(e.fs)) }

    fun edit(f: (EqSettings) -> EqSettings) {
        val old = store.eq.value
        val new = f(old)
        store.eq.set(new)
        if (new.copy(enabled = old.enabled) != old) store.eqName.set("")
    }

    fun find(name: String): EqSettings? =
        store.savedEqs.value.firstOrNull { it.name == name }?.settings ?: BuiltInPresets.all.firstOrNull { it.first == name }?.second

    fun load(name: String) {
        val s = find(name) ?: return
        store.eq.set(s.copy(enabled = true))
        store.eqName.set(name)
    }

    private fun put(e: SavedEq) { store.eq.set(e.settings); store.eqName.set(e.name) }
    private fun now() = SavedEq(store.eqName.value, store.eq.value)
    private var station: String? = null

    /** The listener's own setting, whatever a station or the car has put in its place for now. */
    fun base(): SavedEq = store.carAside.value ?: store.eqAside.value ?: now()
    fun setBase(e: SavedEq) = when {
        store.carAside.value != null -> store.carAside.set(e)
        store.eqAside.value != null -> store.eqAside.set(e)
        else -> put(e)
    }

    /** Applies a station's attached EQ, or returns to the listener's own setting when there is none. */
    fun onStation(stationId: String?) {
        station = stationId
        if (store.carAside.value != null) return // The car's setting suits the car's speakers whatever is playing.
        val name = stationId?.let { store.stationEq.value[it] }?.takeIf { find(it) != null }
        if (name != null) {
            if (store.eqAside.value == null) store.eqAside.set(now())
            if (store.eqName.value != name) load(name)
        } else store.eqAside.value?.let { put(it); store.eqAside.set(null) }
    }

    /** Swaps in the car's setting while Android Auto is connected, and puts the previous one back afterwards. */
    fun onCar(connected: Boolean) {
        val inCar = store.carAside.value != null
        val want = connected && store.carEqOn.value
        if (want && !inCar) {
            store.eqAside.value?.let { put(it); store.eqAside.set(null) }
            store.carAside.set(now())
            store.carEq.value?.let(::put)
        } else if (!want && inCar) {
            // Keep what was changed on the road for the next drive.
            val c = now(); val was = store.carEq.value?.name.orEmpty().removeSuffix(ADJUSTED)
            store.carEq.set(if (c.name.isBlank()) c.copy(name = was + ADJUSTED) else c)
            store.carAside.value?.let(::put)
            store.carAside.set(null)
            onStation(station)
        }
    }

    /** Chooses what the car uses, at once if it is connected. */
    fun setCarEq(name: String) {
        val e = SavedEq(name, (find(name) ?: return).copy(enabled = true))
        store.carEq.set(e)
        if (store.carAside.value != null) put(e)
    }

    private companion object { const val ADJUSTED = ", adjusted" }
}
