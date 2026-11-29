package com.bhavishyadalal.pippo.playback.audio.pass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioDescriptorsTest {
    @Test
    fun selectsOnlyTheActiveConfigurationWhenInterfaceNumbersRepeat() {
        val descriptors = configuration(3, 1) + configuration(7, 2)

        assertEquals(1, UsbAudioDescriptors.parse(descriptors).settings.single().endpoint?.address)
        assertEquals(1, UsbAudioDescriptors.parse(descriptors, 3).settings.single().endpoint?.address)
        assertEquals(2, UsbAudioDescriptors.parse(descriptors, 7).settings.single().endpoint?.address)
        assertTrue(UsbAudioDescriptors.parse(descriptors, 0).settings.isEmpty())
        assertTrue(UsbAudioDescriptors.parse(descriptors, 9).settings.isEmpty())
    }

    private fun configuration(value: Int, endpoint: Int) = byteArrayOf(
        9, 0x02, 52, 0, 2, value.toByte(), 0, 0x80.toByte(), 50,
        9, 0x04, 0, 0, 0, 1, 1, 0, 0,
        9, 0x04, 1, 1, 1, 1, 2, 0, 0,
        7, 0x24, 0x01, 1, 1, 1, 0,
        11, 0x24, 0x02, 0x01, 2, 2, 16, 1, 0x80.toByte(), 0xbb.toByte(), 0,
        7, 0x05, endpoint.toByte(), 0x09, 0xc0.toByte(), 0, 1,
    )
}
