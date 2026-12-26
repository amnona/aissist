package com.aissist.app

import android.app.Application
import android.content.Context
import com.aissist.app.data.Repository
import com.aissist.app.data.SettingsStore
import com.aissist.app.data.api.ApiProvider
import com.aissist.app.data.db.AppDatabase
import com.aissist.app.sync.Notifications
import com.aissist.app.sync.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-rolled dependency container (the app is small enough not to need a DI framework). */
class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings = SettingsStore(context)
    val database = AppDatabase.build(context)
    val apis = ApiProvider(settings)
    val repository = Repository(database, settings, apis, appScope) { SyncWorker.scheduleFlush(context) }
}

class AissistApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannel(this)
        SyncWorker.schedulePeriodic(this)
    }
}
