// DataStore.kt

package com.bhavishyadalal.pippo.utils

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import com.bhavishyadalal.pippo.extensions.toEnum
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.properties.ReadOnlyProperty

private val Context.settingsFile: DataStore<Preferences> by preferencesDataStore(name = "settings")
private val Context.ordinarySettingsBackup: DataStore<Preferences> by preferencesDataStore(name = "ordinary_settings_backup")

@Volatile private var sealedSettings: SecretPreferences? = null

// the settings store everyone reads and writes, with the secrets in it sealed on disk by the vault
val Context.dataStore: DataStore<Preferences>
    get() = sealedSettings ?: synchronized(SecretPreferences) {
        sealedSettings ?: SecretPreferences(applicationContext.settingsFile, applicationContext.ordinarySettingsBackup).also { sealedSettings = it }
    }

internal fun Flow<Preferences>.retryPreferenceReads(): Flow<Preferences> = retryWhen { error, attempt ->
    if (error !is IOException) return@retryWhen false
    if (attempt == 0L) android.util.Log.w("PippoSettings", "Settings read failed; retrying")
    delay(1_000L shl attempt.coerceAtMost(4).toInt())
    true
}

val LocalSettingsUiWrites = androidx.compose.runtime.staticCompositionLocalOf { false }

object PreferencesCache {
    private class UiWrite(val value: Any?)
    private val uiLock = Any()
    private val uiWrites = mutableStateOf<Map<Preferences.Key<*>, UiWrite>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    fun <T> displayed(key: Preferences.Key<T>, defaultValue: T): T =
        (uiWrites.value[key]?.value as? T) ?: snapshotState.value[key] ?: defaultValue

    /** Discrete UI intentions are visible immediately; engine readers still use
     * committed state. A failed or superseded write cannot roll back a newer tap. */
    fun <T> setFromSettings(store: DataStore<Preferences>, key: Preferences.Key<T>, value: T, context: Context) {
        val request = UiWrite(value)
        synchronized(uiLock) { uiWrites.value = uiWrites.value + (key to request) }
        fun settle() {
            synchronized(uiLock) {
                if (uiWrites.value[key] === request) uiWrites.value = uiWrites.value - key
            }
        }
        set(store, key, value, context, onCommitted = {
            writeScope.launch {
                try {
                    kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                        androidx.compose.runtime.snapshotFlow { snapshotState.value[key] == value }.first { it }
                    }
                } finally {
                    settle()
                }
            }
        }, onFailure = { settle() })
    }


    private val snapshotState = mutableStateOf(emptyPreferences())

    @Volatile
    private var plain: Preferences = emptyPreferences()

    @Volatile
    private var warm: Boolean = false
    private val publishLock = Any()

    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val writer by lazy { SettingsWriteQueue(writeScope) }

    val snapshot: State<Preferences> get() = snapshotState

    fun start(context: Context, scope: CoroutineScope) {
        val store = context.applicationContext.dataStore
        scope.launch(Dispatchers.IO) {
            store.data.retryPreferenceReads().collect { prefs ->
                synchronized(publishLock) {
                    plain = prefs
                    warm = true
                    snapshotState.value = prefs
                }
            }
        }
    }

    internal fun loaded(): Preferences? = if (warm) plain else null

    fun current(store: DataStore<Preferences>): Preferences {
        if (warm) return plain
        val prefs = try {
            runBlocking(Dispatchers.IO) { store.data.first() }
        } catch (_: IOException) {
            // The app-scope observer will publish the committed settings when storage recovers.
            return plain
        }
        return synchronized(publishLock) {
            // The continuous observer may have published a newer committed snapshot during the read.
            if (!warm) {
                plain = prefs
                warm = true
                snapshotState.value = prefs
            }
            plain
        }
    }

    internal suspend fun committedAfterWrites(store: DataStore<Preferences>): Preferences {
        val result = CompletableDeferred<Preferences>()
        if (!writer.submit(null, write = { result.complete(store.data.first()) }, failed = { result.completeExceptionally(it) })) {
            throw IOException("Settings writer is busy")
        }
        return result.await()
    }

    /** Queue a single logical multi-key edit alongside the ordinary preference writes. */
    fun editTogether(context: Context, change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) =
        editTogether(context, null, null, change)

    fun editTogether(
        context: Context,
        onCommitted: (() -> Unit)?,
        onFailure: (() -> Unit)?,
        change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit,
    ) {
        val app = context.applicationContext
        val failed: (Exception) -> Unit = { error ->
            onFailure?.invoke()
            android.util.Log.w("PippoSettings", "Grouped settings write failed (${error.javaClass.simpleName})")
            writeScope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(app, com.bhavishyadalal.pippo.R.string.pippo_settings_save_failed, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        if (!writer.submit(null, write = {
                app.dataStore.edit { change(it) }
                try { onCommitted?.invoke() } catch (error: Exception) {
                    android.util.Log.w("PippoSettings", "Post-commit callback failed", error)
                }
            }, failed = failed)) {
            failed(IllegalStateException("Settings write unavailable"))
        }
    }

    fun <T> set(
        store: DataStore<Preferences>, key: Preferences.Key<T>, value: T, context: Context? = null,
        deadlineElapsedMs: Long? = null,
        onCommitted: (() -> Unit)? = null, onFailure: (() -> Unit)? = null,
    ) {
        val app = context?.applicationContext
        val failed: (Exception) -> Unit = { error ->
            onFailure?.invoke()
            android.util.Log.w("PippoSettings", "Settings write failed (${error.javaClass.simpleName})")
            if (app != null) writeScope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    app, com.bhavishyadalal.pippo.R.string.pippo_settings_save_failed, android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        // Continuous float controls replace only consecutive writes to the same setting.
        val replaceKey = if (value is Float && onCommitted == null && onFailure == null && deadlineElapsedMs == null) store to key else null
        if (!writer.submit(replaceKey, write = {
            if (deadlineElapsedMs == null) {
                store.edit { it[key] = value }
            } else {
                // Include queue wait in the deadline. A stale command must not write
                // after its caller has recovered and offered another selection.
                val remaining = deadlineElapsedMs - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0L) throw IOException("Settings write expired")
                withTimeout(remaining) { store.edit { it[key] = value } }
            }
            try { onCommitted?.invoke() } catch (error: Exception) {
                android.util.Log.w("PippoSettings", "Post-commit callback failed", error)
            }
        }, failed = failed)) {
            failed(IllegalStateException("Settings write unavailable"))
        }
    }
}

operator fun <T> DataStore<Preferences>.get(key: Preferences.Key<T>): T? =
    PreferencesCache.current(this)[key]

fun <T> DataStore<Preferences>.get(
    key: Preferences.Key<T>,
    defaultValue: T,
): T = PreferencesCache.current(this)[key] ?: defaultValue

fun <T> preference(
    context: Context,
    key: Preferences.Key<T>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key] ?: defaultValue }

