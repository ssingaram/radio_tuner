package com.ssingaram.radiotuner.core

import kotlin.math.*

/** In-place FFT of a power-of-two length; [inverse] includes the 1/n. */
class Fft(private val n: Int) {
    private val cosT = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val sinT = DoubleArray(n / 2) { sin(2 * PI * it / n) }
    private val bits = Integer.numberOfTrailingZeros(n)

    fun forward(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            val j = Integer.reverse(i) ushr (32 - bits)
            if (j > i) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len
            var i = 0
            while (i < n) {
                var t = 0
                for (a in i until i + half) {
                    val b = a + half; val wr = cosT[t]; val wi = -sinT[t]; t += step
                    val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
                }
                i += len
            }
            len *= 2
        }
    }

    fun inverse(re: DoubleArray, im: DoubleArray) { forward(im, re); for (i in 0 until n) { re[i] /= n; im[i] /= n } }
}

/**
 * Tunes the equalizer to a room or car. A rising tone is played on the left, then the right speaker, and
 * recorded where the listener sits. Comparing the recording with the tone gives each speaker's response
 * there, free of the unknown delay of Bluetooth or Android Auto and of most background noise.
 */
object RoomTune {
    const val FS = 48000
    private const val SWEEP_S = 4.0
    private const val GAP_S = 1.0
    /** Silence recorded first, so the tap on the screen and the phone settling aren't measured. */
    const val LEAD_S = 1.0
    /** Room for a slow connection: Android Auto can lag by more than a second. */
    private const val TAIL_S = 3.0
    private const val MAX_LAG_S = 2.5
    private const val LOW = 20.0
    private const val HIGH = 20000.0
    private const val LEVEL = 0.22
    const val POINTS = 120

    private val sweepN = (SWEEP_S * FS).toInt()
    private val spacing = ((SWEEP_S + GAP_S) * FS).toInt()
    val playFrames = spacing + sweepN
    val recordFrames = ((LEAD_S + TAIL_S) * FS).toInt() + playFrames

    val freqs = DoubleArray(POINTS) { LOW * (HIGH / LOW).pow(it / (POINTS - 1.0)) }

    enum class Place(val label: String, private vararg val curve: Pair<Double, Double>) {
        /** The balance Harman's listeners preferred from speakers in a room. */
        ROOM("Room", 20.0 to 5.0, 60.0 to 5.0, 150.0 to 2.0, 300.0 to 0.5, 1000.0 to 0.0, 2500.0 to -1.0, 5000.0 to -2.0, 10000.0 to -3.5, 20000.0 to -6.0),
        /** Cars need more bass to sound the same over road noise. */
        CAR("Car", 20.0 to 9.0, 60.0 to 9.0, 100.0 to 6.5, 160.0 to 3.5, 300.0 to 1.0, 1000.0 to 0.0, 2500.0 to -1.0, 5000.0 to -2.5, 10000.0 to -4.0, 20000.0 to -7.0);

        fun target(hz: Double): Double {
            val i = curve.indexOfLast { it.first <= hz }.coerceIn(0, curve.size - 2)
            val (a, b) = curve[i] to curve[i + 1]
            return a.second + (b.second - a.second) * (ln(hz / a.first) / ln(b.first / a.first)).coerceIn(0.0, 1.0)
        }
    }

    /** Range a microphone can be trusted in. Phone microphones are only loosely specified outside the middle. */
    enum class Mic(val low: Double, val high: Double) { PHONE(90.0, 6000.0), MEASUREMENT(30.0, 16000.0) }

    private val sweep: FloatArray by lazy {
        val l = ln(HIGH / LOW)
        FloatArray(sweepN) { i ->
            val t = i.toDouble() / FS
            val fade = min(1.0, min(i / (0.03 * FS), (sweepN - i) / (0.01 * FS)))
            (LEVEL * fade * sin(2 * PI * LOW * SWEEP_S / l * (exp(t / SWEEP_S * l) - 1))).toFloat()
        }
    }

    /** The test sound, interleaved stereo. */
    fun signal(): FloatArray = FloatArray(playFrames * 2).also { o -> for (i in 0 until sweepN) { o[i * 2] = sweep[i]; o[(i + spacing) * 2 + 1] = sweep[i] } }

