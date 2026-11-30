package jp.co.soramitsu.feature_wallet_impl.data.nexus

import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.account.WalletMutationCoordinator
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusAssetBalance
import jp.co.soramitsu.common.nexus.NexusAssetDefinition
import jp.co.soramitsu.common.nexus.NexusNetwork
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.NexusQuantityContract
import jp.co.soramitsu.common.nexus.NexusToriiClient
import jp.co.soramitsu.common.nexus.NexusToriiException
import jp.co.soramitsu.common.nexus.NexusToriiFailureCategory
import jp.co.soramitsu.common.nexus.NexusTransactionHash
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.PendingNetworkTransactionLocal
import jp.co.soramitsu.core_db.model.WalletMigrationIds
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class NexusSendRequest(
    val walletId: String,
    val networkId: WalletNetworkId,
    val recipient: String,
    val amount: String,
)

data class NexusSendResult(
    val localId: String,
    val transactionHash: String,
    val state: String,
)

data class NexusRecoveryPass(
    val attempted: Int,
    val terminal: Int,
    val unresolved: Int,
    val failures: Int,
    val remainingUnattempted: Int,
) {
    init {
        require(attempted >= 0)
        require(terminal >= 0)
        require(unresolved >= 0)
        require(failures >= 0)
        require(remainingUnattempted >= 0)
        require(terminal + unresolved + failures == attempted)
    }

    val requiresRetry: Boolean
        get() = unresolved > 0 || failures > 0 || remainingUnattempted > 0
}

interface NexusPendingRecovery {
    suspend fun recoverAfterRestart(
        maxTransactions: Int,
        startOffset: Long,
    ): NexusRecoveryPass
}

class NexusPreparedSend internal constructor(
    val request: NexusSendRequest,
    val canonicalRecipient: String,
    val canonicalAmount: String,
    val assetDefinitionId: String,
    val fee: String,
    val availableBalance: String,
    val quoteIdentity: String,
    internal val signingRequest: NexusTransferSigningRequest,
    internal val quote: NexusTransferFeeQuote,
) {
    private val submissionStarted = AtomicBoolean(false)

    internal fun reserveSubmission(): Boolean =
        submissionStarted.compareAndSet(false, true)
}

/**
 * Coordinates Nexus sends without ever retrying a submission. Pending records are written before
 * transport, so process death and ambiguous responses can be reconciled by transaction hash.
 */
