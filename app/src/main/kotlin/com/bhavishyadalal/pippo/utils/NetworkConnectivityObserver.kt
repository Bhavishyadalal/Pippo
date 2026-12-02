package com.bhavishyadalal.pippo.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class NetworkConnectivityObserver(context: Context) {
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val handler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var closed = false
    private var registered = false

    data class NetworkSnapshot(val handle: Long?, val metered: Boolean, val validated: Boolean)

    private fun snapshot(): NetworkSnapshot = runCatching {
        val network = connectivityManager.activeNetwork
        val capabilities = network?.let(connectivityManager::getNetworkCapabilities)
        NetworkSnapshot(
            network?.networkHandle,
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true,
            capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        )
    }.getOrDefault(NetworkSnapshot(null, true, false))

    private val _networkSnapshot = MutableStateFlow(snapshot())
    val networkSnapshot = _networkSnapshot.asStateFlow()
    private val _networkStatus = MutableStateFlow(_networkSnapshot.value.validated)
    val networkStatus = _networkStatus.asStateFlow()

    // Query on the handler, not inside a platform callback, and derive both flows from one read.
    private val refresh = Runnable {
        synchronized(lock) {
            if (!closed) {
                val current = snapshot()
                _networkSnapshot.value = current
                _networkStatus.value = current.validated
            }
        }
    }
    private fun scheduleRefresh() {
        synchronized(lock) {
            if (closed) return
            handler.removeCallbacks(refresh)
            handler.post(refresh)
        }
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleRefresh()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = scheduleRefresh()
        override fun onLost(network: Network) = scheduleRefresh()
    }
    private val retry = Runnable { register() }
    private fun register() {
        synchronized(lock) {
            if (closed || registered) return
            registered = runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }.isSuccess
            scheduleRefresh()
            if (!registered) handler.postDelayed(retry, 5_000L)
        }
    }
    init { register() }

    fun unregister() {
        synchronized(lock) {
            if (closed) return
            closed = true
            handler.removeCallbacks(refresh)
            handler.removeCallbacks(retry)
            if (registered) runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
            registered = false
        }
    }

    fun isCurrentlyConnected(): Boolean = snapshot().validated
}
