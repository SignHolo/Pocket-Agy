package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.security.TokenCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private val Context.connectionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_connection",
)

/**
 * Persists host endpoint, device identity, and AES-256-GCM encrypted Bearer token.
 * Shares a single IO-backed flow with an in-memory decrypted token cache so repeated
 * reads avoid redundant AndroidKeyStore IPC and cipher allocations.
 */
class ConnectionStore(
    private val context: Context,
    private val tokenCipher: TokenCipher,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val migrationStarted = AtomicBoolean(false)

    @Volatile
    private var cachedCipherPair: Pair<String, String>? = null

    private val _isHydrated = MutableStateFlow(false)
    val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    val connectionFlow: SharedFlow<ConnectionConfig> = context.connectionDataStore.data
        .map { prefs ->
            val encrypted = prefs[KEY_ACCESS_TOKEN_ENC]
            val legacyPlain = prefs[KEY_LEGACY_ACCESS_TOKEN]
            val accessToken = when {
                !encrypted.isNullOrBlank() -> decryptCached(encrypted)
                !legacyPlain.isNullOrBlank() -> {
                    scheduleLegacyMigration(legacyPlain)
                    legacyPlain
                }
                else -> {
                    cachedCipherPair = null
                    null
                }
            }

            ConnectionConfig(
                baseUrl = prefs[KEY_BASE_URL] ?: ConnectionConfig.DEFAULT_BRIDGE_URL,
                accessToken = accessToken,
                hostName = prefs[KEY_HOST_NAME],
                deviceId = prefs[KEY_DEVICE_ID],
            )
        }
        .onEach { _isHydrated.value = true }
        .flowOn(Dispatchers.IO)
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    fun currentConfigOrNull(): ConnectionConfig? = connectionFlow.replayCache.firstOrNull()

    suspend fun saveConnection(
        baseUrl: String,
        accessToken: String?,
        hostName: String?,
        deviceId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val cleanToken = accessToken?.takeIf { it.isNotBlank() }
        val encryptedToken = cleanToken?.let { tokenCipher.encrypt(it) }
        cachedCipherPair = if (encryptedToken != null && cleanToken != null) {
            encryptedToken to cleanToken
        } else {
            null
        }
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

    suspend fun updateBaseUrl(baseUrl: String) = withContext(Dispatchers.IO) {
        context.connectionDataStore.edit { prefs ->
            prefs[KEY_BASE_URL] = baseUrl.trim().trimEnd('/')
        }
    }

    suspend fun clearToken() = withContext(Dispatchers.IO) {
        cachedCipherPair = null
        context.connectionDataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS_TOKEN_ENC)
            prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
            prefs.remove(KEY_DEVICE_ID)
        }
    }

    private fun decryptCached(encrypted: String): String? {
        val cached = cachedCipherPair
        if (cached != null && cached.first == encrypted) {
            return cached.second
        }
        val plain = tokenCipher.decrypt(encrypted)
        cachedCipherPair = if (plain != null) encrypted to plain else null
        return plain
    }

    private fun scheduleLegacyMigration(plain: String) {
        if (!migrationStarted.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                val encrypted = tokenCipher.encrypt(plain)
                cachedCipherPair = encrypted to plain
                context.connectionDataStore.edit { prefs ->
                    if (prefs[KEY_ACCESS_TOKEN_ENC].isNullOrBlank() && prefs[KEY_LEGACY_ACCESS_TOKEN] == plain) {
                        prefs[KEY_ACCESS_TOKEN_ENC] = encrypted
                    }
                    prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
                }
            }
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
