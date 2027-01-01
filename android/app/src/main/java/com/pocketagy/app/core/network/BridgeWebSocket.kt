package com.pocketagy.app.core.network

import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.decodeServerFrame
import com.pocketagy.app.core.model.encodePing
import com.pocketagy.app.core.model.encodeSubscribe
import com.pocketagy.app.core.model.encodeSubscribeGlobal
import com.pocketagy.app.core.model.encodeUnsubscribe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

enum class SocketState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    AUTH_ERROR,
}

/**
 * Cursor-resumable WebSocket client for `/ws` on the Pocket Agy bridge.
 *
 * Key properties:
 * - Strictly ordered FIFO frame delivery via a single unbounded Channel drained by one coroutine.
 * - Tracks highest seen `seq` across ALL sequenced frame types (live + ACP) and `stepIndex` per conversation.
 * - Subscribes to global host sync (`subscribe_global`) on every open so Desktop changes push in real time.
 * - Supports instant network-recovery reconnects, background pause/resume, and endpoint switching without dropping subscriptions.
 */
class BridgeWebSocket(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val inboundChannel = Channel<ServerFrame>(Channel.UNLIMITED)
    private val _frames = MutableSharedFlow<ServerFrame>(extraBufferCapacity = 256)
    val frames: SharedFlow<ServerFrame> = _frames.asSharedFlow()

    private val _connectionState = MutableStateFlow(SocketState.DISCONNECTED)
    val connectionState: StateFlow<SocketState> = _connectionState.asStateFlow()

    private val activeSubscriptions = linkedSetOf<String>()
    private val lastSeqByConversation = mutableMapOf<String, Long>()
    private val lastStepIndexByConversation = mutableMapOf<String, Int>()

    private var activeWebSocket: WebSocket? = null
    private var currentBaseUrl: String? = null
    private var currentToken: String? = null
    private var shouldReconnect: Boolean = false
    private var isBackgroundPaused: Boolean = false
    private var reconnectAttempt: Int = 0
    private var reconnectJob: Job? = null

    init {
        scope.launch {
            for (frame in inboundChannel) {
                _frames.emit(frame)
            }
        }
    }

    fun connect(baseUrl: String, token: String) {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        if (normalizedUrl.isEmpty() || token.isBlank()) {
            return
        }

        synchronized(lock) {
            isBackgroundPaused = false
            if (
                currentBaseUrl == normalizedUrl &&
                currentToken == token &&
                activeWebSocket != null &&
                (_connectionState.value == SocketState.CONNECTED ||
                    _connectionState.value == SocketState.CONNECTING)
            ) {
                return
            }

            reconnectJob?.cancel()
            reconnectJob = null
            activeWebSocket?.close(NORMAL_CLOSE_CODE, "reconnecting")
            activeWebSocket = null

            val endpointChanged = currentBaseUrl != null && currentBaseUrl != normalizedUrl
            if (endpointChanged) {
                lastSeqByConversation.clear()
            }

            currentBaseUrl = normalizedUrl
            currentToken = token
            shouldReconnect = true
            reconnectAttempt = 0
            openSocketLocked()
        }
    }

    /**
     * Switches host endpoint (e.g. LAN <-> Remote) while preserving active conversation
     * subscriptions and step cursors so the open chat immediately resumes streaming.
     */
    fun switchEndpoint(baseUrl: String, token: String) {
        connect(baseUrl, token)
    }

    fun disconnect() {
        synchronized(lock) {
            shouldReconnect = false
            isBackgroundPaused = false
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            activeWebSocket?.close(NORMAL_CLOSE_CODE, "client_disconnect")
            activeWebSocket = null
            currentBaseUrl = null
            currentToken = null
            activeSubscriptions.clear()
            lastSeqByConversation.clear()
            lastStepIndexByConversation.clear()
            _connectionState.value = SocketState.DISCONNECTED
        }
    }

    /**
     * Cleanly closes the WebSocket while the app is backgrounded without discarding
     * active subscriptions or cursors so foreground resume reconnects cleanly.
     */
    fun pauseForBackground() {
        synchronized(lock) {
            isBackgroundPaused = true
            reconnectJob?.cancel()
            reconnectJob = null
            activeWebSocket?.close(NORMAL_CLOSE_CODE, "background_pause")
            activeWebSocket = null
            if (_connectionState.value != SocketState.AUTH_ERROR) {
                _connectionState.value = SocketState.DISCONNECTED
            }
        }
    }

    fun resumeFromBackground() {
        synchronized(lock) {
            isBackgroundPaused = false
            if (!shouldReconnect || currentBaseUrl == null || currentToken == null) {
                return
            }
            if (
                activeWebSocket != null &&
                (_connectionState.value == SocketState.CONNECTED ||
                    _connectionState.value == SocketState.CONNECTING)
            ) {
                return
            }
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectAttempt = 0
            openSocketLocked()
        }
    }

    /**
     * Cancels exponential backoff and immediately attempts reconnect when OS connectivity
     * transitions online or switches networks (Wi-Fi <-> cellular).
     */
    fun onNetworkAvailable() {
        synchronized(lock) {
            if (!shouldReconnect || isBackgroundPaused) {
                return
            }
            if (currentBaseUrl == null || currentToken == null) {
                return
            }
            if (_connectionState.value == SocketState.CONNECTED) {
                return
            }
            reconnectJob?.cancel()
            reconnectJob = null
            activeWebSocket?.cancel()
            activeWebSocket = null
            reconnectAttempt = 0
            openSocketLocked()
        }
    }

    fun advanceStepCursor(conversationId: String, stepIndex: Int) {
        if (stepIndex < 0) return
        synchronized(lock) {
            val previous = lastStepIndexByConversation[conversationId]
            if (previous == null || stepIndex > previous) {
                lastStepIndexByConversation[conversationId] = stepIndex
            }
        }
    }

    /**
     * Resets the tracked step cursor (used after ACP rollback / `transcript.reset`) so
     * subsequent reconnects never stay stuck at a pre-rollback high watermark.
     */
    fun resetStepCursor(
        conversationId: String,
        latestStepIndex: Int,
        seq: Long? = null,
    ) {
        synchronized(lock) {
            lastStepIndexByConversation[conversationId] = latestStepIndex.coerceAtLeast(-1)
            if (seq != null && seq >= 0L) {
                recordSeqLocked(conversationId, seq)
            }
        }
    }

    internal fun trackedStepCursor(conversationId: String): Int? = synchronized(lock) {
        lastStepIndexByConversation[conversationId]
    }

    internal fun trackedSeq(conversationId: String): Long? = synchronized(lock) {
        lastSeqByConversation[conversationId]
    }

    fun subscribe(conversationId: String, lastStepIndex: Int? = null) {
        synchronized(lock) {
            val alreadySubscribed = activeSubscriptions.contains(conversationId)
            activeSubscriptions.add(conversationId)
            if (lastStepIndex != null) {
                val previous = lastStepIndexByConversation[conversationId]
                lastStepIndexByConversation[conversationId] =
                    if (previous != null) maxOf(previous, lastStepIndex) else lastStepIndex
            }
            val effectiveStep = lastStepIndexByConversation[conversationId] ?: lastStepIndex
            val effectiveSeq = lastSeqByConversation[conversationId]
            val ws = activeWebSocket
            if (ws != null && _connectionState.value == SocketState.CONNECTED && !alreadySubscribed) {
                ws.send(
                    encodeSubscribe(
                        conversationId = conversationId,
                        lastSeq = effectiveSeq,
                        lastStepIndex = effectiveStep,
                    ),
                )
            }
        }
    }

    fun unsubscribe(conversationId: String) {
        synchronized(lock) {
            activeSubscriptions.remove(conversationId)
            val ws = activeWebSocket
            if (ws != null && _connectionState.value == SocketState.CONNECTED) {
                ws.send(encodeUnsubscribe(conversationId))
            }
        }
    }

    private fun openSocketLocked() {
        val baseUrl = currentBaseUrl ?: return
        val token = currentToken ?: return
        val wsUrl = runCatching { buildWsUrl(baseUrl) }.getOrNull() ?: run {
            _connectionState.value = SocketState.DISCONNECTED
            return
        }

        _connectionState.value = SocketState.CONNECTING
        val request = Request.Builder()
            .url(wsUrl)
            .header("Authorization", "Bearer $token")
            .build()

        activeWebSocket = httpClient.newWebSocket(request, socketListener)
    }

    private fun buildWsUrl(baseUrl: String): String {
        val httpUrlString = baseUrl.trim().trimEnd('/').toHttpUrl()
            .newBuilder()
            .addPathSegment("ws")
            .build()
            .toString()
        return when {
            httpUrlString.startsWith("https://") -> "wss://" + httpUrlString.removePrefix("https://")
            httpUrlString.startsWith("http://") -> "ws://" + httpUrlString.removePrefix("http://")
            else -> httpUrlString
        }
    }

    private fun scheduleReconnectLocked() {
        if (!shouldReconnect || isBackgroundPaused || reconnectJob?.isActive == true) {
            return
        }
        val delayMs = reconnectPolicy.nextDelayMs(reconnectAttempt)
        reconnectAttempt += 1
        reconnectJob = scope.launch {
            delay(delayMs)
            synchronized(lock) {
                if (
                    shouldReconnect &&
                    !isBackgroundPaused &&
                    activeWebSocket == null &&
                    currentBaseUrl != null &&
                    currentToken != null
                ) {
                    openSocketLocked()
                }
            }
        }
    }

    private fun handleTerminalClose(webSocket: WebSocket, code: Int) {
        synchronized(lock) {
            if (activeWebSocket !== webSocket) {
                return
            }
            activeWebSocket = null

            if (code == AUTH_CLOSE_CODE) {
                shouldReconnect = false
                _connectionState.value = SocketState.AUTH_ERROR
            } else if (shouldReconnect && !isBackgroundPaused) {
                _connectionState.value = SocketState.DISCONNECTED
                scheduleReconnectLocked()
            } else {
                _connectionState.value = SocketState.DISCONNECTED
            }
        }
    }

    private fun recordSeqLocked(conversationId: String, seq: Long) {
        val prevSeq = lastSeqByConversation[conversationId] ?: 0L
        if (seq > prevSeq) {
            lastSeqByConversation[conversationId] = seq
        }
    }

    private val socketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            synchronized(lock) {
                if (activeWebSocket !== webSocket) {
                    webSocket.close(NORMAL_CLOSE_CODE, "stale")
                    return
                }
                reconnectAttempt = 0
                reconnectJob?.cancel()
                reconnectJob = null
                _connectionState.value = SocketState.CONNECTED

                // Subscribe to global host changes (sidebar deltas, projects, quota)
                webSocket.send(encodeSubscribeGlobal())
                // Trigger an immediate RTT-compensated ping/pong for Host <-> Android clock sync
                webSocket.send(encodePing(System.currentTimeMillis()))

                for (convId in activeSubscriptions) {
                    webSocket.send(
                        encodeSubscribe(
                            conversationId = convId,
                            lastSeq = lastSeqByConversation[convId],
                            lastStepIndex = lastStepIndexByConversation[convId],
                        ),
                    )
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = decodeServerFrame(json, text) ?: return
            synchronized(lock) {
                if (activeWebSocket !== webSocket) {
                    return
                }
                when (frame) {
                    is ServerFrame.TranscriptStepFrame -> {
                        recordSeqLocked(frame.conversationId, frame.seq)
                        val prevStep = lastStepIndexByConversation[frame.conversationId]
                        if (prevStep == null || frame.step.stepIndex > prevStep) {
                            lastStepIndexByConversation[frame.conversationId] = frame.step.stepIndex
                        }
                    }

                    is ServerFrame.TranscriptResetFrame -> {
                        recordSeqLocked(frame.conversationId, frame.seq)
                        lastStepIndexByConversation[frame.conversationId] =
                            frame.latestStepIndex.coerceAtLeast(-1)
                    }

                    is ServerFrame.ConversationQueueUpdatedFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.ConversationStateFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.AcpDeltaFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.AcpToolCallFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.AcpTurnSnapshotFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.AcpPermissionRequestFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.AcpElicitationRequestFrame ->
                        recordSeqLocked(frame.conversationId, frame.seq)

                    is ServerFrame.SubscribeAckFrame ->
                        recordSeqLocked(frame.conversationId, frame.lastSeq)

                    else -> Unit
                }
            }

            inboundChannel.trySend(frame)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
            handleTerminalClose(webSocket, code)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            handleTerminalClose(webSocket, code)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val closeCode = if (response?.code == 401) AUTH_CLOSE_CODE else -1
            handleTerminalClose(webSocket, closeCode)
        }
    }

    private companion object {
        const val NORMAL_CLOSE_CODE = 1000
        const val AUTH_CLOSE_CODE = 4001
    }
}
