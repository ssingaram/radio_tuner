package com.ssingaram.radiotuner.core

import kotlin.math.*

/** Mean square after the ITU-R BS.1770 "K" weighting, summed over channels. */
class KMeter(private val ch: Int, fs: Int) {
    private val stages = listOfNotNull(
        Biquad.design(FilterType.HIGH_SHELF, 1681.97, 4.0, 0.7072, fs.toDouble()),
        Biquad.design(FilterType.HIGH_PASS, 38.135, 0.0, 0.5003, fs.toDouble()),
    )
    private val z = Array(stages.size) { DoubleArray(ch * 2) }

    inline fun measure(frames: Int, sample: (Int) -> Double): Double {
        var sum = 0.0
        for (f in 0 until frames) for (c in 0 until channels) {
            val y = weigh(c, sample(f * channels + c))
            sum += y * y
        }
        return sum / max(1, frames)
    }

    val channels get() = ch

    fun weigh(c: Int, x: Double): Double {
        var v = x
        for (k in stages.indices) {
            val q = stages[k]; val s = z[k]
            val y = q.b0 * v + s[c * 2]
            s[c * 2] = q.b1 * v - q.a1 * y + s[c * 2 + 1]
            s[c * 2 + 1] = q.b2 * v - q.a2 * y
            v = y
        }
        return if (v.isFinite()) v else { z.forEach { it.fill(0.0) }; 0.0 }
    }
}

/**
 * Trims the filtered sound to the loudness of the original. It follows a long average, so it corrects
 * for the kind of music playing without riding its loud and quiet passages.
 */
class LoudnessMatch(private val ch: Int, private val fs: Int) {
    private val before = KMeter(ch, fs)
    private val after = KMeter(ch, fs)
    private var eIn = 0.0
    private var eOut = 0.0
    private var heard = 0.0
    private var target = 1.0
    private var gain = 1.0

    fun adopt(o: LoudnessMatch) { target = o.target; gain = o.gain }

    fun process(src: FloatArray, dst: DoubleArray, frames: Int) {
        if (frames <= 0) return
        val a = before.measure(frames) { src[it].toDouble() }
        val b = after.measure(frames) { dst[it] }
        val sec = frames.toDouble() / fs
        if (a > 1e-7 && b > 0) { // Silence says nothing about tone.
            heard += sec
            val k = (sec / min(heard, 8.0)).coerceAtMost(1.0)
            eIn += (a - eIn) * k
            eOut += (b - eOut) * k
            if (heard > 0.4) target = sqrt(eIn / eOut).coerceIn(0.4, 2.5)
        }
        val end = gain + (target - gain) * (1 - exp(-sec / 0.4))
        val step = (end - gain) / frames
        var g = gain
        for (f in 0 until frames) {
            g += step
            for (c in 0 until ch) dst[f * ch + c] *= g
        }
        gain = end
    }
}

/**
 * Widens the stage and adds a little early reflection, for speakers and headphones alike. Everything it
 * adds goes only into the difference between left and right, so it cancels out completely in mono:
 * voices stay in the centre and nothing goes missing on a single speaker. Bass is left alone.
 */
class Surround(fs: Int, amount: Double) {
    private val widen = 1.1 * amount
    private val room = 0.34 * amount
    private val hp = 1 - exp(-2 * PI * 220 / fs)
    private val lp = 1 - exp(-2 * PI * 6500 / fs)
    private var sLow = 0.0
    private var mLow = 0.0
    private var mSoft = 0.0
    private val line = DoubleArray(fs * 40 / 1000 + 1)
    private var pos = 0
    private val taps = intArrayOf(fs * 113 / 10000, fs * 191 / 10000, fs * 297 / 10000)
    private val gains = doubleArrayOf(1.0, -0.7, 0.45)

    fun adopt(o: Surround) {
        sLow = o.sLow; mLow = o.mLow; mSoft = o.mSoft
        if (o.line.size == line.size) { o.line.copyInto(line); pos = o.pos }
    }

    fun process(x: DoubleArray, frames: Int) {
        for (f in 0 until frames) {
            val i = f * 2
            val m = (x[i] + x[i + 1]) * 0.5
            val s = (x[i] - x[i + 1]) * 0.5
            sLow += (s - sLow) * hp
            mLow += (m - mLow) * hp
            mSoft += (m - mLow - mSoft) * lp
            line[pos] = if (mSoft.isFinite()) mSoft else 0.0
            var echo = 0.0
            for (k in taps.indices) { val p = pos - taps[k]; echo += line[if (p < 0) p + line.size else p] * gains[k] }
            if (++pos == line.size) pos = 0
            val side = s + (s - sLow) * widen + echo * room
            x[i] = m + side
            x[i + 1] = m - side
        }
        if (!sLow.isFinite() || !mLow.isFinite() || !mSoft.isFinite()) { sLow = 0.0; mLow = 0.0; mSoft = 0.0 }
    }
}
