package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.connectionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_connection",
)

/**
 * Persists host endpoint and paired credentials.
 * Phase 2 wraps accessToken encryption via AndroidKeyStore AES-256-GCM before persisting.
 */
class ConnectionStore(private val context: Context) {

    val connectionFlow: Flow<ConnectionConfig> = context.connectionDataStore.data.map { prefs ->
        ConnectionConfig(
            baseUrl = prefs[KEY_BASE_URL] ?: ConnectionConfig.DEFAULT_BRIDGE_URL,
            accessToken = prefs[KEY_ACCESS_TOKEN],
            hostName = prefs[KEY_HOST_NAME],
        )
    }

    suspend fun saveConnection(
        baseUrl: String,
        accessToken: String?,
        hostName: String?,
    ) {
        context.connectionDataStore.edit { prefs ->
            prefs[KEY_BASE_URL] = baseUrl.trimEnd('/')
            if (accessToken != null) {
                prefs[KEY_ACCESS_TOKEN] = accessToken
            } else {
                prefs.remove(KEY_ACCESS_TOKEN)
            }
            if (hostName != null) {
                prefs[KEY_HOST_NAME] = hostName
            } else {
                prefs.remove(KEY_HOST_NAME)
            }
        }
    }

    suspend fun clearToken() {
        context.connectionDataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS_TOKEN)
        }
    }

    private companion object {
        val KEY_BASE_URL = stringPreferencesKey("base_url")
        val KEY_ACCESS_TOKEN = stringPreferencesKey("access_token")
        val KEY_HOST_NAME = stringPreferencesKey("host_name")
    }
}
