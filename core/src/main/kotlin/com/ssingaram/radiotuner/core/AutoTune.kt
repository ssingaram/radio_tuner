package com.ssingaram.radiotuner.core

import java.io.DataInputStream
import java.io.InputStream

/** Ready-made correction for one headphone model. */
class Headphone(val name: String, val kind: Kind, val bands: List<ParamBand>, val graphic: List<Float>) {
    enum class Kind(val target: String) {
        STYLE("Harman-style curve"), OVER_EAR("Harman over-ear 2018"), IN_EAR("Harman in-ear 2019")
    }
}

object AutoTune {
    /** Reads the file written by tools/pack_headphones.py. */
    fun read(input: InputStream): List<Headphone> = DataInputStream(input.buffered(65536)).use { d ->
        val types = listOf(FilterType.PEAK, FilterType.LOW_SHELF, FilterType.HIGH_SHELF)
        List(d.readInt()) {
            val name = String(ByteArray(d.readUnsignedShort()).also { d.readFully(it) })
            val kind = Headphone.Kind.entries[d.readUnsignedByte()]
            val bands = List(d.readUnsignedByte()) {
                ParamBand(types[d.readUnsignedByte()], d.readUnsignedShort().toFloat(),
                    (d.readShort() / 100f).coerceIn(-EqSettings.MAX_GAIN, EqSettings.MAX_GAIN), d.readUnsignedShort() / 100f)
            }
            Headphone(name, kind, bands, List(10) { d.readByte() / 10f })
        }
    }

    /**
     * For speakers, cars and headphones that are not listed: the balance Harman's listeners preferred
     * (fuller bass, slightly softer treble) at a moderate strength, without correcting the device itself.
     */
    val general = Headphone("Speaker or car", Headphone.Kind.STYLE, listOf(
        ParamBand(FilterType.LOW_SHELF, 105f, 4.5f, 0.7f), ParamBand(FilterType.PEAK, 250f, -1f, 0.9f), ParamBand(FilterType.HIGH_SHELF, 5000f, -1.5f, 0.7f),
    ), listOf(4.4f, 3.8f, 1.6f, -0.6f, -0.6f, -0.2f, -0.3f, -0.6f, -1.2f, -1.5f))

    const val WIDE = 0.5f

    fun apply(s: EqSettings, h: Headphone, parametric: Boolean, wide: Boolean): EqSettings = s.copy(
        enabled = true, keepVolume = true,
        // One section does the whole job; leaving the other on would add up two curves.
        graphicOn = !parametric, parametricOn = parametric,
        graphic = if (parametric) s.graphic else h.graphic,
        bands = if (parametric) h.bands.take(EqSettings.MAX_BANDS) else s.bands,
        surround = if (wide) WIDE else 0f,
    )

    private fun key(s: String) = s.lowercase().replace("+", "plus").filter { it.isLetterOrDigit() }

    /** Drops words that makers add or leave out freely, and spells out Bose's "QC". */
    private fun plain(s: String) = s.lowercase().replace(Regex("\\bqc\\s?(?=\\d|\\b)"), "quietcomfort ")
        .replace(Regex("\\b(wireless|headphones?|bluetooth|tws)\\b"), " ").trim()

    /** Finds the model a Bluetooth or USB name refers to, such as "WH-1000XM4" or "Suresh's Buds2 Pro (3F1A)". */
    fun match(deviceName: String, all: List<Headphone>): Headphone? {
        val name = deviceName.replace(Regex("\\s*\\((?=[0-9A-Fa-f]*[0-9])[0-9A-Fa-f]{4}\\)\\s*$"), "").replace(Regex("^LE[-_]"), "")
            .replace(Regex("^.+?['\u2019]s\\s+"), "").trim()
        for (tidy in listOf<(String) -> String>({ it }, ::plain)) {
            val k = key(tidy(name))
            if (k.length < 5) continue
            all.filter { key(tidy(it.name)) == k }.minByOrNull { it.name.length }?.let { return it }
            // The device usually leaves out the maker: accept it when it is the whole end of exactly one model.
            val ends = all.filter { h ->
                listOf(h.name, h.name.substringBefore(" (")).any { full ->
                    val words = tidy(full).split(' ').filter { it.isNotEmpty() }
                    words.indices.any { w -> key(words.drop(w).joinToString("")) == k }
                }
            }
            if (ends.map { key(tidy(it.name.substringBefore(" ("))) }.distinct().size == 1) return ends.minByOrNull { it.name.length }
        }
        return null
    }

    fun search(q: String, all: List<Headphone>): List<Headphone> {
        val words = q.lowercase().split(' ', '-').map(::key).filter { it.isNotEmpty() }
        if (words.isEmpty()) return all
        return all.filter { h -> val n = key(h.name); words.all { it in n } }
            .sortedBy { '(' in it.name } // plain models before "(ANC on)" and other variants
    }
}
