// NetEaseLyricsProvider.kt

package com.bhavishyadalal.pippo.lyrics

import android.content.Context
import com.music.directlyrics.NetEase
import com.bhavishyadalal.pippo.constants.EnableNetEaseKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get

object NetEaseLyricsProvider : LyricsProvider {
    override val name = "NetEase"
    override fun isEnabled(context: Context): Boolean = context.dataStore[EnableNetEaseKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): Result<String> = NetEase.getLyrics(title, artist, duration)
}
