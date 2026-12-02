package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.IOException
import java.math.BigInteger
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.ethereum.EthAbi
import jp.co.soramitsu.common.ethereum.EthAddress
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.EthCallRevertedException
import jp.co.soramitsu.common.hashi.EthLog
import jp.co.soramitsu.common.hashi.EthReceipt
import jp.co.soramitsu.common.hashi.EthTransactionLookup
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiAssetKind
import jp.co.soramitsu.common.hashi.HashiAvailability
import jp.co.soramitsu.common.hashi.HashiBlock
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiDryRunResult
import jp.co.soramitsu.common.hashi.HashiReceiptProof
import jp.co.soramitsu.common.hashi.HashiRegisteredAsset
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.common.hashi.HashiRequestStatusValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** The public test account of the vectors ("abandon … about"). */
internal object TestEthAccount {
    val privateKey: ByteArray = EthHex.decode("0x1ab42cc412b618bdea3a599e3c9bae199ebf030895b039e9db1e30dafb12b727")
    const val ADDRESS = "0x9858EfFD232B4033E47d90003D41EC34EcaEda94"
    val address: ByteArray = EthHex.decode(ADDRESS)
}

internal val testAccount = SoraAccount("cnSBot6vTtpckdo7HQhjk2hiAAKfDJX34DZsyLVs7B5Y2Gv6T", "test")

internal const val USDT_ID = "0x0083a6b3fbc6edae06f115c8953ddd7cbfba0b74579d6ea190f96853073b76f4"
internal val USDT_TOKEN: ByteArray = EthHex.decode("0xdac17f958d2ee523a2206206994597c13d831ec7")
internal val XOR_TOKEN: ByteArray = EthHex.decode("0x1D03EbBd6bE00B805702dDe42313dcF44aC1a6Eb")

internal class FakeSora : HashiSoraGateway {
    var blocks: Set<HashiBlock> = emptySet()
    val registered = mutableListOf(
        HashiRegisteredAsset(HashiAssetKind.SIDECHAIN, USDT_ID, 18, USDT_TOKEN, 6),
        HashiRegisteredAsset(HashiAssetKind.THISCHAIN, HashiBridgeContract.XOR_ASSET_ID, 18, null, null),
        HashiRegisteredAsset(HashiAssetKind.SIDECHAIN_OWNED, HashiBridgeContract.VAL_ASSET_ID, 18, HashiBridgeContract.valToken, 18),
        HashiRegisteredAsset(HashiAssetKind.SIDECHAIN, HashiBridgeContract.ETH_ASSET_ID, 18, ByteArray(20), 18),
        HashiRegisteredAsset(HashiAssetKind.THISCHAIN, HashiBridgeContract.TBCD_ASSET_ID, 18, null, null),
    )
    val statuses = mutableMapOf<String, HashiRequestStatusValue>()
    val approved = mutableMapOf<String, HashiApprovedRequest>()
    val incoming = mutableMapOf<String, ByteArray>()
    val locked = mutableMapOf<String, BigInteger>()
    var transferable: BigInteger = BigInteger.TEN.pow(24)
    var xorTransferable: BigInteger = BigInteger.TEN.pow(24)
    var fee: BigInteger = BigInteger.TEN.pow(18)
    var dryRun: HashiDryRunResult = HashiDryRunResult.Ok
    var submission: SoraSubmission = SoraSubmission.Included("0x" + "bb".repeat(32))
    var journal: SoraSubmission? = null
    var journalTakesSubmissions = true
    var submitInterruption: Throwable? = null
    var outcomeReads = 0
    var requestHash: ByteArray? = ByteArray(32) { 0x11 }
    val signed = mutableListOf<PreparedSoraTransfer>()
    val submitted = mutableListOf<PreparedSoraTransfer>()
    var onSubmit: () -> Unit = {}

    fun status(hash: ByteArray, status: HashiRequestStatus, raw: String = "0x%02x".format(status.ordinal)) {
        statuses[EthHex.encode(hash)] = HashiRequestStatusValue(status, raw)
    }

