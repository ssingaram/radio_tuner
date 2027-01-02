package com.ssingaram.radiotuner.core

import java.io.File
import kotlin.math.*
import kotlin.random.Random
import kotlin.test.*

class CoreTest {
    private fun graphicOnly(vararg g: Int) = EqSettings(graphic = g.map { it.toFloat() })

    @Test fun slidersAreHitExactly() {
        val sets = listOf(
            graphicOnly(12, 12, 12, 12, 12, 12, 12, 12, 12, 12), graphicOnly(12, -12, 12, -12, 12, -12, 12, -12, 12, -12),
            graphicOnly(6, 4, 0, 0, -3, 0, 2, 5, 6, 3), graphicOnly(0, 0, 0, 0, 12, 0, 0, 0, 0, 0),
        )
        for (fs in listOf(44100.0, 48000.0, 96000.0)) for (s in sets) {
            val d = EqDesign.of(s, fs)
            EqSettings.GRAPHIC_FREQS.forEachIndexed { i, f -> assertEquals(s.graphic[i].toDouble(), d.curveDb(f), 0.35, "fs $fs band $f") }
        }
    }

    @Test fun equalSlidersGiveAFlatLine() {
        val d = EqDesign.of(graphicOnly(6, 6, 6, 6, 6, 6, 6, 6, 6, 6), 48000.0)
        var f = 40.0
        while (f < 14000) { assertEquals(6.0, d.curveDb(f), 0.8, "at $f"); f *= 1.05 }
    }

    @Test fun peakFollowsAnalogueShapeNearTheTop() {
        val fs = 48000.0; val f0 = 14000.0; val q = 1.0; val g = 9.0
        val b = Biquad.design(FilterType.PEAK, f0, g, q, fs)!!
        assertEquals(g, b.responseDb(f0, fs), 0.05)
        val a = 10.0.pow(g / 40)
        for (f in listOf(2000.0, 7000.0, 10000.0, 18000.0, 20000.0)) {
            val x = f / f0
            val an = 10 * log10(((1 - x * x).pow(2) + (x * a / q).pow(2)) / ((1 - x * x).pow(2) + (x / (a * q)).pow(2)))
            assertEquals(an, b.responseDb(f, fs), 0.8, "at $f")
        }
    }

    @Test fun boostAndCutMirror() {
        for (t in listOf(FilterType.PEAK, FilterType.LOW_SHELF, FilterType.HIGH_SHELF)) for (f in listOf(50.0, 900.0, 9000.0)) {
            val u = Biquad.design(t, 1000.0, 8.0, 1.0, 48000.0)!!; val d = Biquad.design(t, 1000.0, -8.0, 1.0, 48000.0)!!
            assertEquals(0.0, u.responseDb(f, 48000.0) + d.responseDb(f, 48000.0), 0.1)
        }
    }

    @Test fun everyFilterIsStable() {
        for (fs in listOf(22050.0, 44100.0, 192000.0)) for (t in FilterType.entries)
            for (f in listOf(20.0, 100.0, 5000.0, 20000.0)) for (q in listOf(0.2, 1.0, 12.0)) for (g in listOf(-12.0, 12.0)) {
                val b = Biquad.design(t, f, g, q, fs) ?: continue
                assertTrue(abs(b.a2) < 1 && abs(b.a1) < 1 + b.a2, "$t $f $q $g $fs")
                assertTrue(listOf(b.b0, b.b1, b.b2).all { it.isFinite() })
            }
    }

    private fun sine(f: Double, fs: Int, n: Int, amp: Double, ch: Int = 2) =
        FloatArray(n * ch) { (amp * sin(2 * PI * f * (it / ch) / fs)).toFloat() }

    private fun run(e: EqEngine, x: FloatArray, block: Int = 1000): FloatArray {
        val out = x.copyOf(); val ch = e.channels; var p = 0; val tmp = FloatArray(block * ch)
        while (p < x.size / ch) {
            val n = min(block, x.size / ch - p)
            out.copyInto(tmp, 0, p * ch, (p + n) * ch); e.process(tmp, n); tmp.copyInto(out, p * ch, 0, n * ch); p += n
        }
        return out
    }