    /** What one speaker sounds like from one spot: power at [freqs], with the noise measured the same way. */
    class Response(val power: DoubleArray, val noise: DoubleArray, val arrivalS: Double, val sharpnessDb: Double, val compactDb: Double) {
        /** Difference between the strongest and weakest part of the midrange. Real speakers stay within reason; single notes don't. */
        val spreadDb = freqs.indices.filter { freqs[it] in 300.0..4000.0 }.map { 10 * log10(max(power[it], 1e-30)) }.let { it.max() - it.min() }
        fun snrDb(i: Int) = 10 * log10(max(power[i], 1e-30) / max(noise[i], 1e-30))
        val clarityDb = freqs.indices.filter { freqs[it] in 200.0..5000.0 }.map(::snrDb).sorted().let { it[it.size / 2] }
    }

    enum class Problem { SILENT, TOO_QUIET, TOO_LOUD }
    class Spot(val speakers: List<Response>, val problem: Problem?, /** Everything found, also what was not trusted. */ val heard: List<Response> = speakers)

    private class Work { val n = Integer.highestOneBit(recordFrames + sweepN - 1) * 2; val fft = Fft(n) }

    fun analyse(rec: FloatArray): Spot {
        if (rec.all { it == 0f }) return Spot(emptyList(), Problem.SILENT)
        if (rec.count { abs(it) > 0.985f } > 20) return Spot(emptyList(), Problem.TOO_LOUD)
        val w = Work(); val n = w.n
        val yr = DoubleArray(n) { if (it < rec.size) rec[it].toDouble() else 0.0 }; val yi = DoubleArray(n)
        val xr = DoubleArray(n) { if (it < sweepN) sweep[it].toDouble() else 0.0 }; val xi = DoubleArray(n)
        w.fft.forward(yr, yi); w.fft.forward(xr, xi)
        var top = 0.0; for (i in 0 until n) top = max(top, xr[i] * xr[i] + xi[i] * xi[i])
        for (i in 0 until n) {
            val d = xr[i] * xr[i] + xi[i] * xi[i] + top * 1e-5
            val re = (yr[i] * xr[i] + yi[i] * xi[i]) / d; yi[i] = (yi[i] * xr[i] - yr[i] * xi[i]) / d; yr[i] = re
        }
        w.fft.inverse(yr, yi)
        // Both speakers' arrivals are a known time apart, which finds them even in noise.
        var at = 0; var best = 0.0
        for (i in 0 until ((LEAD_S + MAX_LAG_S) * FS).toInt()) { val e = yr[i] * yr[i] + yr[i + spacing] * yr[i + spacing]; if (e > best) { best = e; at = i } }
        val near = (0.03 * FS).toInt()
        val all = listOf(0, spacing).map { shift ->
            val c = at + shift; val from = max(0, c - near)
            val p = (from..c + near).maxByOrNull { abs(yr[it]) }!!
            Response(bands(yr, p), bands(yr, p + (0.6 * FS).toInt()), (p - shift).toDouble() / FS, sharpness(yr, p), compact(yr, p))
        }
        val good = all.filter { it.clarityDb > 12 && it.sharpnessDb > 35 && it.compactDb > -22 && it.spreadDb < 45 }
        return Spot(good, if (good.isEmpty()) Problem.TOO_QUIET else null, all)
    }

    /**
     * How far the arrival at [p] stands out from the time around it. The test tone collapses into a sharp
     * click here; speech, beeps and music in the recording stay smeared out, however loud they are.
     */
    private fun sharpness(h: DoubleArray, p: Int): Double {
        var e = 0.0; var n = 0
        for ((a, b) in listOf(-0.35 to -0.05, 0.5 to 0.9)) for (i in p + (a * FS).toInt() until p + (b * FS).toInt()) if (i in h.indices) { e += h[i] * h[i]; n++ }
        return 10 * log10(max(h[p] * h[p], 1e-30) / max(e / max(n, 1), 1e-30))
    }

