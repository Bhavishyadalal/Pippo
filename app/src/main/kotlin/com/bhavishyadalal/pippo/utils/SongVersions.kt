// SongVersions.kt

package com.bhavishyadalal.pippo.utils

import com.bhavishyadalal.pippo.ui.player.normalizeCanvasArtistName
import com.bhavishyadalal.pippo.ui.player.normalizeCanvasSongTitle
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.music.innertube.models.WatchEndpoint.WatchEndpointMusicSupportedConfigs.WatchEndpointMusicConfig.Companion.MUSIC_VIDEO_TYPE_ATV
import com.music.innertube.models.YTItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * lists the app puts together itself (YouTube's feed rows, the charts) play songs, not videos. a
 * music video in one is swapped for the song version, which brings the album cover with it. a video
 * with no song version keeps playing its own audio but gets the album cover from iTunes and is
 * treated as a song, so the player shows that cover instead of starting the video.
 *
 * the video rows (Live Shows, Music Videos, the Videos search tab) never come through here.
 */
object SongVersions {

    private data class Key(val id: String, val title: String, val artists: String, val locale: String, val account: Int)
    private data class Cached(val song: SongItem, val expires: Long)
    private val resolved = LruCache<Key, Cached>(384)
    private val pending = com.bhavishyadalal.pippo.modules.SharedLookups<Key, SongItem>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )
    private fun key(video: SongItem) = Key(video.id, video.title,
        video.artists.joinToString { it.name }, YouTube.locale.toString(), YouTube.cookie?.hashCode() ?: 0)
    private fun cached(key: Key): SongItem? = resolved.get(key)?.takeIf {
        it.expires > android.os.SystemClock.elapsedRealtime()
    }?.song

    internal fun cachedSongs(items: List<YTItem>): List<YTItem> = items.mapNotNull { item ->
        if (item is SongItem && item.isVideoSong) cached(key(item)) else item
    }.distinctBy { it.id }
    private val gate = Semaphore(4)

    private val client by lazy {
        OkHttpClient.Builder()
            .followAppProxy()
            .callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    suspend fun preferSongs(items: List<YTItem>): List<YTItem> = coroutineScope {
        items.chunked(16).flatMap { chunk ->
            chunk.map { item ->
                async { if (item is SongItem && item.isVideoSong) songVersion(item) else item }
            }.awaitAll()
        }.distinctBy { it.id }
    }

    suspend fun songVersion(video: SongItem): SongItem {
        val lookupKey = key(video)
        cached(lookupKey)?.let { return it }
        if (OfflineMode.isOn) return video
        return pending.get(lookupKey) {
            gate.withPermit {
                cached(lookupKey)?.let { return@withPermit it }
                if (OfflineMode.isOn || key(video) != lookupKey) return@withPermit video
                val result = findSong(video) ?: withItunesCover(video) ?: video
                currentCoroutineContext().ensureActive()
                if (key(video) == lookupKey) resolved.put(lookupKey, Cached(result,
                    android.os.SystemClock.elapsedRealtime() + if (result == video) 60_000L else 1_800_000L))
                result
            }
        }
    }

    // the album version of a music video known only by its name and artists, for lining the video up with it; null when there isn't one
    suspend fun songVersionId(videoTitle: String, artists: String): String? = gate.withPermit { findSong(videoTitle, artists) }?.id

    // the artist's other uploads of the same song (another release, its music video), closest length first, for when youtube won't serve this one
    suspend fun otherUploads(videoId: String, title: String, artists: String, lengthSeconds: Int): List<SongItem> {
        val artist = normalizeCanvasArtistName(artists.removeSuffix(" - Topic"))
        val name = normalizeCanvasSongTitle(stripArtistPrefix(title, artist))
        if (name.length < 2 || artist.length < 2) return emptyList()

        val found = coroutineScope {
            listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO).map { filter ->
                async { YouTube.search("$name $artist", filter).getOrNull()?.items.orEmpty() }
            }.awaitAll().flatten()
        }
        val wantsOtherTake = OtherTake.containsMatchIn(title)
        return found.asSequence()
            .filterIsInstance<SongItem>()
            .filter { it.id != videoId }
            // a longer intro or outro would leave the lyrics out of step
            .filter { song -> song.duration?.let { abs(it - lengthSeconds) <= STAND_IN_LENGTH_SLACK_SECONDS } == true }
            .filter { sameTitle(normalizeCanvasSongTitle(stripArtistPrefix(it.title, artist)), name) }
            // an upload from anyone but the artist is a lyric video, a cover or a karaoke track
            .filter { song -> song.artists.any { sameArtist(normalizeCanvasArtistName(it.name), artist) } }
            .filter { wantsOtherTake || !OtherTake.containsMatchIn("${it.title} ${it.album?.name.orEmpty()}") }
            .sortedBy { abs((it.duration ?: 0) - lengthSeconds) }
            .distinctBy { it.id }
            .toList()
    }

    private suspend fun findSong(video: SongItem): SongItem? = findSong(video.title, video.artists.joinToString { it.name })

    private suspend fun findSong(videoTitle: String, artists: String): SongItem? {
        val artist = normalizeCanvasArtistName(artists)
        val title = normalizeCanvasSongTitle(stripArtistPrefix(videoTitle, artist))
        if (title.length < 2 || artist.length < 2) return null

        val songs = YouTube.search("$title $artist", YouTube.SearchFilter.FILTER_SONG).getOrNull()
            ?.items.orEmpty()
            .filterIsInstance<SongItem>()
            .filterNot { it.isVideoSong }
        return songs.firstOrNull { song ->
            sameTitle(normalizeCanvasSongTitle(song.title), title) &&
                song.artists.any { sameArtist(normalizeCanvasArtistName(it.name), artist) }
        }
    }

    private suspend fun withItunesCover(video: SongItem): SongItem? = withContext(Dispatchers.IO) {
        val artist = normalizeCanvasArtistName(video.artists.joinToString { it.name })
        val title = normalizeCanvasSongTitle(stripArtistPrefix(video.title, artist))
        if (title.length < 2 || artist.length < 2) return@withContext null

        if (OfflineMode.isOn) return@withContext null
        val cover = try {
            val term = URLEncoder.encode("$title $artist", Charsets.UTF_8.name())
            val request = Request.Builder()
                .url("https://itunes.apple.com/search?term=$term&media=music&entity=song&limit=5")
                .header("User-Agent", "Mozilla/5.0")
                .build()
            val body = fetchCoverJson(request) ?: return@withContext null
            run {
                val results = JSONObject(body).optJSONArray("results")
                    ?: return@run null
                (0 until results.length())
                    .mapNotNull { results.optJSONObject(it) }
                    .firstOrNull { track ->
                        sameTitle(normalizeCanvasSongTitle(track.optString("trackName")), title) &&
                            sameArtist(normalizeCanvasArtistName(track.optString("artistName")), artist)
                    }
                    ?.optString("artworkUrl100")
                    ?.takeIf { it.isNotBlank() }
                    // the same artwork at full size
                    ?.replace("100x100bb", "1200x1200bb")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } ?: return@withContext null

        video.copy(thumbnail = cover, musicVideoType = MUSIC_VIDEO_TYPE_ATV)
    }

    private suspend fun fetchCoverJson(request: Request): String? = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                try {
                    val body = response.use {
                        if (!it.isSuccessful) null else {
                            val source = it.body.source()
                            if (source.request(512L * 1024L + 1)) null else source.readUtf8()
                        }
                    }
                    if (continuation.isActive) continuation.resume(body)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    // "Artist - Title" is how most video titles read
    private fun stripArtistPrefix(title: String, artist: String): String =
        title.replace(Regex("^\\s*${Regex.escape(artist)}\\s*[-–—|:]\\s*", RegexOption.IGNORE_CASE), "")

    private fun sameTitle(a: String, b: String) =
        a.equals(b, ignoreCase = true) ||
            (a.length >= 4 && b.length >= 4 && (a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true)))

    private fun sameArtist(a: String, b: String) =
        a.isNotEmpty() && b.isNotEmpty() && (a.contains(b, ignoreCase = true) || b.contains(a, ignoreCase = true))

    // words that mean a different recording of the song, in its title or its album's name
    private val OtherTake = Regex(
        "\\b(?:live|acoustic|karaoke|instrumental|cover|remix|sped ?up|slowed|reverb|nightcore|piano|demo|8d)\\b",
        RegexOption.IGNORE_CASE,
    )

    private const val STAND_IN_LENGTH_SLACK_SECONDS = 10
}