    @Test fun measuredToneMatchesCurve() {
        val s = EqSettings(graphicOn = false, parametricOn = true, keepVolume = false,
            bands = listOf(ParamBand(FilterType.PEAK, 1000f, 6f, 2f), ParamBand(FilterType.LOW_SHELF, 200f, -4f, 0.7f)))
        val d = EqDesign.of(s, 48000.0)
        for (f in listOf(60.0, 1000.0, 3000.0)) {
            val e = EqEngine(2, 48000).apply { submit(d) }
            val o = run(e, sine(f, 48000, 48000, 0.1))
            var sum = 0.0; for (i in 48000 until 96000) sum += o[i].toDouble().pow(2)
            assertEquals(d.curveDb(f), 20 * log10(sqrt(sum / 48000) / (0.1 / sqrt(2.0))), 0.05)
        }
    }

    @Test fun offMeansUntouched() {
        val r = Random(1); val x = FloatArray(20000) { r.nextFloat() * 1.8f - 0.9f }
        val e = EqEngine(2, 48000).apply { submit(EqDesign.of(EqSettings(enabled = false), 48000.0)) }
        val o = run(e, x); val lat = e.latencyFrames * 2
        for (i in lat until x.size) assertEquals(x[i - lat], o[i])
    }

    @Test fun limiterNeverLetsPeaksThrough() {
        val r = Random(2); val x = FloatArray(200000) { (r.nextFloat() * 2 - 1) * (if ((it / 9000) % 2 == 0) 0.3f else 4f) }
        val o = run(EqEngine(2, 44100), x, 333)
        assertTrue(o.all { abs(it) <= 0.9851f }, "max ${o.maxOf { abs(it) }}")
    }

    /** Dense, mastered-loud "music": shaped noise with a beat, compressed to near full scale. */
    private fun loudMusic(fs: Int, sec: Int, bass: Double, treble: Double): FloatArray {
        val r = Random(7); val n = fs * sec; val x = DoubleArray(n * 2)
        val lo = Biquad.design(FilterType.LOW_SHELF, 150.0, bass, 0.7, fs.toDouble())
        val hi = Biquad.design(FilterType.HIGH_SHELF, 2500.0, treble, 0.5, fs.toDouble())
        for (c in 0..1) {
            var p0 = 0.0; var p1 = 0.0; var p2 = 0.0; val z = DoubleArray(4)
            for (i in 0 until n) {
                val w = r.nextDouble() * 2 - 1
                p0 = 0.99765 * p0 + w * 0.0990460; p1 = 0.96300 * p1 + w * 0.2965164; p2 = 0.57000 * p2 + w * 1.0526913
                var v = (p0 + p1 + p2 + w * 0.1848) * (0.55 + 0.45 * exp(-(i % (fs / 2)) / (0.12 * fs)))
                for ((k, q) in listOfNotNull(lo, hi).withIndex()) { val y = q.b0 * v + z[k * 2]; z[k * 2] = q.b1 * v - q.a1 * y + z[k * 2 + 1]; z[k * 2 + 1] = q.b2 * v - q.a2 * y; v = y }
                x[i * 2 + c] = v
            }
        }
        val rms = sqrt(x.sumOf { it * it } / x.size)
        return FloatArray(x.size) { (tanh(x[it] / rms * 0.32) * 0.97).toFloat() }
    }

    private fun loudness(x: FloatArray, from: Int, fs: Int): Double {
        val m = KMeter(2, fs); val y = x.copyOfRange(from * 2, x.size)
        return 10 * log10(m.measure(y.size / 2) { y[it].toDouble() })
    }

