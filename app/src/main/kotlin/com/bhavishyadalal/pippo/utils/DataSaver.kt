// data saver as playback and the pages read it: on when its switch is, and only on mobile data unless it's set to always

package com.bhavishyadalal.pippo.utils

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.getSystemService
import com.bhavishyadalal.pippo.constants.DataSaverKey
import com.bhavishyadalal.pippo.constants.DataSaverMobileOnlyKey

object DataSaver {

    @Volatile
    private var app: Context? = null

    /** app hands its context over at start, so code without one (the youtube stream picker) can still ask */
    fun attach(context: Context) {
        app = context.applicationContext
    }

    /** whether data saver is working right now on [context]'s network */
    fun isActive(context: Context): Boolean {
        val metered = context.getSystemService<ConnectivityManager>()?.isActiveNetworkMetered == true
        return isActive(context, metered)
    }

    /** the same for a caller that already knows whether the network is metered */
    fun isActive(metered: Boolean): Boolean = app?.let { isActive(it, metered) } ?: false

    // the cached settings snapshot, so this is cheap enough to ask for every song
    private fun isActive(context: Context, metered: Boolean): Boolean {
        val store = context.dataStore
        if (!store.get(DataSaverKey, false)) return false
        return !store.get(DataSaverMobileOnlyKey, true) || metered
    }
}

/** Follow the active network for policies independent of Data Saver. */
@Composable
fun rememberNetworkMetered(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService<ConnectivityManager>() }
    var metered by remember(manager) { mutableStateOf(manager?.isActiveNetworkMetered == true) }
    DisposableEffect(manager) {
        if (manager == null) return@DisposableEffect onDispose {}
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var active = true
        fun refresh() {
            handler.post { if (active) metered = manager.isActiveNetworkMetered }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) = refresh()
            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) = refresh()
            override fun onLost(network: android.net.Network) = refresh()
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
        refresh()
        onDispose {
            active = false
            runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }
    return metered
}

/** Data Saver follows both switches and the current network. */
@Composable
fun rememberDataSaverActive(): Boolean {
    val (enabled) = rememberPreference(DataSaverKey, defaultValue = false)
    val (mobileOnly) = rememberPreference(DataSaverMobileOnlyKey, defaultValue = true)
    val metered = if (enabled && mobileOnly) rememberNetworkMetered() else false
    return enabled && (!mobileOnly || metered)
}
