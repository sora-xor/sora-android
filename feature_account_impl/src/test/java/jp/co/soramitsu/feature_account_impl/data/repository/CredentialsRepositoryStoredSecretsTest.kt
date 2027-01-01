package jp.co.soramitsu.feature_account_impl.data.repository

import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.unmockkObject
import io.mockk.verify
import jp.co.soramitsu.common.account.RecoveryPhrase
import jp.co.soramitsu.common.account.Sora2AddressCodec
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.StoredSecretHex
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.domain.ResponseCode
import jp.co.soramitsu.common.domain.SoraException
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.util.CryptoAssistant
import jp.co.soramitsu.common.util.json_decoder.JsonAccountsEncoder
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialField
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsDatasource
import jp.co.soramitsu.feature_account_api.domain.interfaces.SigningKeyRead
import jp.co.soramitsu.feature_account_impl.domain.keys.FakeCredentialsDatasource
import jp.co.soramitsu.feature_account_impl.domain.keys.FakeStoredKeyCrypto
import jp.co.soramitsu.feature_account_impl.domain.keys.toHex
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The credential repository's rules for stored secrets, run against an in-memory preference
 * store and a stand-in for the native sr25519 library (JVM tests cannot load it). The phrase
 * parser, the seed derivation and the address codec are the production ones. The same rules run
 * against the real library and real storage in WalletUpgradeScenarioTest.
 */
class CredentialsRepositoryStoredSecretsTest {

    private val codec = Sora2AddressCodec()
    private val crypto = FakeStoredKeyCrypto()
    private val store = FakeCredentialsDatasource()
    private val json = mockk<JsonAccountsEncoder>()
    private val repository = CredentialsRepositoryImpl(store, mockk<CryptoAssistant>(), codec, json, crypto)

    private val phrase = requireNotNull(RecoveryPhrase.parseOrNull(TWELVE))
    private val keys = crypto.generateKeypair(phrase.miniSeed())
    private val address = requireNotNull(codec.toSoraAddressOrNull(keys.publicKey))
    private val account = SoraAccount(address, "Name")
    private val seedHex = StoredSecretHex.encode(phrase.miniSeed())
    private val fullSeedHex = StoredSecretHex.encode(phrase.fullSeed())

    @Before
    fun normalMode() {
        WalletRecoveryCapabilityGate.enterNormal()
        // Other test classes in the same JVM mock the phrase and seed libraries; this one runs
        // the real ones.
        unmockkAll()
        mockkObject(WalletDiagnostics)
        every { WalletDiagnostics.log(any<WalletDiagnostics.Breadcrumb>()) } just runs
    }

    @After
    fun release() {
        unmockkObject(WalletDiagnostics)
    }

    @Test
    fun `a phrase is valid with any BIP39 length and any separators the parser accepts`() = runTest {
        listOf(TWELVE, FIFTEEN, EIGHTEEN, TWENTY_ONE, TWENTY_FOUR).forEach { text ->
            assertTrue(repository.isMnemonicValid(text))
            assertTrue(repository.isMnemonicValid(text.replace(" ", ",")))
            assertTrue(repository.isMnemonicValid(text.replace(" ", ", ")))
            assertEquals(64, repository.convertPassphraseToSeed(text).length)
            assertEquals(
                repository.convertPassphraseToSeed(text),
                repository.convertRetainedSoraPassphraseToSeed(text.replace(" ", ",")),
            )
        }
        assertEquals(seedHex, repository.convertPassphraseToSeed(TWELVE))
        assertEquals(PINNED_TWELVE_SEED, seedHex)
        assertFalse(repository.isMnemonicValid("abandon abandon abandon"))
        assertFalse(repository.isMnemonicValid(""))
    }