    override suspend fun availability() = HashiAvailability(blocks, 142, 1000L, null)
    override suspend fun registeredAssets() = registered.toList()
    override suspend fun approvedRequest(requestHash: ByteArray) = approved[EthHex.encode(requestHash)]
    override suspend fun requestStatus(requestHash: ByteArray) = statuses[EthHex.encode(requestHash)]
    override suspend fun incomingRequestHash(ethTxHash: ByteArray) = incoming[EthHex.encode(ethTxHash)]
    override suspend fun lockedAssets(assetId: ByteArray) = locked[EthHex.encode(assetId)] ?: BigInteger.TEN.pow(30)
    /** A test can change an asset's denomination factor. */
    val factors = mutableMapOf<String, BigInteger>()
    override suspend fun denominationFactor(assetId: String): BigInteger =
        factors[assetId] ?: if (assetId == HashiBridgeContract.TBCD_ASSET_ID) BigInteger.TEN.pow(38) else BigInteger.ONE
    override suspend fun transferable(account: SoraAccount, assetId: String) =
        if (assetId == HashiBridgeContract.XOR_ASSET_ID) xorTransferable else transferable
    override suspend fun transferFee(account: SoraAccount, assetId: String, to: ByteArray, amount: BigInteger) = fee
    override suspend fun signTransfer(account: SoraAccount, assetId: String, to: ByteArray, amount: BigInteger) =
        PreparedSoraTransfer("0x" + "ee".repeat(32), "0x1234", Any()).also { signed += it }
    override suspend fun dryRun(prepared: PreparedSoraTransfer) = dryRun
    override suspend fun submit(prepared: PreparedSoraTransfer, reviewedFee: BigInteger): SoraSubmission {
        onSubmit()
        submitted += prepared
        // Like the wallet's journal: it has the transaction from the moment it is handed over.
        if (journalTakesSubmissions && journal == null && submission !is SoraSubmission.NotSent) journal = SoraSubmission.Pending
        // The app stopping (or the screen's scope ending) in the middle of the submission.
        submitInterruption?.let { throw it }
        return submission
    }
    override suspend fun submissionOutcome(wallet: String, extrinsicHash: String): SoraSubmission? {
        outcomeReads += 1
        return journal
    }
    override suspend fun requestHashOf(blockHash: String, extrinsicHash: String) = requestHash
}

internal class FakeEthereum : HashiEthereumGateway {
    val balances = mutableMapOf<String, BigInteger>()
    val tokenBalances = mutableMapOf<String, BigInteger>()
    var allowance: BigInteger = BigInteger.ZERO

    /** Answers of a node that is a block behind: given, in order, before [allowance]. */
    val staleAllowances = ArrayDeque<BigInteger>()
    var allowanceReads = 0
    val sidechainTokens = mutableMapOf(HashiBridgeContract.XOR_ASSET_ID to XOR_TOKEN)
    val decimals = mutableMapOf(EthHex.encode(XOR_TOKEN) to 18)
    val accepted = mutableSetOf(EthHex.encode(USDT_TOKEN))
    val used = mutableSetOf<String>()
    val withCode = mutableSetOf<String>()
    var pendingNonce: BigInteger = BigInteger.valueOf(5)
    var latestNonce: BigInteger = BigInteger.valueOf(5)
    var revert: String? = null
    var baseFee: BigInteger = BigInteger.valueOf(10_000_000_000)
    var priority: BigInteger = BigInteger.valueOf(1_000_000_000)
    val sent = mutableListOf<String>()
    var sendFailure: Exception? = null
    var onSend: (String) -> Unit = {}
    val receipts = mutableMapOf<String, EthReceipt>()

    override suspend fun balance(address: ByteArray) = balances[EthHex.encode(address)] ?: BigInteger.TEN.pow(20)
    override suspend fun tokenBalance(token: ByteArray, owner: ByteArray) =
        tokenBalances[EthHex.encode(token) + EthHex.encode(owner)] ?: BigInteger.TEN.pow(30)
    override suspend fun allowance(token: ByteArray, owner: ByteArray, spender: ByteArray): BigInteger {
        allowanceReads += 1
        return staleAllowances.removeFirstOrNull() ?: allowance
    }
    override suspend fun decimals(token: ByteArray) = decimals.getValue(EthHex.encode(token))
    override suspend fun sidechainToken(assetId: ByteArray) = sidechainTokens[EthHex.encode(assetId)]
    override suspend fun sidechainAssetOfToken(token: ByteArray): ByteArray =
        sidechainTokens.entries.firstOrNull { it.value.contentEquals(token) }?.key?.let(EthHex::decode) ?: ByteArray(32)
    override suspend fun isAcceptedEthToken(token: ByteArray) = EthHex.encode(token) in accepted
    /** Runs inside the next used() read (a test makes something happen while it is out). */
    var onIsUsed: (suspend () -> Unit)? = null
    override suspend fun isUsed(contract: ByteArray, txHash: ByteArray): Boolean {
        onIsUsed?.invoke()
        val key = EthHex.encode(contract) + EthHex.encode(txHash)
        return key in used || key in usedInNewBlocks
    }

    /** Claims paid in blocks that are not final yet (a reorganisation can still undo them). */
    val usedInNewBlocks = mutableSetOf<String>()

    /**
     * Claims (contract + request hash) the chain has NOT paid, whatever receipt a node shows for
     * them: a lagging node's receipt from a block that was dropped.
     */
    val notPaidOnChain = mutableSetOf<String>()

