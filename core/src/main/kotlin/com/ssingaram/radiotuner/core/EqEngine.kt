package com.ssingaram.radiotuner.core

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/**
 * Runs an [EqDesign] over interleaved float audio in double precision, crossfades whenever the
 * settings change so dragging a band never clicks, and finishes with a look-ahead limiter.
 * [submit] may be called from any thread; everything else belongs to the audio thread.
 */
class EqEngine(val channels: Int, val fs: Int) {
    private class Running(val design: EqDesign, channels: Int) {
        val z1 = Array(design.sections.size) { DoubleArray(channels) }
        val z2 = Array(design.sections.size) { DoubleArray(channels) }

        fun adopt(o: Running) {
            design.sections.forEachIndexed { i, s ->
                val j = o.design.sections.indexOfFirst { it.slot == s.slot }
                if (j >= 0) { o.z1[j].copyInto(z1[i]); o.z2[j].copyInto(z2[i]) }
            }
        }

        fun run(src: FloatArray, dst: DoubleArray, frames: Int, ch: Int) {
            val n = frames * ch
            val g = design.preamp
            for (i in 0 until n) dst[i] = src[i] * g
            design.sections.forEachIndexed { k, s ->
                val q = s.biquad
                val b0 = q.b0; val b1 = q.b1; val b2 = q.b2; val a1 = q.a1; val a2 = q.a2
                for (c in 0 until ch) {
                    var s1 = z1[k][c]; var s2 = z2[k][c]
                    var i = c
                    while (i < n) {
                        val x = dst[i]
                        val y = b0 * x + s1
                        s1 = b1 * x - a1 * y + s2
                        s2 = b2 * x - a2 * y
                        dst[i] = y
                        i += ch
                    }
                    // Flush denormals and recover from a corrupt stream.
                    z1[k][c] = if (abs(s1) < 1e-25 || !s1.isFinite()) 0.0 else s1
                    z2[k][c] = if (abs(s2) < 1e-25 || !s2.isFinite()) 0.0 else s2
                }
            }
        }
    }

    private val pending = AtomicReference<EqDesign?>()
    private var current = Running(EqDesign(emptyList(), 0.0, fs.toDouble()), channels)
    private var next: Running? = null
    private var fadePos = 0
    private val fadeLen = max(64, fs / 50)
    private var bufA = DoubleArray(0)
    private var bufB = DoubleArray(0)
    private val limiter = Limiter(channels, fs)
    private var primed = false

    /** Current gain reduction of the limiter, 0 or negative dB. */
    @Volatile var reductionDb = 0f
        private set

    fun submit(design: EqDesign) { pending.set(design) }

    fun reset() {
        current = Running(next?.design ?: current.design, channels)
        next = null
        primed = false
        limiter.reset()
    }

    /** Processes [frames] frames in place. */
    fun process(x: FloatArray, frames: Int) {
        val n = frames * channels
        if (bufA.size < n) { bufA = DoubleArray(n); bufB = DoubleArray(n) }
        if (next == null) pending.getAndSet(null)?.let { d ->
            if (!primed) current = Running(d, channels)
            else { next = Running(d, channels).also { it.adopt(current) }; fadePos = 0 }
        }
        primed = true
        current.run(x, bufA, frames, channels)
        next?.let { nx ->
            nx.run(x, bufB, frames, channels)
            var p = fadePos
            for (f in 0 until frames) {
                val m = if (p >= fadeLen) 1.0 else p.toDouble() / fadeLen
                for (c in 0 until channels) {
                    val i = f * channels + c
                    bufA[i] += (bufB[i] - bufA[i]) * m
                }
                p++
            }
            fadePos = p
            if (p >= fadeLen) { current = nx; next = null }
        }
        reductionDb = limiter.process(bufA, x, frames)
    }

    val latencyFrames get() = limiter.latency
}

/** Linked-channel look-ahead peak limiter. Leaves audio bit-identical (only delayed) while under the ceiling. */
class Limiter(private val ch: Int, fs: Int, private val ceiling: Double = 0.985) {
    val latency = max(16, fs * 3 / 1000)
    private val len = latency + 1
    private val delay = DoubleArray(latency * ch)
    private var dPos = 0
    // Monotonic queue for the sliding minimum.
    private val qVal = DoubleArray(len + 1)
    private val qIdx = LongArray(len + 1)
    private var qHead = 0
    private var qSize = 0
    private var t = 0L
    private var env = 1.0
    private val release = 1 - exp(-1.0 / (0.12 * fs))
    private val win = DoubleArray(len) { 1.0 }
    private var wPos = 0
    private var wSum = len.toDouble()
    private var reduced = 0

    fun reset() {
        delay.fill(0.0); dPos = 0; qHead = 0; qSize = 0; t = 0; env = 1.0
        win.fill(1.0); wPos = 0; wSum = len.toDouble(); reduced = 0
    }

    fun process(src: DoubleArray, dst: FloatArray, frames: Int): Float {
        var lowest = 1.0
        val cap = qVal.size
        for (f in 0 until frames) {
            var peak = 0.0
            for (c in 0 until ch) {
                val i = f * ch + c
                if (!src[i].isFinite()) src[i] = 0.0
                peak = max(peak, abs(src[i]))
            }
            val need = if (peak > ceiling) ceiling / peak else 1.0
            while (qSize > 0 && qVal[(qHead + qSize - 1) % cap] >= need) qSize--
            val tail = (qHead + qSize) % cap
            qVal[tail] = need; qIdx[tail] = t; qSize++
            if (qIdx[qHead] <= t - len) { qHead = (qHead + 1) % cap; qSize-- }
            t++
            val held = qVal[qHead]
            env = if (held < env) held else env + (held - env) * release
            if (env > 0.99999) env = 1.0
            val old = win[wPos]
            win[wPos] = env
            if (++wPos == len) wPos = 0
            if (old < 1.0) reduced--
            if (env < 1.0) reduced++
            wSum += env - old
            val g = if (reduced == 0) { wSum = len.toDouble(); 1.0 } else wSum / len
            lowest = min(lowest, g)
            for (c in 0 until ch) {
                val i = f * ch + c
                val o = delay[dPos + c]
                delay[dPos + c] = src[i]
                dst[i] = (o * g).toFloat()
            }
            dPos += ch
            if (dPos == delay.size) dPos = 0
        }
        return (20 * log10(max(1e-6, lowest))).toFloat()
    }
}
