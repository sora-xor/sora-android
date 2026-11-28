package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What one Ethereum node says about the newest blocks can be undone by a reorganisation. The
 * bridge concludes "failed", "replaced", "received" and "already received" only from blocks
 * Ethereum has finalized, so it never offers to sign a deposit a second time while the first can
 * still come back, and never takes the Claim button away for a payment that did not stay.
 */
class HashiBridgeFinalityTest {

    private val sora = FakeSora()
    private val ethereum = FakeEthereum()
    private val accounts = FakeAccounts()
    private val store = InMemoryStore()
    private var clock = 1_000_000L
    private var ids = 0

    private fun appStart() = HashiBridgeService(
        sora, ethereum, accounts, store, { clock }, { "t${++ids}" }, pollIntervalMillis = 0, backgroundMonitoring = false,
    )

    private val recipient = "0x94b3c5Fc67b0c63beFCC74D7Afcd333baa697B2A"
    private val requestHash = ByteArray(32) { 0x11 }
    private val destination: ByteArray get() = testAccount.substrateAddress.toAccountId()
    private val amount = BigInteger.valueOf(1_000_000)

    private suspend fun saved(id: String) = checkNotNull(store.get(testAccount.substrateAddress, id))

    private fun refusal(block: suspend () -> Unit): HashiRefusal.Reason? =
        runCatching { runBlocking { block() } }.exceptionOrNull().let { (it as? HashiRefusal)?.reason }

    /** A deposit a node took, with no receipt yet. */
    private suspend fun HashiBridgeService.broadcastDeposit(): HashiTransferRecord {
        ethereum.allowance = amount
        ethereum.failNextSends(IOException("connection lost"))
        val unsent = startIncoming(testAccount, quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        ethereum.sendFailure = null
        refreshOpen()
        return saved(unsent.id).also { assertEquals(HashiEthStepState.BROADCAST, it.step(HashiEthIntent.DEPOSIT)!!.state) }
    }

    /** A claim a node took, with no receipt yet. */
    private suspend fun HashiBridgeService.broadcastClaim(): HashiTransferRecord {
        val sent = sendOutgoing(testAccount, quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient), "USDT")
        sora.approved[EthHex.encode(requestHash)] = HashiApprovedRequest(
            currency = HashiCurrency.TokenAddress(USDT_TOKEN),
            amount = amount,
            to = EthHex.decode(recipient),
            from = destination.copyOf(20),
            txHash = requestHash,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        assertEquals(HashiTransferState.READY_TO_CLAIM, refresh(testAccount, sent.id)!!.state)
        return sendClaim(testAccount, sent.id, quoteClaim(testAccount, sent.id)).also {
            assertEquals(HashiEthStepState.BROADCAST, it.step(HashiEthIntent.CLAIM)!!.state)
        }
    }

    // --- Failed and replaced ---------------------------------------------------------------------

    @Test
    fun `a deposit one node shows as reverted in a new block is not offered again, and counts when it succeeds after all`() = runBlocking {
        val service = appStart()
        val deposit = service.broadcastDeposit()
        val hash = deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash
        val derivations = accounts.derivations

        // One node holds a status-0 receipt in block 100; Ethereum has finalized up to block 90.
        ethereum.finalizedBlock = BigInteger.valueOf(90)
        ethereum.confirm(hash, emptyList(), status = 0, block = 100)
        service.refreshOpen()
        val watched = saved(deposit.id)
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, watched.state)
        assertEquals(HashiEthStepState.BROADCAST, watched.step(HashiEthIntent.DEPOSIT)!!.state)
        // No "Try again": a second deposit beside the first could debit the account twice.
        assertEquals(HashiRefusal.Reason.NOT_READY, refusal { service.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false) })
        assertEquals(derivations, accounts.derivations)

        // The block was replaced: on the chain that stays the deposit succeeded.
        ethereum.confirm(hash, listOf(Logs.deposit(destination, amount, USDT_TOKEN)), block = 101)
        ethereum.finalizedBlock = BigInteger.valueOf(200)
        service.refreshOpen()
        assertEquals(HashiTransferState.WAITING_SORA, saved(deposit.id).state)
        assertEquals("one deposit was signed and sent", 1, ethereum.sent.size)
        assertEquals(derivations, accounts.derivations)
    }

    @Test
    fun `a reverted receipt counts once its block is finalized`() = runBlocking {
        val service = appStart()
        val deposit = service.broadcastDeposit()
        ethereum.confirm(deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash, emptyList(), status = 0, block = 100)
        ethereum.finalizedBlock = BigInteger.valueOf(99)
        service.refreshOpen()
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, saved(deposit.id).state)
        ethereum.finalizedBlock = BigInteger.valueOf(100)
        service.refreshOpen()
        assertEquals(HashiTransferState.ETHEREUM_STEP_FAILED, saved(deposit.id).state)
        assertEquals(HashiFailure.ETHEREUM_REVERTED, saved(deposit.id).failure)
    }

    @Test
    fun `a nonce another transaction took counts as taken only once that is finalized`() = runBlocking {
        val service = appStart()
        val claim = service.broadcastClaim()
        val nonce = claim.step(HashiEthIntent.CLAIM)!!.nonceValue
        // A node counts another transaction at the claim's nonce, in a block that is not final.
        ethereum.latestNonce = nonce.add(BigInteger.ONE)
        ethereum.finalizedNonce = nonce
        service.refreshOpen()
        clock += 11 * 60_000
        service.refreshOpen()
        assertEquals("ten minutes alone are not enough", HashiTransferState.CLAIM_SUBMITTED, saved(claim.id).state)
        assertEquals(HashiEthStepState.BROADCAST, saved(claim.id).step(HashiEthIntent.CLAIM)!!.state)

        ethereum.finalizedNonce = nonce.add(BigInteger.ONE)
        service.refreshOpen()
        assertEquals(HashiTransferState.ETHEREUM_STEP_FAILED, saved(claim.id).state)
        assertEquals(HashiFailure.ETHEREUM_REPLACED, saved(claim.id).failure)
    }
}