    @Test fun volumeStaysTheSame() {
        val fs = 44100
        val curves = mapOf(
            "bass lift" to BuiltInPresets.all.first { it.first == "Bass lift" }.second, "rock" to BuiltInPresets.all.first { it.first == "Rock" }.second,
            "speech" to BuiltInPresets.all.first { it.first == "Clear speech" }.second,
            "one slider up" to graphicOnly(0, 0, 0, 0, 0, 12, 0, 0, 0, 0), "all up" to graphicOnly(8, 8, 8, 8, 8, 8, 8, 8, 8, 8),
            "big bass" to graphicOnly(12, 10, 6, 0, 0, 0, 0, 0, 0, 0), "treble" to graphicOnly(0, 0, 0, 0, 0, 0, 0, 6, 9, 9),
            "surround" to EqSettings(surround = 1f), "auto" to AutoTune.apply(EqSettings(), AutoTune.general, true, true),
        )
        for ((bass, treble) in listOf(0.0 to 0.0, 8.0 to -4.0, -6.0 to 5.0)) {
            val x = loudMusic(fs, 9, bass, treble); val ref = loudness(x, fs * 4, fs)
            for ((name, s) in curves) {
                val e = EqEngine(2, fs).apply { submit(EqDesign.of(s, fs.toDouble())) }
                val d = loudness(run(e, x), fs * 4, fs) - ref
                println("  bass %+.0f treble %+.0f  %-14s %+.2f dB".format(bass, treble, name, d))
                // A full +12 dB on music that is already at maximum level has nowhere left to go.
                assertTrue(abs(d) < if (12f in s.graphic) 2.0 else 0.5, "$name on ($bass, $treble) changed volume by $d dB")
            }
        }
    }

    @Test fun firstMomentAfterSwitchingOnIsAlsoSteady() {
        val fs = 44100; val x = loudMusic(fs, 6, 0.0, 0.0)
        val e = EqEngine(2, fs).apply { submit(EqDesign.of(EqSettings(enabled = false), fs.toDouble())) }
        val o = x.copyOf(); val t = FloatArray(2000)
        for (b in 0 until x.size / 2000) {
            if (b == fs * 3 / 1000) e.submit(EqDesign.of(BuiltInPresets.all.first { it.first == "Rock" }.second, fs.toDouble()))
            x.copyInto(t, 0, b * 2000, (b + 1) * 2000); e.process(t, 1000); t.copyInto(o, b * 2000)
        }
        fun part(y: FloatArray) = loudness(y.copyOfRange((fs * 3.05).toInt() * 2, (fs * 4.05).toInt() * 2), 0, fs)
        assertEquals(part(x), part(o), 1.5)
    }

    @Test fun manualPreampIsObeyed() {
        val e = EqEngine(2, 48000).apply { submit(EqDesign.of(EqSettings(keepVolume = false, preampDb = -6f), 48000.0)) }
        val o = run(e, sine(1000.0, 48000, 24000, 0.5))
        assertEquals(0.5 * 10.0.pow(-6 / 20.0), o.drop(20000).maxOf { abs(it) }.toDouble(), 0.002)
    }

    @Test fun surroundVanishesInMonoAndWidensStereo() {
        val fs = 48000; val r = Random(5)
        val x = DoubleArray(fs * 2) { (r.nextDouble() - 0.5) * 0.4 }; val y = x.copyOf()
        Surround(fs, 1.0).process(y, fs)
        fun side(v: DoubleArray) = (0 until fs).sumOf { (v[it * 2] - v[it * 2 + 1]).pow(2) }
        for (i in 0 until fs) assertEquals(x[i * 2] + x[i * 2 + 1], y[i * 2] + y[i * 2 + 1], 1e-9)
        assertTrue(side(y) > side(x) * 2)
    }

    @Test fun limiterStaysCleanOnSustainedBass() {
        val fs = 48000; val e = EqEngine(1, fs).apply { submit(EqDesign.of(EqSettings(keepVolume = false, preampDb = 6f), fs.toDouble())) }
        val o = run(e, sine(50.0, fs, fs * 4, 0.95, 1)); val n = fs; val at = fs * 3
        fun level(h: Int): Double { var a = 0.0; var b = 0.0; for (i in 0 until n) { a += o[at + i] * cos(2 * PI * 50 * h * i / fs); b += o[at + i] * sin(2 * PI * 50 * h * i / fs) }; return hypot(a, b) }
        val thd = sqrt((2..10).sumOf { level(it).pow(2) }) / level(1)
        assertTrue(thd < 0.01, "distortion ${thd * 100} %")
    }

