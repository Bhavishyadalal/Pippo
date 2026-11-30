package com.mochyy.mochymusic.importer.transfer

import com.mochyy.mochymusic.constants.DeeplApiKey
import com.mochyy.mochymusic.constants.OpenRouterApiKey
import com.mochyy.mochymusic.constants.ProxyPasswordKey
import com.mochyy.mochymusic.utils.SecretPreferences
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
