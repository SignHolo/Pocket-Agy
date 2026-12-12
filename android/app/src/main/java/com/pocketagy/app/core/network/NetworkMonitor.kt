package com.pocketagy.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Monitors OS network availability via ConnectivityManager so WebSocket reconnects
 * trigger immediately when returning to Wi-Fi/cellular instead of waiting out backoff.
 */
class NetworkMonitor(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    private val _isOnline = MutableStateFlow(checkCurrentlyOnline())
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _networkAvailableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val networkAvailableEvents: SharedFlow<Unit> = _networkAvailableEvents.asSharedFlow()

    private var lastNetworkHandle: Long? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val handle = network.networkHandle
            val wasOffline = !_isOnline.value
            val switchedNetwork = lastNetworkHandle != null && lastNetworkHandle != handle
            lastNetworkHandle = handle
            _isOnline.value = true
            if (wasOffline || switchedNetwork) {
                _networkAvailableEvents.tryEmit(Unit)
            }
        }

        override fun onLost(network: Network) {
            val stillOnline = checkCurrentlyOnline()
            _isOnline.value = stillOnline
            if (!stillOnline) {
                lastNetworkHandle = null
            }
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities,
        ) {
            val hasTransport = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val wasOffline = !_isOnline.value
            _isOnline.value = hasTransport
            if (hasTransport && wasOffline) {
                _networkAvailableEvents.tryEmit(Unit)
            }
        }
    }

    init {
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(callback)
        }
    }

    private fun checkCurrentlyOnline(): Boolean {
        val manager = connectivityManager ?: return true
        val active = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