    @Test fun headphoneProfiles() {
        val f = listOf("../app/src/main/assets/headphones.bin", "app/src/main/assets/headphones.bin").map(::File).first { it.exists() }
        val all = AutoTune.read(f.inputStream())
        assertTrue(all.size > 6000)
        assertTrue(all.all { h -> h.bands.size in 1..EqSettings.MAX_BANDS && h.graphic.all { abs(it) <= 12f } && h.bands.all { it.freq in 20f..20000f && it.q >= 0.2f } })
        assertEquals("Sony WH-1000XM4", AutoTune.match("WH-1000XM4", all)?.name)
        assertEquals("Sony WH-1000XM4", AutoTune.match("LE-WH-1000XM4", all)?.name)
        assertEquals("Samsung Galaxy Buds2 Pro", AutoTune.match("Galaxy Buds2 Pro (3F1A)", all)?.name?.substringBefore(" ("))
        for ((device, model) in mapOf("Bose QC45" to "Bose QuietComfort 45", "LE-Bose QC Ultra Headphones" to "Bose QuietComfort Ultra", "MOMENTUM 4" to "Sennheiser Momentum 4 Wireless",
            "Nothing Ear (2)" to "Nothing ear (2)", "Suresh's Buds2 Pro" to "Samsung Galaxy Buds2 Pro", "Galaxy Buds+ (0A1B)" to "Samsung Galaxy Buds Plus", "Soundcore Life Q30" to "Anker Soundcore Life Q30"))
            assertTrue(AutoTune.match(device, all)?.name.orEmpty().startsWith(model), "$device gave ${AutoTune.match(device, all)?.name}")
        val buds = AutoTune.match("Galaxy Buds4 Pro (12AB)", all)!!; val preset = BuiltInPresets.all.first { it.first == "Galaxy Buds4 Pro" }.second
        assertEquals("Samsung Galaxy Buds4 Pro", buds.name); assertEquals(buds.bands, preset.bands); assertEquals(buds.graphic, preset.graphic)
        assertNotEquals("Samsung Galaxy Buds4 Pro", AutoTune.match("Galaxy Buds4", all)?.name)
        for (vague in listOf("Buds Pro", "Car Audio", "TV", "Headphones", "BMW 12345")) assertNull(AutoTune.match(vague, all), vague)
        assertNull(AutoTune.match("My car", all)); assertNull(AutoTune.match("SM-S928B", all))
        assertTrue(AutoTune.search("sony xm4", all).any { it.name == "Sony WH-1000XM4" })
        // Both sections should aim at the same broad shape.
        val h = all.first { it.name == "Sennheiser HD 650" }
        val p = EqDesign.of(AutoTune.apply(EqSettings(), h, true, false), 48000.0); val g = EqDesign.of(AutoTune.apply(EqSettings(), h, false, false), 48000.0)
        val d = EqSettings.GRAPHIC_FREQS.drop(1).dropLast(2).map { p.curveDb(it) - g.curveDb(it) }; val mean = d.average()
        assertTrue(d.all { abs(it - mean) < 2.5 }, "$d")
    }

    @Test fun changingSettingsDoesNotClick() {
        val fs = 48000; val e = EqEngine(1, fs); val x = sine(100.0, fs, fs, 0.4, 1)
        e.submit(EqDesign.of(graphicOnly(0, 0, 0, 0, 0, 0, 0, 0, 0, 0), fs.toDouble()))
        val o = FloatArray(fs); val t = FloatArray(480)
        for (b in 0 until 100) {
            if (b % 3 == 1) e.submit(EqDesign.of(graphicOnly(b % 12, -(b % 7), b % 9, 0, 0, 0, 0, 0, 0, 0), fs.toDouble()))
            x.copyInto(t, 0, b * 480, (b + 1) * 480); e.process(t, 480); t.copyInto(o, b * 480)
        }
        val step = (1 until fs).maxOf { abs(o[it] - o[it - 1]) }
        assertTrue(step < 0.02, "largest step $step") // the plain tone itself steps by 0.005
    }

