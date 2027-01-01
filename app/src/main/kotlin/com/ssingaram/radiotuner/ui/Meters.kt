package com.ssingaram.radiotuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ssingaram.radiotuner.audio.EqHub
import com.ssingaram.radiotuner.audio.OtherSound
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.SpectrumAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** Live readings of the audio being heard, refreshed about 30 times a second while visible. */
class Readings {
    val analyzer = SpectrumAnalyzer()
    val bars = FloatArray(analyzer.bands) { FLOOR }
    private val fresh = FloatArray(analyzer.bands)
    private val l = FloatArray(analyzer.size)
    private val r = FloatArray(analyzer.size)
    private val shortAnalyzer = SpectrumAnalyzer(window = OtherSound.WINDOW)
    private val wave = FloatArray(OtherSound.WINDOW)
    private val eqDb = FloatArray(analyzer.bands)
    private var eqOf: EqSettings? = null
    val level = FloatArray(2) { FLOOR }
    val hold = FloatArray(2) { FLOOR }
    var tick by mutableIntStateOf(0)

    /** Android hands over other apps' sound before its equalizer, so the equalizer's effect is added here. */
    private fun readOther(o: OtherSound, eq: EqSettings): Boolean {
        if (!o.read(wave)) return false
        if (eq != eqOf) {
            val d = EqDesign.of(eq, 48000.0)
            for (i in eqDb.indices) eqDb[i] = d.curveDb(20.0 * 1000.0.pow((i + 0.5) / eqDb.size)).toFloat()
            eqOf = eq
        }
        shortAnalyzer.compute(wave, wave, o.sampleRate, fresh)
        val lift = o.liftDb
        for (i in fresh.indices) fresh[i] += lift + eqDb[i]
        return true
    }

    fun step(hub: EqHub, playing: Boolean, other: OtherSound? = null, eq: EqSettings? = null): Boolean {
        val fs = hub.scope.sampleRate
        if (playing) {
            hub.scope.read(l, r, hub.aheadUs * fs / 1_000_000)
            analyzer.compute(l, r, fs, fresh)
        } else if (other == null || eq == null || !readOther(other, eq)) fresh.fill(FLOOR)
        var moving = false
        for (i in bars.indices) {
            val v = fresh[i].coerceIn(FLOOR, 0f)
            val n = if (v > bars[i]) bars[i] + (v - bars[i]) * 0.7f else max(v, bars[i] - 1.6f)
            if (abs(n - bars[i]) > 0.01f) moving = true
            bars[i] = n
        }
        for (c in 0..1) {
            var p = 0f
            if (playing) { val a = if (c == 0) l else r; for (i in a.size - fs / 30 until a.size) if (i >= 0) p = max(p, abs(a[i])) }
            val db = if (p > 0) max(FLOOR, 20 * log10(p)) else FLOOR
            val n = if (db > level[c]) db else max(db, level[c] - 1.4f)
            if (abs(n - level[c]) > 0.01f) moving = true
            level[c] = n
            hold[c] = if (n >= hold[c]) n else max(n, hold[c] - 0.35f)
        }
        return moving
    }

    companion object { const val FLOOR = -72f }
}

@Composable
fun rememberReadings(hub: EqHub, playing: Boolean, other: OtherSound? = null, eq: EqSettings? = null): Readings {
    val r = remember { Readings() }
    val setting by rememberUpdatedState(eq)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(playing, owner, other) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                while (isActive) {
                    val moving = withContext(Dispatchers.Default) { r.step(hub, playing, other, setting) }
                    r.tick++
                    if (!playing && !moving && other == null) break
                    delay(if (moving || playing) 33 else 120)
                }
            } finally { other?.close() }
        }
    }
    return r
}

fun xOf(hz: Double, w: Float) = (log10(hz / 20.0) / 3.0 * w).toFloat()
fun hzOf(x: Float, w: Float) = 20.0 * 1000.0.pow((x / w).toDouble().coerceIn(0.0, 1.0))

val axisStyle = TextStyle(fontFamily = Barlow, fontSize = 12.sp, color = Deck.muted)

/** Frequency grid with labels along the bottom edge. */
fun DrawScope.frequencyGrid(m: TextMeasurer, plotH: Float) {
    for ((hz, name) in listOf(50 to "50", 100 to "100", 200 to "200", 500 to "500", 1000 to "1k", 2000 to "2k", 5000 to "5k", 10000 to "10k")) {
        val x = xOf(hz.toDouble(), size.width)
        drawLine(Deck.line.copy(alpha = 0.45f), Offset(x, 0f), Offset(x, plotH), 1f)
        val t = m.measure(name, axisStyle)
        drawText(t, topLeft = Offset(x - t.size.width / 2, plotH + 3.dp.toPx()))
    }
}

fun DrawScope.spectrumBars(r: Readings, plotH: Float, alpha: Float) {
    r.tick
    val n = r.bars.size
    val step = size.width / n
    val gap = 1.5.dp.toPx()
    for (i in 0 until n) {
        val h = (r.bars[i] - Readings.FLOOR) / -Readings.FLOOR * plotH
        if (h > 0.5f) drawRect(Deck.trace.copy(alpha = alpha), Offset(i * step + gap / 2, plotH - h), Size(step - gap, h))
    }
}

/** EQ curve scaled so that ±[range] dB fills the plot. */
fun DrawScope.eqCurve(curve: FloatArray, range: Float, plotH: Float, on: Boolean) {
    if (curve.isEmpty()) return
    val p = Path()
    curve.forEachIndexed { i, db ->
        val x = size.width * i / (curve.size - 1)
        val y = (plotH / 2 - db / range * plotH / 2).coerceIn(0f, plotH)
        if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    drawPath(p, if (on) Deck.lamp else Deck.muted, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
}

@Composable
fun LevelMeters(r: Readings, modifier: Modifier = Modifier) {
    val m = rememberTextMeasurer()
    Canvas(modifier.fillMaxWidth().height(44.dp).clearAndSetSemantics { }) {
        r.tick
        val left = 18.dp.toPx(); val w = size.width - left; val bar = 8.dp.toPx(); val seg = 5.dp.toPx()
        fun x(db: Float) = left + ((db + 60f) / 60f).coerceIn(0f, 1f) * w
        for (c in 0..1) {
            val y = c * (bar + 5.dp.toPx())
            val t = m.measure(if (c == 0) "L" else "R", axisStyle)
            drawText(t, topLeft = Offset(0f, y + bar / 2 - t.size.height / 2))
            var p = left
            while (p < size.width) {
                val db = (p - left) / w * 60f - 60f
                val col = when { db > -3f -> Deck.record; db > -12f -> Deck.lamp; else -> Deck.trace }
                drawRect(if (db < r.level[c]) col else Deck.line.copy(alpha = 0.4f), Offset(p, y), Size(seg - 1.5.dp.toPx(), bar))
                p += seg
            }
            if (r.hold[c] > -60f) drawRect(Deck.text, Offset(x(r.hold[c]) - 1.dp.toPx(), y), Size(2.dp.toPx(), bar))
        }
        val y = 2 * bar + 8.dp.toPx()
        for (db in listOf(-48, -36, -24, -12, -6)) {
            val t = m.measure("$db", axisStyle)
            drawText(t, topLeft = Offset(x(db.toFloat()) - t.size.width / 2, y))
        }
    }
}