    @Test
    fun `a draft stores nothing until it is committed and then writes each value once`() = runTest {
        val draft = repository.draftFromMnemonic(TWELVE.replace(" ", ", "), "Name")
        assertEquals(address, draft.address)
        assertTrue(store.values.isEmpty())

        assertEquals(account, repository.commitDraft(draft))

        assertEquals(1, store.addOnlyWrites.size)
        assertEquals(
            setOf(
                CredentialField.PRIVATE_KEY,
                CredentialField.PUBLIC_KEY,
                CredentialField.KEY_NONCE,
                CredentialField.MNEMONIC,
            ),
            store.addOnlyWrites.single().keys,
        )
        // New phrases are stored in the canonical form.
        assertEquals(TWELVE, store.addOnlyWrites.single()[CredentialField.MNEMONIC])
        assertTrue(store.replacingWrites.isEmpty())
        assertTrue(repository.storedKeyProvesAddress(address))
    }

    @Test
    fun `a raw seed import writes the seed and keys only where absent`() = runTest {
        val draft = repository.draftFromRawSeed("0x$seedHex", "Seed")
        assertEquals(address, draft.address)
        repository.commitDraft(draft)
        assertEquals(seedHex, store.addOnlyWrites.single()[CredentialField.SEED])
        assertFalse(CredentialField.MNEMONIC in store.addOnlyWrites.single())
    }

    @Test
    fun `a raw seed with a line break or spaces is the same seed and new writes store 64 hex characters`() =
        runTest {
            // What a note app gives when the 64 characters wrapped onto two lines, and a seed
            // typed in groups. Every release read these (BouncyCastle Hex.decode skips them).
            val wrapped = seedHex.take(32) + "\n" + seedHex.drop(32)
            val grouped = "0x" + seedHex.uppercase().chunked(8).joinToString(" ")
            listOf(wrapped, grouped).forEach { typed ->
                store.values.clear()
                store.addOnlyWrites.clear()
                assertTrue(repository.isRawSeedValid(typed.removePrefix("0x")))
                val draft = repository.draftFromRawSeed(typed, "Seed")
                assertEquals(address, draft.address)
                // The draft holds the 32 bytes as lower-case hex, not the typed text.
                assertEquals(seedHex, draft.seedHex)
                repository.commitDraft(draft)
                assertEquals(seedHex, store.addOnlyWrites.single()[CredentialField.SEED])
            }

            // 3.8.6.3 stored the typed text as it was. It is this account's seed.
            store.values.clear()
            store.addOnlyWrites.clear()
            store.putKeys(address, keys)
            store.put(CredentialField.SEED, address, wrapped)
            val before = store.snapshot()
            val material = repository.retrieveBackupMaterial(account)
            assertTrue(material.canSign)
            assertEquals(seedHex, material.seedHex)
            assertFalse(material.storedSeedDoesNotMatch)
            assertEquals(seedHex, repository.retrieveSeed(account))
            // Importing the same seed again adopts the stored set and writes nothing.
            repository.commitDraft(repository.draftFromRawSeed(wrapped, "Seed"))
            assertEquals(before, store.snapshot())
            assertTrue(store.addOnlyWrites.isEmpty() && store.replacingWrites.isEmpty())
        }

    @Test
    fun `a repair with a raw seed typed with a line break is accepted as proven`() = runTest {
        val wrapped = seedHex.take(32) + "\n" + seedHex.drop(32)
        val other = crypto.generateKeypair(ByteArray(32) { 9 })
        store.putKeys(address, other)
        val before = store.snapshot()

        val error = runCatching {
            repository.repairWithDraft(repository.draftFromRawSeed(wrapped, "Seed"))
        }.exceptionOrNull()

        // The draft passed the proof (it is this address's key and its seed re-derives it). It
        // stops only where a JVM test must stop: no app context to keep the copy in.
        assertEquals(
            ResponseCode.ACCOUNT_REPAIR_COPY_FAILED,
            (error as? SoraException)?.errorResponseCode,
        )
        assertEquals(before, store.snapshot())
    }

