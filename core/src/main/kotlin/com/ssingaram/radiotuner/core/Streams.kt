package com.ssingaram.radiotuner.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Removes the song-title blocks that radio servers interleave into the audio every [interval] bytes. */
class IcyStripper(private val interval: Int) {
    private var audioLeft = interval
    private var metaLeft = 0
    private var atLength = false

    fun strip(b: ByteArray, off: Int, len: Int, sink: (ByteArray, Int, Int) -> Unit) {
        if (interval <= 0) { sink(b, off, len); return }
        var p = off
        val end = off + len
        while (p < end) {
            if (atLength) {
                metaLeft = (b[p].toInt() and 0xFF) * 16
                p++; atLength = false
                if (metaLeft == 0) audioLeft = interval
            } else if (metaLeft > 0) {
                val n = minOf(metaLeft, end - p)
                metaLeft -= n; p += n
                if (metaLeft == 0) audioLeft = interval
            } else {
                val n = minOf(audioLeft, end - p)
                sink(b, p, n)
                audioLeft -= n; p += n
                if (audioLeft == 0) atLength = true
            }
        }
    }
}

object AudioFrames {
    private val L3_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
    private val L2_V1 = intArrayOf(0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384)
    private val L23_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)
    private val RATES = intArrayOf(44100, 48000, 32000)

    /** Length of the frame whose header starts at [i], or 0 when there is no valid "mp3" or "aac" header there. */
    private fun frameLength(b: ByteArray, i: Int, end: Int, ext: String): Int {
        if (i + 7 > end || b[i].toInt() and 0xFF != 0xFF) return 0
        fun u(k: Int) = b[i + k].toInt() and 0xFF
        if (ext == "aac") {
            if (u(1) and 0xF6 != 0xF0 || (u(2) shr 2) and 15 > 12) return 0
            val n = ((u(3) and 3) shl 11) or (u(4) shl 3) or (u(5) shr 5)
            return if (n > 7) n else 0
        }
        if (u(1) and 0xE0 != 0xE0) return 0
        val version = (u(1) shr 3) and 3; val layer = (u(1) shr 1) and 3; val rate = u(2) shr 4; val fs = (u(2) shr 2) and 3
        if (version == 1 || layer == 0 || layer == 3 || rate == 0 || rate == 15 || fs == 3) return 0
        val v1 = version == 3
        val kbps = (if (!v1) L23_V2 else if (layer == 1) L3_V1 else L2_V1)[rate]
        val hz = RATES[fs] / (if (v1) 1 else if (version == 2) 2 else 4)
        val samples = if (layer == 1 && !v1) 576 else 1152
        return samples / 8 * kbps * 1000 / hz + ((u(2) shr 1) and 1)
    }

    /**
     * Offset of the first real frame, or -1. Bytes that merely look like a header turn up inside
     * frames all the time, so the two frames after it must be where it says they are.
     */
    fun firstSync(b: ByteArray, ext: String): Int {
        for (i in 0 until b.size - 7) {
            val n = frameLength(b, i, b.size, ext); if (n == 0) continue
            val m = frameLength(b, i + n, b.size, ext); if (m == 0) continue
            if (frameLength(b, i + n + m, b.size, ext) > 0) return i
        }
        return -1
    }

    /** File extension for streams that can be saved exactly as broadcast, or null when they cannot. */
    fun rawExtension(contentType: String?): String? = when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
        "audio/mpeg", "audio/mp3", "audio/mpeg3", "audio/x-mpeg" -> "mp3"
        "audio/aac", "audio/aacp", "audio/x-aac", "audio/x-aacp" -> "aac"
        else -> null
    }
}

object Wav {
    const val HEADER = 44
    /** 24-bit PCM header. */
    fun header(channels: Int, fs: Int, dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((dataBytes + 36).toInt()).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(channels.toShort()).putInt(fs).putInt(fs * channels * 3)
        b.putShort((channels * 3).toShort()).putShort(24).put("data".toByteArray()).putInt(dataBytes.toInt())
        return b.array()
    }

    fun encode24(x: FloatArray, n: Int, out: ByteArray): Int {
        for (i in 0 until n) {
            val v = (x[i].toDouble() * 8388608.0).let { Math.rint(it) }.coerceIn(-8388608.0, 8388607.0).toInt()
            out[i * 3] = v.toByte(); out[i * 3 + 1] = (v shr 8).toByte(); out[i * 3 + 2] = (v shr 16).toByte()
        }
        return n * 3
    }
}

/** Judges a station by the codec and bit rate its directory entry gives. */
object Quality {
    const val HD_KBPS = 256

    /** A few entries give bits per second instead of kilobits. */
    fun kbps(listed: Int): Int = if (listed >= 8000) listed / 1000 else listed.coerceAtLeast(0)

    /** FLAC is often listed by its wrapper, Ogg; no lossy Ogg stream runs at 600 kbps. */
    fun lossless(codec: String, kbps: Int): Boolean =
        codec.contains("flac", true) || codec.contains("alac", true) || (codec.contains("ogg", true) && kbps >= 600)

    /** Lossless, or at least [HD_KBPS]. TV channels are left out: their bit rate is mostly picture. */
    fun isHd(codec: String, kbps: Int): Boolean =
        !Regex("(?i)h\\.?26\\d|hevc|avc|vp[89]|av1").containsMatchIn(codec) && (lossless(codec, kbps) || kbps >= HD_KBPS)
}

object Playlists {
    fun looksLikePlaylist(url: String, contentType: String?): Boolean {
        val path = url.substringBefore('?').lowercase()
        val t = contentType?.lowercase().orEmpty()
        return path.endsWith(".pls") || path.endsWith(".m3u") || path.endsWith(".asx") ||
            "scpls" in t || t.startsWith("audio/x-mpegurl") || t.startsWith("audio/mpegurl")
    }

    /** First stream address in a PLS, M3U or ASX file. */
    fun firstStream(text: String): String? {
        val pls = Regex("(?im)^\\s*File\\d+\\s*=\\s*(\\S+)").find(text)?.groupValues?.get(1)
        val asx = Regex("(?i)<ref\\s+href\\s*=\\s*[\"']([^\"']+)").find(text)?.groupValues?.get(1)
        return pls ?: asx ?: text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("http", true) }
    }
}

fun safeFileName(s: String): String =
    s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trimEnd('.').take(80).ifBlank { "Recording" }
