package com.ssingaram.radiotuner

import java.net.ServerSocket
import kotlin.concurrent.thread

/** A tiny Shoutcast-style server: endless MP3 at real-time speed with song titles mixed in. */
class FakeStation(private val mp3: ByteArray) {
    private val server = ServerSocket(0)
    @Volatile var title = "Test Artist - First Song"
    val url = "http://127.0.0.1:${server.localPort}/live"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        val head = StringBuilder(); val i = s.getInputStream()
                        while (!head.endsWith("\r\n\r\n")) { val c = i.read(); if (c < 0) return@runCatching; head.append(c.toChar()) }
                        val icy = head.contains("icy-metadata: 1", true)
                        val o = s.getOutputStream()
                        o.write(("HTTP/1.0 200 OK\r\nContent-Type: audio/mpeg\r\nicy-br: 128\r\nicy-name: Test\r\n" + (if (icy) "icy-metaint: 8000\r\n" else "") + "\r\n").toByteArray())
                        var p = 0; val block = ByteArray(8000); val start = System.nanoTime(); var sent = 0L
                        while (true) {
                            for (k in block.indices) { block[k] = mp3[p]; p = (p + 1) % mp3.size }
                            o.write(block)
                            if (icy) {
                                val t = "StreamTitle='$title';".toByteArray(); val n = (t.size + 15) / 16
                                o.write(n); o.write(t.copyOf(n * 16))
                            }
                            o.flush(); sent += 8000
                            val aheadMs = sent / 16 - 6000 - (System.nanoTime() - start) / 1_000_000 // 6 s burst, then live speed
                            if (aheadMs > 0) Thread.sleep(aheadMs)
                        }
                    }
                    runCatching { s.close() }
                }
            }
        }
    }

    fun close() = server.close()
}
