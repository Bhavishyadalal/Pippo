package com.bhavishyadalal.pippo.utils

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsWriteQueueTest {
    @Test
    fun failedCommandsAndFailureCallbacksDoNotStopLaterWrites() = runBlocking {
        val owner = SupervisorJob()
        val queue = SettingsWriteQueue(CoroutineScope(coroutineContext + owner))
        val completed = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        try {
            assertTrue(queue.submit(null, { seen += "A" }, {}))
            for (failure in listOf(IOException(), IllegalStateException(), CancellationException())) {
                assertTrue(queue.submit(null, { throw failure }, {
                    seen += it.javaClass.simpleName
                    throw IllegalStateException("Notification failed")
                }))
            }
            assertTrue(queue.submit(null, { seen += "C"; completed.complete(Unit) }, {}))
            withTimeout(2_000) { completed.await() }
            assertEquals(listOf("A", "IOException", "IllegalStateException", "CancellationException", "C"), seen)
        } finally {
            owner.cancel()
            owner.join()
        }
    }

    @Test
    fun sliderBurstCoalescesWithinOrderingBarriersAndFullQueuesReject() = runBlocking {
        val owner = SupervisorJob()
        val queue = SettingsWriteQueue(CoroutineScope(coroutineContext + owner), capacity = 3)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val completed = CompletableDeferred<Unit>()
        val seen = mutableListOf<Int>()
        try {
            assertTrue(queue.submit(null, { started.complete(Unit); release.await() }, {}))
            withTimeout(2_000) { started.await() }
            repeat(500) { value -> assertTrue(queue.submit("slider", { seen += value }, {})) }
            assertTrue(queue.submit(null, { seen += -1 }, {}))
            repeat(500) { value ->
                assertTrue(queue.submit("slider", {
                    seen += value + 500
                    if (value == 499) completed.complete(Unit)
                }, {}))
            }
            assertFalse(queue.submit(null, {}, {}))
            release.complete(Unit)
            withTimeout(2_000) { completed.await() }
            assertEquals(listOf(499, -1, 999), seen)
        } finally {
            owner.cancel()
            owner.join()
        }
        assertFalse(queue.submit("slider", {}, {}))
    }
}
