package com.aissist

import android.app.Application
import android.content.Context
import com.aissist.data.AppDatabase
import com.aissist.data.Repository
import com.aissist.data.RoomStore
import com.aissist.data.ServerImport
import com.aissist.data.SettingsStore
import com.aissist.engine.OkHttpEngine
import com.aissist.engine.OpenRouter
import com.aissist.engine.Pipeline
import com.aissist.sync.CloudSync
import com.aissist.work.DigestWorker
import com.aissist.work.Notifications
import com.aissist.work.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Hand-rolled dependency container (the app is small enough not to need a DI framework). */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(context)
    val database = AppDatabase.build(context)

    @Volatile private var syncOn = false

    /** Every local change asks for a sync soon (only when sync is on). */
    val store = RoomStore(database) { if (syncOn) SyncWorker.schedule(context) }

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    val http = OkHttpEngine(okHttp)
    val llm = OpenRouter(http, settings::apiKey)
    val pipeline = Pipeline(store, http, llm)
    val cloud = CloudSync(context, database, settings) { DigestWorker.scheduleMorning(context, it) }
    val repository = Repository(context, store, settings, pipeline, http, llm, cloud)
    val serverImport = ServerImport(http, store)

    init {
        appScope.launch { settings.flow.collect { syncOn = it.syncOn } }
    }
}

class AissistApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        DigestWorker.schedulePeriodic(this)
        container.appScope.launch { DigestWorker.scheduleMorning(this@AissistApp, container.store.profile()) }
    }
}
