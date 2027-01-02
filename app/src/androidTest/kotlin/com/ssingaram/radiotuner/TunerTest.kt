package com.ssingaram.radiotuner

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.ssingaram.radiotuner.core.EqDesign
import com.ssingaram.radiotuner.core.EqSettings
import com.ssingaram.radiotuner.core.KMeter
import com.ssingaram.radiotuner.core.SpectrumAnalyzer
import com.ssingaram.radiotuner.data.RecordFormat
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.SystemEqMode
import com.ssingaram.radiotuner.service.PlaybackService
import com.ssingaram.radiotuner.service.PlayerRemote
import com.ssingaram.radiotuner.service.SystemEqService
import com.ssingaram.radiotuner.service.toItem
import com.ssingaram.radiotuner.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** End-to-end checks on a real Android system: real decoder, real output, real files. */
@RunWith(AndroidJUnit4::class)
class TunerTest {
    @get:Rule val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val app: Context = ins.targetContext
    private val device = UiDevice.getInstance(ins)
    private lateinit var radio: FakeStation
    private lateinit var browser: MediaBrowser
    private lateinit var station: Station

    private fun <T> main(f: () -> T): T { var r: Result<T>? = null; ins.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }

    private fun until(what: String, ms: Long = 20_000, f: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!main(f)) { assertTrue("Timed out: $what; " + main { "state ${browser.playbackState} play ${browser.playWhenReady} pos ${browser.currentPosition} items ${browser.mediaItemCount} err ${browser.playerError?.errorCodeName} ${browser.playerError?.cause} title ${browser.mediaMetadata.title} eq ${app.tuner.store.eqName.value}" }, SystemClock.elapsedRealtime() < end); Thread.sleep(100) }
    }

    private fun openApp() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        if (device.wait(Until.hasObject(By.text("Radio Tuner")), 20_000) == true) return
        // Something is on top, such as an Android dialog: keep a picture, clear it and try once more.
        shot("0-covered"); device.pressBack(); device.pressHome()
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        assertTrue("app opens", device.wait(Until.hasObject(By.text("Radio Tuner")), 20_000) == true)
    }

    @Before fun setUp() {
        radio = FakeStation(ins.context.assets.open("tone.mp3").readBytes())
        station = Station("own-test", "Test FM", radio.url, "Singapore", "MP3", 128)
        main {
            app.tuner.radio.remember(listOf(station))
            app.tuner.store.eq.set(EqSettings()); app.tuner.store.eqName.set("Flat"); app.tuner.store.eqAside.set(null)
            app.tuner.store.carAside.set(null); app.tuner.store.carEqOn.set(true); app.tuner.eq.setCarEq("BYD Sealion 7")
            app.tuner.store.favourites.set(emptyList()); app.tuner.store.stationEq.set(emptyMap()); app.tuner.store.savedEqs.set(emptyList()); app.tuner.store.tunePicks.set(emptyMap()); app.tuner.store.tuneWide.set(false)
        }
        openApp() // Android 15 gives sound only to apps that are open or already playing.
        val f = main { MediaBrowser.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java))).buildAsync() }
        browser = f.get(20, TimeUnit.SECONDS)
    }

    @After fun tearDown() { if (::browser.isInitialized) main { browser.stop(); browser.clearMediaItems(); browser.release() }; radio.close() }

    private fun play() {
        main { browser.setMediaItem(station.toItem()); browser.prepare(); browser.play() }
        until("station plays") { browser.isPlaying && browser.currentPosition > 1500 }
    }

    /** Level in dB of the loudest band around [hz] in what is being heard. */
    private fun heard(hz: Double): Float {
        val a = SpectrumAnalyzer(); val l = FloatArray(a.size); val r = FloatArray(a.size); val o = FloatArray(a.bands)
        val s = app.tuner.eq.scope
        s.read(l, r, app.tuner.eq.aheadUs * s.sampleRate / 1_000_000); a.compute(l, r, s.sampleRate, o)
        val b = (Math.log10(hz / 20) / 3 * a.bands).toInt()
        return maxOf(o[b - 1], o[b], o[b + 1])
    }

    @Test fun stationPlaysWithTitlesAndEqChangesTheSound() {
        play()
        until("song title") { browser.mediaMetadata.title.toString() == radio.title }
        assertEquals("Test FM", main { browser.mediaMetadata.station.toString() })
        radio.title = "Test Artist - Second Song"
        until("next song title", 40_000) { browser.mediaMetadata.title.toString() == radio.title }
        assertTrue("still playing after title change", main { browser.isPlaying })
        val before = heard(1000.0)
        assertTrue("1 kHz tone is heard, $before dB", before > -30)
        main { app.tuner.eq.edit { it.copy(keepVolume = false, graphic = List(10) { i -> if (i == 5) -12f else 0f }) } }
        Thread.sleep(3500)
        assertEquals("12 dB cut at 1 kHz", before - 12f, heard(1000.0), 0.7f)
        assertEquals("MP3", PlaybackService.format.value?.codec)
    }

    /** Loudness of the last few seconds actually sent to the speaker. */
    private fun loudness(): Double {
        val s = app.tuner.eq.scope; val n = 60000; val l = FloatArray(n); val r = FloatArray(n); s.read(l, r, 0)
        return 10 * Math.log10(KMeter(2, s.sampleRate).measure(n) { i -> (if (i % 2 == 0) l[i / 2] else r[i / 2]).toDouble() })
    }

    @Test fun volumeHoldsWhenTheEqChanges() {
        play(); Thread.sleep(1500)
        val flat = loudness()
        for (name in listOf("Rock", "Clear speech", "Bass lift")) {
            main { app.tuner.eq.load(name) }
            Thread.sleep(5000)
            assertEquals("$name loudness", flat, loudness(), 1.0)
        }
        main { app.tuner.eq.edit { it.copy(enabled = false) } }
        Thread.sleep(2500)
        assertEquals("switched off", flat, loudness(), 0.5)
    }

    /** Taps Auto tune like a person would, then checks the sound itself follows the headphone's curve. */
    @Test fun autoTuneChangesWhatIsHeard() {
        play(); Thread.sleep(2500)
        fun tilt() = List(8) { Thread.sleep(150); heard(1000.0) - heard(110.0) }.average()
        val before = tilt(); val loud = loudness()
        main { app.tuner.store.tunePicks.set(mapOf("" to "Sony WH-1000XM4")); app.tuner.store.tuneWide.set(false) }
        tap("Equalizer")
        assertNotNull(device.wait(Until.findObject(By.text("Sony WH-1000XM4")), 10_000))
        for (parametric in listOf(false, true)) {
            if (parametric) tap("Parametric")
            tap(if (parametric) "Tune the parametric" else "Tune the 10-band")
            Thread.sleep(5000)
            val s = app.tuner.store.eq.value
            assertEquals(parametric, s.parametricOn); assertEquals(!parametric, s.graphicOn)
            val d = EqDesign.of(s, 44100.0)
            assertEquals("tone balance, parametric $parametric", d.curveDb(1000.0) - d.curveDb(110.0), tilt() - before, 1.0)
            assertEquals("volume, parametric $parametric", loud, loudness(), 1.0)
        }
        tap("Undo"); until("undo returns to the tuned 10-band") { app.tuner.store.eq.value.graphicOn && !app.tuner.store.eq.value.parametricOn }
    }

    @Test fun surroundStaysOnWhileOtherAppsAreEqualized() {
        play(); Thread.sleep(1500)
        fun side(): Double {
            val s = app.tuner.eq.scope; val l = FloatArray(60000); val r = FloatArray(60000); s.read(l, r, 0)
            return l.indices.sumOf { ((l[it] - r[it]) / 2.0).let { v -> v * v } } / l.indices.sumOf { ((l[it] + r[it]) / 2.0).let { v -> v * v } }
        }
        val narrow = side()
        main { app.tuner.store.eq.set(EqSettings(surround = 1f)); app.tuner.store.systemEq.set(SystemEqMode.ALL_SOUND) }
        Thread.sleep(3000)
        val wide = side()
        main { app.tuner.store.systemEq.set(SystemEqMode.OFF) }
        assertTrue("side energy went from $narrow to $wide", wide > narrow * 1.5)
    }

    private fun record(f: RecordFormat, ms: Long): com.ssingaram.radiotuner.data.Track {
        main { app.tuner.store.recordFormat.set(f); PlaybackService.toggleRecording(app) }
        until("recording starts") { app.tuner.recorder.status.value.active }
        Thread.sleep(ms)
        main { PlaybackService.toggleRecording(app) }
        until("recording ends") { !app.tuner.recorder.status.value.active }
        runBlocking { app.tuner.music.refresh() }
        return app.tuner.music.tracks.value.first { it.isRecording }
    }

    private fun check(t: com.ssingaram.radiotuner.data.Track, mime: String, ms: Long) {
        val x = MediaExtractor(); x.setDataSource(app, t.uri, null)
        assertEquals(mime, x.getTrackFormat(0).getString(MediaFormat.KEY_MIME)); x.release()
        val m = MediaMetadataRetriever(); m.setDataSource(app, t.uri)
        val d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong(); m.release()
        assertTrue("length $d, expected about $ms", d in ms - 1200..ms + 1500)
    }

    @Test fun recordingsAreSavedAndPlayable() {
        play()
        val raw = record(RecordFormat.ORIGINAL, 5000)
        assertTrue(raw.fileName, raw.fileName.endsWith(".mp3")); check(raw, "audio/mpeg", 5000)
        val wav = record(RecordFormat.WITH_EQ, 4000)
        assertTrue(wav.fileName, wav.fileName.endsWith(".wav")); check(wav, "audio/raw", 4000)
        // Then play the recording back as a local file.
        main { browser.setMediaItem(raw.toItem()); browser.prepare(); browser.play() }
        until("file plays") { browser.isPlaying && browser.currentPosition > 1000 && browser.duration != C.TIME_UNSET }
        assertTrue("file is heard", heard(1000.0) > -30)
        main { browser.stop() }
        runBlocking {
            assertEquals("first file deleted", Result.success(null), app.tuner.music.delete(raw))
            assertEquals("second file deleted", Result.success(null), app.tuner.music.delete(wav))
            assertTrue("both gone", app.tuner.music.tracks.value.none { it.fileName == raw.fileName || it.fileName == wav.fileName })
        }
    }

    @Test fun carBrowsingAndFavourites() {
        main { app.tuner.store.toggleFavourite(station) }
        val root = main { browser.getLibraryRoot(null) }.get(10, TimeUnit.SECONDS).value!!
        val top = main { browser.getChildren(root.mediaId, 0, 50, null) }.get(10, TimeUnit.SECONDS).value!!
        assertEquals(listOf("Favourites", "Recent", "Popular", "Music", "Recordings"), top.map { it.mediaMetadata.title.toString() })
        val fav = main { browser.getChildren(top[0].mediaId, 0, 50, null) }.get(10, TimeUnit.SECONDS).value!!
        assertEquals("Test FM", fav.single().mediaMetadata.title.toString())
    }

    @Test fun savedEqFollowsItsStation() {
        main {
            app.tuner.store.saveEq("My talk", EqSettings(graphic = List(10) { 3f }))
            app.tuner.store.attachEq(station.id, "My talk")
        }
        play()
        assertEquals("My talk", app.tuner.store.eqName.value)
        val other = station.copy(id = "own-other", name = "Other")
        main { app.tuner.radio.remember(listOf(other)); browser.setMediaItem(other.toItem()); browser.prepare(); browser.play() }
        until("own setting returns") { app.tuner.store.eqName.value == "Flat" }
    }

    @Test fun systemWideEqualizerStarts() {
        main { app.tuner.store.systemEq.set(SystemEqMode.ALL_SOUND); SystemEqService.sync(app) }
        until("status") { SystemEqService.status.value.isNotBlank() }
        val s = SystemEqService.status.value
        main { app.tuner.store.systemEq.set(SystemEqMode.OFF); SystemEqService.sync(app) }
        assertEquals("On for everything this phone plays", s)
        until("stops") { SystemEqService.status.value.isBlank() }
    }

    /** A separate app plays 200 Hz and 2 kHz equally loud; the spectrum must show both, and the equalizer's effect on them. */
    @Test fun spectrumShowsOtherApps() {
        main { browser.stop(); app.tuner.store.systemEq.set(SystemEqMode.ALL_SOUND); SystemEqService.sync(app) }
        tap("Equalizer"); Thread.sleep(500); shot("25-other-ask")
        if (device.findObject(By.text("Allow")) != null) { tap("Allow"); Thread.sleep(1500); shot("26-other-permission")
            device.wait(Until.findObject(By.textContains("hile using the app")), 8000)?.click() }
        assertNotNull("waits for sound", device.wait(Until.findObject(By.textStartsWith("Play something")), 8000))
        device.executeShellCommand("am start-foreground-service -n com.ssingaram.radiotuner.test/com.ssingaram.radiotuner.OtherApp")
        try {
            assertNotNull("sees the other app", device.wait(Until.findObject(By.textStartsWith("Showing sound")), 15_000))
            shot("27-other-flat")
            val o = com.ssingaram.radiotuner.audio.OtherSound(app)
            val a = SpectrumAnalyzer(window = 1024); val w = FloatArray(1024); val f = FloatArray(a.bands)
            fun at(hz: Double) = (Math.log10(hz / 20) / 3 * a.bands).toInt().let { maxOf(f[it - 1], f[it], f[it + 1]) }
            fun raw(): FloatArray {
                val end = SystemClock.elapsedRealtime() + 8000; var n = 0; val s = FloatArray(3)
                while (n < 20) { assertTrue("captures sound", SystemClock.elapsedRealtime() < end)
                    if (o.read(w)) { a.compute(w, w, o.sampleRate, f); s[0] += at(200.0); s[1] += at(2000.0); s[2] += at(8000.0); n++ }; Thread.sleep(40) }
                return FloatArray(3) { s[it] / n }
            }
            val flat = raw()
            assertTrue("both tones: ${flat.toList()}", flat[0] > -65 && Math.abs(flat[0] - flat[1]) < 3 && flat[2] < flat[1] - 25)
            main { app.tuner.store.eq.set(EqSettings(graphic = listOf(0f, 0f, -12f, -12f, -12f, 0f, 9f, 9f, 9f, 0f))) }
            Thread.sleep(1500); val shaped = raw(); shot("28-other-shaped"); o.close()
            // Readings adds the curve itself; that is only right while Android hands over the sound from before its equalizer.
            assertTrue("sound is from before the equalizer: ${flat.toList()} then ${shaped.toList()}", Math.abs((shaped[1] - shaped[0]) - (flat[1] - flat[0])) < 3)
        } finally {
            device.executeShellCommand("am stop-service -n com.ssingaram.radiotuner.test/com.ssingaram.radiotuner.OtherApp")
            main { app.tuner.store.systemEq.set(SystemEqMode.OFF); SystemEqService.sync(app) }
        }
    }

    /** The guided measurement with a made-up room in place of the air, then the real microphone and speaker path. */
    @Test fun tunesWithTheMicrophone() {
        ins.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        main { browser.stop() }
        val act = main { androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first() } as androidx.activity.ComponentActivity
        val vm = main { androidx.lifecycle.ViewModelProvider(act)[com.ssingaram.radiotuner.ui.TunerViewModel::class.java] }
        val real = vm.mic.record
        vm.mic.record = { x, progress ->
            val fs = com.ssingaram.radiotuner.core.RoomTune.FS; val rnd = java.util.Random(1)
            val e = com.ssingaram.radiotuner.core.EqEngine(2, fs)
            e.submit(com.ssingaram.radiotuner.core.EqDesign.of(EqSettings(graphicOn = false, parametricOn = true, keepVolume = false, bands = listOf(
                com.ssingaram.radiotuner.core.ParamBand(freq = 125f, gainDb = 9f, q = 1.4f), com.ssingaram.radiotuner.core.ParamBand(freq = 900f, gainDb = -5f, q = 1f), com.ssingaram.radiotuner.core.ParamBand(freq = 3000f, gainDb = 5f, q = 1.4f))), fs.toDouble()))
            val o = x.copyOf(); val t = FloatArray(2000)
            for (b in 0 until o.size / 2000) { o.copyInto(t, 0, b * 2000, (b + 1) * 2000); e.process(t, 1000); t.copyInto(o, b * 2000) }
            val r = FloatArray(com.ssingaram.radiotuner.core.RoomTune.recordFrames) { (0.001 * rnd.nextGaussian()).toFloat() }
            for (i in 0 until o.size / 2) r[i + fs * 3 / 2] += 0.4f * (o[i * 2] + o[i * 2 + 1])
            progress(0.6f); kotlinx.coroutines.delay(1500); r
        }
        tap("Equalizer"); Thread.sleep(500)
        device.swipe(540, 1700, 540, 900, 30); Thread.sleep(800); shot("29-mic-card")
        tap("Measure my speakers"); Thread.sleep(500); shot("30-mic-room"); tap("Car"); Thread.sleep(300); shot("31-mic-car"); tap("Room"); tap("Start")
        tap("Play the test sound"); Thread.sleep(700); shot("32-mic-measuring")
        assertNotNull(device.wait(Until.findObject(By.text("Spot 2 of 4")), 15_000)); shot("33-mic-spot2")
        for (i in 3..4) { tap("Play the test sound"); assertNotNull(device.wait(Until.findObject(By.text("Spot $i of 4")), 15_000)) }
        tap("Play the test sound"); assertNotNull(device.wait(Until.findObject(By.text("Use this tuning")), 15_000)); shot("34-mic-result")
        tap("Use this tuning"); Thread.sleep(800); shot("35-mic-used")
        val s = app.tuner.store.eq.value
        assertEquals("Room, by microphone", app.tuner.store.eqName.value)
        assertTrue("${s.graphic}", s.graphicOn && s.graphic[2] < -3f && s.graphic[5] > 1.5f && s.graphic[2] < s.graphic[3] && s.graphic[0] in -1f..1f)

        // The emulator hears nothing, so this only proves that playing and recording run to the end and say so.
        vm.mic.record = real
        main { app.tuner.store.systemEq.set(SystemEqMode.ALL_SOUND); SystemEqService.sync(app); vm.openMicTune(); vm.mic.start(); vm.mic.measure() }
        Thread.sleep(3000); assertTrue("equalizer steps aside", SystemEqService.hold.value)
        val end = SystemClock.elapsedRealtime() + 40_000
        while (vm.mic.state.value.busy) { assertTrue("measurement ends", SystemClock.elapsedRealtime() < end); Thread.sleep(200) }
        val m = vm.mic.state.value
        android.util.Log.i("TunerTest", "real path: ${m.problem} ${m.spots.size}")
        assertTrue("${m.problem} ${m.spots.flatMap { x -> x.heard.map { it.sharpnessDb to it.clarityDb } }}", m.spots.isEmpty() && (m.problem.orEmpty().startsWith("The microphone heard nothing") || m.problem.orEmpty().startsWith("The test sound couldn't be heard")))
        assertTrue("equalizer comes back", !SystemEqService.hold.value)
        main { app.tuner.store.systemEq.set(SystemEqMode.OFF); SystemEqService.sync(app); vm.closeMicTune() }
    }

    /** Reads a logo the way Android Auto does and returns its colour at the centre edge. */
    private fun logo(s: Station): android.graphics.Bitmap {
        main { app.tuner.radio.remember(listOf(s)) }
        return app.contentResolver.openInputStream(android.net.Uri.parse(s.logo))!!.use { android.graphics.BitmapFactory.decodeStream(it) }
    }

    @Test fun everyStationHasALogo() {
        val drawn = logo(station.copy(id = "own-plain", name = "Gold 90.5 FM"))
        assertEquals(256, drawn.width); assertEquals(256, drawn.height)
        val broken = logo(station.copy(id = "own-broken", icon = "http://127.0.0.1:1/x.png", homepage = "http://127.0.0.1:1/"))
        assertEquals(256, broken.width)
        // A station with no listed logo whose website has one.
        val png = java.io.ByteArrayOutputStream().also { o ->
            val b = android.graphics.Bitmap.createBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.RED)
            for (i in 0 until 120) b.setPixel(i, i, android.graphics.Color.WHITE)
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o)
        }.toByteArray()
        val site = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) {
            while (!site.isClosed) runCatching {
                site.accept().use { c ->
                    val ask = c.getInputStream().bufferedReader().let { r -> val first = r.readLine(); while (!r.readLine().isNullOrEmpty()) { }; first }
                    val (type, body) = if ("logo.png" in ask) "image/png" to png else "text/html" to "<link rel=icon sizes=120x120 href=/logo.png>".toByteArray()
                    c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                    c.getOutputStream().flush()
                }
            }
        }
        val fromSite = logo(station.copy(id = "own-site", homepage = "http://127.0.0.1:${site.localPort}/"))
        site.close()
        val p = fromSite.getPixel(200, 60)
        assertTrue("logo from the website, got ${Integer.toHexString(p)}", android.graphics.Color.red(p) > 230 && android.graphics.Color.green(p) < 40)
    }

    @Test fun carSettingComesAndGoes() {
        val s = app.tuner.store; val eq = app.tuner.eq
        assertEquals("no car here", false, app.tuner.car.connected.value)
        main {
            s.saveEq("My talk", EqSettings(graphic = List(10) { 3f })); s.attachEq(station.id, "My talk")
            eq.load("Galaxy Buds4 Pro"); eq.onStation(station.id)
            assertEquals("My talk", s.eqName.value)
            eq.onCar(true); assertEquals("BYD Sealion 7", s.eqName.value); assertEquals(3f, s.eq.value.graphic[1])
            eq.onStation("own-other"); eq.onCar(true); assertEquals("stays through a station change", "BYD Sealion 7", s.eqName.value)
            eq.edit { it.copy(graphic = it.graphic.toMutableList().also { g -> g[1] = 1f }) }
            eq.onCar(false); assertEquals("back to the earbuds", "Galaxy Buds4 Pro", s.eqName.value); assertTrue(s.eq.value.parametricOn)
            eq.onStation(station.id); assertEquals("My talk", s.eqName.value)
            eq.onCar(true); assertEquals("change kept for the car", 1f, s.eq.value.graphic[1]); assertEquals("BYD Sealion 7, adjusted", s.eqName.value)
            eq.onCar(false); assertEquals("station's own setting again", "My talk", s.eqName.value)
            eq.onStation(null); assertEquals("Galaxy Buds4 Pro", s.eqName.value)
            s.carEqOn.set(false); eq.onCar(true); assertEquals("switched off", "Galaxy Buds4 Pro", s.eqName.value)
        }
    }

    /** Two complete sets of settings sharing one file, as a phone and a tablet would. */
    @Test fun devicesSyncThroughOneFile() {
        class Shared(var text: String = "", var writes: Int = 0) : com.ssingaram.radiotuner.data.SyncFile {
            override fun read() = text
            override fun write(text: String) { this.text = text; writes++ }
        }
        class Device(name: String) {
            val store: com.ssingaram.radiotuner.data.Store
            val hub: com.ssingaram.radiotuner.audio.EqHub
            val sync: com.ssingaram.radiotuner.data.Syncer
            init {
                app.getSharedPreferences(name, 0).edit().clear().commit()
                store = com.ssingaram.radiotuner.data.Store(app, name); hub = com.ssingaram.radiotuner.audio.EqHub(store, app.tuner.scope)
                sync = com.ssingaram.radiotuner.data.Syncer(app, store, hub, app.tuner.scope)
            }
        }
        val f = Shared()
        fun st(id: String) = station.copy(id = id, name = "Station $id")
        lateinit var phone: Device; lateinit var tablet: Device
        fun go(d: Device) = runBlocking(kotlinx.coroutines.Dispatchers.Main) { d.sync.syncWith(f); assertEquals(null, d.sync.status.value.problem) }
        main {
            phone = Device("sync-a"); tablet = Device("sync-b")
            phone.store.toggleFavourite(st("a")); phone.store.toggleFavourite(st("b"))
            phone.store.saveEq("Room", EqSettings(graphic = List(10) { 4.5f })); phone.store.attachEq("a", "Room")
            tablet.store.toggleFavourite(st("c")); tablet.store.saveEq("Room", EqSettings(graphic = List(10) { -2.3f }))
            tablet.hub.load("Jazz")
        }
        go(phone); go(tablet); go(phone)
        for (d in listOf(phone, tablet)) {
            assertEquals(listOf("a", "b", "c"), d.store.favourites.value.map { it.id })
            assertEquals(4.5f, d.store.savedEqs.value.first { it.name == "Room" }.settings.graphic[0])
            assertEquals(-2.3f, d.store.savedEqs.value.first { it.name == "Room (2)" }.settings.graphic[0])
            assertEquals("Room", d.store.stationEq.value["a"])
        }
        assertEquals("EQ in use stays its own", "Jazz", tablet.store.eqName.value); assertEquals("Flat", phone.store.eqName.value)
        // Quiet once settled: no endless rewriting.
        val n = f.writes; go(tablet); go(phone); go(tablet); assertEquals(n, f.writes)
        // Changes on both sides at once, one of them a deletion.
        main { phone.store.toggleFavourite(st("b")); tablet.store.toggleFavourite(st("d")); tablet.store.country.set("DE") }
        val before = f.text; go(phone)
        f.text = before; go(tablet) // The tablet saw an old copy and overwrote the phone's.
        go(phone); go(tablet)
        for (d in listOf(phone, tablet)) { assertEquals(setOf("a", "c", "d"), d.store.favourites.value.map { it.id }.toSet()); assertEquals("DE", d.store.country.value) }
        assertEquals(phone.store.favourites.value, tablet.store.favourites.value)
        // Sync everything also carries the EQ in use.
        main { tablet.hub.load("Rock"); tablet.sync.setAll(true) }
        go(tablet); go(phone); assertEquals("not until this device wants it", "Flat", phone.store.eqName.value)
        main { phone.sync.setAll(true) }
        go(phone); go(tablet); assertEquals("the newcomer takes over the shared one", "Rock", phone.store.eqName.value)
        main { phone.hub.load("Warm") }; go(phone); go(tablet); assertEquals("Warm", tablet.store.eqName.value); assertEquals(tablet.store.eq.value, phone.store.eq.value)
        // Someone else's file is refused and left alone.
        val other = Shared("{\"shopping\":1}")
        runBlocking(kotlinx.coroutines.Dispatchers.Main) { phone.sync.syncWith(other) }
        assertTrue(phone.sync.status.value.problem!!.contains("isn't a Radio Tuner sync file")); assertEquals(0, other.writes)
        assertEquals(3, phone.store.favourites.value.size)
    }

    /** Play Protect in Singapore refuses sideloaded apps that declare any of these. */
    @Test fun asksForNothingPlayProtectBlocks() {
        val pm = app.packageManager
        val info = pm.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_PERMISSIONS or android.content.pm.PackageManager.GET_SERVICES)
        val asked = info.requestedPermissions.orEmpty().toList() + info.services.orEmpty().mapNotNull { it.permission }
        assertTrue("$asked", asked.none { it.contains("SMS") || it.contains("NOTIFICATION_LISTENER") || it.contains("ACCESSIBILITY") })
    }

    /** TIDAL can't be installed here, so the page and its media buttons are tried on Radio Tuner's own player. */
    @Test fun tidalPageAndMediaButtons() {
        val remote = PlayerRemote(app, app.packageName)
        play()
        main { remote.pause() }; until("media button pauses") { !browser.playWhenReady }
        main { remote.play() }; until("media button plays") { browser.isPlaying }
        assertEquals("https://tidal.com/search?q=AC%2FDC%20live", PlayerRemote.tidalSearch(" AC/DC live ").toString())
        main { browser.stop() }
        PlayerRemote.remoteApp = app.packageName
        try {
            openApp(); tap("Music"); tap("TIDAL"); shot("16-tidal")
            tap("Equalizer on TIDAL"); until("equalizer on") { app.tuner.store.systemEq.value == SystemEqMode.ALL_SOUND }; Thread.sleep(1000); shot("17-tidal-eq")
            tap("Equalizer on TIDAL"); until("equalizer off") { app.tuner.store.systemEq.value == SystemEqMode.OFF }
            main { app.tuner.store.tunePicks.set(mapOf("" to "Samsung Galaxy Buds4 Pro")); app.tuner.eq.load("Galaxy Buds4 Pro") }
            tap("Equalizer"); tap("Parametric"); shot("19-buds4pro")
        } finally { PlayerRemote.remoteApp = PlayerRemote.TIDAL }
    }

    private fun shot(name: String) { Thread.sleep(900); device.executeShellCommand("screencap -p /sdcard/Download/$name.png") }
    private fun tap(text: String) { val o = device.wait(Until.findObject(By.text(text)), 8000); assertNotNull("“$text” is on screen", o)
        // Tab names can also appear in the page above; the tab bar is always lowest.
        device.findObjects(By.text(text)).maxByOrNull { it.visibleBounds.top }!!.click()
        device.waitForIdle()
    }

    /** Walks every screen with the live station directory and keeps pictures for review. */
    @Test fun zScreens() {
        main {
            app.tuner.store.favourites.set(listOf(station, station.copy(id = "own-b", name = "Kiss92 (sample)"), station.copy(id = "own-c", name = "Symphony 924 (sample)"), station.copy(id = "own-d", name = "Oli 968 (sample)")))
            app.tuner.store.saveEq("Living room", EqSettings(graphic = listOf(4f, 3f, 1f, 0f, -1f, 0f, 1f, 2f, 2f, 1f)))
            app.tuner.store.saveEq("Car", EqSettings(parametricOn = true, graphicOn = false, bands = EqSettings.DEFAULT_BANDS.mapIndexed { i, b -> b.copy(gainDb = listOf(4f, -3f, 0f, 2.5f, 3f)[i]) }))
            app.tuner.store.country.set("SG")
        }
        play()
        Thread.sleep(2500)
        main { app.tuner.eq.load("Living room") }
        shot("1-tuner")
        device.wait(Until.findObject(By.desc("Settings")), 5000).click(); device.wait(Until.findObject(By.text("Sync my devices")), 5000); shot("20-sync"); tap("Close")
        tap("Search"); Thread.sleep(6000); shot("2-search")
        device.findObject(By.clazz("android.widget.EditText"))?.let { it.text = "jazz"; Thread.sleep(6000); shot("3-search-jazz") }
        tap("HD audio"); Thread.sleep(6000); shot("21-hd-jazz-sg")
        device.findObject(By.text("Search all countries"))?.let { it.click(); Thread.sleep(6000) }; shot("22-hd-jazz")
        device.findObject(By.clazz("android.widget.EditText"))?.let { it.text = ""; Thread.sleep(6000); shot("23-hd-all") }
        // The live directory must honour the filter; which stations it lists is up to the world.
        runBlocking { app.tuner.radio.searchHd("", "", "") }.let { l ->
            assertTrue("finds HD stations", l.size > 20)
            assertTrue("only HD", l.all { com.ssingaram.radiotuner.core.Quality.isHd(it.codec, it.bitrate) })
            assertTrue("some are lossless", l.any { com.ssingaram.radiotuner.core.Quality.lossless(it.codec, it.bitrate) })
            device.findObject(By.text(l.first().name))?.let { it.click(); Thread.sleep(12000); tap("Tuner"); shot("24-hd-playing"); tap("Search") }
        }
        tap("HD audio"); main { app.tuner.store.country.set("SG") }
        tap("Equalizer"); shot("4-eq-10band")
        tap("Speaker or car"); device.wait(Until.findObject(By.text("Brand or model")), 5000)
        device.findObject(By.clazz("android.widget.EditText")).text = "sony xm4"; shot("11-headphones")
        tap("Sony WH-1000XM4"); tap("Harman + surround"); tap("Tune the 10-band"); shot("12-tuned-10band")
        assertEquals("Harman wide, Sony WH-1000XM4", app.tuner.store.eqName.value)
        tap("Parametric"); tap("Tune the parametric"); shot("13-tuned-parametric")
        assertTrue(app.tuner.store.eq.value.parametricOn && !app.tuner.store.eq.value.graphicOn)
        repeat(4) { device.swipe(540, 1500, 540, 300, 30) }; shot("14-eq-lower")
        tap("Tuner"); tap("Equalizer")
        main { app.tuner.eq.load("Car") }
        tap("Parametric"); shot("5-eq-parametric")
        tap("Favourites"); shot("6-fav-stations")
        tap("Equalizer settings"); shot("7-fav-eq")
        tap("Music"); shot("8-music"); tap("TIDAL"); shot("15-tidal")
        tap("Tuner"); Thread.sleep(500)
        main { app.tuner.recorder.messageShown() }
        tap("Radio Tuner"); shot("9-tuner-again")
        device.setOrientationLeft(); Thread.sleep(2000); shot("10-landscape"); device.setOrientationNatural()
    }
}