@Singleton
class NexusTransactionCoordinator internal constructor(
    private val database: AppDatabase,
    private val userRepository: UserRepository,
    private val torii: NexusToriiClient,
    private val signer: NexusTransactionSigner,
    private val finalityReader: NexusFinalityReader,
    private val featureManager: ProductionFeatureManager,
    private val pendingRecoveryScheduler: NexusPendingRecoveryScheduler,
    private val pendingReconciler: NexusPendingReconciler,
    private val submissionActivity: NexusSubmissionActivityRegistry,
    /** Where a send works, off the main thread: its screen moves all the while. */
    private val work: CoroutineDispatcher,
    /** A handed-over transfer is followed here, whatever becomes of the screen it was sent from. */
    private val handOverScope: CoroutineScope,
    private val timing: NexusSendTiming,
) {
    @Inject constructor(
        database: AppDatabase,
        userRepository: UserRepository,
        torii: NexusToriiClient,
        signer: NexusTransactionSigner,
        finalityReader: NexusFinalityReader,
        featureManager: ProductionFeatureManager,
        pendingRecoveryScheduler: NexusPendingRecoveryScheduler,
        pendingReconciler: NexusPendingReconciler,
        submissionActivity: NexusSubmissionActivityRegistry,
    ) : this(
        database, userRepository, torii, signer, finalityReader, featureManager,
        pendingRecoveryScheduler, pendingReconciler, submissionActivity,
        work = Dispatchers.Default,
        handOverScope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default +
                CoroutineExceptionHandler { _, error -> WalletDiagnostics.recordException(error) }
        ),
        timing = NexusSendTiming(),
    )

    private val follower = NexusSendFollower(
        torii = torii,
        timing = timing,
        journal = { transfer, state ->
            update(transfer.localId, transfer.transactionHash, state, ambiguous = state == "UNKNOWN")
        },
        ended = { transfer -> sending.remove(transfer.walletId to transfer.network.id) },
        reconcile = { transfer -> reconcileUntilTerminal(transfer.localId) },
    )

    /** The wallets a transfer is on its way from: confirmed, and its end not told yet. One at a time on each network. */
    private val sending: MutableSet<Pair<String, WalletNetworkId>> = ConcurrentHashMap.newKeySet()

    /** A transfer of this wallet is on its way: another is not offered until its end is known. */
    fun isSending(walletId: String, networkId: WalletNetworkId): Boolean = (walletId to networkId) in sending

    /** Opens the connections a send reads over, so that Review does not wait for them. Nothing is checked. */
    suspend fun warm(networkId: WalletNetworkId) {
        val network = NexusNetworks.find(networkId)?.takeIf(NexusNetworks::isLive) ?: return
        withContext(work) {
            supervisorScope {
                List(WARM_CONNECTIONS) { async { runCatching { torii.health(network) } } }.joinAll()
            }
        }
    }

    /**
     * Performs address, amount, fee, balance, selected-wallet, and signer qualification checks
     * without signing. The returned values are the confirmation contract shown to the user.
     */
    suspend fun prepare(request: NexusSendRequest): NexusPreparedSend = withContext(work) {
        val network = NexusNetworks.requireLive(requireNetwork(request.networkId))
        val state = featureManager.getStateForNetwork(request.networkId)
        requireSendEnabled(state, request.networkId)
        check(signer.isQualifiedFor(network)) { "NEXUS_SIGNER_NOT_QUALIFIED" }
        check(finalityReader.isQualifiedFor(network)) {
            "NEXUS_FINALITY_READER_NOT_QUALIFIED"
        }
        requirePendingChainRecoveryClear()
        check(!isSending(request.walletId, request.networkId)) { NEXUS_SEND_UNDER_WAY }
        val account = requireActiveAccount(request.walletId, request.networkId)
        val canonicalRecipient =
            IrohaAddressCodec.parse(request.recipient, network.chainDiscriminant).address
        val canonicalAmount = canonicalPositiveQuantity(request.amount)
        requireNetworkXorQuantity(network, canonicalAmount)

        supervisorScope {
            // Asked for together, judged in the order they have always been read: a send that is
            // refused is refused for the same reason.
            val start = readStart(network)
            val health = async(start = start) { torii.health(network) }
            val definition = async(start = start) { torii.resolveXorDefinition(network) }
            val balanceRead = async(start = start) { xorBalance(network, account.address) }
            val signing = async(start = start) {
                NexusTransferSigningRequest(
                    network = network,
                    account = account,
                    recipient = canonicalRecipient,
                    assetDefinitionId = pinnedXorDefinition(network) ?: definition.await().id,
                    amount = canonicalAmount,
                )
            }
            val quoteRead = async(start = start) { signer.quote(signing.await()) }
            health.await()
            val xorDefinition = definition.await()
            if (network.id == WalletNetworkId.TAIRA) {
                check(xorDefinition.id == TairaTestnetContract.XOR_ASSET_DEFINITION_ID) {
                    "TAIRA_XOR_ASSET_DEFINITION_MISMATCH"
                }
            }
            val balance = balanceRead.await()
            check(balance.asset == xorDefinition.id) { "NEXUS_ASSET_DEFINITION_CHANGED" }

            val signingRequest = signing.await()
            val quote = quoteRead.await()
            validateQuote(signingRequest, quote)
            validateQuoteExpiry(network, quote)
            val fee = canonicalPositiveFee(quote.fee)
            requireNetworkXorQuantity(network, fee)
            requireNetworkXorQuantity(network, balance.quantity)
            check(canonicalNonNegativeQuantity(balance.quantity).toBigDecimalExact() >=
                canonicalAmount.toBigDecimalExact() + fee.toBigDecimalExact()) {
                "NEXUS_INSUFFICIENT_XOR"
            }
            NexusPreparedSend(
                request = request,
                canonicalRecipient = canonicalRecipient,
                canonicalAmount = canonicalAmount,
                assetDefinitionId = xorDefinition.id,
                fee = fee,
                availableBalance = canonicalNonNegativeQuantity(balance.quantity),
                quoteIdentity = quote.quoteIdentity,
                signingRequest = signingRequest,
                quote = quote,
            )
        }
    }

    /**
     * Revalidates a displayed confirmation, submits it exactly once and tells what becomes of it.
     * The flow fails with [NexusNotSubmittedException] while nothing has left the phone. After the
     * hand-over it always ends by itself, and who stops watching it changes nothing: the transfer
     * is followed all the same, and its hash is in the journal.
     */
    fun send(prepared: NexusPreparedSend): Flow<NexusSendProgress> = channelFlow {
        // Reusing a confirmation can follow a completed handoff, so this check must stay
        // outside the classification of a new attempt's failures.
        check(prepared.reserveSubmission()) {
            "NEXUS_CONFIRMATION_ALREADY_SUBMITTED"
        }
        send(NexusSendProgress(NexusSendStage.PREPARING))
        val transfer = try {
            handOver(prepared, onSigning = { send(NexusSendProgress(NexusSendStage.SIGNING)) })
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // Expired quotes and other preflight failures never submit a transaction. Return
            // their draft for a fresh review instead of displaying an unknown submission.
            throw NexusNotSubmittedException(error)
        }
        transfer.progress.collect { send(it) }
    }.flowOn(work)

    /** Everything up to the hand-over. A failure here means that no byte left the phone. */
    private suspend fun handOver(
        prepared: NexusPreparedSend,
        onSigning: suspend () -> Unit,
    ): NexusHandOver {
        val wallet = prepared.request.walletId to prepared.request.networkId
        check(sending.add(wallet)) { NEXUS_SEND_UNDER_WAY }
        var staged: StagedSubmission? = null
        var transfer: NexusHandOver? = null
        try {
            val network = NexusNetworks.requireLive(requireNetwork(prepared.request.networkId))
            val account = requireSendable(prepared, network)
            val freshQuote = withTimeoutOrNull(NexusSendTiming.FRESH_ROUND_MILLIS) {
                freshRound(prepared, network, account)
            } ?: throw NexusToriiException(
                safeCode = "NEXUS_NETWORK_TIMEOUT",
                category = NexusToriiFailureCategory.TRANSPORT,
            )
            onSigning()
            stage(prepared, network, freshQuote) { staged = it }
            transmit(prepared, network, checkNotNull(staged)) { transfer = it }
        } catch (error: Throwable) {
            // Everything up to the hand-over provably precedes it. Afterwards (the screen can be
            // closed in the very moment the lock is given back) the transfer is followed whatever
            // happens here, and nothing may call it unsent.
            transfer?.let { if (error is CancellationException) throw error else return it }
            staged?.let { withContext(NonCancellable) { abandon(it) } }
            throw error
        } finally {
            if (transfer == null) sending.remove(wallet)
        }
        return checkNotNull(transfer)
    }

    /** What this phone alone can say against sending [prepared]. */
    private suspend fun requireSendable(prepared: NexusPreparedSend, network: NexusNetwork): NetworkAccountLocal {
        val request = prepared.request
        val state = featureManager.getStateForNetwork(request.networkId)
        requireSendEnabled(state, request.networkId)
        check(signer.isQualifiedFor(network)) { "NEXUS_SIGNER_NOT_QUALIFIED" }
        check(finalityReader.isQualifiedFor(network)) {
            "NEXUS_FINALITY_READER_NOT_QUALIFIED"
        }
        validatePreparedContract(prepared, network)
        requirePendingChainRecoveryClear()
        val account = requireActiveAccount(request.walletId, request.networkId)
        check(account == prepared.signingRequest.account) {
            "NEXUS_ACCOUNT_CHANGED"
        }
        check(
            IrohaAddressCodec.parse(
                prepared.canonicalRecipient,
                network.chainDiscriminant,
            ).address == prepared.signingRequest.recipient
        ) { "NEXUS_RECIPIENT_CHANGED" }
        check(prepared.canonicalAmount == prepared.signingRequest.amount) {
            "NEXUS_AMOUNT_CHANGED"
        }
        return account
    }

    /** Signs the transfer and journals its hash, under the lock. On Taira nothing there waits for the network. */
    private suspend fun stage(
        prepared: NexusPreparedSend,
        network: NexusNetwork,
        freshQuote: NexusTransferFeeQuote,
        onStaged: (StagedSubmission) -> Unit,
    ) {
        val request = prepared.request
        WalletMutationCoordinator.withLock {
            val finalState = featureManager.getStateForNetwork(request.networkId)
            requireSendEnabled(finalState, request.networkId)
            check(signer.isQualifiedFor(network)) { "NEXUS_SIGNER_NOT_QUALIFIED" }
            check(finalityReader.isQualifiedFor(network)) {
                "NEXUS_FINALITY_READER_NOT_QUALIFIED"
            }
            requirePendingChainRecoveryClear()
            validatePreparedContract(prepared, network)
            val finalAccount = requireActiveAccount(request.walletId, request.networkId)
            check(finalAccount == prepared.signingRequest.account) {
                "NEXUS_ACCOUNT_CHANGED"
            }
            check(!database.walletIdentityDao().hasActiveDeletionOperation()) {
                "WALLET_DELETION_ACTIVE"
            }
            // Taira's signer pins the definition and signs the very payload that was just
            // quoted: asked again here, the network could prove nothing more.
            val finalQuote = if (isPinned(network)) freshQuote
            else finalRound(prepared, network, finalAccount, freshQuote)

            WalletRecoveryCapabilityGate.requireUserMutationAllowed()
            requirePendingChainRecoveryClear()
            val localId = durablePendingLocalId(network)
            val signed = signer.sign(prepared.signingRequest, finalQuote)
            try {
                check(signed.noritoBytes.isNotEmpty()) {
                    "NEXUS_EMPTY_SIGNED_TRANSACTION"
                }
                check(signed.noritoBytes.size <= MAX_TRANSACTION_BYTES) {
                    "NEXUS_TRANSACTION_TOO_LARGE"
                }
                val canonicalHash = canonicalHash(signed.transactionHash)
                val now = System.currentTimeMillis()
                WalletRecoveryCapabilityGate.requireUserMutationAllowed()
                check(submissionActivity.reserve(localId)) {
                    "NEXUS_ACTIVE_SUBMISSION_ID_COLLISION"
                }
                try {
                    database.walletIdentityDao().insertPendingTransaction(
                        PendingNetworkTransactionLocal(
                            localId = localId,
                            walletId = request.walletId,
                            networkId = request.networkId.wireId,
                            chainId = network.chainId,
                            transactionHash = canonicalHash,
                            assetId = prepared.assetDefinitionId,
                            amount = prepared.canonicalAmount,
                            recipient = prepared.canonicalRecipient,
                            state = "SIGNED",
                            submissionIsAmbiguous = false,
                            createdAt = now,
                            updatedAt = now,
                        )
                    )
                    onStaged(
                        StagedSubmission(
                            walletId = request.walletId,
                            signed = signed,
                            localId = localId,
                            transactionHash = canonicalHash,
                        )
                    )
                } catch (error: Throwable) {
                    submissionActivity.release(localId)
                    // Room cancellation can race a committed insert. A status-only kick is harmless
                    // when no row exists and guarantees a committed exact hash is not stranded.
                    runCatching { pendingRecoveryScheduler.kickAfterJournal() }
                    throw error
                }
            } catch (error: Throwable) {
                signed.noritoBytes.fill(0)
                throw error
            }
        }
    }

    /** Looks once more at everything on this phone that can stop a send, and hands it over, under the lock. */
    private suspend fun transmit(
        prepared: NexusPreparedSend,
        network: NexusNetwork,
        staged: StagedSubmission,
        onHandedOver: (NexusHandOver) -> Unit,
    ) {
        val request = prepared.request
        WalletMutationCoordinator.withLock {
            val transportState = featureManager.getStateForNetwork(request.networkId)
            requireSendEnabled(transportState, request.networkId)
            check(signer.isQualifiedFor(network)) {
                "NEXUS_SIGNER_NOT_QUALIFIED"
            }
            check(finalityReader.isQualifiedFor(network)) {
                "NEXUS_FINALITY_READER_NOT_QUALIFIED"
            }
            requirePendingChainRecoveryClear()
            validatePreparedContract(prepared, network)
            val transportAccount = requireActiveAccount(
                request.walletId,
                request.networkId,
            )
            check(transportAccount == prepared.signingRequest.account) {
                "NEXUS_ACCOUNT_CHANGED"
            }
            check(!database.walletIdentityDao().hasActiveDeletionOperation()) {
                "WALLET_DELETION_ACTIVE"
            }
            if (!isPinned(network)) {
                val transportXorDefinition = torii.resolveXorDefinition(
                    network
                )
                check(
                    transportXorDefinition.id == prepared.assetDefinitionId
                ) { "NEXUS_ASSET_DEFINITION_CHANGED" }
            }
            WalletRecoveryCapabilityGate.requireUserMutationAllowed()
            requirePendingChainRecoveryClear()
            currentCoroutineContext().ensureActive()
            onHandedOver(startHandOver(network, staged))
        }
    }

    /**
     * Gives the signed transfer to the network, once, and has it followed. Called under the lock:
     * the call has been made when this returns, and nothing waits for its answer here. Until that
     * call is over recovery leaves the row alone ([submissionActivity]), and the row itself keeps
     * the wallet from being removed.
     */
    private fun startHandOver(network: NexusNetwork, staged: StagedSubmission): NexusHandOver {
        val transfer = NexusHandOver(
            walletId = staged.walletId,
            network = network,
            localId = staged.localId,
            transactionHash = staged.transactionHash,
            lifeMillis = timing.lifeMillis(staged.signed.expiresAtMillis),
        )
        val call = handOverScope.async(start = CoroutineStart.UNDISPATCHED) { submitOnce(network, staged) }
        handOverScope.launch { follower.follow(transfer, call) }
        return transfer
    }

    /** The one submit call. Whatever it meets is an answer: nothing is ever signed or submitted again. */
    private suspend fun submitOnce(network: NexusNetwork, staged: StagedSubmission): NexusSubmitAnswer = try {
        val receipt = torii.submit(
            network = network,
            signedNorito = staged.signed.noritoBytes,
            expectedHash = staged.transactionHash,
        )
        val receiptHash = canonicalHash(receipt.payload.transactionHash)
        val entrypointHash = receipt.payload.entrypointHash
            ?.let(::canonicalHash)
        val signedReceiptHash = receipt.payload.signedTransactionHash
            ?.let(::canonicalHash)
        when {
            receiptHash != staged.transactionHash ||
                (entrypointHash != null &&
                    entrypointHash != staged.transactionHash) ||
                (signedReceiptHash != null &&
                    signedReceiptHash != staged.transactionHash) ||
                receipt.payload.submittedAtMillis <= 0 ||
                receipt.payload.submittedAtHeight < 0 ->
                NexusSubmitAnswer.Unclear(IllegalStateException("NEXUS_RECEIPT_INVALID"), refused = true)
            // Taira's call gives its receipt only with the applied status of this very hash
            // (TairaMcpContract.validateSubmitAndWaitResult).
            network.id == WalletNetworkId.TAIRA -> NexusSubmitAnswer.Applied
            else -> NexusSubmitAnswer.Accepted
        }
    } catch (error: NexusToriiException) {
        if (error.submissionMayHaveReachedTorii) NexusSubmitAnswer.Unclear(error, error.isAnsweredByNode())
        else NexusSubmitAnswer.NotSent(error)
    } catch (error: Throwable) {
        // Once the hand-over has begun, any unclassified failure is ambiguous.
        NexusSubmitAnswer.Unclear(error, error.isAnsweredByNode())
    } finally {
        release(staged)
    }

    /** The submit call is over, or will never be made: recovery may have the row. */
    private fun release(staged: StagedSubmission) {
        staged.signed.noritoBytes.fill(0)
        submissionActivity.release(staged.localId)
        // Scheduling must never rewrite an already observed submission outcome. If the local
        // scheduler is temporarily unavailable, app startup will enqueue the same unique work.
        runCatching { pendingRecoveryScheduler.kickAfterJournal() }
    }

    /** A signed transfer that never left the phone, and never will. */
    private suspend fun abandon(staged: StagedSubmission) {
        runCatching {
            update(staged.localId, staged.transactionHash, "REJECTED", ambiguous = false)
        }
        release(staged)
    }

    /**
     * What the network says right before the transfer is signed, all of it asked for at once where
     * the definition is pinned, and judged in one order. The quote is the one that is signed.
     */
    private suspend fun freshRound(
        prepared: NexusPreparedSend,
        network: NexusNetwork,
        account: NetworkAccountLocal,
    ): NexusTransferFeeQuote = supervisorScope {
        val start = readStart(network)
        val definition = async(start = start) { torii.resolveXorDefinition(network) }
        val quote = async(start = start) { signer.quote(prepared.signingRequest) }
        val balance = async(start = start) { xorBalance(network, account.address) }
        judgeRound(prepared, network, prepared.quote, definition, quote, balance)
    }

    /** The same once more inside the lock, for a network whose signer does not pin what it signs. */
    private suspend fun finalRound(
        prepared: NexusPreparedSend,
        network: NexusNetwork,
        account: NetworkAccountLocal,
        freshQuote: NexusTransferFeeQuote,
    ): NexusTransferFeeQuote = supervisorScope {
        val definition = async(start = CoroutineStart.LAZY) { torii.resolveXorDefinition(network) }
        val quote = async(start = CoroutineStart.LAZY) { signer.quote(prepared.signingRequest) }
        val balance = async(start = CoroutineStart.LAZY) { xorBalance(network, account.address) }
        judgeRound(prepared, network, freshQuote, definition, quote, balance)
    }

    private suspend fun judgeRound(
        prepared: NexusPreparedSend,
        network: NexusNetwork,
        before: NexusTransferFeeQuote,
        definition: Deferred<NexusAssetDefinition>,
        quote: Deferred<NexusTransferFeeQuote>,
        balance: Deferred<NexusAssetBalance>,
    ): NexusTransferFeeQuote {
        val xorDefinition = definition.await()
        check(xorDefinition.id == prepared.assetDefinitionId) {
            "NEXUS_ASSET_DEFINITION_CHANGED"
        }
        val freshQuote = quote.await()
        validateQuote(prepared.signingRequest, freshQuote)
        validateQuoteExpiry(network, freshQuote)
        val freshFee = canonicalPositiveFee(freshQuote.fee)
        check(
            freshQuote.quoteIdentity == before.quoteIdentity &&
                freshFee == prepared.fee &&
                freshQuote.validUntilBlock == before.validUntilBlock
        ) { "NEXUS_QUOTE_CHANGED" }
        val latestBalanceResponse = balance.await()
        check(latestBalanceResponse.asset == xorDefinition.id) {
            "NEXUS_ASSET_DEFINITION_CHANGED"
        }
        val latestBalance = canonicalNonNegativeQuantity(latestBalanceResponse.quantity)
        check(
            latestBalance.toBigDecimalExact() >=
                prepared.canonicalAmount.toBigDecimalExact() + freshFee.toBigDecimalExact()
        ) { "NEXUS_BALANCE_CHANGED" }
        return freshQuote
    }

    /** Whether the network's XOR definition is pinned in the app, in its signer and in what that signs. */
    private fun isPinned(network: NexusNetwork): Boolean = network.id == WalletNetworkId.TAIRA

    private fun pinnedXorDefinition(network: NexusNetwork): String? =
        TairaTestnetContract.XOR_ASSET_DEFINITION_ID.takeIf { isPinned(network) }

    /** Reads that do not need each other's answers start together; the others as each is asked for. */
    private fun readStart(network: NexusNetwork): CoroutineStart =
        if (isPinned(network)) CoroutineStart.DEFAULT else CoroutineStart.LAZY

    private suspend fun xorBalance(network: NexusNetwork, address: String): NexusAssetBalance =
        if (isPinned(network)) torii.getPinnedXorBalance(network, address) else torii.getXorBalance(network, address)

    /** Advances the exact hash through the capability-limited status-only reconciler. */
    suspend fun reconcile(localId: String): NexusSendResult =
        pendingReconciler.reconcile(localId)

    suspend fun reconcileUntilTerminal(
        localId: String,
        maxAttempts: Int = MAX_STATUS_ATTEMPTS,
        pollDelayMillis: Long = STATUS_POLL_DELAY_MILLIS,
    ): NexusSendResult = pendingReconciler.reconcileUntilTerminal(
        localId = localId,
        maxAttempts = maxAttempts,
        pollDelayMillis = pollDelayMillis,
    )

    suspend fun recoverAfterRestart(): NexusRecoveryPass =
        pendingReconciler.recoverAfterRestart()

    suspend fun recoverAfterRestart(
        maxTransactions: Int,
    ): NexusRecoveryPass = pendingReconciler.recoverAfterRestart(maxTransactions)

    suspend fun recoverAfterRestart(
        maxTransactions: Int,
        startOffset: Long,
    ): NexusRecoveryPass = pendingReconciler.recoverAfterRestart(
        maxTransactions = maxTransactions,
        startOffset = startOffset,
    )

    private suspend fun requireActiveAccount(
        walletId: String,
        networkId: WalletNetworkId,
        requireSelected: Boolean = true,
    ): NetworkAccountLocal {
        WalletRecoveryCapabilityGate.requireUserMutationAllowed()
        check(!database.walletIdentityDao().hasActiveDeletionOperation()) {
            "WALLET_DELETION_ACTIVE"
        }
        val migration = database.walletIdentityDao()
            .getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1)
        val identity = checkNotNull(database.walletIdentityDao().getWallet(walletId)) {
            "NEXUS_WALLET_IDENTITY_MISSING"
        }
        check(
            if (migration == null) identity.migrationState == "VERIFIED"
            else migration.state == "VERIFIED"
        ) { "WALLET_MIGRATION_NOT_VERIFIED" }

        if (requireSelected) {
            val selected = userRepository.getCurSoraAccount()
            check(selected.substrateAddress == walletId) { "NEXUS_SELECTED_WALLET_CHANGED" }
        }
        check(identity.migrationState == "VERIFIED") { "NEXUS_WALLET_NOT_VERIFIED" }
        check(identity.secretSource == "MNEMONIC") { "NEXUS_MASTER_PHRASE_REQUIRED" }
        val account = checkNotNull(
            database.walletIdentityDao().getNetworkAccount(walletId, networkId.wireId)
        ) { "NEXUS_NETWORK_ACCOUNT_MISSING" }
        check(account.enabled) { "NEXUS_NETWORK_ACCOUNT_DISABLED" }
        check(account.address.isNotBlank() && account.publicKey.isNotBlank()) {
            "NEXUS_NETWORK_ACCOUNT_INCOMPLETE"
        }
        check(account.walletId == walletId && account.networkId == networkId.wireId) {
            "NEXUS_NETWORK_ACCOUNT_IDENTITY_MISMATCH"
        }
        val network = requireNetwork(networkId)
        check(
            account.derivationPath == network.derivationPath &&
                account.derivationVersion == identity.derivationVersion &&
                account.derivationVersion == SUPPORTED_DERIVATION_VERSION
        ) { "NEXUS_NETWORK_ACCOUNT_DERIVATION_MISMATCH" }
        val parsedAddress = IrohaAddressCodec.parse(
            account.address,
            network.chainDiscriminant,
        )
        check(
            account.publicKey == account.publicKey.lowercase() &&
                ACCOUNT_PUBLIC_KEY.matches(account.publicKey) &&
                parsedAddress.publicKeyHex == account.publicKey
        ) { "NEXUS_NETWORK_ACCOUNT_KEY_MISMATCH" }
        return account
    }

    private fun validateQuote(
        request: NexusTransferSigningRequest,
        quote: NexusTransferFeeQuote,
    ) {
        check(quote.networkId == request.network.id.wireId) { "NEXUS_QUOTE_NETWORK_MISMATCH" }
        check(quote.authority == request.account.address) { "NEXUS_QUOTE_AUTHORITY_MISMATCH" }
        check(quote.recipient == request.recipient) { "NEXUS_QUOTE_RECIPIENT_MISMATCH" }
        check(quote.assetDefinitionId == request.assetDefinitionId) {
            "NEXUS_QUOTE_ASSET_MISMATCH"
        }
        check(quote.amount == request.amount) { "NEXUS_QUOTE_AMOUNT_MISMATCH" }
        canonicalPositiveFee(quote.fee).also {
            requireNetworkXorQuantity(request.network, it)
        }
        check(quote.quoteIdentity.isNotBlank()) { "NEXUS_QUOTE_IDENTITY_MISSING" }
        check(quote.validUntilBlock == null || quote.validUntilBlock >= 0L) {
            "NEXUS_QUOTE_EXPIRY_INVALID"
        }
    }

    private fun validatePreparedContract(
        prepared: NexusPreparedSend,
        network: jp.co.soramitsu.common.nexus.NexusNetwork,
    ) {
        check(prepared.signingRequest.network == network) {
            "NEXUS_SIGNING_NETWORK_MISMATCH"
        }
        check(
            prepared.signingRequest.account.walletId == prepared.request.walletId &&
                prepared.signingRequest.account.networkId == prepared.request.networkId.wireId
        ) { "NEXUS_SIGNING_ACCOUNT_MISMATCH" }
        check(prepared.signingRequest.recipient == prepared.canonicalRecipient) {
            "NEXUS_RECIPIENT_CHANGED"
        }
        val canonicalAmount = canonicalPositiveQuantity(prepared.canonicalAmount)
        requireNetworkXorQuantity(network, canonicalAmount)
        check(
            canonicalAmount == prepared.canonicalAmount &&
                canonicalAmount == prepared.signingRequest.amount
        ) { "NEXUS_AMOUNT_CHANGED" }
        check(prepared.signingRequest.assetDefinitionId == prepared.assetDefinitionId) {
            "NEXUS_SIGNING_ASSET_MISMATCH"
        }
        validateQuote(prepared.signingRequest, prepared.quote)
        check(
            canonicalPositiveFee(prepared.quote.fee) == prepared.fee &&
                prepared.quote.quoteIdentity == prepared.quoteIdentity
        ) { "NEXUS_PREPARED_QUOTE_MISMATCH" }
    }

    private suspend fun validateQuoteExpiry(
        network: jp.co.soramitsu.common.nexus.NexusNetwork,
        quote: NexusTransferFeeQuote,
    ) {
        // A quote without a block limit has nothing to compare a checkpoint with: Taira's quotes
        // expire by time (TairaTransactionSigner). As on iOS, they neither wait for one nor fail
        // when the node cannot give one.
        val validUntil = quote.validUntilBlock ?: return
        check(finalityReader.isQualifiedFor(network)) {
            "NEXUS_FINALITY_READER_NOT_QUALIFIED"
        }
        val finalized = finalityReader.finalizedCheckpoint(network).requireFor(network)
        check(finalized <= validUntil) { "NEXUS_QUOTE_EXPIRED" }
    }

    private suspend fun requirePendingChainRecoveryClear() {
        check(
            database.walletIdentityDao()
                .countPendingTransactionsRequiringChainRecovery() == 0
        ) { "PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED" }
    }

    private suspend fun update(
        localId: String,
        transactionHash: String?,
        state: String,
        ambiguous: Boolean,
    ): PendingNetworkTransactionLocal = WalletMutationCoordinator.withLock {
        WalletRecoveryCapabilityGate.requireUserMutationAllowed()
        val canonicalTransactionHash = canonicalHash(
            checkNotNull(transactionHash) { "NEXUS_PENDING_HASH_MISSING" }
        )
        val current = checkNotNull(
            database.walletIdentityDao().getPendingTransaction(localId)
        ) { "NEXUS_PENDING_TRANSACTION_MISSING" }
        val currentNetworkId = checkNotNull(WalletNetworkId.fromWireId(current.networkId))
        requireNetwork(currentNetworkId)
        check(WalletIdentityDao.hasCurrentChainIdentity(current)) {
            "PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED"
        }
        check(
            current.transactionHash?.let(::canonicalHash) == canonicalTransactionHash
        ) { "NEXUS_PENDING_HASH_CHANGED" }
        if (current.state in TERMINAL_STATES) {
            return@withLock current
        }
        check(state in NEXUS_PENDING_STATES) { "NEXUS_PENDING_STATE_INVALID" }
        check(ambiguous == (state == "UNKNOWN")) {
            "NEXUS_PENDING_AMBIGUITY_INVALID"
        }
        if (state !in checkNotNull(ALLOWED_TRANSITIONS[current.state]) {
                "NEXUS_PENDING_STATE_INVALID"
            }
        ) {
            return@withLock current
        }
        val updatedAt = maxOf(System.currentTimeMillis(), current.updatedAt)
        database.walletIdentityDao().updatePendingTransaction(
            localId = localId,
            transactionHash = canonicalTransactionHash,
            state = state,
            ambiguous = ambiguous,
            updatedAt = updatedAt,
        )
        current.copy(
            transactionHash = canonicalTransactionHash,
            state = state,
            submissionIsAmbiguous = ambiguous,
            updatedAt = updatedAt,
        )
    }

    private fun requireNetwork(id: WalletNetworkId) = NexusNetworks.require(id)

    private fun durablePendingLocalId(network: jp.co.soramitsu.common.nexus.NexusNetwork): String {
        val nonce = UUID.randomUUID().toString()
        if (network.id != WalletNetworkId.TAIRA) return nonce

        check(network == NexusNetworks.taira) { "TAIRA_CONTRACT_MISMATCH" }
        return "${TairaTestnetContract.PENDING_JOURNAL_PREFIX}$nonce".also {
            check(it.length <= 128) { "PENDING_TRANSACTION_ID_INVALID" }
        }
    }

    private fun requireSendEnabled(
        state: jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureState,
        networkId: WalletNetworkId,
    ) {
        check(state.sendsEnabledFor(networkId)) { "NEXUS_SEND_DISABLED" }
    }

    private fun canonicalPositiveQuantity(value: String): String {
        val canonical = canonicalNonNegativeQuantity(value)
        check(canonical.toBigDecimalExact().signum() > 0) { "NEXUS_AMOUNT_NOT_POSITIVE" }
        return canonical
    }

    private fun canonicalPositiveFee(value: String): String {
        val canonical = canonicalNonNegativeQuantity(value)
        check(canonical.toBigDecimalExact().signum() >= 0) { "NEXUS_FEE_NEGATIVE" }
        return canonical
    }

    private fun canonicalNonNegativeQuantity(value: String): String {
        check(NexusQuantityContract.isWireQuantity(value)) {
            "NEXUS_INVALID_QUANTITY"
        }
        val decimal = value.toBigDecimalExact()
        check(decimal.signum() >= 0) { "NEXUS_INVALID_QUANTITY" }
        return decimal.stripTrailingZeros().toPlainString()
    }

    private fun requireNetworkXorQuantity(
        network: jp.co.soramitsu.common.nexus.NexusNetwork,
        value: String,
    ) {
        if (network.id == WalletNetworkId.TAIRA) {
            check(NexusQuantityContract.isTairaXorQuantity(value)) {
                "TAIRA_XOR_SCALE_INVALID"
            }
        }
    }

    private fun String.toBigDecimalExact(): BigDecimal =
        runCatching { BigDecimal(this) }.getOrElse {
            throw IllegalArgumentException("NEXUS_INVALID_QUANTITY")
        }

    private fun canonicalHash(value: String): String {
        return checkNotNull(NexusTransactionHash.normalized(value)) {
            "NEXUS_INVALID_TRANSACTION_HASH"
        }
    }

    private data class StagedSubmission(
        val walletId: String,
        val signed: NexusSignedTransaction,
        val localId: String,
        val transactionHash: String,
    )

    private companion object {
        val ACCOUNT_PUBLIC_KEY = Regex("^[0-9a-f]{64}$")
        val TERMINAL_STATES = setOf("FINALIZED", "REJECTED")
        val NEXUS_PENDING_STATES = setOf(
            "SUBMITTED",
            "UNKNOWN",
            "COMMITTED_PENDING_RECONCILIATION",
            "FINALIZED",
            "REJECTED",
        )
        val ALLOWED_TRANSITIONS = mapOf(
            "SIGNED" to NEXUS_PENDING_STATES,
            "SUBMITTED" to NEXUS_PENDING_STATES,
            "UNKNOWN" to NEXUS_PENDING_STATES,
            "COMMITTED_PENDING_RECONCILIATION" to setOf(
                "COMMITTED_PENDING_RECONCILIATION",
                "FINALIZED",
            ),
        )
        const val MAX_STATUS_ATTEMPTS = 20
        const val STATUS_POLL_DELAY_MILLIS = 3_000L
        const val SUPPORTED_DERIVATION_VERSION = 1

        const val MAX_TRANSACTION_BYTES = 2 * 1024 * 1024

        /** The connections one send reads over at the same time. */
        const val WARM_CONNECTIONS = 4
    }
}

/** Evidence from the submit stage, never inferred from a later status-read error. */
class NexusNotSubmittedException internal constructor(cause: Throwable) : IllegalStateException(cause.message, cause)
