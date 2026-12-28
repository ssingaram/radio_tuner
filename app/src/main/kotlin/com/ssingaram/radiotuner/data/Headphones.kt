package com.ssingaram.radiotuner.data

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.ssingaram.radiotuner.core.AutoTune
import com.ssingaram.radiotuner.core.Headphone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The bundled headphone corrections, and the name of whatever is connected now. */
class Headphones(private val context: Context) {
    private var cache: List<Headphone>? = null
    private val lock = Mutex()

    suspend fun all(): List<Headphone> = lock.withLock {
        cache ?: withContext(Dispatchers.IO) { AutoTune.read(context.assets.open("headphones.bin")) }.also { cache = it }
    }

    /** Name of the connected Bluetooth or USB output; null when sound comes from the phone or a plain wire. */
    val connected: Flow<String?> = callbackFlow {
        val am = context.getSystemService(AudioManager::class.java)
        fun send() {
            trySend(am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type in NAMED }?.productName?.toString()?.trim()?.ifBlank { null })
        }
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = send()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = send()
        }
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
        send()
        awaitClose { am.unregisterAudioDeviceCallback(cb) }
    }.distinctUntilChanged()

    private companion object {
        // 26 and 27 are BLE headset and BLE speaker, named only from Android 12 on.
        val NAMED = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26, 27, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
    }
}