    @Test
    fun `the phrase or seed entered for an account that signs is kept only where it has none`() =
        runTest {
            // A wallet that arrived as a key pair (the JSON import): nothing else is stored.
            store.putKeys(address, keys)
            val keysBefore = store.snapshot()

            assertTrue(repository.addMissingBackup(repository.draftFromMnemonic(TWELVE.replace(" ", ","), "Name")))

            // Add-only, the phrase alone, in the canonical form; every key value is untouched.
            assertEquals(mapOf(CredentialField.MNEMONIC to TWELVE), store.addOnlyWrites.single())
            assertTrue(store.replacingWrites.isEmpty())
            keysBefore.forEach { (key, value) -> assertEquals(key, value, store.values[key]) }
            val material = repository.retrieveBackupMaterial(account)
            assertTrue(material.canSign)
            assertEquals(TWELVE.split(" "), material.phraseWords)

            // Entered again: nothing more to add.
            assertFalse(repository.addMissingBackup(repository.draftFromMnemonic(TWELVE, "Name")))
            assertEquals(1, store.addOnlyWrites.size)

            // The raw seed of the same account is kept next to it where no seed is stored.
            assertTrue(repository.addMissingBackup(repository.draftFromRawSeed(seedHex, "Name")))
            assertEquals(mapOf(CredentialField.SEED to seedHex), store.addOnlyWrites.last())
            assertFalse(repository.addMissingBackup(repository.draftFromRawSeed(seedHex, "Name")))
            assertTrue(store.replacingWrites.isEmpty())
        }

    @Test
    fun `nothing is added as a backup over a stored value, an unproven key or a backup file`() =
        runTest {
            val other = crypto.generateKeypair(ByteArray(32) { 9 })
            val refused: List<FakeCredentialsDatasource.() -> Unit> = listOf(
                // A phrase is stored already, even when it is another wallet's.
                {
                    putKeys(address, keys)
                    put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
                },
                // A phrase is stored but cannot be read.
                {
                    putKeys(address, keys)
                    markUnreadable(CredentialField.MNEMONIC, address)
                },
                // The stored key does not prove the address (that is the repair's job).
                { putKeys(address, other) },
                // No key at all.
                { },
                // An explicit watch-only marker.
                {
                    putKeys(address, keys)
                    watchOnly += address
                },
                // The account reaches its phrase through the release-era entry: the text it
                // was stored with (commas) must stay the one that is read.
                {
                    putKeys(address, keys)
                    putKeys("", keys)
                    put(CredentialField.MNEMONIC, "", TWELVE.replace(" ", ","))
                },
            )
            refused.forEach { arrange ->
                store.values.clear()
                store.unreadable.clear()
                store.watchOnly.clear()
                store.addOnlyWrites.clear()
                store.arrange()
                val before = store.snapshot()

                assertFalse(repository.addMissingBackup(repository.draftFromMnemonic(TWELVE, "Name")))

                assertEquals(before, store.snapshot())
                assertTrue(store.addOnlyWrites.isEmpty() && store.replacingWrites.isEmpty())
            }

            // A backup file is the key pair itself: it has no phrase or seed to keep.
            store.values.clear()
            store.unreadable.clear()
            store.watchOnly.clear()
            store.putKeys(address, keys)
            val fromFile = jp.co.soramitsu.feature_account_api.domain.model.WalletDraft(
                address = address,
                accountName = "Name",
                mnemonic = null,
                seedHex = "",
                keypair = Sr25519Keypair(keys.privateKey.copyOf(), keys.publicKey.copyOf(), keys.nonce.copyOf()),
                source = jp.co.soramitsu.feature_account_api.domain.model.WalletDraft.Source.JSON,
                wipeKeypair = {},
            )
            assertFalse(repository.addMissingBackup(fromFile))
            assertTrue(store.addOnlyWrites.isEmpty())
        }

