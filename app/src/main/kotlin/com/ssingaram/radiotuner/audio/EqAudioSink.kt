@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ssingaram.radiotuner.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.ssingaram.radiotuner.core.EqEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Sits between the decoder and Android's output. Everything is lifted to 32-bit float, equalized,
 * and handed on as float, so nothing is rounded to 16 bits on the way.
 */
class EqAudioSink(sink: AudioSink, private val hub: EqHub, private val recorder: Recorder) : ForwardingAudioSink(sink) {
    private var engine: EqEngine? = null
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 2
    private var work = FloatArray(0)
    private var out: ByteBuffer = ByteBuffer.allocateDirect(0)
    /** The input whose processed copy in [out] has not been fully accepted yet. */
    private var pendingInput: ByteBuffer? = null
    private var writtenEndUs = 0L

    private fun canProcess(f: Format) = f.sampleMimeType == MimeTypes.AUDIO_RAW && f.pcmEncoding in SUPPORTED

    private fun asFloat(f: Format) = f.buildUpon().setPcmEncoding(C.ENCODING_PCM_FLOAT).build()

    override fun supportsFormat(format: Format) = super.supportsFormat(if (canProcess(format)) asFloat(format) else format)

    override fun getFormatSupport(format: Format) = super.getFormatSupport(if (canProcess(format)) asFloat(format) else format)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val f = audioSinkConfig.format
        pendingInput = null
        if (!canProcess(f)) { engine = null; super.configure(audioSinkConfig); return }
        encoding = f.pcmEncoding
        bytesPerSample = Util.getByteDepth(encoding)
        val e = engine
        if (e == null || e.channels != f.channelCount || e.fs != f.sampleRate)
            engine = EqEngine(f.channelCount, f.sampleRate).also { hub.attach(it) }
        super.configure(
            AudioSink.AudioSinkConfig.Builder(asFloat(f))
                .setPreferredBufferSizeOverride(audioSinkConfig.preferredBufferSizeOverride)
                .setOutputChannelMapping(audioSinkConfig.outputChannelMapping)
                .setTimeline(audioSinkConfig.timeline)
                .setMediaPeriodId(audioSinkConfig.mediaPeriodId)
                .build(),
        )
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val e = engine ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pendingInput !== buffer) {
            val n = buffer.remaining() / bytesPerSample
            val frames = n / e.channels
            if (work.size < n) work = FloatArray(n)
            decode(buffer, n)
            recorder.onPcm(work, frames, e.channels, e.fs, afterEq = false)
            e.process(work, frames)
            recorder.onPcm(work, frames, e.channels, e.fs, afterEq = true)
            hub.scope.write(work, frames, e.channels)
            if (out.capacity() < n * 4) out = ByteBuffer.allocateDirect(n * 4 * 2).order(ByteOrder.nativeOrder())
            out.clear()
            out.asFloatBuffer().put(work, 0, n)
            out.limit(n * 4)
            pendingInput = buffer
            writtenEndUs = presentationTimeUs + frames * 1_000_000L / e.fs
        }
        val done = super.handleBuffer(out, presentationTimeUs, encodedAccessUnitCount)
        if (done) { pendingInput = null; buffer.position(buffer.limit()) }
        return done
    }

    private fun decode(src: ByteBuffer, n: Int) {
        val b = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> b.asFloatBuffer().get(work, 0, n)
            C.ENCODING_PCM_16BIT -> { val s = b.asShortBuffer(); for (i in 0 until n) work[i] = s.get(i) / 32768f }
            C.ENCODING_PCM_32BIT -> { val s = b.asIntBuffer(); for (i in 0 until n) work[i] = (s.get(i) / 2147483648.0).toFloat() }
            C.ENCODING_PCM_24BIT -> {
                val p = b.position()
                for (i in 0 until n) {
                    val k = p + i * 3
                    val v = (b.get(k).toInt() and 0xFF) or ((b.get(k + 1).toInt() and 0xFF) shl 8) or (b.get(k + 2).toInt() shl 16)
                    work[i] = v / 8388608f
                }
            }
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val p = super.getCurrentPositionUs(sourceEnded)
        if (p != AudioSink.CURRENT_POSITION_NOT_SET) hub.aheadUs = (writtenEndUs - p).coerceIn(0, 2_500_000)
        return p
    }

    override fun flush() { pendingInput = null; engine?.reset(); super.flush() }

    override fun reset() { pendingInput = null; super.reset() }

    private companion object {
        val SUPPORTED = setOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)
    }
}
