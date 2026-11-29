// QQMusicLyricsProvider.kt

package com.bhavishyadalal.pippo.lyrics

import android.content.Context
import com.music.directlyrics.QQMusic
import com.bhavishyadalal.pippo.constants.EnableQQMusicKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get

object QQMusicLyricsProvider : LyricsProvider {
    override val name = "QQMusic"
    override fun isEnabled(context: Context): Boolean = context.dataStore[EnableQQMusicKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): Result<String> = QQMusic.getLyrics(title, artist, duration)
}
