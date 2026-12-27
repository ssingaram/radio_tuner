@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ssingaram.radiotuner.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ssingaram.radiotuner.R
import com.ssingaram.radiotuner.audio.EqAudioSink
import com.ssingaram.radiotuner.audio.NowFormat
import com.ssingaram.radiotuner.audio.RecordingDataSource
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.Track
import com.ssingaram.radiotuner.tuner
import com.ssingaram.radiotuner.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/** Plays stations and files, and serves the browse tree that Android Auto shows. */
class PlaybackService : MediaLibraryService() {
    companion object {
        val format = MutableStateFlow<NowFormat?>(null)
        private const val FAV = "fav"
        private const val RECENT = "recent"
        private const val POPULAR = "popular"
        private const val MUSIC = "music"
        private const val RECORDINGS = "recordings"
        private val CMD_FAV = SessionCommand("tuner.favourite", Bundle.EMPTY)
        private val CMD_REC = SessionCommand("tuner.record", Bundle.EMPTY)
        private const val MAX_RETRIES = 8
        @Volatile private var live: ExoPlayer? = null

        /** Starts or stops recording the playing station. Call on the main thread. */
        fun toggleRecording(context: Context) {
            val app = context.tuner
            val p = live
            val kbps = p?.currentMediaItem?.stationId?.let { app.radio.known(it) ?: app.store.favourites.value.firstOrNull { s -> s.id == it } }?.bitrate ?: 0
            if (app.recorder.status.value.active) { app.recorder.stop(p?.totalBufferedDuration ?: 0, kbps); return }
            val item = p?.currentMediaItem ?: return
            if (!item.isStation || !p.isPlaying) return
            app.recorder.start(item.mediaMetadata.station?.toString() ?: "Radio", item.localConfiguration?.uri.toString(),
                app.store.recordFormat.value, p.totalBufferedDuration, kbps)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private var pausedAt = 0L
    private var retries = 0
    private var retryJob: Job? = null
    private val searches = object : LinkedHashMap<String, List<MediaItem>>() {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<MediaItem>>?) = size > 8
    }

    override fun onCreate() {
        super.onCreate()
        val app = tuner
        val http = DefaultHttpDataSource.Factory().setUserAgent(app.radio.agent).setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000).setReadTimeoutMs(12_000)
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
                EqAudioSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build(), app.eq, app.recorder)
        }
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, RecordingDataSource.Factory(http, app.recorder))))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        live = player
        player.addListener(PlayerEvents())
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, f: Format, reuse: DecoderReuseEvaluation?) {
                val rate = listOf(f.averageBitrate, f.bitrate, f.peakBitrate).firstOrNull { it > 0 } ?: 0
                format.value = NowFormat(codecName(f), rate / 1000, f.sampleRate.coerceAtLeast(0), f.channelCount.coerceAtLeast(0))
            }
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaLibrarySession.Builder(this, player, Library()).setSessionActivity(open).build()
        scope.launch {
            combine(app.store.favourites.flow, app.recorder.status) { _, _ -> }.collect { updateButtons() }
        }
        scope.launch {
            app.store.favourites.flow.collect { session.notifyChildrenChanged(FAV, it.size, null) }
        }
    }

    private fun codecName(f: Format): String = when (f.sampleMimeType) {
        "audio/mpeg", "audio/mpeg-L2" -> "MP3"
        "audio/mp4a-latm" -> when { f.codecs?.contains("40.5") == true -> "AAC+"; f.codecs?.contains("40.29") == true -> "AAC+ v2"; else -> "AAC" }
        "audio/flac" -> "FLAC"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/raw" -> "PCM"
        else -> f.sampleMimeType?.substringAfter('/')?.uppercase() ?: ""
    }

    private fun updateButtons() {
        val item = player.currentMediaItem
        val id = item.stationId
        session.setMediaButtonPreferences(if (id == null) ImmutableList.of() else {
            val fav = tuner.store.isFavourite(id)
            val rec = tuner.recorder.status.value.active
            ImmutableList.of(
                CommandButton.Builder(if (fav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                    .setDisplayName(if (fav) "Remove from favourites" else "Add to favourites").setSessionCommand(CMD_FAV).build(),
                CommandButton.Builder(CommandButton.ICON_UNDEFINED).setCustomIconResId(if (rec) R.drawable.ic_stop_record else R.drawable.ic_record)
                    .setDisplayName(if (rec) "Stop recording" else "Record").setSessionCommand(CMD_REC).build(),
            )
        })
    }

    private inner class PlayerEvents : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Editing the song title replaces the item in place; that is not a change of station.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && mediaItem?.mediaId == lastId) return
            lastId = mediaItem?.mediaId
            retries = 0; retryJob?.cancel()
            tuner.recorder.stop()
            format.value = null
            tuner.eq.onStation(mediaItem.stationId)
            updateButtons()
            mediaItem?.let { tuner.store.lastPlayed.set(it.mediaId) }
            val id = mediaItem.stationId ?: return
            scope.launch {
                val s = station(id) ?: return@launch
                tuner.store.addRecent(s)
                tuner.radio.countPlay(id)
            }
        }
        private var lastId: String? = null

        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) {
                val info = metadata.get(i) as? IcyInfo ?: continue
                val item = player.currentMediaItem ?: return
                if (!item.isStation) return
                val name = item.mediaMetadata.station?.toString() ?: return
                val song = info.title?.trim()?.trim('-', ' ').orEmpty().ifBlank { name }
                if (item.mediaMetadata.title?.toString() == song) continue
                player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon()
                    .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(song).setArtist(name).build()).build())
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!player.currentMediaItem.isStation) return
            if (!playWhenReady) {
                pausedAt = SystemClock.elapsedRealtime()
                retryJob?.cancel()
                if (tuner.recorder.status.value.active) toggleRecording(this@PlaybackService)
            } else {
                val stale = pausedAt > 0 && SystemClock.elapsedRealtime() - pausedAt > 5000
                pausedAt = 0
                if (stale) rejoin() // Return to live, not to old sound.
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) retries = 0
            if (state == Player.STATE_ENDED && player.currentMediaItem.isStation && player.playWhenReady) retryLater()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player.currentMediaItem.isStation && player.playWhenReady && error.errorCode in 2000..2999) retryLater()
            else tuner.recorder.stop()
        }
    }

    private fun rejoin() { player.stop(); player.seekToDefaultPosition(); player.prepare() }

    /** Stations drop out; try again with growing gaps before giving up. */
    private fun retryLater() {
        if (retries >= MAX_RETRIES) { tuner.recorder.stop(); return }
        val wait = (500L shl retries).coerceAtMost(15_000)
        retries++
        retryJob?.cancel()
        retryJob = scope.launch { delay(wait); if (player.playWhenReady) rejoin() }
    }

    private suspend fun station(id: String): Station? =
        tuner.store.favourites.value.firstOrNull { it.id == id } ?: tuner.radio.known(id)
            ?: tuner.store.recents.value.firstOrNull { it.id == id } ?: tuner.radio.byId(id)

    private suspend fun tracks(): List<Track> {
        if (tuner.music.tracks.value.isEmpty()) tuner.music.refresh()
        return tuner.music.tracks.value
    }

    private suspend fun resolve(item: MediaItem): MediaItem? {
        item.stationId?.let { return station(it)?.toItem() }
        return tracks().firstOrNull { it.mediaId == item.mediaId }?.toItem()
    }

    private suspend fun children(parent: String): List<MediaItem>? = when (parent) {
        "root" -> listOf(folder(FAV, "Favourites", MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS), folder(RECENT, "Recent", MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS),
            folder(POPULAR, "Popular", MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS), folder(MUSIC, "Music"), folder(RECORDINGS, "Recordings"))
        FAV -> tuner.store.favourites.value.map { it.toItem() }
        RECENT -> tuner.store.recents.value.map { it.toItem() }
        POPULAR -> runCatching { tuner.radio.search("", "", tuner.store.country.value.ifBlank { tuner.radio.homeCountry() }, 50) }
            .getOrDefault(emptyList()).map { it.toItem() }
        MUSIC -> tracks().filter { !it.isRecording }.map { it.toItem() }
        RECORDINGS -> tracks().filter { it.isRecording }.map { it.toItem() }
        else -> null
    }

    private suspend fun find(q: String): List<MediaItem> {
        val fav = tuner.store.favourites.value.filter { it.name.contains(q, true) }
        val net = runCatching { tuner.radio.search(q, "", "", 30) }.getOrDefault(emptyList())
        val home = tuner.store.country.value.ifBlank { tuner.radio.homeCountry() }
        val local = runCatching { tuner.radio.search(q, "", home, 10) }.getOrDefault(emptyList())
        val music = tracks().filter { it.title.contains(q, true) || it.artist.contains(q, true) }.take(30)
        return (fav + local + net).distinctBy { it.id }.map { it.toItem() } + music.map { it.toItem() }
    }

    private inner class Library : MediaLibrarySession.Callback {
        override fun onConnectAsync(session: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.ConnectionResult> {
            val base = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).build()
            val own = base.availableSessionCommands.buildUpon().add(CMD_FAV).add(CMD_REC).build()
            return Futures.immediateFuture(MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).setAvailableSessionCommands(own).build())
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_FAV.customAction -> player.currentMediaItem.stationId?.let { id -> scope.launch { station(id)?.let(tuner.store::toggleFavourite) } }
                CMD_REC.customAction -> toggleRecording(this@PlaybackService)
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder("root", "Radio Tuner"), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            resolve(MediaItem.Builder().setMediaId(mediaId).build())?.let { LibraryResult.ofItem(it, null) }
                ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        private fun page(l: List<MediaItem>, page: Int, size: Int) =
            ImmutableList.copyOf(l.drop((page.toLong() * size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(size))

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            children(parentId)?.let { LibraryResult.ofItemList(page(it, page, pageSize), params) } ?: LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            scope.launch {
                val r = find(query); searches[query] = r
                session.notifySearchResultChanged(browser, query, r.size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            LibraryResult.ofItemList(page(searches[query] ?: find(query), page, pageSize), params)
        }

        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> = scope.future {
            mediaItems.mapNotNull { resolve(it) }
        }

        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val one = mediaItems.singleOrNull()
            val spoken = one?.requestMetadata?.searchQuery
            // Voice: "play <station>". An empty request means "just play something".
            if (one != null && one.mediaId.isEmpty() && spoken != null) {
                val l = if (spoken.isBlank()) children(FAV)!!.ifEmpty { children(POPULAR)!! } else find(spoken)
                return@future MediaSession.MediaItemsWithStartPosition(l, 0, C.TIME_UNSET)
            }
            // A single pick from the car still gets working next and previous buttons.
            if (one != null && controller.packageName != packageName) {
                val favs = tuner.store.favourites.value
                val list = if (one.isStation) favs.map { it.toItem() } else tracks().map { it.toItem() }
                val at = list.indexOfFirst { it.mediaId == one.mediaId }
                if (at >= 0) return@future MediaSession.MediaItemsWithStartPosition(list, at, startPositionMs)
            }
            val wanted = mediaItems.getOrNull(startIndex)?.mediaId
            val l = mediaItems.mapNotNull { resolve(it) }
            MediaSession.MediaItemsWithStartPosition(l, if (startIndex == C.INDEX_UNSET) startIndex else l.indexOfFirst { it.mediaId == wanted }.coerceAtLeast(0), startPositionMs)
        }

        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, isForPlayback: Boolean): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val last = tuner.store.lastPlayed.value
            val item = resolve(MediaItem.Builder().setMediaId(last).build()) ?: throw UnsupportedOperationException("Nothing played yet")
            MediaSession.MediaItemsWithStartPosition(listOf(item), 0, C.TIME_UNSET)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        tuner.recorder.stop()
        live = null
        format.value = null
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }
}
