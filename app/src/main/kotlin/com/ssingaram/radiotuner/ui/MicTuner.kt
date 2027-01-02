package com.ssingaram.radiotuner.ui

import com.ssingaram.radiotuner.audio.RoomMic
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.RoomTune
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Walks the listener through measuring a few spots and holds what was found. */
class MicTuner(private val scope: CoroutineScope, private val mic: RoomMic) {
    data class State(
        val place: RoomTune.Place = RoomTune.Place.ROOM,
        val started: Boolean = false,
        val spots: List<RoomTune.Spot> = emptyList(),
        val busy: Boolean = false, val progress: Float = 0f,
        val problem: String? = null,
        val result: RoomTune.Result? = null,
        val usb: Boolean = false, val micName: String = "Phone microphone",
    ) { val steps get() = STEPS.getValue(place) }

    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()
    private var job: Job? = null
    /** Replaced in tests, where there is no room to listen to. */
    var record: suspend (FloatArray, (Float) -> Unit) -> FloatArray = { s, p -> mic.capture(s, mic.microphones().firstOrNull(), p) }

    val allowed get() = mic.allowed
    val ownSpeaker get() = mic.ownSpeaker()

    fun open(place: RoomTune.Place) {
        job?.cancel()
        val m = mic.microphones().firstOrNull()
        val usb = m != null && m.type != android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC
        _state.value = State(place, usb = usb, micName = if (usb) m.productName?.toString()?.ifBlank { null } ?: "USB microphone" else "Phone microphone")
    }
    fun setPlace(p: RoomTune.Place) = _state.update { it.copy(place = p) }
    fun start() = _state.update { it.copy(started = true) }
    fun stop() { job?.cancel(); _state.update { it.copy(busy = false, progress = 0f) } }
    fun again() = _state.update { it.copy(started = true, spots = emptyList(), result = null, problem = null) }

    fun measure() {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, progress = 0f, problem = null) }
        job = scope.launch {
            try {
                val rec = record(RoomTune.signal()) { p -> _state.update { it.copy(progress = p) } }
                val spot = withContext(Dispatchers.Default) { RoomTune.analyse(rec) }
                val bad = when (spot.problem) {
                    RoomTune.Problem.SILENT -> "The microphone heard nothing at all. Check that Android's microphone switch is on and no call is running."
                    RoomTune.Problem.TOO_QUIET -> "The test sound couldn't be heard clearly. Turn the volume up, or make the place quieter, and try this spot again."
                    RoomTune.Problem.TOO_LOUD -> "The sound was too loud for the microphone. Turn the volume down a little and try this spot again."
                    null -> null
                }
                _state.update { s -> if (bad != null) s.copy(busy = false, problem = bad) else s.copy(busy = false, spots = s.spots + spot) }
                if (bad == null && _state.value.let { it.spots.size >= it.steps.size }) finish()
            } catch (e: CancellationException) { throw e } catch (e: IOException) {
                _state.update { it.copy(busy = false, problem = e.message) }
            } catch (e: RuntimeException) {
                android.util.Log.w("RadioTuner", "Measuring failed", e)
                _state.update { it.copy(busy = false, problem = "This phone couldn't play and record at the same time. Close other audio apps and try again.") }
            }
        }
    }

    fun finish() {
        val s = _state.value
        if (s.spots.isEmpty()) return
        scope.launch {
            val r = withContext(Dispatchers.Default) { RoomTune.combine(s.spots, s.place, if (s.usb) RoomTune.Mic.MEASUREMENT else RoomTune.Mic.PHONE) }
            _state.update { it.copy(result = r) }
        }
    }

    fun tuned(s: EqSettings, parametric: Boolean): EqSettings? = _state.value.result?.let { RoomTune.apply(s, it, parametric) }

    companion object {
        val STEPS = mapOf(
            RoomTune.Place.ROOM to listOf("Hold the phone where your head is when you listen.", "Move it about 30 cm to the left.", "Move it about 30 cm to the right of where you started.", "Move it about 30 cm forward from where you started."),
            RoomTune.Place.CAR to listOf("Hold the phone at the driver's headrest, at ear height.", "Move it to where your left ear would be.", "Move it to where your right ear would be.", "Move it about 15 cm forward from the headrest."),
        )
    }
}
