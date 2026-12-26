package com.aissist.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "aissist_settings")

data class AppSettings(
    val serverUrl: String = "",
    val token: String = "",
    val userName: String? = null,
    val runTime: String? = null,
    val itemsSince: String? = null,
    val notifications: Boolean = true,
    val lastNotifiedDate: String? = null,
) {
    val isConfigured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()
}

/** Small key-value settings. The token lives in app-private storage (backups are disabled). */
class SettingsStore(private val context: Context) {
    private object K {
        val url = stringPreferencesKey("server_url")
        val token = stringPreferencesKey("token")
        val userName = stringPreferencesKey("user_name")
        val runTime = stringPreferencesKey("run_time")
        val since = stringPreferencesKey("items_since")
        val notifications = booleanPreferencesKey("notifications")
        val lastNotified = stringPreferencesKey("last_notified_date")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            serverUrl = p[K.url] ?: "",
            token = p[K.token] ?: "",
            userName = p[K.userName],
            runTime = p[K.runTime],
            itemsSince = p[K.since],
            notifications = p[K.notifications] ?: true,
            lastNotifiedDate = p[K.lastNotified],
        )
    }

    suspend fun current(): AppSettings = flow.first()

    suspend fun setServer(url: String, token: String, userName: String?) {
        context.dataStore.edit {
            it[K.url] = url
            it[K.token] = token
            if (userName != null) it[K.userName] = userName else it.remove(K.userName)
            it.remove(K.since)
            it.remove(K.lastNotified)
        }
    }

    suspend fun setProfile(userName: String, runTime: String) {
        context.dataStore.edit {
            it[K.userName] = userName
            it[K.runTime] = runTime
        }
    }

    suspend fun setItemsSince(value: String?) {
        context.dataStore.edit { if (value == null) it.remove(K.since) else it[K.since] = value }
    }

    suspend fun setNotifications(on: Boolean) {
        context.dataStore.edit { it[K.notifications] = on }
    }

    suspend fun setLastNotified(date: String) {
        context.dataStore.edit { it[K.lastNotified] = date }
    }

    suspend fun disconnect() {
        context.dataStore.edit {
            it.remove(K.url)
            it.remove(K.token)
            it.remove(K.since)
        }
    }
}
