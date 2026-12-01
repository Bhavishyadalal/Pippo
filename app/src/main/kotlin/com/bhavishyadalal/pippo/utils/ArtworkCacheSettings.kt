package com.bhavishyadalal.pippo.utils

import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ImageResult
import com.bhavishyadalal.pippo.constants.MaxImageCacheSizeKey
import com.bhavishyadalal.pippo.constants.OfflineModeKey
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

internal object ArtworkCacheSettings : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val settings = PreferencesCache.loaded()
        val offline = OfflineMode.isOn || settings?.get(OfflineModeKey) == true
        val noDisk = settings == null || settings[MaxImageCacheSizeKey] == 0
        if (!noDisk && !offline) return chain.proceed()
        val request = chain.request.newBuilder()
            .apply {
                if (noDisk) diskCachePolicy(CachePolicy.DISABLED)
                if (offline) networkCachePolicy(CachePolicy.DISABLED)
            }.build()
        return chain.withRequest(request).proceed()
    }
}

// Artwork shares its own connections, without provider headers, cookie jars or audio traffic.
internal fun imageHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .followAppProxy()
    .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
    .addInterceptor { chain ->
        if (OfflineMode.isOn || PreferencesCache.loaded()?.get(OfflineModeKey) == true) {
            throw java.io.IOException("Artwork unavailable in offline mode")
        }
        chain.proceed(chain.request())
    }
    .build()
