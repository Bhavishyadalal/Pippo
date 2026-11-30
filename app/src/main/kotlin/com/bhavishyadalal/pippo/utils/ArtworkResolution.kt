package com.bhavishyadalal.pippo.utils

import java.net.URI

internal object ArtworkResolution {
    const val Preferred = 1200
    const val Fallback = 768
    const val Thumbnail = 128

    data class Variants(val preferred: String, val fallback: String)

    fun variants(url: String): Variants = Variants(atSize(url, Preferred), atSize(url, Fallback))

    fun atSize(url: String, pixels: Int): String {
        val uri = runCatching { URI(url) }.getOrNull() ?: return url
        if (uri.scheme !in setOf("http", "https") || uri.rawUserInfo != null) return url
        if (uri.host == "i.ytimg.com") {
            val name = when {
                pixels >= Preferred -> "maxresdefault.jpg"
                pixels <= Thumbnail -> "mqdefault.jpg"
                else -> "hqdefault.jpg"
            }
            return YouTubeThumbnail.replace(url) { "${it.groupValues[1]}$name" }
        }
        // Leave signed and third-party URLs intact. The decoder still limits the decoded size.
        if (uri.rawQuery != null || uri.rawFragment != null) return url
        val host = uri.host ?: return url
        val googlePhoto = GooglePhotoHost.matches(host)
        if (!googlePhoto && host != "yt3.ggpht.com") return url
        val path = uri.rawPath
        if ((!path.startsWith('/') || path.length <= 1) || (googlePhoto && '/' in path.drop(1))) return url
        val suffix = GoogleSize.find(path)?.value
        val base = if (suffix == null) url else url.removeSuffix(suffix)
        // Request a longest-edge bound, leaving the provider's original aspect ratio intact.
        return "$base=s$pixels"
    }

    private val YouTubeThumbnail =
        Regex("(/(?:vi|vi_webp)/[^/]+/)(?:default|mqdefault|hqdefault|sddefault|maxresdefault)\\.jpg(?=[?#]|$)")
    private val GooglePhotoHost = Regex("lh\\d+\\.googleusercontent\\.com")
    private val GoogleSize = Regex("=(?:s|w|h)\\d+(?:-[a-zA-Z0-9]+)*$")
}
