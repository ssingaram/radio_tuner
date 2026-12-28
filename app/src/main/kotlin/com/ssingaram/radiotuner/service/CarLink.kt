package com.ssingaram.radiotuner.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Knows whether the phone is showing on a car screen through Android Auto. This is the public contract
 * behind androidx.car.app's CarConnection, read directly because it is all this app needs of that library.
 */
class CarLink(private val context: Context, private val scope: CoroutineScope) {
    private val state = MutableStateFlow(false)
    val connected = state.asStateFlow()
    private var asking: Job? = null

    init {
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = refresh()
        }, IntentFilter("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"), ContextCompat.RECEIVER_EXPORTED)
        refresh()
    }

    /** The broadcast only says that something changed; the answer always comes from Android Auto itself. */
    fun refresh() {
        asking?.cancel()
        asking = scope.launch { state.value = withContext(Dispatchers.IO) { ask() } }
    }

    private fun ask(): Boolean = runCatching {
        context.contentResolver.query(Uri.parse("content://androidx.car.app.connection"), arrayOf(COLUMN), null, null, null)?.use { c ->
            val k = c.getColumnIndex(COLUMN)
            k >= 0 && c.moveToNext() && c.getInt(k) != 0
        }
    }.getOrNull() ?: false

    private companion object { const val COLUMN = "CarConnectionState" }
}
