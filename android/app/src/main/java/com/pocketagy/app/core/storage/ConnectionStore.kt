package com.pocketagy.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.HostProfile
import com.pocketagy.app.core.security.TokenCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val Context.connectionDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "pocket_agy_connection",
)

@Serializable
private data class StoredHostProfile(
    val id: String,
    val label: String,
    val lanUrl: String,
    val remoteUrl: String = "",
    val useRemoteEndpoint: Boolean = false,
    val hostName: String? = null,
    val deviceId: String? = null,
    val encryptedAccessToken: String? = null,
    val lastUsedAtMs: Long = 0L,
)

data class ConnectionStoreSnapshot(
    val activeConnection: ConnectionConfig,
    val profiles: List<HostProfile>,
    val activeProfileId: String?,
)

/**
 * Persists multiple paired host profiles (each with its own AES-256-GCM encrypted Bearer token,
 * LAN + Remote HTTPS URLs, and editable display label) plus the active connection snapshot.
 * Auto-migrates legacy single-host storage seamlessly so users never need to re-pair on upgrade.
 */
class ConnectionStore(
    private val context: Context,
    private val tokenCipher: TokenCipher,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val migrationStarted = AtomicBoolean(false)
    private val profileListSerializer = ListSerializer(StoredHostProfile.serializer())

    // In-memory decrypted token cache keyed by ciphertext to avoid redundant Keystore IPC
    private val decryptedCache = ConcurrentHashMap<String, String>()

    private val _isHydrated = MutableStateFlow(false)
    val isHydrated: StateFlow<Boolean> = _isHydrated.asStateFlow()

    val snapshotFlow: SharedFlow<ConnectionStoreSnapshot> = context.connectionDataStore.data
        .map { prefs -> decodeSnapshot(prefs) }
        .onEach { _isHydrated.value = true }
        .flowOn(Dispatchers.IO)
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    val connectionFlow: SharedFlow<ConnectionConfig> = snapshotFlow
        .map { it.activeConnection }
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    val profilesFlow: SharedFlow<List<HostProfile>> = snapshotFlow
        .map { it.profiles }
        .shareIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            replay = 1,
        )

    fun currentConfigOrNull(): ConnectionConfig? = snapshotFlow.replayCache.firstOrNull()?.activeConnection

    fun currentSnapshotOrNull(): ConnectionStoreSnapshot? = snapshotFlow.replayCache.firstOrNull()

    /**
     * Resolves `(baseUrl, accessToken)` for a specific [profileId] (including non-active paired
     * host profiles) so background timer delivery works cleanly across multi-host setups.
     */
    suspend fun credentialsForProfile(profileId: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val prefs = runCatching { context.connectionDataStore.data.first() }.getOrNull()
            ?: return@withContext null
        val storedList = readStoredProfilesLocked(prefs)
        if (storedList.isNotEmpty()) {
            val matched = storedList.firstOrNull { it.id == profileId }
                ?: if (profileId == "default") {
                    val activeId = prefs[KEY_ACTIVE_PROFILE_ID]
                    storedList.firstOrNull { it.id == activeId } ?: storedList.firstOrNull()
                } else {
                    null
                }
                ?: return@withContext null
            val token = matched.encryptedAccessToken?.let { decryptCached(it) }
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext null
            val url = if (matched.useRemoteEndpoint && matched.remoteUrl.isNotBlank()) {
                matched.remoteUrl
            } else {
                matched.lanUrl.ifBlank { ConnectionConfig.DEFAULT_BRIDGE_URL }
            }
            return@withContext url to token
        }

        // Legacy single-profile fallback
        val encrypted = prefs[KEY_ACCESS_TOKEN_ENC]
        val legacyPlain = prefs[KEY_LEGACY_ACCESS_TOKEN]
        val token = when {
            !encrypted.isNullOrBlank() -> decryptCached(encrypted)
            !legacyPlain.isNullOrBlank() -> legacyPlain
            else -> null
        }?.takeIf { it.isNotBlank() } ?: return@withContext null
        val baseUrl = prefs[KEY_BASE_URL] ?: ConnectionConfig.DEFAULT_BRIDGE_URL
        baseUrl to token
    }

    /**
     * Saves a newly paired connection into the multi-host profile list (updating an existing
     * profile if its normalized LAN/Remote URL matches, or appending a new paired profile)
     * and marks it as the active connection without removing previously paired hosts.
     */
    suspend fun saveConnection(
        baseUrl: String,
        accessToken: String?,
        hostName: String?,
        deviceId: String? = null,
        customLabel: String? = null,
    ) = withContext(Dispatchers.IO) {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        val cleanToken = accessToken?.takeIf { it.isNotBlank() }
        val encryptedToken = cleanToken?.let { token ->
            tokenCipher.encrypt(token)?.also { cipher ->
                decryptedCache[cipher] = token
            }
        }
        val isRemote = normalizedUrl.startsWith("https://", ignoreCase = true)
        val nowMs = System.currentTimeMillis()

        context.connectionDataStore.edit { prefs ->
            val currentList = readStoredProfilesLocked(prefs).toMutableList()
            val matchIdx = currentList.indexOfFirst { existing ->
                existing.lanUrl.equals(normalizedUrl, ignoreCase = true) ||
                    existing.remoteUrl.equals(normalizedUrl, ignoreCase = true) ||
                    (!deviceId.isNullOrBlank() && existing.deviceId == deviceId && existing.hostName == hostName)
            }

            val updatedProfile = if (matchIdx >= 0) {
                val existing = currentList[matchIdx]
                existing.copy(
                    label = customLabel?.trim()?.takeIf { it.isNotEmpty() } ?: existing.label,
                    lanUrl = if (!isRemote) normalizedUrl else existing.lanUrl.ifBlank { normalizedUrl },
                    remoteUrl = if (isRemote) normalizedUrl else existing.remoteUrl,
                    useRemoteEndpoint = isRemote,
                    hostName = hostName ?: existing.hostName,
                    deviceId = deviceId ?: existing.deviceId,
                    encryptedAccessToken = encryptedToken ?: existing.encryptedAccessToken,
                    lastUsedAtMs = nowMs,
                ).also { currentList[matchIdx] = it }
            } else {
                val derivedLabel = customLabel?.trim()?.takeIf { it.isNotEmpty() }
                    ?: buildDefaultProfileLabel(hostName, normalizedUrl, currentList.size)
                StoredHostProfile(
                    id = UUID.randomUUID().toString(),
                    label = derivedLabel,
                    lanUrl = if (!isRemote) normalizedUrl else normalizedUrl,
                    remoteUrl = if (isRemote) normalizedUrl else "",
                    useRemoteEndpoint = isRemote,
                    hostName = hostName,
                    deviceId = deviceId,
                    encryptedAccessToken = encryptedToken,
                    lastUsedAtMs = nowMs,
                ).also { currentList.add(it) }
            }

            writeProfilesAndMirrorActive(prefs, currentList, updatedProfile.id)
        }
    }

    suspend fun switchProfile(profileId: String): Boolean = withContext(Dispatchers.IO) {
        var switched = false
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).toMutableList()
            val idx = list.indexOfFirst { it.id == profileId }
            if (idx >= 0) {
                list[idx] = list[idx].copy(lastUsedAtMs = System.currentTimeMillis())
                writeProfilesAndMirrorActive(prefs, list, profileId)
                switched = true
            }
        }
        switched
    }

    suspend fun renameProfile(profileId: String, newLabel: String) = withContext(Dispatchers.IO) {
        val clean = newLabel.trim()
        if (clean.isEmpty()) return@withContext
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).toMutableList()
            val idx = list.indexOfFirst { it.id == profileId }
            if (idx >= 0) {
                list[idx] = list[idx].copy(label = clean)
                val activeId = prefs[KEY_ACTIVE_PROFILE_ID] ?: list.firstOrNull()?.id
                writeProfilesAndMirrorActive(prefs, list, activeId)
            }
        }
    }

    suspend fun updateProfileEndpoints(
        profileId: String,
        lanUrl: String? = null,
        remoteUrl: String? = null,
        useRemoteEndpoint: Boolean? = null,
    ) = withContext(Dispatchers.IO) {
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).toMutableList()
            val idx = list.indexOfFirst { it.id == profileId }
            if (idx >= 0) {
                val existing = list[idx]
                list[idx] = existing.copy(
                    lanUrl = lanUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: existing.lanUrl,
                    remoteUrl = remoteUrl?.trim()?.trimEnd('/') ?: existing.remoteUrl,
                    useRemoteEndpoint = useRemoteEndpoint ?: existing.useRemoteEndpoint,
                )
                val activeId = prefs[KEY_ACTIVE_PROFILE_ID] ?: list.firstOrNull()?.id
                writeProfilesAndMirrorActive(prefs, list, activeId)
            }
        }
    }

    suspend fun removeProfile(profileId: String) = withContext(Dispatchers.IO) {
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).filterNot { it.id == profileId }
            val currentActive = prefs[KEY_ACTIVE_PROFILE_ID]
            val nextActive = if (currentActive == profileId) {
                list.maxByOrNull { it.lastUsedAtMs }?.id
            } else {
                currentActive
            }
            writeProfilesAndMirrorActive(prefs, list, nextActive)
        }
    }

    suspend fun updateBaseUrl(baseUrl: String) = withContext(Dispatchers.IO) {
        val normalized = baseUrl.trim().trimEnd('/')
        val isRemote = normalized.startsWith("https://", ignoreCase = true)
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).toMutableList()
            val activeId = prefs[KEY_ACTIVE_PROFILE_ID]
            val idx = list.indexOfFirst { it.id == activeId }
            if (idx >= 0) {
                val existing = list[idx]
                list[idx] = existing.copy(
                    lanUrl = if (!isRemote) normalized else existing.lanUrl,
                    remoteUrl = if (isRemote) normalized else existing.remoteUrl,
                    useRemoteEndpoint = isRemote,
                )
                writeProfilesAndMirrorActive(prefs, list, activeId)
            } else {
                prefs[KEY_BASE_URL] = normalized
            }
        }
    }

    suspend fun clearToken() = withContext(Dispatchers.IO) {
        context.connectionDataStore.edit { prefs ->
            val list = readStoredProfilesLocked(prefs).toMutableList()
            val activeId = prefs[KEY_ACTIVE_PROFILE_ID]
            if (activeId != null && list.any { it.id == activeId }) {
                val remaining = list.filterNot { it.id == activeId }
                val nextActive = remaining.maxByOrNull { it.lastUsedAtMs }?.id
                writeProfilesAndMirrorActive(prefs, remaining, nextActive)
            } else {
                prefs.remove(KEY_ACCESS_TOKEN_ENC)
                prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
                prefs.remove(KEY_DEVICE_ID)
            }
        }
    }

    private fun decodeSnapshot(prefs: Preferences): ConnectionStoreSnapshot {
        val storedList = readStoredProfilesLocked(prefs)
        if (storedList.isNotEmpty()) {
            val activeId = prefs[KEY_ACTIVE_PROFILE_ID]?.takeIf { id ->
                storedList.any { it.id == id }
            } ?: storedList.first().id
            val activeStored = storedList.first { it.id == activeId }
            val decryptedToken = activeStored.encryptedAccessToken?.let { decryptCached(it) }
            val activeUrl = if (activeStored.useRemoteEndpoint && activeStored.remoteUrl.isNotBlank()) {
                activeStored.remoteUrl
            } else {
                activeStored.lanUrl.ifBlank { ConnectionConfig.DEFAULT_BRIDGE_URL }
            }
            val publicProfiles = storedList
                .sortedByDescending { it.lastUsedAtMs }
                .map { item ->
                    HostProfile(
                        id = item.id,
                        label = item.label,
                        lanUrl = item.lanUrl,
                        remoteUrl = item.remoteUrl,
                        useRemoteEndpoint = item.useRemoteEndpoint,
                        hostName = item.hostName,
                        deviceId = item.deviceId,
                        isPaired = !item.encryptedAccessToken.isNullOrBlank(),
                        lastUsedAtMs = item.lastUsedAtMs,
                    )
                }
            return ConnectionStoreSnapshot(
                activeConnection = ConnectionConfig(
                    activeProfileId = activeStored.id,
                    profileLabel = activeStored.label,
                    baseUrl = activeUrl,
                    accessToken = decryptedToken,
                    hostName = activeStored.hostName,
                    deviceId = activeStored.deviceId,
                ),
                profiles = publicProfiles,
                activeProfileId = activeStored.id,
            )
        }

        // Legacy single-profile fallback & transparent auto-migration
        val encrypted = prefs[KEY_ACCESS_TOKEN_ENC]
        val legacyPlain = prefs[KEY_LEGACY_ACCESS_TOKEN]
        val accessToken = when {
            !encrypted.isNullOrBlank() -> decryptCached(encrypted)
            !legacyPlain.isNullOrBlank() -> legacyPlain
            else -> null
        }
        val baseUrl = prefs[KEY_BASE_URL] ?: ConnectionConfig.DEFAULT_BRIDGE_URL
        val hostName = prefs[KEY_HOST_NAME]
        val deviceId = prefs[KEY_DEVICE_ID]

        if (!accessToken.isNullOrBlank()) {
            scheduleLegacyProfileMigration(
                baseUrl = baseUrl,
                plainToken = accessToken,
                encryptedToken = encrypted,
                hostName = hostName,
                deviceId = deviceId,
            )
        }

        return ConnectionStoreSnapshot(
            activeConnection = ConnectionConfig(
                activeProfileId = null,
                profileLabel = hostName,
                baseUrl = baseUrl,
                accessToken = accessToken,
                hostName = hostName,
                deviceId = deviceId,
            ),
            profiles = emptyList(),
            activeProfileId = null,
        )
    }

    private fun readStoredProfilesLocked(prefs: Preferences): List<StoredHostProfile> {
        val raw = prefs[KEY_PROFILES_JSON] ?: return emptyList()
        return runCatching {
            json.decodeFromString(profileListSerializer, raw)
        }.getOrDefault(emptyList())
    }

    private fun writeProfilesAndMirrorActive(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        profiles: List<StoredHostProfile>,
        activeId: String?,
    ) {
        if (profiles.isEmpty()) {
            prefs.remove(KEY_PROFILES_JSON)
            prefs.remove(KEY_ACTIVE_PROFILE_ID)
            prefs.remove(KEY_ACCESS_TOKEN_ENC)
            prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
            prefs.remove(KEY_DEVICE_ID)
            prefs.remove(KEY_HOST_NAME)
            return
        }
        val resolvedActiveId = activeId?.takeIf { id -> profiles.any { it.id == id } }
            ?: profiles.first().id
        val active = profiles.first { it.id == resolvedActiveId }
        prefs[KEY_PROFILES_JSON] = json.encodeToString(profileListSerializer, profiles)
        prefs[KEY_ACTIVE_PROFILE_ID] = resolvedActiveId

        val activeUrl = if (active.useRemoteEndpoint && active.remoteUrl.isNotBlank()) {
            active.remoteUrl
        } else {
            active.lanUrl
        }
        prefs[KEY_BASE_URL] = activeUrl
        if (!active.encryptedAccessToken.isNullOrBlank()) {
            prefs[KEY_ACCESS_TOKEN_ENC] = active.encryptedAccessToken
        } else {
            prefs.remove(KEY_ACCESS_TOKEN_ENC)
        }
        prefs.remove(KEY_LEGACY_ACCESS_TOKEN)
        if (!active.hostName.isNullOrBlank()) {
            prefs[KEY_HOST_NAME] = active.hostName
        } else {
            prefs.remove(KEY_HOST_NAME)
        }
        if (!active.deviceId.isNullOrBlank()) {
            prefs[KEY_DEVICE_ID] = active.deviceId
        } else {
            prefs.remove(KEY_DEVICE_ID)
        }
    }

    private fun decryptCached(encrypted: String): String? {
        decryptedCache[encrypted]?.let { return it }
        val plain = tokenCipher.decrypt(encrypted)
        if (plain != null) {
            decryptedCache[encrypted] = plain
        }
        return plain
    }

    private fun scheduleLegacyProfileMigration(
        baseUrl: String,
        plainToken: String,
        encryptedToken: String?,
        hostName: String?,
        deviceId: String?,
    ) {
        if (!migrationStarted.compareAndSet(false, true)) return
        scope.launch {
            runCatching {
                val enc = encryptedToken?.takeIf { it.isNotBlank() } ?: tokenCipher.encrypt(plainToken)
                if (enc != null) {
                    decryptedCache[enc] = plainToken
                }
                val normalized = baseUrl.trim().trimEnd('/')
                val isRemote = normalized.startsWith("https://", ignoreCase = true)
                val migrated = StoredHostProfile(
                    id = UUID.randomUUID().toString(),
                    label = buildDefaultProfileLabel(hostName, normalized, 0),
                    lanUrl = normalized,
                    remoteUrl = if (isRemote) normalized else "",
                    useRemoteEndpoint = isRemote,
                    hostName = hostName,
                    deviceId = deviceId,
                    encryptedAccessToken = enc,
                    lastUsedAtMs = System.currentTimeMillis(),
                )
                context.connectionDataStore.edit { prefs ->
                    if (prefs[KEY_PROFILES_JSON].isNullOrBlank()) {
                        writeProfilesAndMirrorActive(prefs, listOf(migrated), migrated.id)
                    }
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
        val KEY_PROFILES_JSON = stringPreferencesKey("host_profiles_json")
        val KEY_ACTIVE_PROFILE_ID = stringPreferencesKey("active_host_profile_id")

        fun buildDefaultProfileLabel(
            hostName: String?,
            url: String,
            existingCount: Int,
        ): String {
            val port = runCatching { URI(url).port }.getOrDefault(-1)
            val cleanHost = hostName?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                cleanHost != null && port > 0 -> "$cleanHost :$port"
                cleanHost != null -> cleanHost
                port > 0 -> "Bridge :$port"
                else -> "Host ${existingCount + 1}"
            }
        }
    }
}