    @Test
    fun `adopting a stored key set never shadows a phrase the account reaches through the release-era entry`() =
        runTest {
            store.putKeys(address, keys)
            store.putKeys("", keys)
            store.put(CredentialField.MNEMONIC, "", TWELVE.replace(" ", ","))
            val before = store.snapshot()

            assertEquals(account, repository.commitDraft(repository.draftFromMnemonic(TWELVE, "Name")))

            // The text the SORA v1 identity was derived from is still the one that is read.
            assertEquals(before, store.snapshot())
            assertEquals(TWELVE.replace(" ", ","), repository.retrieveMnemonic(account))
        }

    @Test
    fun `opening a backup file and writing one never run on the caller's thread`() = runTest {
        val caller = Thread.currentThread()
        var decodeThread: Thread? = null
        every { json.decode("{json}", "password") } answers {
            decodeThread = Thread.currentThread()
            listOf(
                JsonAccountsEncoder.ImportedAccount(
                    Sr25519Keypair(keys.privateKey.copyOf(), keys.publicKey.copyOf(), keys.nonce.copyOf()),
                    "From file",
                )
            )
        }
        val draft = repository.draftsFromJson("{json}", "password", "").single()
        assertEquals(address, draft.address)
        assertTrue(decodeThread != null && decodeThread !== caller)

        store.putKeys(address, keys)
        var encodeThread: Thread? = null
        every { json.generate(any<JsonAccountsEncoder.ExportAccount>(), "password", any()) } answers {
            encodeThread = Thread.currentThread()
            "{export}"
        }
        assertEquals("{export}", repository.generateJson(listOf(account), "password"))
        assertTrue(encodeThread != null && encodeThread !== caller)
    }

    @Test
    fun `stored keys that prove the address are adopted unchanged whatever is stored next to them`() =
        runTest {
            val variants: List<FakeCredentialsDatasource.() -> Unit> = listOf(
                // The same phrase stored with commas (2.3.x) and a 64-byte seed cache (3.8.2.0).
                {
                    put(CredentialField.MNEMONIC, address, TWELVE.replace(" ", ","))
                    put(CredentialField.SEED, address, fullSeedHex)
                },
                // Upper-case hex with a 0X prefix.
                { put(CredentialField.SEED, address, "0X" + seedHex.uppercase()) },
                // A phrase and a seed that belong to another wallet.
                {
                    put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
                    put(CredentialField.SEED, address, "11".repeat(32))
                },
                // A seed that cannot be read.
                { markUnreadable(CredentialField.SEED, address) },
            )
            variants.forEach { arrange ->
                store.values.clear()
                store.unreadable.clear()
                store.addOnlyWrites.clear()
                // A nonce that is not the freshly derived one: the key still signs.
                store.putKeys(address, Sr25519Keypair(keys.privateKey, keys.publicKey, ByteArray(32) { 7 }))
                store.arrange()
                val before = store.snapshot()

                val draft = repository.draftFromMnemonic(TWELVE, "Name")
                assertEquals(account, repository.commitDraft(draft))

                // Nothing stored was changed; at most the absent phrase was added.
                before.forEach { (key, value) -> assertEquals(key, value, store.values[key]) }
                assertTrue(store.replacingWrites.isEmpty())
                assertTrue(
                    store.addOnlyWrites.all { it.keys == setOf(CredentialField.MNEMONIC) }
                )
            }
        }

    @Test
    fun `missing values are added when everything stored agrees`() = runTest {
        // Killed between two preference edits: no nonce. The phrase was stored with commas and
        // the seed cache holds the 64-byte value.
        store.put(CredentialField.PRIVATE_KEY, address, keys.privateKey.toHex().uppercase())
        store.put(CredentialField.PUBLIC_KEY, address, "0X" + keys.publicKey.toHex())
        store.put(CredentialField.MNEMONIC, address, TWELVE.replace(" ", ","))
        store.put(CredentialField.SEED, address, fullSeedHex)
        assertFalse(repository.storedKeyProvesAddress(address))
        val before = store.snapshot()

        repository.commitDraft(repository.draftFromMnemonic(TWELVE, "Name"))

        assertEquals(setOf(CredentialField.KEY_NONCE), store.addOnlyWrites.single().keys)
        before.forEach { (key, value) -> assertEquals(key, value, store.values[key]) }
        assertTrue(repository.storedKeyProvesAddress(address))
    }

