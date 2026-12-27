package com.ssingaram.radiotuner.core

import kotlin.math.*

/** Normalised second-order section (a0 = 1). */
class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {

    fun responseDb(freq: Double, fs: Double): Double {
        val w = 2 * PI * freq / fs
        val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = b0 + b1 * c1 + b2 * c2
        val ni = b1 * s1 + b2 * s2
        val dr = 1 + a1 * c1 + a2 * c2
        val di = a1 * s1 + a2 * s2
        return 10 * log10(max(1e-20, (nr * nr + ni * ni) / (dr * dr + di * di)))
    }

    companion object {
        fun design(type: FilterType, freq: Double, gainDb: Double, q: Double, fs: Double): Biquad? {
            if (freq <= 0 || freq >= fs * 0.49 || q <= 0) return null
            if (type.usesGain && abs(gainDb) < 0.005) return null
            return if (type == FilterType.PEAK) matchedPeak(freq, gainDb, q, fs) else cookbook(type, freq, gainDb, q, fs)
        }

        /**
         * Peaking filter whose magnitude is matched to the analogue prototype (after M. Vicanek,
         * "Matched Second Order Digital Filters"), so bands near the top of the spectrum keep their
         * shape instead of being squeezed the way ordinary bilinear designs are.
         */
        private fun matchedPeak(freq: Double, gainDb: Double, q: Double, fs: Double): Biquad {
            val g = 10.0.pow(gainDb / 20)
            // Damping is split so that +x dB and -x dB are exact mirror images.
            val d = 1 / (2 * q * sqrt(g))
            val w0 = 2 * PI * freq / fs
            val e = exp(-d * w0)
            val a1 = if (d <= 1) -2 * e * cos(sqrt(1 - d * d) * w0) else -2 * e * cosh(sqrt(d * d - 1) * w0)
            val a2 = e * e
            val p1 = sin(w0 / 2).pow(2)
            val p0 = 1 - p1
            val p2 = 4 * p0 * p1
            val aa0 = (1 + a1 + a2).pow(2)
            val aa1 = (1 - a1 + a2).pow(2)
            val aa2 = -4 * a2
            val g2 = g * g
            val r1 = (aa0 * p0 + aa1 * p1 + aa2 * p2) * g2
            val r2 = (-aa0 + aa1 + 4 * (p0 - p1) * aa2) * g2
            val bb0 = aa0
            val bb2 = (r1 - r2 * p1 - bb0) / (4 * p1 * p1)
            val bb1 = max(0.0, r2 + bb0 + 4 * (p1 - p0) * bb2)
            val w = 0.5 * (sqrt(bb0) + sqrt(bb1))
            val b0 = 0.5 * (w + sqrt(max(0.0, w * w + bb2)))
            val b1 = 0.5 * (sqrt(bb0) - sqrt(bb1))
            val b2 = -bb2 / (4 * b0)
            return Biquad(b0, b1, b2, a1, a2)
        }

        /** Shelves, passes and notch: R. Bristow-Johnson's Audio EQ Cookbook. */
        private fun cookbook(type: FilterType, freq: Double, gainDb: Double, q: Double, fs: Double): Biquad {
            val w0 = 2 * PI * freq / fs
            val c = cos(w0)
            val alpha = sin(w0) / (2 * q)
            val a = 10.0.pow(gainDb / 40)
            val s = 2 * sqrt(a) * alpha
            val n: DoubleArray = when (type) {
                FilterType.LOW_SHELF -> doubleArrayOf(
                    a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s),
                    (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s,
                )
                FilterType.HIGH_SHELF -> doubleArrayOf(
                    a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s),
                    (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s,
                )
                FilterType.HIGH_PASS -> doubleArrayOf((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
                FilterType.LOW_PASS -> doubleArrayOf((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
                FilterType.NOTCH -> doubleArrayOf(1.0, -2 * c, 1.0, 1 + alpha, -2 * c, 1 - alpha)
                FilterType.PEAK -> error("handled by matchedPeak")
            }
            return Biquad(n[0] / n[3], n[1] / n[3], n[2] / n[3], n[4] / n[3], n[5] / n[3])
        }
    }
}
