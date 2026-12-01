package com.bhavishyadalal.pippo.utils

import kotlinx.coroutines.sync.Mutex

internal object PlaylistMutationGate {
    internal class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<String, Entry>()

    @Synchronized
    private fun claim(id: String): Entry =
        entries.getOrPut(id) { Entry() }.also { it.users++ }

    @Synchronized
    private fun release(id: String, entry: Entry) {
        if (--entry.users == 0) entries.remove(id)
    }

    suspend fun <T> run(id: String, wait: Boolean = true, block: suspend () -> T): T? {
        val entry = claim(id)
        try {
            if (wait) entry.mutex.lock() else if (!entry.mutex.tryLock()) return null
            try {
                return block()
            } finally {
                entry.mutex.unlock()
            }
        } finally {
            release(id, entry)
        }
    }
}
