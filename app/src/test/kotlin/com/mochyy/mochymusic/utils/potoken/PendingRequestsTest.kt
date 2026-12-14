package com.mochyy.mochymusic.utils.potoken

import com.mochyy.mochymusic.utils.PendingRequests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingRequestsTest {
    @Test fun concurrentRequestsForSameTrackCanFinishInReverseOrder() {
        val requests = PendingRequests<String>()
        val first = checkNotNull(requests.register("same track"))
        val second = checkNotNull(requests.register("same track"))
        assertNotEquals(first, second)
        assertEquals("same track", requests.take(second))
        assertNull(requests.take(second))
        assertEquals("same track", requests.take(first))
    }

    @Test fun cancelledCallbackCannotClaimNextRequest() {
        val requests = PendingRequests<String>()
        val old = checkNotNull(requests.register("old"))
        requests.take(old)
        val current = checkNotNull(requests.register("new"))
        assertNull(requests.take(old))
        assertEquals(listOf("new"), requests.close())
        assertNull(requests.take(current))
        assertNull(requests.register("closed"))
        assertEquals(emptyList<String>(), requests.close())
    }

    @Test fun bridgeErrorsDoNotRetainPayload() {
        for (error in listOf("SyntaxError", "TypeError")) {
            val failure = buildExceptionForJsError("$error: private-input")
            assertFalse(failure.message.orEmpty().contains("private-input"))
            assertEquals(error == "SyntaxError", failure is BadWebViewException)
        }
    }
}
