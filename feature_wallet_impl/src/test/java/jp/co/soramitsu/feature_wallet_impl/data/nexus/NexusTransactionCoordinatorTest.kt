package jp.co.soramitsu.feature_wallet_impl.data.nexus

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.WalletMutationCoordinator
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusAssetAliasBinding
import jp.co.soramitsu.common.nexus.NexusAssetDefinition
import jp.co.soramitsu.common.nexus.NexusAssetBalance
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.NexusQuantityContract
import jp.co.soramitsu.common.nexus.NexusSubmissionPayload
import jp.co.soramitsu.common.nexus.NexusSubmissionReceipt
import jp.co.soramitsu.common.nexus.NexusToriiClient
import jp.co.soramitsu.common.nexus.NexusToriiException
import jp.co.soramitsu.common.nexus.NexusTransactionStatus
import jp.co.soramitsu.common.nexus.NexusTransactionStatusValue
import jp.co.soramitsu.common.nexus.NexusTransferHistoryItem
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.nexus.TairaHttpStatusException
import jp.co.soramitsu.common.nexus.TairaSigningPolicy
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.PendingNetworkTransactionLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal
import jp.co.soramitsu.core_db.model.WalletMigrationIds
import jp.co.soramitsu.core_db.model.WalletMigrationJournalLocal
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureManager
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusTransactionCoordinatorTest {

    private val database = mockk<AppDatabase>()
    private val dao = mockk<WalletIdentityDao>()
    private val userRepository = mockk<UserRepository>()
    private val torii = mockk<NexusToriiClient>()
    private val signer = mockk<NexusTransactionSigner>()
    private val finalityReader = mockk<NexusFinalityReader>()
    private val featureManager = mockk<ProductionFeatureManager>()
    private val pendingRecoveryScheduler = mockk<NexusPendingRecoveryScheduler>(relaxed = true)
    private val submissionActivity = NexusSubmissionActivityRegistry()
    private val pendingReconciler = NexusPendingReconciler(
        database = database,
        userRepository = userRepository,
        torii = torii,
        finalityReader = finalityReader,
        submissionActivity = submissionActivity,
    )
    private val handOvers = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val coordinator = NexusTransactionCoordinator(
        database = database,
        userRepository = userRepository,
        torii = torii,
        signer = signer,
        finalityReader = finalityReader,
        featureManager = featureManager,
        pendingRecoveryScheduler = pendingRecoveryScheduler,
        pendingReconciler = pendingReconciler,
        submissionActivity = submissionActivity,
        work = Dispatchers.Unconfined,
        handOverScope = handOvers,
        // The status reads beside the submit call are NexusSendTest's subject.
        timing = NexusSendTiming(wallMillis = { 0L }, monotonicMillis = { 0L }),
    )

    @After
    fun tearDown() = handOvers.cancel()

    /** Sends [prepared] and answers with what the call to the network made of it. */
    private suspend fun submit(prepared: NexusPreparedSend): NexusSendResult =
        checkNotNull(coordinator.send(prepared).first { it.stage > NexusSendStage.SENDING }.result)

    @Test
    fun `production send is rejected before feature lookup or network access`() = runTest {
        val error = runCatching {
            coordinator.prepare(NexusSendRequest(WALLET_ID, WalletNetworkId.MINAMOTO, "unused", "1"))
        }.exceptionOrNull()
        assertEquals("NEXUS_NETWORK_NOT_LIVE", error?.message)
        coVerify(exactly = 0) { featureManager.getStateForNetwork(any()) }
        coVerify(exactly = 0) { torii.health(any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
    }

    @Test
    fun `restart recovery rotates bounded passes so failed exact hashes cannot starve later rows`() =
        runTest {
            val first = unresolvedTransaction("first", WalletNetworkId.TAIRA)
            val second = unresolvedTransaction("second", WalletNetworkId.TAIRA)
            every { database.walletIdentityDao() } returns dao
            coEvery { dao.getUnresolvedTransactions() } returns listOf(first, second)
            coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}second") } returns null

            val pass = coordinator.recoverAfterRestart(
                maxTransactions = 1,
                startOffset = 1,
            )

            assertEquals(1, pass.attempted)
            assertEquals(0, pass.terminal)
            assertEquals(0, pass.unresolved)
            assertEquals(1, pass.failures)
            assertEquals(1, pass.remainingUnattempted)
            assertTrue(pass.requiresRetry)
            coVerify(exactly = 0) { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}first") }
            coVerify(exactly = 1) { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}second") }
        }

    @Test
    fun `empty restart recovery pass terminates durable work`() = runTest {
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getUnresolvedTransactions() } returns emptyList()

        val pass = coordinator.recoverAfterRestart()

        assertEquals(0, pass.attempted)
        assertFalse(pass.requiresRetry)
    }

    @Test
    fun `unbound and retired Taira journals remain immutable without Torii calls`() = runTest {
        val retained = unresolvedTransaction("retained", WalletNetworkId.TAIRA).copy(
            networkId = WalletNetworkId.TAIRA.wireId,
        )
        val chainIds = listOf(
            null,
            "809574f5-fee7-5e69-bfcf-52451e42d50f",
        )
        every { database.walletIdentityDao() } returns dao

        chainIds.forEachIndexed { index, chainId ->
            val localId = "retained-$index"
            coEvery { dao.getPendingTransaction(localId) } returns retained.copy(
                localId = localId,
                chainId = chainId,
            )

            val error = runCatching { pendingReconciler.reconcile(localId) }.exceptionOrNull()

            assertEquals(
                "PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED",
                error?.message,
            )
        }
        coVerify(exactly = 0) { torii.transactionStatus(any(), any()) }
        coVerify(exactly = 0) {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `historical chain evidence blocks prepare before Torii quote or signing`() = runTest {
        every { database.walletIdentityDao() } returns dao
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns true
        every { finalityReader.isQualifiedFor(NexusNetworks.taira) } returns true
        coEvery { dao.countPendingTransactionsRequiringChainRecovery() } returns 1

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = verifiedNetworkAccount(WalletNetworkId.TAIRA).address,
                    amount = "1",
                )
            )
        }.exceptionOrNull()

        assertEquals(
            "PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED",
            error?.message,
        )
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { torii.getXorBalance(any(), any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `status tracking reaches finality without resubmitting`() = runTest {
        val hash = "ab".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        stubVerifiedWallet(account)
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns false
        coEvery {
            torii.transactionStatus(NexusNetworks.taira, hash)
        } returnsMany listOf(
            transactionStatus(hash, "pending"),
            transactionStatus(hash, "committed"),
        )
        coEvery {
            torii.getAssetBalanceByDefinition(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
            )
        } returns NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "9")
        coEvery {
            torii.committedXorTransfersForHash(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
                hash,
                COMMITTED_BLOCK,
            )
        } returns listOf(
            NexusTransferHistoryItem(
                transactionHash = hash,
                timestampMillis = 1,
                amount = "1",
                sender = account.address,
                receiver = account.address,
            )
        )
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } returns Unit

        val result = coordinator.reconcileUntilTerminal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            maxAttempts = 2,
            pollDelayMillis = 0,
        )

        assertEquals("FINALIZED", result.state)
        // Both history proofs ask for the block the status reported, never the whole history.
        coVerify(exactly = 1) {
            torii.hasAuthoritativeCommittedTransaction(
                NexusNetworks.taira, account.address, XOR_DEFINITION_ID, hash, COMMITTED_BLOCK,
            )
        }
        coVerify(exactly = 1) { torii.committedXorTransfersForHash(NexusNetworks.taira, account.address, XOR_DEFINITION_ID, hash, COMMITTED_BLOCK) }
        coVerify(exactly = 0) { torii.hasAuthoritativeCommittedTransaction(any(), any(), any(), any(), null) }
        coVerify(exactly = 0) { torii.committedXorTransfersForHash(any(), any(), any(), any(), null) }
        coVerify(exactly = 2) {
            torii.transactionStatus(NexusNetworks.taira, hash)
        }
        verify(exactly = 0) { signer.isQualifiedFor(any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `committed status remains pending until exact history reconciliation`() = runTest {
        val hash = "cd".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        stubVerifiedWallet(account)
        coEvery {
            torii.transactionStatus(NexusNetworks.taira, hash)
        } returns transactionStatus(hash, "committed")
        coEvery {
            torii.getAssetBalanceByDefinition(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
            )
        } returns NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "9")
        coEvery {
            torii.committedXorTransfersForHash(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
                hash,
                COMMITTED_BLOCK,
            )
        } returns emptyList()
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } returns Unit

        val result = coordinator.reconcileUntilTerminal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            maxAttempts = 1,
            pollDelayMillis = 0,
        )

        assertEquals("COMMITTED_PENDING_RECONCILIATION", result.state)
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `conflicting transfer under the signed hash cannot finalize a committed send`() = runTest {
        val hash = "cf".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        stubVerifiedWallet(account)
        coEvery {
            torii.transactionStatus(NexusNetworks.taira, hash)
        } returns transactionStatus(hash, "committed")
        coEvery {
            torii.getAssetBalanceByDefinition(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
            )
        } returns NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "9")
        val duplicate = NexusTransferHistoryItem(
            transactionHash = hash,
            timestampMillis = 1,
            amount = "1",
            sender = account.address,
            receiver = account.address,
        )
        coEvery {
            torii.committedXorTransfersForHash(
                NexusNetworks.taira,
                account.address,
                XOR_DEFINITION_ID,
                hash,
                COMMITTED_BLOCK,
            )
        } returns listOf(
            duplicate,
            duplicate.copy(timestampMillis = 2, amount = "2", receiver = "conflicting"),
        )
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } returns Unit

        val result = coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local")

        assertEquals("COMMITTED_PENDING_RECONCILIATION", result.state)
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `finality checkpoint from another chain cannot finalize a committed send`() = runTest {
        val hash = "d0".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        stubVerifiedWallet(account)
        coEvery {
            torii.transactionStatus(NexusNetworks.taira, hash)
        } returns transactionStatus(hash, "committed")
        coEvery {
            finalityReader.finalizedCheckpoint(NexusNetworks.taira)
        } returns NexusFinalityCheckpoint(
            networkId = WalletNetworkId.MINAMOTO,
            chainId = NexusNetworks.minamoto.chainId,
            finalizedBlockHeight = 10,
            finalizedBlockHash = "ab".repeat(32),
        )

        val error = runCatching { coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") }.exceptionOrNull()

        assertEquals("NEXUS_FINALITY_NETWORK_MISMATCH", error?.message)
        coVerify(exactly = 0) { torii.getAssetBalanceByDefinition(any(), any(), any()) }
        coVerify(exactly = 0) { torii.committedXorTransfersForHash(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `approved status remains nonterminal until committed or applied`() = runTest {
        val hash = "ce".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        coEvery {
            torii.transactionStatus(NexusNetworks.taira, hash)
        } returns transactionStatus(hash, "approved")
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } returns Unit

        val result = coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local")

        assertEquals("SUBMITTED", result.state)
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { finalityReader.finalizedCheckpoint(any()) }
        coVerify(exactly = 0) { torii.getXorBalance(any(), any()) }
        coVerify(exactly = 0) { torii.getAssetBalanceByDefinition(any(), any(), any()) }
        coVerify(exactly = 0) { torii.committedXorTransfersForHash(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `stale status cannot regress finality and recovery does not require wallet selection`() =
        runTest {
            val hash = "de".repeat(32)
            val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
            val network = NexusNetworks.taira
            var persisted = PendingNetworkTransactionLocal(
                localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA.wireId,
                chainId = NexusNetworks.taira.chainId,
                transactionHash = hash,
                assetId = XOR_DEFINITION_ID,
                amount = "1",
                recipient = account.address,
                state = "SUBMITTED",
                submissionIsAmbiguous = false,
                createdAt = 1,
                updatedAt = 1,
            )
            every { database.walletIdentityDao() } returns dao
            stubVerifiedWallet(account)
            coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } coAnswers { persisted }
            coEvery {
                dao.updatePendingTransaction(any(), any(), any(), any(), any())
            } coAnswers {
                persisted = persisted.copy(
                    transactionHash = secondArg(),
                    state = arg(2),
                    submissionIsAmbiguous = arg(3),
                    updatedAt = arg(4),
                )
            }
            coEvery {
                torii.getAssetBalanceByDefinition(
                    network,
                    account.address,
                    XOR_DEFINITION_ID,
                )
            } returns NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "9")
            coEvery {
                torii.committedXorTransfersForHash(
                    network,
                    account.address,
                    XOR_DEFINITION_ID,
                    hash,
                    COMMITTED_BLOCK,
                )
            } returns listOf(
                NexusTransferHistoryItem(
                    transactionHash = hash,
                    timestampMillis = 1,
                    amount = "1",
                    sender = account.address,
                    receiver = account.address,
                )
            )

            val staleStatusStarted = CompletableDeferred<Unit>()
            val releaseStaleStatus = CompletableDeferred<Unit>()
            var statusCalls = 0
            coEvery { torii.transactionStatus(network, hash) } coAnswers {
                if (statusCalls++ == 0) {
                    staleStatusStarted.complete(Unit)
                    releaseStaleStatus.await()
                    transactionStatus(hash, "pending")
                } else {
                    transactionStatus(hash, "committed")
                }
            }

            val staleReconciliation = async { coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") }
            staleStatusStarted.await()
            val finalized = coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local")
            releaseStaleStatus.complete(Unit)
            val staleResult = staleReconciliation.await()

            assertEquals("FINALIZED", finalized.state)
            assertEquals("FINALIZED", staleResult.state)
            assertEquals("FINALIZED", persisted.state)
            coVerify(exactly = 0) { userRepository.getCurSoraAccount() }
            coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
        }

    @Test
    fun `signed restart record becomes ambiguous before status lookup failure`() = runTest {
        val hash = "ed".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        var persisted = PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SIGNED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } coAnswers { persisted }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = persisted.copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }
        coEvery { torii.transactionStatus(network, hash) } throws NexusToriiException(
            safeCode = "NEXUS_NETWORK_IO",
        )

        val error = runCatching { coordinator.reconcile("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") }.exceptionOrNull()

        assertTrue(error is NexusToriiException)
        assertEquals("UNKNOWN", persisted.state)
        assertTrue(persisted.submissionIsAmbiguous)
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `live signed journal cannot be reconciled before submit handoff completes`() = runTest {
        val hash = "ee".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-live-handoff",
            validUntilBlock = 20,
        )
        val transportEntered = CompletableDeferred<Unit>()
        val releaseTransport = CompletableDeferred<Unit>()
        var persisted: PendingNetworkTransactionLocal? = null
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns quote
        coEvery { signer.sign(any(), any()) } returns NexusSignedTransaction(
            noritoBytes = byteArrayOf(1, 2, 3),
            transactionHash = hash,
        )
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            persisted = firstArg()
        }
        coEvery { dao.getPendingTransaction(any()) } coAnswers { persisted }
        coEvery { dao.getUnresolvedTransactions() } coAnswers {
            listOf(checkNotNull(persisted))
        }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = checkNotNull(persisted).copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }
        coEvery { torii.submit(network, any(), any()) } coAnswers {
            transportEntered.complete(Unit)
            releaseTransport.await()
            NexusSubmissionReceipt(
                payload = NexusSubmissionPayload(
                    transactionHash = hash,
                    entrypointHash = hash,
                    signedTransactionHash = hash,
                    submittedAtMillis = 1,
                    submittedAtHeight = 1,
                )
            )
        }
        coEvery { torii.transactionStatus(network, hash) } returns
            transactionStatus(hash, "pending")

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val submission = async { submit(prepared) }
        transportEntered.await()
        val localId = checkNotNull(persisted).localId
        var stateWhileActive: String? = null
        val recoveryPass = try {
            coordinator.recoverAfterRestart(
                maxTransactions = 1,
                startOffset = 0,
            ).also {
                stateWhileActive = persisted?.state
                coVerify(exactly = 0) { torii.transactionStatus(any(), any()) }
            }
        } finally {
            releaseTransport.complete(Unit)
        }
        val result = submission.await()
        val postHandoff = coordinator.reconcile(localId)

        assertEquals(1, recoveryPass.failures)
        assertTrue(recoveryPass.requiresRetry)
        assertEquals("SIGNED", stateWhileActive)
        assertEquals("COMMITTED_PENDING_RECONCILIATION", result.state)
        // The status still says pending: what the network applied does not go back.
        assertEquals("COMMITTED_PENDING_RECONCILIATION", postHandoff.state)
        coVerify(exactly = 1) { torii.submit(network, any(), any()) }
    }

    @Test
    fun `prepare rejects an address from another network before quote or submission`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns true
        val tairaRecipient = IrohaAddressCodec.encode(
            ByteArray(32) { 2 },
            NexusNetworks.minamoto.chainDiscriminant,
        )

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = tairaRecipient,
                    amount = "1",
                )
            )
        }.exceptionOrNull()

        assertTrue(error is IrohaAddressCodec.AddressException)
        assertEquals(
            IrohaAddressCodec.ErrorCode.NETWORK_MISMATCH,
            (error as IrohaAddressCodec.AddressException).code,
        )
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `prepare rejects addresses that can no longer be paid before quote or submission`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns true
        // The layout before 2026-12-11, which Minamoto still has. The form converts it; nothing past the form takes it.
        val retired = "test" + IrohaAddressCodec.encode(ByteArray(32) { 2 }, 753).removePrefix("sora")
        // A multisig account from Iroha's own vectors: readable, but no key can receive for it alone.
        val multisig = "testｶqQｺmJﾊVｼｸﾒxPwﾎmceｴｼ43ｹ1gWﾚdﾄXｦjｾizﾚﾉ2jﾀMzNFPﾓﾂBﾆkｶTXUseAUヱ694ABA"
        val refused = listOf(retired, multisig).map { recipient ->
            runCatching {
                coordinator.prepare(NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, recipient, "1"))
            }.exceptionOrNull()
        }
        assertEquals(IrohaAddressCodec.ErrorCode.RETIRED_ADDRESS, (refused[0] as IrohaAddressCodec.AddressException).code)
        assertEquals(TairaSigningPolicy.DENIED, refused[1]?.message)
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `Taira send is rejected when test networks are hidden`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns
            enabledFeatureState().copy(tairaVisible = false)

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = account.address,
                    amount = "1",
                )
            )
        }.exceptionOrNull()

        assertEquals("NEXUS_SEND_DISABLED", error?.message)
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `prepare rejects stored I105 address and public key mismatch`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA).copy(
            publicKey = "02".repeat(32),
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = account.address,
                    amount = "1",
                )
            )
        }.exceptionOrNull()

        assertEquals("NEXUS_NETWORK_ACCOUNT_KEY_MISMATCH", error?.message)
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `prepare preserves exact amount and fee at the Taira nine digit scale boundary`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quantity = quantityWithScale(9)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "1")
        coEvery { signer.quote(any()) } returns NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = quantity,
            fee = quantity,
            quoteIdentity = "quote-scale-255",
            validUntilBlock = 20,
        )

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = quantity,
            )
        )

        assertEquals(quantity, prepared.canonicalAmount)
        assertEquals(quantity, prepared.fee)
    }

    @Test
    fun `prepare accepts an authenticated zero testnet fee without signing`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0",
            quoteIdentity = "quote-zero-fee",
            validUntilBlock = 20,
        )

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = account.address,
                    amount = "1",
                )
            )
        }.exceptionOrNull()

        assertEquals(null, error)
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `submit rejects a zero fresh fee before signing or submission`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-fresh-fee",
            validUntilBlock = 20,
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returnsMany listOf(
            quote,
            quote.copy(fee = "0"),
        )

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("NEXUS_QUOTE_CHANGED", error?.message)
        assertTrue(error is NexusNotSubmittedException)
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { dao.insertPendingTransaction(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `the quote that was just judged is the one that is signed`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-final-fee",
            validUntilBlock = 20,
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returnsMany listOf(
            quote,
            quote,
            // Nothing asks a third time: in the lock Taira's quote is the judged one.
            quote.copy(fee = "0"),
        )
        coEvery { signer.sign(any(), any()) } throws IllegalStateException("EXPECTED_STOP")

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("EXPECTED_STOP", error?.message)
        assertTrue(error is NexusNotSubmittedException)
        coVerify(exactly = 2) { signer.quote(prepared.signingRequest) }
        coVerify(exactly = 1) { signer.sign(prepared.signingRequest, quote) }
        coVerify(exactly = 0) { dao.insertPendingTransaction(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `an expired quote permits a fresh review without claiming an unknown submission`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(NexusNetworks.taira, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-before-expiry",
            validUntilBlock = 20,
        )
        val prepared = coordinator.prepare(
            NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, account.address, "1")
        )
        coEvery { signer.quote(any()) } throws IllegalStateException("TAIRA_QUOTE_EXPIRED")

        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertTrue(error is NexusNotSubmittedException)
        assertEquals("TAIRA_QUOTE_EXPIRED", error?.message)
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { dao.insertPendingTransaction(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
        coVerify(exactly = 0) { torii.transactionStatus(any(), any()) }
    }

    @Test
    fun `prepare rejects scale 256 before quote or network quantity lookup`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()

        val error = runCatching {
            coordinator.prepare(
                NexusSendRequest(
                    walletId = WALLET_ID,
                    networkId = WalletNetworkId.TAIRA,
                    recipient = account.address,
                    amount = quantityWithScale(NexusQuantityContract.MAX_SCALE + 1),
                )
            )
        }.exceptionOrNull()

        assertEquals("NEXUS_INVALID_QUANTITY", error?.message)
        coVerify(exactly = 0) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 0) { torii.getXorBalance(any(), any()) }
        coVerify(exactly = 0) { signer.quote(any()) }
    }

    @Test
    fun `submit rejects a prepared signing route from another network`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns true
        every { finalityReader.isQualifiedFor(NexusNetworks.taira) } returns true
        val signingRequest = NexusTransferSigningRequest(
            network = NexusNetworks.minamoto,
            account = account,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
        )
        val prepared = NexusPreparedSend(
            request = NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            ),
            canonicalRecipient = account.address,
            canonicalAmount = "1",
            assetDefinitionId = XOR_DEFINITION_ID,
            fee = "0.1",
            availableBalance = "10",
            quoteIdentity = "quote-route",
            signingRequest = signingRequest,
            quote = NexusTransferFeeQuote(
                networkId = WalletNetworkId.TAIRA.wireId,
                authority = account.address,
                recipient = account.address,
                assetDefinitionId = XOR_DEFINITION_ID,
                amount = "1",
                fee = "0.1",
                quoteIdentity = "quote-route",
                validUntilBlock = 20,
            ),
        )

        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("NEXUS_SIGNING_NETWORK_MISMATCH", error?.message)
        coVerify(exactly = 0) { userRepository.getCurSoraAccount() }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `submit rejects a prepared signing asset outside the displayed contract`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        every { signer.isQualifiedFor(NexusNetworks.taira) } returns true
        every { finalityReader.isQualifiedFor(NexusNetworks.taira) } returns true
        val signingRequest = NexusTransferSigningRequest(
            network = NexusNetworks.taira,
            account = account,
            recipient = account.address,
            assetDefinitionId = "not-xor",
            amount = "1",
        )
        val prepared = NexusPreparedSend(
            request = NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            ),
            canonicalRecipient = account.address,
            canonicalAmount = "1",
            assetDefinitionId = XOR_DEFINITION_ID,
            fee = "0.1",
            availableBalance = "10",
            quoteIdentity = "quote-asset",
            signingRequest = signingRequest,
            quote = NexusTransferFeeQuote(
                networkId = WalletNetworkId.TAIRA.wireId,
                authority = account.address,
                recipient = account.address,
                assetDefinitionId = "not-xor",
                amount = "1",
                fee = "0.1",
                quoteIdentity = "quote-asset",
                validUntilBlock = 20,
            ),
        )

        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("NEXUS_SIGNING_ASSET_MISMATCH", error?.message)
        coVerify(exactly = 0) { userRepository.getCurSoraAccount() }
        coVerify(exactly = 0) { signer.quote(any()) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `emergency send disablement immediately before signing fails closed`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-disable",
            validUntilBlock = 20,
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returnsMany listOf(
            enabledFeatureState(),
            enabledFeatureState(),
            enabledFeatureState().copy(nexusAvailable = false),
        )
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns quote

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("NEXUS_SEND_DISABLED", error?.message)
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { dao.insertPendingTransaction(any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `signing and pending journal are locked and confirmation is one shot`() = runTest {
        val hash = "ef".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-1",
            validUntilBlock = 20,
        )
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns quote

        val transportEntered = CompletableDeferred<Unit>()
        val competingMutationEntered = CompletableDeferred<Unit>()
        var persisted: PendingNetworkTransactionLocal? = null
        coEvery { signer.sign(any(), any()) } coAnswers {
            yield()
            assertFalse(competingMutationEntered.isCompleted)
            NexusSignedTransaction(
                noritoBytes = byteArrayOf(1, 2, 3),
                transactionHash = hash,
            )
        }
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            assertFalse(competingMutationEntered.isCompleted)
            persisted = firstArg()
            Unit
        }
        coEvery { dao.getPendingTransaction(any()) } coAnswers { persisted }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = checkNotNull(persisted).copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }
        coEvery { torii.submit(network, any(), any()) } coAnswers {
            assertFalse(competingMutationEntered.isCompleted)
            transportEntered.complete(Unit)
            // The call has been made: the lock is free while its answer is waited for.
            competingMutationEntered.await()
            NexusSubmissionReceipt(
                payload = NexusSubmissionPayload(
                    transactionHash = hash,
                    entrypointHash = hash,
                    signedTransactionHash = hash,
                    submittedAtMillis = 1,
                    submittedAtHeight = 1,
                )
            )
        }

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val submission = async {
            submit(prepared)
        }
        val competingMutation = async {
            transportEntered.await()
            WalletMutationCoordinator.withLock {
                competingMutationEntered.complete(Unit)
            }
        }

        val result = submission.await()
        competingMutation.await()
        val replayError = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("COMMITTED_PENDING_RECONCILIATION", result.state)
        assertEquals("NEXUS_CONFIRMATION_ALREADY_SUBMITTED", replayError?.message)
        assertFalse(replayError is NexusNotSubmittedException)
        coVerifyOrder {
            signer.sign(any(), any())
            dao.insertPendingTransaction(any())
            torii.submit(network, any(), any())
        }
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 1) { dao.insertPendingTransaction(any()) }
        coVerify(exactly = 1) { torii.submit(network, any(), any()) }
    }

    @Test
    fun `emergency disablement before Torii handoff is definitively not submitted`() = runTest {
        rejectBeforeHandoff(mlRecipient = false)
    }

    @Test
    fun `withdrawn admission after signing rejects the staged ML transfer without submission`() = runTest {
        rejectBeforeHandoff(mlRecipient = true)
    }

    private suspend fun rejectBeforeHandoff(mlRecipient: Boolean) {
        val hash = "f1".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val destination = if (mlRecipient) IrohaAddressCodec.encode(
            ByteArray(NexusKeyAlgorithm.ML_DSA_87.publicKeyBytes) { 1 }, network.chainDiscriminant, NexusKeyAlgorithm.ML_DSA_87,
        ) else account.address
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = destination,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-pre-transport-disable",
            validUntilBlock = 20,
        )
        val signedBytes = byteArrayOf(1, 2, 3)
        var persisted: PendingNetworkTransactionLocal? = null
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returnsMany listOf(
            enabledFeatureState(),
            enabledFeatureState(),
            enabledFeatureState(),
            enabledFeatureState().copy(nexusAvailable = mlRecipient),
        )
        coEvery { torii.tairaSigningPolicy() } returns TairaSigningPolicy(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65))
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns quote
        coEvery { signer.sign(any(), any()) } returns NexusSignedTransaction(
            noritoBytes = signedBytes,
            transactionHash = hash,
        )
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            persisted = firstArg()
        }
        coEvery { dao.getPendingTransaction(any()) } coAnswers { persisted }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = checkNotNull(persisted).copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = destination,
                amount = "1",
            )
        )
        val error = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals(if (mlRecipient) TairaSigningPolicy.DENIED else "NEXUS_SEND_DISABLED", error?.message)
        coVerify(exactly = if (mlRecipient) 1 else 0) { torii.tairaSigningPolicy() }
        assertTrue(error is NexusNotSubmittedException)
        assertEquals("REJECTED", persisted?.state)
        assertFalse(persisted?.submissionIsAmbiguous ?: true)
        assertTrue(signedBytes.all { it == 0.toByte() })
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `ambiguous submission keeps exact hash and cannot be retried`() = runTest {
        val hash = "fa".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-ambiguous",
            validUntilBlock = 20,
        )
        val signedBytes = byteArrayOf(1, 2, 3)
        var persisted: PendingNetworkTransactionLocal? = null
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns quote
        coEvery { signer.sign(any(), any()) } returns NexusSignedTransaction(
            noritoBytes = signedBytes,
            transactionHash = hash,
        )
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            persisted = firstArg()
        }
        coEvery { dao.getPendingTransaction(any()) } coAnswers { persisted }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = checkNotNull(persisted).copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }
        coEvery { torii.submit(network, any(), any()) } throws NexusToriiException(
            safeCode = "NEXUS_SUBMISSION_IO",
            submissionMayHaveReachedTorii = true,
        )

        val prepared = coordinator.prepare(
            NexusSendRequest(
                walletId = WALLET_ID,
                networkId = WalletNetworkId.TAIRA,
                recipient = account.address,
                amount = "1",
            )
        )
        val checked = submit(prepared)
        val replayError = runCatching { submit(prepared) }.exceptionOrNull()

        assertEquals("UNKNOWN", checked.state)
        assertEquals("UNKNOWN", persisted?.state)
        assertTrue(persisted?.submissionIsAmbiguous == true)
        assertEquals(hash, persisted?.transactionHash)
        assertTrue(signedBytes.all { it == 0.toByte() })
        assertEquals("NEXUS_CONFIRMATION_ALREADY_SUBMITTED", replayError?.message)
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 1) { torii.submit(network, any(), any()) }
        verify(exactly = 1) { pendingRecoveryScheduler.kickAfterJournal() }
    }

    @Test
    fun `a time-limited quote is sent and followed while the node has no checkpoint`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        val hash = "ab".repeat(32)
        var persisted: PendingNetworkTransactionLocal? = null
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        coEvery { signer.quote(any()) } returns NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-limited-by-time",
            validUntilBlock = null,
        )
        coEvery { signer.sign(any(), any()) } returns NexusSignedTransaction(
            noritoBytes = byteArrayOf(1, 2, 3),
            transactionHash = hash,
        )
        coEvery { dao.insertPendingTransaction(any()) } coAnswers { persisted = firstArg() }
        coEvery { dao.getPendingTransaction(any()) } coAnswers { persisted }
        coEvery {
            dao.updatePendingTransaction(any(), any(), any(), any(), any())
        } coAnswers {
            persisted = checkNotNull(persisted).copy(
                transactionHash = secondArg(),
                state = arg(2),
                submissionIsAmbiguous = arg(3),
                updatedAt = arg(4),
            )
        }
        coEvery { torii.submit(any(), any(), any()) } returns NexusSubmissionReceipt(
            payload = NexusSubmissionPayload(
                transactionHash = hash,
                entrypointHash = hash,
                signedTransactionHash = hash,
                submittedAtMillis = 1,
                submittedAtHeight = 1,
            )
        )
        coEvery { torii.transactionStatus(network, hash) } returns transactionStatus(hash, "applied")
        // Taira's attestation answers 409 for minutes after each block.
        coEvery { finalityReader.finalizedCheckpoint(network) } throws TairaHttpStatusException(409)

        val prepared = coordinator.prepare(
            NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, account.address, "1")
        )
        coVerify(exactly = 0) { finalityReader.finalizedCheckpoint(any()) }
        val result = submit(prepared)

        assertEquals("COMMITTED_PENDING_RECONCILIATION", result.state)
        assertEquals("COMMITTED_PENDING_RECONCILIATION", persisted?.state)
        assertEquals(false, persisted?.submissionIsAmbiguous)
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 1) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `a quote with a block limit still needs a checkpoint and is refused past its limit`() = runTest {
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        val network = NexusNetworks.taira
        every { database.walletIdentityDao() } returns dao
        stubVerifiedWallet(account)
        coEvery { featureManager.getStateForNetwork(any()) } returns enabledFeatureState()
        coEvery { torii.getXorBalance(network, account.address) } returns
            NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "10")
        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account.address,
            recipient = account.address,
            assetDefinitionId = XOR_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote-limited-by-block",
            validUntilBlock = 5,
        )
        coEvery { signer.quote(any()) } returns quote
        val request = NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, account.address, "1")

        // The fixture's checkpoint is block 10.
        assertEquals("NEXUS_QUOTE_EXPIRED", runCatching { coordinator.prepare(request) }.exceptionOrNull()?.message)

        coEvery { signer.quote(any()) } returns quote.copy(validUntilBlock = 20)
        coEvery { finalityReader.finalizedCheckpoint(network) } throws TairaHttpStatusException(409)
        assertEquals("TAIRA_HTTP_409", runCatching { coordinator.prepare(request) }.exceptionOrNull()?.message)
    }

    private fun stubCommittedSend(hash: String, account: NetworkAccountLocal) {
        every { database.walletIdentityDao() } returns dao
        coEvery { dao.getPendingTransaction("${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local") } returns PendingNetworkTransactionLocal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            chainId = NexusNetworks.taira.chainId,
            transactionHash = hash,
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = account.address,
            state = "SUBMITTED",
            submissionIsAmbiguous = false,
            createdAt = 1,
            updatedAt = 1,
        )
        stubVerifiedWallet(account)
        coEvery { dao.updatePendingTransaction(any(), any(), any(), any(), any()) } returns Unit
    }

    @Test
    fun `tracking reads again after a failed checkpoint and reaches finality without resubmitting`() = runTest {
        val hash = "ab".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        stubCommittedSend(hash, account)
        coEvery { torii.transactionStatus(NexusNetworks.taira, hash) } returns transactionStatus(hash, "applied")
        coEvery { finalityReader.finalizedCheckpoint(NexusNetworks.taira) } throws TairaHttpStatusException(409) andThen
            NexusFinalityCheckpoint(
                networkId = WalletNetworkId.TAIRA,
                chainId = NexusNetworks.taira.chainId,
                finalizedBlockHeight = COMMITTED_BLOCK,
                finalizedBlockHash = "ab".repeat(32),
            )
        coEvery {
            torii.getAssetBalanceByDefinition(NexusNetworks.taira, account.address, XOR_DEFINITION_ID)
        } returns NexusAssetBalance(asset = XOR_DEFINITION_ID, quantity = "9")
        coEvery {
            torii.committedXorTransfersForHash(NexusNetworks.taira, account.address, XOR_DEFINITION_ID, hash, COMMITTED_BLOCK)
        } returns listOf(
            NexusTransferHistoryItem(
                transactionHash = hash,
                timestampMillis = 1,
                amount = "1",
                sender = account.address,
                receiver = account.address,
            )
        )

        val result = coordinator.reconcileUntilTerminal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            maxAttempts = 2,
            pollDelayMillis = 0,
        )

        assertEquals("FINALIZED", result.state)
        coVerify(exactly = 2) { finalityReader.finalizedCheckpoint(NexusNetworks.taira) }
        coVerify(exactly = 0) { signer.sign(any(), any()) }
        coVerify(exactly = 0) { torii.submit(any(), any(), any()) }
    }

    @Test
    fun `tracking that never reads a status tries every attempt, then reports why`() = runTest {
        val hash = "ab".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        stubCommittedSend(hash, account)
        val offline = NexusToriiException("NEXUS_NETWORK_IO", submissionMayHaveReachedTorii = false)
        coEvery { torii.transactionStatus(NexusNetworks.taira, hash) } throws offline

        val error = runCatching {
            coordinator.reconcileUntilTerminal(
                localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
                maxAttempts = 3,
                pollDelayMillis = 0,
            )
        }.exceptionOrNull()

        assertSame(offline, error)
        coVerify(exactly = 3) { torii.transactionStatus(NexusNetworks.taira, hash) }
    }

    @Test
    fun `tracking keeps the last status it read when a later read fails`() = runTest {
        val hash = "ab".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        stubCommittedSend(hash, account)
        coEvery { torii.transactionStatus(NexusNetworks.taira, hash) } returns
            transactionStatus(hash, "pending") andThenThrows
            NexusToriiException("NEXUS_NETWORK_IO", submissionMayHaveReachedTorii = false)

        val result = coordinator.reconcileUntilTerminal(
            localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
            maxAttempts = 2,
            pollDelayMillis = 0,
        )

        assertEquals("SUBMITTED", result.state)
    }

    @Test
    fun `closing the outcome stops tracking at once`() = runTest {
        val hash = "ab".repeat(32)
        val account = verifiedNetworkAccount(WalletNetworkId.TAIRA)
        stubCommittedSend(hash, account)
        val closed = kotlinx.coroutines.CancellationException("closed")
        coEvery { torii.transactionStatus(NexusNetworks.taira, hash) } throws closed

        val error = runCatching {
            coordinator.reconcileUntilTerminal(
                localId = "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}local",
                maxAttempts = 3,
                pollDelayMillis = 0,
            )
        }.exceptionOrNull()

        assertSame(closed, error)
        coVerify(exactly = 1) { torii.transactionStatus(NexusNetworks.taira, hash) }
    }

    private fun unresolvedTransaction(
        localId: String,
        networkId: WalletNetworkId,
    ): PendingNetworkTransactionLocal {
        val network = NexusNetworks.require(networkId)
        return PendingNetworkTransactionLocal(
            localId = TairaTestnetContract.PENDING_JOURNAL_PREFIX + localId,
            walletId = WALLET_ID,
            networkId = networkId.wireId,
            chainId = network.chainId,
            transactionHash = "ab".repeat(32),
            assetId = XOR_DEFINITION_ID,
            amount = "1",
            recipient = IrohaAddressCodec.encode(
                ByteArray(32) { 1 },
                network.chainDiscriminant,
            ),
            state = "UNKNOWN",
            submissionIsAmbiguous = true,
            createdAt = 1,
            updatedAt = 1,
        )
    }

    private fun stubVerifiedWallet(account: NetworkAccountLocal) {
        val network = NexusNetworks.require(
            checkNotNull(WalletNetworkId.fromWireId(account.networkId))
        )
        coEvery { dao.hasActiveDeletionOperation() } returns false
        coEvery { dao.countPendingTransactionsRequiringChainRecovery() } returns 0
        coEvery { torii.health(network) } returns "Healthy"
        coEvery { torii.resolveXorDefinition(network) } returns qualifiedXorDefinition()
        // Taira's definition is pinned, so a send reads the balance without asking for it first.
        coEvery { torii.getPinnedXorBalance(network, any()) } coAnswers { torii.getXorBalance(firstArg(), secondArg()) }
        coEvery {
            torii.hasAuthoritativeCommittedTransaction(
                network = network,
                accountId = any(),
                assetDefinitionId = any(),
                transactionHash = any(),
                committedBlockHeight = any(),
            )
        } returns true
        every { signer.isQualifiedFor(network) } returns true
        every { finalityReader.isQualifiedFor(network) } returns true
        coEvery { finalityReader.finalizedCheckpoint(network) } returns
            NexusFinalityCheckpoint(
                networkId = network.id,
                chainId = network.chainId,
                finalizedBlockHeight = 10L,
                finalizedBlockHash = "ab".repeat(32),
            )
        coEvery {
            dao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        } returns WalletMigrationJournalLocal(
            migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
            state = "VERIFIED",
            legacyAccountCount = 1,
            verifiedAccountCount = 1,
            selectedWalletId = WALLET_ID,
            integrityHash = "verified",
            failureCode = null,
            startedAt = 1,
            completedAt = 2,
        )
        coEvery { dao.getWallet(WALLET_ID) } returns WalletIdentityLocal(
            walletId = WALLET_ID,
            displayName = "Wallet",
            secretSource = "MNEMONIC",
            migrationState = "VERIFIED",
            derivationVersion = 1,
        )
        coEvery { userRepository.getCurSoraAccount() } returns SoraAccount(WALLET_ID, "Wallet")
        coEvery {
            dao.getNetworkAccount(WALLET_ID, account.networkId)
        } returns account
    }

    private fun verifiedNetworkAccount(networkId: WalletNetworkId): NetworkAccountLocal {
        val network = NexusNetworks.require(networkId)
        return NetworkAccountLocal(
            walletId = WALLET_ID,
            networkId = networkId.wireId,
            publicKey = "01".repeat(32),
            address = IrohaAddressCodec.encode(ByteArray(32) { 1 }, network.chainDiscriminant),
            derivationPath = network.derivationPath,
            derivationVersion = 1,
            enabled = true,
        )
    }

    private fun qualifiedXorDefinition() = NexusAssetDefinition(
        id = XOR_DEFINITION_ID,
        name = "xor",
        alias = "xor#universal",
        aliasBinding = NexusAssetAliasBinding(
            alias = "xor#universal",
            status = "permanent",
            boundAtMillis = 1,
        ),
    )

    private fun transactionStatus(hash: String, kind: String) = NexusTransactionStatus(
        hash = hash,
        status = NexusTransactionStatusValue(
            kind = kind,
            blockHeight = if (kind in setOf("committed", "applied", "approved")) COMMITTED_BLOCK else null,
        ),
        scope = "global",
        resolvedFrom = when (kind) {
            "pending", "validating", "queued", "submitted", "approved" -> "queue"
            else -> "state"
        },
    )

    private fun enabledFeatureState() = ProductionFeatureState(
        nexusAvailable = true,
        nexusSendsAvailable = true,
        polkamarktVisible = true,
        polkamarktMutationsAvailable = true,
        tairaAvailable = true,
        tairaVisible = true,
        tairaPreferenceIsExplicit = true,
    )

    private fun quantityWithScale(scale: Int): String =
        "0." + "0".repeat(scale - 1) + "1"

    private companion object {
        const val WALLET_ID = "cnWallet"
        const val XOR_DEFINITION_ID = "6TEAJqbb8oEPmLncoNiMRbLEK6tw"
        /** The block the fixtures' committed status reports. */
        const val COMMITTED_BLOCK = 1L
    }
}
