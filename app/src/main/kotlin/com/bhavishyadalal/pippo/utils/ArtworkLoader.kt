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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal object ArtworkLoader {
    private data class Request(val url: String, val pixels: Int, val cachedOnly: Boolean, val refresh: Boolean)
    private val requests = SharedLookups<Request, Attempt>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val prefetches = SharedLookups<String, Unit>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val missing = LruCache<String, Long>(128)
    private val refreshAfter = LruCache<String, Long>(128)
    private const val PreferredTimeoutMs = 4_000L
    private const val RetryDelayMs = 5_000L
    private const val MissingTtlMs = 5 * 60_000L

    private data class Attempt(val image: Image?, val retryable: Boolean = false)

    suspend fun display(context: Context, url: String, large: Boolean, allowNetwork: Boolean, show: (Image) -> Unit) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            val pixels = if (large) ArtworkResolution.Preferred else ArtworkResolution.Thumbnail
            load(context, url, pixels).image?.let(show)
            return
        }
        val online = allowNetwork && !OfflineMode.isOn
        val variants = ArtworkResolution.variants(url)
        val preferred = variants.preferred
        val fallback = variants.fallback
        if (!large) {
            val thumbnail = ArtworkResolution.atSize(url, ArtworkResolution.Thumbnail)
            val pixels = ArtworkResolution.Thumbnail
            val cached = listOf(thumbnail, fallback, url, preferred).distinct().firstNotNullOfOrNull {
                load(context, it, pixels, cachedOnly = true).image
            }
            val image = cached ?: if (online) {
                listOf(thumbnail, fallback, url).distinct().firstNotNullOfOrNull {
                    load(context, it, pixels).image
                }
            } else null
            image?.let(show)
            return
        }

        var bestEdge = 0
        fun consider(image: Image?) {
            if (image == null) return
            val edge = maxOf(image.width, image.height)
            if (edge <= bestEdge) return
            bestEdge = edge
            show(image)
        }

        val cachedPreferred = load(context, preferred, ArtworkResolution.Preferred, cachedOnly = true).image
        consider(cachedPreferred)
        if (bestEdge > ArtworkResolution.Fallback) return

        val legacy = url.resize(ArtworkResolution.Preferred, ArtworkResolution.Preferred)
        if (legacy != preferred) {
            consider(load(context, legacy, ArtworkResolution.Preferred, cachedOnly = true).image)
            if (bestEdge > ArtworkResolution.Fallback) return
        }

        val alternatives = listOf(fallback, url).distinct().filter { it != preferred }
        val previousFallback = url.resize(ArtworkResolution.Fallback, ArtworkResolution.Fallback)
        for (candidate in (alternatives + previousFallback).distinct()) {
            if (candidate == preferred) continue
            consider(load(context, candidate, ArtworkResolution.Fallback, cachedOnly = true).image)
            if (bestEdge >= ArtworkResolution.Fallback) break
        }
        if (!online) return

        try {
            prefetches.awaitPending(preferred)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Speculative disk warming may fail. Foreground loading still gets its own attempt.
        }
        val refresh = cachedPreferred != null && bestEdge <= ArtworkResolution.Fallback &&
            preferred != fallback && preferred != url && canRetryUpgrade(context) && reserveRefresh(preferred)
        val first = if (cachedPreferred == null || refresh) {
            load(context, preferred, ArtworkResolution.Preferred, refresh = refresh)
        } else Attempt(cachedPreferred)
        consider(first.image)
        if (bestEdge < ArtworkResolution.Fallback) {
            for (candidate in alternatives) {
                consider(load(context, candidate, ArtworkResolution.Fallback).image)
                if (bestEdge >= ArtworkResolution.Fallback) break
            }
        }
        if (first.retryable) {
            delay(RetryDelayMs)
            if (canRetryUpgrade(context) && !refresh) consider(load(context, preferred, ArtworkResolution.Preferred).image)
        }
    }

    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    suspend fun prefetch(context: Context, url: String) {
        val loader = SingletonImageLoader.get(context)
        val disk = loader.diskCache ?: return
        if (OfflineMode.isOn) return
        val preferred = ArtworkResolution.variants(url).preferred
        if ((missing.get(preferred) ?: 0L) > SystemClock.elapsedRealtime()) return
        prefetches.get(preferred) {
            if (disk.openSnapshot(preferred)?.use { true } != true) {
                val request = ImageRequest.Builder(context.applicationContext)
                    .data(preferred)
                    .memoryCachePolicy(CachePolicy.DISABLED)
                    .decoderFactory(BlackholeDecoder.Factory())
                    .apply { extras[ImageRetry.Skip] = true }
                    .build()
                withTimeoutOrNull(PreferredTimeoutMs) { loader.execute(request) }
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
            val memoryKey = if (pixels == ArtworkResolution.Thumbnail) "$url#pippo-thumbnail" else url
            val memory = loader.memoryCache?.get(MemoryCache.Key(memoryKey))
            // A sampled smaller entry is useful as a preview, but Coil must check disk or the
            // network for the real large rendition.
            if (cachedOnly && memory == null && loader.diskCache?.openSnapshot(url)?.use { true } != true) {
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
                        memoryCachePolicy(CachePolicy.WRITE_ONLY)
                        diskCachePolicy(CachePolicy.WRITE_ONLY)
                    }
                }
                .build()
            val result = if (cachedOnly) loader.execute(request)
            else withTimeoutOrNull(PreferredTimeoutMs) { loader.execute(request) }
            if (result is SuccessResult) return@get Attempt(result.image)
            val error = (result as? ErrorResult)?.throwable
            val code = (error as? HttpException)?.response?.code
            if (!cachedOnly && (code == 404 || code == 410)) {
                missing.put(url, SystemClock.elapsedRealtime() + MissingTtlMs)
            }
            Attempt(null, result == null || error is IOException || code == 408 || (code != null && code >= 500))
        }

    private fun canRetryUpgrade(context: Context): Boolean {
        if (OfflineMode.isOn || DataSaver.isActive(context)) return false
        val network = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = network.getNetworkCapabilities(network.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}