    @Test fun spectrumFindsATone() {
        val a = SpectrumAnalyzer(); val x = sine(1000.0, 48000, 4096, 1.0, 1); val out = FloatArray(a.bands)
        a.compute(x, x, 48000, out)
        val b = out.indices.maxByOrNull { out[it] }!!
        assertTrue(1000.0 in 20 * 1000.0.pow((b - 0.5) / a.bands)..20 * 1000.0.pow((b + 1.5) / a.bands))
        assertEquals(0f, out[b], 1.6f)
    }

    @Test fun shortSpectrumFindsATone() {
        val a = SpectrumAnalyzer(window = 1024); val x = sine(1000.0, 48000, 1024, 0.5, 1); val out = FloatArray(a.bands)
        a.compute(x, x, 48000, out)
        val b = out.indices.maxByOrNull { out[it] }!!
        assertTrue(1000.0 in 20 * 1000.0.pow((b - 0.5) / a.bands)..20 * 1000.0.pow((b + 1.5) / a.bands))
        assertEquals(-6f, out[b], 1f)
        assertTrue(out.last() < -60)
    }

    @Test fun scopeReadsDelayedAudio() {
        val s = ScopeBuffer(10); s.write(FloatArray(3000) { it.toFloat() }, 3000, 1)
        val l = FloatArray(4); val r = FloatArray(4); s.read(l, r, 100)
        assertContentEquals(floatArrayOf(2896f, 2897f, 2898f, 2899f), l)
    }

    @Test fun icyMetadataIsRemovedAtAnyChunkSize() {
        val audio = ByteArray(1000) { (it % 251).toByte() }
        val s = java.io.ByteArrayOutputStream()
        for (i in 0 until 10) { s.write(audio, i * 100, 100); val m = i % 3; s.write(m); s.write(ByteArray(m * 16) { 99 }) }
        val wire = s.toByteArray()
        for (chunk in listOf(1, 7, 100, 101, 5000)) {
            val o = java.io.ByteArrayOutputStream(); val st = IcyStripper(100); var p = 0
            while (p < wire.size) { val n = min(chunk, wire.size - p); st.strip(wire, p, n) { b, a, c -> o.write(b, a, c) }; p += n }
            assertContentEquals(audio, o.toByteArray(), "chunk $chunk")
        }
    }

    @Test fun formats() {
        assertEquals("aac", AudioFrames.rawExtension("audio/aacp; charset=x")); assertNull(AudioFrames.rawExtension("application/ogg"))
        assertEquals("http://a/b", Playlists.firstStream("[playlist]\nFile1=http://a/b\nTitle1=x"))
        assertEquals("https://c/d", Playlists.firstStream("#EXTM3U\n#EXTINF:-1,x\nhttps://c/d\n"))
        assertEquals("AC DC live", safeFileName("AC/DC: live."))
        assertTrue(Quality.isHd("FLAC", 0) && Quality.isHd("MP3", 320) && Quality.isHd("AAC", 256))
        assertTrue(!Quality.isHd("MP3", 128) && !Quality.isHd("UNKNOWN", 0) && !Quality.isHd("AAC,H.264", 2500))
        assertTrue(Quality.lossless("OGG", 1441) && !Quality.lossless("OGG", 320) && !Quality.lossless("MP3", 1411))
        assertEquals(128, Quality.kbps(128000)); assertEquals(1411, Quality.kbps(1411)); assertEquals(0, Quality.kbps(-1))
        val o = ByteArray(6); Wav.encode24(floatArrayOf(1f, -1f), 2, o)
        assertContentEquals(byteArrayOf(-1, -1, 127, 0, 0, -128), o)
    }

