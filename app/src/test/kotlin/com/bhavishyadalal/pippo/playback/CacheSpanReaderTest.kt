package com.bhavishyadalal.pippo.playback

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CacheSpanReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun readsAcrossBoundariesAndSeeksBackwards() {
        CacheSpanReader(listOf(span(1, 2), span(3), span(4, 5))).use { reader ->
            val buffer = ByteArray(6)
            assertEquals(4, reader.readAt(1, buffer, 1, 5))
            assertArrayEquals(byteArrayOf(0, 2, 3, 4, 5, 0), buffer)
            assertEquals(2, reader.readAt(0, buffer, 0, 2))
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 0), buffer)
            assertEquals(-1, reader.readAt(reader.size, buffer, 0, 1))
            assertEquals(0, reader.readAt(reader.size, buffer, buffer.size, 0))
        }
    }

    @Test
    fun readsThousandsOfSmallSpans() {
        val bytes = ByteArray(2_048) { it.toByte() }
        CacheSpanReader(bytes.map { span(it) }).use { reader ->
            val buffer = ByteArray(bytes.size)
            assertEquals(bytes.size, reader.readAt(0, buffer, 0, buffer.size))
            assertArrayEquals(bytes, buffer)
        }
    }

    @Test
    fun reportsMissingAndTruncatedSpansAndCanCloseTwice() {
        val first = span(1)
        val middle = span(2, 3)
        val last = span(4)
        val buffer = ByteArray(4)
        CacheSpanReader(listOf(first, middle, last)).use { reader ->
            middle.writeBytes(byteArrayOf(2))
            assertThrows(IOException::class.java) { reader.readAt(0, buffer, 0, buffer.size) }
        }
        CacheSpanReader(listOf(first, middle, last)).use { reader ->
            middle.delete()
            assertThrows(IOException::class.java) { reader.readAt(1, buffer, 0, 1) }
            reader.close()
            assertThrows(IOException::class.java) { reader.readAt(0, buffer, 0, 1) }
        }
        assertThrows(IOException::class.java) { CacheSpanReader(listOf(first, middle, last)) }
    }

    private fun span(vararg bytes: Byte): File = folder.newFile().apply { writeBytes(bytes) }
}
