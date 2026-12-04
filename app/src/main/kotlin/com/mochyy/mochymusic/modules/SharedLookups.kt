package com.mochyy.mochymusic.modules

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/** Share in-flight work while at least one consumer still needs it. */
internal class SharedLookups<K, V>(
    private val scope: CoroutineScope,
    private val maxPending: Int = 32,
) {
    private class Entry<V>(val work: Deferred<V>, var waiters: Int = 0, var retiring: Boolean = false)
    private val lock = Any()
    private val pending = HashMap<K, Entry<V>>()

    suspend fun get(key: K, produce: suspend () -> V): V {
        val entry = synchronized(lock) {
            val existing = pending[key]
            // A cancelling job may still be executing non-cooperative provider code.
            // Do not replace its bookkeeping entry until actual completion.
            val selected = existing?.takeUnless { it.retiring || it.work.isCompleted || it.work.isCancelled } ?: run {
                // A full speculative table must not reject foreground playback.
                // Unshared calls remain owned by their requesting coroutine.
                if (existing != null || pending.size >= maxPending) null
                else {
                    val next = Entry(scope.async(start = CoroutineStart.LAZY) { produce() })
                    pending[key] = next
                    next.work.invokeOnCompletion {
                        synchronized(lock) {
                            if (pending[key] === next) pending.remove(key)
                        }
                    }
                    next
                }
            }
            selected?.also { it.waiters++ }
        } ?: return produce()
        return await(key, entry)
    }

    suspend fun awaitPending(key: K): V? {
        val entry = synchronized(lock) {
            pending[key]?.takeUnless { it.retiring || it.work.isCancelled }?.also { it.waiters++ }
        } ?: return null
        return await(key, entry)
    }

    /** Retire speculative work before promoting a foreground request.
     * A non-cooperative producer keeps its permit until it actually exits. */
    fun cancelPending(key: K) {
        val work = synchronized(lock) {
            pending[key]?.also { it.retiring = true }?.work
        }
        work?.cancel()
    }

    private suspend fun await(key: K, entry: Entry<V>): V {
        try {
            entry.work.start()
            return entry.work.await()
        } finally {
            val cancel = synchronized(lock) {
                entry.waiters--
                (entry.waiters == 0 && pending[key] === entry).also { if (it) entry.retiring = true }
            }
            if (cancel) entry.work.cancel()
        }
    }
}
