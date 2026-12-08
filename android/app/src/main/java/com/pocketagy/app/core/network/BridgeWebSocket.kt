package com.pocketagy.app.core.network

import com.pocketagy.app.core.model.ServerFrame
import com.pocketagy.app.core.model.decodeServerFrame
import com.pocketagy.app.core.model.encodePing
import com.pocketagy.app.core.model.encodeSubscribe
import com.pocketagy.app.core.model.encodeUnsubscribe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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
 * Tracks highest seen `stepIndex` and `seq` per subscribed conversation so missed
 * transcript steps are automatically replayed after reconnect.
 */
class BridgeWebSocket(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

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
    private var reconnectAttempt: Int = 0
    private var pingJob: Job? = null
    private var reconnectJob: Job? = null

    fun connect(baseUrl: String, token: String) {
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        if (normalizedUrl.isEmpty() || token.isBlank()) {
            return
        }

        synchronized(lock) {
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
            pingJob?.cancel()
            pingJob = null
            activeWebSocket?.close(NORMAL_CLOSE_CODE, "reconnecting")
            activeWebSocket = null

            currentBaseUrl = normalizedUrl
            currentToken = token
            shouldReconnect = true
            reconnectAttempt = 0
            openSocketLocked()
        }
    }

    fun disconnect() {
        synchronized(lock) {
            shouldReconnect = false
            reconnectAttempt = 0
            reconnectJob?.cancel()
            reconnectJob = null
            pingJob?.cancel()
            pingJob = null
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

    fun subscribe(conversationId: String, lastStepIndex: Int? = null) {
        synchronized(lock) {
            activeSubscriptions.add(conversationId)
            if (lastStepIndex != null) {
                val previous = lastStepIndexByConversation[conversationId]
                lastStepIndexByConversation[conversationId] =
                    if (previous != null) maxOf(previous, lastStepIndex) else lastStepIndex
            }
            val effectiveStep = lastStepIndexByConversation[conversationId] ?: lastStepIndex
            val effectiveSeq = lastSeqByConversation[conversationId]
            val ws = activeWebSocket
            if (ws != null && _connectionState.value == SocketState.CONNECTED) {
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

    private fun startPingLoopLocked(ws: WebSocket) {
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                delay(PING_INTERVAL_MS)
                val sent = synchronized(lock) {
                    if (activeWebSocket === ws && _connectionState.value == SocketState.CONNECTED) {
                        ws.send(encodePing(System.currentTimeMillis()))
                    } else {
                        false
                    }
                }
                if (!sent) {
                    break
                }
            }
        }
    }

    private fun scheduleReconnectLocked() {
        if (!shouldReconnect || reconnectJob?.isActive == true) {
            return
        }
        val delayMs = reconnectPolicy.nextDelayMs(reconnectAttempt)
        reconnectAttempt += 1
        reconnectJob = scope.launch {
            delay(delayMs)
            synchronized(lock) {
                if (shouldReconnect && activeWebSocket == null && currentBaseUrl != null && currentToken != null) {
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
            pingJob?.cancel()
            pingJob = null

            if (code == AUTH_CLOSE_CODE) {
                shouldReconnect = false
                _connectionState.value = SocketState.AUTH_ERROR
            } else if (shouldReconnect) {
                _connectionState.value = SocketState.DISCONNECTED
                scheduleReconnectLocked()
            } else {
                _connectionState.value = SocketState.DISCONNECTED
            }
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
                startPingLoopLocked(webSocket)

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
                        val prevSeq = lastSeqByConversation[frame.conversationId] ?: 0L
                        if (frame.seq > prevSeq) {
                            lastSeqByConversation[frame.conversationId] = frame.seq
                        }
                        val prevStep = lastStepIndexByConversation[frame.conversationId]
                        if (prevStep == null || frame.step.stepIndex > prevStep) {
                            lastStepIndexByConversation[frame.conversationId] = frame.step.stepIndex
                        }
                    }

                    is ServerFrame.ConversationStateFrame -> {
                        val prevSeq = lastSeqByConversation[frame.conversationId] ?: 0L
                        if (frame.seq > prevSeq) {
                            lastSeqByConversation[frame.conversationId] = frame.seq
                        }
                    }

                    else -> Unit
                }
            }

            if (!_frames.tryEmit(frame)) {
                scope.launch {
                    _frames.emit(frame)
                }
            }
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
        const val PING_INTERVAL_MS = 20_000L
    }
}
