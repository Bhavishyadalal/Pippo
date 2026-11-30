package com.bhavishyadalal.pippo.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkResolutionTest {
    @Test
    fun photoVariantsUseLongestEdgeAndRemoveLegacyCrop() {
        val url = "https://lh3.googleusercontent.com/music-art=w544-h544-p-l90-rj"
        val variants = ArtworkResolution.variants(url)
        assertEquals("https://lh3.googleusercontent.com/music-art=s1200", variants.preferred)
        assertEquals("https://lh3.googleusercontent.com/music-art=s768", variants.fallback)
        assertEquals("https://lh3.googleusercontent.com/music-art=s128", ArtworkResolution.atSize(url, ArtworkResolution.Thumbnail))
    }

    @Test
    fun youtubeUsesNativeRenditionsWithoutChangingTheVideoId() {
        val url = "https://i.ytimg.com/vi/maxresdefault.jpg/hqdefault.jpg?sqp=query"
        val variants = ArtworkResolution.variants(url)
        assertEquals("https://i.ytimg.com/vi/maxresdefault.jpg/maxresdefault.jpg?sqp=query", variants.preferred)
        assertEquals(url, variants.fallback)
        assertEquals(
            "https://i.ytimg.com/vi/maxresdefault.jpg/mqdefault.jpg?sqp=query",
            ArtworkResolution.atSize(url, ArtworkResolution.Thumbnail),
        )
    }

    @Test
    fun unknownSignedAndLocalArtworkKeepTheirOriginalUrls() {
        val originals = listOf(
            "https://cdn.example.org/art=w500-h300?signature=value",
            "https://lh3.googleusercontent.com/signed-art=w500?signature=value",
            "https://i.ytimg.com.example.net/vi/video/hqdefault.jpg",
            "https://i.ytimg.com/vi_webp/video/hqdefault.webp",
            "content://media/external/audio/albumart/42",
            "file:///covers/cover.jpg",
        )
        for (url in originals) {
            assertEquals(ArtworkResolution.Variants(url, url), ArtworkResolution.variants(url))
        }
    }
}
