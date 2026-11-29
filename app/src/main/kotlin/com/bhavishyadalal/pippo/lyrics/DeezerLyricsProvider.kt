// DeezerLyricsProvider.kt

package com.bhavishyadalal.pippo.lyrics

import android.content.Context
import com.music.directlyrics.Deezer
import com.bhavishyadalal.pippo.constants.EnableDeezerKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get

object DeezerLyricsProvider : LyricsProvider {
    override val name = "Deezer"
    override fun isEnabled(context: Context): Boolean = context.dataStore[EnableDeezerKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): Result<String> = Deezer.getLyrics(title, artist, duration)
}
