package com.pocketagy.app.ui.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.akagi.AkagiTimerEngine
import com.pocketagy.app.core.model.AkagiRoomsSnapshot
import com.pocketagy.app.core.model.AkagiTimer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class AkagiTimersUiState(
    val timers: List<AkagiTimer> = emptyList(),
    val rooms: AkagiRoomsSnapshot = AkagiRoomsSnapshot(),
    val isRefreshing: Boolean = false,
    val recoveringTimerId: String? = null,
    val message: String? = null,
) {
    val interruptedTimers: List<AkagiTimer>
        get() = timers.filter { it.status == "interrupted" }

    val activeHeartbeat: AkagiTimer?
        get() = timers.firstOrNull {
            it.id == "heartbeat" && (it.status == "pending" || it.status == "interrupted")
        }

    val pendingAlarms: List<AkagiTimer>
        get() = timers.filter { it.kind == "alarm" && it.status == "pending" }

    val historyTimers: List<AkagiTimer>
        get() = timers.filter { it.status in setOf("delivered", "skipped", "cancelled") }
}

@HiltViewModel
class AkagiTimersViewModel @Inject constructor(
    private val timerEngine: AkagiTimerEngine,
) : ViewModel() {

    private val _isRefreshing = MutableStateFlow(false)
    private val _recoveringTimerId = MutableStateFlow<String?>(null)
    private val _message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<AkagiTimersUiState> = combine(
        timerEngine.timers,
        timerEngine.rooms,
        _isRefreshing,
        _recoveringTimerId,
        _message,
    ) { timers, rooms, refreshing, recoveringId, message ->
        AkagiTimersUiState(
            timers = timers,
            rooms = rooms,
            isRefreshing = refreshing,
            recoveringTimerId = recoveringId,
            message = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AkagiTimersUiState(),
    )

    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                timerEngine.syncAndDeliverDueTimers()
                timerEngine.refreshRooms()
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    /**
     * Manual 1-click Recover / Resend for a timer interrupted by 5h quota cooldown.
     */
    fun recoverTimer(timerId: String) {
        if (_recoveringTimerId.value != null) return
        viewModelScope.launch {
            _recoveringTimerId.value = timerId
            try {
                timerEngine.recoverTimer(timerId)
                    .onSuccess { msg -> _message.value = msg }
                    .onFailure { err ->
                        _message.value = err.message ?: "Unable to recover timer right now."
                    }
            } finally {
                _recoveringTimerId.value = null
            }
        }
    }

    fun clearMessage() {
        _message.value = null
    }
}
