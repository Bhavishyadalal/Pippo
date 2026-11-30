package com.bhavishyadalal.pippo.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class SecretPersistencePolicyTest {
    private fun reconcile(stored: String?, before: String?, requested: String?, remove: Boolean = false, encrypt: (String) -> String? = { null }): String? =
        reconcileSecret(stored, before, requested, remove, { it.startsWith("enc1:") }, encrypt)

    @Test fun opaqueCiphertextSurvivesUnrelatedSettingsEdit() {
        assertEquals("enc1:old", reconcile("enc1:old", null, null))
    }

    @Test fun explicitLogoutRemovesOpaqueCiphertext() {
        assertNull(reconcile("enc1:old", null, null, true))
        assertNull(reconcile("enc1:old", "old", null))
    }

    @Test fun changedCredentialCannotFallBackToPlaintext() {
        try {
            reconcile("enc1:old", "old", "new")
            fail("Expected secure persistence failure")
        } catch (_: SecretStorageException) {}
    }

    @Test fun legacyValueIsPreservedOnlyWhenUnchanged() {
        assertEquals("legacy", reconcile("legacy", "legacy", "legacy"))
        assertEquals("enc1:legacy", reconcile("legacy", "legacy", "legacy", encrypt = { "enc1:" + it }))
        assertEquals("enc1:new", reconcile(null, null, "new", encrypt = { "enc1:" + it }))
    }

    @Test fun encryptedValueRemainsByteCompatible() {
        assertEquals("enc1:original", reconcile("enc1:original", "original", "original"))
    }
}
