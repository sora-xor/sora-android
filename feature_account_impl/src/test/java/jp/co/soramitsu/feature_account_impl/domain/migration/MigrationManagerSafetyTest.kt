package jp.co.soramitsu.feature_account_impl.domain.migration

import androidx.room.withTransaction
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import java.security.MessageDigest
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.Sora2AddressCodec
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusDerivationProfiles
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.util.CryptoAssistant
import jp.co.soramitsu.common.util.KeyMaterialUnavailableException
import jp.co.soramitsu.common.util.WalletDecryptionException
import jp.co.soramitsu.common.util.json_decoder.JsonAccountsEncoder
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.SetUpAgainScope
import jp.co.soramitsu.core_db.WalletRecoveryKind
import jp.co.soramitsu.core_db.WalletUpgradeBackup
import jp.co.soramitsu.core_db.dao.AccountDao
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal
import jp.co.soramitsu.core_db.model.WalletMigrationIds
import jp.co.soramitsu.core_db.model.WalletMigrationJournalLocal
import jp.co.soramitsu.feature_account_impl.domain.keys.FakeStoredKeyCrypto
import jp.co.soramitsu.feature_account_impl.domain.keys.NexusChildAccounts
import jp.co.soramitsu.feature_account_impl.domain.keys.realSr25519Keypair
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsDatasource
import jp.co.soramitsu.feature_account_api.domain.interfaces.SigningKeyRead
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_account_api.domain.model.OnboardingState
import jp.co.soramitsu.feature_account_api.domain.model.WalletMutationSnapshot
import jp.co.soramitsu.feature_account_impl.data.repository.CredentialsRepositoryImpl
import jp.co.soramitsu.sora.substrate.substrate.deriveSeed32
import jp.co.soramitsu.xcrypto.seed.MnemonicCreator
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import jp.co.soramitsu.xsubstrate.encrypt.seed.substrate.SubstrateSeedFactory
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class MigrationManagerSafetyTest {

    private var roomTransactionsMocked = false

    private val testMigrationSr25519Crypto = mockk<MigrationSr25519Crypto>()

    @Before
    fun prepareRecoveryGate() {
        WalletRecoveryCapabilityGate.enterNormal()
        every { testMigrationSr25519Crypto.generateKeypair(any()) } answers {
            testSr25519Keypair(firstArg())
        }
        every {
            testMigrationSr25519Crypto.signAndVerify(any(), any(), any())
        } answers {
            val keypair = firstArg<Sr25519Keypair>()
            val challenge = secondArg<ByteArray>()
            val expectedPublicKey = thirdArg<ByteArray>()
            // Like the real library: the signature verifies only under the public key that
            // belongs to the private key that signed; the nonce plays no part. Every proof signs
            // a fresh random challenge behind the fixed prefix.
            FakeStoredKeyCrypto().signAndVerify(keypair, challenge, expectedPublicKey) &&
                challenge.size == SIGNING_CHALLENGE_PREFIX.length + 32 &&
                challenge.copyOfRange(0, SIGNING_CHALLENGE_PREFIX.length)
                    .contentEquals(SIGNING_CHALLENGE_PREFIX.encodeToByteArray())
        }
    }

    @After
    fun resetRecoveryGate() {
        if (roomTransactionsMocked) {
            unmockkStatic("androidx.room.RoomDatabaseKt")
            roomTransactionsMocked = false
        }
        WalletRecoveryCapabilityGate.enterNormal()
    }

    @Test
    fun `disk full on the first database read returns a retryable storage outcome without a journal`() = runTest {
        val storage = successfulMigrationStorage(emptyList())
        val userRepository = mockk<UserRepository>()
        stubWalletMutationLock(userRepository, null, OnboardingState.INITIAL)
        coEvery { storage.accountDao.getAccounts() } throws android.database.sqlite.SQLiteFullException("disk full")
        val manager = MigrationManager(userRepository, mockk(), Sora2AddressCodec(), storage.database, testMigrationSr25519Crypto)

        assertEquals(MigrationOutcome.Transient("STORAGE_FULL"), manager.startWithOutcome())
        assertEquals(MigrationOutcome.Transient("STORAGE_FULL"), manager.lastOutcome)
        assertEquals(MigrationProgress.Finished, manager.progress.value)
        assertTrue(storage.journals.isEmpty())
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `a busy Keystore before the locked snapshot returns a retryable outcome`() = runTest {
        val userRepository = mockk<UserRepository>()
        coEvery { userRepository.withWalletMigrationLocked<MigrationOutcome>(any()) } throws
            KeyMaterialUnavailableException("busy", transient = true)
        val manager = MigrationManager(userRepository, mockk(), Sora2AddressCodec(), mockk(), testMigrationSr25519Crypto)

        assertEquals(MigrationOutcome.Transient("KEYSTORE_UNAVAILABLE"), manager.startWithOutcome())
        assertEquals(MigrationProgress.Finished, manager.progress.value)
    }

    @Test
    fun `successful first migration activates every legacy account with exact selection`() =
        runTest {
            val primaryPublicKey = ByteArray(32) { index -> (index + 1).toByte() }
            val secondaryPublicKey = ByteArray(32) { index -> (index + 33).toByte() }
            val primaryId = primaryPublicKey.toAddress(SORA2_PREFIX)
            val secondaryId = secondaryPublicKey.toAddress(SORA2_PREFIX)
            val accounts = listOf(
                SoraAccountLocal(primaryId, "Primary"),
                SoraAccountLocal(secondaryId, "Secondary"),
            )
            val selected = SoraAccount(secondaryId, "Secondary")
            val expectedHash = integrityHash(accounts, selected.substrateAddress)
            val storage = successfulMigrationStorage(accounts)
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            val sora2AddressCodec = Sora2AddressCodec()

            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = selected,
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns true
            coEvery { credentials.retrieveKeyPairOrNull(any()) } returns null
            coEvery { credentials.retrieveMnemonic(any()) } returns ""
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = sora2AddressCodec,
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())
            assertEquals(setOf(primaryId, secondaryId), storage.wallets.keys)
            assertEquals(
                mapOf(primaryId to "Primary", secondaryId to "Secondary"),
                storage.wallets.mapValues { it.value.displayName },
            )
            assertTrue(storage.wallets.values.all { it.migrationState == "VERIFIED" })
            assertEquals(
                setOf(primaryId, secondaryId),
                storage.networkAccounts.keys,
            )
            assertTrue(
                storage.networkAccounts.values.all { accountsForWallet ->
                    accountsForWallet.single().networkId == "sora2"
                }
            )
            assertEquals(listOf(0, accounts.size), storage.journals.map { it.verifiedAccountCount })
            assertTrue(storage.journals.all { it.state == "VERIFYING" })
            assertTrue(storage.journals.all { it.selectedWalletId == secondaryId })
            assertTrue(storage.journals.all { it.integrityHash == expectedHash })
            coVerify(exactly = 1) {
                storage.walletDao.activateMigrationJournal(
                    migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                    legacyAccountCount = accounts.size,
                    verifiedAccountCount = accounts.size,
                    selectedWalletId = secondaryId,
                    integrityHash = expectedHash,
                    startedAt = storage.journals.first().startedAt,
                    completedAt = any(),
                )
            }
            coVerify(exactly = 0) { userRepository.setCurSoraAccount(any()) }
            coVerify(exactly = 0) { storage.accountDao.deleteAccountsForJournal(any()) }
        }

    @Test
    fun `twelve and twenty four word mnemonics preserve Sora2 identity`() = runTest {
        val sora2AddressCodec = Sora2AddressCodec()
        val datasource = mockk<CredentialsDatasource>()
        val credentials = CredentialsRepositoryImpl(
            datasource,
            mockk<CryptoAssistant>(),
            sora2AddressCodec,
            mockk<JsonAccountsEncoder>(),
        )
        val twelveSeed = credentials.convertPassphraseToSeed(TWELVE_WORD_MNEMONIC)
        val twentyFourSeed = credentials.convertPassphraseToSeed(
            TWENTY_FOUR_WORD_MNEMONIC
        )
        assertEquals(PINNED_TWELVE_WORD_SORA2_SEED, twelveSeed)
        assertEquals(PINNED_TWENTY_FOUR_WORD_SORA2_SEED, twentyFourSeed)
        val twelveVector = soraVector(twelveSeed)
        val twentyFourVector = soraVector(twentyFourSeed)
        assertEquals(PINNED_TWELVE_WORD_SORA2_PUBLIC_KEY, twelveVector.publicKey)
        assertEquals(PINNED_TWELVE_WORD_SORA2_ADDRESS, twelveVector.address)
        assertEquals(
            PINNED_TWENTY_FOUR_WORD_SORA2_PUBLIC_KEY,
            twentyFourVector.publicKey,
        )
        assertEquals(PINNED_TWENTY_FOUR_WORD_SORA2_ADDRESS, twentyFourVector.address)
        val accounts = listOf(
            SoraAccountLocal(twelveVector.address, "Twelve words"),
            SoraAccountLocal(twentyFourVector.address, "Twenty four words"),
        )
        val storage = successfulMigrationStorage(accounts)
        val userRepository = mockk<UserRepository>()

        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(twentyFourVector.address, "Twenty four words"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { datasource.isExplicitWatchOnly(any()) } returns false
        // The 12-word wallet deliberately has no address-suffixed record. Its key, mnemonic, and
        // seed lookup must use the legacy empty suffix, while the 24-word wallet stays suffixed.
        coEvery { datasource.readSigningKey(twelveVector.address) } answers {
            SigningKeyRead(sr25519KeyPair(twelveVector.seed), fromLegacy = true)
        }
        coEvery { datasource.readSigningKey(twentyFourVector.address) } answers {
            SigningKeyRead(sr25519KeyPair(twentyFourVector.seed), fromLegacy = false)
        }
        coEvery { datasource.retrieveKeys("") } answers {
            sr25519KeyPair(twelveVector.seed)
        }
        coEvery { datasource.retrieveMnemonic(twelveVector.address) } returns ""
        coEvery { datasource.retrieveMnemonic(twentyFourVector.address) } returns
            TWENTY_FOUR_WORD_MNEMONIC
        coEvery { datasource.retrieveMnemonic("") } returns TWELVE_WORD_MNEMONIC
        // Production mnemonic creation persisted the key pair and phrase, but not a seed.
        // Both the legacy empty-suffix wallet and the newer suffixed wallet must therefore
        // re-derive the pinned seed without normalizing or writing credential storage.
        coEvery { datasource.retrieveSeed(twelveVector.address) } returns ""
        coEvery { datasource.retrieveSeed(twentyFourVector.address) } returns ""
        coEvery { datasource.retrieveSeed("") } returns ""

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = sora2AddressCodec,
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals(
            setOf(twelveVector.address, twentyFourVector.address),
            storage.wallets.keys,
        )
        assertTrue(storage.wallets.values.all { it.secretSource == "MNEMONIC" })
        assertMnemonicNetworkAccounts(
            vector = twelveVector,
            mnemonic = TWELVE_WORD_MNEMONIC,
            actual = storage.networkAccounts.getValue(twelveVector.address),
        )
        assertMnemonicNetworkAccounts(
            vector = twentyFourVector,
            mnemonic = TWENTY_FOUR_WORD_MNEMONIC,
            actual = storage.networkAccounts.getValue(twentyFourVector.address),
        )
        coVerify(atLeast = 1) { datasource.retrieveKeys("") }
        coVerify(exactly = 1) { datasource.retrieveMnemonic("") }
        coVerify(exactly = 1) { datasource.retrieveSeed("") }
        coVerify(exactly = 0) { datasource.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { datasource.saveSeed(any(), any()) }
        coVerify(exactly = 0) { datasource.saveKeys(any(), any()) }
    }

    @Test
    fun `retained fifteen word mnemonic remains verified Sora2 only without rewrite`() =
        runTest {
            val sora2AddressCodec = Sora2AddressCodec()
            val datasource = mockk<CredentialsDatasource>()
            val credentials = CredentialsRepositoryImpl(
                datasource,
                mockk<CryptoAssistant>(),
                sora2AddressCodec,
                mockk<JsonAccountsEncoder>(),
            )
            val parsed = MnemonicCreator.fromWords(LEGACY_FIFTEEN_WORD_MNEMONIC)
            val seedBytes = SubstrateSeedFactory.deriveSeed32(parsed.words, null).seed
            val seed = try {
                seedBytes.toHex()
            } finally {
                seedBytes.fill(0)
            }
            val vector = soraVector(seed)
            val account = SoraAccountLocal(vector.address, "Legacy fifteen")
            val storage = successfulMigrationStorage(listOf(account))
            val userRepository = mockk<UserRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(account.substrateAddress, account.accountName),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { datasource.isExplicitWatchOnly(any()) } returns false
            coEvery { datasource.readSigningKey(vector.address) } answers {
                SigningKeyRead(sr25519KeyPair(vector.seed), fromLegacy = false)
            }
            coEvery { datasource.retrieveKeys("") } returns null
            coEvery { datasource.retrieveMnemonic(vector.address) } returns
                LEGACY_FIFTEEN_WORD_MNEMONIC
            coEvery { datasource.retrieveSeed(vector.address) } returns ""

            // SORA2 imports every BIP39 length again (3.8.x behaviour); Nexus stays 12/24 only.
            assertTrue(credentials.isMnemonicValid(LEGACY_FIFTEEN_WORD_MNEMONIC))
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = sora2AddressCodec,
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())
            assertEquals(
                "MNEMONIC_UNSUPPORTED",
                storage.wallets.getValue(vector.address).secretSource,
            )
            assertEquals(
                listOf("sora2"),
                storage.networkAccounts.getValue(vector.address).map { it.networkId },
            )
            coVerify(exactly = 0) { datasource.saveMnemonic(any(), any()) }
            coVerify(exactly = 0) { datasource.saveSeed(any(), any()) }
            coVerify(exactly = 0) { datasource.saveKeys(any(), any()) }
        }

    @Test
    fun `retained eighteen and twenty one word mnemonics preserve Sora2 only`() =
        runTest {
          listOf(
            List(17) { "abandon" }.plus("agent").joinToString(" "),
            List(20) { "abandon" }.plus("admit").joinToString(" "),
          ).forEach { phrase ->
            val sora2AddressCodec = Sora2AddressCodec()
            val datasource = mockk<CredentialsDatasource>()
            val credentials = CredentialsRepositoryImpl(
                datasource,
                mockk<CryptoAssistant>(),
                sora2AddressCodec,
                mockk<JsonAccountsEncoder>(),
            )
            val parsed = MnemonicCreator.fromWords(phrase)
            val seedBytes = SubstrateSeedFactory.deriveSeed32(parsed.words, null).seed
            val seed = try {
                seedBytes.toHex()
            } finally {
                seedBytes.fill(0)
            }
            val vector = soraVector(seed)
            val account = SoraAccountLocal(vector.address, "Legacy fifteen")
            val storage = successfulMigrationStorage(listOf(account))
            val userRepository = mockk<UserRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(account.substrateAddress, account.accountName),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { datasource.isExplicitWatchOnly(any()) } returns false
            coEvery { datasource.readSigningKey(vector.address) } answers {
                SigningKeyRead(sr25519KeyPair(vector.seed), fromLegacy = false)
            }
            coEvery { datasource.retrieveKeys("") } returns null
            coEvery { datasource.retrieveMnemonic(vector.address) } returns
                phrase
            coEvery { datasource.retrieveSeed(vector.address) } returns ""

            assertTrue(credentials.isMnemonicValid(phrase))
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = sora2AddressCodec,
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())
            assertEquals(
                "MNEMONIC_UNSUPPORTED",
                storage.wallets.getValue(vector.address).secretSource,
            )
            assertEquals(
                listOf("sora2"),
                storage.networkAccounts.getValue(vector.address).map { it.networkId },
            )
            coVerify(exactly = 0) { datasource.saveMnemonic(any(), any()) }
            coVerify(exactly = 0) { datasource.saveSeed(any(), any()) }
            coVerify(exactly = 0) { datasource.saveKeys(any(), any()) }
          }
        }

    @Test
    fun `raw seed and watch only migration never synthesize mnemonic`() = runTest {
        val rawVector = soraVector(RAW_SEED)
        val watchPublicKey = ByteArray(32) { index -> (index + 71).toByte() }
        val watchId = watchPublicKey.toAddress(SORA2_PREFIX)
        val accounts = listOf(
            SoraAccountLocal(rawVector.address, "Raw seed"),
            SoraAccountLocal(watchId, "Watch only"),
        )
        val storage = successfulMigrationStorage(accounts)
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()

        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(rawVector.address, "Raw seed"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery {
            credentials.isExplicitWatchOnly(match {
                it.substrateAddress == rawVector.address
            })
        } returns false
        coEvery {
            credentials.isExplicitWatchOnly(match { it.substrateAddress == watchId })
        } returns true
        coEvery {
            credentials.retrieveKeyPair(match {
                it.substrateAddress == rawVector.address
            })
        } returns sr25519KeyPair(rawVector.seed)
        coEvery {
            credentials.retrieveMnemonic(match {
                it.substrateAddress == rawVector.address
            })
        } returns ""
        coEvery {
            credentials.retrieveStoredSeed(match {
                it.substrateAddress == rawVector.address
            })
        } returns rawVector.seed
        coEvery { credentials.isRawSeedValid(rawVector.seed) } returns true
        coEvery {
            credentials.retrieveKeyPairOrNull(match { it.substrateAddress == watchId })
        } returns null
        coEvery {
            credentials.retrieveMnemonic(match { it.substrateAddress == watchId })
        } returns ""
        coEvery {
            credentials.retrieveStoredSeed(match { it.substrateAddress == watchId })
        } returns ""
        every { runtime.soraPublicKeyOrNull(watchId) } returns watchPublicKey
        every { runtime.soraPublicKeyOrNull(rawVector.address) } returns rawVector.publicKey.fromHex()
        every { runtime.toSoraAddressOrNull(any()) } answers {
            firstArg<ByteArray>().toAddress(SORA2_PREFIX)
        }

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("RAW_SEED", storage.wallets.getValue(rawVector.address).secretSource)
        assertEquals("WATCH_ONLY", storage.wallets.getValue(watchId).secretSource)
        assertEquals(
            listOf("sora2"),
            storage.networkAccounts.getValue(rawVector.address).map { it.networkId },
        )
        assertEquals(
            listOf("sora2"),
            storage.networkAccounts.getValue(watchId).map { it.networkId },
        )
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
    }

    @Test
    fun `keypair only legacy secret is verified without synthesizing recovery material`() =
        runTest {
            val vector = soraVector(RAW_SEED)
            val account = SoraAccountLocal(vector.address, "Legacy secret")
            val storage = successfulMigrationStorage(listOf(account))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            val codec = Sora2AddressCodec()

            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, account.accountName),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers {
                sr25519KeyPair(vector.seed)
            }
            coEvery { credentials.retrieveMnemonic(any()) } returns ""
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""

            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = codec,
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())
            assertEquals(
                "LEGACY_SECRET",
                storage.wallets.getValue(vector.address).secretSource,
            )
            assertEquals(
                listOf("sora2"),
                storage.networkAccounts.getValue(vector.address).map { it.networkId },
            )
            coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
            coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
        }

    @Test
    fun `a key pair recorded without a backup keeps signing when a matching seed appears`() =
        runTest {
            assertBackupLabelFollowsStoredMaterialAndNeverBlocksSigning(
                recordedSecretSource = "LEGACY_SECRET",
                retainedSeed = RAW_SEED,
                expectedSecretSource = "RAW_SEED",
            )
        }

    @Test
    fun `a raw seed wallet keeps signing when its seed is no longer stored`() =
        runTest {
            assertBackupLabelFollowsStoredMaterialAndNeverBlocksSigning(
                recordedSecretSource = "RAW_SEED",
                retainedSeed = "",
                expectedSecretSource = "LEGACY_SECRET",
            )
        }

    @Test
    fun `a raw seed wallet keeps signing when another wallet's seed is stored next to its key`() =
        runTest {
            assertBackupLabelFollowsStoredMaterialAndNeverBlocksSigning(
                recordedSecretSource = "RAW_SEED",
                retainedSeed = "11".repeat(32),
                expectedSecretSource = "LEGACY_SECRET",
            )
        }

    @Test
    fun `missing and corrupt secrets make only that wallet read-only`() = runTest {
        assertSecretFailureIsolated(SecretFailureMode.MISSING_SOURCE)
        WalletRecoveryCapabilityGate.enterNormal()
        assertSecretFailureIsolated(SecretFailureMode.DECRYPTION_FAILURE)
    }

    @Test
    fun `interrupted journal is never retried without explicit authorization`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val legacy = SoraAccountLocal(WALLET_ID, "Primary")

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { userRepository.resumePendingWalletDeletion() } returns Unit
        coEvery { userRepository.getRegistrationState() } returns
            OnboardingState.REGISTRATION_FINISHED
        coEvery { accountDao.getAccounts() } returns listOf(legacy)
        coEvery { userRepository.getCurSoraAccount() } returns
            SoraAccount(WALLET_ID, "Primary")
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFYING",
            legacyAccountCount = 1,
            verifiedAccountCount = 0,
            selectedWalletId = WALLET_ID,
            integrityHash = integrityHash(WALLET_ID, "Primary"),
            failureCode = null,
            startedAt = 1,
            completedAt = null,
        )
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertFalse(manager.start())
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        coVerify(exactly = 0) { walletDao.upsertNetworkAccounts(any()) }
        coVerify(exactly = 0) { walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `unreadable keystore is never journaled and leaves the wallet untouched`() = runTest {
        val legacy = SoraAccountLocal(WALLET_ID, "Primary")
        val storage = successfulMigrationStorage(listOf(legacy))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery { credentials.retrieveKeyPair(any()) } throws
            KeyMaterialUnavailableException("keystore alias missing", transient = false)

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertFalse(manager.start())
        assertEquals(
            MigrationOutcome.KeysUnavailable("KEYSTORE_KEY_UNAVAILABLE"),
            manager.lastOutcome,
        )
        // Secrets are read before anything is written: no journal, no identity, no failure.
        assertTrue(storage.journals.isEmpty())
        assertTrue(storage.wallets.isEmpty())
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        coVerify(exactly = 0) { storage.accountDao.deleteAccountsForJournal(any()) }
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
        assertEquals(
            WalletRecoveryCapabilityGate.Mode.RECOVERY_INSPECTED,
            WalletRecoveryCapabilityGate.mode(),
        )
    }

    @Test
    fun `transient keystore failure is not journaled and the next run verifies`() = runTest {
        val vector = soraVector(RAW_SEED)
        val legacy = SoraAccountLocal(vector.address, "Primary")
        val storage = successfulMigrationStorage(listOf(legacy))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        var keystoreBusy = true
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery { credentials.retrieveKeyPair(any()) } answers {
            if (keystoreBusy) {
                throw KeyMaterialUnavailableException("keystore busy", transient = true)
            }
            sr25519KeyPair(vector.seed)
        }
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns vector.seed
        coEvery { credentials.isRawSeedValid(vector.seed) } returns true
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertFalse(manager.start())
        assertEquals(MigrationOutcome.Transient("KEYSTORE_UNAVAILABLE"), manager.lastOutcome)
        assertTrue(storage.journals.isEmpty())
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }

        // The Keystore recovers: the same process verifies without a restart.
        keystoreBusy = false
        WalletRecoveryCapabilityGate.enterNormal()
        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(vector.address).migrationState)
        assertEquals("RAW_SEED", storage.wallets.getValue(vector.address).secretSource)
    }

    @Test
    fun `full disk while staging is transient and never recorded as recovery`() = runTest {
        val vector = soraVector(RAW_SEED)
        val legacy = SoraAccountLocal(vector.address, "Primary")
        val storage = successfulMigrationStorage(listOf(legacy))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, vector)
        coEvery { storage.walletDao.upsertWallet(any()) } throws
            android.database.sqlite.SQLiteFullException("database or disk is full")
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertFalse(manager.start())
        assertEquals(MigrationOutcome.Transient("STORAGE_FULL"), manager.lastOutcome)
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        // Only the VERIFYING start marker exists; the next start retries automatically.
        assertEquals(listOf("VERIFYING"), storage.journals.map { it.state })
    }

    @Test
    fun `every secret is read before the verification journal is written`() = runTest {
        val vector = soraVector(RAW_SEED)
        val legacy = SoraAccountLocal(vector.address, "Primary")
        val storage = successfulMigrationStorage(listOf(legacy))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, vector)
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerifyOrder {
            credentials.retrieveKeyPair(any())
            credentials.retrieveStoredSeed(any())
            storage.walletDao.upsertMigrationJournal(any())
        }
    }

    @Test
    fun `missing onboarding preference cannot hide an existing legacy account`() = runTest {
        val vector = soraVector(RAW_SEED)
        val legacy = SoraAccountLocal(vector.address, "Primary")
        val storage = successfulMigrationStorage(listOf(legacy))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.INITIAL,
        )
        stubRawSeedWallet(credentials, vector)
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(vector.address).migrationState)
    }

    @Test
    fun `malformed verified receipt enters recovery without inspecting secrets or restarting migration`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val legacy = SoraAccountLocal(WALLET_ID, "Primary")
        val capturedFailure = slot<WalletMigrationJournalLocal>()
        val malformedStartedAt = System.currentTimeMillis() + 60_000L

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { accountDao.getAccounts() } returns listOf(legacy)
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = WALLET_ID,
            integrityHash = integrityHash(WALLET_ID, "Primary"),
            failureCode = null,
            startedAt = malformedStartedAt,
            completedAt = null,
        )
        coEvery { walletDao.recordMigrationFailure(capture(capturedFailure)) } returns true
        coEvery { walletDao.markWalletsRecoveryRequired(listOf(WALLET_ID)) } returns 1

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        // Start from a usable state (the recovery state is process-wide).
        WalletUpgradeBackup.noteMigrationVerified()
        assertFalse(manager.start())
        assertEquals("RECOVERY_REQUIRED", capturedFailure.captured.state)
        assertEquals("VERIFIED_RECEIPT_INVALID", capturedFailure.captured.failureCode)
        assertTrue(capturedFailure.captured.completedAt!! >= malformedStartedAt)
        coVerify(exactly = 0) { walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { credentials.isExplicitWatchOnly(any()) }
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        try {
            // The recovery screen in this process offers what the next start would offer, so
            // the restore it shows is accepted (requestSetUpAgain reads these same options).
            val options = requireNotNull(WalletUpgradeBackup.recoveryOptions())
            assertEquals("VERIFIED_RECEIPT_INVALID", options.code)
            assertEquals(SetUpAgainScope.DATABASE_ONLY, options.setUpAgainScope)
            assertTrue(options.canSetUpAgain && options.canRestoreFromPhrase && options.canReadOnly)
            assertEquals(
                WalletRecoveryCapabilityGate.Mode.RECOVERY_INSPECTED,
                WalletRecoveryCapabilityGate.mode(),
            )
        } finally {
            WalletUpgradeBackup.noteMigrationVerified()
        }
        assertEquals(null, WalletUpgradeBackup.recoveryOptions())
    }

    @Test
    fun `verified journal re-derives a tampered network child from the verified phrase`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val journal = verifiedJournal(listOf(legacy), vector.address)
            val storage = successfulMigrationStorage(listOf(legacy), journal = journal)
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            coEvery { credentials.retrieveMnemonic(any()) } returns MNEMONIC
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            every { credentials.convertRetainedSoraPassphraseToSeed(MNEMONIC) } returns vector.seed
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )
            // First run verifies and stores the exact model.
            storage.journal = null
            assertTrue(manager.start())
            val expected = storage.networkAccounts.getValue(vector.address)
            // Tamper with a derived (non-secret) row while the receipt stays VERIFIED.
            storage.journal = journal
            storage.networkAccounts[vector.address] = expected.map {
                if (it.networkId == "sora2") it else it.copy(address = "tampered-child")
            }

            assertTrue(manager.start())
            assertEquals(
                expected.sortedBy(NetworkAccountLocal::networkId),
                storage.networkAccounts.getValue(vector.address)
                    .sortedBy(NetworkAccountLocal::networkId),
            )
            coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        }

    @Test
    fun `backup material that cannot be read never makes a signing account read-only`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val storage = successfulMigrationStorage(listOf(legacy))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            // The phrase does not decrypt; reading the seed fails in a way no rule foresees.
            coEvery { credentials.retrieveMnemonic(any()) } throws
                WalletDecryptionException("WALLET_DECRYPTION_FAILED")
            coEvery { credentials.retrieveStoredSeed(any()) } throws
                IllegalArgumentException("unexpected stored value")
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())

            val identity = storage.wallets.getValue(vector.address)
            assertEquals("VERIFIED", identity.migrationState)
            assertEquals("LEGACY_SECRET", identity.secretSource)
            val report = manager.lastSecretsReports.getValue(vector.address)
            assertTrue(report.canSign)
            assertEquals("UNREADABLE", report.phrase)
            assertEquals("UNREADABLE", report.seed)
            assertEquals(1, storage.journal?.verifiedAccountCount)
        }

    // Audit item 4, update rule of 2026-11-09: the signing proof opens the wallet. Backup
    // material and Nexus accounts are optional work that a busy Keystore or disk may skip for one
    // run; what an earlier complete check recorded stays, and the next start judges again.
    private class OptionalWorkFixture(
        val manager: MigrationManager,
        val storage: SuccessfulMigrationStorage,
        val credentials: CredentialsRepository,
        val address: String,
    )

    /** One phrase account after a first complete check: MNEMONIC label, SORA2 and Nexus rows. */
    private suspend fun verifiedPhraseAccount(): OptionalWorkFixture {
        val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
        val storage = successfulMigrationStorage(listOf(SoraAccountLocal(vector.address, "Primary")))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
        coEvery { credentials.retrieveMnemonic(any()) } returns MNEMONIC
        coEvery { credentials.retrieveStoredSeed(any()) } returns ""
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )
        assertTrue(manager.start())
        assertEquals("MNEMONIC", storage.wallets.getValue(vector.address).secretSource)
        assertEquals("VERIFIED", storage.journal?.state)
        assertTrue(storage.networkAccounts.getValue(vector.address).size > 1)
        return OptionalWorkFixture(manager, storage, credentials, vector.address)
    }

    @Test
    fun `a busy Keystore while reading backup material keeps the earlier label and the run completes`() =
        runTest {
            val fixture = verifiedPhraseAccount()
            val identityBefore = fixture.storage.wallets.getValue(fixture.address)
            val networkAccountsBefore = fixture.storage.networkAccounts.getValue(fixture.address).toSet()
            val journalBefore = fixture.storage.journal
            coEvery { fixture.credentials.retrieveMnemonic(any()) } throws
                KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true)

            // The stored key was read and signs: the wallet opens. Nothing is judged from a
            // phrase that was not read, and nothing recorded changes.
            assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())

            assertEquals(identityBefore, fixture.storage.wallets.getValue(fixture.address))
            assertEquals(networkAccountsBefore, fixture.storage.networkAccounts.getValue(fixture.address).toSet())
            assertEquals(journalBefore, fixture.storage.journal)
            val report = fixture.manager.lastSecretsReports.getValue(fixture.address)
            assertTrue(report.canSign)
            assertEquals("NOT_JUDGED", report.phrase)
            assertEquals("NOT_JUDGED", report.seed)
            assertEquals(setOf("BACKUP_MATERIAL_NOT_READ"), report.diagnostics)
            coVerify(exactly = 0) { fixture.storage.walletDao.recordMigrationFailure(any()) }
        }

    @Test
    fun `backup material skipped by one run is judged again by the next`() = runTest {
        val fixture = verifiedPhraseAccount()
        coEvery { fixture.credentials.retrieveStoredSeed(any()) } throws
            java.io.UncheckedIOException(java.io.IOException("busy disk"))
        assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())
        assertEquals("NOT_JUDGED", fixture.manager.lastSecretsReports.getValue(fixture.address).phrase)

        coEvery { fixture.credentials.retrieveStoredSeed(any()) } returns ""
        assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())

        val report = fixture.manager.lastSecretsReports.getValue(fixture.address)
        assertEquals("MATCHES", report.phrase)
        assertFalse("BACKUP_MATERIAL_NOT_READ" in report.diagnostics)
        assertEquals("MNEMONIC", fixture.storage.wallets.getValue(fixture.address).secretSource)
    }

    @Test
    fun `a busy Keystore or disk while preparing Nexus accounts never ends the run`() = runTest {
        val fixture = verifiedPhraseAccount()
        val networkAccountsBefore = fixture.storage.networkAccounts.getValue(fixture.address).toSet()
        mockkObject(NexusChildAccounts)
        try {
            for (
                busy in listOf(
                    KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true),
                    android.database.sqlite.SQLiteDatabaseLockedException("database is locked"),
                )
            ) {
                every { NexusChildAccounts.prepare(any(), any(), any(), any(), any()) } throws busy

                assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())

                val report = fixture.manager.lastSecretsReports.getValue(fixture.address)
                assertTrue(report.canSign)
                assertEquals("MATCHES", report.phrase)
                assertTrue("NEXUS_ACCOUNTS_NOT_PREPARED" in report.diagnostics)
                // The recorded Nexus rows are left exactly as they are.
                assertEquals(networkAccountsBefore, fixture.storage.networkAccounts.getValue(fixture.address).toSet())
                assertEquals("MNEMONIC", fixture.storage.wallets.getValue(fixture.address).secretSource)
            }
        } finally {
            unmockkObject(NexusChildAccounts)
        }
    }

    @Test
    fun `the signing key is never optional - a busy Keystore there still ends the run without a verdict`() =
        runTest {
            val fixture = verifiedPhraseAccount()
            val identityBefore = fixture.storage.wallets.getValue(fixture.address)
            coEvery { fixture.credentials.retrieveKeyPair(any()) } throws
                KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true)

            assertTrue(fixture.manager.startWithOutcome() is MigrationOutcome.Transient)

            assertEquals(identityBefore, fixture.storage.wallets.getValue(fixture.address))
            coVerify(exactly = 0) { fixture.storage.walletDao.recordMigrationFailure(any()) }
        }

    @Test
    fun `an account whose earlier check found no usable key has no backup label to keep`() = runTest {
        val fixture = verifiedPhraseAccount()
        // As an earlier run left an account whose key could not sign then.
        fixture.storage.wallets[fixture.address] = fixture.storage.wallets.getValue(fixture.address)
            .copy(secretSource = "SECRET_UNAVAILABLE", migrationState = "UNAVAILABLE")
        coEvery { fixture.credentials.retrieveMnemonic(any()) } throws
            KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true)

        // Its key is proven now, so it is verified; no label is made up for its backup.
        assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())

        val identity = fixture.storage.wallets.getValue(fixture.address)
        assertEquals("VERIFIED", identity.migrationState)
        assertEquals("BACKUP_NOT_CHECKED", identity.secretSource)
    }

    @Test
    // Codex review 2: the first check of an account (no identity recorded yet) with a busy
    // Keystore while reading the phrase. The proven signing key verifies the wallet; the backup
    // is recorded as not checked yet, never with a made-up label, and the next start judges it.
    fun `a busy Keystore on the first check verifies the proven key and records the backup as not checked`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val storage = successfulMigrationStorage(listOf(legacy))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            coEvery { credentials.retrieveMnemonic(any()) } throws
                KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true)
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )
            assertTrue(storage.wallets.isEmpty())

            assertEquals(MigrationOutcome.Verified, manager.startWithOutcome())

            val identity = storage.wallets.getValue(vector.address)
            assertEquals("VERIFIED", identity.migrationState)
            assertEquals("BACKUP_NOT_CHECKED", identity.secretSource)
            // Only the SORA2 account: the Nexus accounts wait for a judged phrase.
            assertEquals(listOf("sora2"), storage.networkAccounts.getValue(vector.address).map { it.networkId })
            assertEquals("VERIFIED", storage.journal?.state)
            assertEquals(1, storage.journal?.verifiedAccountCount)
            val report = manager.lastSecretsReports.getValue(vector.address)
            assertTrue(report.canSign)
            assertEquals("NOT_JUDGED", report.phrase)
            assertEquals(setOf("BACKUP_MATERIAL_NOT_READ"), report.diagnostics)
            coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }

            // The next start reads the phrase: the backup is judged and the Nexus accounts come.
            coEvery { credentials.retrieveMnemonic(any()) } returns MNEMONIC
            assertEquals(MigrationOutcome.Verified, manager.startWithOutcome())
            assertEquals("MNEMONIC", storage.wallets.getValue(vector.address).secretSource)
            assertTrue(storage.networkAccounts.getValue(vector.address).size > 1)
        }

    @Test
    fun `a failure while preparing Nexus accounts never makes the SORA2 account read-only`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val storage = successfulMigrationStorage(listOf(legacy))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            coEvery { credentials.retrieveMnemonic(any()) } returns MNEMONIC
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )
            mockkObject(NexusChildAccounts)
            try {
                every { NexusChildAccounts.prepare(any(), any(), any(), any(), any()) } throws
                    IllegalStateException("unexpected derivation failure")

                assertTrue(manager.start())
            } finally {
                unmockkObject(NexusChildAccounts)
            }

            // The stored key signs: the account is verified with its phrase as the backup.
            val identity = storage.wallets.getValue(vector.address)
            assertEquals("VERIFIED", identity.migrationState)
            assertEquals("MNEMONIC", identity.secretSource)
            assertEquals(
                listOf("sora2"),
                storage.networkAccounts.getValue(vector.address).map(NetworkAccountLocal::networkId),
            )
            val report = manager.lastSecretsReports.getValue(vector.address)
            assertTrue(report.canSign)
            assertTrue("NEXUS_ACCOUNTS_NOT_PREPARED" in report.diagnostics)
        }

    /** An update opens the same wallet: Taira's old address becomes the current one of the same key. */
    @Test
    fun `an account recorded with the old Taira address opens with the current one whatever could be read`() = runTest {
        val fixture = verifiedPhraseAccount()
        val current = fixture.storage.networkAccounts.getValue(fixture.address).toSet()
        val recorded = current.map { row ->
            if (row.networkId != "taira") return@map row
            // The layout before 2026-12-11, which Minamoto still has: the address holds the key.
            val old = IrohaAddressCodec.encode(row.publicKey.hexToByteArray(), 753).removePrefix("sora")
            row.copy(address = "test$old")
        }
        assertFalse(recorded.toSet() == current)
        val busy = KeyMaterialUnavailableException("KEYSTORE_BUSY", transient = true)
        val journal = fixture.storage.journal
        for (phraseIsReadable in listOf(true, false)) {
            fixture.storage.networkAccounts[fixture.address] = recorded
            if (!phraseIsReadable) coEvery { fixture.credentials.retrieveMnemonic(any()) } throws busy
            assertEquals(MigrationOutcome.Verified, fixture.manager.startWithOutcome())
            assertEquals(current, fixture.storage.networkAccounts.getValue(fixture.address).toSet())
            assertEquals(journal, fixture.storage.journal)
            assertTrue(fixture.manager.lastSecretsReports.getValue(fixture.address).canSign)
        }
        coVerify(exactly = 0) { fixture.storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `a Nexus account first derived from a comma text keeps its identity on later runs`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val storage = successfulMigrationStorage(listOf(legacy))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            // 2.3.2 stored the phrase as typed: a comma and a space after every word.
            val stored = MNEMONIC.replace(" ", ", ")
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            coEvery { credentials.retrieveMnemonic(any()) } returns stored
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            // An earlier build already derived the Nexus accounts from that text, commas included.
            val earlier = NexusNetworks.admitted.map { network ->
                val derived = IrohaKeyDerivation.derive(
                    mnemonic = stored,
                    profile = network.derivationProfile,
                    phraseText = IrohaKeyDerivation.PhraseText.AS_FIRST_DERIVED,
                )
                try {
                    NetworkAccountLocal(
                        walletId = vector.address,
                        networkId = network.id.wireId,
                        publicKey = derived.publicKey.toHex(),
                        address = derived.address,
                        derivationPath = network.derivationPath,
                        derivationVersion = 1,
                        enabled = network.enabledByDefault,
                    )
                } finally {
                    derived.destroy()
                }
            }
            storage.networkAccounts[vector.address] = earlier
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())

            val recorded = storage.networkAccounts.getValue(vector.address)
                .filter { it.networkId != "sora2" }
                .sortedBy(NetworkAccountLocal::networkId)
            // Address, public key, path and version are exactly the ones first derived.
            assertEquals(earlier.sortedBy(NetworkAccountLocal::networkId), recorded)
            // They are not the identities of the same words separated by spaces.
            NexusNetworks.admitted.forEach { network ->
                val canonical = IrohaKeyDerivation.derive(MNEMONIC, network)
                try {
                    assertFalse(recorded.any { it.address == canonical.address })
                } finally {
                    canonical.destroy()
                }
            }
            assertEquals("MNEMONIC", storage.wallets.getValue(vector.address).secretSource)
        }

    @Test
    fun `a new Nexus account of a phrase stored with commas is derived from its words`() =
        runTest {
            val vector = soraVector(PINNED_TWELVE_WORD_SORA2_SEED)
            val legacy = SoraAccountLocal(vector.address, "Primary")
            val storage = successfulMigrationStorage(listOf(legacy))
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns false
            coEvery { credentials.retrieveKeyPair(any()) } answers { sr25519KeyPair(vector.seed) }
            coEvery { credentials.retrieveMnemonic(any()) } returns MNEMONIC.replace(" ", ",")
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())

            // The same identities as the same words separated by single spaces.
            assertMnemonicNetworkAccounts(
                vector,
                MNEMONIC,
                storage.networkAccounts.getValue(vector.address),
            )
        }

    @Test
    fun `changing selected wallet refreshes the verified checkpoint after full verification`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val primaryId = "cnPrimaryWallet"
        val secondaryId = "cnSecondaryWallet"
        val primaryKey = ByteArray(32) { index -> (index + 1).toByte() }
        val secondaryKey = ByteArray(32) { index -> (index + 33).toByte() }
        val accounts = listOf(
            SoraAccountLocal(primaryId, "Primary"),
            SoraAccountLocal(secondaryId, "Secondary"),
        )
        val receiptHash = integrityHash(accounts, primaryId)
        val currentHash = integrityHash(accounts, secondaryId)

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { accountDao.getAccounts() } returns accounts
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(secondaryId, "Secondary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } returns true
        coEvery { credentials.retrieveKeyPairOrNull(any()) } returns null
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns ""
        every { runtime.soraPublicKeyOrNull(primaryId) } returns primaryKey
        every { runtime.soraPublicKeyOrNull(secondaryId) } returns secondaryKey
        every { runtime.toSoraAddressOrNull(primaryKey) } returns primaryId
        every { runtime.toSoraAddressOrNull(secondaryKey) } returns secondaryId
        every { runtime.soraPublicKeyOrNull(primaryId) } returns primaryKey
        every { runtime.soraPublicKeyOrNull(secondaryId) } returns secondaryKey
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 2,
            verifiedAccountCount = 2,
            selectedWalletId = primaryId,
            integrityHash = receiptHash,
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { walletDao.getWallets() } returns listOf(
            WalletIdentityLocal(
                walletId = primaryId,
                displayName = "Primary",
                secretSource = "WATCH_ONLY",
                migrationState = "VERIFIED",
                derivationVersion = 1,
            ),
            WalletIdentityLocal(
                walletId = secondaryId,
                displayName = "Secondary",
                secretSource = "WATCH_ONLY",
                migrationState = "VERIFIED",
                derivationVersion = 1,
            ),
        )
        coEvery { walletDao.getNetworkAccounts(primaryId) } returns listOf(
            NetworkAccountLocal(
                walletId = primaryId,
                networkId = "sora2",
                publicKey = primaryKey.toHex(),
                address = primaryId,
                derivationPath = "",
                derivationVersion = 1,
                enabled = true,
            )
        )
        coEvery { walletDao.getNetworkAccounts(secondaryId) } returns listOf(
            NetworkAccountLocal(
                walletId = secondaryId,
                networkId = "sora2",
                publicKey = secondaryKey.toHex(),
                address = secondaryId,
                derivationPath = "",
                derivationVersion = 1,
                enabled = true,
            )
        )
        stubRoomUnitTransaction(database)
        coEvery {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = any(),
                receiptAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                receiptStartedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentVerifiedAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                refreshedAt = any(),
            )
        } returns 1

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = 1) {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                receiptAccountCount = 2,
                receiptVerifiedAccountCount = 2,
                receiptSelectedWalletId = primaryId,
                receiptIntegrityHash = receiptHash,
                receiptStartedAt = 1,
                receiptCompletedAt = 2,
                currentAccountCount = 2,
                currentVerifiedAccountCount = 2,
                currentSelectedWalletId = secondaryId,
                currentIntegrityHash = currentHash,
                refreshedAt = any(),
            )
        }
        coVerify(exactly = 0) { walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { walletDao.recordMigrationFailure(any()) }
        coVerify(exactly = 0) { walletDao.upsertNetworkAccounts(any()) }
    }

    @Test
    fun `renamed wallet refreshes verified checkpoint without entering recovery`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val account = SoraAccountLocal(WALLET_ID, "Renamed wallet")
        val publicKey = ByteArray(32) { index -> (index + 1).toByte() }
        val receiptHash = integrityHash(WALLET_ID, "Primary")
        val currentHash = integrityHash(listOf(account), WALLET_ID)

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { accountDao.getAccounts() } returns listOf(account)
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, account.accountName),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubWatchOnlyVerification(
            credentials = credentials,
            runtime = runtime,
            publicKeys = mapOf(WALLET_ID to publicKey),
        )
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = WALLET_ID,
            integrityHash = receiptHash,
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { walletDao.getWallets() } returns listOf(watchOnlyIdentity(account))
        coEvery { walletDao.getNetworkAccounts(WALLET_ID) } returns listOf(
            watchOnlyNetworkAccount(account, publicKey)
        )
        stubRoomUnitTransaction(database)
        coEvery {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = any(),
                receiptAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                receiptStartedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentVerifiedAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                refreshedAt = any(),
            )
        } returns 1

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = 1) {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                receiptAccountCount = 1,
                receiptVerifiedAccountCount = 1,
                receiptSelectedWalletId = WALLET_ID,
                receiptIntegrityHash = receiptHash,
                receiptStartedAt = 1,
                receiptCompletedAt = 2,
                currentAccountCount = 1,
                currentVerifiedAccountCount = 1,
                currentSelectedWalletId = WALLET_ID,
                currentIntegrityHash = currentHash,
                refreshedAt = any(),
            )
        }
        coVerify(exactly = 0) { walletDao.recordMigrationFailure(any()) }
        coVerify(exactly = 0) { walletDao.upsertWallet(any()) }
        coVerify(exactly = 0) { walletDao.upsertNetworkAccounts(any()) }
    }

    @Test
    fun `added wallet refreshes verified checkpoint only after every wallet is verified`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val primaryId = "cnPrimaryWallet"
        val addedId = "cnAddedWallet"
        val primary = SoraAccountLocal(primaryId, "Primary")
        val added = SoraAccountLocal(addedId, "Added")
        val accounts = listOf(primary, added)
        val primaryKey = ByteArray(32) { index -> (index + 1).toByte() }
        val addedKey = ByteArray(32) { index -> (index + 33).toByte() }
        val receiptHash = integrityHash(listOf(primary), primaryId)
        val currentHash = integrityHash(accounts, primaryId)

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { accountDao.getAccounts() } returns accounts
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(primaryId, primary.accountName),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubWatchOnlyVerification(
            credentials = credentials,
            runtime = runtime,
            publicKeys = mapOf(primaryId to primaryKey, addedId to addedKey),
        )
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = primaryId,
            integrityHash = receiptHash,
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { walletDao.getWallets() } returns accounts.map {
            watchOnlyIdentity(it)
        }
        coEvery { walletDao.getNetworkAccounts(primaryId) } returns listOf(
            watchOnlyNetworkAccount(primary, primaryKey)
        )
        coEvery { walletDao.getNetworkAccounts(addedId) } returns listOf(
            watchOnlyNetworkAccount(added, addedKey)
        )
        stubRoomUnitTransaction(database)
        coEvery {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = any(),
                receiptAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                receiptStartedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentVerifiedAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                refreshedAt = any(),
            )
        } returns 1

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = accounts.size) { credentials.isExplicitWatchOnly(any()) }
        coVerify(exactly = 1) {
            walletDao.refreshVerifiedMigrationJournal(
                migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                receiptAccountCount = 1,
                receiptVerifiedAccountCount = 1,
                receiptSelectedWalletId = primaryId,
                receiptIntegrityHash = receiptHash,
                receiptStartedAt = 1,
                receiptCompletedAt = 2,
                currentAccountCount = 2,
                currentVerifiedAccountCount = 2,
                currentSelectedWalletId = primaryId,
                currentIntegrityHash = currentHash,
                refreshedAt = any(),
            )
        }
        coVerify(exactly = 0) { walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `lifecycle drift repairs a tampered derived row before the checkpoint refresh`() =
        runTest {
            val publicKey = ByteArray(32) { index -> (index + 1).toByte() }
            val walletId = publicKey.toAddress(SORA2_PREFIX)
            val account = SoraAccountLocal(walletId, "Renamed wallet")
            val removedAccount = SoraAccountLocal("cnRemovedWallet", "Removed")
            val receipt = verifiedJournal(
                listOf(SoraAccountLocal(walletId, "Primary"), removedAccount),
                walletId,
            )
            val storage = successfulMigrationStorage(listOf(account), journal = receipt)
            storage.wallets[walletId] = watchOnlyIdentity(account)
            storage.networkAccounts[walletId] = listOf(
                watchOnlyNetworkAccount(account, publicKey, address = "tampered-sora2-address")
            )
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(walletId, account.accountName),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            coEvery { credentials.isExplicitWatchOnly(any()) } returns true
            coEvery { credentials.retrieveKeyPairOrNull(any()) } returns null
            coEvery { credentials.retrieveMnemonic(any()) } returns ""
            coEvery { credentials.retrieveStoredSeed(any()) } returns ""
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertTrue(manager.start())
            assertEquals(
                listOf(watchOnlyNetworkAccount(account, publicKey)),
                storage.networkAccounts.getValue(walletId),
            )
            coVerify(exactly = 1) {
                storage.walletDao.refreshVerifiedMigrationJournal(
                    migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                    receiptAccountCount = 2,
                    receiptVerifiedAccountCount = 2,
                    receiptSelectedWalletId = walletId,
                    receiptIntegrityHash = receipt.integrityHash,
                    receiptStartedAt = receipt.startedAt,
                    receiptCompletedAt = requireNotNull(receipt.completedAt),
                    currentAccountCount = 1,
                    currentVerifiedAccountCount = 1,
                    currentSelectedWalletId = walletId,
                    currentIntegrityHash = integrityHash(listOf(account), walletId),
                    refreshedAt = any(),
                )
            }
            coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
            assertEquals(WalletRecoveryCapabilityGate.Mode.NORMAL, WalletRecoveryCapabilityGate.mode())
        }

    @Test
    fun `keystore failure during re-verification is never journaled`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val primaryId = "cnPrimaryWallet"
        val secondaryId = "cnSecondaryWallet"
        val accounts = listOf(
            SoraAccountLocal(primaryId, "Primary"),
            SoraAccountLocal(secondaryId, "Secondary"),
        )
        val storage = successfulMigrationStorage(
            accounts,
            journal = verifiedJournal(accounts, primaryId),
        )
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(secondaryId, "Secondary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } throws
            KeyMaterialUnavailableException("credential boundary unavailable", transient = true)

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertFalse(manager.start())
        assertEquals(MigrationOutcome.Transient("KEYSTORE_UNAVAILABLE"), manager.lastOutcome)
        coVerify(exactly = 0) {
            storage.walletDao.markActivatedMigrationRecoveryRequired(
                migrationId = any(),
                legacyAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                startedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                failureCode = any(),
                completedAt = any(),
            )
        }
        coVerify(exactly = 0) { storage.walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `raw seed wallet remains Sora2 only and never synthesizes a phrase`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val legacy = SoraAccountLocal(WALLET_ID, "Primary")
        val seed = RAW_SEED.fromHex()
        val keyPair = testSr25519Keypair(seed)
        seed.fill(0)
        val publicKey = keyPair.publicKey.toHex()

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { userRepository.resumePendingWalletDeletion() } returns Unit
        coEvery { userRepository.getRegistrationState() } returns
            OnboardingState.REGISTRATION_FINISHED
        coEvery { accountDao.getAccounts() } returns listOf(legacy)
        coEvery { userRepository.getCurSoraAccount() } returns SoraAccount(WALLET_ID, "Primary")
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { userRepository.getSoraAccount(WALLET_ID) } returns
            SoraAccount(WALLET_ID, "Primary")
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery { credentials.retrieveKeyPair(any()) } returns keyPair
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns RAW_SEED
        coEvery { credentials.isRawSeedValid(RAW_SEED) } returns true
        every { runtime.toSoraAddressOrNull(keyPair.publicKey) } returns WALLET_ID
        every { runtime.soraPublicKeyOrNull(WALLET_ID) } returns keyPair.publicKey
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = WALLET_ID,
            integrityHash = integrityHash(WALLET_ID, "Primary"),
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { walletDao.getWallets() } returns listOf(
            WalletIdentityLocal(
                walletId = WALLET_ID,
                displayName = "Primary",
                secretSource = "RAW_SEED",
                migrationState = "VERIFIED",
                derivationVersion = 1,
            )
        )
        coEvery { walletDao.getNetworkAccounts(WALLET_ID) } returns listOf(
            NetworkAccountLocal(
                walletId = WALLET_ID,
                networkId = "sora2",
                publicKey = publicKey,
                address = WALLET_ID,
                derivationPath = "",
                derivationVersion = 1,
                enabled = true,
            )
        )

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { walletDao.upsertNetworkAccounts(any()) }
    }

    @Test
    fun `explicit watch only wallet stays Sora2 only without inventing a secret`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()
        val legacy = SoraAccountLocal(WALLET_ID, "Watch")
        val publicKey = ByteArray(32) { index -> (index + 1).toByte() }

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { userRepository.resumePendingWalletDeletion() } returns Unit
        coEvery { userRepository.getRegistrationState() } returns
            OnboardingState.REGISTRATION_FINISHED
        coEvery { accountDao.getAccounts() } returns listOf(legacy)
        coEvery { userRepository.getCurSoraAccount() } returns SoraAccount(WALLET_ID, "Watch")
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Watch"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { userRepository.getSoraAccount(WALLET_ID) } returns
            SoraAccount(WALLET_ID, "Watch")
        coEvery { credentials.isExplicitWatchOnly(any()) } returns true
        coEvery { credentials.retrieveKeyPairOrNull(any()) } returns null
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns ""
        every { runtime.soraPublicKeyOrNull(WALLET_ID) } returns publicKey
        every { runtime.toSoraAddressOrNull(publicKey) } returns WALLET_ID
        coEvery {
            walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = WALLET_ID,
            integrityHash = integrityHash(WALLET_ID, "Watch"),
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { walletDao.getWallets() } returns listOf(
            WalletIdentityLocal(
                walletId = WALLET_ID,
                displayName = "Watch",
                secretSource = "WATCH_ONLY",
                migrationState = "VERIFIED",
                derivationVersion = 1,
            )
        )
        coEvery { walletDao.getNetworkAccounts(WALLET_ID) } returns listOf(
            NetworkAccountLocal(
                walletId = WALLET_ID,
                networkId = "sora2",
                publicKey = publicKey.toHex(),
                address = WALLET_ID,
                derivationPath = "",
                derivationVersion = 1,
                enabled = true,
            )
        )

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = 0) { credentials.retrieveKeyPair(any()) }
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { walletDao.upsertNetworkAccounts(any()) }
    }

    @Test
    fun `cancellation before any write propagates and writes nothing`() = runTest {
        val storage = successfulMigrationStorage(listOf(SoraAccountLocal(WALLET_ID, "Primary")))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(WALLET_ID, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } throws
            CancellationException("screen stopped while reading keys")
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        val error = runCatching { manager.start() }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertTrue(storage.journals.isEmpty())
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `post journal cancellation closes the live process mutation gate`() = runTest {
        val vector = soraVector(RAW_SEED)
        val storage = successfulMigrationStorage(listOf(SoraAccountLocal(vector.address, "Primary")))
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, vector)
        coEvery { storage.walletDao.upsertWallet(any()) } throws
            CancellationException("screen stopped after journal")
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        val error = runCatching { manager.start() }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertEquals(listOf("VERIFYING"), storage.journals.map { it.state })
        assertEquals(
            WalletRecoveryCapabilityGate.Mode.RECOVERY_INSPECTED,
            WalletRecoveryCapabilityGate.mode(),
        )
        assertEquals(
            "WALLET_RECOVERY_READ_ONLY",
            runCatching {
                WalletRecoveryCapabilityGate.requireUserMutationAllowed()
            }.exceptionOrNull()?.message,
        )
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `failure journal write exception still closes the live process mutation gate`() =
        runTest {
            val vector = soraVector(RAW_SEED)
            val storage = successfulMigrationStorage(
                listOf(SoraAccountLocal(vector.address, "Primary"))
            )
            val userRepository = mockk<UserRepository>()
            val credentials = mockk<CredentialsRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = SoraAccount(vector.address, "Primary"),
                onboardingState = OnboardingState.REGISTRATION_FINISHED,
            )
            stubRawSeedWallet(credentials, vector)
            coEvery {
                storage.walletDao.activateMigrationJournal(
                    any(), any(), any(), any(), any(), any(), any(),
                )
            } returns 0
            coEvery { storage.walletDao.recordMigrationFailure(any()) } throws
                IllegalStateException("simulated failure journal write")
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertFalse(manager.start())
            assertEquals(
                MigrationOutcome.Recovery("MIGRATION_JOURNAL_ACTIVATION_MISMATCH"),
                manager.lastOutcome,
            )
            assertEquals(
                WalletRecoveryCapabilityGate.Mode.RECOVERY_INSPECTED,
                WalletRecoveryCapabilityGate.mode(),
            )
            assertEquals(
                "WALLET_RECOVERY_READ_ONLY",
                runCatching {
                    WalletRecoveryCapabilityGate.requireUserMutationAllowed()
                }.exceptionOrNull()?.message,
            )
        }

    @Test
    fun `one undecryptable account is isolated and the others verify`() = runTest {
        val good = soraVector(RAW_SEED)
        val brokenPublicKey = ByteArray(32) { index -> (index + 90).toByte() }
        val brokenId = brokenPublicKey.toAddress(SORA2_PREFIX)
        val accounts = listOf(
            SoraAccountLocal(good.address, "Good"),
            SoraAccountLocal(brokenId, "Broken"),
        )
        val storage = successfulMigrationStorage(accounts)
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(brokenId, "Broken"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, good)
        coEvery {
            credentials.retrieveKeyPair(match { it.substrateAddress == brokenId })
        } throws WalletDecryptionException("ciphertext does not decrypt")
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(good.address).migrationState)
        assertEquals("UNAVAILABLE", storage.wallets.getValue(brokenId).migrationState)
        assertEquals("SECRET_UNAVAILABLE", storage.wallets.getValue(brokenId).secretSource)
        assertEquals(
            listOf("sora2"),
            storage.networkAccounts.getValue(brokenId).map { it.networkId },
        )
        assertEquals(brokenPublicKey.toHex(), storage.networkAccounts.getValue(brokenId).single().publicKey)
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        assertEquals(WalletRecoveryCapabilityGate.Mode.NORMAL, WalletRecoveryCapabilityGate.mode())
    }

    @Test
    fun `unavailable wallet becomes verified again when its keys verify`() = runTest {
        val vector = soraVector(RAW_SEED)
        val account = SoraAccountLocal(vector.address, "Primary")
        val storage = successfulMigrationStorage(
            listOf(account),
            journal = verifiedJournal(listOf(account), vector.address),
        )
        storage.wallets[vector.address] = WalletIdentityLocal(
            walletId = vector.address,
            displayName = "Primary",
            secretSource = "SECRET_UNAVAILABLE",
            migrationState = "UNAVAILABLE",
            derivationVersion = 1,
        )
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, vector)
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(vector.address).migrationState)
        assertEquals("RAW_SEED", storage.wallets.getValue(vector.address).secretSource)
    }

    @Test
    fun `blank account rows are ignored and never verified or deleted`() = runTest {
        val vector = soraVector(RAW_SEED)
        val accounts = listOf(
            SoraAccountLocal("", "Blank"),
            SoraAccountLocal(vector.address, "Primary"),
        )
        val storage = successfulMigrationStorage(accounts)
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, "Primary"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, vector)
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals(setOf(vector.address), storage.wallets.keys)
        coVerify(exactly = 0) { storage.accountDao.deleteAccountsForJournal(any()) }
    }

    @Test
    fun `no account rows clears a stale journal and needs no recovery`() = runTest {
        val storage = successfulMigrationStorage(
            emptyList(),
            journal = WalletMigrationJournalLocal(
                migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                state = "RECOVERY_REQUIRED",
                legacyAccountCount = 0,
                verifiedAccountCount = 0,
                selectedWalletId = "",
                integrityHash = "",
                failureCode = "REGISTERED_WITHOUT_ACCOUNTS",
                startedAt = 1,
                completedAt = 2,
            ),
        )
        val userRepository = mockk<UserRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = null,
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        val credentials = mockk<CredentialsRepository>()
        coEvery { credentials.requireKeyMaterialReadable() } returns Unit
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        coVerify(exactly = 1) { credentials.requireKeyMaterialReadable() }
        coVerify(exactly = 1) { storage.walletDao.deleteMigrationJournal() }
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `failure code while startup is blocked never opens the database`() = runTest {
        // The automatic retry could not be authorized (for example a full disk), so the database
        // refuses every reader. The recovery screen still gets its code.
        val userRepository = mockk<UserRepository>()
        val database = mockk<AppDatabase>()
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = mockk(),
            sora2AddressCodec = Sora2AddressCodec(),
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )
        WalletUpgradeBackup.noteDatabaseCorruption(null)
        try {
            assertEquals("DATABASE_CORRUPT", manager.failureCode())
            coVerify(exactly = 0) { userRepository.walletDeletionFailureCode() }
        } finally {
            WalletUpgradeBackup.noteMigrationVerified()
        }
    }

    @Test
    fun `failure code that cannot be read returns the code known in memory`() = runTest {
        val userRepository = mockk<UserRepository>()
        coEvery { userRepository.walletDeletionFailureCode() } throws
            IllegalStateException("database unavailable")
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = mockk(),
            sora2AddressCodec = Sora2AddressCodec(),
            database = mockk(),
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )
        WalletUpgradeBackup.noteTransientVerificationFailure("STORAGE_IO")
        try {
            assertEquals("STORAGE_IO", manager.failureCode())
        } finally {
            WalletUpgradeBackup.noteMigrationVerified()
        }
    }

    @Test
    fun `no account rows with keys this phone cannot unlock offers recovery and writes nothing`() =
        runTest {
            val storage = successfulMigrationStorage(emptyList())
            val userRepository = mockk<UserRepository>()
            stubWalletMutationLock(
                userRepository = userRepository,
                selectedAccount = null,
                onboardingState = OnboardingState.INITIAL,
            )
            val credentials = mockk<CredentialsRepository>()
            // For example app files copied from another phone without their Keystore key.
            coEvery { credentials.requireKeyMaterialReadable() } throws
                KeyMaterialUnavailableException("alias missing", transient = false)
            val manager = MigrationManager(
                userRepository = userRepository,
                credentialsRepository = credentials,
                sora2AddressCodec = Sora2AddressCodec(),
                database = storage.database,
                migrationSr25519Crypto = testMigrationSr25519Crypto,
            )

            assertEquals(
                MigrationOutcome.KeysUnavailable("KEYSTORE_KEY_UNAVAILABLE"),
                manager.startWithOutcome(),
            )
            val options = requireNotNull(WalletUpgradeBackup.recoveryOptions())
            assertEquals(WalletRecoveryKind.KEYS_UNAVAILABLE, options.kind)
            // No account to show read-only; the forward path is setting the device up again
            // (keeping the old files) and restoring with the recovery phrase.
            assertFalse(options.canReadOnly)
            assertFalse(options.canShowPhraseAfterPin)
            assertTrue(options.canSetUpAgain && options.canRestoreFromPhrase && options.canRetry)
            coVerify(exactly = 0) { storage.walletDao.deleteMigrationJournal() }
            coVerify(exactly = 0) { storage.walletDao.upsertMigrationJournal(any()) }
            coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        }

    @Test
    fun `no account rows with a busy keystore is transient and writes nothing`() = runTest {
        val storage = successfulMigrationStorage(emptyList())
        val userRepository = mockk<UserRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = null,
            onboardingState = OnboardingState.INITIAL,
        )
        val credentials = mockk<CredentialsRepository>()
        coEvery { credentials.requireKeyMaterialReadable() } throws
            KeyMaterialUnavailableException("busy", transient = true)
        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertEquals(MigrationOutcome.Transient("KEYSTORE_UNAVAILABLE"), manager.startWithOutcome())
        assertEquals(WalletRecoveryKind.TRANSIENT, WalletUpgradeBackup.recoveryOptions()?.kind)
        assertEquals(true, WalletUpgradeBackup.recoveryOptions()?.retryAutomatically)
        coVerify(exactly = 0) { storage.walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
    }

    @Test
    fun `lifecycle cancellation never becomes recovery failure or a wallet mutation`() = runTest {
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        val runtime = mockk<Sora2AddressCodec>()
        val database = mockk<AppDatabase>()
        val accountDao = mockk<AccountDao>()
        val walletDao = mockk<WalletIdentityDao>()

        every { database.accountDao() } returns accountDao
        every { database.walletIdentityDao() } returns walletDao
        coEvery { userRepository.resumePendingWalletDeletion() } returns Unit
        coEvery { userRepository.getRegistrationState() } returns
            OnboardingState.REGISTRATION_FINISHED
        coEvery { accountDao.getAccounts() } returns
            listOf(SoraAccountLocal(WALLET_ID, "Primary"))
        coEvery {
            userRepository.withWalletMigrationLocked<MigrationOutcome>(any())
        } throws
            CancellationException("activity stopped")

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = runtime,
            database = database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        var cancellationObserved = false
        try {
            manager.start()
        } catch (_: CancellationException) {
            cancellationObserved = true
        }

        assertTrue(cancellationObserved)
        coVerify(exactly = 0) { walletDao.upsertMigrationJournal(any()) }
        coVerify(exactly = 0) { walletDao.recordMigrationFailure(any()) }
    }

    @Test fun `activated checkpoint failure closes the gate and records the original verified receipt`() = runTest {
        assertActivatedRefreshFailure("recorded")
    }
    @Test fun `activated checkpoint failure still closes the gate when journal compare and swap loses`() = runTest {
        assertActivatedRefreshFailure("cas-mismatch")
    }
    @Test fun `activated checkpoint failure still closes the gate when recovery rows cannot be marked`() = runTest {
        assertActivatedRefreshFailure("row-failure")
    }
    @Test fun `activated checkpoint cancellation propagates after closing the gate`() = runTest {
        assertActivatedRefreshFailure("cancel-refresh")
    }
    @Test fun `activated recovery journal cancellation propagates after closing the gate`() = runTest {
        assertActivatedRefreshFailure("cancel-journal")
    }
    @Test fun `activated checkpoint transient storage failure avoids durable recovery writes`() = runTest {
        assertActivatedRefreshFailure("transient")
    }

    private suspend fun assertActivatedRefreshFailure(mode: String) {
        val account = SoraAccountLocal(WALLET_ID, "Renamed wallet")
        val old = account.copy(accountName = "Original wallet")
        val receipt = verifiedJournal(listOf(old), WALLET_ID)
        val storage = successfulMigrationStorage(listOf(account), receipt)
        val credentials = mockk<CredentialsRepository>()
        val user = mockk<UserRepository>()
        val codec = mockk<Sora2AddressCodec>()
        val publicKey = ByteArray(32) { (it + 1).toByte() }
        stubWalletMutationLock(user, SoraAccount(WALLET_ID, account.accountName), OnboardingState.REGISTRATION_FINISHED)
        stubWatchOnlyVerification(credentials, codec, mapOf(WALLET_ID to publicKey))
        storage.wallets[WALLET_ID] = watchOnlyIdentity(account)
        storage.networkAccounts[WALLET_ID] = listOf(watchOnlyNetworkAccount(account, publicKey))
        val refreshError = when (mode) {
            "cancel-refresh" -> CancellationException("refresh cancelled")
            "transient" -> android.database.sqlite.SQLiteFullException("full")
            else -> IllegalStateException("CHECKPOINT_BROKEN")
        }
        coEvery { storage.walletDao.refreshVerifiedMigrationJournal(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws refreshError
        if (mode == "cas-mismatch") {
            coEvery { storage.walletDao.markActivatedMigrationRecoveryRequired(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns 0
        }
        if (mode == "cancel-journal") {
            coEvery { storage.walletDao.markActivatedMigrationRecoveryRequired(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws CancellationException("journal cancelled")
        }
        if (mode == "row-failure") {
            coEvery { storage.walletDao.markWalletsRecoveryRequired(any()) } throws IllegalStateException("row unavailable")
        }
        val manager = MigrationManager(user, credentials, codec, storage.database, testMigrationSr25519Crypto)
        try {
            val result = runCatching { manager.startWithOutcome() }
            if (mode.startsWith("cancel")) {
                assertTrue(result.exceptionOrNull() is CancellationException)
            } else if (mode == "transient") {
                assertEquals(MigrationOutcome.Transient("STORAGE_FULL"), result.getOrThrow())
            } else {
                assertEquals(MigrationOutcome.Recovery("CHECKPOINT_BROKEN"), result.getOrThrow())
                assertEquals("CHECKPOINT_BROKEN", manager.lastFailureCode())
            }
            assertEquals(MigrationProgress.Finished, manager.progress.value)
            if (mode != "transient") assertTrue(WalletRecoveryCapabilityGate.isUserMutationBlocked())
            coVerify(exactly = if (mode == "cancel-refresh" || mode == "transient") 0 else 1) {
                storage.walletDao.markActivatedMigrationRecoveryRequired(
                    migrationId = receipt.migrationId,
                    legacyAccountCount = 1,
                    receiptVerifiedAccountCount = 1,
                    receiptSelectedWalletId = WALLET_ID,
                    receiptIntegrityHash = receipt.integrityHash,
                    startedAt = 1,
                    receiptCompletedAt = 2,
                    currentAccountCount = 1,
                    currentSelectedWalletId = WALLET_ID,
                    currentIntegrityHash = integrityHash(listOf(account), WALLET_ID),
                    failureCode = "ACTIVATED_MODEL_MISMATCH",
                    completedAt = any(),
                )
            }
            coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
            assertEquals(receipt, storage.journal)
        } finally { WalletUpgradeBackup.noteMigrationVerified() }
    }

    private fun successfulMigrationStorage(
        accounts: List<SoraAccountLocal>,
        journal: WalletMigrationJournalLocal? = null,
    ): SuccessfulMigrationStorage {
        val storage = SuccessfulMigrationStorage(
            database = mockk(),
            accountDao = mockk(),
            walletDao = mockk(),
            journal = journal,
        )
        roomTransactionsMocked = true
        mockkStatic("androidx.room.RoomDatabaseKt")

        every { storage.database.accountDao() } returns storage.accountDao
        every { storage.database.walletIdentityDao() } returns storage.walletDao
        coEvery { storage.accountDao.getAccounts() } returns accounts
        coEvery {
            storage.walletDao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } coAnswers { storage.journal }
        coEvery { storage.walletDao.upsertWallet(any()) } coAnswers {
            val wallet = firstArg<WalletIdentityLocal>()
            storage.wallets[wallet.walletId] = wallet
        }
        coEvery { storage.walletDao.upsertNetworkAccounts(any()) } coAnswers {
            val networkAccounts = firstArg<List<NetworkAccountLocal>>()
            val walletId = networkAccounts.first().walletId
            val replaced = networkAccounts.map(NetworkAccountLocal::networkId).toSet()
            storage.networkAccounts[walletId] =
                storage.networkAccounts[walletId].orEmpty()
                    .filter { it.networkId !in replaced } + networkAccounts
        }
        coEvery { storage.walletDao.getWallets() } coAnswers {
            storage.wallets.values.toList()
        }
        coEvery { storage.walletDao.getNetworkAccounts(any()) } coAnswers {
            storage.networkAccounts[firstArg<String>()].orEmpty()
        }
        coEvery { storage.walletDao.upsertMigrationJournal(any()) } coAnswers {
            val written = firstArg<WalletMigrationJournalLocal>()
            storage.journals += written
            storage.journal = written
        }
        coEvery { storage.walletDao.deleteMigrationJournal() } coAnswers {
            storage.journal = null
        }
        coEvery { storage.walletDao.recordMigrationFailure(any()) } returns true
        coEvery { storage.walletDao.markWalletsRecoveryRequired(any()) } returns 1
        coEvery {
            storage.walletDao.activateMigrationJournal(
                migrationId = any(),
                legacyAccountCount = any(),
                verifiedAccountCount = any(),
                selectedWalletId = any(),
                integrityHash = any(),
                startedAt = any(),
                completedAt = any(),
            )
        } coAnswers {
            storage.journal = storage.journal?.copy(
                state = "VERIFIED",
                completedAt = arg(6),
            )
            1
        }
        coEvery {
            storage.walletDao.refreshVerifiedMigrationJournal(
                migrationId = any(),
                receiptAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                receiptStartedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentVerifiedAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                refreshedAt = any(),
            )
        } returns 1
        coEvery {
            storage.walletDao.markActivatedMigrationRecoveryRequired(
                migrationId = any(),
                legacyAccountCount = any(),
                receiptVerifiedAccountCount = any(),
                receiptSelectedWalletId = any(),
                receiptIntegrityHash = any(),
                startedAt = any(),
                receiptCompletedAt = any(),
                currentAccountCount = any(),
                currentSelectedWalletId = any(),
                currentIntegrityHash = any(),
                failureCode = any(),
                completedAt = any(),
            )
        } returns 1
        val transaction = slot<suspend () -> Unit>()
        coEvery { storage.database.withTransaction(capture(transaction)) } coAnswers {
            transaction.captured.invoke()
        }
        return storage
    }

    private fun stubRoomUnitTransaction(database: AppDatabase) {
        roomTransactionsMocked = true
        mockkStatic("androidx.room.RoomDatabaseKt")
        val transaction = slot<suspend () -> Unit>()
        coEvery { database.withTransaction(capture(transaction)) } coAnswers {
            transaction.captured.invoke()
        }
    }

    private fun stubWatchOnlyVerification(
        credentials: CredentialsRepository,
        runtime: Sora2AddressCodec,
        publicKeys: Map<String, ByteArray>,
    ) {
        coEvery { credentials.isExplicitWatchOnly(any()) } returns true
        coEvery { credentials.retrieveKeyPairOrNull(any()) } returns null
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns ""
        publicKeys.forEach { (walletId, publicKey) ->
            every { runtime.soraPublicKeyOrNull(walletId) } returns publicKey
            every { runtime.toSoraAddressOrNull(publicKey) } returns walletId
        }
    }

    /**
     * The stored signing key alone decides signing. The recorded label says which stored
     * material is a proven backup today; it never makes a working account read-only.
     */
    private suspend fun assertBackupLabelFollowsStoredMaterialAndNeverBlocksSigning(
        recordedSecretSource: String,
        retainedSeed: String,
        expectedSecretSource: String,
    ) {
        val vector = soraVector(RAW_SEED)
        val account = SoraAccountLocal(vector.address, "Retained wallet")
        val storage = successfulMigrationStorage(listOf(account))
        storage.wallets[vector.address] = WalletIdentityLocal(
            walletId = vector.address,
            displayName = account.accountName,
            secretSource = recordedSecretSource,
            migrationState = "VERIFIED",
            derivationVersion = 1,
        )
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(vector.address, account.accountName),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery { credentials.retrieveKeyPair(any()) } answers {
            sr25519KeyPair(vector.seed)
        }
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns retainedSeed
        coEvery { credentials.isRawSeedValid(any()) } returns true

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(vector.address).migrationState)
        assertEquals(expectedSecretSource, storage.wallets.getValue(vector.address).secretSource)
        assertTrue(manager.lastSecretsReports.getValue(vector.address).canSign)
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
    }

    private fun watchOnlyIdentity(account: SoraAccountLocal) = WalletIdentityLocal(
        walletId = account.substrateAddress,
        displayName = account.accountName,
        secretSource = "WATCH_ONLY",
        migrationState = "VERIFIED",
        derivationVersion = 1,
    )

    private fun watchOnlyNetworkAccount(
        account: SoraAccountLocal,
        publicKey: ByteArray,
        address: String = account.substrateAddress,
    ) = NetworkAccountLocal(
        walletId = account.substrateAddress,
        networkId = "sora2",
        publicKey = publicKey.toHex(),
        address = address,
        derivationPath = "",
        derivationVersion = 1,
        enabled = true,
    )

    private suspend fun assertSecretFailureIsolated(mode: SecretFailureMode) {
        val good = soraVector(RAW_SEED)
        val brokenPublicKey = ByteArray(32) { index -> (index + 120).toByte() }
        val brokenId = brokenPublicKey.toAddress(SORA2_PREFIX)
        val accounts = listOf(
            SoraAccountLocal(good.address, "Good"),
            SoraAccountLocal(brokenId, "Recovery wallet"),
        )
        val storage = successfulMigrationStorage(accounts)
        val userRepository = mockk<UserRepository>()
        val credentials = mockk<CredentialsRepository>()
        stubWalletMutationLock(
            userRepository = userRepository,
            selectedAccount = SoraAccount(good.address, "Good"),
            onboardingState = OnboardingState.REGISTRATION_FINISHED,
        )
        stubRawSeedWallet(credentials, good)
        when (mode) {
            SecretFailureMode.MISSING_SOURCE -> {
                coEvery {
                    credentials.retrieveKeyPair(match { it.substrateAddress == brokenId })
                } throws IllegalStateException("Keypair not found")
            }
            SecretFailureMode.DECRYPTION_FAILURE -> {
                coEvery {
                    credentials.retrieveKeyPair(match { it.substrateAddress == brokenId })
                } throws WalletDecryptionException("encrypted wallet cannot be decrypted")
            }
        }

        val manager = MigrationManager(
            userRepository = userRepository,
            credentialsRepository = credentials,
            sora2AddressCodec = Sora2AddressCodec(),
            database = storage.database,
            migrationSr25519Crypto = testMigrationSr25519Crypto,
        )

        assertTrue(manager.start())
        assertEquals("VERIFIED", storage.wallets.getValue(good.address).migrationState)
        assertEquals("UNAVAILABLE", storage.wallets.getValue(brokenId).migrationState)
        assertEquals(listOf("VERIFYING", "VERIFYING"), storage.journals.map { it.state })
        coVerify(exactly = 0) { storage.walletDao.recordMigrationFailure(any()) }
        coVerify(exactly = 0) { credentials.saveMnemonic(any(), any()) }
        coVerify(exactly = 0) { credentials.saveKeyPair(any(), any()) }
        assertEquals(WalletRecoveryCapabilityGate.Mode.NORMAL, WalletRecoveryCapabilityGate.mode())
    }

    private fun stubRawSeedWallet(credentials: CredentialsRepository, vector: SoraVector) {
        coEvery { credentials.isExplicitWatchOnly(any()) } returns false
        coEvery {
            credentials.retrieveKeyPair(match { it.substrateAddress == vector.address })
        } answers { sr25519KeyPair(vector.seed) }
        coEvery { credentials.retrieveMnemonic(any()) } returns ""
        coEvery { credentials.retrieveStoredSeed(any()) } returns vector.seed
        coEvery { credentials.isRawSeedValid(any()) } returns true
    }

    private fun verifiedJournal(
        accounts: List<SoraAccountLocal>,
        selectedWalletId: String,
    ) = WalletMigrationJournalLocal(
        migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
        state = "VERIFIED",
        legacyAccountCount = accounts.size,
        verifiedAccountCount = accounts.size,
        selectedWalletId = selectedWalletId,
        integrityHash = integrityHash(accounts, selectedWalletId),
        failureCode = null,
        startedAt = 1,
        completedAt = 2,
    )

    private fun assertMnemonicNetworkAccounts(
        vector: SoraVector,
        mnemonic: String,
        actual: List<NetworkAccountLocal>,
    ) {
        assertEquals(1 + NexusNetworks.admitted.size, actual.size)
        assertEquals(
            NetworkAccountLocal(
                walletId = vector.address,
                networkId = "sora2",
                publicKey = vector.publicKey,
                address = vector.address,
                derivationPath = "",
                derivationVersion = 1,
                enabled = true,
            ),
            actual.single { it.networkId == "sora2" },
        )
        NexusNetworks.admitted.forEach { network ->
            val derived = IrohaKeyDerivation.derive(mnemonic, network)
            try {
                assertEquals(
                    NetworkAccountLocal(
                        walletId = vector.address,
                        networkId = network.id.wireId,
                        publicKey = derived.publicKey.toHex(),
                        address = derived.address,
                        derivationPath = network.derivationPath,
                        derivationVersion = 1,
                        enabled = network.enabledByDefault,
                    ),
                    actual.single { it.networkId == network.id.wireId },
                )
            } finally {
                derived.destroy()
            }
        }
    }

    private fun soraVector(seed: String): SoraVector {
        val keyPair = sr25519KeyPair(seed)
        return try {
            SoraVector(
                seed = seed,
                publicKey = keyPair.publicKey.toHex(),
                address = keyPair.publicKey.toAddress(SORA2_PREFIX),
            )
        } finally {
            keyPair.privateKey.fill(0)
            keyPair.nonce.fill(0)
        }
    }

    private fun sr25519KeyPair(seed: String): Sr25519Keypair {
        val seedBytes = seed.fromHex()
        return try {
            testSr25519Keypair(seedBytes)
        } finally {
            seedBytes.fill(0)
        }
    }

    /** A real sr25519 key pair (the released derivation, see StoredSecretsTestDoubles). */
    private fun testSr25519Keypair(seed: ByteArray): Sr25519Keypair = realSr25519Keypair(seed)

    private fun stubWalletMutationLock(
        userRepository: UserRepository,
        selectedAccount: SoraAccount?,
        onboardingState: OnboardingState,
    ) {
        val snapshot = WalletMutationSnapshot(
            selectedAccount = selectedAccount,
            onboardingState = onboardingState,
        )
        coEvery {
            userRepository.withWalletMigrationLocked<MigrationOutcome>(any())
        } coAnswers {
            firstArg<suspend (WalletMutationSnapshot) -> MigrationOutcome>().invoke(snapshot)
        }
    }

    private fun integrityHash(address: String, name: String): String =
        integrityHash(listOf(SoraAccountLocal(address, name)), address)

    private fun integrityHash(
        accounts: List<SoraAccountLocal>,
        selectedAddress: String,
    ): String =
        MessageDigest.getInstance("SHA-256")
            .digest(
                buildString {
                    accounts.sortedBy(SoraAccountLocal::substrateAddress).forEach {
                        append(it.substrateAddress)
                        append('\u0000')
                        append(it.accountName)
                        append('\n')
                    }
                    append("selected\u0000")
                    append(selectedAddress)
                }.toByteArray()
            )
            .toHex()

    private fun ByteArray.toHex(): String = joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }

    private data class SuccessfulMigrationStorage(
        val database: AppDatabase,
        val accountDao: AccountDao,
        val walletDao: WalletIdentityDao,
        val wallets: MutableMap<String, WalletIdentityLocal> = linkedMapOf(),
        val networkAccounts: MutableMap<String, List<NetworkAccountLocal>> = linkedMapOf(),
        val journals: MutableList<WalletMigrationJournalLocal> = mutableListOf(),
        var journal: WalletMigrationJournalLocal? = null,
    )

    private data class SoraVector(
        val seed: String,
        val publicKey: String,
        val address: String,
    )

    private enum class SecretFailureMode {
        MISSING_SOURCE,
        DECRYPTION_FAILURE,
    }

    private companion object {
        const val SORA2_PREFIX: Short = 69
        const val WALLET_ID = "cnExistingWallet"
        const val RAW_SEED =
            "cf0010cf0010cf0010cf0010cf0010cfcf0010cf0010cf0010cf0010cf0010cf"
        const val MNEMONIC =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        const val TWELVE_WORD_MNEMONIC = MNEMONIC
        const val LEGACY_FIFTEEN_WORD_MNEMONIC =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon " +
                "abandon abandon abandon abandon address"
        const val TWENTY_FOUR_WORD_MNEMONIC =
            "abandon amount liar amount expire adjust cage candy arch gather drum bullet absurd " +
                "math era live bid rhythm alien crouch range attend journey unaware"
        const val PINNED_TWELVE_WORD_SORA2_SEED =
            "4ed8d4b17698ddeaa1f1559f152f87b5d472f725ca86d341bd0276f1b61197e2"
        const val PINNED_TWELVE_WORD_SORA2_PUBLIC_KEY =
            "66933bd1f37070ef87bd1198af3dacceb095237f803f3d32b173e6b425ed7972"
        const val PINNED_TWELVE_WORD_SORA2_ADDRESS =
            "cnTon6cV8Ze8ATHT1tZdHregCc3wBc8vfg7P5o2TtwdUoRf4m"
        const val PINNED_TWENTY_FOUR_WORD_SORA2_SEED =
            "8b5c2f0b1d0f27f223df9bf205e3f3cdbf2fb9c3e4da36e0351a7a6ca6d10785"
        const val PINNED_TWENTY_FOUR_WORD_SORA2_PUBLIC_KEY =
            "4a50a9606f3b0c47e0582f9a2dce9da3ec59819c6e15468f6f03f07e7fcfed23"
        const val PINNED_TWENTY_FOUR_WORD_SORA2_ADDRESS =
            "cnTAiyqa6dqfhfX5HhJfmPdd56sum2WXFvg1i1UgRReB336yz"
        const val SIGNING_CHALLENGE_PREFIX = "sora-wallet-stored-key-proof-v1:"
    }
}