    /**
     * used() at the finalized block: marked [used], or paid by a successful claim receipt in a
     * finalized block (the bridge's withdrawal event for the request, or a VAL mint by the VAL
     * master), unless the test says the chain did not keep it.
     */
    override suspend fun isUsedFinalized(contract: ByteArray, txHash: ByteArray): Boolean {
        val key = EthHex.encode(contract) + EthHex.encode(txHash)
        if (key in used) return true
        if (key in notPaidOnChain) return false
        val isVal = EthAddress.equal(contract, HashiBridgeContract.valMaster)
        return receipts.values.any { receipt ->
            receipt.status == 1 && receipt.blockNumber <= finalizedBlock && receipt.logs.any { log ->
                if (isVal) {
                    EthAddress.equal(log.address, HashiBridgeContract.valToken)
                } else {
                    EthAddress.equal(log.address, HashiBridgeContract.bridge) &&
                        log.topics.firstOrNull()?.contentEquals(HashiReceiptProof.WITHDRAWAL_TOPIC) == true &&
                        log.data.contentEquals(txHash)
                }
            }
        }
    }
    override suspend fun hasNoCode(address: ByteArray) = EthHex.encode(address) !in withCode
    /** Answers of the next pendingNonce reads, before [pendingNonce] (endpoints that disagree). */
    val pendingNonceAnswers = ArrayDeque<BigInteger>()
    override suspend fun pendingNonce(address: ByteArray) = pendingNonceAnswers.removeFirstOrNull() ?: pendingNonce
    override suspend fun latestNonce(address: ByteArray) = latestNonce

    /** The newest block no reorganisation can undo. Receipts of [confirm] are in block 100: final unless a test says otherwise. */
    var finalizedBlock: BigInteger = BigInteger.valueOf(1_000_000)
    override suspend fun finalizedBlock() = finalizedBlock

    /** The account's count at the finalized block; follows [latestNonce] unless a test holds it back. */
    var finalizedNonce: BigInteger? = null

    /** Runs inside the next finalizedNonce() read (the chain moves on while it is out). */
    var onFinalizedNonce: (() -> Unit)? = null
    override suspend fun finalizedNonce(address: ByteArray): BigInteger {
        onFinalizedNonce?.let { onFinalizedNonce = null; it() }
        return finalizedNonce ?: latestNonce
    }

    /** Blocks (hash, see [blockHashAt]) the chain dropped: a lagging node still serves receipts from them. */
    val orphanedBlocks = mutableSetOf<String>()
    override suspend fun isCanonical(blockNumber: BigInteger, blockHash: ByteArray) = EthHex.encode(blockHash) !in orphanedBlocks

    /** The hash the fake gives the block at [block] (one block per height). */
    fun blockHashAt(block: Long): ByteArray = EthHex.toFixed(BigInteger.valueOf(block), 32)
    /** Gas the node estimates per call; a test can raise it (a token whose transfer costs more). */
    var gasEstimate: (ByteArray) -> BigInteger = { data ->
        when (EthHex.encode(data.copyOfRange(0, 4))) {
            EthHex.encode(EthAbi.selector("approve(address,uint256)")) -> BigInteger.valueOf(40_000)
            EthHex.encode(EthAbi.selector("sendERC20ToSidechain(bytes32,uint256,address)")) -> BigInteger.valueOf(50_000)
            EthHex.encode(EthAbi.selector("sendEthToSidechain(bytes32)")) -> BigInteger.valueOf(25_000)
            else -> BigInteger.valueOf(100_000)
        }
    }

    override suspend fun estimateGas(from: ByteArray, to: ByteArray, data: ByteArray, value: BigInteger): BigInteger {
        revert?.let { throw EthCallRevertedException(it, "execution reverted: $it") }
        return gasEstimate(data)
    }
    override suspend fun baseFee() = baseFee
    override suspend fun priorityFee() = priority
    override suspend fun send(raw: ByteArray, hash: ByteArray) {
        onSend(EthHex.encode(raw))
        sendFailure?.let { throw it }
        if (EthHex.encode(raw) !in sent) pendingNonce = pendingNonce.add(BigInteger.ONE)
        sent += EthHex.encode(raw)
    }
    override suspend fun receipt(hash: ByteArray) = receipts[EthHex.encode(hash)]

    /** Hashes another endpoint still has pending (not mined). */
    val pendingElsewhere = mutableSetOf<String>()

    override suspend fun lookupEverywhere(hash: ByteArray): EthTransactionLookup {
        val key = EthHex.encode(hash)
        receipts[key]?.let { return EthTransactionLookup.Mined(it.status) }
        return if (key in pendingElsewhere) EthTransactionLookup.Pending else EthTransactionLookup.Unknown
    }