inline fun <reified T : Enum<T>> enumPreference(
    context: Context,
    key: Preferences.Key<String>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key].toEnum(defaultValue) }

@Composable
fun <T> rememberPreference(
    key: Preferences.Key<T>,
    defaultValue: T,
): MutableState<T> {
    val appContext = LocalContext.current.applicationContext
    val store = appContext.dataStore


    val optimistic = LocalSettingsUiWrites.current && defaultValue is Boolean
    val valueState = remember(key, defaultValue, optimistic) {
        derivedStateOf {
            if (optimistic) PreferencesCache.displayed(key, defaultValue)
            else PreferencesCache.snapshot.value[key] ?: defaultValue
        }
    }

    return remember(key, store, valueState, optimistic) {
        object : MutableState<T> {
            override var value: T
                get() = valueState.value
                set(value) {
                    if (optimistic) PreferencesCache.setFromSettings(store, key, value, appContext)
                    else PreferencesCache.set(store, key, value, appContext)
                }

            override fun component1() = value

            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

@Composable
inline fun <reified T : Enum<T>> rememberEnumPreference(
    key: Preferences.Key<String>,
    defaultValue: T,
): MutableState<T> {
    val appContext = LocalContext.current.applicationContext
    val store = appContext.dataStore

    val optimistic = LocalSettingsUiWrites.current
    val valueState = remember(key, defaultValue, optimistic) {
        derivedStateOf {
            if (optimistic) PreferencesCache.displayed(key, defaultValue.name).toEnum(defaultValue)
            else PreferencesCache.snapshot.value[key].toEnum(defaultValue)
        }
    }

    return remember(key, store, valueState, optimistic) {
        object : MutableState<T> {
            override var value: T
                get() = valueState.value
                set(value) {
                    if (optimistic) PreferencesCache.setFromSettings(store, key, value.name, appContext)
                    else PreferencesCache.set(store, key, value.name, appContext)
                }

            override fun component1() = value

            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}
