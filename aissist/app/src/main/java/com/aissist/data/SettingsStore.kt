package com.aissist.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "aissist_device")

/** Settings that belong to this device only (never synced). */
data class AppSettings(
    val hasApiKey: Boolean = false,
    val apiKeyUpdatedAt: Long = 0,
    val notifications: Boolean = true,
    val lastNotifiedDate: String? = null,
    val syncUid: String? = null,
    val syncEmail: String? = null,
    val hasSyncKey: Boolean = false,
    val lastPullSeconds: Long = 0,
    val lastPullNanos: Int = 0,
    val lastSyncAt: Long? = null,
    val lastSyncError: String? = null,
    /** Where "Add to calendar" puts events. */
    val calendarTarget: CalendarTarget = CalendarTarget.Auto,
) {
    /** The app works once it has an OpenRouter key (it may also come from cloud sync). */
    val isConfigured: Boolean get() = hasApiKey
    val syncOn: Boolean get() = syncUid != null && hasSyncKey
}

class SettingsStore(private val context: Context) {
    private object K {
        val apiKey = stringPreferencesKey("openrouter_key_sealed")
        val apiKeyAt = longPreferencesKey("openrouter_key_updated_at")
        val notifications = booleanPreferencesKey("notifications")
        val lastNotified = stringPreferencesKey("last_notified_date")
        val syncUid = stringPreferencesKey("sync_uid")
        val syncEmail = stringPreferencesKey("sync_email")
        val syncKey = stringPreferencesKey("sync_key_sealed")
        val pullS = longPreferencesKey("sync_last_pull_s")
        val pullN = intPreferencesKey("sync_last_pull_n")
        val syncAt = longPreferencesKey("sync_last_at")
        val syncError = stringPreferencesKey("sync_last_error")
        val calendar = stringPreferencesKey("calendar_target")
    }

    @Volatile private var cachedKey: String? = null

    val flow: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            hasApiKey = p[K.apiKey] != null,
            apiKeyUpdatedAt = p[K.apiKeyAt] ?: 0,
            notifications = p[K.notifications] ?: true,
            lastNotifiedDate = p[K.lastNotified],
            syncUid = p[K.syncUid],
            syncEmail = p[K.syncEmail],
            hasSyncKey = p[K.syncKey] != null,
            lastPullSeconds = p[K.pullS] ?: 0,
            lastPullNanos = p[K.pullN] ?: 0,
            lastSyncAt = p[K.syncAt],
            lastSyncError = p[K.syncError],
            calendarTarget = CalendarTarget.decode(p[K.calendar]),
        )
    }

    suspend fun current(): AppSettings = flow.first()

    suspend fun apiKey(): String? {
        cachedKey?.let { return it }
        val sealed = context.dataStore.data.first()[K.apiKey] ?: return null
        return SecretBox.open(sealed)?.decodeToString()?.also { cachedKey = it }
    }

    suspend fun setApiKey(key: String?, updatedAt: Long = System.currentTimeMillis()) {
        cachedKey = key
        context.dataStore.edit {
            if (key.isNullOrBlank()) it.remove(K.apiKey) else it[K.apiKey] = SecretBox.seal(key.trim().toByteArray())
            it[K.apiKeyAt] = updatedAt
        }
    }

    suspend fun syncKey(): ByteArray? = context.dataStore.data.first()[K.syncKey]?.let { SecretBox.open(it) }

    suspend fun setSync(uid: String?, email: String?, key: ByteArray?) {
        context.dataStore.edit {
            if (uid == null) it.remove(K.syncUid) else it[K.syncUid] = uid
            if (email == null) it.remove(K.syncEmail) else it[K.syncEmail] = email
            if (key == null) it.remove(K.syncKey) else it[K.syncKey] = SecretBox.seal(key)
            it.remove(K.pullS)
            it.remove(K.pullN)
            it.remove(K.syncError)
        }
    }

    suspend fun setLastPull(seconds: Long, nanos: Int) {
        context.dataStore.edit {
            it[K.pullS] = seconds
            it[K.pullN] = nanos
        }
    }

    suspend fun setSyncResult(at: Long, error: String?) {
        context.dataStore.edit {
            it[K.syncAt] = at
            if (error == null) it.remove(K.syncError) else it[K.syncError] = error
        }
    }

    suspend fun setNotifications(on: Boolean) {
        context.dataStore.edit { it[K.notifications] = on }
    }

    suspend fun setCalendarTarget(target: CalendarTarget) {
        context.dataStore.edit { p -> target.encode()?.let { p[K.calendar] = it } ?: p.remove(K.calendar) }
    }

    suspend fun setLastNotified(date: String) {
        context.dataStore.edit { it[K.lastNotified] = date }
    }
}