    fun used(contract: ByteArray, txHash: ByteArray) {
        used += EthHex.encode(contract) + EthHex.encode(txHash)
    }

    fun confirm(hash: String, logs: List<EthLog>, status: Int = 1, block: Long = 100) {
        receipts[hash] = EthReceipt(status, BigInteger.valueOf(block), BigInteger.valueOf(50_000), logs, EthHex.decode(hash), blockHashAt(block))
    }

    fun failNextSends(error: Exception = IOException("timeout")) {
        sendFailure = error
    }
}

internal object Logs {
    fun withdrawal(txHash: ByteArray) = EthLog(HashiBridgeContract.bridge, listOf(HashiReceiptProof.WITHDRAWAL_TOPIC), txHash)

    fun deposit(destination: ByteArray, amount: BigInteger, token: ByteArray) = EthLog(
        HashiBridgeContract.bridge,
        listOf(HashiReceiptProof.DEPOSIT_TOPIC),
        destination + EthAbi.uintWord(amount) + ByteArray(12) + token + ByteArray(32),
    )

    fun valMint(to: ByteArray, amount: BigInteger) = EthLog(
        HashiBridgeContract.valToken,
        listOf(HashiReceiptProof.TRANSFER_TOPIC, ByteArray(32), ByteArray(12) + to),
        EthAbi.uintWord(amount),
    )
}

internal class FakeAccounts(var address: String? = TestEthAccount.ADDRESS) : HashiEthereumAccounts {
    var derivations = 0
    val keysHandedOut = mutableListOf<ByteArray>()

    /** Runs before each key is handed out; a test can hold a signature here. */
    var beforeKey: (suspend () -> Unit)? = null

    override suspend fun address(account: SoraAccount) = address

    /** SORA accounts (SS58) that were removed from the phone. */
    val removed = mutableSetOf<String>()
    override suspend fun hasWallet(wallet: String) = wallet !in removed

    override suspend fun <T> withPrivateKey(account: SoraAccount, expectedAddress: String, block: (ByteArray) -> T): T {
        beforeKey?.invoke()
        derivations += 1
        check(expectedAddress == address) { "HASHI_ETHEREUM_ACCOUNT_MISMATCH" }
        val key = TestEthAccount.privateKey.copyOf()
        keysHandedOut += key
        try {
            return block(key)
        } finally {
            key.fill(0)
        }
    }
}

internal class InMemoryStore : HashiTransferStore {
    private val state = MutableStateFlow<Map<String, HashiTransferRecord>>(emptyMap())
    private val addresses = mutableMapOf<String, String>()
    val history = mutableListOf<HashiTransferRecord>()

    override suspend fun transfers(wallet: String) = state.value.values.filter { it.wallet == wallet }.sortedByDescending { it.createdAt }
    override fun observe(wallet: String): Flow<List<HashiTransferRecord>> = state.map { all -> all.values.filter { it.wallet == wallet } }
    override suspend fun get(wallet: String, id: String) = state.value[id]?.takeIf { it.wallet == wallet }
    override suspend fun openTransfers() = state.value.values.filterNot { it.state.isFinal }
    override suspend fun allTransfers() = state.value.values.toList()
    override suspend fun put(record: HashiTransferRecord) {
        history += record
        state.value = state.value + (record.id to record)
    }
    override suspend fun ethereumAddress(wallet: String) = addresses[wallet]
    override suspend fun putEthereumAddress(wallet: String, address: String) {
        addresses[wallet] = address
    }
}

/** "Try again" as the transfer's page does it: the cost is quoted and shown, then confirmed. */
internal suspend fun HashiBridgeService.retryConfirmed(account: SoraAccount, id: String): HashiTransferRecord =
    if (checkNotNull(transfer(account.substrateAddress, id)).direction == HashiDirection.SORA_TO_ETHEREUM) {
        sendClaim(account, id, quoteClaim(account, id))
    } else {
        continueConfirmed(account, id, waitForConfirmation = true)
    }

/** "Continue on Ethereum" as the page does it: quoted, shown, confirmed. */
internal suspend fun HashiBridgeService.continueConfirmed(account: SoraAccount, id: String, waitForConfirmation: Boolean): HashiTransferRecord =
    continueIncoming(account, id, quoteContinueIncoming(account, id), waitForConfirmation)

/** "Speed up" as the page does it: quoted, shown, confirmed. */
internal suspend fun HashiBridgeService.speedUpConfirmed(account: SoraAccount, id: String): HashiTransferRecord =
    speedUp(account, id, quoteSpeedUp(account, id))

/** The most a signed step can cost in gas. */
internal val HashiEthStep.maximumCostOfAllAttempts: BigInteger
    get() = attempts.maxOf { BigInteger(it.maxFeePerGas).multiply(BigInteger(gasLimit)) }
