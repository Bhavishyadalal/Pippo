package com.bhavishyadalal.pippo.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/** A search or related link carries one destination-owned, expiring request. */
object SettingsHighlight {
    data class Request(val route: String, val key: String, val serial: Long, val expiresAt: Long)
    private var serial = 0L
    var pending: Request? by mutableStateOf(null)
        private set

    fun request(route: String, key: String?) {
        pending = key?.let { Request(route, it, ++serial, android.os.SystemClock.elapsedRealtime() + 15_000L) }
    }

    fun matches(request: Request, entry: androidx.navigation.NavBackStackEntry?, keys: List<String>): Boolean {
        if (entry == null || request.key !in keys || android.os.SystemClock.elapsedRealtime() >= request.expiresAt) return false
        val route = entry.destination.route ?: return false
        if (route == request.route) return true
        val pattern = route.substringBefore('?').split('/')
        val actual = request.route.substringBefore('?').split('/')
        if (pattern.size != actual.size) return false
        return pattern.zip(actual).all { (part, value) ->
            if (part.startsWith("{") && part.endsWith("}")) {
                entry.arguments?.getString(part.removeSurrounding("{", "}")) == android.net.Uri.decode(value)
            } else part == value
        }
    }

    fun claim(request: Request): Boolean {
        if (pending != request || android.os.SystemClock.elapsedRealtime() >= request.expiresAt) return false
        pending = null
        return true
    }
}

val LocalSettingsEntry = staticCompositionLocalOf<androidx.navigation.NavBackStackEntry?> { null }

// a page's scroll and how much of its top a fixed header covers, so a highlighted row can bring itself just under it
class SettingsScroll(val state: ScrollState, val clearTop: Dp)

val LocalSettingsScroll = staticCompositionLocalOf<SettingsScroll?> { null }

// where a highlight target was laid out, kept off the snapshot so scrolling doesn't recompose anything
class SettingsPlacement {
    var coords: LayoutCoordinates? = null
}

// puts the target's top just under the header; bring-into-view only nudged it onto the screen's bottom edge, behind the bottom bar
suspend fun SettingsScroll.reveal(target: LayoutCoordinates, density: Density) {
    if (!target.isAttached) return
    val delta = target.positionInRoot().y - with(density) { clearTop.toPx() }
    state.animateScrollTo((state.value + delta).roundToInt().coerceIn(0, state.maxValue))
}
