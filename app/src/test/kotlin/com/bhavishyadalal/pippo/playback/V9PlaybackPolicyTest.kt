package com.bhavishyadalal.pippo.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V9PlaybackPolicyTest {
    @Test fun unknownRouteAndBluetoothKeepOffloadDisabled() {
        val speaker = AudioRouteIdentity(1, bluetooth = false)
        val usb = AudioRouteIdentity(2, bluetooth = false, usb = true)
        val bluetooth = AudioRouteIdentity(3, bluetooth = true)
        assertTrue(shouldUseAudioOffloadForRoute(true, false, false, speaker))
        assertFalse(shouldUseAudioOffloadForRoute(true, false, false, null))
        assertFalse(shouldUseAudioOffloadForRoute(true, false, false, bluetooth))
        assertTrue(shouldUseAudioOffloadForRoute(true, false, false, usb))
        assertFalse(shouldUseAudioOffloadForRoute(true, false, true, usb))
        assertFalse(shouldUseAudioOffloadForRoute(true, true, false, speaker))
    }

    @Test fun anOldAttemptCannotSupersedeOrRemoveItsReplacement() {
        val old = DownloadAttemptOwnership("old", 1, 8)
        val fresh = DownloadAttemptOwnership("fresh", 2, 5)
        assertTrue(fresh.supersedes(old))
        assertFalse(old.supersedes(fresh))
        assertFalse(old.isSameAttempt(fresh))
        assertTrue(fresh.copy(updatedAt = 6).supersedes(fresh))
        assertTrue(DownloadAttemptOwnership(null, 1, 3).isSameAttempt(DownloadAttemptOwnership(null, 1, 4)))
    }

    @Test fun offlineCoverageRequiresReadableBytesThroughTheEnd() {
        assertTrue(hasReadableDownloadCoverage(100, sequenceOf(0L to 40L, 40L to 60L)))
        assertFalse(hasReadableDownloadCoverage(100, sequenceOf(0L to 39L, 40L to 60L)))
        assertFalse(hasReadableDownloadCoverage(100, sequenceOf(0L to 40L, 40L to 0L)))
        assertFalse(hasReadableDownloadCoverage(0, emptySequence()))
    }
}
