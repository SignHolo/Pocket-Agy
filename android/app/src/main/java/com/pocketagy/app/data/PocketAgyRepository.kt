package com.pocketagy.app.data

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.pocketagy.app.core.model.ActivityPhase
import com.pocketagy.app.core.model.AkagiRoomsSnapshot
import com.pocketagy.app.core.model.AkagiSummonRequest
import com.pocketagy.app.core.model.AkagiSummonResponse
import com.pocketagy.app.core.model.AutomationItem
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.ConversationOverview
import com.pocketagy.app.core.model.ConversationSummary
import com.pocketagy.app.core.model.CreateConversationRequest
import com.pocketagy.app.core.model.CrowdControlRunItem
import com.pocketagy.app.core.model.ElicitationAnswerRequest
import com.pocketagy.app.core.model.EngineCapabilities
import com.pocketagy.app.core.model.EngineKind
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.core.model.HostProfile
import com.pocketagy.app.core.model.HostStatus
import com.pocketagy.app.core.model.ModelOption
import com.pocketagy.app.core.model.PairExchangeResponse
import com.pocketagy.app.core.model.PairedDevice
import com.pocketagy.app.core.model.PermissionMode
import com.pocketagy.app.core.model.PluginItem
import com.pocketagy.app.core.model.ProjectDiffResponse
import com.pocketagy.app.core.model.ProjectItem
import com.pocketagy.app.core.model.QueuedMessageItem
import com.pocketagy.app.core.model.QuotaSnapshot
import com.pocketagy.app.core.model.RollbackResponse
import com.pocketagy.app.core.model.RunState
import com.pocketagy.app.core.model.SendMessageRequest
import com.pocketagy.app.core.model.SendMessageResponse
import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.StagedUpload
import com.pocketagy.app.core.model.StepQuoteInput
import com.pocketagy.app.core.model.SubagentDetailResponse
import com.pocketagy.app.core.model.TranscriptStep
import com.pocketagy.app.core.model.UpdateConversationRequest
import com.pocketagy.app.core.model.UpdateProjectRequest
import com.pocketagy.app.core.model.WorkspaceFileContent
import com.pocketagy.app.core.model.WorkspaceFilesResponse
import com.pocketagy.app.core.network.BridgeApiClient
import com.pocketagy.app.core.network.BridgeApiException
import com.pocketagy.app.core.network.BridgeWebSocket
import com.pocketagy.app.core.network.NetworkMonitor
import com.pocketagy.app.core.network.SocketState
import com.pocketagy.app.core.network.suspendRunCatching
import com.pocketagy.app.core.storage.CachedConversationEntity
import com.pocketagy.app.core.storage.CachedProjectEntity
import com.pocketagy.app.core.storage.CachedTranscriptStepEntity
import com.pocketagy.app.core.storage.ConnectionStore
import com.pocketagy.app.core.storage.ConnectionStoreSnapshot
import com.pocketagy.app.core.storage.PocketAgyDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PocketAgyRepository @Inject constructor(
    private val api: BridgeApiClient,
    private val socket: BridgeWebSocket,
    private val networkMonitor: NetworkMonitor,
    private val connectionStore: ConnectionStore,
    private val db: PocketAgyDatabase,
    private val json: Json,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dao = db.dao()
    private val stringListSerializer = ListSerializer(String.serializer())

    /**
     * In-memory decoded TranscriptStep cache keyed by `conversationId|stepIndex|payloadHash`
     * so Room invalidations only JSON-decode newly added or modified steps instead of
     * re-parsing the entire transcript on every step arrival.
     */
    private val decodedStepCache = LruCache<String, TranscriptStep>(1024)

    /** Memory-bounded cache for downloaded conversation media bytes (12 MB max). */
    private val mediaBytesCache = object : LruCache<String, Pair<String, ByteArray>>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Pair<String, ByteArray>): Int =
            value.second.size.coerceAtLeast(1)
    }

    /** Micro-batch queue for incoming WebSocket transcript steps (leading-edge flush). */
    private val pendingStepWrites = Channel<CachedTranscriptStepEntity>(Channel.UNLIMITED)

    /** Tracks conversations whose decoded cached steps contained legacy `<truncated ` markers. */
    private val conversationsWithTruncatedSteps = Collections.synchronizedSet(mutableSetOf<String>())

    /** Tracks conversations already force-rehydrated once to replace legacy truncated Room steps. */
    private val rehydratedTruncatedConversations = Collections.synchronizedSet(mutableSetOf<String>())

    private val lastTranscriptPruneAtMs = AtomicLong(0L)

    val connection: SharedFlow<ConnectionConfig> = connectionStore.connectionFlow
    val connectionSnapshot: SharedFlow<ConnectionStoreSnapshot> = connectionStore.snapshotFlow
    val hostProfiles: SharedFlow<List<HostProfile>> = connectionStore.profilesFlow
    val isConnectionHydrated: StateFlow<Boolean> = connectionStore.isHydrated
    val socketState: StateFlow<SocketState> = socket.connectionState
    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline
    val liveFrames: SharedFlow<ServerFrame> = socket.frames

    val projects: Flow<List<ProjectItem>> = dao.observeProjects()
        .map { entities -> entities.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    val conversations: Flow<List<ConversationSummary>> = dao.observeActiveConversations()
        .map { entities -> entities.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()

    init {
        scope.launch {
            socket.frames.collect { frame ->
                handleIncomingFrame(frame)
            }
        }
        scope.launch {
            drainStepWriteBatches()
        }
        scope.launch {
            networkMonitor.networkAvailableEvents.collect {
                socket.onNetworkAvailable()
            }
        }
    }

    fun observeTranscript(conversationId: String): Flow<List<TranscriptStep>> =
        dao.observeSteps(conversationId)
            .map { entities -> decodeStepEntities(entities) }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    fun observeRecentTranscript(
        conversationId: String,
        limit: Int = DEFAULT_TRANSCRIPT_WINDOW_SIZE,
    ): Flow<List<TranscriptStep>> =
        dao.observeRecentSteps(conversationId, limit.coerceAtLeast(20))
            .map { entities -> decodeStepEntities(entities) }
            .flowOn(Dispatchers.Default)
            .distinctUntilChanged()

    suspend fun getCachedStepCount(conversationId: String): Int =
        runCatching { dao.countSteps(conversationId) }.getOrDefault(0)

    suspend fun loadOlderTranscriptSteps(
        conversationId: String,
        beforeStepIndex: Int,
        limit: Int = DEFAULT_TRANSCRIPT_WINDOW_SIZE,
    ): Result<Boolean> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.getTranscript(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            afterStepIndex = -1,
            beforeStepIndex = beforeStepIndex,
            limit = limit,
        ).getOrThrow()
        if (response.steps.isNotEmpty()) {
            val entities = response.steps.map { step ->
                val payload = json.encodeToString(TranscriptStep.serializer(), step)
                decodedStepCache.put("$conversationId|${step.stepIndex}|${payload.hashCode()}", step)
                CachedTranscriptStepEntity(
                    conversationId = conversationId,
                    stepIndex = step.stepIndex,
                    payloadJson = payload,
                )
            }
            dao.upsertSteps(entities)
        }
        response.hasMore
    }

    private fun decodeStepEntities(
        entities: List<CachedTranscriptStepEntity>,
    ): List<TranscriptStep> = entities.mapNotNull { entity ->
        val cacheKey = "${entity.conversationId}|${entity.stepIndex}|${entity.payloadJson.hashCode()}"
        val decoded = decodedStepCache.get(cacheKey) ?: runCatching {
            json.decodeFromString(TranscriptStep.serializer(), entity.payloadJson)
        }.getOrNull()?.also { step ->
            decodedStepCache.put(cacheKey, step)
        }
        if (
            decoded != null &&
            !rehydratedTruncatedConversations.contains(entity.conversationId) &&
            (decoded.content?.contains("<truncated ") == true ||
                decoded.thinking?.contains("<truncated ") == true)
        ) {
            conversationsWithTruncatedSteps.add(entity.conversationId)
        }
        decoded
    }

    suspend fun checkHealth(baseUrl: String): Result<HealthResponse> =
        suspendRunCatching {
            val normalizedUrl = baseUrl.trim().trimEnd('/')
            api.checkHealth(normalizedUrl).getOrThrow()
        }

    suspend fun pair(
        baseUrl: String,
        pin: String,
        deviceName: String,
        profileLabel: String? = null,
    ): Result<PairExchangeResponse> = suspendRunCatching {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        api.checkHealth(normalizedUrl).getOrThrow()
        val exchange = api.exchangePin(
            baseUrl = normalizedUrl,
            pin = pin.trim(),
            deviceName = deviceName.trim(),
        ).getOrThrow()

        val previous = connectionStore.currentConfigOrNull()
        val switchingHost = previous != null &&
            (!previous.baseUrl.equals(normalizedUrl, ignoreCase = true) ||
                previous.deviceId != exchange.deviceId)
        if (switchingHost) {
            socket.disconnect()
            decodedStepCache.evictAll()
            mediaBytesCache.evictAll()
            rehydratedTruncatedConversations.clear()
            dao.clearAll()
        }

        connectionStore.saveConnection(
            baseUrl = normalizedUrl,
            accessToken = exchange.accessToken,
            hostName = exchange.hostName,
            deviceId = exchange.deviceId,
            customLabel = profileLabel,
        )
        socket.connect(normalizedUrl, exchange.accessToken)
        exchange
    }

    suspend fun switchHostProfile(profileId: String): Result<Unit> = suspendRunCatching {
        val currentId = connectionStore.currentSnapshotOrNull()?.activeProfileId
        if (currentId == profileId) {
            return@suspendRunCatching
        }
        socket.disconnect()
        decodedStepCache.evictAll()
        mediaBytesCache.evictAll()
        rehydratedTruncatedConversations.clear()
        conversationsWithTruncatedSteps.clear()
        dao.clearAll()

        val switched = connectionStore.switchProfile(profileId)
        if (switched) {
            val fresh = connectionStore.connectionFlow.first { it.activeProfileId == profileId }
            val token = fresh.accessToken
            if (!token.isNullOrBlank()) {
                socket.connect(fresh.baseUrl, token)
            }
        }
    }

    suspend fun renameHostProfile(profileId: String, newLabel: String): Result<Unit> = suspendRunCatching {
        connectionStore.renameProfile(profileId, newLabel)
    }

    suspend fun removeHostProfile(profileId: String): Result<Unit> = suspendRunCatching {
        val wasActive = connectionStore.currentSnapshotOrNull()?.activeProfileId == profileId
        if (wasActive) {
            socket.disconnect()
            decodedStepCache.evictAll()
            mediaBytesCache.evictAll()
            rehydratedTruncatedConversations.clear()
            dao.clearAll()
        }
        connectionStore.removeProfile(profileId)
        if (wasActive) {
            val next = connectionStore.connectionFlow.first()
            val token = next.accessToken
            if (!token.isNullOrBlank()) {
                socket.connect(next.baseUrl, token)
            }
        }
    }

    suspend fun updateProfileEndpoints(
        profileId: String,
        lanUrl: String? = null,
        remoteUrl: String? = null,
        useRemoteEndpoint: Boolean? = null,
    ): Result<Unit> = suspendRunCatching {
        val wasActive = connectionStore.currentSnapshotOrNull()?.activeProfileId == profileId
        connectionStore.updateProfileEndpoints(
            profileId = profileId,
            lanUrl = lanUrl,
            remoteUrl = remoteUrl,
            useRemoteEndpoint = useRemoteEndpoint,
        )
        if (wasActive) {
            val updated = connectionStore.connectionFlow.first()
            val token = updated.accessToken
            if (!token.isNullOrBlank()) {
                socket.switchEndpoint(updated.baseUrl, token)
            }
        }
    }

    suspend fun startSocket(): Result<Unit> = suspendRunCatching {
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank()) {
            socket.connect(config.baseUrl, token)
        }
    }

    fun pauseSocketForBackground() {
        socket.pauseForBackground()
    }

    fun resumeSocketFromBackground() {
        socket.resumeFromBackground()
    }

    suspend fun logout(): Result<Unit> = suspendRunCatching {
        socket.disconnect()
        connectionStore.clearToken()
        decodedStepCache.evictAll()
        mediaBytesCache.evictAll()
        rehydratedTruncatedConversations.clear()
        conversationsWithTruncatedSteps.clear()
        dao.clearAll()
        val next = connectionStore.connectionFlow.first()
        val nextToken = next.accessToken
        if (!nextToken.isNullOrBlank()) {
            socket.connect(next.baseUrl, nextToken)
        }
    }

    suspend fun switchBaseUrl(newBaseUrl: String): Result<Unit> = suspendRunCatching {
        val normalized = newBaseUrl.trim().trimEnd('/')
        connectionStore.updateBaseUrl(normalized)
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank()) {
            socket.switchEndpoint(normalized, token)
        } else {
            socket.disconnect()
        }
    }

    suspend fun refreshProjects(): Result<List<ProjectItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.fetchProjects(baseUrl, token).getOrThrow()
        val nowMs = System.currentTimeMillis()
        dao.replaceProjects(response.projects.map { it.toEntity(nowMs) })
        response.projects
    }

    suspend fun updateProject(
        projectId: String,
        pinned: Boolean? = null,
        starred: Boolean? = null,
    ): Result<ProjectItem> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val previous = dao.getProject(projectId)
        if (previous != null) {
            dao.upsertProject(
                previous.copy(
                    pinned = pinned ?: previous.pinned,
                    starred = starred ?: previous.starred,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
        try {
            val updated = api.updateProject(
                baseUrl = baseUrl,
                accessToken = token,
                projectId = projectId,
                body = UpdateProjectRequest(pinned = pinned, starred = starred),
            ).getOrThrow()
            dao.upsertProject(updated.toEntity(System.currentTimeMillis()))
            updated
        } catch (err: Throwable) {
            if (previous != null) {
                runCatching { dao.upsertProject(previous) }
            }
            throw err
        }
    }

    suspend fun refreshConversations(
        projectId: String? = null,
        includeArchived: Boolean = false,
        pageSize: Int = 100,
        pageToken: String? = null,
    ): Result<List<ConversationSummary>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val response = api.listConversations(
            baseUrl = baseUrl,
            accessToken = token,
            projectId = projectId,
            includeArchived = includeArchived,
            pageSize = pageSize,
            pageToken = pageToken,
        ).getOrThrow()
        val entities = response.conversations.map { it.toEntity() }
        val isCompleteActiveSnapshot =
            response.isCompleteSnapshot &&
                projectId == null &&
                !includeArchived &&
                pageToken == null &&
                response.nextPageToken == null
        if (isCompleteActiveSnapshot) {
            dao.reconcileActiveConversations(entities)
            val nowMs = System.currentTimeMillis()
            val lastPrune = lastTranscriptPruneAtMs.get()
            if (nowMs - lastPrune >= PRUNE_TRANSCRIPTS_INTERVAL_MS &&
                lastTranscriptPruneAtMs.compareAndSet(lastPrune, nowMs)
            ) {
                runCatching { dao.pruneStaleTranscriptSteps(MAX_CACHED_TRANSCRIPT_CONVERSATIONS) }
            }
        } else {
            dao.upsertConversations(entities)
        }
        response.conversations
    }

    suspend fun refreshConversation(
        conversationId: String,
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val fresh = api.getConversation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
        ).getOrThrow()
        dao.upsertConversation(fresh.toEntity())
        fresh
    }

    suspend fun refreshTranscript(
        conversationId: String,
        limit: Int? = null,
        forceFull: Boolean = false,
    ): Result<List<TranscriptStep>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val needsTruncatedSelfHeal = !forceFull &&
            conversationsWithTruncatedSteps.remove(conversationId) &&
            !rehydratedTruncatedConversations.contains(conversationId)
        val maxCached = if (forceFull || needsTruncatedSelfHeal) null else dao.maxStepIndex(conversationId)
        // Re-check tail step (maxCached - 1) so in-place RUNNING -> DONE updates are never missed
        val afterStepIndex = if (maxCached != null) {
            (maxCached - 1).coerceAtLeast(-1)
        } else {
            -1
        }
        val response = api.getTranscript(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            afterStepIndex = afterStepIndex,
            limit = limit,
        ).getOrThrow()
        if (needsTruncatedSelfHeal) {
            rehydratedTruncatedConversations.add(conversationId)
        }
        if (response.steps.isNotEmpty()) {
            val entities = response.steps.map { step ->
                val payload = json.encodeToString(TranscriptStep.serializer(), step)
                decodedStepCache.put("$conversationId|${step.stepIndex}|${payload.hashCode()}", step)
                CachedTranscriptStepEntity(
                    conversationId = conversationId,
                    stepIndex = step.stepIndex,
                    payloadJson = payload,
                )
            }
            dao.upsertSteps(entities)
            val maxIndex = response.steps.maxOf { it.stepIndex }
            socket.advanceStepCursor(conversationId, maxIndex)
        } else if (maxCached != null) {
            socket.advanceStepCursor(conversationId, maxCached)
        }
        response.steps
    }

    suspend fun createConversation(
        engine: EngineKind = EngineKind.LIVE_AGY2,
        projectId: String? = null,
        title: String? = null,
        model: String? = null,
        effort: String? = null,
        permissionMode: PermissionMode? = null,
        prompt: String? = null,
        attachmentIds: List<String> = emptyList(),
        quotes: List<StepQuoteInput> = emptyList(),
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val created = api.createConversation(
            baseUrl = baseUrl,
            accessToken = token,
            body = CreateConversationRequest(
                engine = engine,
                projectId = projectId,
                title = title,
                model = model,
                effort = effort,
                permissionMode = permissionMode,
                prompt = prompt,
                attachmentIds = attachmentIds,
                quotes = quotes,
            ),
        ).getOrThrow()
        dao.upsertConversation(created.toEntity())
        created
    }

    suspend fun sendMessage(
        conversationId: String,
        content: String,
        model: String? = null,
        effort: String? = null,
        attachmentIds: List<String> = emptyList(),
        deliveryMode: String? = null,
        delaySeconds: Int? = null,
        quotes: List<StepQuoteInput> = emptyList(),
    ): Result<SendMessageResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.sendMessage(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            body = SendMessageRequest(
                content = content,
                model = model,
                effort = effort,
                attachmentIds = attachmentIds,
                deliveryMode = deliveryMode,
                delaySeconds = delaySeconds,
                quotes = quotes,
            ),
        ).getOrThrow()
    }

    suspend fun listQueue(conversationId: String): Result<List<QueuedMessageItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listQueue(baseUrl, token, conversationId).getOrThrow().items
    }

    suspend fun sendQueuedNow(conversationId: String, itemId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.sendQueuedNow(baseUrl, token, conversationId, itemId).getOrThrow()
    }

    suspend fun updateQueuedItem(
        conversationId: String,
        itemId: String,
        content: String,
    ): Result<QueuedMessageItem> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.updateQueuedItem(baseUrl, token, conversationId, itemId, content).getOrThrow()
    }

    suspend fun cancelQueuedItem(conversationId: String, itemId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.cancelQueuedItem(baseUrl, token, conversationId, itemId).getOrThrow()
    }

    suspend fun setPermissionMode(
        conversationId: String,
        mode: PermissionMode,
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val updated = api.setPermissionMode(baseUrl, token, conversationId, mode).getOrThrow()
        dao.upsertConversation(updated.toEntity())
        updated
    }

    suspend fun rollbackToStep(
        conversationId: String,
        targetStepIndex: Int,
    ): Result<RollbackResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val res = api.rollbackToStep(baseUrl, token, conversationId, targetStepIndex).getOrThrow()
        val entities = res.steps.map { step ->
            val payload = json.encodeToString(TranscriptStep.serializer(), step)
            decodedStepCache.put("$conversationId|${step.stepIndex}|${payload.hashCode()}", step)
            CachedTranscriptStepEntity(
                conversationId = conversationId,
                stepIndex = step.stepIndex,
                payloadJson = payload,
            )
        }
        dao.replaceStepsForConversation(conversationId, entities)
        val maxIdx = res.steps.maxOfOrNull { it.stepIndex } ?: -1
        socket.resetStepCursor(conversationId, maxIdx)
        res
    }

    suspend fun getConversationMediaBytes(
        conversationId: String,
        mediaId: String,
    ): Result<Pair<String, ByteArray>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val cacheKey = "$baseUrl|$conversationId|$mediaId"
        mediaBytesCache.get(cacheKey)?.let { return@suspendRunCatching it }
        val fetched = api.getConversationMedia(baseUrl, token, conversationId, mediaId).getOrThrow()
        mediaBytesCache.put(cacheKey, fetched)
        fetched
    }

    suspend fun getProjectFileRawBytes(
        projectId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val cacheKey = "$baseUrl|proj|$projectId|$path"
        mediaBytesCache.get(cacheKey)?.let { return@suspendRunCatching it }
        val fetched = api.getProjectFileRaw(baseUrl, token, projectId, path).getOrThrow()
        mediaBytesCache.put(cacheKey, fetched)
        fetched
    }

    suspend fun updateConversation(
        conversationId: String,
        title: String? = null,
        pinned: Boolean? = null,
        starred: Boolean? = null,
        archived: Boolean? = null,
    ): Result<ConversationSummary> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val updated = api.updateConversation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            body = UpdateConversationRequest(
                title = title,
                pinned = pinned,
                starred = starred,
                archived = archived,
            ),
        ).getOrThrow()
        dao.upsertConversation(updated.toEntity())
        updated
    }

    suspend fun deleteConversation(conversationId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.deleteConversation(baseUrl, token, conversationId).getOrThrow()
        socket.unsubscribe(conversationId)
        dao.deleteStepsForConversation(conversationId)
        dao.deleteConversation(conversationId)
    }

    suspend fun getOverview(conversationId: String): Result<ConversationOverview> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getOverview(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun getArtifactContent(
        conversationId: String,
        path: String,
    ): Result<Pair<String, ByteArray>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getArtifactContent(baseUrl, token, conversationId, path).getOrThrow()
    }

    suspend fun getSubagentDetail(
        conversationId: String,
        subagentConversationId: String,
    ): Result<SubagentDetailResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getSubagentDetail(baseUrl, token, conversationId, subagentConversationId).getOrThrow()
    }

    suspend fun getAkagiRooms(): Result<AkagiRoomsSnapshot> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getAkagiRooms(baseUrl, token).getOrThrow()
    }

    suspend fun summonAkagi(
        roomId: String,
        name: String? = null,
    ): Result<AkagiSummonResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.summonAkagi(
            baseUrl = baseUrl,
            accessToken = token,
            roomId = roomId,
            body = AkagiSummonRequest(name = name),
        ).getOrThrow()
    }

    suspend fun listModels(forceRefresh: Boolean = false): Result<List<ModelOption>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listModels(baseUrl, token, forceRefresh = forceRefresh).getOrThrow().models
    }

    suspend fun getQuota(): Result<QuotaSnapshot> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getQuota(baseUrl, token).getOrThrow()
    }

    suspend fun getStatus(): Result<HostStatus> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getStatus(baseUrl, token).getOrThrow()
    }

    suspend fun listDevices(): Result<List<PairedDevice>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listDevices(baseUrl, token).getOrThrow().devices
    }

    suspend fun revokeDevice(deviceId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.revokeDevice(baseUrl, token, deviceId).getOrThrow()
    }

    suspend fun uploadFile(
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): Result<StagedUpload> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.uploadFile(baseUrl, token, fileName, mimeType, bytes).getOrThrow()
    }

    suspend fun uploadFromUri(
        context: Context,
        uri: Uri,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
    ): Result<StagedUpload> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        val resolver = context.applicationContext.contentResolver
        api.uploadStream(
            baseUrl = baseUrl,
            accessToken = token,
            fileName = fileName,
            mimeType = mimeType,
            contentLength = sizeBytes,
            openStream = { resolver.openInputStream(uri) },
        ).getOrThrow()
    }

    suspend fun cancelTurn(conversationId: String): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.cancelTurn(baseUrl, token, conversationId).getOrThrow()
    }

    suspend fun respondToPermission(
        conversationId: String,
        requestId: String,
        decision: String,
    ): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToPermission(baseUrl, token, conversationId, requestId, decision).getOrThrow()
    }

    suspend fun respondToElicitation(
        conversationId: String,
        requestId: String,
        answers: Map<String, JsonElement>,
    ): Result<Unit> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.respondToElicitation(
            baseUrl = baseUrl,
            accessToken = token,
            conversationId = conversationId,
            requestId = requestId,
            body = ElicitationAnswerRequest(answers = answers),
        ).getOrThrow()
    }

    suspend fun listAutomations(): Result<List<AutomationItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listAutomations(baseUrl, token).getOrThrow().automations
    }

    suspend fun setAutomationEnabled(
        automationId: String,
        enabled: Boolean,
    ): Result<AutomationItem> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.setAutomationEnabled(baseUrl, token, automationId, enabled).getOrThrow()
    }

    suspend fun listPlugins(): Result<List<PluginItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listPlugins(baseUrl, token).getOrThrow().plugins
    }

    suspend fun listCrowdControlRuns(): Result<List<CrowdControlRunItem>> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listCrowdControlRuns(baseUrl, token).getOrThrow().runs
    }

    suspend fun listProjectFiles(
        projectId: String,
        path: String = "",
    ): Result<WorkspaceFilesResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.listProjectFiles(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun readProjectFile(
        projectId: String,
        path: String,
    ): Result<WorkspaceFileContent> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.readProjectFile(baseUrl, token, projectId, path).getOrThrow()
    }

    suspend fun getProjectDiff(projectId: String): Result<ProjectDiffResponse> = suspendRunCatching {
        val (baseUrl, token) = requireCredentials()
        api.getProjectDiff(baseUrl, token, projectId).getOrThrow()
    }

    suspend fun watchConversation(conversationId: String): Result<Unit> = suspendRunCatching {
        val maxCached = dao.maxStepIndex(conversationId)
        val lastStepIndex = if (maxCached != null) (maxCached - 1).coerceAtLeast(-1) else -1
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken
        if (!token.isNullOrBlank() && socket.connectionState.value == SocketState.DISCONNECTED) {
            socket.connect(config.baseUrl, token)
        }
        socket.subscribe(conversationId, lastStepIndex)
    }

    fun unwatchConversation(conversationId: String) {
        socket.unsubscribe(conversationId)
    }

    /**
     * Leading-edge SQLite write drainer: persists a single live arriving step immediately
     * (0 ms added latency), then coalesces rapid burst replays into a single 35 ms transaction.
     */
    private suspend fun drainStepWriteBatches() {
        val batch = ArrayList<CachedTranscriptStepEntity>(32)
        while (true) {
            val first = pendingStepWrites.receive()
            batch.clear()
            batch.add(first)
            // Drain any immediately ready items without sleeping first
            while (batch.size < MAX_STEP_BATCH_SIZE) {
                val ready = pendingStepWrites.tryReceive().getOrNull() ?: break
                batch.add(ready)
            }
            // Only apply burst-coalescing delay when multiple steps are already arriving back-to-back
            if (batch.size > 1 && batch.size < MAX_STEP_BATCH_SIZE) {
                delay(STEP_BATCH_WINDOW_MS)
                while (batch.size < MAX_STEP_BATCH_SIZE) {
                    val next = pendingStepWrites.tryReceive().getOrNull() ?: break
                    batch.add(next)
                }
            }
            runCatching {
                dao.upsertSteps(batch.toList())
            }
        }
    }

    private suspend fun handleIncomingFrame(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.TranscriptStepFrame -> {
                runCatching {
                    val payload = json.encodeToString(TranscriptStep.serializer(), frame.step)
                    decodedStepCache.put(
                        "${frame.conversationId}|${frame.step.stepIndex}|${payload.hashCode()}",
                        frame.step,
                    )
                    pendingStepWrites.trySend(
                        CachedTranscriptStepEntity(
                            conversationId = frame.conversationId,
                            stepIndex = frame.step.stepIndex,
                            payloadJson = payload,
                        ),
                    )
                }
            }

            is ServerFrame.TranscriptResetFrame -> {
                runCatching {
                    val entities = frame.steps.map { step ->
                        val payload = json.encodeToString(TranscriptStep.serializer(), step)
                        decodedStepCache.put(
                            "${frame.conversationId}|${step.stepIndex}|${payload.hashCode()}",
                            step,
                        )
                        CachedTranscriptStepEntity(
                            conversationId = frame.conversationId,
                            stepIndex = step.stepIndex,
                            payloadJson = payload,
                        )
                    }
                    dao.replaceStepsForConversation(frame.conversationId, entities)
                    socket.resetStepCursor(frame.conversationId, frame.latestStepIndex, frame.seq)
                }
            }

            is ServerFrame.ConversationStateFrame -> {
                runCatching {
                    dao.updateConversationState(
                        id = frame.conversationId,
                        runState = frame.runState.toWireValue(),
                        activityPhase = frame.activityPhase?.toWireValue(),
                        activeBackgroundTaskCount = frame.activeBackgroundTaskCount,
                        awaitingDesktopInput = frame.awaitingDesktopInput,
                        title = frame.title,
                        updatedAtIso = frame.updatedAt,
                        updatedAtMs = parseIsoMillis(frame.updatedAt),
                    )
                }
            }

            is ServerFrame.ConversationsDeltaFrame -> {
                runCatching {
                    dao.applyConversationsDelta(
                        upserted = frame.upserted.map { it.toEntity() },
                        deletedIds = frame.deletedIds,
                    )
                }
            }

            is ServerFrame.ProjectsUpdatedFrame -> {
                runCatching {
                    val nowMs = System.currentTimeMillis()
                    dao.replaceProjects(frame.projects.map { it.toEntity(nowMs) })
                }
            }

            is ServerFrame.SubscribeAckFrame -> {
                if (frame.truncated) {
                    // Replay ring overflowed during a long disconnect — trigger delta REST catch-up
                    scope.launch {
                        refreshTranscript(frame.conversationId)
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun requireCredentials(): Pair<String, String> {
        val config = connectionStore.currentConfigOrNull() ?: connectionStore.connectionFlow.first()
        val token = config.accessToken?.takeIf { it.isNotBlank() }
            ?: throw BridgeApiException(
                statusCode = 401,
                errorCode = "UNAUTHORIZED",
                message = "Device is not paired with a bridge host.",
            )
        return config.baseUrl to token
    }

    private fun ProjectItem.toEntity(updatedAtMs: Long): CachedProjectEntity =
        CachedProjectEntity(
            id = id,
            name = name,
            primaryFolder = folders.firstOrNull(),
            foldersJson = json.encodeToString(stringListSerializer, folders),
            isWorkspaceOnly = isWorkspaceOnly,
            pinned = pinned,
            starred = starred,
            updatedAtMs = updatedAtMs,
        )

    private fun CachedProjectEntity.toDomain(): ProjectItem {
        val decodedFolders = runCatching {
            json.decodeFromString(stringListSerializer, foldersJson)
        }.getOrNull().orEmpty().ifEmpty {
            listOfNotNull(primaryFolder)
        }
        return ProjectItem(
            id = id,
            name = name,
            folders = decodedFolders,
            isWorkspaceOnly = isWorkspaceOnly,
            pinned = pinned,
            starred = starred,
        )
    }

    private fun ConversationSummary.toEntity(): CachedConversationEntity =
        CachedConversationEntity(
            id = id,
            engine = engine.toWireValue(),
            projectId = projectId,
            title = title,
            summary = summary,
            runState = runState.toWireValue(),
            activityPhase = activityPhase?.toWireValue(),
            activeBackgroundTaskCount = activeBackgroundTaskCount,
            activeSubagentCount = activeSubagentCount,
            awaitingDesktopInput = awaitingDesktopInput,
            pinned = pinned,
            starred = starred,
            archived = archived,
            createdAtIso = createdAt,
            updatedAtIso = updatedAt,
            updatedAtMs = parseIsoMillis(updatedAt),
        )

    private fun CachedConversationEntity.toDomain(): ConversationSummary {
        val engineKind = engine.toEngineKind()
        val capabilities = if (engineKind == EngineKind.ACP) {
            EngineCapabilities(
                tokenStreaming = true,
                canApproveTools = true,
                canAnswerQuestions = true,
                canCancelTurn = true,
                canSteerTurn = true,
            )
        } else {
            EngineCapabilities()
        }
        return ConversationSummary(
            id = id,
            engine = engineKind,
            projectId = projectId,
            title = title,
            summary = summary,
            runState = runState.toRunState(),
            activityPhase = activityPhase?.toActivityPhase(),
            activeBackgroundTaskCount = activeBackgroundTaskCount,
            activeSubagentCount = activeSubagentCount,
            awaitingDesktopInput = awaitingDesktopInput,
            pinned = pinned,
            starred = starred,
            archived = archived,
            createdAt = createdAtIso,
            updatedAt = updatedAtIso,
            capabilities = capabilities,
        )
    }

    private fun parseIsoMillis(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    private fun EngineKind.toWireValue(): String = when (this) {
        EngineKind.LIVE_AGY2 -> "live_agy2"
        EngineKind.ACP -> "acp"
    }

    private fun String.toEngineKind(): EngineKind = when (this) {
        "acp", "ACP" -> EngineKind.ACP
        else -> EngineKind.LIVE_AGY2
    }

    private fun RunState.toWireValue(): String = when (this) {
        RunState.IDLE -> "RUN_STATE_IDLE"
        RunState.RUNNING -> "RUN_STATE_RUNNING"
        RunState.CANCELLING -> "RUN_STATE_CANCELLING"
    }

    private fun String.toRunState(): RunState = when (this) {
        "RUN_STATE_RUNNING", "RUNNING" -> RunState.RUNNING
        "RUN_STATE_CANCELLING", "CANCELLING" -> RunState.CANCELLING
        else -> RunState.IDLE
    }

    private fun ActivityPhase.toWireValue(): String = when (this) {
        ActivityPhase.FOREGROUND_BUSY -> "foreground_busy"
        ActivityPhase.BACKGROUND_ONLY -> "background_only"
        ActivityPhase.IDLE -> "idle"
    }

    private fun String.toActivityPhase(): ActivityPhase = when (this.lowercase()) {
        "foreground_busy" -> ActivityPhase.FOREGROUND_BUSY
        "background_only" -> ActivityPhase.BACKGROUND_ONLY
        else -> ActivityPhase.IDLE
    }

    private companion object {
        const val STEP_BATCH_WINDOW_MS = 35L
        const val MAX_STEP_BATCH_SIZE = 128
        const val MAX_CACHED_TRANSCRIPT_CONVERSATIONS = 80
        const val PRUNE_TRANSCRIPTS_INTERVAL_MS = 10L * 60L * 1000L
        const val DEFAULT_TRANSCRIPT_WINDOW_SIZE = 80
    }
}