    /** Share of the sound's energy that is in its first instant. */
    private fun compact(h: DoubleArray, p: Int): Double {
        var e = 0.0; for (i in p - FS / 200 until p + FS * 3 / 10) if (i in h.indices) e += h[i] * h[i]
        return 10 * log10(max(h[p] * h[p], 1e-30) / max(e, 1e-30))
    }

    /** Power in third-octave bands of the 0.3 s that follow sample [p] of the impulse response. */
    private fun bands(h: DoubleArray, p: Int): DoubleArray {
        val n = 32768; val re = DoubleArray(n); val im = DoubleArray(n)
        val pre = (0.005 * FS).toInt(); val len = (0.3 * FS).toInt(); val fade = (0.1 * FS).toInt()
        for (k in -pre until len) {
            val g = if (k < 0) 0.5 + 0.5 * cos(PI * k / pre) else if (k > len - fade) 0.5 - 0.5 * cos(PI * (len - k) / fade) else 1.0
            if (p + k in h.indices) re[k + pre] = h[p + k] * g
        }
        small.forward(re, im)
        val hz = FS.toDouble() / n; val half = 2.0.pow(1 / 6.0)
        return DoubleArray(POINTS) { i ->
            val a = floor(freqs[i] / half / hz).toInt().coerceAtLeast(1); val b = ceil(freqs[i] * half / hz).toInt().coerceAtMost(n / 2 - 1)
            var s = 0.0; for (k in a..b) s += re[k] * re[k] + im[k] * im[k]; s / (b - a + 1)
        }
    }
    private val small by lazy { Fft(32768) }

    /** All arrays are in dB at [freqs], with 0 dB being the level of the midrange. */
    class Result(val place: Place, val measured: FloatArray, val target: FloatArray, val correction: FloatArray, val trusted: ClosedFloatingPointRange<Double>)

    private fun mid(a: DoubleArray) = freqs.indices.filter { freqs[it] in 300.0..3000.0 }.map { a[it] }.average()

    fun combine(spots: List<Spot>, place: Place, mic: Mic): Result {
        val all = spots.flatMap { it.speakers }
        require(all.isNotEmpty())
        // Each measurement counts equally, however near the speaker was.
        val power = DoubleArray(POINTS); val clear = DoubleArray(POINTS)
        for (r in all) {
            val db = DoubleArray(POINTS) { 10 * log10(max(r.power[it], 1e-30)) }; val m = mid(db)
            for (i in power.indices) { power[i] += 10.0.pow((db[i] - m) / 10) / all.size; clear[i] += r.snrDb(i) / all.size }
        }
        val level = DoubleArray(POINTS) { 10 * log10(power[it]) }.let { a -> val m = mid(a); DoubleArray(POINTS) { a[it] - m } }
        val target = DoubleArray(POINTS) { place.target(freqs[it]) }.let { a -> val m = mid(a); DoubleArray(POINTS) { a[it] - m } }
        val want = DoubleArray(POINTS) { target[it] - level[it] }
        val broad = smooth(want, 1.0)
        fun ramp(x: Double, zero: Double, one: Double) = (ln(x / zero) / ln(one / zero)).coerceIn(0.0, 1.0)
        val fix = DoubleArray(POINTS) { i ->
            val f = freqs[i]
            val heard = ((clear[i] - 6) / 9).coerceIn(0.0, 1.0) * ramp(f, mic.high * 2, mic.high)
            // A narrow dip is sound cancelling itself out: boosting it wastes power and never fills it.
            if (want[i] > 0) min(want[i], max(0.0, broad[i])).coerceAtMost(MAX_BOOST) * heard * ramp(f, mic.low / 2, mic.low)
            // A microphone with weak bass can only make a boom look smaller, so cuts are safe lower down.
            else want[i].coerceAtLeast(-MAX_CUT) * heard * ramp(f, min(mic.low / 2, 30.0), min(mic.low, 45.0))
        }
        val s = smooth(fix, 1 / 6.0)
        return Result(place, level.f(), target.f(), s.f(), mic.low..mic.high)
    }

    private fun DoubleArray.f() = FloatArray(size) { this[it].toFloat() }
    private const val MAX_BOOST = 6.0
    private const val MAX_CUT = 10.0