    @Test fun recordingsStartOnARealFrame() {
        val f = listOf("../app/src/androidTest/assets/tone.mp3", "app/src/androidTest/assets/tone.mp3").map(::File).first { it.exists() }
        val mp3 = f.readBytes()
        // Cut the stream at every possible place in the first frames; it must always resume on a frame boundary.
        val starts = HashSet<Int>(); var p = 0
        while (p + 4 < mp3.size) { starts += p; p += 144 * 128000 / 44100 + ((mp3[p + 2].toInt() shr 1) and 1) }
        for (cut in 0 until 6000) assertTrue(cut + AudioFrames.firstSync(mp3.copyOfRange(cut, cut + 3000), "mp3") in starts, "cut at $cut")
        // ADTS: three 100-byte frames behind junk that includes a lone fake header.
        val h = byteArrayOf(-1, 0xF1.toByte(), 0x50, 0x80.toByte(), (100 shr 3).toByte(), ((100 and 7) shl 5).toByte(), 0)
        val aac = h + ByteArray(20) + (h + ByteArray(93)) + (h + ByteArray(93)) + (h + ByteArray(93))
        assertEquals(27, AudioFrames.firstSync(aac, "aac"))
        assertEquals(-1, AudioFrames.firstSync(aac, "mp3"))
    }

    @Test fun syncMergesItemByItem() {
        fun e(v: String?, t: Long) = SyncEntry(v, t)
        val a = mapOf("x" to e("old", 5), "y" to e("mine", 9), "gone" to e(null, 8)); val b = mapOf("x" to e("new", 7), "z" to e("theirs", 3), "gone" to e("back?", 6))
        val m = Sync.merge(a, b)
        assertEquals(mapOf("x" to e("new", 7), "y" to e("mine", 9), "gone" to e(null, 8), "z" to e("theirs", 3)), m)
        assertEquals(m, Sync.merge(b, a)); assertEquals(m, Sync.merge(m, a))
        assertEquals(Sync.merge(mapOf("t" to e("p", 1)), mapOf("t" to e("q", 1))), Sync.merge(mapOf("t" to e("q", 1)), mapOf("t" to e("p", 1))))
        // Changes are dated, deletions remembered, untouched items keep their date, and a slow clock can't lose a change.
        val s = Sync.stamp(mapOf("k" to e("1", 50), "same" to e("s", 2), "del" to e("d", 4), "other" to e("o", 1)), mapOf("k" to "2", "same" to "s", "new" to "n"), 10) { it != "other" }
        assertEquals(mapOf("k" to e("2", 51), "same" to e("s", 2), "del" to e(null, 10), "other" to e("o", 1), "new" to e("n", 10)), s)
        assertEquals("there", Sync.merge(Sync.joining(mapOf("c" to "here")), mapOf("c" to e("there", 100)))["c"]?.value)
    }

    @Test fun stationLogos() {
        val html = "<head><link rel='shortcut icon' href=/small.ico><LINK href=\"img/big.png?a=1&amp;b=2\" sizes=\"192x192\" rel=\"icon\"><link rel=mask-icon href=x.svg><link rel=stylesheet href=a.css></head>"
        assertEquals(listOf("https://r.sg/live/img/big.png?a=1&b=2", "https://r.sg/small.ico", "https://r.sg/apple-touch-icon.png", "https://r.sg/favicon.ico"), Logos.fromPage(html, "https://r.sg/live/index.html"))
        assertEquals(2, Logos.fromPage("", "http://r.sg").size)
        for ((n, l) in mapOf("Class 95 FM" to "95", "Gold 905" to "90.5", "Kiss92" to "92", "ONE FM 91.3" to "91.3", "98,7 FM" to "98.7", "BBC World Service" to "BBC",
            "Radio Paradise" to "PA", "The Jazz Groove Mix" to "JGM", "Radio 2000" to "20", "***" to "FM")) assertEquals(l, Logos.letters(n), n)
    }

