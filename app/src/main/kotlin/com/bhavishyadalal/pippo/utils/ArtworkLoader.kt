package com.bhavishyadalal.pippo.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.LruCache
import coil3.Image
import coil3.SingletonImageLoader
import coil3.decode.BlackholeDecoder
import coil3.memory.MemoryCache
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import com.bhavishyadalal.pippo.modules.SharedLookups
import com.bhavishyadalal.pippo.ui.utils.resize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal object ArtworkLoader {
    private data class Request(val url: String, val pixels: Int, val cachedOnly: Boolean, val refresh: Boolean)
    private val requests = SharedLookups<Request, Attempt>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val prefetches = SharedLookups<String, Boolean>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val visibleWork = Semaphore(3)
    private val speculativeWork = Semaphore(1)
    private val missing = LruCache<String, Long>(128)
    private val refreshAfter = LruCache<String, Long>(128)
    private const val PreferredTimeoutMs = 4_000L
    private fun diskAllowed(): Boolean =
        PreferencesCache.loaded()?.let { it[com.bhavishyadalal.pippo.constants.MaxImageCacheSizeKey] != 0 } == true

    private const val MissingTtlMs = 5 * 60_000L

    private data class Attempt(val image: Image?, val retryable: Boolean = false)

    suspend fun display(context: Context, url: String, large: Boolean, allowNetwork: Boolean, show: (Image) -> Unit) {
        val remote = url.startsWith("https://") || url.startsWith("http://")
        val online = allowNetwork && !OfflineMode.isOn
        val pixels = if (large) ArtworkResolution.Preferred else ArtworkResolution.Thumbnail
        val (preferred, fallback) = ArtworkResolution.variants(url)
        val thumbnail = ArtworkResolution.atSize(url, ArtworkResolution.Thumbnail)
        val primary = if (large) preferred else thumbnail
        val loader = SingletonImageLoader.get(context)
        var bestEdge = 0
        fun consider(image: Image?) {
            if (image == null) return
            val edge = maxOf(image.width, image.height)
            if (edge > bestEdge) {
                bestEdge = edge
                show(image)
            }
        }

        val cachedPrimary = loader.memoryCache?.get(MemoryCache.Key(memoryKey(primary, pixels)))?.image
        val previews = if (large) listOf(thumbnail, url, fallback) else listOf(thumbnail, url)
        for (candidate in previews.distinct()) {
            consider(loader.memoryCache?.get(MemoryCache.Key(memoryKey(candidate, ArtworkResolution.Thumbnail)))?.image)
            if (bestEdge == 0) consider(loader.memoryCache?.get(MemoryCache.Key(candidate))?.image)
        }
        consider(cachedPrimary)
        if ((!large && bestEdge > 0) || (large && bestEdge >= ArtworkResolution.Preferred)) return
        if (!remote) {
            if (allowNetwork) consider(load(context, url, pixels).image)
            return
        }
        // The preferred request is admitted before disk preview decoding. It never waits for
        // more than a short handoff to an already-running next-song prefetch.
        coroutineScope {
            val current = async {
                if (online && large) {
                    try {
                        withTimeoutOrNull(120L) { prefetches.awaitPending(primary) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // The current cover owns its own attempt.
                    }
                }
                load(context, primary, pixels, cachedOnly = !online)
            }
            val hasMemoryPreview = bestEdge > 0
            val preview = async {
                if (hasMemoryPreview) return@async null
                val legacy = url.resize(pixels, pixels)
                // Disk-cache index/snapshot access must not block the drawing thread.
                val candidate = withContext(Dispatchers.IO) {
                    listOf(thumbnail, fallback, url, legacy).distinct().firstOrNull {
                        it != primary && diskAllowed() && loader.diskCache?.openSnapshot(it)?.use { true } == true
                    }
                }
                if (candidate != null) return@async load(context, candidate, ArtworkResolution.Thumbnail, cachedOnly = true).image
                if (online && large && thumbnail != primary && thumbnail != url && canRetryUpgrade(context)) {
                    delay(220)
                    if (current.isActive) return@async load(context, thumbnail, ArtworkResolution.Thumbnail).image
                }
                null
            }
            // Publish the preferred image as soon as it arrives, even if the preview is still decoding.
            val first = kotlinx.coroutines.selects.select<Attempt> {
                current.onAwait { it }
                preview.onAwait { frame -> consider(frame); current.await() }
            }
            consider(first.image)
            if (first.image != null) preview.cancel()
            else consider(preview.await())

            if ((large && bestEdge <= ArtworkResolution.Fallback || !large && bestEdge == 0) &&
                fallback != primary && fallback != thumbnail
            ) consider(load(context, fallback, if (large) ArtworkResolution.Fallback else pixels, cachedOnly = !online).image)
            if (bestEdge == 0) {
                // A failed preferred rendition must not hide the only original/thumbnail.
                val attempted = buildSet {
                    add(primary)
                    if (fallback != primary && fallback != thumbnail) add(fallback)
                }
                for (candidate in listOf(url, thumbnail, fallback).distinct()) {
                    if (candidate in attempted) continue
                    consider(load(context, candidate, if (large) ArtworkResolution.Fallback else pixels,
                        cachedOnly = !online).image)
                    if (bestEdge > 0) break
                }
            }
            if (online && large && first.image != null && bestEdge <= ArtworkResolution.Fallback &&
                primary != url && primary != fallback && canRetryUpgrade(context) && reserveRefresh(primary)
            ) {
                consider(load(context, primary, pixels, refresh = true).image)
            }
            if (online && bestEdge == 0 && first.retryable && canRetryUpgrade(context) && reserveRefresh(primary)) {
                delay(500)
                consider(load(context, primary, pixels).image)
            }
        }
    }

    private fun memoryKey(url: String, pixels: Int): String = when (pixels) {
        ArtworkResolution.Thumbnail -> "$url#pippo-thumbnail"
        ArtworkResolution.Fallback -> "$url#pippo-fallback"
        else -> url
    }

    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    suspend fun prefetch(context: Context, url: String): Boolean {
        val loader = SingletonImageLoader.get(context)
        if (!diskAllowed() || OfflineMode.isOn || DataSaver.isActive(context)) return false
        val disk = loader.diskCache ?: return false
        val preferred = ArtworkResolution.variants(url).preferred
        if ((missing.get(preferred) ?: 0L) > SystemClock.elapsedRealtime()) return true
        return prefetches.get(preferred) {
            speculativeWork.withPermit {
            // Recheck policy after admission, not only when the request was queued.
            if (!diskAllowed() || OfflineMode.isOn || DataSaver.isActive(context)) return@withPermit false
            if (disk.openSnapshot(preferred)?.use { true } == true) true else {
                val request = ImageRequest.Builder(context.applicationContext)
                    .data(preferred)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .decoderFactory(BlackholeDecoder.Factory())
                    .apply { extras[ImageRetry.Skip] = true }
                    .build()
                withTimeoutOrNull(PreferredTimeoutMs) { loader.execute(request) } is SuccessResult
            }
            }
        }
    }

    private fun reserveRefresh(url: String): Boolean = synchronized(refreshAfter) {
        val now = SystemClock.elapsedRealtime()
        if ((refreshAfter.get(url) ?: 0L) > now) return false
        refreshAfter.put(url, now + MissingTtlMs)
        true
    }

    private suspend fun load(
        context: Context, url: String, pixels: Int, cachedOnly: Boolean = false, refresh: Boolean = false,
    ): Attempt =
        requests.get(Request(url, pixels, cachedOnly, refresh)) {
            val loader = SingletonImageLoader.get(context)
            val memoryKey = memoryKey(url, pixels)
            val memory = loader.memoryCache?.get(MemoryCache.Key(memoryKey))
            // A sampled smaller entry is useful as a preview, but Coil must check disk or the
            // network for the real large rendition.
            if (cachedOnly && memory == null && (!diskAllowed() || loader.diskCache?.openSnapshot(url)?.use { true } != true)) {
                return@get Attempt(null)
            }
            val remote = url.startsWith("https://") || url.startsWith("http://")
            if (!cachedOnly && remote && (OfflineMode.isOn || (missing.get(url) ?: 0L) > SystemClock.elapsedRealtime())) {
                return@get Attempt(null)
            }
            val request = ImageRequest.Builder(context.applicationContext)
                .data(url)
                .memoryCacheKey(memoryKey)
                .size(pixels)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .apply {
                    extras[ImageRetry.Skip] = true
                    if (cachedOnly) networkCachePolicy(CachePolicy.DISABLED)
                    if (refresh) {
                        memoryCachePolicy(CachePolicy.DISABLED)
                        diskCachePolicy(CachePolicy.WRITE_ONLY)
                    }
                }
                .build()
            val result = visibleWork.withPermit {
                if (!cachedOnly && remote && OfflineMode.isOn) return@withPermit null
                withTimeoutOrNull(PreferredTimeoutMs) { loader.execute(request) }
            }
            if (refresh && result is SuccessResult) {
                val image = result.image
                val previous = memory?.image
                if (previous == null || maxOf(image.width, image.height) > maxOf(previous.width, previous.height)) {
                    loader.memoryCache?.set(MemoryCache.Key(memoryKey), MemoryCache.Value(image))
                }
            }
            if (result is SuccessResult) return@get Attempt(result.image)
            val error = (result as? ErrorResult)?.throwable
            val code = (error as? HttpException)?.response?.code
            if (!cachedOnly && (code == 404 || code == 410)) {
                missing.put(url, SystemClock.elapsedRealtime() + MissingTtlMs)
            }
            Attempt(null, result == null || error is IOException || code == 408 || (code != null && code >= 500))
        }

    private fun canRetryUpgrade(context: Context): Boolean {
        if (OfflineMode.isOn || DataSaver.isActive(context) ||
            PreferencesCache.loaded()?.get(com.bhavishyadalal.pippo.constants.MaxImageCacheSizeKey) == 0
        ) return false
        val network = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = network.getNetworkCapabilities(network.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
