// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.feature_account_impl.data.repository.datasource

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import jp.co.soramitsu.common.data.EncryptedPreferences
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.common.util.EncryptionUtil
import jp.co.soramitsu.common.util.WalletDecryptionException
import jp.co.soramitsu.common.util.WalletEncryptionException
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialField
import jp.co.soramitsu.feature_account_api.domain.interfaces.StoredCredential
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningKeySnapshotTest {
    @get:Rule
    val folder = TemporaryFolder()

    // A replacement between collections is deterministic, even on a single test thread.
    private class Store(var current: Preferences, private var next: Preferences? = null) : DataStore<Preferences> {
        var reads = 0
        val commits = mutableListOf<Preferences>()

        override val data: Flow<Preferences> = flow {
            val snapshot = current
            reads++
            next?.let {
                current = it
                next = null
            }
            emit(snapshot)
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            current = transform(current).toPreferences()
            commits.add(current)
            return current
        }
    }

    private val crypto = mockk<EncryptionUtil> {
        every { encryptPreference(any(), any()) } answers { "box:" + secondArg<String>() }
        every { decryptPreference(any(), any()) } answers { secondArg<String>().removePrefix("box:") }
    }

    private fun source(store: DataStore<Preferences>): PrefsCredentialsDatasource {
        val preferences = SoraPreferences(store)
        return PrefsCredentialsDatasource(EncryptedPreferences(preferences, crypto), preferences)
    }

    private val keys = Sr25519Keypair(byteArrayOf(1), byteArrayOf(2), byteArrayOf(3))

    private fun assertKeys(value: Sr25519Keypair) {
        assertArrayEquals(keys.privateKey, value.privateKey)
        assertArrayEquals(keys.publicKey, value.publicKey)
        assertArrayEquals(keys.nonce, value.nonce)
    }

    private fun snapshot(suffix: String, secret: String, publicKey: String, nonce: String) = preferencesOf(
        stringPreferencesKey("prefs_priv_key" + suffix) to "box:$secret",
        stringPreferencesKey("prefs_pub_key" + suffix) to "box:$publicKey",
        stringPreferencesKey("prefs_key_nonce" + suffix) to "box:$nonce",
        stringPreferencesKey("prefs_seed-other") to "box:untouched",
    )

    @Test
    fun `failed encryption leaves the entire previous triple untouched`() = runTest {
        val original = snapshot("-owner", "11", "12", "13")
        val store = Store(original)
        val fault = WalletEncryptionException("fixture")
        every { crypto.encryptPreference("prefs_key_nonce-owner", "03") } throws fault

        val result = runCatching { source(store).saveKeys(keys, "-owner") }

        assertSame(fault, result.exceptionOrNull())
        assertTrue(store.commits.isEmpty())
        assertEquals(original, store.current)
    }

    @Test
    fun `save publishes exactly one complete encrypted triple and preserves other fields`() = runTest {
        val store = Store(snapshot("-owner", "11", "12", "13"))
        source(store).saveKeys(keys, "-owner")
        assertEquals(listOf(snapshot("-owner", "01", "02", "03")), store.commits)
        verify(exactly = 1) {
            crypto.encryptPreference("prefs_priv_key-owner", "01")
            crypto.encryptPreference("prefs_pub_key-owner", "02")
            crypto.encryptPreference("prefs_key_nonce-owner", "03")
        }
    }

    @Test
    fun `retrieval cannot mix two different key generations`() = runTest {
        val store = Store(snapshot("-owner", "01", "02", "03"), snapshot("-owner", "11", "12", "13"))
        assertKeys(requireNotNull(source(store).retrieveKeys("-owner")))
        assertEquals(1, store.reads)
        verify(exactly = 1) {
            crypto.decryptPreference("prefs_priv_key-owner", "box:01")
            crypto.decryptPreference("prefs_pub_key-owner", "box:02")
            crypto.decryptPreference("prefs_key_nonce-owner", "box:03")
        }
    }

    @Test
    fun `incomplete scoped key falls back to the legacy key in the same snapshot`() = runTest {
        val first = snapshot("", "01", "02", "03").toMutablePreferences()
        first[stringPreferencesKey("prefs_priv_key-owner")] = "box:aa"
        val store = Store(first.toPreferences(), snapshot("", "11", "12", "13"))
        val read = requireNotNull(source(store).readSigningKey("-owner"))
        assertTrue(read.fromLegacy)
        assertKeys(read.keyPair)
        assertEquals(1, store.reads)
    }

    @Test
    fun `a scoped signing key never decrypts a malformed legacy value`() = runTest {
        val prefs = snapshot("-owner", "01", "02", "03").toMutablePreferences()
        prefs[stringPreferencesKey("prefs_priv_key")] = "box:zz"
        val store = Store(prefs.toPreferences())
        val read = requireNotNull(source(store).readSigningKey("-owner"))
        assertFalse(read.fromLegacy)
        assertKeys(read.keyPair)
        verify(exactly = 0) { crypto.decryptPreference(any(), "box:zz") }
        assertEquals(1, store.reads)
    }

    @Test
    fun `malformed scoped data fails without reading a valid legacy key`() = runTest {
        val prefs = snapshot("", "01", "02", "03").toMutablePreferences()
        prefs[stringPreferencesKey("prefs_priv_key-owner")] = "box:zz"
        val store = Store(prefs.toPreferences())
        val error = runCatching { source(store).readSigningKey("-owner") }.exceptionOrNull()
        assertTrue(error is WalletDecryptionException)
        assertEquals("WALLET_KEY_VALUE_NOT_HEX", error?.message)
        verify(exactly = 0) { crypto.decryptPreference(any(), "box:01") }
        assertEquals(1, store.reads)
    }

    @Test
    fun `all draft fields including unreadable and absent values come from one snapshot`() = runTest {
        val first = snapshot("-owner", "01", "02", "03").toMutablePreferences()
        first[stringPreferencesKey("prefs_mnemonic-owner")] = "box:broken"
        val next = snapshot("-owner", "11", "12", "13").toMutablePreferences()
        next[stringPreferencesKey("prefs_mnemonic-owner")] = "box:other"
        next[stringPreferencesKey("prefs_seed-owner")] = "box:other"
        every { crypto.decryptPreference("prefs_mnemonic-owner", "box:broken") } throws WalletDecryptionException("fixture")
        val store = Store(first.toPreferences(), next.toPreferences())
        val fields = source(store).readStoredCredentials("-owner")
        assertEquals("01", (fields[CredentialField.PRIVATE_KEY] as StoredCredential.Present).value)
        assertEquals("02", (fields[CredentialField.PUBLIC_KEY] as StoredCredential.Present).value)
        assertEquals("03", (fields[CredentialField.KEY_NONCE] as StoredCredential.Present).value)
        assertSame(StoredCredential.Unreadable, fields[CredentialField.MNEMONIC])
        assertSame(StoredCredential.Absent, fields[CredentialField.SEED])
        assertEquals(1, store.reads)
    }

    @Test
    fun `on disk a failed replacement leaves the previous triple intact across reopen`() = runBlocking {
        val file = File(folder.root, "keys.preferences_pb")
        suspend fun withStore(block: suspend (PrefsCredentialsDatasource) -> Unit) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                block(source(PreferenceDataStoreFactory.create(scope = scope) { file }))
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
        withStore { credentials ->
            credentials.saveKeys(keys, "-owner")
            val replacement = Sr25519Keypair(byteArrayOf(4), byteArrayOf(5), byteArrayOf(6))
            val fault = WalletEncryptionException("fixture")
            every { crypto.encryptPreference("prefs_key_nonce-owner", "06") } throws fault
            assertSame(fault, runCatching { credentials.saveKeys(replacement, "-owner") }.exceptionOrNull())
        }
        assertTrue(file.length() > 0)
        withStore { credentials ->
            val read = requireNotNull(credentials.readSigningKey("-owner"))
            assertFalse(read.fromLegacy)
            assertKeys(read.keyPair)
        }
    }

    @Test
    fun `presence and decryption use the same ciphertext when the value changes`() = runTest {
        val key = stringPreferencesKey("prefs_mnemonic-owner")
        val store = Store(preferencesOf(key to "box:first"), preferencesOf(key to "box:second"))
        val result = source(store).readStoredCredential(CredentialField.MNEMONIC, "-owner")
        assertEquals("first", (result as StoredCredential.Present).value)
        assertEquals(1, store.reads)
        verify(exactly = 1) { crypto.decryptPreference("prefs_mnemonic-owner", "box:first") }
    }

    @Test
    fun `absent and unreadable credentials stay distinct`() = runTest {
        val key = stringPreferencesKey("prefs_seed-owner")
        val absent = Store(emptyPreferences())
        assertSame(StoredCredential.Absent, source(absent).readStoredCredential(CredentialField.SEED, "-owner"))
        verify(exactly = 0) { crypto.decryptPreference(any(), any()) }
        every { crypto.decryptPreference(key.name, "box:broken") } throws WalletDecryptionException("fixture")
        for (encrypted in listOf("box:", "box:broken")) {
            val store = Store(preferencesOf(key to encrypted))
            assertSame(StoredCredential.Unreadable, source(store).readStoredCredential(CredentialField.SEED, "-owner"))
            assertEquals(1, store.reads)
        }
    }

    @Test
    fun `legacy unsuffixed names support both old hex spellings and new saves`() = runTest {
        val store = Store(snapshot("", "0X0A", "0x0B", "0c"))
        val credentials = source(store)
        val old = requireNotNull(credentials.retrieveKeys(""))
        assertArrayEquals(byteArrayOf(10), old.privateKey)
        assertArrayEquals(byteArrayOf(11), old.publicKey)
        assertArrayEquals(byteArrayOf(12), old.nonce)
        credentials.saveKeys(keys, "")
        assertEquals(snapshot("", "01", "02", "03"), store.current)
    }

    @Test
    fun `insert and repair bind each value to its own destination before the single edit`() = runTest {
        val store = Store(emptyPreferences())
        val credentials = source(store)
        val fields = linkedMapOf(
            CredentialField.PRIVATE_KEY to "prefs_priv_key-owner",
            CredentialField.PUBLIC_KEY to "prefs_pub_key-owner",
            CredentialField.KEY_NONCE to "prefs_key_nonce-owner",
            CredentialField.MNEMONIC to "prefs_mnemonic-owner",
            CredentialField.SEED to "prefs_seed-owner",
        )
        every { crypto.encryptPreference(any(), any()) } answers {
            firstArg<String>() + ":" + secondArg<String>()
        }
        for (generation in listOf("new", "replacement")) {
            val values = fields.keys.associateWith { generation + it.name }
            if (generation == "new") {
                credentials.writeCredentialsIfAbsent("-owner", values)
            } else {
                credentials.replaceCredentialsForRepair("-owner", values)
            }
            for ((field, name) in fields) {
                assertEquals("$name:${values.getValue(field)}", store.current[stringPreferencesKey(name)])
            }
        }
        assertEquals(2, store.commits.size)
    }

    @Test
    fun `a failed bound read cannot fall back to a valid legacy key`() = runTest {
        val prefs = snapshot("", "01", "02", "03").toMutablePreferences()
        prefs[stringPreferencesKey("prefs_priv_key-owner")] = "box:01"
        val fault = WalletDecryptionException("wrong destination")
        every { crypto.decryptPreference("prefs_priv_key-owner", "box:01") } throws fault
        val store = Store(prefs.toPreferences())
        assertSame(fault, runCatching { source(store).readSigningKey("-owner") }.exceptionOrNull())
        verify(exactly = 0) { crypto.decryptPreference("prefs_priv_key", any()) }
        assertEquals(1, store.reads)
    }

    @Test
    fun `malformed nonce remains a decryption error`() = runTest {
        val store = Store(snapshot("-owner", "01", "02", "zz"))
        val error = runCatching { source(store).retrieveKeys("-owner") }.exceptionOrNull()
        assertTrue(error is WalletDecryptionException)
        assertEquals("WALLET_KEY_VALUE_NOT_HEX", error?.message)
        assertTrue(store.commits.isEmpty())
    }
}