    private fun smooth(a: DoubleArray, octaves: Double): DoubleArray {
        val r = (octaves / 2 / (log2(HIGH / LOW) / (POINTS - 1))).roundToInt()
        return DoubleArray(a.size) { i -> var s = 0.0; var n = 0; for (k in max(0, i - r)..min(a.size - 1, i + r)) { s += a[k]; n++ }; s / n }
    }

    /** Fader positions whose combined curve follows the correction. */
    fun graphic(r: Result): List<Float> = EqSettings.GRAPHIC_FREQS.map { c ->
        val near = freqs.indices.filter { abs(log2(freqs[it] / c)) <= 0.5 }
        ((near.map { r.correction[it] }.average() * 10).roundToInt() / 10f).coerceIn(-EqSettings.MAX_GAIN, EqSettings.MAX_GAIN)
    }

    private fun curve(b: ParamBand): DoubleArray {
        val d = EqDesign.of(EqSettings(graphicOn = false, parametricOn = true, bands = listOf(b), keepVolume = false), FS.toDouble())
        return DoubleArray(POINTS) { d.curveDb(freqs[it]) }
    }

    /** Peaks placed one by one where the remaining error is largest, all adjusted together after each addition. */
    fun parametric(r: Result, count: Int = 8): List<ParamBand> {
        val bands = ArrayList<ParamBand>(); val curves = ArrayList<DoubleArray>()
        val left = DoubleArray(POINTS) { r.correction[it].toDouble() }
        fun cost(a: DoubleArray) = a.sumOf { it * it }
        fun refine(rounds: Int) {
            var step = 1.0
            repeat(rounds) {
                for (i in bands.indices) {
                    val base = DoubleArray(POINTS) { left[it] + curves[i][it] }
                    var best = cost(left)
                    for (t in 0 until 6) {
                        val b = bands[i]; val up = if (t % 2 == 0) step else -step
                        val c = when (t / 2) {
                            0 -> b.copy(gainDb = (b.gainDb + up * 2).toFloat().coerceIn(-12f, MAX_BOOST.toFloat() + 1))
                            1 -> b.copy(freq = (b.freq * 2.0.pow(up / 2)).toFloat().coerceIn(30f, 16000f))
                            else -> b.copy(q = (b.q * 2.0.pow(up)).toFloat().coerceIn(0.4f, 5f))
                        }
                        val k = curve(c); val e = DoubleArray(POINTS) { base[it] - k[it] }; val x = cost(e)
                        if (x < best - 1e-9) { best = x; bands[i] = c; curves[i] = k; e.copyInto(left) }
                    }
                }
                step *= 0.8
            }
        }
        while (bands.size < count) {
            val i = left.indices.maxByOrNull { abs(left[it]) }!!
            if (abs(left[i]) < 0.7) break
            val b = ParamBand(FilterType.PEAK, freqs[i].toFloat().coerceIn(30f, 16000f), left[i].toFloat(), 1.4f)
            val k = curve(b); bands += b; curves += k
            for (j in left.indices) left[j] -= k[j]
            refine(10)
        }
        refine(16)
        return bands.filter { abs(it.gainDb) >= 0.3f }.sortedBy { it.freq }
            .map { it.copy(freq = (if (it.freq < 1000) it.freq.roundToInt() else (it.freq / 10).roundToInt() * 10).toFloat(), gainDb = (it.gainDb * 10).roundToInt() / 10f, q = (it.q * 100).roundToInt() / 100f) }
            .ifEmpty { listOf(ParamBand()) }
    }

    fun apply(s: EqSettings, r: Result, parametric: Boolean): EqSettings = s.copy(
        enabled = true, keepVolume = true, graphicOn = !parametric, parametricOn = parametric,
        graphic = if (parametric) s.graphic else graphic(r), bands = if (parametric) parametric(r) else s.bands)

    /** The response to expect with [s] switched on. */
    fun expected(r: Result, s: EqSettings): FloatArray {
        val d = EqDesign.of(s, FS.toDouble()); val a = DoubleArray(POINTS) { r.measured[it] + d.curveDb(freqs[it]) }; val m = mid(a)
        return FloatArray(POINTS) { (a[it] - m).toFloat() }
    }
}
