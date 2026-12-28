package com.ssingaram.radiotuner.audio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.ssingaram.radiotuner.core.AudioFrames
import com.ssingaram.radiotuner.core.Wav
import com.ssingaram.radiotuner.core.safeFileName
import com.ssingaram.radiotuner.data.RecordFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class RecordingState(val active: Boolean = false, val startedAt: Long = 0, val exact: Boolean = false, val message: String? = null)

/**
 * Saves the playing station. "Original" keeps the broadcast bytes exactly as sent (MP3 and AAC
 * stations); anything else, and "with EQ", is written as 24-bit WAV from the decoded sound.
 *
 * The network runs some seconds ahead of the speakers, so recent broadcast bytes are held in a ring:
 * a recording starts at the sound being heard when Record was pressed, and ends the same way.
 */
class Recorder(private val context: Context) {
    companion object {
        const val FOLDER = "Music/Radio Tuner"
        private const val RING = 6 * 1024 * 1024
        private const val WAV_LIMIT = 4_000_000_000L
    }

    private class Job(val uri: Uri, val fd: ParcelFileDescriptor, val ext: String?, val afterEq: Boolean) {
        val exact get() = ext != null
        /** Broadcast bytes waiting for the first whole frame. */
        var waiting = ByteArray(0)
        val file = FileOutputStream(fd.fileDescriptor)
        var bytes = 0L
        var channels = 0
        var fs = 0
        var synced = false
    }

    private val state = MutableStateFlow(RecordingState())
    val status = state.asStateFlow()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "recorder") }
    private val lock = Any()

    private val ring by lazy { ByteArray(RING) }
    private var ringTotal = 0L
    private var ringStation: String? = null
    private var rawExt: String? = null
    private var rawKbps = 0
    @Volatile private var job: Job? = null

    // ---- broadcast bytes, on the network thread ----

    fun onStreamOpened(station: String, contentType: String?, kbps: Int) = synchronized(lock) {
        val ext = AudioFrames.rawExtension(contentType)
        // Keep the ring across a reconnect to the same station so a recording carries on.
        if (station != ringStation || ext != rawExt) { ringTotal = 0; ringStation = station }
        rawExt = ext
        if (kbps > 0) rawKbps = kbps
    }

    fun onStreamBytes(station: String, b: ByteArray, off: Int, len: Int) = synchronized(lock) {
        if (station != ringStation || rawExt == null || len <= 0) return@synchronized
        var p = off; var left = len
        while (left > 0) {
            val at = (ringTotal % RING).toInt(); val n = minOf(left, RING - at)
            System.arraycopy(b, p, ring, at, n); ringTotal += n; p += n; left -= n
        }
        val j = job ?: return@synchronized
        if (j.exact) { val copy = b.copyOfRange(off, off + len); writer.execute { append(j, copy) } }
    }

    // ---- decoded sound, on the audio thread ----

    fun onPcm(x: FloatArray, frames: Int, channels: Int, fs: Int, afterEq: Boolean) {
        val j = job ?: return
        if (j.exact || j.afterEq != afterEq || frames <= 0) return
        val n = frames * channels
        val b = ByteArray(n * 3)
        Wav.encode24(x, n, b)
        writer.execute {
            if (j.fs == 0) { j.fs = fs; j.channels = channels; append(j, Wav.header(channels, fs, 0)) }
            if (j.fs != fs || j.channels != channels || j.bytes > WAV_LIMIT) finish(j, 0, "Recording ended: the stream format or size limit changed")
            else append(j, b)
        }
    }

    private fun append(j: Job, chunk: ByteArray) {
        var b = chunk
        if (job !== j) return
        try {
            var off = 0
            if (j.exact && !j.synced) {
                b = j.waiting + chunk
                val s = AudioFrames.firstSync(b, j.ext!!)
                if (s < 0 && b.size < 65536) { j.waiting = b; return }
                off = s.coerceAtLeast(0); j.synced = true; j.waiting = ByteArray(0)
            }
            j.file.write(b, off, b.size - off)
            j.bytes += b.size - off
        } catch (e: IOException) { finish(j, 0, "Recording stopped: ${e.message ?: "could not write the file"}") }
    }

    // ---- control, on the main thread ----

    /**
     * @param stream address of the playing station; [bufferedMs] is how far the network is ahead of the speakers.
     */
    fun start(name: String, stream: String, format: RecordFormat, bufferedMs: Long, fallbackKbps: Int) {
        if (job != null) return
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())
        writer.execute {
            val exactExt = synchronized(lock) { rawExt.takeIf { format == RecordFormat.ORIGINAL && ringStation == stream } }
            try {
                val cr = context.contentResolver
                val uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, "${safeFileName(name)} $stamp.${exactExt ?: "wav"}")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }) ?: throw IOException("Android did not create the file")
                val fd = cr.openFileDescriptor(uri, "rw") ?: throw IOException("Android did not open the file")
                val j = Job(uri, fd, exactExt, format == RecordFormat.WITH_EQ)
                val back = synchronized(lock) {
                    job = j
                    if (j.exact) tail(backlogBytes(bufferedMs, fallbackKbps)) else null
                }
                back?.let { append(j, it) }
                state.value = RecordingState(true, System.currentTimeMillis(), j.exact)
            } catch (e: Exception) {
                state.value = RecordingState(message = "Could not start recording: ${e.message}")
            }
        }
    }

    private fun backlogBytes(ms: Long, fallbackKbps: Int): Long {
        val kbps = if (rawKbps > 0) rawKbps else if (fallbackKbps > 0) fallbackKbps else 128
        return ms.coerceAtLeast(0) * kbps / 8
    }

    private fun tail(want: Long): ByteArray {
        val n = minOf(want, ringTotal, RING.toLong()).toInt()
        val start = ringTotal - n
        return ByteArray(n) { ring[((start + it) % RING).toInt()] }
    }

    fun stop(bufferedMs: Long = 0, fallbackKbps: Int = 0) {
        val j = job ?: return
        writer.execute { finish(j, if (j.exact) synchronized(lock) { backlogBytes(bufferedMs, fallbackKbps) } else 0, null) }
    }

    private fun finish(j: Job, dropTail: Long, note: String?) {
        if (job !== j) return
        job = null
        var kept = j.bytes
        val err = runCatching {
            val ch = j.file.channel
            if (j.exact) { kept = (j.bytes - dropTail).coerceAtLeast(0); ch.truncate(kept) }
            else if (j.fs > 0) ch.write(ByteBuffer.wrap(Wav.header(j.channels, j.fs, j.bytes - Wav.HEADER)), 0)
            j.file.flush(); j.fd.close()
        }.exceptionOrNull()
        val cr = context.contentResolver
        if (kept < 2000) {
            runCatching { cr.delete(j.uri, null, null) }
            state.value = RecordingState(message = note ?: "Nothing was recorded")
            return
        }
        runCatching { cr.update(j.uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) }
        state.value = RecordingState(message = note ?: err?.let { "Recording may be incomplete: ${it.message}" } ?: "Recording saved in Music")
    }

    fun messageShown() { state.value = state.value.copy(message = null) }
}
