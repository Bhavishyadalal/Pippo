// SecretVault.kt

package com.bhavishyadalal.pippo.utils

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import timber.log.Timber
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.util.Collections
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// seals the app's secrets (sign-in cookies, api keys, the link keys) with a key that lives in the phone's keystore and never leaves it
object SecretVault {
    private const val Alias = "mochy_secrets"
    private const val Prefix = "enc1:"
    private const val IvBytes = 12
    private const val TagBits = 128
    private const val Transformation = "AES/GCM/NoPadding"

    @Volatile private var key: SecretKey? = null
    @Volatile private var retryKeyAfterMs = 0L

    // what each sealed value opened to, so a settings read doesn't go to the keystore for every secret every time
    private val opened = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
        },
    )

    fun isSealed(text: String) = text.startsWith(Prefix)

    /** Strict encryption for the settings transaction. A failed seal is never a new plaintext write. */
    internal fun sealOrNull(plain: String): String? {
        val key = keyOrNull() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance(Transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val sealed = Prefix + Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            opened[sealed] = plain
            sealed
        }.onFailure { invalidateHandle(key, it) }.getOrNull()
    }

    internal fun sealForLink(plain: String, stored: String): String? {
        if (isSealed(stored) && open(stored) == plain) return stored
        return sealOrNull(plain) ?: stored.takeIf { !isSealed(it) && it == plain }
    }

    // the value back, a plain one as it is; null when it was sealed by a key this phone no longer has (a restore onto another phone)
    fun open(stored: String): String? {
        if (!isSealed(stored)) return stored
        opened[stored]?.let { return it }
        val key = keyOrNull() ?: return null
        return runCatching {
            val bytes = Base64.decode(stored.removePrefix(Prefix), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(Transformation)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TagBits, bytes, 0, IvBytes))
            String(cipher.doFinal(bytes, IvBytes, bytes.size - IvBytes), Charsets.UTF_8)
        }.onFailure { invalidateHandle(key, it) }.getOrNull()?.also { opened[stored] = it }
    }

    private fun invalidateHandle(failed: SecretKey, error: Throwable) {
        if (error !is InvalidKeyException && error !is ProviderException) return
        synchronized(this) {
            if (key !== failed) return
            key = null
            retryKeyAfterMs = SystemClock.elapsedRealtime() + 30_000L
        }
    }

    private fun keyOrNull(): SecretKey? {
        key?.let { return it }
        if (SystemClock.elapsedRealtime() < retryKeyAfterMs) return null
        synchronized(this) {
            key?.let { return it }
            if (SystemClock.elapsedRealtime() < retryKeyAfterMs) return null
            return runCatching { loadOrMake() }
                .onFailure {
                    // A temporarily unavailable keystore is retried, not latched for the whole process.
                    retryKeyAfterMs = SystemClock.elapsedRealtime() + 30_000L
                    Timber.tag("Vault").w("Credential encryption temporarily unavailable")
                }
                .getOrNull()
                ?.also { key = it }
        }
    }

    private fun loadOrMake(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(Alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(Alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
