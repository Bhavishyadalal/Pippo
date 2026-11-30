package com.bhavishyadalal.pippo.importer.transfer

import com.bhavishyadalal.pippo.constants.DeeplApiKey
import com.bhavishyadalal.pippo.constants.OpenRouterApiKey
import com.bhavishyadalal.pippo.constants.ProxyPasswordKey
import com.bhavishyadalal.pippo.utils.SecretPreferences
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSecretPolicyTest {
    @Test fun everyVaultCredentialIsExcludedFromTransfer() {
        assertTrue(TransferArchive.LoginKeys.containsAll(SecretPreferences.SecretKeys.map { it.name }))
    }

    @Test fun previouslyOmittedKeysAreExcluded() {
        assertTrue(TransferArchive.LoginKeys.containsAll(
            listOf(OpenRouterApiKey.name, DeeplApiKey.name, ProxyPasswordKey.name),
        ))
    }
}
