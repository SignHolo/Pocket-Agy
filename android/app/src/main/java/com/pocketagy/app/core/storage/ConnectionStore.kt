package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.security.TokenCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.connectionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_connection",
)

/**
 * Persists host endpoint, device identity, and AES-256-GCM encrypted Bearer token.
 * Automatically migrates any legacy plaintext `access_token` preference into `access_token_enc`.
 */
class ConnectionStore(
    private val context: Context,
    private val tokenCipher: TokenCipher,
) {

    val connectionFlow: Flow<ConnectionConfig> = context.connectionDataStore.data.map { prefs ->
        val encrypted = prefs[KEY_ACCESS_TOKEN_ENC]
        val legacyPlain = prefs[KEY_LEGACY_ACCESS_TOKEN]
        val accessToken = when {
            !encrypted.isNullOrBlank() -> tokenCipher.decrypt(encrypted)
            !legacyPlain.isNullOrBlank() -> {
                migrateLegacyToken(legacyPlain)
                legacyPlain
            }
            else -> null
        }

        ConnectionConfig(
            baseUrl = prefs[KEY_BASE_URL] ?: ConnectionConfig.DEFAULT_BRIDGE_URL,
            accessToken = accessToken,
            hostName = prefs[KEY_HOST_NAME],
            deviceId = prefs[KEY_DEVICE_ID],
        )
    }

    suspend fun saveConnection(
        baseUrl: String,
        accessToken: String?,
        hostName: String?,
        deviceId: String? = null,
    ) {
        val encryptedToken = accessToken?.takeIf { it.isNotBlank() }?.let { tokenCipher.encrypt(it) }
        context.connectionDataStore.edit { prefs ->
            prefs[KEY_BASE_URL] = baseUrl.trim().trimEnd('/')
            if (encryptedToken != null) {
                prefs[KEY_ACCESS_TOKEN_ENC] = encryptedToken
            } else {
                prefs.remove(KEY_ACCESS_TOKEN_ENC)
            }
            prefs.remove(KEY_LEGACY_ACCESS_TOKEN)

            if (hostName != null) {
                prefs[KEY_HOST_NAME] = hostName
            } else {
                prefs.remove(KEY_HOST_NAME)
            }

            if (deviceId != null) {
                prefs[KEY_DEVICE_ID] = deviceId
            } else {
                prefs.remove(KEY_DEVICE_ID)
            }
        }
    }

    suspend fun updateBaseUrl(baseUrl: String) {
        context.connectionDataStore.edit { prefs ->
            prefs[KEY_BASE_URL] = baseUrl.trim().trimEnd('/')
        }
    }

    suspend fun clearToken() {
        context.connectionDataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS_TOKEN_ENC)
            prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
            prefs.remove(KEY_DEVICE_ID)
        }
    }

    private suspend fun migrateLegacyToken(plain: String) {
        val encrypted = runCatching { tokenCipher.encrypt(plain) }.getOrNull() ?: return
        context.connectionDataStore.edit { prefs ->
            if (prefs[KEY_ACCESS_TOKEN_ENC].isNullOrBlank() && prefs[KEY_LEGACY_ACCESS_TOKEN] == plain) {
                prefs[KEY_ACCESS_TOKEN_ENC] = encrypted
            }
            prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
        }
    }

    private companion object {
        val KEY_BASE_URL = stringPreferencesKey("base_url")
        val KEY_ACCESS_TOKEN_ENC = stringPreferencesKey("access_token_enc")
        val KEY_LEGACY_ACCESS_TOKEN = stringPreferencesKey("access_token")
        val KEY_HOST_NAME = stringPreferencesKey("host_name")
        val KEY_DEVICE_ID = stringPreferencesKey("device_id")
    }
}
