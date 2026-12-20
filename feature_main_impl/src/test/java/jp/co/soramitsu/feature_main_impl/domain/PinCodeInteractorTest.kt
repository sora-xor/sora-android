/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.feature_main_impl.domain

import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.account.IrohaData
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.io.FileManager
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_account_api.domain.model.RetainedWallet
import jp.co.soramitsu.feature_account_api.domain.model.WalletBackupMaterial
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionPreview
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionResult
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionScope
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionTarget
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.BDDMockito.given
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.ArgumentMatchers.anyString
import org.mockito.kotlin.anyOrNull
import org.mockito.junit.MockitoJUnitRunner

@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class PinCodeInteractorTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Mock
    private lateinit var userRepository: UserRepository

    @Mock
    private lateinit var credentialsRepository: CredentialsRepository

    @Mock
    private lateinit var walletRepository: WalletRepository

    @Mock
    private lateinit var fileManager: FileManager

    private lateinit var interactor: PinCodeInteractor
    private val pin = "123456"

    @Before
    fun setUp() = runTest {
        given(userRepository.retrievePin()).willReturn(pin)
        given(userRepository.retrievePinTriesUsed()).willReturn(0)
        given(userRepository.retrieveTimerStartedTimestamp()).willReturn(0L)
        interactor = PinCodeInteractor(userRepository, credentialsRepository, walletRepository, fileManager)
    }

    @Test
    fun `save pin called`() = runTest {
        assertEquals(Unit, interactor.savePin(pin))
        verify(userRepository).savePin(pin)
    }

    @Test
    fun `the screen lock confirmation reaches the repository with the new pin`() = runTest {
        val confirmation = jp.co.soramitsu.feature_account_api.domain.PhoneScreenLock({ true }, { 0L }).confirmed()

        interactor.savePin(pin, confirmation)

        verify(userRepository).savePin(pin, confirmation)
    }

    @Test
    fun `whether a new pin needs the screen lock is the repository's answer`() = runTest {
        given(userRepository.newPinNeedsScreenLock()).willReturn(true)
        assertEquals(true, interactor.newPinNeedsScreenLock())
        given(userRepository.newPinNeedsScreenLock()).willReturn(false)
        assertEquals(false, interactor.newPinNeedsScreenLock())
    }

    @Test
    fun `wallet deletion preview called`() = runTest {
        val preview = deletionPreview()
        given(userRepository.createWalletDeletionPreview(listOf("address")))
            .willReturn(preview)

        assertEquals(
            preview,
            interactor.createWalletDeletionPreview(listOf("address")),
        )
        verify(userRepository).createWalletDeletionPreview(listOf("address"))
    }

    @Test
    fun `check pin called`() = runTest {
        given(userRepository.retrievePin()).willReturn(pin)
        val result = interactor.checkPin(pin)
        assertTrue(result)
    }

    @Test
    fun `check pin called with wrong pin`() = runTest {
        given(userRepository.retrievePin()).willReturn(pin)
        val result = interactor.checkPin("321445")
        assertFalse(result)
    }

    @Test
    fun `is pin set called`() = runTest {
        assertTrue(interactor.isCodeSet())
    }

    @Test
    fun `is pin set called without setting`() = runTest {
        given(userRepository.retrievePin()).willReturn("")

        assertFalse(interactor.isCodeSet())
    }

    @Test
    fun `confirmed wallet deletion called`() = runTest {
        val preview = deletionPreview()
        val result = WalletDeletionResult(WalletDeletionScope.ALL, "")
        given(userRepository.confirmAndExecuteWalletDeletion(preview))
            .willReturn(result)

        assertEquals(result, interactor.confirmAndExecuteWalletDeletion(preview))
        verify(userRepository).confirmAndExecuteWalletDeletion(preview)
    }

    @Test
    fun `a removal deletes the exported JSON files that can hold a removed account`() = runTest {
        val preview = deletionPreview()
        val result = WalletDeletionResult(WalletDeletionScope.ALL, "")
        given(userRepository.confirmAndExecuteWalletDeletion(preview)).willReturn(result)
        given(userRepository.soraAccountsList()).willReturn(emptyList())

        assertEquals(result, interactor.confirmAndExecuteWalletDeletion(preview))

        // Its own export and the batch export stay in the shared cache otherwise.
        verify(fileManager).deleteExternalCacheFile("address.json")
        verify(fileManager).deleteExternalCacheFile("batch_exported_sora_accounts.json")
    }

    @Test
    fun `an export file that cannot be deleted never fails the removal`() = runTest {
        val preview = deletionPreview()
        val result = WalletDeletionResult(WalletDeletionScope.ALL, "")
        given(userRepository.confirmAndExecuteWalletDeletion(preview)).willReturn(result)
        given(userRepository.soraAccountsList()).willReturn(emptyList())
        given(fileManager.deleteExternalCacheFile(anyString()))
            .willThrow(SecurityException("EXTERNAL_STORAGE_UNAVAILABLE"))

        assertEquals(result, interactor.confirmAndExecuteWalletDeletion(preview))
        verify(fileManager).deleteExternalCacheFile("batch_exported_sora_accounts.json")
    }

    @Test
    fun `an account that is still listed after the removal keeps its export files`() = runTest {
        val preview = deletionPreview()
        val result = WalletDeletionResult(WalletDeletionScope.ALL, "")
        given(userRepository.confirmAndExecuteWalletDeletion(preview)).willReturn(result)
        // The call came back but the account was not removed.
        given(userRepository.soraAccountsList()).willReturn(listOf(SoraAccount("address", "Wallet")))

        assertEquals(result, interactor.confirmAndExecuteWalletDeletion(preview))

        verifyNoInteractions(fileManager)
    }

    @Test
    fun `a removal that fails deletes no export file`() = runTest {
        val preview = deletionPreview()
        given(userRepository.confirmAndExecuteWalletDeletion(preview))
            .willThrow(IllegalStateException("WALLET_DELETION_PREVIEW_STALE"))

        val error = runCatching { interactor.confirmAndExecuteWalletDeletion(preview) }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        verifyNoInteractions(fileManager)
    }

    @Test
    fun `wallet deletion recovery code called`() = runTest {
        given(userRepository.walletDeletionFailureCode())
            .willReturn("WALLET_DELETION_RECOVERY_REQUIRED")

        assertEquals(
            "WALLET_DELETION_RECOVERY_REQUIRED",
            interactor.walletDeletionFailureCode(),
        )
        verify(userRepository).walletDeletionFailureCode()
    }

    private fun deletionPreview(): WalletDeletionPreview =
        WalletDeletionPreview(
            previewId = "preview",
            scope = WalletDeletionScope.ALL,
            targets = listOf(WalletDeletionTarget("address", "Wallet")),
            selectedBefore = "address",
            selectedAfter = "",
            snapshotHash = "0".repeat(64),
            beforePreferencesHash = "1".repeat(64),
            afterPreferencesHash = "2".repeat(64),
            removeLegacyUnsuffixed = false,
            expiresAtElapsedRealtime = Long.MAX_VALUE,
        )

    @Test
    fun `set biometry available called`() = runTest {
        interactor.setBiometryAvailable(true)
        verify(userRepository).setBiometryAvailable(true)

        interactor.setBiometryAvailable(false)
        verify(userRepository).setBiometryAvailable(false)
    }

    @Test
    fun `is biometry available called`() = runTest {
        given(userRepository.isBiometryAvailable()).willReturn(true)
        assertTrue(interactor.isBiometryAvailable())
    }

    @Test
    fun `set biometry enabled called`() = runTest {
        interactor.setBiometryEnabled(true)
        verify(userRepository).setBiometryEnabled(true)

        interactor.setBiometryEnabled(false)
        verify(userRepository).setBiometryEnabled(false)
    }

    @Test
    fun `is biometry enabled called`() = runTest {
        given(userRepository.isBiometryEnabled()).willReturn(true)
        assertTrue(interactor.isBiometryEnabled())
    }

    @Test
    fun `is pincode update needed called with old pin`() = runTest {
        val oldPin = "1234"
        given(userRepository.retrievePin()).willReturn(oldPin)
        assertTrue(interactor.isPincodeUpdateNeeded())
    }

    @Test
    fun `is pincode update needed called with empty pin`() = runTest {
        val emptyPin = ""
        given(userRepository.retrievePin()).willReturn(emptyPin)
        assertFalse(interactor.isPincodeUpdateNeeded())
    }

    @Test
    fun `is pincode update needed called with new pin`() = runTest {
        given(userRepository.retrievePin()).willReturn(pin)
        assertFalse(interactor.isPincodeUpdateNeeded())
    }

    @Test
    fun `needs migration called`() = runTest {
        val account = mock(SoraAccount::class.java)
        given(userRepository.getCurSoraAccount()).willReturn(account)
        given(userRepository.isMigrationFetched(account)).willReturn(true)

        interactor.needsMigration()

        verify(userRepository).needsMigration(account)
    }

    @Test
    fun `needs migration called with migration fetched false`() = runTest {
        val account = mock(SoraAccount::class.java)
        val irohaData = mock(IrohaData::class.java)
        val address = "address"
        val needsMigration = true
        given(irohaData.address).willReturn(address)
        given(userRepository.getCurSoraAccount()).willReturn(account)
        given(userRepository.isMigrationFetched(account)).willReturn(false)
        given(credentialsRepository.getIrohaData(account)).willReturn(irohaData)
        // A 15-word SORA v1 phrase as an old version stored it: typed with commas.
        given(credentialsRepository.retrieveMnemonic(account)).willReturn(
            "adapt,explain,ecology,dinner,glare,old,unfair,empty,expect,road,off,suggest,dash,dolphin,case"
        )
        given(walletRepository.needsMigration(address)).willReturn(needsMigration)

        interactor.needsMigration()

        verify(userRepository).saveNeedsMigration(needsMigration, account)
        verify(userRepository).saveIsMigrationFetched(true, account)
        verify(userRepository).needsMigration(account)
    }

    @Test
    fun `saveTriesUsed called`() = runTest {
        interactor.saveTriesUsed(1)

        verify(userRepository).savePinTriesUsed(1)
    }

    @Test
    fun `saveTimerStartedTimestamp called`() = runTest {
        interactor.saveTimerStartedTimestamp(1)

        verify(userRepository).saveTimerStartedTimestamp(1)
    }

    @Test
    fun `resetTimerStartedTimestamp called`() = runTest {
        interactor.resetTimerStartedTimestamp()

        verify(userRepository).resetTimerStartedTimestamp()
    }

    @Test
    fun `resetTriesUsed called`() = runTest {
        interactor.resetTriesUsed()

        verify(userRepository).resetTriesUsed()
    }

    @Test
    fun `retrieveTriesUsed called`() = runTest {
        val triesUsed = 1
        given(userRepository.retrievePinTriesUsed()).willReturn(triesUsed)

        assertEquals(triesUsed, interactor.retrieveTriesUsed())
    }

    @Test
    fun `retrieveTimerStartedTimestamp called`() = runTest {
        val timestamp = 1L
        given(userRepository.retrieveTimerStartedTimestamp()).willReturn(timestamp)

        assertEquals(timestamp, interactor.retrieveTimerStartedTimestamp())
    }

    // ---- What is shown before an account is removed -------------------------------------------

    private val alice = SoraAccount("cnAlice", "Alice")
    private val bob = SoraAccount("cnBob", "Bob")

    private fun material(
        canSign: Boolean = true,
        phrase: List<String> = emptyList(),
        seedHex: String = "",
        storedPhraseDoesNotMatch: Boolean = false,
    ) = WalletBackupMaterial(
        canSign = canSign,
        phraseWords = phrase,
        seedHex = seedHex,
        storedPhraseDoesNotMatch = storedPhraseDoesNotMatch,
        storedSeedDoesNotMatch = false,
    )

    @Test
    fun `the removal briefing shows the phrase that re-derives the account`() = runTest {
        val words = List(12) { "word$it" }
        given(userRepository.soraAccountsList()).willReturn(listOf(alice, bob))
        given(credentialsRepository.retrieveBackupMaterial(alice))
            .willReturn(material(phrase = words, seedHex = "ab".repeat(32)))

        val briefing = interactor.walletRemovalBriefing(listOf("cnAlice"))

        val account = briefing.accounts.single()
        assertEquals("cnAlice", account.address)
        assertEquals("Alice", account.name)
        assertEquals(words, account.phraseWords)
        // The phrase is the backup; the seed is shown only where no phrase matches.
        assertEquals("", account.seedHex)
        assertTrue(account.hasBackupToShow)
        // One of two accounts: the others, the PIN and the settings stay.
        assertFalse(briefing.removesEverything)
        assertEquals(0, briefing.retainedKeySets)
    }

    @Test
    fun `the raw seed is the backup where no phrase matches`() = runTest {
        given(userRepository.soraAccountsList()).willReturn(listOf(alice, bob))
        given(credentialsRepository.retrieveBackupMaterial(alice))
            .willReturn(material(seedHex = "cd".repeat(32)))

        val account = interactor.walletRemovalBriefing(listOf("cnAlice")).accounts.single()

        assertTrue(account.phraseWords.isEmpty())
        assertEquals("cd".repeat(32), account.seedHex)
        assertTrue(account.hasBackupToShow)
    }

    @Test
    fun `a stored phrase of another wallet is never offered as this account's backup`() = runTest {
        // Invariant 4: the judge reports no matching phrase; the stored words are not shown.
        given(userRepository.soraAccountsList()).willReturn(listOf(alice, bob))
        given(credentialsRepository.retrieveBackupMaterial(alice))
            .willReturn(material(canSign = true, storedPhraseDoesNotMatch = true))

        val account = interactor.walletRemovalBriefing(listOf("cnAlice")).accounts.single()

        assertFalse(account.hasBackupToShow)
        // Its key still signs, so the encrypted JSON export can be made first.
        assertTrue(account.canExportJson)
    }

    @Test
    fun `a read-only account without a matching backup cannot be exported`() = runTest {
        given(userRepository.soraAccountsList()).willReturn(listOf(alice, bob))
        given(credentialsRepository.retrieveBackupMaterial(alice)).willReturn(material(canSign = false))

        val account = interactor.walletRemovalBriefing(listOf("cnAlice")).accounts.single()

        assertFalse(account.hasBackupToShow)
        assertFalse(account.canExportJson)
    }

    @Test
    fun `removing the only account removes everything and names the key sets that stay`() = runTest {
        given(userRepository.soraAccountsList()).willReturn(listOf(alice))
        given(credentialsRepository.retrieveBackupMaterial(alice))
            .willReturn(material(phrase = List(24) { "word$it" }))
        given(userRepository.retainedWallets()).willReturn(
            listOf(
                RetainedWallet("cnOld1", needsRecoveryPhrase = false),
                RetainedWallet("cnOld2", needsRecoveryPhrase = true),
            )
        )

        val briefing = interactor.walletRemovalBriefing(listOf("cnAlice"))

        assertTrue(briefing.removesEverything)
        assertEquals(2, briefing.retainedKeySets)
        // One of them can still be restored with the PIN that this removal takes away.
        assertEquals(1, briefing.restorableKeySets)
    }

    @Test
    fun `a removal that cannot happen is refused before any backup is read or shown`() = runTest {
        // The checks of the deletion itself run first, read-only: an unfinished transaction,
        // read-only mode or a removal in progress are said before the phrase step, not after
        // the person revealed and wrote down a phrase.
        given(userRepository.createWalletDeletionPreview(listOf("cnAlice")))
            .willAnswer { throw IllegalStateException("WALLET_DELETION_PENDING_TRANSACTIONS") }

        val error = runCatching { interactor.walletRemovalBriefing(listOf("cnAlice")) }.exceptionOrNull()

        assertEquals("WALLET_DELETION_PENDING_TRANSACTIONS", error?.message)
        verify(credentialsRepository, never()).retrieveBackupMaterial(anyOrNull())
        // Nothing is removed by looking: only the preview was asked for.
        verify(userRepository, never()).confirmAndExecuteWalletDeletion(anyOrNull())
    }

    @Test
    fun `an address that is not an account is refused before anything is read`() = runTest {
        given(userRepository.soraAccountsList()).willReturn(listOf(alice))

        val error = runCatching { interactor.walletRemovalBriefing(listOf("cnGone")) }.exceptionOrNull()

        assertEquals("WALLET_DELETION_TARGET_INVALID", error?.message)
    }

    @Test
    fun `areListed says whether a removal left its accounts in place`() = runTest {
        given(userRepository.soraAccountsList()).willReturn(listOf(alice, bob))

        assertTrue(interactor.areListed(listOf("cnAlice")))
        assertFalse(interactor.areListed(listOf("cnAlice", "cnGone")))
    }
}
