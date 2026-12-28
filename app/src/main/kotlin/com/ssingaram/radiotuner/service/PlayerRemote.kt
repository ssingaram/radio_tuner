package com.ssingaram.radiotuner.service

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Empty on purpose. Android lets an app see and control another app's player only if it has
 * notification access; this class is what that switch is attached to. No notification is ever read.
 */
class PlayerAccessService : NotificationListenerService()

data class RemoteNow(val title: String, val artist: String, val art: Bitmap?, val playing: Boolean)

/** Shows and controls what another music app is playing, through Android's own media controls. */
class PlayerRemote(private val context: Context, private val target: String) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val access = ComponentName(context, PlayerAccessService::class.java)
    private var controller: MediaController? = null
    private var listening = false
    private val state = MutableStateFlow<RemoteNow?>(null)
    val now = state.asStateFlow()

    val installed get() = context.packageManager.getLaunchIntentForPackage(target) != null
    val allowed get() = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(s: PlaybackState?) = publish()
        override fun onSessionDestroyed() = use(null)
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { l -> use(l?.firstOrNull { it.packageName == target }) }

    /** Call when the screen appears, and again when returning from Android's settings. Main thread only. */
    fun start() {
        if (listening || !allowed) return
        try {
            manager.addOnActiveSessionsChangedListener(sessions, access, Handler(Looper.getMainLooper()))
            listening = true
            use(manager.getActiveSessions(access).firstOrNull { it.packageName == target })
        } catch (e: SecurityException) { listening = false } // Access was withdrawn a moment ago.
    }

    fun stop() {
        if (listening) manager.removeOnActiveSessionsChangedListener(sessions)
        listening = false
        use(null)
    }

    private fun use(c: MediaController?) {
        if (c?.sessionToken == controller?.sessionToken && c != null) return
        controller?.unregisterCallback(callback)
        controller = c
        c?.registerCallback(callback, Handler(Looper.getMainLooper()))
        publish()
    }

    private fun publish() {
        val c = controller
        val m = c?.metadata
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        state.value = if (c == null || title.isNullOrBlank()) null else RemoteNow(
            title, m?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART),
            c.playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING },
        )
    }

    fun toggle() { controller?.transportControls?.let { if (now.value?.playing == true) it.pause() else it.play() } }
    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }

    fun open(from: Context): Boolean = context.packageManager.getLaunchIntentForPackage(target)?.let { launch(from, it) } ?: false

    /** Opens [link] inside the other app, or just the app when it does not take the link. */
    fun openLink(from: Context, link: Uri): Boolean = launch(from, Intent(Intent.ACTION_VIEW, link).setPackage(target)) || open(from)

    private fun launch(from: Context, i: Intent) = try { from.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: ActivityNotFoundException) { false } catch (e: SecurityException) { false }

    companion object {
        const val TIDAL = "com.aspiro.tidal"
        /** Replaced only by tests, where TIDAL can't be installed. */
        var remoteApp = TIDAL
        fun tidalSearch(q: String): Uri = Uri.Builder().scheme("https").authority("tidal.com").appendPath("search").appendQueryParameter("q", q.trim()).build()
    }
}
