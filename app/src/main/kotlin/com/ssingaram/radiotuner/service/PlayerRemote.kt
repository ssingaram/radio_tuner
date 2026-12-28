package com.ssingaram.radiotuner.service

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent

/**
 * Opens another music app and works it with the same media buttons a headset sends, which Android
 * delivers to whichever app played last. Showing that app's song title would need notification
 * access; Play Protect in Singapore blocks sideloaded apps that ask for it, so this never does.
 */
class PlayerRemote(private val context: Context, private val target: String) {
    private val audio = context.getSystemService(AudioManager::class.java)

    val installed get() = context.packageManager.getLaunchIntentForPackage(target) != null
    /** True while any app, this one included, is playing music. */
    val somethingPlaying get() = audio.isMusicActive

    fun play() = press(KeyEvent.KEYCODE_MEDIA_PLAY)
    fun pause() = press(KeyEvent.KEYCODE_MEDIA_PAUSE)
    fun next() = press(KeyEvent.KEYCODE_MEDIA_NEXT)
    fun previous() = press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    private fun press(key: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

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