    @Test fun systemBandsFollowTheCurve() {
        val d = EqDesign.of(graphicOnly(0, 0, 0, 0, 0, 10, 0, 0, 0, 0), 48000.0)
        val b = EqDesign.steppedBands(d, 64)
        assertEquals(20000f, b.last().first, 1f)
        assertEquals(10f, b.maxOf { it.second }, 0.5f)
    }

    /** A made-up room: speakers with faults, a slow connection, echoes, a distorting speaker and background noise. */
    private fun room(faults: EqSettings, lagS: Double, noise: Double, gain: Double, rightGain: Double = 1.0): FloatArray {
        val fs = RoomTune.FS; val x = RoomTune.signal(); val r = java.util.Random(4)
        val e = EqEngine(2, fs).apply { submit(EqDesign.of(faults.copy(keepVolume = false), fs.toDouble())) }
        val o = run(e, x); val out = FloatArray(RoomTune.recordFrames) { (noise * r.nextGaussian()).toFloat() }
        val at = ((RoomTune.LEAD_S + lagS) * fs).toInt()
        for (i in 0 until RoomTune.playFrames) for ((c, g) in listOf(0 to gain, 1 to gain * rightGain)) {
            val v = o[i * 2 + c].let { it + 0.05f * it * it } * g
            for ((d, k) in listOf(0 to 1.0, 1900 + c * 130 to 0.25, 4700 to -0.12, 9000 to 0.05)) if (at + i + d + c * 40 < out.size) out[at + i + d + c * 40] += (v * k).toFloat()
        }
        return out
    }

    @Test fun roomTuneUndoesTheRoom() {
        val faults = EqSettings(graphicOn = false, parametricOn = true, bands = listOf(
            ParamBand(FilterType.PEAK, 120f, 8f, 1.5f), ParamBand(FilterType.PEAK, 700f, -4f, 1.2f), ParamBand(FilterType.PEAK, 2800f, 5f, 1.5f)))
        for (lag in listOf(0.05, 2.2)) for (place in RoomTune.Place.entries) {
            val t0 = System.nanoTime()
            val spot = RoomTune.analyse(room(faults, lag, 0.002, 0.5)); val ms = (System.nanoTime() - t0) / 1_000_000
            assertNull(spot.problem); assertEquals(2, spot.speakers.size)
            assertEquals(RoomTune.LEAD_S + lag, spot.speakers[0].arrivalS, 0.012); assertEquals(40.0 / RoomTune.FS, spot.speakers[1].arrivalS - spot.speakers[0].arrivalS, 0.0001)
            val r = RoomTune.combine(listOf(spot), place, RoomTune.Mic.PHONE)
            fun error(a: FloatArray) = RoomTune.freqs.indices.filter { RoomTune.freqs[it] in 90.0..6000.0 }.map { (a[it] - r.target[it]).toDouble() }.let { l -> sqrt(l.sumOf { it * it } / l.size) }
            for (p in listOf(false, true)) {
                val t1 = System.nanoTime(); val s = RoomTune.apply(EqSettings(), r, p); val fit = (System.nanoTime() - t1) / 1_000_000
                println("  ${place.label} lag $lag ${if (p) "parametric ${s.bands.size}" else "10-band"}: error %.1f to %.1f dB, $ms + $fit ms".format(error(r.measured), error(RoomTune.expected(r, s))))
                assertTrue(error(r.measured) > 2.5); assertTrue(error(RoomTune.expected(r, s)) < if (p) 1.3 else 1.9)
                assertTrue(s.bands.size <= EqSettings.MAX_BANDS && RoomTune.graphic(r).all { it in -10f..6f })
            }
            // Nothing is invented where a phone's microphone can't be trusted.
            assertTrue(r.correction[0] in -0.6f..0.6f && r.correction.last() in -0.6f..0.6f, "${r.correction[0]} ${r.correction.last()}")
        }
    }

