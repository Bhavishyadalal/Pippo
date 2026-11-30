package com.bhavishyadalal.pippo.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadAudioHeaderTest {
    @Test fun recognizedContainersKeepTheirExtensions() {
        assertEquals("flac", downloadAudioExtension("fLaC".toByteArray(), 4))
        assertEquals("m4a", downloadAudioExtension(byteArrayOf(0, 0, 0, 20) + "ftypM4A ".toByteArray(), 12))
        assertEquals("wav", downloadAudioExtension("RIFF0000WAVE".toByteArray(), 12))
        assertEquals("aiff", downloadAudioExtension("FORM0000AIFF".toByteArray(), 12))
    }

    @Test fun invalidResponsesAreNotMislabeledAsAudio() {
        for (value in listOf("", "{}", "<html>error", "#EXTM3U", "RIFF0000WEBP")) {
            val bytes = value.toByteArray()
            assertNull(downloadAudioExtension(bytes, bytes.size))
        }
    }

    @Test fun onlyActualBytesAreInspected() {
        assertNull(downloadAudioExtension("0000ftyp".toByteArray(), 4))
        assertNull(downloadAudioExtension(ByteArray(2), 64))
    }
}
