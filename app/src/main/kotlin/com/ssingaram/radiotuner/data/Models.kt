package com.ssingaram.radiotuner.data

import android.net.Uri
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.FilterType
import com.ssingaram.radiotuner.core.ParamBand
import org.json.JSONArray
import org.json.JSONObject

data class Station(
    val id: String,
    val name: String,
    val url: String,
    val country: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val tags: String = "",
    val icon: String = "",
    val hls: Boolean = false,
    val homepage: String = "",
) {
    val mediaId get() = "st:$id"
    val logo: String get() = LogoStore.uri(id).toString()
    val details: String get() = describe(true)

    fun describe(withCountry: Boolean): String =
        listOfNotNull(
            country.takeIf { withCountry && it.isNotBlank() },
            listOfNotNull(codec.takeIf { it.isNotBlank() && it != "UNKNOWN" }, bitrate.takeIf { it > 0 }?.let { "$it kbps" })
                .joinToString(" ").ifBlank { null },
            tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(2).joinToString(", ").ifBlank { null },
        ).joinToString("  ·  ")

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("country", country)
        .put("codec", codec).put("bitrate", bitrate).put("tags", tags).put("icon", icon).put("hls", hls).put("homepage", homepage)

    companion object {
        fun fromJson(o: JSONObject) = Station(
            o.getString("id"), o.getString("name"), o.getString("url"), o.optString("country"), o.optString("codec"),
            o.optInt("bitrate"), o.optString("tags"), o.optString("icon"), o.optBoolean("hls"), o.optString("homepage"),
        )
    }
}

data class Track(
    val id: Long, val uri: Uri, val title: String, val artist: String, val album: String,
    val durationMs: Long, val artwork: Uri?, val isRecording: Boolean, val fileName: String,
) {
    val mediaId get() = "tr:$id"
}

/** A saved equalizer setting. */
data class SavedEq(val name: String, val settings: EqSettings)

fun EqSettings.toJson(): JSONObject = JSONObject()
    .put("enabled", enabled).put("graphicOn", graphicOn).put("graphic", JSONArray(graphic.map { it.toDouble() }))
    .put("parametricOn", parametricOn).put("keepVolume", keepVolume).put("surround", surround.toDouble()).put("preamp", preampDb.toDouble())
    .put("bands", JSONArray(bands.map {
        JSONObject().put("type", it.type.name).put("freq", it.freq.toDouble()).put("gain", it.gainDb.toDouble())
            .put("q", it.q.toDouble()).put("on", it.enabled)
    }))

fun eqFromJson(o: JSONObject): EqSettings {
    val g = o.getJSONArray("graphic")
    val b = o.getJSONArray("bands")
    return EqSettings(
        enabled = o.optBoolean("enabled", true),
        graphicOn = o.optBoolean("graphicOn", true),
        graphic = List(10) { g.optDouble(it, 0.0).toFloat() },
        parametricOn = o.optBoolean("parametricOn"),
        bands = List(b.length()) { i ->
            val x = b.getJSONObject(i)
            ParamBand(FilterType.valueOf(x.getString("type")), x.getDouble("freq").toFloat(), x.getDouble("gain").toFloat(),
                x.getDouble("q").toFloat(), x.optBoolean("on", true))
        },
        keepVolume = o.optBoolean("keepVolume", o.optBoolean("autoPreamp", true)), // earlier name
        surround = o.optDouble("surround", 0.0).toFloat(),
        preampDb = o.optDouble("preamp", 0.0).toFloat(),
    )
}