    /** Adds a dense, decaying echo that carries [ratio] times the direct sound's energy. */
    private fun echoey(x: FloatArray, seconds: Double, ratio: Double): FloatArray {
        val n = Integer.highestOneBit(x.size) * 4; val f = Fft(n); val r = java.util.Random(8); val len = (seconds * 48000).toInt()
        val ir = DoubleArray(n); for (i in 1 until len) ir[i + 200] = r.nextGaussian() * exp(-6.9 * i / len)
        val k = sqrt(ratio / ir.sumOf { it * it }); for (i in ir.indices) ir[i] *= k; ir[0] = 1.0
        val im = DoubleArray(n); val a = DoubleArray(n) { if (it < x.size) x[it].toDouble() else 0.0 }; val b = DoubleArray(n)
        f.forward(ir, im); f.forward(a, b)
        for (i in 0 until n) { val re = a[i] * ir[i] - b[i] * im[i]; b[i] = a[i] * im[i] + b[i] * ir[i]; a[i] = re }
        f.inverse(a, b); return FloatArray(x.size) { a[it].toFloat() }
    }

    private fun tell(what: String, s: RoomTune.Spot) = println("  %-22s %s ".format(what, s.problem ?: "fine") + s.heard.joinToString { "clear %.0f sharp %.0f compact %.0f spread %.0f".format(it.clarityDb, it.sharpnessDb, it.compactDb, it.spreadDb) })

    @Test fun roomTuneNoticesBadRecordings() {
        val flat = EqSettings(enabled = false)
        assertEquals(RoomTune.Problem.SILENT, RoomTune.analyse(FloatArray(RoomTune.recordFrames)).problem)
        assertEquals(RoomTune.Problem.TOO_QUIET, RoomTune.analyse(room(flat, 0.3, 0.02, 0.0)).problem)
        assertEquals(RoomTune.Problem.TOO_LOUD, RoomTune.analyse(room(flat, 0.3, 0.001, 6.0).let { a -> FloatArray(a.size) { a[it].coerceIn(-1f, 1f) } }).problem)
        // One silent speaker, as with a mono or broken channel, still leaves the other to measure.
        assertEquals(1, RoomTune.analyse(room(flat, 0.3, 0.002, 0.5, 0.0)).speakers.size)
        // Beeps or a passing voice must not be taken for speakers.
        for ((hz, every, long) in listOf(Triple(1000.0, 1.0, 0.1), Triple(440.0, 0.5, 0.25), Triple(600.0, 1.7, 0.02))) {
            val beeps = FloatArray(RoomTune.recordFrames) { i -> val t = i / 48000.0; (if (t % every < long) 0.3 * sin(2 * PI * hz * t) + 0.1 * sin(2 * PI * hz * 3.1 * t) else 0.0).toFloat() }
            val s = RoomTune.analyse(beeps); tell("beeps $hz", s); assertEquals(RoomTune.Problem.TOO_QUIET, s.problem)
            val over = room(flat, 0.3, 0.002, 0.5); for (i in over.indices) over[i] += beeps[i] * 0.3f
            val o = RoomTune.analyse(over); println("  over beeps: ${o.speakers.map { "%.0f".format(it.sharpnessDb) }}"); assertEquals(2, o.speakers.size)
        }
        for ((n, g) in listOf(0.002 to 0.5, 0.02 to 0.3, 0.05 to 0.3)) tell("noise $n", RoomTune.analyse(room(flat, 0.3, n, g)))
        val boomy = EqSettings(graphicOn = false, parametricOn = true, bands = listOf(ParamBand(FilterType.PEAK, 70f, 12f, 4f), ParamBand(FilterType.LOW_PASS, 9000f, 0f, 0.7f), ParamBand(FilterType.PEAK, 1500f, -9f, 3f)))
        for ((sec, ratio) in listOf(0.3 to 1.0, 0.6 to 4.0, 1.0 to 10.0)) { val s = RoomTune.analyse(echoey(room(boomy, 0.3, 0.004, 0.25), sec, ratio)); tell("echo $sec s x$ratio", s); assertEquals(2, s.speakers.size) }
        // Noise as loud as the test sound is still separated from it.
        assertNull(RoomTune.analyse(room(flat, 0.3, 0.05, 0.3)).problem)
    }
}
