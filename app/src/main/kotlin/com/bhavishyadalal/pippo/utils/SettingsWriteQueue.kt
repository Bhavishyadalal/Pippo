package com.bhavishyadalal.pippo.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** One writer. Only consecutive updates explicitly marked replaceable may share a slot. */
internal class SettingsWriteQueue(scope: CoroutineScope, private val capacity: Int = 64) {
    private class Command(val replaceKey: Any?, val write: suspend () -> Unit, val failed: (Exception) -> Unit)

    private val pending = ArrayDeque<Command>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var stopped = false

    init {
        scope.launch {
            for (signal in wake) {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val command = synchronized(pending) { pending.removeFirstOrNull() } ?: break
                    try {
                        command.write()
                    } catch (error: Exception) {
                        notifyFailure(command, error)
                        if (error is CancellationException) currentCoroutineContext().ensureActive()
                    }
                }
            }
        }.invokeOnCompletion {
            val abandoned = synchronized(pending) {
                stopped = true
                wake.close()
                pending.toList().also { pending.clear() }
            }
            abandoned.forEach { notifyFailure(it, IllegalStateException("Settings writer stopped")) }
        }
    }

    fun submit(replaceKey: Any?, write: suspend () -> Unit, failed: (Exception) -> Unit): Boolean =
        synchronized(pending) {
            if (stopped) return false
            if (replaceKey != null && pending.lastOrNull()?.replaceKey == replaceKey) {
                pending.removeLast()
            } else if (pending.size >= capacity) {
                return false
            }
            pending.addLast(Command(replaceKey, write, failed))
            wake.trySend(Unit)
            true
        }

    private fun notifyFailure(command: Command, error: Exception) {
        try {
            command.failed(error)
        } catch (_: Exception) {
            // Notifications must not interrupt the remaining writes.
        }
    }
}
