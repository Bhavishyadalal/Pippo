// PoTokenGenerator.kt

package com.mochyy.mochymusic.utils.potoken

import android.os.SystemClock
import android.webkit.CookieManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import com.mochyy.mochymusic.utils.cipher.CipherDeobfuscator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

class PoTokenGenerator {
    private val TAG = "PoTokenGenerator"

    /**
     * Any well-known video id works to boot the engine; the resulting player token is discarded
     * and only the session token it mints alongside is kept.
     */
    private val PREWARM_VIDEO_ID = "dQw4w9WgXcQ"

    private companion object {
        const val MINT_COOLDOWN_MS = 5 * 60 * 1000L
    }

    private val webViewSupported by lazy { runCatching { CookieManager.getInstance() }.isSuccess }
    @Volatile private var webViewBadImpl = false

    /**
     * After a failed mint we stop trying for a while. A cold start costs up to 45 seconds, and
     * paying that on every single track turns a broken BotGuard into a player that looks frozen.
     */
    @Volatile
    private var mintCooldownUntilMs = 0L

    private val webPoTokenGenLock = Mutex()
    private class SessionReplacedException : Exception("Token session changed")
    private class Session(val id: String, val engine: PoTokenWebView, val token: String)

    @Volatile private var session: Session? = null

    val hasSessionToken: Boolean
        get() = session?.engine?.isExpired == false

    /**
     * Boot the BotGuard engine ahead of playback.
     *
     * A cold start costs tens of seconds. Paying that inside the ExoPlayer resolver stalls the
     * first track, and if it gives up we fall through to a client that can only serve YouTube's
     * ~32 second preview window - so the cold start itself can look like a playback bug.
     */
    suspend fun preWarm(sessionId: String) {
        if (poTokenFor(PREWARM_VIDEO_ID, sessionId) != null) {
            Timber.tag(TAG).d("PoToken pre-warm complete")
        } else {
            Timber.tag(TAG).w("PoToken pre-warm did not produce a token")
        }
    }

    /**
     * Suspend entry point. Prefer this on the playback path - the blocking variant pins the
     * ExoPlayer loading thread for however long BotGuard takes.
     */
    suspend fun poTokenFor(videoId: String, sessionId: String): PoTokenResult? {
        if (!webViewSupported || webViewBadImpl) return null
        if (SystemClock.elapsedRealtime() < mintCooldownUntilMs) {
            Timber.tag(TAG).d("Skipping poToken mint - cooling down after a failure")
            return null
        }
        return try {
            getWebClientPoToken(videoId, sessionId, retryFor = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SessionReplacedException) {
            Timber.tag(TAG).d("Discarding request for a replaced session")
            null
        } catch (e: BadWebViewException) {
            Timber.tag(TAG).e("Could not obtain poToken because WebView is broken")
            webViewBadImpl = true
            null
        } catch (e: Exception) {
            Timber.tag(TAG).e("Token generation failed (%s)", e.javaClass.simpleName)
            startMintCooldown()
            null
        }
    }

    private fun startMintCooldown() {
        mintCooldownUntilMs = SystemClock.elapsedRealtime() + MINT_COOLDOWN_MS
    }

    @androidx.annotation.WorkerThread
    fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            Timber.tag(TAG).w("Refusing a blocking playback request on the UI thread")
            return null
        }
        if (!webViewSupported || webViewBadImpl) {
            Timber.tag(TAG).d("WebView not available: supported=$webViewSupported, badImpl=$webViewBadImpl")
            return null
        }

        return try {
            runBlocking { getWebClientPoToken(videoId, sessionId, retryFor = null) }
        } catch (replaced: SessionReplacedException) {
            Timber.tag(TAG).d("Discarding request for a replaced session")
            null
        } catch (e: Exception) {
            when (e) {
                is BadWebViewException -> {
                    Timber.tag(TAG).e("Could not obtain poToken because WebView is broken")
                    webViewBadImpl = true
                    null
                }
                else -> throw e
            }
        }
    }

    private suspend fun getWebClientPoToken(
        videoId: String,
        sessionId: String,
        retryFor: Session?,
    ): PoTokenResult {
        var created = false
        val current = webPoTokenGenLock.withLock {
            val previous = session
            if (retryFor != null && previous?.id != sessionId) throw SessionReplacedException()
            if (previous != null && previous !== retryFor &&
                previous.id == sessionId && !previous.engine.isExpired
            ) {
                previous
            } else {
                session = null
                if (previous != null) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) { previous.engine.close() }
                }
                val engine = PoTokenWebView.getNewPoTokenGenerator(CipherDeobfuscator.appContext)
                val token = try {
                    engine.generatePoToken(sessionId)
                } catch (failure: Throwable) {
                    withContext(NonCancellable + Dispatchers.Main.immediate) { engine.close() }
                    throw failure
                }
                created = true
                Session(sessionId, engine, token).also { session = it }
            }
        }

        val playerPot = try {
            current.engine.generatePoToken(videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A newer request may already have rotated the session while this one was waiting.
            if (session !== current) throw SessionReplacedException()
            if (created || retryFor != null) throw e
            Timber.tag(TAG).w("Token request failed (%s), retrying once", e.javaClass.simpleName)
            return getWebClientPoToken(videoId, sessionId, retryFor = current)
        }

        if (session !== current) throw SessionReplacedException()
        return PoTokenResult(
            playerRequestPoToken = current.token,
            streamingDataPoToken = playerPot,
        )
    }
}
