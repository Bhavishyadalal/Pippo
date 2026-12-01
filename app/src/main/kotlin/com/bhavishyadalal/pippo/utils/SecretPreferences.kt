// SecretPreferences.kt

package com.bhavishyadalal.pippo.utils

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import com.bhavishyadalal.pippo.constants.DataSyncIdKey
import com.bhavishyadalal.pippo.constants.DeeplApiKey
import com.bhavishyadalal.pippo.constants.DiscordAccessTokenKey
import com.bhavishyadalal.pippo.constants.DiscordRefreshTokenKey
import com.bhavishyadalal.pippo.constants.InnerTubeCookieKey
import com.bhavishyadalal.pippo.constants.LastFMSessionKey
import com.bhavishyadalal.pippo.constants.LibreFmSessionKey
import com.bhavishyadalal.pippo.constants.MonochromePlaybackApiTokenKey
import com.bhavishyadalal.pippo.constants.OpenRouterApiKey
import com.bhavishyadalal.pippo.constants.ProxyPasswordKey
import com.bhavishyadalal.pippo.constants.TurnstileBypassTokenKey
import com.bhavishyadalal.pippo.constants.VisitorDataKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.bhavishyadalal.pippo.importer.transfer.TransferArchive
import com.bhavishyadalal.pippo.constants.DiscordLoginStateKey
import com.bhavishyadalal.pippo.constants.DiscordLoginVerifierKey
import java.io.IOException
import kotlinx.coroutines.flow.transformLatest

