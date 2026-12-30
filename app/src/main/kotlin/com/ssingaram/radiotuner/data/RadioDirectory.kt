package com.ssingaram.radiotuner.data

import android.content.Context
import android.telephony.TelephonyManager
import com.ssingaram.radiotuner.BuildConfig
import com.ssingaram.radiotuner.core.Playlists
import com.ssingaram.radiotuner.core.Quality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class Country(val name: String, val code: String, val count: Int)

/** Station search through the community-run Radio Browser directory. */
class RadioDirectory(private val context: Context) {
    private val known = ConcurrentHashMap<String, Station>()
    @Volatile private var servers: List<String> = emptyList()
    val agent = "RadioTuner/${BuildConfig.VERSION_NAME}"

    fun known(id: String): Station? = known[id]
    fun remember(l: List<Station>) = l.forEach { known[it.id] = it }

    fun homeCountry(): String {
        val t = context.getSystemService(TelephonyManager::class.java)
        return listOf(t?.networkCountryIso, t?.simCountryIso, Locale.getDefault().country)
            .firstOrNull { !it.isNullOrBlank() }?.uppercase(Locale.ROOT) ?: "SG"
    }

    private fun serverList(): List<String> {
        if (servers.isNotEmpty()) return servers
        val found = runCatching {
            InetAddress.getAllByName("all.api.radio-browser.info").map { it.canonicalHostName }
                .filter { it.endsWith("radio-browser.info") }.distinct().shuffled()
        }.getOrDefault(emptyList())
        servers = (found + listOf("de1.api.radio-browser.info", "de2.api.radio-browser.info", "fi1.api.radio-browser.info", "all.api.radio-browser.info")).distinct()
        return servers
    }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 6000; readTimeout = 12000
        setRequestProperty("User-Agent", agent)
    }

    private fun get(path: String): String {
        var last: Exception = IOException("No directory server answered")
        for (s in serverList()) try {
            val c = open("https://$s/json/$path")
            try {
                if (c.responseCode != 200) throw IOException("Directory answered ${c.responseCode}")
                val text = c.inputStream.bufferedReader().readText()
                servers = listOf(s) + servers.filter { it != s }
                return text
            } finally { c.disconnect() }
        } catch (e: Exception) { last = e }
        throw last
    }

    private fun parse(text: String): List<Station> {
        val a = JSONArray(text)
        val l = List(a.length()) { a.getJSONObject(it) }.mapNotNull { o ->
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }
            val name = o.optString("name").trim()
            if (!url.startsWith("http") || name.isEmpty()) null
            else Station(o.getString("stationuuid"), name, url, o.optString("country"), o.optString("codec"), Quality.kbps(o.optInt("bitrate")),
                o.optString("tags"), o.optString("favicon"), o.optInt("hls") == 1, o.optString("homepage").trim())
        }.distinctBy { it.url }
        remember(l)
        return l
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun query(name: String, tag: String, country: String, limit: Int, extra: String = "") = parse(get(
        "stations/search?order=clickcount&reverse=true&hidebroken=true&limit=$limit" +
            (if (name.isNotBlank()) "&name=${enc(name)}" else "") +
            (if (tag.isNotBlank()) "&tag=${enc(tag)}" else "") +
            (if (country.isNotBlank()) "&countrycode=${enc(country)}" else "") + extra))

    /** Matches station names first, then stations tagged with the words. Blank text lists the most played. */
    suspend fun search(text: String, tag: String, country: String, limit: Int = 100): List<Station> = withContext(Dispatchers.IO) {
        val q = text.trim()
        if (q.isEmpty() || tag.isNotEmpty()) return@withContext query(q, tag, country, limit)
        coroutineScope {
            val byName = async { query(q, "", country, limit) }
            val byTag = async { runCatching { query("", q.lowercase(), country, 40) }.getOrDefault(emptyList()) }
            (byName.await() + byTag.await()).distinctBy { it.url }
        }
    }

    /** The same search, keeping only HD stations: lossless ones first, then the most played. */
    suspend fun searchHd(text: String, tag: String, country: String, limit: Int = 100): List<Station> = withContext(Dispatchers.IO) {
        val q = text.trim()
        coroutineScope {
            val asks = listOf("&codec=FLAC", "&bitrateMin=${Quality.HD_KBPS}").flatMap { hd ->
                listOfNotNull(
                    async { query(q, tag, country, limit, hd) },
                    if (q.isEmpty() || tag.isNotEmpty()) null else async { runCatching { query("", q.lowercase(), country, 40, hd) }.getOrDefault(emptyList()) },
                )
            }
            asks.flatMap { it.await() }.filter { Quality.isHd(it.codec, it.bitrate) }.distinctBy { it.url }.sortedByDescending { Quality.lossless(it.codec, it.bitrate) }
        }
    }

    suspend fun countries(): List<Country> = withContext(Dispatchers.IO) {
        val a = JSONArray(get("countries"))
        List(a.length()) { a.getJSONObject(it) }
            .map { Country(it.optString("name"), it.optString("iso_3166_1"), it.optInt("stationcount")) }
            .filter { it.name.isNotBlank() && it.code.length == 2 }.distinctBy { it.code }.sortedBy { it.name }
    }

    suspend fun byId(id: String): Station? = known[id] ?: withContext(Dispatchers.IO) {
        runCatching { parse(get("stations/byuuid/${enc(id)}")).firstOrNull() }.getOrNull()
    }

    /** Tells the directory a station was played, which is how it ranks popularity. */
    suspend fun countPlay(id: String) = withContext(Dispatchers.IO) {
        if (!id.startsWith("own-")) runCatching { get("url/${enc(id)}") }
        Unit
    }

    /** Builds a station from an address the user typed, following PLS/M3U/ASX files to the real stream. */
    suspend fun fromAddress(name: String, address: String): Station = withContext(Dispatchers.IO) {
        var url = address.trim().let { if (it.contains("://")) it else "http://$it" }
        if (!url.startsWith("http", true)) throw IOException("The address must start with http or https")
        var codec = ""; var rate = 0; var home = ""
        var hls = url.substringBefore('?').endsWith(".m3u8", true)
        if (!hls) for (hop in 0 until 3) {
            val c = open(url)
            try {
                if (c.responseCode !in 200..299) throw IOException("The station answered ${c.responseCode}")
                val type = c.contentType
                if (Playlists.looksLikePlaylist(url, type)) {
                    val buf = CharArray(65536); val sb = StringBuilder(); val r = c.inputStream.reader()
                    while (sb.length < 65536) { val n = r.read(buf); if (n < 0) break; sb.append(buf, 0, n) }
                    if ("#EXT-X-" in sb) { hls = true; break }
                    url = Playlists.firstStream(sb.toString()) ?: throw IOException("No stream found in that playlist")
                } else {
                    if (type?.contains("mpegurl", true) == true) hls = true
                    else if (type?.startsWith("text/") == true) throw IOException("That is a web page, not an audio stream")
                    codec = when { type == null -> ""; "mpeg" in type -> "MP3"; "aac" in type -> "AAC"; "ogg" in type -> "OGG"; else -> "" }
                    home = c.getHeaderField("icy-url")?.trim().orEmpty().let { if (it.isNotEmpty() && "://" !in it) "http://$it" else it }
                    rate = c.getHeaderField("icy-br")?.substringBefore(',')?.trim()?.toIntOrNull() ?: 0
                    break
                }
            } finally { c.disconnect() }
        }
        Station("own-" + UUID.randomUUID(), name.trim().ifBlank { URL(url).host }, url, codec = codec, bitrate = rate, hls = hls, homepage = home)
            .also { remember(listOf(it)) }
    }
}