    @Test
    fun `stored values that differ or cannot be read stop the import and write nothing`() = runTest {
        val other = crypto.generateKeypair(ByteArray(32) { 9 })
        val conflicts: List<FakeCredentialsDatasource.() -> Unit> = listOf(
            // Another wallet's key pair stored under this address.
            { putKeys(address, other) },
            // The private key cannot be read.
            {
                putKeys(address, keys)
                markUnreadable(CredentialField.PRIVATE_KEY, address)
            },
            // No usable key, and the stored phrase is another wallet's.
            {
                put(CredentialField.PUBLIC_KEY, address, keys.publicKey.toHex())
                put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
            },
            // No usable key, and a 64-byte seed whose tail is not this phrase's derivation.
            {
                put(CredentialField.PUBLIC_KEY, address, keys.publicKey.toHex())
                put(CredentialField.SEED, address, seedHex + "00".repeat(32))
            },
            // An explicit watch-only marker.
            { watchOnly += address },
        )
        conflicts.forEach { arrange ->
            store.values.clear()
            store.unreadable.clear()
            store.watchOnly.clear()
            store.arrange()
            val before = store.snapshot()

            val error = runCatching {
                repository.commitDraft(repository.draftFromMnemonic(TWELVE, "Name"))
            }.exceptionOrNull()

            assertEquals(
                ResponseCode.ACCOUNT_STORAGE_CONFLICT,
                (error as? SoraException)?.errorResponseCode,
            )
            assertEquals(before, store.snapshot())
            assertTrue(store.addOnlyWrites.isEmpty() && store.replacingWrites.isEmpty())
        }
    }

    @Test
    fun `repair writes nothing when the copy of the old values cannot be kept`() = runTest {
        val other = crypto.generateKeypair(ByteArray(32) { 9 })
        store.putKeys(address, other)
        val before = store.snapshot()

        // No app context is prepared in a JVM test, so the quarantine copy cannot be made.
        val error = runCatching {
            repository.repairWithDraft(repository.draftFromMnemonic(TWELVE, "Name"))
        }.exceptionOrNull()

        assertEquals(
            ResponseCode.ACCOUNT_REPAIR_COPY_FAILED,
            (error as? SoraException)?.errorResponseCode,
        )
        assertEquals(before, store.snapshot())
        assertTrue(store.replacingWrites.isEmpty())
    }

    @Test
    fun `repair never replaces a stored key that already proves the address`() = runTest {
        store.putKeys(address, Sr25519Keypair(keys.privateKey, keys.publicKey, ByteArray(32) { 7 }))
        store.put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
        val before = store.snapshot()

        assertEquals(account, repository.repairWithDraft(repository.draftFromMnemonic(TWELVE, "Name")))

        assertEquals(before, store.snapshot())
        assertTrue(store.replacingWrites.isEmpty())
    }

    @Test
    fun `the seed shown is the canonical 32 bytes and the stored value stays`() = runTest {
        store.putKeys(address, keys)
        store.put(CredentialField.MNEMONIC, address, TWELVE.replace(" ", ","))
        store.put(CredentialField.SEED, address, fullSeedHex)
        val before = store.snapshot()

        assertEquals(seedHex, repository.retrieveSeed(account))
        val material = repository.retrieveBackupMaterial(account)
        assertTrue(material.canSign)
        assertEquals(TWELVE.split(" "), material.phraseWords)
        assertEquals(seedHex, material.seedHex)
        assertFalse(material.onlyJsonExport)
        // The raw stored text is still what was typed, and nothing was written.
        assertEquals(TWELVE.replace(" ", ","), repository.retrieveMnemonic(account))
        assertEquals(before, store.snapshot())
        assertTrue(store.addOnlyWrites.isEmpty())
    }

