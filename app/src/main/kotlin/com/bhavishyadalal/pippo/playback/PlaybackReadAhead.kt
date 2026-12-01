package com.bhavishyadalal.pippo.playback

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import java.io.IOException

@UnstableApi
internal class PlaybackReadAhead(
    private val cache: SimpleCache,
    private val dataSources: (File) -> DataSource.Factory,
) {
    data class File(
        val mediaId: String,
        val key: String,
        val uri: Uri,
        val headers: Map<String, String>,
    )

    // Keep separate renditions separate. Permanent downloads live in a different cache.
    private val written = LinkedHashMap<String, Set<String>>(128, 0.75f, true)

    // Fixed lock stripes bound bookkeeping even when a provider blocks inside source.open.
    private val keyLocks = Array(32) { java.util.concurrent.locks.ReentrantLock() }
    private fun keyLock(key: String) = keyLocks[(key.hashCode() and Int.MAX_VALUE) % keyLocks.size]

    fun markWritten(mediaId: String, key: String) {
        synchronized(written) {
            written[mediaId] = (written[mediaId].orEmpty() + key).toList().takeLast(8).toSet()
            while (written.size > 128) written.remove(written.keys.first())
        }
    }

    suspend fun fill(file: File, limit: Long, allowRead: () -> Boolean) {
        if (limit <= 0 || !allowRead()) return
        val context = currentCoroutineContext()
        runInterruptible(Dispatchers.IO) {
            val lock = keyLock(file.key)
            lock.lockInterruptibly()
            try {
                val size = ContentMetadata.getContentLength(cache.getContentMetadata(file.key))
                val target = if (size > 0) minOf(limit, size) else limit
                val start = cache.getCachedLength(file.key, 0L, target).coerceAtLeast(0)
                if (start >= target || !allowRead()) return@runInterruptible

                val source = dataSources(file).createDataSource()
                try {
                    val request = DataSpec.Builder().setUri(file.uri).setKey(file.key)
                        .setPosition(start).setHttpRequestHeaders(file.headers)
                        .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                        .setLength(target - start)
                        .build()
                    if (!allowRead()) return@runInterruptible
                    source.open(request)
                    if (!allowRead()) return@runInterruptible
                    val buffer = ByteArray(32 * 1024)
                    var position = start
                    var nextNetworkCheck = start
                    var wrote = false
                    while (position < target) {
                        context.ensureActive()
                        if (position >= nextNetworkCheck) {
                            if (!allowRead()) break
                            nextNetworkCheck = position + 256 * 1024
                        }
                        val read = source.read(buffer, 0, minOf(buffer.size.toLong(), target - position).toInt())
                        if (read <= 0) break
                        if (!wrote) {
                            markWritten(file.mediaId, file.key)
                            wrote = true
                        }
                        position += read
                    }
                } catch (error: IOException) {
                    context.ensureActive()
                    Timber.d(error, "Couldn't read ahead for %s", file.mediaId)
                } finally {
                    runCatching { source.close() }
                }
            } finally {
                lock.unlock()
            }
        }
    }

    suspend fun evict(mediaId: String, allowed: () -> Boolean) {
        runInterruptible(Dispatchers.IO) {
            val keys = synchronized(written) { written[mediaId] } ?: return@runInterruptible
            for (key in keys) {
                if (!allowed()) return@runInterruptible
                val lock = keyLock(key)
                if (!lock.tryLock()) continue
                try {
                    if (!allowed() || synchronized(written) { key !in written[mediaId].orEmpty() }) continue
                    val size = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                    // A prefetched recording may since have been played in full. Leave
                    // complete audio to the cache's normal LRU rather than deleting it.
                    if ((size <= 0 || !cache.isCached(key, 0L, size)) && allowed()) cache.removeResource(key)
                    synchronized(written) {
                        val current = written[mediaId].orEmpty() - key
                        if (current.isEmpty()) written.remove(mediaId) else written[mediaId] = current
                    }
                } catch (error: IOException) {
                    Timber.d(error, "Couldn't remove old read-ahead audio for %s", mediaId)
                } finally {
                    lock.unlock()
                }
            }
        }
    }

    companion object {
        const val UpcomingBytes = 512L * 1024
    }
}
