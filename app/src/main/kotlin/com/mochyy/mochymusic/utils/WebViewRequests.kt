package com.mochyy.mochymusic.utils

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Main-thread submissions, bridge callbacks and cancellation may race.
 * A request ID is never reused, even for two requests for the same track.
 * Return the owner to the caller so no continuation is resumed under the lock.
 */
internal class PendingRequests<T : Any> {
    private val pending = mutableMapOf<String, T>()
    private var nextId = 0L
    private var closed = false

    @Synchronized
    fun register(value: T): String? {
        if (closed) return null
        val id = (++nextId).toString()
        pending[id] = value
        return id
    }

    @Synchronized
    fun take(id: String): T? = pending.remove(id)

    @Synchronized
    fun close(): List<T> {
        closed = true
        return pending.values.toList().also { pending.clear() }
    }
}

/** A cancelled or late JavaScript callback must never wake a different playback request. */
internal class WebViewRequests {
    private val pending = PendingRequests<CompletableDeferred<String>>()

    suspend fun request(submit: (String) -> Unit): String = withContext(Dispatchers.Main) {
        val result = CompletableDeferred<String>()
        val id = pending.register(result) ?: throw IOException("Playback WebView closed")
        try {
            submit(id)
            withTimeoutOrNull(10_000L) { result.await() }
                ?: throw IOException("Playback WebView request timed out")
        } finally {
            pending.take(id)
        }
    }

    fun success(id: String, value: String) {
        pending.take(id)?.complete(value)
    }

    fun failure(id: String, error: Exception) {
        pending.take(id)?.completeExceptionally(error)
    }

    fun close() {
        pending.close().forEach { it.completeExceptionally(IOException("Playback WebView closed")) }
    }
}

/** Hold ownership until initialization has returned to the caller, including dispatcher changes. */
internal suspend fun <T : Any> openPlaybackView(
    create: () -> T,
    initialize: suspend (T) -> Unit,
    close: (T) -> Unit,
): T {
    var pending: T? = null
    try {
        return withContext(Dispatchers.Main) {
            val view = create()
            pending = view
            withTimeoutOrNull(30_000L) { initialize(view) }
                ?: throw IOException("Playback WebView initialization timed out")
            view
        }
    } catch (error: Throwable) {
        withContext(NonCancellable + Dispatchers.Main.immediate) { pending?.let(close) }
        throw error
    }
}
