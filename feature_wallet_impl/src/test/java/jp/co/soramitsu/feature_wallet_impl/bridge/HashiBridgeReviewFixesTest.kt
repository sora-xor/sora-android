package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiBridgeCalls
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The defects the independent reviews of 2026-11-27 found in the bridge's service, one test each. */
class HashiBridgeReviewFixesTest {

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
    private val million = BigInteger.valueOf(1_000_000)

    private suspend fun saved(id: String) = checkNotNull(store.get(testAccount.substrateAddress, id))

    private fun refusal(block: suspend () -> Unit): HashiRefusal? =
        runCatching { runBlocking { block() } }.exceptionOrNull() as? HashiRefusal

    private fun approve(amount: BigInteger = million, currency: HashiCurrency = HashiCurrency.TokenAddress(USDT_TOKEN)) {
        sora.approved[EthHex.encode(requestHash)] = HashiApprovedRequest(
            currency = currency,
            amount = amount,
            to = EthHex.decode(recipient),
            from = destination.copyOf(20),
            txHash = requestHash,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
    }

    private suspend fun HashiBridgeService.readyToClaim(): HashiTransferRecord {
        val sent = sendOutgoing(testAccount, quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient), "USDT")
        approve()
        return refresh(testAccount, sent.id)!!.also { assertEquals(HashiTransferState.READY_TO_CLAIM, it.state) }
    }

