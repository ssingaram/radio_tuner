package com.ssingaram.radiotuner.core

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
        val s = EqSettings(graphicOn = false, parametricOn = true, autoPreamp = false,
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

    @Test fun autoPreampPreventsBoostOverload() {
        val d = EqDesign.of(graphicOnly(12, 9, 0, 0, 0, 0, 0, 4, 8, 12), 48000.0)
        var f = 20.0
        while (f < 20000) { assertTrue(d.curveDb(f) + d.preampDb < 0.1); f *= 1.03 }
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
        assertEquals(3, AudioFrames.firstSync(byteArrayOf(1, 2, 3, -1, 0xFB.toByte(), 0x90.toByte(), 0, 0), 0, 8))
        assertEquals("aac", AudioFrames.rawExtension("audio/aacp; charset=x")); assertNull(AudioFrames.rawExtension("application/ogg"))
        assertEquals("http://a/b", Playlists.firstStream("[playlist]\nFile1=http://a/b\nTitle1=x"))
        assertEquals("https://c/d", Playlists.firstStream("#EXTM3U\n#EXTINF:-1,x\nhttps://c/d\n"))
        assertEquals("AC DC live", safeFileName("AC/DC: live."))
        val o = ByteArray(6); Wav.encode24(floatArrayOf(1f, -1f), 2, o)
        assertContentEquals(byteArrayOf(-1, -1, 127, 0, 0, -128), o)
    }

    @Test fun systemBandsFollowTheCurve() {
        val d = EqDesign.of(graphicOnly(0, 0, 0, 0, 0, 10, 0, 0, 0, 0), 48000.0)
        val b = EqDesign.steppedBands(d, 64)
        assertEquals(20000f, b.last().first, 1f)
        assertEquals(10f, b.maxOf { it.second }, 0.5f)
    }
}
