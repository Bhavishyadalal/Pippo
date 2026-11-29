// YouLyPlusLyricsProvider.kt

package com.bhavishyadalal.pippo.lyrics

import android.content.Context
import com.music.youlyplus.YouLyPlus
import com.bhavishyadalal.pippo.constants.EnableYouLyPlusKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.get

object YouLyPlusLyricsProvider : LyricsProvider {
    override val name = "YouLyPlus"

    override fun isEnabled(context: Context): Boolean =
        context.dataStore[EnableYouLyPlusKey] ?: true

    override suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): Result<String> = YouLyPlus.getLyrics(title, artist, duration, album, id)

    override suspend fun getAllLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
        callback: (String) -> Unit,
    ) {
        YouLyPlus.getAllLyrics(title, artist, duration, album, id, null, callback)
    }
}
