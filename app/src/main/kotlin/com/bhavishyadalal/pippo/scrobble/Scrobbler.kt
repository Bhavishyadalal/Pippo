// Scrobbler.kt

package com.bhavishyadalal.pippo.scrobble

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.datastore.preferences.core.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.bhavishyadalal.pippo.R
import com.bhavishyadalal.pippo.constants.LastFMUseNowPlaying
import com.bhavishyadalal.pippo.constants.LastFMUseSendLikes
import com.bhavishyadalal.pippo.utils.OfflineMode
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.editRemovingSecrets
import com.music.lastfm.Audioscrobbler
import com.music.lastfm.AudioscrobblerException
import com.music.lastfm.ScrobbleTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends what's played to Last.fm and Libre.fm. Every play is saved to [ScrobbleQueue] first and
 * sent from there, so nothing is lost offline: what's left is tried again once there's a network,
 * by WorkManager if the app is closed by then. Now Playing goes straight out and is never queued,
 * since it means nothing once the song is over.
 */
@Singleton
class Scrobbler @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ScrobbleQueue(File(context.filesDir, "scrobble_queue.json"), scope)
    private val sending = Mutex()
    // Lock order: sending -> accountChanges -> queue. Account paths never acquire
    // sending, and accountChanges is not held during a network request.
    private val accountChanges = Mutex()
    private val loginOwners = HashMap<ScrobbleSite, Any>()

    /** Plays still waiting to be sent, for the settings page. */
    val pending: StateFlow<Int> get() = queue.size

    init {
        // plays left from last time go out as soon as the app is back
        scope.launch {
            try {
                queue.load()
                if (queue.size.value > 0) send()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(LOG_TAG).w(error, "Could not load the scrobble queue")
            }
        }
    }

    fun nowPlaying(track: ScrobbleTrack) {
        if (OfflineMode.isOn) return
        scope.launch {
            if (context.dataStore.data.first()[LastFMUseNowPlaying] == false) return@launch
            for ((site, session) in sites(includePaused = false)) {
                try {
                    if (OfflineMode.isOn) return@launch
                    if (context.dataStore.data.first()[site.sessionKey] != session) continue
                    site.api.updateNowPlaying(session, track)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // nothing to keep: by the next try it's another song
                    if (e is AudioscrobblerException && e.isSignedOut) signedOut(site, session)
                    Timber.tag(LOG_TAG).d(e, "${site.label} Now Playing didn't go through")
                }
            }
        }
    }

    /** A play that counted, which started at [startedAt] (seconds since 1970). */
    fun scrobble(track: ScrobbleTrack, startedAt: Long) {
        scope.launch {
            try {
                val queued = accountChanges.withLock {
                    val prefs = context.dataStore.data.first()
                    val owners = ScrobbleSite.entries.mapNotNull { site ->
                        val session = prefs[site.sessionKey]?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                        if (prefs[site.enabledKey] == false) return@mapNotNull null
                        site to ownerFor(site, prefs[site.usernameKey], session)
                    }.toMap()
                    if (owners.isEmpty()) false else {
                        queue.add(PendingScrobble(track, startedAt, owners.keys, owners))
                        true
                    }
                }
                if (queued) send()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(LOG_TAG).w(error, "Could not enqueue scrobble")
            }
        }
    }

    /** A like here becomes a love there, when the user asked for that. */
    fun love(artist: String, track: String, love: Boolean) {
        if (OfflineMode.isOn || artist.isBlank()) return
        scope.launch {
            if (context.dataStore.data.first()[LastFMUseSendLikes] != true) return@launch
            for ((site, session) in sites(includePaused = false)) {
                try {
                    if (OfflineMode.isOn) return@launch
                    if (context.dataStore.data.first()[site.sessionKey] != session) continue
                    site.api.love(session, artist, track, love)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is AudioscrobblerException && e.isSignedOut) signedOut(site, session)
                    Timber.tag(LOG_TAG).d(e, "${site.label} love didn't go through")
                }
            }
        }
    }

    /**
     * Sends what's waiting, a batch at a time, until each service has it all or can't take more
     * right now. False when something has to be tried again later (no network, the service down),
     * which also books that try.
     */
    suspend fun send(): Boolean = sending.withLock {
        // offline mode keeps the app off the network; the next play after it's turned off sends these
        if (OfflineMode.isOn) return@withLock true
        var allSent = true
        // paused services still get plays from before the pause
        for ((site, session) in sites(includePaused = true)) {
            while (true) {
                if (OfflineMode.isOn) return@withLock false
                val batch = try {
                    accountChanges.withLock batchLock@{
                        val prefs = context.dataStore.data.first()
                        if (prefs[site.sessionKey] != session) return@batchLock emptyList<PendingScrobble>()
                        val owner = ownerFor(site, prefs[site.usernameKey], session)
                        queue.rebind(site, queueOwner(session), owner)
                        queue.nextFor(site, owner, Audioscrobbler.MAX_BATCH)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(LOG_TAG).w(error, "Could not read pending scrobbles")
                    allSent = false
                    break
                }
                if (batch.isEmpty()) break
                try {
                    if (OfflineMode.isOn) return@withLock false
                    if (context.dataStore.data.first()[site.sessionKey] != session) break
                    site.api.scrobble(session, batch.map { it.track to it.startedAt })
                    queue.markSent(site, batch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AudioscrobblerException) {
                    when {
                        e.isSignedOut -> {
                            signedOut(site, session)
                            break
                        }
                        // turned down for good (bad song data): kept, it would hold back every play after it
                        e.isRejected -> {
                            Timber.tag(LOG_TAG).w(e, "${site.label} turned down ${batch.size} scrobbles")
                            queue.markSent(site, batch)
                        }
                        else -> {
                            allSent = false
                            break
                        }
                    }
                } catch (e: Exception) {
                    // no network, most likely
                    Timber.tag(LOG_TAG).d(e, "${site.label} scrobbles will be sent later")
                    allSent = false
                    break
                }
            }
        }
        if (!allSent) sendLater()
        allSent
    }

    // ---- signing in and out ----

    /** signs in from mochy's own form and keeps only the session key, the password is never stored; gives back the account's name */
    suspend fun signIn(site: ScrobbleSite, username: String, password: String): String {
        val owner = Any()
        accountChanges.withLock { loginOwners[site] = owner }
        try {
            val session = site.api.getMobileSession(username.trim(), password)
            accountChanges.withLock {
                if (loginOwners[site] !== owner) throw CancellationException("Sign-in superseded")
                val previous = context.dataStore.data.first()
                val previousName = previous[site.usernameKey]
                val previousSession = previous[site.sessionKey]
                if (!previousName.isNullOrBlank() && !previousSession.isNullOrBlank()) {
                    queue.rebind(site, queueOwner(previousSession), ownerFor(site, previousName, previousSession))
                }
                // Histories belonging to different accounts remain isolated.
                context.dataStore.edit {
                    it[site.sessionKey] = session.key
                    it[site.usernameKey] = session.name
                    it[site.enabledKey] = true
                }
            }
            scope.launch {
                try {
                    send()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag(LOG_TAG).w(error, "Could not resume scrobbling after sign-in")
                    sendLater()
                }
            }
            return session.name
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                accountChanges.withLock {
                    if (loginOwners[site] === owner) loginOwners.remove(site)
                }
            }
        }
    }

    suspend fun signOut(site: ScrobbleSite) {
        accountChanges.withLock {
            loginOwners.remove(site)
            clearAccount(site)
            queue.forget(site)
        }
    }

    private suspend fun clearAccount(site: ScrobbleSite) {
        context.dataStore.editRemovingSecrets(site.sessionKey) {
            it.remove(site.sessionKey)
            it.remove(site.usernameKey)
            it.remove(site.enabledKey)
        }
    }

    /** Remote authentication failures may only clear the session which actually failed. */
    private suspend fun signedOut(site: ScrobbleSite, expectedSession: String) {
        val cleared = try {
            accountChanges.withLock {
                val prefs = context.dataStore.data.first()
                if (prefs[site.sessionKey] != expectedSession) return@withLock false
                val name = prefs[site.usernameKey]
                if (!name.isNullOrBlank()) {
                    // Preserve this account's plays for reauthentication; persist before clearing.
                    queue.rebind(site, queueOwner(expectedSession), ownerFor(site, name, expectedSession))
                }
                clearAccount(site)
                true
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(LOG_TAG).w(error, "Could not safely retire scrobble credentials")
            sendLater()
            false
        }
        if (cleared) {
            val message = context.getString(R.string.scrobble_signed_out, site.label)
            Handler(Looper.getMainLooper()).post { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
        }
    }

    /** Signed-in services and their session keys; paused ones only with [includePaused]. */
    private suspend fun sites(includePaused: Boolean): List<Pair<ScrobbleSite, String>> {
        val prefs = context.dataStore.data.first()
        return ScrobbleSite.entries.mapNotNull { site ->
            val session = prefs[site.sessionKey]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (!includePaused && prefs[site.enabledKey] == false) return@mapNotNull null
            site to session
        }
    }

    /** Hands the rest to WorkManager, which waits for a network and survives the app closing. */
    private fun sendLater() {
        val request = OneTimeWorkRequestBuilder<ScrobbleSendWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    private fun ownerFor(site: ScrobbleSite, username: String?, session: String): String =
        if (username.isNullOrBlank()) queueOwner(session)
        else queueOwner("pippo-account-v1:" + site.name + ":" + username.trim().lowercase(java.util.Locale.ROOT))

    private fun queueOwner(session: String): String = android.util.Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(session.encodeToByteArray()),
        android.util.Base64.NO_WRAP,
    )

    private companion object {
        const val LOG_TAG = "Scrobble"
        const val WORK_NAME = "scrobble_send"
    }
}
