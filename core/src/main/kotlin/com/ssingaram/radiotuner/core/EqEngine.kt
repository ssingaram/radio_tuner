package com.ssingaram.radiotuner.core

import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/**
 * Runs an [EqDesign] over interleaved float audio in double precision, crossfades whenever the
 * settings change so dragging a band never clicks, and finishes with a look-ahead limiter.
 * With [EqDesign.keepVolume] it also compares the loudness of the sound before and after the filters
 * and slowly trims out the difference, so the result fits the music that is actually playing.
 * [submit] may be called from any thread; everything else belongs to the audio thread.
 */
class EqEngine(val channels: Int, val fs: Int) {
    private class Running(val design: EqDesign, channels: Int, fs: Int) {
        private val width = if (channels == 2 && design.surround > 0) Surround(fs, design.surround) else null
        private val match = if (design.keepVolume && !design.isPlain) LoudnessMatch(channels, fs) else null
        val z1 = Array(design.sections.size) { DoubleArray(channels) }
        val z2 = Array(design.sections.size) { DoubleArray(channels) }

        fun adopt(o: Running) {
            design.sections.forEachIndexed { i, s ->
                val j = o.design.sections.indexOfFirst { it.slot == s.slot }
                if (j >= 0) { o.z1[j].copyInto(z1[i]); o.z2[j].copyInto(z2[i]) }
            }
            if (o.width != null) width?.adopt(o.width)
            if (o.match != null) match?.adopt(o.match)
        }

        fun keepTrimOf(o: Running) { if (o.match != null) match?.adopt(o.match) }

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
            width?.process(dst, frames)
            match?.process(src, dst, frames)
        }
    }

    private val pending = AtomicReference<EqDesign?>()
    private var current = Running(EqDesign(emptyList(), 0.0, fs.toDouble()), channels, fs)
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
        current = Running(next?.design ?: current.design, channels, fs).also { n -> n.keepTrimOf(next ?: current) }
        next = null
        primed = false
        limiter.reset()
    }

    /** Processes [frames] frames in place. */
    fun process(x: FloatArray, frames: Int) {
        val n = frames * channels
        if (bufA.size < n) { bufA = DoubleArray(n); bufB = DoubleArray(n) }
        if (next == null) pending.getAndSet(null)?.let { d ->
            if (!primed) current = Running(d, channels, fs)
            else { next = Running(d, channels, fs).also { it.adopt(current) }; fadePos = 0 }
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

/**
 * Turns "this frame needs gain g" into a smooth gain that is already in place when the frame arrives,
 * [latency] frames later. Exactly 1.0 whenever nothing needs reducing.
 */
class GainRider(fs: Int) {
    val latency = max(16, fs * 4 / 1000)
    private val len = latency + 1
    // Monotonic queue for the sliding minimum.
    private val qVal = DoubleArray(len + 1)
    private val qIdx = LongArray(len + 1)
    private var qHead = 0
    private var qSize = 0
    private var t = 0L
    private var env = 1.0
    // Lets go quickly after a single drum hit, slowly while it is working steadily, so it neither pumps nor growls.
    private val fast = 1 - exp(-1.0 / (0.08 * fs))
    private val slow = 1 - exp(-1.0 / (0.7 * fs))
    private val busyRate = 1 - exp(-1.0 / (0.25 * fs))
    private var busy = 0.0
    private val win = DoubleArray(len) { 1.0 }
    private var wPos = 0
    private var wSum = len.toDouble()
    private var reduced = 0

    fun reset() {
        qHead = 0; qSize = 0; t = 0; env = 1.0; busy = 0.0
        win.fill(1.0); wPos = 0; wSum = len.toDouble(); reduced = 0
    }

    fun next(need: Double): Double {
        val cap = qVal.size
        while (qSize > 0 && qVal[(qHead + qSize - 1) % cap] >= need) qSize--
        val tail = (qHead + qSize) % cap
        qVal[tail] = need; qIdx[tail] = t; qSize++
        if (qIdx[qHead] <= t - len) { qHead = (qHead + 1) % cap; qSize-- }
        t++
        val held = qVal[qHead]
        busy += ((if (env < 0.999) 1.0 else 0.0) - busy) * busyRate
        env = if (held < env) held else env + (held - env) * (fast + (slow - fast) * busy)
        if (env > 0.99999) env = 1.0
        val old = win[wPos]
        win[wPos] = env
        if (++wPos == len) wPos = 0
        if (old < 1.0) reduced--
        if (env < 1.0) reduced++
        wSum += env - old
        return if (reduced == 0) { wSum = len.toDouble(); 1.0 } else wSum / len
    }
}

/**
 * Keeps peaks under the ceiling in two look-ahead stages, linked across channels. The first eases back
 * only the bass, which is what overshoots when bass is boosted, so the rest of the music does not dip
 * with every beat. The second is a full-range safety net. Untouched audio passes bit-identical, only delayed.
 */
class Limiter(private val ch: Int, fs: Int, private val ceiling: Double = 0.985) {
    private val bassRider = GainRider(fs)
    private val rider = GainRider(fs)
    val latency = bassRider.latency + rider.latency
    private val d1 = DoubleArray(bassRider.latency * ch)
    private val b1 = DoubleArray(bassRider.latency * ch)
    private val d2 = DoubleArray(rider.latency * ch)
    private var p1 = 0
    private var p2 = 0
    private val low = DoubleArray(ch * 2)
    private val lp = 1 - exp(-2 * PI * 170 / fs)

    fun reset() {
        d1.fill(0.0); b1.fill(0.0); d2.fill(0.0); low.fill(0.0); p1 = 0; p2 = 0
        bassRider.reset(); rider.reset()
    }

    fun process(src: DoubleArray, dst: FloatArray, frames: Int): Float {
        var lowest = 1.0
        for (f in 0 until frames) {
            var needBass = 1.0
            for (c in 0 until ch) {
                val i = f * ch + c
                if (!src[i].isFinite()) src[i] = 0.0
                val x = src[i]
                low[c * 2] += (x - low[c * 2]) * lp
                low[c * 2 + 1] += (low[c * 2] - low[c * 2 + 1]) * lp
                val b = low[c * 2 + 1]
                val over = abs(x) - ceiling
                // Only bass that is pushing this peak outwards can help by stepping back.
                if (over > 0 && b * x > 0) needBass = min(needBass, max(0.4, 1 - over / abs(b)))
            }
            val gb = bassRider.next(needBass)
            var peak = 0.0
            for (c in 0 until ch) {
                val i = f * ch + c; val k = p1 + c
                val x = d1[k]; val b = b1[k]
                d1[k] = src[i]; b1[k] = low[c * 2 + 1]
                val y = if (gb == 1.0) x else x + b * (gb - 1)
                src[i] = y
                peak = max(peak, abs(y))
            }
            p1 += ch; if (p1 == d1.size) p1 = 0
            val g = rider.next(if (peak > ceiling) ceiling / peak else 1.0)
            lowest = min(lowest, g)
            for (c in 0 until ch) {
                val i = f * ch + c; val k = p2 + c
                val o = d2[k]; d2[k] = src[i]
                dst[i] = (o * g).toFloat()
            }
            p2 += ch; if (p2 == d2.size) p2 = 0
        }
        return (20 * log10(max(1e-6, lowest))).toFloat()
    }
}
