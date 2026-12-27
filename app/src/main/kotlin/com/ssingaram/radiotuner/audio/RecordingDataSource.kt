@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ssingaram.radiotuner.audio

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.ssingaram.radiotuner.core.IcyStripper

/** Lets the recorder see a station's bytes as they arrive, without the interleaved song titles. */
class RecordingDataSource(private val inner: DataSource, private val recorder: Recorder) : DataSource {
    class Factory(private val inner: DataSource.Factory, private val recorder: Recorder) : DataSource.Factory {
        override fun createDataSource(): DataSource = RecordingDataSource(inner.createDataSource(), recorder)
    }

    private var station: String? = null
    private var strip: IcyStripper? = null

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val n = inner.open(dataSpec)
        val h = inner.responseHeaders
        fun header(k: String) = h.entries.firstOrNull { it.key.equals(k, true) }?.value?.firstOrNull()
        val key = dataSpec.uri.toString()
        station = key
        strip = IcyStripper(header("icy-metaint")?.trim()?.toIntOrNull() ?: 0)
        recorder.onStreamOpened(key, header("Content-Type"), header("icy-br")?.substringBefore(',')?.trim()?.toIntOrNull() ?: 0)
        return n
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = inner.read(buffer, offset, length)
        val s = station
        if (n > 0 && s != null) strip?.strip(buffer, offset, n) { b, o, l -> recorder.onStreamBytes(s, b, o, l) }
        return n
    }

    override fun getUri(): Uri? = inner.uri
    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders
    override fun close() { station = null; inner.close() }
}
