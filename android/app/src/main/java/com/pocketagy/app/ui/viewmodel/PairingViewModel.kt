package com.pocketagy.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketagy.app.core.model.ConnectionConfig
import com.pocketagy.app.core.model.HealthResponse
import com.pocketagy.app.data.PocketAgyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PairingUiState(
    val hostUrl: String = ConnectionConfig.DEFAULT_BRIDGE_URL,
    val pin: String = "",
    val health: HealthResponse? = null,
    val isCheckingHealth: Boolean = false,
    val isPairing: Boolean = false,
    val errorMessage: String? = null,
    val pairedSuccess: Boolean = false,
)

@HiltViewModel
class PairingViewModel @Inject constructor(
    private val repository: PocketAgyRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PairingUiState())
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val existing = repository.connection.first()
            if (existing.baseUrl.isNotBlank()) {
                _uiState.update { state ->
                    if (state.hostUrl == ConnectionConfig.DEFAULT_BRIDGE_URL) {
                        state.copy(hostUrl = existing.baseUrl)
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun updateHostUrl(url: String) {
        _uiState.update { state ->
            state.copy(
                hostUrl = url,
                health = null,
                errorMessage = null,
            )
        }
    }

    fun updatePin(pin: String) {
        _uiState.update { state ->
            state.copy(
                pin = pin,
                errorMessage = null,
            )
        }
    }

    fun testConnection() {
        val current = _uiState.value
        val hostUrl = current.hostUrl.trim()
        if (hostUrl.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter a bridge host URL.") }
            return
        }
        if (current.isCheckingHealth) {
            return
        }

        _uiState.update { it.copy(isCheckingHealth = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                repository.checkHealth(hostUrl)
                    .onSuccess { health ->
                        _uiState.update {
                            it.copy(
                                health = health,
                                isCheckingHealth = false,
                                errorMessage = null,
                            )
                        }
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                health = null,
                                isCheckingHealth = false,
                                errorMessage = err.message ?: "Unable to reach bridge host.",
                            )
                        }
                    }
            } finally {
                _uiState.update { it.copy(isCheckingHealth = false) }
            }
        }
    }

    fun pair(deviceName: String) {
        val current = _uiState.value
        val hostUrl = current.hostUrl.trim()
        val pin = current.pin.trim()
        if (hostUrl.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter a bridge host URL.") }
            return
        }
        if (pin.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Enter the 6-digit pairing PIN.") }
            return
        }
        if (current.isPairing) {
            return
        }

        _uiState.update { it.copy(isPairing = true, errorMessage = null) }
        viewModelScope.launch {
            try {
                repository.pair(
                    baseUrl = hostUrl,
                    pin = pin,
                    deviceName = deviceName.trim().ifEmpty { "Android Device" },
                )
                    .onSuccess {
                        _uiState.update {
                            it.copy(
                                isPairing = false,
                                pin = "",
                                pairedSuccess = true,
                                errorMessage = null,
                            )
                        }
                    }
                    .onFailure { err ->
                        _uiState.update {
                            it.copy(
                                isPairing = false,
                                errorMessage = err.message ?: "Pairing failed.",
                            )
                        }
                    }
            } finally {
                _uiState.update { it.copy(isPairing = false) }
            }
        }
    }

    fun applyDeepLink(
        host: String,
        pin: String,
        deviceName: String,
    ) {
        val cleanHost = host.trim()
        val cleanPin = pin.trim()
        _uiState.update { state ->
            state.copy(
                hostUrl = cleanHost.ifEmpty { state.hostUrl },
                pin = cleanPin,
                health = null,
                errorMessage = null,
            )
        }
        if (cleanHost.isNotEmpty() && cleanPin.isNotEmpty()) {
            pair(deviceName)
        }
    }

    fun consumePairedSuccess() {
        _uiState.update { it.copy(pairedSuccess = false) }
    }
}
