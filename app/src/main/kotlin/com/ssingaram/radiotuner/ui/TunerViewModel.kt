package com.ssingaram.radiotuner.ui

import android.app.Application
import android.content.ComponentName
import android.content.IntentSender
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.ssingaram.radiotuner.core.AutoTune
import com.ssingaram.radiotuner.core.Headphone
import com.ssingaram.radiotuner.core.RoomTune
import com.ssingaram.radiotuner.audio.OtherSound
import com.ssingaram.radiotuner.audio.RoomMic
import com.ssingaram.radiotuner.data.Country
import com.ssingaram.radiotuner.data.SavedEq
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.Track
import com.ssingaram.radiotuner.service.PlaybackService
import com.ssingaram.radiotuner.service.PlayerRemote
import com.ssingaram.radiotuner.service.isStation
import com.ssingaram.radiotuner.service.toItem
import com.ssingaram.radiotuner.tuner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

data class Now(
    val mediaId: String? = null, val isStation: Boolean = false, val name: String = "", val song: String = "", val artwork: String? = null,
    val playing: Boolean = false, val wantsToPlay: Boolean = false, val buffering: Boolean = false, val error: String? = null,
    val durationMs: Long = 0, val hasNext: Boolean = false, val hasPrevious: Boolean = false,
)

data class Finder(
    val text: String = "", val tag: String = "", val country: String = "", val countryName: String = "", val hd: Boolean = false,
    val loading: Boolean = true, val error: Boolean = false, val results: List<Station> = emptyList(),
)

class TunerViewModel(app: Application) : AndroidViewModel(app) {
    private val t = app.tuner
    val store = t.store
    val eq = t.eq
    val recorder = t.recorder
    val music = t.music
    val inCar = t.car.connected
    val syncer = t.syncer
    val otherSound = OtherSound(app)
    val mic = MicTuner(viewModelScope, RoomMic(app))
    fun syncNow() { viewModelScope.launch { syncer.syncNow() } }
    val tidal = PlayerRemote(app, PlayerRemote.remoteApp)

    private var controller: MediaController? = null
    private val _now = MutableStateFlow(Now())
    val now = _now.asStateFlow()
    private val _finder = MutableStateFlow(Finder(country = store.country.value.ifBlank { t.radio.homeCountry() }, hd = store.hdOnly.value))
    val finder = _finder.asStateFlow()
    private val _countries = MutableStateFlow<List<Country>>(emptyList())
    val countries = _countries.asStateFlow()
    val messages = MutableStateFlow<String?>(null)

