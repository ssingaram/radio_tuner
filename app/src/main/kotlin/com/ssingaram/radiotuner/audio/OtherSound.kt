package com.ssingaram.radiotuner.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.SystemClock
import android.util.Log
import com.ssingaram.radiotuner.service.SystemEqService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.pow

/**
 * Reads what other apps are playing, for the spectrum display. Android's Visualizer hands over short
 * pieces of the phone's mixed output; it needs the microphone permission although no microphone is used.
 * Nothing is kept or sent anywhere.
 */
class OtherSound(private val context: Context) {
    enum class State { WAITING, LIVE, NOT_SHARED }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(State.WAITING)
    val state = _state.asStateFlow()

    private var viz: Visualizer? = null
    private var session = -1
    private var bytes = ByteArray(0)
    private val level = Visualizer.MeasurementPeakRms()
    private var silentSince = 0L
    private var retryAt = 0L
    private var tried = emptySet<Int>()
    private var peakDb = QUIET
    var sampleRate = 48000; private set
    /** The picture must not shrink when the phone's volume is low, so this lifts it to a steady height. */
    val liftDb: Float get() = (TARGET - peakDb).coerceIn(0f, 50f)

    val allowed: Boolean get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Fills [out] with the newest sound and returns true, or returns false when there is none. Call about 30 times a second. */
    @Synchronized fun read(out: FloatArray): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!allowed || !audio.isMusicActive) { silentSince = 0; tried = emptySet(); retryAt = 0; _state.value = State.WAITING; return false }
        val v = viz ?: if (now < retryAt) return false else openNext(now) ?: return false
        try {
            if (v.getMeasurementPeakRms(level) != Visualizer.SUCCESS || v.getWaveForm(bytes) != Visualizer.SUCCESS) { next(now); return false }
        } catch (e: IllegalStateException) { next(now); return false }
        val db = level.mPeak / 100f
        if (db < SILENCE) {
            // Music is active but nothing arrives: this source doesn't carry it, so move on to another.
            if (silentSince == 0L) silentSince = now else if (now - silentSince > 2500) next(now)
            return false
        }
        silentSince = 0; tried = emptySet(); _state.value = State.LIVE
        peakDb = if (peakDb <= QUIET) db else if (db > peakDb) db else max(db, peakDb - 0.05f)
        // Eight bits are plenty for loud sound; quiet sound is scaled up first and brought back below.
        val quiet = v.scalingMode == Visualizer.SCALING_MODE_NORMALIZED
        if (!quiet && db < -26) v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
        else if (quiet && db > -20) v.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
        var top = 0f
        for (i in out.indices) { val x = ((bytes[i * bytes.size / out.size].toInt() and 0xFF) - 128) / 128f; out[i] = x; top = max(top, kotlin.math.abs(x)) }
        if (quiet && top > 0) { val k = 10f.pow(db / 20) / top; for (i in out.indices) out[i] *= k }
        return true
    }

    private fun candidates() = listOf(0) + SystemEqService.sessions.value.sorted()

    private fun openNext(now: Long): Visualizer? {
        for (id in candidates()) {
            if (id in tried) continue
            val v = try {
                Visualizer(id).apply {
                    enabled = false
                    captureSize = WINDOW.coerceIn(Visualizer.getCaptureSizeRange()[0], Visualizer.getCaptureSizeRange()[1])
                    scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                    measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                    check(setEnabled(true) == Visualizer.SUCCESS)
                }
            } catch (e: RuntimeException) { Log.w("RadioTuner", "No spectrum from session $id: $e"); tried = tried + id; continue }
            viz = v; session = id; bytes = ByteArray(v.captureSize); sampleRate = v.samplingRate / 1000; peakDb = QUIET; silentSince = 0
            return v
        }
        _state.value = State.NOT_SHARED; tried = emptySet(); retryAt = now + 4000
        return null
    }

    private fun next(now: Long) { tried = tried + session; shut(); openNext(now) }

    private fun shut() { viz?.let { v -> runCatching { v.enabled = false }; runCatching { v.release() } }; viz = null; session = -1 }

    @Synchronized fun close() { shut(); tried = emptySet(); retryAt = 0; silentSince = 0; _state.value = State.WAITING }

    companion object {
        const val WINDOW = 1024
        private const val QUIET = -96f
        private const val SILENCE = -85f
        private const val TARGET = -6f
    }
}
