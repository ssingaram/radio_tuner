package com.ssingaram.radiotuner.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import com.ssingaram.radiotuner.core.RoomTune
import com.ssingaram.radiotuner.service.SystemEqService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.min

/** Plays the test sound through whatever the phone is connected to, and records it with a microphone on the phone. */
class RoomMic(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)

    val allowed: Boolean get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The phone's own microphone, and a USB one when plugged in. Bluetooth and headset microphones are made for speech. */
    fun microphones(): List<AudioDeviceInfo> = am.getDevices(AudioManager.GET_DEVICES_INPUTS).let { l ->
        l.filter { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET } +
            listOfNotNull(l.filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }.let { b -> b.firstOrNull { it.address == "bottom" } ?: b.firstOrNull() })
    }

    /** True when the test sound would come from this device's own speaker, which is rarely what anyone wants to tune. */
    fun ownSpeaker(): Boolean = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none {
        it.type in setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26, 27, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_DOCK, AudioDeviceInfo.TYPE_AUX_LINE, AudioDeviceInfo.TYPE_REMOTE_SUBMIX, AudioDeviceInfo.TYPE_BUS, AudioDeviceInfo.TYPE_IP)
    }

    /** Plays [stereo] and returns the recording, or throws [IOException] with a message for the user. */
    @SuppressLint("MissingPermission") // The screen asks before it calls this.
    suspend fun capture(stereo: FloatArray, mic: AudioDeviceInfo?, onProgress: (Float) -> Unit): FloatArray = withContext(Dispatchers.IO) {
        if (!allowed) throw IOException("Radio Tuner needs the microphone permission to do this.")
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        var lost = false
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(media)
            .setOnAudioFocusChangeListener { if (it < 0) lost = true }.build()
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw IOException("Another app, such as a call, is using the sound. Try again when it's done.")
        // The sound must reach the speakers untouched by the equalizer that is about to be tuned.
        SystemEqService.hold.value = true
        var rec: AudioRecord? = null; var track: AudioTrack? = null
        val effects = ArrayList<android.media.audiofx.AudioEffect>()
        try {
            val raw = am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            val r = try {
                AudioRecord.Builder().setAudioSource(if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RoomTune.FS).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(RoomTune.FS * 4).build()
            } catch (e: UnsupportedOperationException) { throw IOException("The microphone couldn't be opened.") }
            rec = r
            mic?.let { r.preferredDevice = it }
            // Anything that levels out or cleans up speech would hide what is being measured.
            runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(r.audioSessionId)?.let { effects += it } }
            runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.let { effects += it } }
            runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.let { effects += it } }
            effects.forEach { runCatching { it.enabled = false } }
            val t = AudioTrack.Builder().setAudioAttributes(media)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RoomTune.FS).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(RoomTune.FS / 2 * 8).build()
            track = t
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("The microphone is in use by another app.")
            val out = FloatArray(RoomTune.recordFrames); val lead = (RoomTune.LEAD_S * RoomTune.FS).toInt()
            coroutineScope {
                var got = 0; var playing = false; var stuck = 0
                while (got < out.size) {
                    ensureActive()
                    if (lost) throw IOException("Another app took over the sound. Try again.")
                    val n = r.read(out, got, min(4800, out.size - got), AudioRecord.READ_NON_BLOCKING)
                    if (n < 0) throw IOException("The microphone stopped.")
                    if (n == 0) { if (++stuck > 300) throw IOException("The microphone gave no sound."); delay(10); continue }
                    stuck = 0; got += n
                    onProgress(got.toFloat() / out.size)
                    if (!playing && got >= lead) {
                        playing = true
                        t.play()
                        launch {
                            var p = 0
                            while (isActive && p < stereo.size) {
                                val w = t.write(stereo, p, min(9600, stereo.size - p), AudioTrack.WRITE_NON_BLOCKING)
                                if (w < 0) throw IOException("The sound output stopped.")
                                if (w == 0) delay(10) else p += w
                            }
                            t.stop() // Plays out what is already queued.
                        }
                    }
                }
            }
            out
        } finally {
            effects.forEach { runCatching { it.release() } }
            rec?.let { r -> runCatching { r.stop() }; r.release() }
            track?.let { t -> runCatching { t.pause(); t.flush() }; t.release() }
            SystemEqService.hold.value = false
            am.abandonAudioFocusRequest(focus)
        }
    }
}
