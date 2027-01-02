package com.ssingaram.radiotuner.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.ssingaram.radiotuner.R
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.tuner
import com.ssingaram.radiotuner.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Applies the current EQ to other apps through Android's own DynamicsProcessing effect, fed with
 * the combined graphic + parametric curve as 64 narrow bands.
 */
class SystemEqService : LifecycleService() {
    companion object {
        private const val BANDS = 64
        private const val NOTE = 42
        /** Plain-language state for the EQ screen; blank when off. */
        val status = MutableStateFlow("")
        /** True while a test sound plays that must reach the speakers unchanged. */
        val hold = MutableStateFlow(false)
        /** Playback sessions other apps have announced. */
        val sessions = MutableStateFlow<Set<Int>>(emptySet())

        fun sync(context: Context) {
            val on = context.tuner.store.systemEq.value != SystemEqMode.OFF
            val i = Intent(context, SystemEqService::class.java)
            if (on) ContextCompat.startForegroundService(context, i) else context.stopService(i)
        }
    }

    private val effects = HashMap<Int, DynamicsProcessing>()
    private val apps = HashMap<Int, String>()

    private val announcements = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)
            val pkg = i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME).orEmpty()
            if (id == 0 || pkg == packageName) return
            if (i.action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION) {
                apps[id] = pkg
                if (tuner.store.systemEq.value == SystemEqMode.PER_APP) attach(id)
            } else { apps.remove(id); effects.remove(id)?.release() }
            sessions.value = apps.keys.toSet()
            report()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("eq", "Equalizer for other apps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "eq").setSmallIcon(R.drawable.ic_eq).setContentTitle("Equalizer is on for other apps")
            .setContentText("Tap to adjust").setContentIntent(open).setOngoing(true).build()
        ServiceCompat.startForeground(this, NOTE, n,
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        ContextCompat.registerReceiver(this, announcements, IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }, ContextCompat.RECEIVER_EXPORTED)
        lifecycleScope.launch {
            combine(tuner.store.systemEq.flow, hold) { m, h -> m to h }.collectLatest { (m, h) ->
                releaseAll()
                if (!h) when (m) {
                    SystemEqMode.OFF -> stopSelf()
                    SystemEqMode.ALL_SOUND -> attach(0)
                    SystemEqMode.PER_APP -> apps.keys.toList().forEach(::attach)
                }
                report()
            }
        }
        lifecycleScope.launch {
            combine(tuner.store.eq.flow, tuner.store.systemEq.flow) { _, _ -> }.collect { effects.values.toList().forEach(::apply) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    private var failed = false

    private fun attach(id: Int) {
        if (effects.containsKey(id)) return
        try {
            val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, BANDS, false, 0, false, 0, true).build()
            val dp = DynamicsProcessing(0, id, cfg)
            apply(dp)
            dp.enabled = true
            effects[id] = dp
            failed = false
        } catch (e: RuntimeException) { failed = true }
    }

    private fun apply(dp: DynamicsProcessing) {
        val s = tuner.store.eq.value
        val d = EqDesign.of(s, 48000.0)
        runCatching {
            dp.setInputGainAllChannelsTo(d.preampDb.toFloat())
            val eq = DynamicsProcessing.Eq(true, true, BANDS)
            EqDesign.steppedBands(d, BANDS).forEachIndexed { i, (hz, db) -> eq.setBand(i, DynamicsProcessing.EqBand(true, hz, db)) }
            dp.setPreEqAllChannelsTo(eq)
            dp.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
        }
    }

    private fun report() {
        status.value = when (tuner.store.systemEq.value) {
            SystemEqMode.OFF -> ""
            SystemEqMode.ALL_SOUND -> if (failed) "This phone refused. Try “Per app”." else "On for everything this phone plays"
            SystemEqMode.PER_APP -> if (failed) "This phone refused the equalizer for that app" else when (effects.size) {
                0 -> "Waiting. Start playback in another app."
                else -> "On for " + effects.keys.mapNotNull { apps[it] }.distinct().joinToString { label(it) }
            }
        }
    }

    private fun label(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun releaseAll() { effects.values.forEach { runCatching { it.release() } }; effects.clear(); failed = false }

    override fun onDestroy() {
        unregisterReceiver(announcements)
        sessions.value = emptySet()
        releaseAll()
        status.value = ""
        super.onDestroy()
    }
}
