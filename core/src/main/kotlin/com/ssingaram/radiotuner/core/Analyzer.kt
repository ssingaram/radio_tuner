package com.ssingaram.radiotuner.core

import kotlin.math.*

/** Recent stereo output, written by the audio thread and read by the display at the moment it is audible. */
class ScopeBuffer(sizePow2: Int = 17) {
    private val size = 1 shl sizePow2
    private val mask = size - 1
    private val l = FloatArray(size)
    private val r = FloatArray(size)
    @Volatile var written = 0L
        private set
    @Volatile var sampleRate = 48000

    fun write(x: FloatArray, frames: Int, ch: Int) {
        var w = written
        for (f in 0 until frames) {
            val i = (w and mask.toLong()).toInt()
            l[i] = x[f * ch]
            r[i] = if (ch > 1) x[f * ch + 1] else x[f * ch]
            w++
        }
        written = w
    }

    /** Copies the [outL].size frames that end [delayFrames] before the newest one. */
    fun read(outL: FloatArray, outR: FloatArray, delayFrames: Long) {
        val n = outL.size
        val end = written - delayFrames.coerceIn(0, (size - n).toLong())
        for (k in 0 until n) {
            val p = end - n + k
            val i = (p and mask.toLong()).toInt()
            outL[k] = if (p < 0) 0f else l[i]
            outR[k] = if (p < 0) 0f else r[i]
        }
    }
}

/**
 * Hann-windowed FFT folded into logarithmic display bands, in dBFS. When only [window] samples are
 * available the rest is padded with silence, which keeps the bass end smooth.
 */
class SpectrumAnalyzer(val size: Int = 4096, val bands: Int = 60, val window: Int = size) {
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)
    private val win = DoubleArray(window) { 0.5 - 0.5 * cos(2 * PI * it / window) }
    private val cosT = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sinT = DoubleArray(size / 2) { sin(2 * PI * it / size) }
    private val bits = Integer.numberOfTrailingZeros(size)

    fun compute(l: FloatArray, r: FloatArray, fs: Int, out: FloatArray) {
        for (i in 0 until size) {
            val j = Integer.reverse(i) ushr (32 - bits)
            re[j] = if (i < window) (l[i] + r[i]) * 0.5 * win[i] else 0.0
            im[j] = 0.0
        }
        var len = 2
        while (len <= size) {
            val half = len / 2; val step = size / len
            var i = 0
            while (i < size) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]; val wi = -sinT[k * step]
                    val a = i + k; val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
                i += len
            }
            len *= 2
        }
        val hz = fs.toDouble() / size
        for (b in 0 until bands) {
            val f0 = 20.0 * 1000.0.pow(b.toDouble() / bands)
            val f1 = 20.0 * 1000.0.pow((b + 1.0) / bands)
            val i0 = f0 / hz; val i1 = f1 / hz
            var p = 0.0
            if (i1 - i0 < 1.5) {
                // Narrower than an FFT bin: interpolate so the bass end is smooth, not stepped.
                val c = (i0 + i1) / 2; val k = floor(c).toInt().coerceIn(0, size / 2 - 1); val fr = c - k
                p = mag2(k) * (1 - fr) + mag2(k + 1) * fr
            } else {
                for (k in ceil(i0).toInt()..min(floor(i1).toInt(), size / 2)) p = max(p, mag2(k))
            }
            out[b] = (10 * log10(p * 16.0 / window / window + 1e-12)).toFloat()
        }
    }

    private fun mag2(k: Int) = re[k] * re[k] + im[k] * im[k]
}
