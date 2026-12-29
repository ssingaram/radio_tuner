package com.ssingaram.radiotuner

import android.app.Application
import android.content.Context
import com.ssingaram.radiotuner.audio.EqHub
import com.ssingaram.radiotuner.audio.Recorder
import com.ssingaram.radiotuner.data.Headphones
import com.ssingaram.radiotuner.data.LogoStore
import com.ssingaram.radiotuner.data.MusicLibrary
import com.ssingaram.radiotuner.data.RadioDirectory
import com.ssingaram.radiotuner.data.Station
import com.ssingaram.radiotuner.data.Store
import com.ssingaram.radiotuner.data.Syncer
import com.ssingaram.radiotuner.service.CarLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Objects shared by the screens and the background services, which all live in one process. */
class TunerApp : Application() {
    lateinit var store: Store; private set
    lateinit var radio: RadioDirectory; private set
    lateinit var music: MusicLibrary; private set
    lateinit var headphones: Headphones; private set
    lateinit var logos: LogoStore; private set
    lateinit var eq: EqHub; private set
    lateinit var recorder: Recorder; private set
    lateinit var car: CarLink; private set
    lateinit var syncer: Syncer; private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    suspend fun findStation(id: String): Station? = store.favourites.value.firstOrNull { it.id == id } ?: radio.known(id)
        ?: store.recents.value.firstOrNull { it.id == id } ?: radio.byId(id)

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        radio = RadioDirectory(this)
        music = MusicLibrary(this)
        headphones = Headphones(this)
        logos = LogoStore(this)
        eq = EqHub(store, scope)
        recorder = Recorder(this)
        car = CarLink(this, scope)
        syncer = Syncer(this, store, eq, scope)
        scope.launch { combine(car.connected, store.carEqOn.flow) { c, _ -> c }.collect { eq.onCar(it) } }
    }
}

val Context.tuner: TunerApp get() = applicationContext as TunerApp
