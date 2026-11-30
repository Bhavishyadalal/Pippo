package com.bhavishyadalal.pippo.playback

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Random access to contiguous cache files with at most one open descriptor. */
internal class CacheSpanReader(spans: List<File>) : Closeable {
    private val spans = spans.toList()
    private val starts = LongArray(spans.size + 1)

    init {
        spans.forEachIndexed { index, file ->
            val length = file.length()
            if (length <= 0) throw IOException("Audio cache span is unavailable")
            starts[index + 1] = Math.addExact(starts[index], length)
        }
    }

    val size: Long get() = starts.last()
    private var index = -1
    private var current: RandomAccessFile? = null
    private var closed = false

    @Synchronized
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0 && offset >= 0 && length >= 0 && offset <= buffer.size - length)
        if (closed) throw IOException("Audio cache reader is closed")
        if (length == 0) return 0
        if (position >= size) return -1
        var total = 0
        while (total < length && position + total < size) {
            val cursor = position + total
            val match = starts.binarySearch(cursor)
            val wanted = if (match >= 0) match else -match - 2
            val file = if (index == wanted) checkNotNull(current) else {
                closeCurrent()
                RandomAccessFile(spans[wanted], "r").also {
                    current = it
                    index = wanted
                }
            }
            file.seek(cursor - starts[wanted])
            val count = minOf((length - total).toLong(), starts[wanted + 1] - cursor).toInt()
            file.readFully(buffer, offset + total, count)
            total += count
        }
        return total
    }

    private fun closeCurrent() {
        val file = current
        current = null
        index = -1
        file?.close()
    }

    @Synchronized
    override fun close() {
        closed = true
        closeCurrent()
    }
}
