package com.ssingaram.radiotuner.core

enum class FilterType(val label: String, val usesGain: Boolean) {
    PEAK("Peak", true),
    LOW_SHELF("Low shelf", true),
    HIGH_SHELF("High shelf", true),
    HIGH_PASS("High pass", false),
    LOW_PASS("Low pass", false),
    NOTCH("Notch", false),
}

data class ParamBand(
    val type: FilterType = FilterType.PEAK,
    val freq: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = 1f,
    val enabled: Boolean = true,
)

/** Everything the equalizer needs. The graphic and parametric sections run in series. */
data class EqSettings(
    val enabled: Boolean = true,
    val graphicOn: Boolean = true,
    val graphic: List<Float> = FLAT_GRAPHIC,
    val parametricOn: Boolean = false,
    val bands: List<ParamBand> = DEFAULT_BANDS,
    /** Match the loudness of the untouched sound, so only the tone changes. */
    val keepVolume: Boolean = true,
    /** Used only when [keepVolume] is off. */
    val preampDb: Float = 0f,
    /** 0 = off, 1 = widest. */
    val surround: Float = 0f,
) {
    companion object {
        const val MAX_GAIN = 12f
        const val MAX_BANDS = 12
        const val MIN_FREQ = 20f
        const val MAX_FREQ = 20000f
        const val MIN_Q = 0.2f
        const val MAX_Q = 12f

        /** ISO octave centres. */
        val GRAPHIC_FREQS = listOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
        val FLAT_GRAPHIC: List<Float> = List(10) { 0f }
        val DEFAULT_BANDS = listOf(
            ParamBand(FilterType.LOW_SHELF, 80f, 0f, 0.7f),
            ParamBand(FilterType.PEAK, 250f, 0f, 1f),
            ParamBand(FilterType.PEAK, 1000f, 0f, 1f),
            ParamBand(FilterType.PEAK, 3500f, 0f, 1f),
            ParamBand(FilterType.HIGH_SHELF, 10000f, 0f, 0.7f),
        )
    }
}

object BuiltInPresets {
    private fun g(vararg v: Double) = EqSettings(graphic = v.map { it.toFloat() })
    /**
     * A gentle starting point for the BYD Sealion 7's Dynaudio system, set by judgement and not measured:
     * a little more punch and clarity over road noise, on a system reviewers already call neutral.
     */
    const val CAR = "BYD Sealion 7"

    /** The same correction auto tune uses; see tools/pack_headphones.py for where it comes from. */
    private val buds4Pro = EqSettings(graphicOn = false, parametricOn = true, bands = listOf(
        ParamBand(FilterType.LOW_SHELF, 26f, -1.7f, 0.9f), ParamBand(FilterType.PEAK, 323f, -1f, 0.89f), ParamBand(FilterType.PEAK, 706f, 0.9f, 2.36f),
        ParamBand(FilterType.PEAK, 2095f, 1.2f, 2.16f), ParamBand(FilterType.PEAK, 3239f, -0.1f, 4f), ParamBand(FilterType.PEAK, 6161f, -1.6f, 1.66f),
        ParamBand(FilterType.HIGH_SHELF, 9543f, -3.9f, 0.9f),
    ), graphic = listOf(-0.5f, 0.3f, -0.2f, -0.7f, -0.3f, 0.1f, 1f, -0.2f, -1.5f, -4.1f))

    val all: List<Pair<String, EqSettings>> = listOf(
        "Flat" to g(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
        "Galaxy Buds4 Pro" to buds4Pro,
        CAR to g(2.0, 3.0, 1.5, -1.0, 0.0, 0.0, 0.5, 1.0, 1.0, 0.5),
        "Bass lift" to g(5.0, 4.5, 3.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
        "Clear speech" to g(-6.0, -4.0, -2.0, -1.0, 0.0, 2.0, 3.5, 3.0, 1.0, 0.0),
        "Warm" to g(2.0, 2.5, 2.5, 1.5, 0.5, 0.0, -0.5, -1.0, -2.0, -2.5),
        "Rock" to g(4.0, 3.0, 1.5, -0.5, -1.0, 0.0, 1.5, 2.5, 3.0, 3.0),
        "Pop" to g(-0.5, 1.0, 2.0, 2.0, 1.0, 0.0, 0.5, 1.0, 1.5, 1.5),
        "Jazz" to g(2.0, 1.5, 1.0, 1.0, -0.5, -0.5, 0.0, 1.0, 2.0, 2.5),
        "Classical" to g(1.5, 1.0, 0.5, 0.0, 0.0, 0.0, -0.5, 0.5, 1.5, 2.0),
        "Late night" to g(-5.0, -3.0, -1.0, 0.5, 1.5, 1.5, 1.0, 0.0, -1.5, -3.0),
        "Low-bitrate rescue" to g(1.5, 2.0, 1.0, 0.0, 0.0, 0.5, 0.5, -1.0, -2.5, -4.0),
    )
}