    @Test
    fun `a derived seed is cached only where no seed is stored`() = runTest {
        store.putKeys(address, keys)
        store.put(CredentialField.MNEMONIC, address, TWELVE)

        assertEquals(seedHex, repository.retrieveSeed(account))
        assertEquals(mapOf(CredentialField.SEED to seedHex), store.addOnlyWrites.single())
        // A second read finds the cache and writes nothing more.
        assertEquals(seedHex, repository.retrieveSeed(account))
        assertEquals(1, store.addOnlyWrites.size)
    }

    @Test
    fun `the raw seed screen gets what it may show and the seed from one judgement`() = runTest {
        store.putKeys(address, keys)
        store.put(CredentialField.MNEMONIC, address, TWELVE)

        val material = repository.retrieveBackupMaterialForSeed(account)

        assertTrue(material.canSign)
        assertEquals(TWELVE.split(" "), material.phraseWords)
        assertEquals(seedHex, material.seedHex)
        // The stored key was proven once (one challenge signed), not once per question.
        assertEquals(1, crypto.challenges.size)
        // As retrieveSeed does: the derived seed is cached where none is stored, add-only.
        assertEquals(mapOf(CredentialField.SEED to seedHex), store.addOnlyWrites.single())
        assertTrue(store.replacingWrites.isEmpty())
        // The next time it is found and nothing more is written.
        assertEquals(seedHex, repository.retrieveBackupMaterialForSeed(account).seedHex)
        assertEquals(1, store.addOnlyWrites.size)
    }

    @Test
    fun `the raw seed screen never writes next to a stored seed or without a matching one`() =
        runTest {
            // A 64-byte cached seed (3.6.0.0 to 3.8.2.0): shown as its 32 bytes, left as it is.
            store.putKeys(address, keys)
            store.put(CredentialField.MNEMONIC, address, TWELVE)
            store.put(CredentialField.SEED, address, fullSeedHex)
            val before = store.snapshot()
            assertEquals(seedHex, repository.retrieveBackupMaterialForSeed(account).seedHex)
            assertEquals(before, store.snapshot())

            // Another wallet's phrase and no seed: nothing to show and nothing to cache.
            store.put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
            store.values.remove("prefs_seed$address")
            val other = store.snapshot()
            val material = repository.retrieveBackupMaterialForSeed(account)
            assertTrue(material.canSign)
            assertFalse(material.hasSeed)
            assertEquals(other, store.snapshot())
            assertTrue(store.addOnlyWrites.isEmpty())
            assertTrue(store.replacingWrites.isEmpty())
        }

    @Test
    fun `fifteen eighteen and twenty one word wallets keep their seed without a cache write`() = runTest {
        listOf(FIFTEEN, EIGHTEEN, TWENTY_ONE).forEach { text ->
            val legacyPhrase = requireNotNull(RecoveryPhrase.parseOrNull(text))
            val legacyKeys = crypto.generateKeypair(legacyPhrase.miniSeed())
            val legacyAddress = requireNotNull(codec.toSoraAddressOrNull(legacyKeys.publicKey))
            store.putKeys(legacyAddress, legacyKeys)
            store.put(CredentialField.MNEMONIC, legacyAddress, text)

            assertEquals(
                StoredSecretHex.encode(legacyPhrase.miniSeed()),
                repository.retrieveSeed(SoraAccount(legacyAddress, "Legacy")),
            )
        }
        assertTrue(store.addOnlyWrites.isEmpty())
    }

