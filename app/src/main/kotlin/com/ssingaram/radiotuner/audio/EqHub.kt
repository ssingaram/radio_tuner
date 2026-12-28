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

    /** Applies a station's attached EQ, or returns to the listener's own setting when there is none. */
    fun onStation(stationId: String?) {
        val name = stationId?.let { store.stationEq.value[it] }?.takeIf { find(it) != null }
        if (name != null) {
            if (store.eqAside.value == null) store.eqAside.set(SavedEq(store.eqName.value, store.eq.value))
            if (store.eqName.value != name) load(name)
        } else store.eqAside.value?.let {
            store.eq.set(it.settings); store.eqName.set(it.name); store.eqAside.set(null)
        }
    }
}
