// ScrobbleQueue.kt

package com.bhavishyadalal.pippo.scrobble

import android.util.AtomicFile
import com.music.lastfm.ScrobbleTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.File

/** A play waiting to be sent, and the services that still need it. */
@Serializable
internal data class PendingScrobble(
    val track: ScrobbleTrack,
    /** When it started playing, in seconds since 1970. */
    val startedAt: Long,
    val sites: Set<ScrobbleSite>,
    val owners: Map<ScrobbleSite, String> = emptyMap(),
)

/**
 * Plays waiting to be sent, kept in a file so they outlast the app closing, a reboot, or a week
 * with no signal. Each play remembers which services still need it, so one service being down
 * doesn't hold back the other.
 */
internal class ScrobbleQueue(file: File, private val scope: CoroutineScope) {
    private val file = AtomicFile(file)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(PendingScrobble.serializer())

    /** Read from the file on first use, then kept here. */
    private var dirty = false
    private var retry: Job? = null
    private var plays: MutableList<PendingScrobble>? = null

    private val _size = MutableStateFlow(0)

    /** How many plays are still waiting for at least one service. */
    val size: StateFlow<Int> = _size.asStateFlow()

    /** Reads the file, so [size] is right before anything has been played. */
    suspend fun load() = edit { }

    suspend fun add(play: PendingScrobble) = edit { plays ->
        plays += play
        // weeks offline with music on all day stays well under this; it only stops a runaway file
        while (plays.size > MAX_PLAYS) plays.removeAt(0)
    }

    /** The oldest plays [site] still needs, up to [max]. Plays too old for any service to take are dropped. */
    suspend fun nextFor(site: ScrobbleSite, owner: String, max: Int): List<PendingScrobble> = edit { plays ->
        val oldest = System.currentTimeMillis() / 1000 - MAX_AGE_SECONDS
        plays.removeAll { it.startedAt < oldest }
        plays.filter { site in it.sites && it.owners[site] == owner }.take(max)
    }

    /** Migrate only records demonstrably owned by the authenticated previous session.
     * Never assign unowned legacy history to the currently signed-in account.
     */
    suspend fun rebind(site: ScrobbleSite, previousOwner: String, accountOwner: String) {
        edit(requireDurable = true) { plays ->
            if (previousOwner != accountOwner) {
                plays.replaceAll { play ->
                    if (site in play.sites && play.owners[site] == previousOwner)
                        play.copy(owners = play.owners + (site to accountOwner))
                    else play
                }
            }
            Unit
        }
    }

    /** [sent] reached [site]. A play no other service is waiting for is done with. */
    suspend fun markSent(site: ScrobbleSite, sent: List<PendingScrobble>) =
        withContext(kotlinx.coroutines.NonCancellable) { acknowledge(site, sent) }

    private suspend fun acknowledge(site: ScrobbleSite, sent: List<PendingScrobble>) = edit { plays ->
        // by play rather than by object: the other service may have been marked in between
        val done = sent.mapTo(HashSet()) { Triple(it.startedAt, it.track, it.owners[site]) }
        plays.replaceAll { if (Triple(it.startedAt, it.track, it.owners[site]) in done) it.copy(sites = it.sites - site) else it }
        plays.removeAll { it.sites.isEmpty() }
    }

    /** Signed out of [site]: nothing waiting for it can be sent any more. */
    suspend fun forget(site: ScrobbleSite) = edit { plays ->
        plays.replaceAll { it.copy(sites = it.sites - site) }
        plays.removeAll { it.sites.isEmpty() }
    }

    private suspend fun <T> edit(requireDurable: Boolean = false, change: (MutableList<PendingScrobble>) -> T): T =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val plays = this@ScrobbleQueue.plays ?: read().also { this@ScrobbleQueue.plays = it }
                val before = plays.toList()
                val result = change(plays)
                dirty = dirty || plays != before
                if (dirty && !persist(plays)) {
                    retryPersistence()
                    _size.value = plays.size
                    if (requireDurable) throw java.io.IOException("Could not persist scrobble ownership")
                }
                _size.value = plays.size
                result
            }
        }

    private fun read(): MutableList<PendingScrobble> {
        val bytes = try {
            file.readFully()
        } catch (error: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw error
            return mutableListOf()
        }
        val content = bytes.decodeToString()
        try {
            return json.decodeFromString(serializer, content).toMutableList()
        } catch (error: kotlinx.serialization.SerializationException) {
            val backup = File(file.baseFile.parentFile, "scrobble-queue-corrupt-${java.util.UUID.randomUUID()}.json")
            try {
                backup.outputStream().use { stream ->
                    stream.write(bytes)
                    stream.fd.sync()
                }
            } catch (writeError: java.io.IOException) {
                backup.delete()
                throw writeError
            }
            Timber.tag(LOG_TAG).w(error, "Malformed scrobble queue preserved in private storage")
            dirty = true
            val entries = try {
                json.parseToJsonElement(content) as? kotlinx.serialization.json.JsonArray
            } catch (_: kotlinx.serialization.SerializationException) {
                null
            }
            return entries.orEmpty().mapNotNull { entry ->
                try {
                    json.decodeFromJsonElement(PendingScrobble.serializer(), entry)
                } catch (_: kotlinx.serialization.SerializationException) {
                    null
                }
            }.toMutableList()
        }
    }

    private fun persist(plays: List<PendingScrobble>): Boolean {
        try {
            val stream = file.startWrite()
            try {
                stream.write(json.encodeToString(serializer, plays).encodeToByteArray())
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                throw error
            }
            dirty = false
            return true
        } catch (error: Exception) {
            Timber.tag(LOG_TAG).w(error, "Couldn't persist the pending scrobble queue")
            return false
        }
    }

    private fun retryPersistence() {
        if (retry?.isActive == true) return
        retry = scope.launch(Dispatchers.IO) {
            var wait = 1_000L
            while (true) {
                delay(wait)
                if (mutex.withLock { !dirty || plays?.let(::persist) == true }) return@launch
                wait = (wait * 2).coerceAtMost(60_000L)
            }
        }
    }

    private companion object {
        const val LOG_TAG = "Scrobble"
        const val MAX_PLAYS = 5000

        /** Last.fm turns away scrobbles more than two weeks old. */
        const val MAX_AGE_SECONDS = 14L * 24 * 60 * 60
    }
}
