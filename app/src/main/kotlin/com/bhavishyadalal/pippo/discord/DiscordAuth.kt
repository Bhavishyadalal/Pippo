// DiscordAuth.kt

package com.bhavishyadalal.pippo.discord

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.bhavishyadalal.pippo.BuildConfig
import com.bhavishyadalal.pippo.constants.DiscordAccessTokenKey
import com.bhavishyadalal.pippo.constants.DiscordLoginStateKey
import com.bhavishyadalal.pippo.constants.DiscordLoginVerifierKey
import com.bhavishyadalal.pippo.constants.DiscordProfileKey
import com.bhavishyadalal.pippo.constants.DiscordRefreshTokenKey
import com.bhavishyadalal.pippo.constants.DiscordTokenExpiresAtKey
import com.bhavishyadalal.pippo.utils.dataStore
import com.bhavishyadalal.pippo.utils.editRemovingSecrets
import com.bhavishyadalal.pippo.utils.SecretStorageException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull
import timber.log.Timber
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/** Where a Discord sign-in is, for the Discord page. */
sealed interface DiscordLogin {
    data object Idle : DiscordLogin
    /** Discord's page is open in the browser */
    data object InBrowser : DiscordLogin
    /** back from the browser, swapping the code for a token */
    data object Finishing : DiscordLogin
    data class Failed(val message: String) : DiscordLogin
}

/**
 * Signing in to Discord on Discord's own page, in the browser. It's OAuth with PKCE, so no secret
 * ships inside Mochy, and the password never passes through it. Discord sends the browser back
 * to discord-<id>:/authorize/callback, and [DiscordLoginActivity] hands that to [finish].
 */