    /** A deposit a node took, with no receipt yet. */
    private suspend fun HashiBridgeService.broadcastDeposit(): HashiTransferRecord {
        ethereum.allowance = million
        ethereum.failNextSends(IOException("connection lost"))
        val unsent = startIncoming(testAccount, quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        ethereum.sendFailure = null
        refreshOpen()
        return saved(unsent.id).also { assertEquals(HashiEthStepState.BROADCAST, it.step(HashiEthIntent.DEPOSIT)!!.state) }
    }

    // --- Speed up signs only what the transfer means (I-B) ----------------------------------------

    @Test
    fun `speed up refuses a saved claim whose destination or call data is not the transfer's`() = runBlocking {
        val service = appStart()
        val ready = service.readyToClaim()
        val claim = service.sendClaim(testAccount, ready.id, service.quoteClaim(testAccount, ready.id))
        val step = claim.step(HashiEthIntent.CLAIM)!!
        // The sheet was made from the transfer as it is.
        val quote = service.quoteSpeedUp(testAccount, claim.id)
        val derivations = accounts.derivations

        // The saved step now names another contract (a damaged or altered file).
        val elsewhere = "0x" + "be".repeat(20)
        store.put(claim.withStep(step.copy(to = elsewhere)))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.quoteSpeedUp(testAccount, claim.id) }?.detail)
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.speedUp(testAccount, claim.id, quote) }?.detail)

        // Or other call data, or Ether attached.
        store.put(claim.withStep(step.copy(data = step.data.dropLast(2) + "ff")))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.speedUp(testAccount, claim.id, quote) }?.detail)
        store.put(claim.withStep(step.copy(value = "1000000000000000000")))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.speedUp(testAccount, claim.id, quote) }?.detail)
        assertEquals("nothing was signed", derivations, accounts.derivations)

        // The step as it was saved is still sped up.
        store.put(claim)
        val faster = service.speedUp(testAccount, claim.id, quote)
        assertEquals(2, faster.step(HashiEthIntent.CLAIM)!!.attempts.size)
    }

    @Test
    fun `speed up refuses a saved deposit or approval that is not this transfer's`() = runBlocking {
        val service = appStart()
        val deposit = service.broadcastDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!
        val quote = service.quoteSpeedUp(testAccount, deposit.id)
        val derivations = accounts.derivations

        // The same call with another SORA destination.
        val other = HashiBridgeCalls.sendErc20ToSidechain(ByteArray(32) { 0x77 }, million, USDT_TOKEN)
        store.put(deposit.withStep(step.copy(data = EthHex.encode(other))))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.speedUp(testAccount, deposit.id, quote) }?.detail)
        // An approval for another spender, saved under the deposit's place.
        val approval = HashiBridgeCalls.approve(EthHex.decode("0x" + "be".repeat(20)), million)
        store.put(deposit.withStep(step.copy(to = EthHex.encode(USDT_TOKEN), data = EthHex.encode(approval))))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.quoteSpeedUp(testAccount, deposit.id) }?.detail)
        assertEquals(derivations, accounts.derivations)

        store.put(deposit)
        assertEquals(2, service.speedUp(testAccount, deposit.id, quote).step(HashiEthIntent.DEPOSIT)!!.attempts.size)
    }

    // --- The payout is the one the sheet showed (A-h) ---------------------------------------------

    @Test
    fun `a withdrawal is not signed when the payout its sheet showed changed before the PIN`() = runBlocking {
        val service = appStart()
        val quote = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient)
        assertEquals(million, quote.ethAmount)
        // The token's denomination changes while the sheet is open.
        sora.factors[USDT_ID] = BigInteger.TEN
        assertEquals(HashiRefusal.Reason.PAYOUT_CHANGED, refusal { service.sendOutgoing(testAccount, quote, "USDT") }?.reason)
        assertTrue("nothing was signed", sora.signed.isEmpty())
        assertTrue(sora.submitted.isEmpty())
        assertTrue(store.transfers(testAccount.substrateAddress).isEmpty())

        // The form shows the new payout, and that one can be confirmed.
        val again = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient)
        assertEquals(million.multiply(BigInteger.TEN), again.ethAmount)
        service.sendOutgoing(testAccount, again, "USDT")
        assertEquals(1, sora.submitted.size)
    }

    // --- No claim while the bridge holds the request (I-M) ----------------------------------------

    @Test
    fun `a withdrawal the bridge froze or marked broken after it was ready is not claimed`() = runBlocking {
        val service = appStart()
        val ready = service.readyToClaim()
        val quote = service.quoteClaim(testAccount, ready.id)

        // The page still shows "ready" (its saved state is older than the chain).
        sora.status(requestHash, HashiRequestStatus.FROZEN)
        assertEquals(HashiTransferState.READY_TO_CLAIM, saved(ready.id).state)
        assertEquals("REQUEST_FROZEN", refusal { service.quoteClaim(testAccount, ready.id) }?.detail)
        assertEquals("REQUEST_FROZEN", refusal { service.sendClaim(testAccount, ready.id, quote) }?.detail)
        sora.status(requestHash, HashiRequestStatus.BROKEN)
        assertEquals("REQUEST_BROKEN", refusal { service.sendClaim(testAccount, ready.id, quote) }?.detail)
        assertEquals("nothing was signed", 0, accounts.derivations)
        assertTrue(ethereum.sent.isEmpty())

        // Approved again: the same sheet is taken.
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        assertEquals(HashiTransferState.CLAIM_SUBMITTED, service.sendClaim(testAccount, ready.id, quote).state)
    }

    // --- An Ether deposit is priced as it will be signed (A-q) ------------------------------------

    @Test
    fun `an Ether deposit is priced with the gas the chain estimates, so its sheet can be confirmed`() = runBlocking {
        val gwei = BigInteger.valueOf(1_000_000_000)
        ethereum.baseFee = gwei
        ethereum.priority = gwei
        // The chain asks more than the fixed 26,093 the sheet used to be priced with.
        ethereum.gasEstimate = { BigInteger.valueOf(40_000) }
        val service = appStart()
        val quote = service.quoteIncoming(testAccount, HashiBridgeContract.ETH_ASSET_ID, BigDecimal("0.01"))
        val expected = jp.co.soramitsu.common.hashi.HashiEthereumPolicy.fees(gwei, gwei, BigInteger.valueOf(40_000)).maximumCost
        assertEquals(expected, quote.gasCostEstimate)
        // Max leaves twice that in the account.
        assertEquals(expected.shiftLeft(1), service.etherDepositReserve(testAccount))

        ethereum.onSend = { _ ->
            val step = store.history.last().ethSteps.last()
            ethereum.confirm(step.latest.hash, listOf(Logs.deposit(destination, BigInteger.TEN.pow(16), ByteArray(20))))
        }
        // Confirmed once, signed within what the sheet showed: no "the cost went up".
        val record = service.startIncoming(testAccount, quote, "ETH")
        val deposit = record.step(HashiEthIntent.DEPOSIT)!!
        assertEquals(HashiEthStepState.CONFIRMED, deposit.state)
        assertNull(record.refusal)
        assertTrue(deposit.maximumCostOfAllAttempts <= expected)

        // Only when the estimate cannot be read does the fixed figure stand in.
        ethereum.gasEstimate = { throw IOException("down") }
        assertEquals(
            jp.co.soramitsu.common.hashi.HashiEthereumPolicy.fees(gwei, gwei, HashiBridgeContract.GAS_SEND_ETH_TO_SIDECHAIN).maximumCost,
            appStart().quoteIncoming(testAccount, HashiBridgeContract.ETH_ASSET_ID, BigDecimal("0.01")).gasCostEstimate,
        )
    }

    // --- Robustness -------------------------------------------------------------------------------

    @Test
    fun `too little Ether to price a step is said as that, not as a failed read`() = runBlocking {
        val service = appStart()
        val ready = service.readyToClaim()
        ethereum.gasEstimate = {
            throw jp.co.soramitsu.common.hashi.HashiRpcErrorException(-32000, "insufficient funds for gas * price + value", null)
        }
        assertEquals(HashiRefusal.Reason.INSUFFICIENT_ETH_FOR_GAS, refusal { service.quoteClaim(testAccount, ready.id) }?.reason)
        // Any other answer of the node is still an error of the read, never a made-up reason.
        ethereum.gasEstimate = { throw jp.co.soramitsu.common.hashi.HashiRpcErrorException(-32000, "header not found", null) }
        assertNull(refusal { service.quoteClaim(testAccount, ready.id) })
        assertNotNull(runCatching { service.quoteClaim(testAccount, ready.id) }.exceptionOrNull())
    }

    /** The chain id inside a signed EIP-1559 transaction (`0x02 || rlp([chainId, …])`). */
    private fun chainIdOf(rawHex: String): BigInteger {
        val raw = EthHex.decode(rawHex)
        assertEquals(2, raw[0].toInt())
        val list = raw[1].toInt() and 0xff
        val first = 2 + (if (list > 0xf7) list - 0xf7 else 0)
        val head = raw[first].toInt() and 0xff
        return if (head < 0x80) BigInteger.valueOf(head.toLong()) else BigInteger(1, raw.copyOfRange(first + 1, first + 1 + (head - 0x80)))
    }

    @Test
    fun `a debug build's stand-in chains get transactions that are not valid on Ethereum mainnet`() = runBlocking {
        // The real service signs for mainnet, as before.
        val real = appStart()
        val ready = real.readyToClaim()
        val claim = real.sendClaim(testAccount, ready.id, real.quoteClaim(testAccount, ready.id))
        assertEquals(BigInteger.ONE, chainIdOf(claim.step(HashiEthIntent.CLAIM)!!.latest.raw))
        assertFalse(HashiBridgeTestChains.STAND_IN_CHAIN_ID == HashiBridgeContract.ETHEREUM_CHAIN_ID)

        // With the stand-in's chain id, the first signature and a speed-up both carry it.
        val standIn = HashiBridgeService(
            sora, ethereum, accounts, InMemoryStore(), { clock }, { "s${++ids}" }, pollIntervalMillis = 0, backgroundMonitoring = false,
            ethereumChainId = HashiBridgeTestChains.STAND_IN_CHAIN_ID,
        )
        ethereum.allowance = million
        ethereum.latestNonce = ethereum.pendingNonce
        ethereum.failNextSends(IOException("connection lost"))
        val deposit = standIn.startIncoming(testAccount, standIn.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        ethereum.sendFailure = null
        val expected = BigInteger.valueOf(HashiBridgeTestChains.STAND_IN_CHAIN_ID)
        assertEquals(expected, chainIdOf(deposit.step(HashiEthIntent.DEPOSIT)!!.latest.raw))
        val faster = standIn.speedUpConfirmed(testAccount, deposit.id)
        assertEquals(2, faster.step(HashiEthIntent.DEPOSIT)!!.attempts.size)
        assertTrue(faster.step(HashiEthIntent.DEPOSIT)!!.attempts.all { chainIdOf(it.raw) == expected })
    }
}