    @Test
    fun `material of another wallet is never offered as the backup and JSON export still works`() =
        runTest {
            store.putKeys(address, keys)
            store.put(CredentialField.MNEMONIC, address, TWENTY_FOUR)
            store.put(CredentialField.SEED, address, "11".repeat(32))
            val before = store.snapshot()

            val material = repository.retrieveBackupMaterial(account)
            assertTrue(material.canSign)
            assertTrue(material.onlyJsonExport)
            assertTrue(material.storedPhraseDoesNotMatch && material.storedSeedDoesNotMatch)
            assertTrue(runCatching { repository.retrieveSeed(account) }.isFailure)

            // The sr25519 JSON export encodes the stored key pair; it gets no seed here.
            val exported = slot<JsonAccountsEncoder.ExportAccount>()
            var privateKeyAtEncoding = ByteArray(0)
            every { json.generate(capture(exported), any(), any()) } answers {
                privateKeyAtEncoding = exported.captured.keypair.privateKey.copyOf()
                "json"
            }
            assertEquals("json", repository.generateJson(listOf(account), "password"))
            assertArrayEquals(keys.publicKey, exported.captured.keypair.publicKey)
            assertArrayEquals(keys.privateKey, privateKeyAtEncoding)
            assertEquals(0, exported.captured.seed.size)
            // The copy of the key handed to the encoder is wiped afterwards.
            assertArrayEquals(ByteArray(32), exported.captured.keypair.privateKey)
            assertEquals(before, store.snapshot())
        }

    @Test
    fun `JSON export uses the same checked key even when storage changes`() = runTest {
        val checked = Sr25519Keypair(keys.privateKey.copyOf(), keys.publicKey.copyOf(), keys.nonce.copyOf())
        val replacement = crypto.generateKeypair(ByteArray(32) { 9 })
        var reads = 0
        val changing = object : CredentialsDatasource by store {
            override suspend fun readSigningKey(address: String): SigningKeyRead? {
                if (address != account.substrateAddress) return store.readSigningKey(address)
                reads++
                return SigningKeyRead(if (reads == 1) checked else replacement, fromLegacy = false)
            }
        }
        val exporter = CredentialsRepositoryImpl(changing, mockk<CryptoAssistant>(), codec, json, crypto)
        every { json.generate(any<JsonAccountsEncoder.ExportAccount>(), "password", any()) } answers {
            val exported = firstArg<JsonAccountsEncoder.ExportAccount>()
            assertTrue(exported.keypair === checked)
            assertArrayEquals(keys.privateKey, exported.keypair.privateKey)
            assertArrayEquals(keys.nonce, checked.nonce)
            "json"
        }
        assertEquals("json", exporter.generateJson(listOf(account), "password"))
        assertEquals(1, reads)
        assertArrayEquals(ByteArray(32), checked.privateKey)
        assertArrayEquals(ByteArray(32), checked.nonce)
    }

    @Test
    fun `JSON export wipes the checked key and seed if encoding fails`() = runTest {
        store.putKeys(address, keys)
        store.put(CredentialField.SEED, address, seedHex)
        val exported = slot<JsonAccountsEncoder.ExportAccount>()
        val failure = IllegalStateException("encoder failed")
        every { json.generate(capture(exported), any(), any()) } throws failure
        val thrown = runCatching { repository.generateJson(listOf(account), "password") }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertEquals(failure.message, thrown?.message)
        val checked = exported.captured.keypair as Sr25519Keypair
        assertArrayEquals(ByteArray(32), checked.privateKey)
        assertArrayEquals(ByteArray(32), checked.nonce)
        assertArrayEquals(ByteArray(32), exported.captured.seed)
    }

    @Test
    fun `both JSON export entry points refuse passwords shorter than six characters`() = runTest {
        store.putKeys(address, keys)
        val draft = repository.draftFromRawSeed(seedHex, "Draft")
        try {
            for (password in listOf("", "12345")) {
                val stored = runCatching { repository.generateJson(listOf(account), password) }
                val pending = runCatching { repository.generateJsonForDraft(draft, password) }
                assertEquals("JSON_EXPORT_PASSWORD", stored.exceptionOrNull()?.message)
                assertEquals("JSON_EXPORT_PASSWORD", pending.exceptionOrNull()?.message)
            }
            verify(exactly = 0) { json.generate(any<JsonAccountsEncoder.ExportAccount>(), any(), any()) }
        } finally {
            draft.destroy()
        }
    }

