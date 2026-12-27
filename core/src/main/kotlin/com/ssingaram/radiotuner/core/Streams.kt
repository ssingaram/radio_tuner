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
    /** Offset of the first MPEG or ADTS frame header, or -1. */
    fun firstSync(b: ByteArray, off: Int, len: Int): Int {
        for (i in off until off + len - 2) {
            if (b[i].toInt() and 0xFF != 0xFF) continue
            val h = b[i + 1].toInt() and 0xFF
            if (h and 0xF6 == 0xF0) return i // ADTS AAC
            val rate = b[i + 2].toInt() and 0xFF
            if (h and 0xE0 == 0xE0 && h and 0x18 != 0x08 && h and 0x06 != 0 &&
                rate and 0xF0 != 0xF0 && rate and 0x0C != 0x0C) return i // MPEG audio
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
