// LyricsScreenViewModel.kt

package com.bhavishyadalal.pippo.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bhavishyadalal.pippo.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.LyricsEntity
import com.bhavishyadalal.pippo.lyrics.LyricsHelper
import com.mochyy.mochymusic.models.MediaMetadata
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LyricsScreenViewModel
@Inject
constructor(
    private val lyricsHelper: LyricsHelper,
    // Exposed so the lyrics screen can hand it to LyricsTranslationHelper, which persists a
    // finished translation against the song row.
    val database: MusicDatabase,
) : ViewModel() {
    private val requestedIds = mutableSetOf<String>()
    private val lastAttempts = LinkedHashMap<String, Long>(128, 0.75f, true)

    fun ensureLyricsLoaded(mediaMetadata: MediaMetadata) {
        val id = mediaMetadata.id
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(requestedIds) {
            if (id in requestedIds || lastAttempts[id]?.let { now - it < 30_000L } == true) return
            requestedIds.add(id)
        }

        val request = viewModelScope.launch(Dispatchers.IO) {
            val existing = database.lyrics(id).first()
            // YouLyPlus and Paxsenix used to join syllables with spaces ("wa nt yo u"). Their
            // converters are fixed, but lyrics cached before that keep the split text forever, so
            // a cached copy from either that still reads as syllable-split is fetched again once.
            val staleSyllableSplit = existing != null &&
                existing.provider in SyllableFixedProviders &&
                com.bhavishyadalal.pippo.lyrics.LyricsUtils.isSyllableSplit(existing.lyrics)
            // V12/V13 can persist an automatic Unknown/NOT_FOUND row after a
            // transient failure. Retry it on a later visit, without replacing manual text.
            val retryNegative = existing?.lyrics == LyricsEntity.LYRICS_NOT_FOUND && existing.provider == "Unknown"
            if (existing != null && !staleSyllableSplit && !retryNegative) return@launch

            val lyricsWithProvider = lyricsHelper.getLyrics(mediaMetadata)
            // nothing was asked: not a "not found" to keep
            if (lyricsWithProvider.provider == com.bhavishyadalal.pippo.lyrics.LyricsHelper.NoConnectionProvider) return@launch
            if (existing != null && lyricsWithProvider.lyrics == LyricsEntity.LYRICS_NOT_FOUND) return@launch
            database.withTransaction {
                if (lyrics(id).first() != existing) return@withTransaction
                upsert(
                    LyricsEntity(
                        id = id,
                        lyrics = lyricsWithProvider.lyrics,
                        provider = lyricsWithProvider.provider,
                    ),
                )
            }
        }
        request.invokeOnCompletion {
            synchronized(requestedIds) {
                requestedIds.remove(id)
                lastAttempts[id] = android.os.SystemClock.elapsedRealtime()
                while (lastAttempts.size > 128) lastAttempts.remove(lastAttempts.keys.first())
            }
        }
    }
}

private val SyllableFixedProviders = setOf("YouLyPlus", "Paxsenix")
