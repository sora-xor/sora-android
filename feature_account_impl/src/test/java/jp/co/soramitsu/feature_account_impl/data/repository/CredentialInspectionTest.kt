// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.feature_account_impl.data.repository

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.account.Sora2AddressCodec
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.data.EncryptedPreferences
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.common.util.EncryptionUtil
import jp.co.soramitsu.common.util.KeyMaterialUnavailableException
import jp.co.soramitsu.common.util.WalletDecryptionException
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialInspection
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsDatasource
import jp.co.soramitsu.feature_account_impl.data.repository.datasource.PrefsCredentialsDatasource
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialInspectionTest {
    private val account = SoraAccount("-owner", "Test")
    private val trace = mutableListOf<String>()
    private class InspectionComplete : Exception()
    private val codec = mockk<Sora2AddressCodec>()

    // Exercise the real repository through insertion, stopping immediately after readSecrets.
    private suspend fun TestScope.inspect(source: CredentialsDatasource): Throwable? {
        WalletRecoveryCapabilityGate.enterNormal()
        val db = mockk<AppDatabase>(relaxed = true)
        coEvery { db.walletIdentityDao().getActiveDeletionOperation() } returns null
        val coroutines = mockk<CoroutineManager>()
        every { coroutines.applicationScope } returns backgroundScope
        val credentials = object : CredentialsDatasource by source {
            override suspend fun isExplicitWatchOnly(suffixAddress: String): Boolean = throw InspectionComplete()
        }
        val repository = UserRepositoryImpl(mockk(), credentials, db, coroutines, mockk(), codec, mockk(), mockk(), mockk())
        return runCatching { repository.insertSoraAccount(account, true) }.exceptionOrNull()
    }

    private val values = mutablePreferencesOf()
    private var reads = 0
    private val crypto = mockk<EncryptionUtil> {
        every { decryptPreference(any(), any()) } answers {
            val value = secondArg<String>()
            check(values[stringPreferencesKey(firstArg<String>())] == value)
            trace.add(value)
            if (value == "broken") throw WalletDecryptionException("unreadable")
            value
        }
    }

    private fun put(field: String, value: String, suffix: String = "-owner") {
        values[stringPreferencesKey("prefs_" + field + suffix)] = value
    }

    private fun key(suffix: String = "-owner") {
        put("priv_key", "01", suffix)
        put("pub_key", "02", suffix)
        put("key_nonce", "03", suffix)
    }

    private fun source(owner: String? = "-owner"): CredentialsDatasource {
        every { codec.toSoraAddressOrNull(any()) } answers {
            trace.add("owner")
            owner
        }
        val data = object : DataStore<Preferences> {
            // Any further collection, even on this thread, sees a replacement without the secrets.
            override val data = flow {
                emit(if (reads++ == 0) values.toPreferences() else emptyPreferences())
            }

            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                error("Inspection must be read-only")
        }
        val prefs = SoraPreferences(data)
        return PrefsCredentialsDatasource(EncryptedPreferences(prefs, crypto), prefs)
    }

    @Test
    fun `scoped key and backups come from one snapshot without consulting legacy material`() = runTest {
        key()
        put("mnemonic", "words")
        put("seed", "seed")
        put("priv_key", "broken", "")
        assertTrue(inspect(source()) is InspectionComplete)
        assertEquals(listOf("01", "02", "03", "words", "seed"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `missing scoped key checks legacy identity before either backup in the original snapshot`() = runTest {
        key("")
        put("mnemonic", "words", "")
        put("seed", "seed", "")
        assertTrue(inspect(source()) is InspectionComplete)
        assertEquals(listOf("01", "02", "03", "owner", "words", "seed"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `a scoped key with two missing backups checks the legacy owner only once`() = runTest {
        key()
        key("")
        put("mnemonic", "words", "")
        put("seed", "seed", "")
        assertTrue(inspect(source()) is InspectionComplete)
        assertEquals(listOf("01", "02", "03", "01", "02", "03", "owner", "words", "seed"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `an unrelated legacy owner never exposes its backup fields`() = runTest {
        key("")
        put("mnemonic", "unrelated", "")
        put("seed", "unrelated", "")
        assertTrue(inspect(source("other")) is InspectionComplete)
        assertEquals(listOf("01", "02", "03", "owner"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `unreadable scoped backup never falls back and does not block the other field`() = runTest {
        key()
        put("mnemonic", "broken")
        put("mnemonic", "legacy", "")
        put("seed", "seed")
        assertTrue(inspect(source()) is InspectionComplete)
        assertEquals(listOf("01", "02", "03", "broken", "seed"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `legacy key decryption failure leaves scoped backups readable`() = runTest {
        put("priv_key", "broken", "")
        put("mnemonic", "words")
        put("seed", "seed")
        assertTrue(inspect(source()) is InspectionComplete)
        assertEquals(listOf("broken", "words", "seed"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `scoped key decryption failure stops the inspection`() = runTest {
        put("priv_key", "broken")
        key("")
        check(inspect(source()) is WalletDecryptionException)
        assertEquals(listOf("broken"), trace)
        assertEquals(1, reads)
    }

    @Test
    fun `cancellation and key service failure during backup inspection propagate`() = runTest {
        key()
        put("mnemonic", "words")
        for (failure in listOf(CancellationException("cancel"), KeyMaterialUnavailableException("unavailable"))) {
            reads = 0
            every { crypto.decryptPreference("prefs_mnemonic-owner", "words") } throws failure
            assertEquals(failure.javaClass, inspect(source())?.javaClass)
            assertEquals(1, reads)
        }
    }

    private fun buffers() = Sr25519Keypair(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3))

    private fun assertWiped(keys: Sr25519Keypair) {
        assertArrayEquals(byteArrayOf(0), keys.privateKey)
        assertArrayEquals(byteArrayOf(0), keys.nonce)
    }

    // Keep references to the two synthetic key pairs so the test observes the exact arrays used.
    private fun retained(legacy: Sr25519Keypair, scoped: Sr25519Keypair? = null): CredentialsDatasource {
        val snapshot = mockk<CredentialInspection>()
        coEvery { snapshot.retrieveKeys("-owner") } returns scoped
        coEvery { snapshot.retrieveKeys("") } returns legacy
        coEvery { snapshot.retrieveMnemonic(any()) } returns ""
        coEvery { snapshot.retrieveSeed(any()) } returns ""
        return mockk { coEvery { inspection() } returns snapshot }
    }

    @Test
    fun `a rejected legacy key is wiped`() = runTest {
        val legacy = buffers()
        every { codec.toSoraAddressOrNull(any()) } returns "unrelated"
        assertTrue(inspect(retained(legacy)) is InspectionComplete)
        assertWiped(legacy)
    }

    @Test
    fun `cancelling a lazy legacy ownership check wipes both keys`() = runTest {
        val legacy = buffers()
        val scoped = buffers()
        every { codec.toSoraAddressOrNull(any()) } throws CancellationException("cancel")
        assertTrue(inspect(retained(legacy, scoped)) is CancellationException)
        assertWiped(legacy)
        assertWiped(scoped)
    }

    @Test
    fun `successful legacy ownership check releases the temporary key and the inspected key`() = runTest {
        val legacy = buffers()
        val scoped = buffers()
        every { codec.toSoraAddressOrNull(any()) } returns "-owner"
        assertTrue(inspect(retained(legacy, scoped)) is InspectionComplete)
        assertWiped(legacy)
        assertWiped(scoped)
    }
}
