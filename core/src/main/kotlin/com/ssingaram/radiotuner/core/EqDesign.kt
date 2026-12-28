package com.ssingaram.radiotuner.core

import kotlin.math.*

/** One active filter. [slot] is stable across edits so filter memory can be carried over. */
class Section(val slot: Int, val biquad: Biquad)

/** A finished filter set for one sample rate, with the gain that goes in front of it. */
class EqDesign(val sections: List<Section>, val preampDb: Double, val fs: Double, val keepVolume: Boolean = false, val surround: Double = 0.0) {
    val preamp: Double = 10.0.pow(preampDb / 20)

    val isPlain get() = sections.isEmpty() && surround == 0.0

    /** Filter response in dB, without the preamp. */
    fun curveDb(freq: Double): Double = sections.sumOf { it.biquad.responseDb(freq, fs) }

    companion object {
        private const val GRAPHIC_Q = 1.25

        fun of(s: EqSettings, fs: Double): EqDesign {
            if (!s.enabled) return EqDesign(emptyList(), 0.0, fs)
            val out = ArrayList<Section>()
            if (s.graphicOn) out += graphic(s.graphic, fs)
            if (s.parametricOn) s.bands.forEachIndexed { i, b ->
                if (b.enabled) Biquad.design(b.type, b.freq.toDouble(), b.gainDb.toDouble(), b.q.toDouble(), fs)
                    ?.let { out += Section(100 + i, it) }
            }
            val preamp = if (s.keepVolume) -loudnessShiftDb(out, fs) else s.preampDb.toDouble()
            return EqDesign(out, preamp, fs, s.keepVolume, s.surround.toDouble().coerceIn(0.0, 1.0))
        }

        /** Third-octave levels of typical music with the ear's (BS.1770 K) weighting already added, 25 Hz to 16 kHz. */
        private val EAR_WEIGHTED_MUSIC = doubleArrayOf(
            -16.0, -10.5, -6.0, -3.0, -1.4, -0.6, -0.6, -0.9, -1.4, -2.0, -2.6, -3.2, -3.8, -4.2, -4.6, -4.8,
            -4.4, -3.8, -3.4, -3.6, -4.2, -5.0, -6.0, -7.2, -8.6, -10.2, -12.4, -15.0, -18.5,
        )

        /** How much louder typical music would sound through these filters, in dB. */
        fun loudnessShiftDb(sections: List<Section>, fs: Double): Double {
            if (sections.isEmpty()) return 0.0
            var before = 0.0; var after = 0.0
            EAR_WEIGHTED_MUSIC.forEachIndexed { i, w ->
                val f = 25.0 * 2.0.pow(i / 3.0)
                if (f < fs * 0.49) {
                    val p = 10.0.pow(w / 10)
                    before += p
                    after += p * 10.0.pow(sections.sumOf { it.biquad.responseDb(f, fs) } / 10)
                }
            }
            return 10 * log10(after / before)
        }

        /**
         * Neighbouring octave bands overlap, so plain cascaded filters overshoot what the sliders say.
         * This solves for the individual filter gains that make the combined curve pass through every slider.
         */
        fun graphic(target: List<Float>, fs: Double): List<Section> {
            val idx = EqSettings.GRAPHIC_FREQS.indices.filter { EqSettings.GRAPHIC_FREQS[it] < fs * 0.46 && it < target.size }
            if (idx.all { abs(target[it]) < 0.005f }) return emptyList()
            val f = idx.map { EqSettings.GRAPHIC_FREQS[it] }
            val t = DoubleArray(f.size) { target[idx[it]].toDouble() }
            var g = t.copyOf()
            repeat(5) {
                val m = Array(f.size) { DoubleArray(f.size) }
                for (j in f.indices) {
                    // A silent band still needs a slope, so probe it with a small gain.
                    val gj = if (abs(g[j]) < 0.5) 0.5 else g[j]
                    val b = Biquad.design(FilterType.PEAK, f[j], gj, GRAPHIC_Q, fs)!!
                    for (i in f.indices) m[i][j] = b.responseDb(f[i], fs) / gj
                }
                g = solve(m, t.copyOf()).also { r -> for (k in r.indices) r[k] = r[k].coerceIn(-24.0, 24.0) }
            }
            return idx.indices.mapNotNull { k ->
                Biquad.design(FilterType.PEAK, f[k], g[k], GRAPHIC_Q, fs)?.let { Section(idx[k], it) }
            }
        }

        private fun solve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
            val n = b.size
            for (c in 0 until n) {
                val p = (c until n).maxByOrNull { abs(a[it][c]) }!!
                val row = a[c]; a[c] = a[p]; a[p] = row
                val v = b[c]; b[c] = b[p]; b[p] = v
                for (r in c + 1 until n) {
                    val k = a[r][c] / a[c][c]
                    for (j in c until n) a[r][j] -= k * a[c][j]
                    b[r] -= k * b[c]
                }
            }
            val x = DoubleArray(n)
            for (r in n - 1 downTo 0) {
                var s = b[r]
                for (j in r + 1 until n) s -= a[r][j] * x[j]
                x[r] = s / a[r][r]
            }
            return x
        }

        /** The same curve as stepped bands for Android's system-wide processor: (upper edge Hz, gain dB). */
        fun steppedBands(design: EqDesign, count: Int): List<Pair<Float, Float>> {
            val lo = 20.0; val hi = 20000.0
            return List(count) { i ->
                val upper = lo * (hi / lo).pow((i + 1.0) / count)
                val centre = lo * (hi / lo).pow((i + 0.5) / count)
                upper.toFloat() to design.curveDb(centre).coerceIn(-30.0, 24.0).toFloat()
            }
        }
    }
}