// the settings store with its secrets sealed on disk and plain in memory, so every reader and writer in the app sees them as before
class SecretPreferences(
    private val raw: DataStore<Preferences>,
    private val ordinaryBackup: DataStore<Preferences>,
) : DataStore<Preferences> {
    private val writes = Mutex()
    @Volatile private var initialized = false

    private suspend fun ensureInitialized() {
        if (initialized) return
        val stored = raw.data.first()
        if (stored[BackupInitialized] != true) {
            val restored = if (stored.asMap().isEmpty()) ordinaryBackup.data.first() else null
            raw.edit { preferences ->
                if (preferences.asMap().isEmpty() && restored != null) {
                    copyOrdinarySettings(restored, preferences)
                }
                preferences[BackupInitialized] = true
            }
        }
        refreshBackup(raw.data.first())
        initialized = true
    }

    private var lastMirrored: Preferences? = null

    private suspend fun refreshBackup(stored: Preferences) {
        val sanitized = androidx.datastore.preferences.core.mutablePreferencesOf()
        copyOrdinarySettings(stored, sanitized)
        if (lastMirrored == sanitized) return
        try {
            ordinaryBackup.updateData { sanitized.toPreferences() }
            lastMirrored = sanitized
        } catch (_: IOException) {
            android.util.Log.w("PippoSettings", "Could not refresh the ordinary settings backup")
        }
    }

    private fun copyOrdinarySettings(from: Preferences, into: MutablePreferences) {
        from.asMap().forEach { (key, value) ->
            if (key != BackupInitialized && key.name !in TransferArchive.LoginKeys) {
                @Suppress("UNCHECKED_CAST")
                into[key as Preferences.Key<Any>] = value
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override val data: Flow<Preferences> = flow {
        if (!initialized) writes.withLock { ensureInitialized() }
        emitAll(decodedSettings())
    }

    private data class Decoded(val raw: Preferences, val value: Preferences, val retryAt: Long)
    private var lastDecoded: Decoded? = null

    @Synchronized
    private fun decodeSnapshot(raw: Preferences): Preferences {
        val now = android.os.SystemClock.elapsedRealtime()
        lastDecoded?.let { if (it.raw == raw && now < it.retryAt) return it.value }
        val value = unseal(raw)
        val hasOpaqueValues = SecretKeys.any { key ->
            raw[key]?.let(SecretVault::isSealed) == true && value[key] == null
        }
        lastDecoded = Decoded(raw, value, now + if (hasOpaqueValues) 30_000L else 60_000L)
        return value
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun decodedSettings() = raw.data.transformLatest { stored ->
        var decoded = decodeSnapshot(stored)
        emit(decoded)
        repeat(3) {
            if (SecretKeys.none { key -> stored[key]?.let(SecretVault::isSealed) == true && decoded[key] == null }) {
                return@transformLatest
            }
            delay(30_000L)
            val recovered = decodeSnapshot(stored)
            if (recovered != decoded) emit(recovered)
            decoded = recovered
        }
    }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        updateRemovingSecrets(emptySet(), transform)

    internal suspend fun updateRemovingSecrets(
        removals: Set<Preferences.Key<String>>,
        transform: suspend (Preferences) -> Preferences,
    ): Preferences = writes.withLock {
        ensureInitialized()
        val stored = raw.updateData { stored ->
            val before = decodeSnapshot(stored)
            val after = transform(before.toMutablePreferences())
            seal(after, stored, before, removals).toMutablePreferences().also {
                it[BackupInitialized] = true
            }
        }
        refreshBackup(stored)
        decodeSnapshot(stored)
    }

    // secrets written before the vault existed are still plain on disk; one pass at start-up seals them
    suspend fun sealLeftovers() = writes.withLock {
        ensureInitialized()
        val stored = raw.data.first()
        if (SecretKeys.none { key -> stored[key]?.let { !SecretVault.isSealed(it) } == true }) return@withLock
        raw.updateData { stored ->
            val plain = unseal(stored)
            seal(plain, stored, plain, emptySet())
        }
    }

    companion object {
        private val BackupInitialized = booleanPreferencesKey("ordinary_backup_initialized_v1")
        // the account cookie, the tokens and the api keys: everything that would let someone else be this user
        val SecretKeys: List<Preferences.Key<String>> = listOf(
            InnerTubeCookieKey,
            VisitorDataKey,
            DataSyncIdKey,
            DiscordAccessTokenKey,
            DiscordRefreshTokenKey,
            DiscordLoginStateKey,
            DiscordLoginVerifierKey,
            LastFMSessionKey,
            LibreFmSessionKey,
            OpenRouterApiKey,
            DeeplApiKey,
            MonochromePlaybackApiTokenKey,
            TurnstileBypassTokenKey,
            ProxyPasswordKey,
        )

        // Unreadable credentials are omitted only from the decoded view, not from disk.
        fun unseal(stored: Preferences): Preferences {
            val out = stored.toMutablePreferences()
            out.remove(BackupInitialized)
            for (key in SecretKeys) {
                val value = stored[key] ?: continue
                val plain = SecretVault.open(value)
                if (plain == null) out.remove(key) else if (plain != value) out[key] = plain
            }
            return out
        }

        private fun seal(
            plain: Preferences,
            stored: Preferences,
            decodedBefore: Preferences,
            removals: Set<Preferences.Key<String>>,
        ): Preferences {
            val out = plain.toMutablePreferences()
            for (key in SecretKeys) {
                val before = stored[key]
                val previousPlain = decodedBefore[key]
                val value = plain[key]
                val result = reconcileSecret(before, previousPlain, value, key in removals, SecretVault::isSealed, SecretVault::sealOrNull)
                if (result == null) out.remove(key) else out[key] = result
            }
            return out
        }
    }
}

/** A credential write was refused; ordinary preferences remain readable and the old transaction is intact. */
class SecretStorageException : IllegalStateException("Secure credential storage is temporarily unavailable")

/** Explicit logout must also remove ciphertext that is currently unreadable. */
suspend fun DataStore<Preferences>.editRemovingSecrets(
    vararg keys: Preferences.Key<String>,
    transform: suspend (MutablePreferences) -> Unit,
): Preferences {
    val applyChanges: suspend (Preferences) -> Preferences = { before ->
        before.toMutablePreferences().also { after ->
            transform(after)
            keys.forEach { after.remove(it) }
        }
    }
    return if (this is SecretPreferences) updateRemovingSecrets(keys.toSet(), applyChanges)
    else edit { after ->
        transform(after)
        keys.forEach { after.remove(it) }
    }
}

/** Pure transaction policy; encryption is injected so failures can be tested without Android Keystore. */
internal fun reconcileSecret(
    stored: String?,
    decodedBefore: String?,
    requested: String?,
    explicitRemoval: Boolean,
    isSealed: (String) -> Boolean,
    seal: (String) -> String?,
): String? {
    if (explicitRemoval) return null
    if (requested == null) {
        // A failed decryption must not become an accidental logout during a theme/other edit.
        return if (decodedBefore == null && stored != null && isSealed(stored)) stored else null
    }
    if (stored != null && isSealed(stored) && requested == decodedBefore) return stored
    val encrypted = seal(requested)
    if (encrypted != null && isSealed(encrypted)) return encrypted
    // An unchanged pre-existing legacy plaintext can be migrated on the next healthy write.
    // Never spread it or save a newly submitted plaintext value.
    if (stored != null && !isSealed(stored) && stored == requested && decodedBefore == requested) return stored
    throw SecretStorageException()
}