    private val _headphones = MutableStateFlow<List<Headphone>>(emptyList())
    val headphones = _headphones.asStateFlow()
    val connected = t.headphones.connected.stateIn(viewModelScope, SharingStarted.WhileSubscribed(2000), null)
    /** The setting to go back to after an auto tune. */
    val beforeTune = MutableStateFlow<SavedEq?>(null)
    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            val c = runCatching {
                MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync().await()
            }.getOrElse { messages.value = "The player could not start"; return@launch }
            controller = c
            c.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) = publish() })
            publish()
        }
        search(0)
        refreshMusic()
        loadCountries()
        viewModelScope.launch { recorder.status.collect { s -> s.message?.let { messages.value = it; recorder.messageShown(); refreshMusic() } } }
    }

    private fun publish() {
        val c = controller ?: return
        val item = c.currentMediaItem
        val m = item?.mediaMetadata
        val st = item.isStation
        val name = (if (st) m?.station else m?.title)?.toString().orEmpty()
        val song = if (st) m?.title?.toString().orEmpty().takeIf { it != name }.orEmpty()
        else listOfNotNull(m?.artist, m?.albumTitle).joinToString("  ·  ")
        _now.value = Now(item?.mediaId, st, name, song, m?.artworkUri?.toString(), c.isPlaying, c.playWhenReady && c.playbackState != Player.STATE_ENDED,
            c.playWhenReady && c.playbackState == Player.STATE_BUFFERING, c.playerError?.let(::explain),
            c.duration.takeIf { it != C.TIME_UNSET && !st } ?: 0, c.hasNextMediaItem(), c.hasPreviousMediaItem())
    }

    private fun explain(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "No connection to this station. Check your network, then press play."
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "This station is off air or has moved its stream."
        in 2000..2999 -> "This station's stream could not be read."
        in 3000..4999 -> "This format can't be played on this phone."
        else -> "Playback stopped. Press play to try again."
    }

    val positionMs: Long get() = controller?.currentPosition ?: 0
    fun seek(ms: Long) { controller?.seekTo(ms) }

    fun togglePlay() {
        val c = controller ?: return
        if (c.playWhenReady && c.playbackState != Player.STATE_IDLE && c.playbackState != Player.STATE_ENDED) { c.pause(); return }
        if (c.mediaItemCount == 0) {
            val l = store.favourites.value.ifEmpty { store.recents.value }.ifEmpty { finder.value.results }
            if (l.isNotEmpty()) playStation(l, l.first())
            return
        }
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        c.prepare(); c.play()
    }

    fun next() { controller?.seekToNextMediaItem(); controller?.play() }
    fun previous() { controller?.seekToPreviousMediaItem(); controller?.play() }

    fun playStation(list: List<Station>, s: Station) { t.radio.remember(list); play(list.map { it.toItem() }, list.indexOfFirst { it.id == s.id }) }
    fun playTrack(list: List<Track>, x: Track) = play(list.map { it.toItem() }, list.indexOf(x))

    private fun play(items: List<MediaItem>, at: Int) {
        val c = controller ?: return
        c.setMediaItems(items, at.coerceAtLeast(0), C.TIME_UNSET)
        c.prepare(); c.play()
    }

    fun currentStation(): Station? {
        val id = now.value.mediaId?.takeIf { now.value.isStation }?.removePrefix("st:") ?: return null
        return t.radio.known(id) ?: store.favourites.value.firstOrNull { it.id == id } ?: store.recents.value.firstOrNull { it.id == id }
    }

    fun loadHeadphones() {
        if (_headphones.value.isEmpty()) viewModelScope.launch { _headphones.value = runCatching { t.headphones.all() }.getOrDefault(emptyList()) }
    }

    fun pickHeadphone(h: Headphone, device: String?) = store.tunePicks.update { it + (device.orEmpty() to h.name) }

    fun autoTune(h: Headphone, parametric: Boolean, wide: Boolean) {
        beforeTune.value = SavedEq(store.eqName.value, store.eq.value)
        store.eq.set(AutoTune.apply(store.eq.value, h, parametric, wide))
        store.eqName.set((if (wide) "Harman wide" else "Harman") + if (h === AutoTune.general) "" else ", ${h.name}")
    }

    private var resumeAfterTune = false

    fun openMicTune() {
        resumeAfterTune = now.value.playing
        controller?.pause()
        mic.open(if (inCar.value) RoomTune.Place.CAR else RoomTune.Place.ROOM)
    }

    fun closeMicTune() { mic.stop(); if (resumeAfterTune) controller?.play(); resumeAfterTune = false }

    fun useMicTune(parametric: Boolean) {
        val s = mic.tuned(store.eq.value, parametric) ?: return
        beforeTune.value = SavedEq(store.eqName.value, store.eq.value)
        store.eq.set(s)
        store.eqName.set("${mic.state.value.place.label}, by microphone")
        messages.value = "Tuned. Tap Save to keep it in Favourites."
    }

    fun undoTune() { beforeTune.value?.let { store.eq.set(it.settings); store.eqName.set(it.name) }; beforeTune.value = null }

    fun toggleRecord() = PlaybackService.toggleRecording(getApplication())

    // ---- station search ----

    fun setText(v: String) { _finder.update { it.copy(text = v, tag = if (v.isNotBlank()) "" else it.tag) }; search(350) }
    fun setTag(v: String) { _finder.update { it.copy(tag = if (it.tag == v) "" else v, text = "") }; search(0) }
    fun setCountry(c: Country?) {
        _finder.update { it.copy(country = c?.code ?: "", countryName = c?.name ?: "") }
        store.country.set(c?.code ?: ""); search(0)
    }
    fun setHd(on: Boolean) { _finder.update { it.copy(hd = on) }; store.hdOnly.set(on); search(0) }
    fun retry() { search(0); loadCountries() }

    private fun search(wait: Long) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(wait)
            val f = _finder.value
            _finder.update { it.copy(loading = true, error = false) }
            try {
                val r = if (f.hd) t.radio.searchHd(f.text, f.tag, f.country) else t.radio.search(f.text, f.tag, f.country)
                _finder.update { it.copy(loading = false, results = r) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _finder.update { it.copy(loading = false, error = true, results = emptyList()) }
            }
        }
    }

    private fun loadCountries() {
        if (_countries.value.isNotEmpty()) return
        viewModelScope.launch {
            runCatching { t.radio.countries() }.onSuccess { l ->
                _countries.value = l
                _finder.update { f -> f.copy(countryName = l.firstOrNull { it.code == f.country }?.name ?: f.countryName) }
            }
        }
    }

    fun addByAddress(name: String, address: String, done: (String?) -> Unit) = viewModelScope.launch {
        try {
            val s = t.radio.fromAddress(name, address)
            store.toggleFavourite(s)
            done(null)
            playStation(listOf(s), s)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { done(e.message ?: "That address did not answer") }
    }

    fun refreshMusic() { viewModelScope.launch { music.refresh() } }
    fun delete(x: Track, approve: (IntentSender) -> Unit) = viewModelScope.launch {
        music.delete(x).onSuccess { if (it != null) approve(it) else messages.value = "Recording deleted" }
            .onFailure { messages.value = "Android did not allow this file to be deleted" }
    }

    override fun onCleared() { controller?.release() }
}
