// OfflineMode.kt

package com.bhavishyadalal.pippo.utils

import com.music.innertube.YouTube
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Offline mode as the rest of the app reads it, without waiting on the data store: the player,
 * the lyrics lookup and the YouTube client all check it at the moment they would go online. App
 * sets it at startup and on every change of the setting.
 */
object OfflineMode {
    private val enabled = MutableStateFlow(false)
    val changes = enabled.asStateFlow()
    val isOn: Boolean get() = enabled.value

    fun set(on: Boolean) {
        YouTube.offline = on
        enabled.value = on
    }
}