    @Test
    fun `an account whose stored key does not prove its address is never exported`() = runTest {
        // The right public key next to another wallet's private key and nonce, and the
        // account's own phrase: nothing here would make the file a backup of this account.
        val other = crypto.generateKeypair(ByteArray(32) { 9 })
        store.put(CredentialField.PRIVATE_KEY, address, other.privateKey.toHex())
        store.put(CredentialField.PUBLIC_KEY, address, keys.publicKey.toHex())
        store.put(CredentialField.KEY_NONCE, address, other.nonce.toHex())
        store.put(CredentialField.MNEMONIC, address, TWELVE)
        val working = crypto.generateKeypair(ByteArray(32) { 0xff.toByte() })
        val workingAddress = requireNotNull(codec.toSoraAddressOrNull(working.publicKey))
        store.putKeys(workingAddress, working)
        val before = store.snapshot()

        // Alone, and as one of several chosen accounts: no file is made at all.
        listOf(
            listOf(account),
            listOf(SoraAccount(workingAddress, "Working"), account),
        ).forEach { chosen ->
            val error = runCatching { repository.generateJson(chosen, "password") }.exceptionOrNull()
            assertEquals(
                ResponseCode.ACCOUNT_KEYS_NOT_EXPORTABLE,
                (error as? SoraException)?.errorResponseCode,
            )
        }
        verify(exactly = 0) { json.generate(any<JsonAccountsEncoder.ExportAccount>(), any(), any()) }
        verify(exactly = 0) {
            json.generate(any<List<JsonAccountsEncoder.ExportAccount>>(), any<String>(), any<String>())
        }
        // The phrase that does match is still offered as the backup.
        assertEquals(TWELVE.split(" "), repository.retrieveBackupMaterial(account).phraseWords)
        assertEquals(before, store.snapshot())
    }

    @Test
    fun `JSON export of several accounts hands over each canonical seed`() = runTest {
        val secondSeed = ByteArray(32) { 0xff.toByte() }
        val secondKeys = crypto.generateKeypair(secondSeed)
        val secondAddress = requireNotNull(codec.toSoraAddressOrNull(secondKeys.publicKey))
        store.putKeys(address, keys)
        store.put(CredentialField.MNEMONIC, address, TWELVE)
        store.put(CredentialField.SEED, address, fullSeedHex)
        store.putKeys(secondAddress, secondKeys)
        store.put(CredentialField.SEED, secondAddress, "0X" + "FF".repeat(32))

        val exported = slot<List<JsonAccountsEncoder.ExportAccount>>()
        var seedsAtEncoding = emptyList<ByteArray>()
        every { json.generate(capture(exported), any<String>(), any<String>()) } answers {
            seedsAtEncoding = exported.captured.map { it.seed.copyOf() }
            "json"
        }
        repository.generateJson(listOf(account, SoraAccount(secondAddress, "Second")), "password")

        assertArrayEquals(phrase.miniSeed(), seedsAtEncoding[0])
        assertArrayEquals(secondSeed, seedsAtEncoding[1])
    }

    private companion object {
        const val TWELVE =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        const val PINNED_TWELVE_SEED = "4ed8d4b17698ddeaa1f1559f152f87b5d472f725ca86d341bd0276f1b61197e2"
        const val FIFTEEN =
            "adapt explain ecology dinner glare old unfair empty expect road off suggest dash " +
                "dolphin case"
        const val EIGHTEEN =
            "fabric expire sight menu twenty pretty piano eager weasel unit name submit buffalo " +
                "lemon drift prefer glide cat"
        const val TWENTY_ONE =
            "adapt explain ecology dinner glare old unfair empty expect road off suggest dash " +
                "dolphin captain version oval census uncover inform apology"
        const val TWENTY_FOUR =
            "abandon amount liar amount expire adjust cage candy arch gather drum bullet absurd " +
                "math era live bid rhythm alien crouch range attend journey unaware"
    }
}
