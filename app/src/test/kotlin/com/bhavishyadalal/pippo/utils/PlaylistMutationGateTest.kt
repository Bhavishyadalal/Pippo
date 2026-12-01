package com.bhavishyadalal.pippo.utils

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistMutationGateTest {
    @Test fun busyPlaylistDefersSyncButDoesNotBlockAnotherPlaylist() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val mutation = launch {
            PlaylistMutationGate.run("one") {
                started.complete(Unit)
                release.await()
            }
        }
        started.await()
        assertNull(PlaylistMutationGate.run("one", wait = false) { "sync" })
        assertEquals("sync", PlaylistMutationGate.run("two", wait = false) { "sync" })
        mutation.cancelAndJoin()
        assertEquals("sync", PlaylistMutationGate.run("one", wait = false) { "sync" })
    }
}
