package com.ssingaram.radiotuner.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.res.ResourcesCompat
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.svg.SvgDecoder
import coil3.toBitmap
import com.ssingaram.radiotuner.R
import com.ssingaram.radiotuner.core.Logos
import com.ssingaram.radiotuner.tuner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Gives every station a logo: the one in the directory, else the one on the station's website, else
 * one drawn from its name. Each is stored as a square picture so screens, the notification and
 * Android Auto all show the same thing, also when offline.
 */
class LogoStore(private val context: Context) {
    companion object {
        const val SIZE = 256
        private const val RETRY_MS = 3L * 24 * 3600 * 1000
        fun uri(stationId: String): Uri = Uri.Builder().scheme("content").authority("com.ssingaram.radiotuner.logos").appendPath(stationId).build()
        private val TILES = intArrayOf(0xFF7A4E2A.toInt(), 0xFF2F5B8F.toInt(), 0xFF2E6B45.toInt(), 0xFF8E3B34.toInt(), 0xFF5A4685.toInt(), 0xFF1F6B70.toInt(), 0xFF7A6320.toInt())
    }

    private val dir = File(context.filesDir, "logos").apply { mkdirs() }
    private val loader by lazy { ImageLoader.Builder(context).components { add(SvgDecoder.Factory()) }.build() }
    private val network = Semaphore(6)
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** The finished picture for a station. Drawn ones are looked up again after a few days. */
    suspend fun file(s: Station): File = withContext(Dispatchers.IO) {
        val name = s.id.filter { it.isLetterOrDigit() || it == '-' }
        val real = File(dir, "$name.png"); val drawn = File(dir, "$name.drawn.png")
        fun ready() = when { real.exists() -> real; drawn.exists() && System.currentTimeMillis() - drawn.lastModified() < RETRY_MS -> drawn; else -> null }
        ready() ?: locks.getOrPut(name) { Mutex() }.withLock {
            ready() ?: run {
                val found = network.withPermit { withTimeoutOrNull(12_000) { find(s) } }
                if (found != null) { save(real, tile(found)); drawn.delete(); real } else { save(drawn, draw(s.name)); drawn }
            }
        }
    }

    private suspend fun find(s: Station): Bitmap? {
        var small = s.icon.takeIf { it.startsWith("http") }?.let { load(it) }
        if (small != null && small.width >= 64) return small
        for (u in pageIcons(s.homepage)) {
            val b = load(u) ?: continue
            if (b.width >= 64) return b
            if (small == null || b.width > small.width) small = b
        }
        return small?.takeIf { it.width >= 32 }
    }

    private suspend fun load(url: String): Bitmap? = try {
        withTimeoutOrNull(6000) {
            (loader.execute(ImageRequest.Builder(context).data(url).size(SIZE).allowHardware(false).build()) as? SuccessResult)?.image?.toBitmap()
        }?.takeIf { it.width >= 16 && it.height >= 16 && !blank(it) }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    private fun pageIcons(home: String): List<String> {
        if (!home.startsWith("http")) return emptyList()
        val c = runCatching { URL(home).openConnection() as HttpURLConnection }.getOrNull() ?: return emptyList()
        return try {
            c.connectTimeout = 4000; c.readTimeout = 4000
            c.setRequestProperty("User-Agent", context.tuner.radio.agent)
            val html = if (c.responseCode in 200..299 && c.contentType.orEmpty().contains("html", true)) c.inputStream.use { i ->
                val b = ByteArray(200_000); var n = 0
                while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }
                String(b, 0, n)
            } else ""
            Logos.fromPage(html, c.url.toString())
        } catch (e: Exception) { emptyList() } finally { c.disconnect() }
    }

    /** A picture of one flat colour or nothing at all is no logo. */
    private fun blank(b: Bitmap): Boolean {
        val seen = HashSet<Int>()
        for (y in 0 until 12) for (x in 0 until 12) seen += b.getPixel(x * (b.width - 1) / 11, y * (b.height - 1) / 11).let { if (Color.alpha(it) < 16) 0 else it }
        return seen.size < 2
    }

    /** Fits a logo into a square, on whichever background keeps a see-through logo visible. */
    private fun tile(b: Bitmap): Bitmap {
        var clear = 0; var light = 0.0; var solid = 0
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = b.getPixel(x * (b.width - 1) / 23, y * (b.height - 1) / 23)
            if (Color.alpha(p) < 128) clear++ else { solid++; light += Color.luminance(p) }
        }
        val seeThrough = clear > 12
        val dark = solid > 0 && light / solid < 0.35
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(if (seeThrough) (if (dark) 0xFFF1EFE8.toInt() else 0xFF22282D.toInt()) else b.getPixel(0, 0) or 0xFF000000.toInt())
        val room = if (seeThrough) SIZE * 0.84f else SIZE.toFloat()
        val k = min(room / b.width, room / b.height)
        val w = b.width * k; val h = b.height * k
        c.drawBitmap(b, null, RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    private fun draw(name: String): Bitmap {
        val text = Logos.letters(name)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(TILES[(name.hashCode() and 0x7FFFFFFF) % TILES.size])
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF1EFE8.toInt(); typeface = ResourcesCompat.getFont(context, R.font.barlow_bold); textAlign = Paint.Align.CENTER; textSize = 150f }
        val r = Rect(); p.getTextBounds(text, 0, text.length, r)
        p.textSize = 150f * min(1f, SIZE * 0.8f / max(1, r.width())); p.getTextBounds(text, 0, text.length, r)
        c.drawText(text, SIZE / 2f, SIZE / 2f - r.exactCenterY(), p)
        return out
    }

    private fun save(f: File, b: Bitmap) {
        val t = File(dir, f.name + ".tmp")
        t.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        t.renameTo(f)
    }
}

/** Hands station logos to the notification and to Android Auto, which can only read content addresses. Pictures only. */
class LogoProvider : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = context?.applicationContext ?: throw FileNotFoundException()
        val id = uri.lastPathSegment ?: throw FileNotFoundException()
        if (mode != "r") throw FileNotFoundException("Read only")
        val f = runBlocking {
            val s = app.tuner.findStation(id) ?: throw FileNotFoundException(id)
            app.tuner.logos.file(s)
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "image/png"
    override fun query(u: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