@Singleton
class DiscordAuth @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = Mutex()
    private val authorization = Mutex()
    private var exchangingState: String? = null
    private val json = Json { ignoreUnknownKeys = true }

    private val _login = MutableStateFlow<DiscordLogin>(DiscordLogin.Idle)
    val login: StateFlow<DiscordLogin> = _login.asStateFlow()

    val isConfigured: Boolean get() = ClientId.isNotBlank()

    val signedIn: Flow<Boolean> = context.dataStore.data
        .map { it[DiscordAccessTokenKey] != null }
        .distinctUntilChanged()

    val profile: Flow<DiscordProfile?> = context.dataStore.data
        .map { it[DiscordProfileKey] }
        .distinctUntilChanged()
        .map { DiscordProfile.fromJson(it) }

    /**
     * The page to send the user to. The check value and the PKCE verifier are saved first, since
     * Android may close Mochy while the browser is in front.
     */
    suspend fun loginUri(): Uri {
        val state = randomCode(24)
        val verifier = randomCode(64)
        authorization.withLock {
            exchangingState = null
            context.dataStore.edit {
                it[DiscordLoginStateKey] = state
                it[DiscordLoginVerifierKey] = verifier
            }
            _login.value = DiscordLogin.InBrowser
        }
        return Uri.parse("https://discord.com/oauth2/authorize").buildUpon()
            .appendQueryParameter("client_id", ClientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", RedirectUri)
            .appendQueryParameter("scope", Scopes)
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challengeOf(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
    }

    /** For [DiscordLoginActivity], which closes straight away while this carries on. */
    fun handleRedirect(redirect: Uri) {
        scope.launch { finish(redirect) }
    }

    /** The user came back from the browser, ready or not. */
    suspend fun finish(redirect: Uri) {
        val state = redirect.getQueryParameter("state") ?: return
        val code = redirect.getQueryParameter("code")
        val verifier = authorization.withLock {
            var verified: String? = null
            context.dataStore.edit { prefs ->
                if (prefs[DiscordLoginStateKey] != state) return@edit
                verified = prefs[DiscordLoginVerifierKey]
                prefs.remove(DiscordLoginStateKey)
                prefs.remove(DiscordLoginVerifierKey)
            }
            if (verified == null) return
            if (code == null) {
                _login.value = DiscordLogin.Failed("Discord sign-in was cancelled or refused. Try again.")
                return
            }
            exchangingState = state
            _login.value = DiscordLogin.Finishing
            checkNotNull(verified)
        }
        val authorizationCode = checkNotNull(code)
        try {
            val reply = DiscordHttp.postForm(
                "/oauth2/token",
                mapOf(
                    "client_id" to ClientId,
                    "grant_type" to "authorization_code",
                    "code" to authorizationCode,
                    "redirect_uri" to RedirectUri,
                    "code_verifier" to verifier,
                ),
            )
            check(reply.ok) { "token exchange failed: HTTP ${reply.code}" }
            val token = authorization.withLock {
                if (exchangingState != state) return
                saveTokens(reply.body, newLogin = true)
            } ?: return
            val profile = DiscordProfile.fetch(token)
            authorization.withLock {
                if (exchangingState != state) return
                storeProfile(token, profile)
                exchangingState = null
                _login.value = DiscordLogin.Idle
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            authorization.withLock {
                if (exchangingState != state) return
                exchangingState = null
                Timber.tag(LogTag).w("Discord sign-in failed (%s)", e.javaClass.simpleName)
                _login.value = DiscordLogin.Failed("Couldn't finish signing in to Discord. Check your connection and try again.")
            }
        }
    }

    /** The user closed the browser without finishing; the page goes back to its button. */
    fun cancelWaiting() {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            authorization.withLock {
                if (_login.value != DiscordLogin.InBrowser) return@withLock
                // The browser redirect may still be on its way after the activity resumes.
                _login.value = DiscordLogin.Idle
            }
        }
    }

    fun dismissProblem() {
        if (_login.value is DiscordLogin.Failed) _login.value = DiscordLogin.Idle
    }

    /** A token that still works, renewed first when it's about to run out. Null when signed out. */
    suspend fun accessToken(): String? {
        val prefs = context.dataStore.data.first()
        val token = prefs[DiscordAccessTokenKey] ?: return null
        val expiresAt = prefs[DiscordTokenExpiresAtKey] ?: 0L
        if (expiresAt == 0L || System.currentTimeMillis() < expiresAt - RenewEarlyMs) return token
        return renew(token)
    }

    /**
     * Discord turned [rejected] down. Renew it once; if Discord says the login itself is gone
     * (the user removed Mochy from their authorised apps), sign out so the page says so.
     */
    suspend fun renew(rejected: String): String? = refreshing.withLock {
        val prefs = context.dataStore.data.first()
        val current = prefs[DiscordAccessTokenKey] ?: return@withLock null
        // someone else renewed it while this waited
        if (current != rejected) return@withLock current
        val refreshToken = prefs[DiscordRefreshTokenKey] ?: return@withLock null
        val reply = try {
            DiscordHttp.postForm(
                "/oauth2/token",
                mapOf(
                    "client_id" to ClientId,
                    "grant_type" to "refresh_token",
                    "refresh_token" to refreshToken,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // offline: keep the old one and try again next time
            return@withLock context.dataStore.data.first()[DiscordAccessTokenKey]
        }
        when {
            reply.ok -> try {
                saveTokens(reply.body, expectedAccess = current, expectedRefresh = refreshToken)
            } catch (_: SecretStorageException) {
                context.dataStore.data.first()[DiscordAccessTokenKey]?.takeIf { it == current }
            }
            reply.code in 400..401 -> {
                signOutHere(expectedAccess = current, expectedRefresh = refreshToken)
                null
            }
            else -> context.dataStore.data.first()[DiscordAccessTokenKey]
        }
    }

    /** The name, picture and bio again, for when the page opens: people change them. */
    suspend fun refreshProfile() {
        val token = accessToken() ?: return
        val profile = try {
            DiscordProfile.fetch(token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        storeProfile(token, profile)
    }

    private suspend fun storeProfile(token: String, profile: DiscordProfile) {
        context.dataStore.edit {
            if (it[DiscordAccessTokenKey] == token) it[DiscordProfileKey] = profile.toJson()
        }
    }

    /** Finishes signing out even when the settings screen is closed. */
    fun logOut() {
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val token = authorization.withLock {
                exchangingState = null
                val access = context.dataStore.data.first()[DiscordAccessTokenKey]
                signOutHere()
                _login.value = DiscordLogin.Idle
                access
            }
            if (token != null) {
                runCatching {
                    DiscordHttp.postForm(
                        "/oauth2/token/revoke",
                        mapOf("client_id" to ClientId, "token" to token, "token_type_hint" to "access_token"),
                    )
                }
            }
        }
    }

    /**
     * Older Mochy builds logged in by reading the account's own login token out of a web page.
     * That token can do anything the account can, so it's wiped rather than left lying around.
     */
    suspend fun forgetOldLogin() {
        val prefs = context.dataStore.data.first()
        if (LegacyKeys.none { prefs.contains(it) }) return
        context.dataStore.edit { stored -> LegacyKeys.forEach { stored.remove(it) } }
    }

    private suspend fun signOutHere(expectedAccess: String? = null, expectedRefresh: String? = null) {
        if (expectedAccess == null) {
            context.dataStore.editRemovingSecrets(DiscordAccessTokenKey, DiscordRefreshTokenKey) {
                clearTokens(it)
                it.remove(DiscordLoginStateKey)
                it.remove(DiscordLoginVerifierKey)
            }
        } else {
            context.dataStore.edit {
                if (it[DiscordAccessTokenKey] == expectedAccess && it[DiscordRefreshTokenKey] == expectedRefresh) {
                    clearTokens(it)
                }
            }
        }
    }

    private fun clearTokens(prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.remove(DiscordAccessTokenKey)
        prefs.remove(DiscordRefreshTokenKey)
        prefs.remove(DiscordTokenExpiresAtKey)
        prefs.remove(DiscordProfileKey)
    }

    /** Stores what Discord's token endpoint sent and returns the new access token. */
    private suspend fun saveTokens(
        body: String, expectedAccess: String? = null, expectedRefresh: String? = null, newLogin: Boolean = false,
    ): String? {
        val reply = json.parseToJsonElement(body).jsonObject
        val access = reply["access_token"]?.jsonPrimitive?.contentOrNull ?: error("no access token in Discord's reply")
        val refresh = reply["refresh_token"]?.jsonPrimitive?.contentOrNull
        val expiresIn = reply["expires_in"]?.jsonPrimitive?.longOrNull ?: 0L
        val write: suspend (androidx.datastore.preferences.core.MutablePreferences) -> Unit = write@{
            if (expectedAccess != null &&
                (it[DiscordAccessTokenKey] != expectedAccess || it[DiscordRefreshTokenKey] != expectedRefresh)
            ) return@write
            if (newLogin) it.remove(DiscordProfileKey)
            it[DiscordAccessTokenKey] = access
            if (refresh != null) it[DiscordRefreshTokenKey] = refresh
            it[DiscordTokenExpiresAtKey] = if (expiresIn > 0) System.currentTimeMillis() + expiresIn * 1000 else 0L
        }
        val saved = if (newLogin && refresh == null) {
            context.dataStore.editRemovingSecrets(DiscordRefreshTokenKey, transform = write)
        } else context.dataStore.edit(write)
        return access.takeIf { saved[DiscordAccessTokenKey] == it }
    }

    private fun randomCode(bytes: Int): String {
        val raw = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun challengeOf(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    companion object {
        private const val LogTag = "DiscordAuth"

        val ClientId: String get() = BuildConfig.DISCORD_CLIENT_ID
        val RedirectUri: String get() = "discord-$ClientId:/authorize/callback"

        /**
         * sdk.social_layer_presence is Discord's own bundle for apps that show what the user is
         * doing. Any app can turn it on in the Developer Portal (Social SDK), unlike
         * activities.write on its own, which needs Discord's approval.
         */
        private const val Scopes = "openid identify sdk.social_layer_presence"

        /** renew a little before Discord's deadline, so a long song never meets an expired token */
        private const val RenewEarlyMs = 10 * 60_000L

        private val LegacyKeys: List<Preferences.Key<*>> = listOf(
            "discordToken", "discordUsername", "discordName", "discordAvatar", "discordStatus",
            "discordButton1Text", "discordButton2Text", "discordActivityName",
        ).map { stringPreferencesKey(it) } + listOf(
            "discordInfoDismissed", "discordUseDetails", "discordButton1Visible", "discordButton2Visible",
            "discordAdvancedMode",
        ).map { booleanPreferencesKey(it) }
    }
}
