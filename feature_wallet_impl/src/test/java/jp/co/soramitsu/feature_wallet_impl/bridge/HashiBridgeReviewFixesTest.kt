package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiAssetKind
import jp.co.soramitsu.common.hashi.HashiBridgeCalls
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRegisteredAsset
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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

    @Test
    fun `duplicate registrations cannot resolve into a quote`() = runBlocking {
        val service = appStart()
        sora.registered.add(sora.registered.single { it.assetId == USDT_ID })
        assertFalse(service.isRegistered(USDT_ID))
        assertNull(service.resolveAsset(USDT_ID))
    }

    @Test
    fun `a changed registration kind blocks deposits and legacy records still decode`() = runBlocking {
        val service = appStart()
        val id = HashiBridgeContract.VAL_ASSET_ID
        val quote = service.quoteIncoming(testAccount, id, BigDecimal.ONE)
        val original = sora.registered.single { it.assetId == id }
        val replacement = HashiRegisteredAsset(HashiAssetKind.SIDECHAIN, id, 18, HashiBridgeContract.valToken, 18)
        // The token, decimals, amount and admission are identical. Only the kind changed.
        ethereum.accepted += EthHex.encode(HashiBridgeContract.valToken)
        sora.registered.remove(original)
        sora.registered.add(replacement)
        assertEquals(HashiRefusal.Reason.NOT_BRIDGEABLE, refusal { service.startIncoming(testAccount, quote, "VAL") }?.reason)
        val saved = store.transfers(testAccount.substrateAddress).single()
        assertEquals(HashiAssetKind.SIDECHAIN_OWNED, saved.assetKind)
        assertTrue(ethereum.sent.isEmpty())
        assertEquals(HashiRefusal.Reason.NOT_BRIDGEABLE, refusal { appStart().quoteContinueIncoming(testAccount, saved.id) }?.reason)

        val codec = HashiTransferRecord.serializer()
        val encoded = Json.encodeToJsonElement(codec, saved).jsonObject
        assertEquals(saved, Json.decodeFromJsonElement(codec, encoded))
        val legacy = Json.decodeFromJsonElement(codec, JsonObject(encoded - "assetKind"))
        assertNull(legacy.assetKind)
        sora.registered.remove(replacement)
        sora.registered.add(original)
        store.put(legacy)
        assertTrue(appStart().quoteContinueIncoming(testAccount, legacy.id).needsApprove)
    }

    @Test
    fun `incoming Max quotes the largest whole TBCD deposit at the current denomination`() = runBlocking {
        val service = appStart()
        val id = HashiBridgeContract.TBCD_ASSET_ID
        val token = ByteArray(20) { 0x12 }
        ethereum.sidechainTokens[id] = token
        ethereum.decimals[EthHex.encode(token)] = 18
        val asset = checkNotNull(service.resolveAsset(id))
        val factor = BigInteger.TEN.pow(38)
        ethereum.tokenBalances[EthHex.encode(token) + EthHex.encode(TestEthAccount.address)] = factor.add(BigInteger.ONE)
        val maximum = service.maximumIncoming(testAccount, asset, TestEthAccount.ADDRESS)
        assertEquals(factor, maximum)
        assertEquals(BigInteger.ONE, service.quoteIncoming(testAccount, id, BigDecimal(maximum, 18)).soraAmount)
        sora.factors[id] = factor.shiftLeft(1)
        assertEquals(BigInteger.ZERO, service.maximumIncoming(testAccount, asset, TestEthAccount.ADDRESS))
    }

    @Test
    fun `incoming Max reserves native gas before finding the largest deposit`() = runBlocking {
        val service = appStart()
        val asset = checkNotNull(service.resolveAsset(HashiBridgeContract.ETH_ASSET_ID))
        val reserve = service.etherDepositReserve(testAccount)
        ethereum.balances[EthHex.encode(TestEthAccount.address)] = reserve.add(BigInteger.ONE)
        assertEquals(BigInteger.ONE, service.maximumIncoming(testAccount, asset, TestEthAccount.ADDRESS))
        ethereum.balances[EthHex.encode(TestEthAccount.address)] = reserve.subtract(BigInteger.ONE)
        assertEquals(BigInteger.ZERO, service.maximumIncoming(testAccount, asset, TestEthAccount.ADDRESS))
    }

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

        // The saved nonce no longer the one its bytes were signed at: a "replacement" at it would
        // be a second deposit beside the first.
        store.put(deposit.withStep(step.copy(nonce = step.nonceValue.add(BigInteger.ONE).toString())))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.quoteSpeedUp(testAccount, deposit.id) }?.detail)
        // Or a gas limit too low to run (the replacement would take the fee and do nothing).
        store.put(deposit.withStep(step.copy(gasLimit = "21000")))
        assertEquals("STEP_NOT_OF_TRANSFER", refusal { service.quoteSpeedUp(testAccount, deposit.id) }?.detail)
        assertEquals(derivations, accounts.derivations)

        store.put(deposit)
        assertEquals(2, service.speedUp(testAccount, deposit.id, quote).step(HashiEthIntent.DEPOSIT)!!.attempts.size)
    }

    // --- Second review of the fixes ---------------------------------------------------------------

    @Test
    fun `a deposit's PIN signs no token approval its sheet did not name`() = runBlocking {
        val service = appStart()
        // The sheet: the allowance covers the deposit, so only the deposit is named.
        ethereum.allowance = million
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        assertFalse(quote.needsApprove)
        // The allowance is taken back before the PIN.
        ethereum.allowance = BigInteger.ZERO
        assertEquals(HashiRefusal.Reason.COST_CHANGED, refusal { service.startIncoming(testAccount, quote, "USDT") }?.reason)
        assertEquals("nothing was signed", 0, accounts.derivations)
        assertTrue(ethereum.sent.isEmpty())

        // The sheet shown again names the approval; that one may be signed.
        val record = store.transfers(testAccount.substrateAddress).single()
        val steps = service.quoteContinueIncoming(testAccount, record.id)
        assertTrue(steps.needsApprove)
        val continued = service.continueIncoming(testAccount, record.id, steps, waitForConfirmation = false)
        assertEquals(HashiEthStepState.BROADCAST, continued.step(HashiEthIntent.APPROVE)!!.state)
    }

    @Test
    fun `a deposit's PIN signs the approval its sheet named once, not again after it was taken back`() = runBlocking {
        val service = appStart()
        // Allowance reads in order: the sheet's, the run's first, the monitor's (another wallet's
        // approval shows for a moment, so the unsent approval is taken back), the run's next.
        ethereum.staleAllowances.addAll(listOf(BigInteger.ZERO, BigInteger.ZERO, million, BigInteger.ZERO))
        ethereum.allowance = BigInteger.ZERO
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        assertTrue(quote.needsApprove && !quote.needsApproveZero)
        // The approval's first send gets no answer.
        ethereum.failNextSends(IOException("connection lost"))
        val result = runCatching { service.startIncoming(testAccount, quote, "USDT") }
        ethereum.sendFailure = null
        assertEquals("one approval for one PIN", 1, accounts.derivations)
        assertEquals(HashiRefusal.Reason.COST_CHANGED, (result.exceptionOrNull() as? HashiRefusal)?.reason)
    }

    @Test
    fun `a speed-up whose receipt is from a dropped block does not hide the attempt that was mined`() = runBlocking {
        val service = appStart()
        val deposit = service.broadcastDeposit()
        val faster = service.speedUpConfirmed(testAccount, deposit.id)
        val (first, second) = faster.step(HashiEthIntent.DEPOSIT)!!.attempts
        // A lagging node shows the speed-up in a block the chain dropped; the chain kept the first.
        ethereum.confirm(second.hash, listOf(Logs.deposit(destination, million, USDT_TOKEN)), block = 100)
        ethereum.orphanedBlocks += EthHex.encode(ethereum.blockHashAt(100))
        ethereum.confirm(first.hash, listOf(Logs.deposit(destination, million, USDT_TOKEN)), block = 101)
        service.refreshOpen()
        assertEquals(HashiTransferState.WAITING_SORA, saved(deposit.id).state)
        assertEquals(first.hash, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.confirmedHash)
    }

    @Test
    fun `a deposit's PIN signs no reset to 0 its sheet did not name`() = runBlocking {
        val service = appStart()
        // The sheet: no allowance, so one approval and the deposit.
        ethereum.allowance = BigInteger.ZERO
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        assertTrue(quote.needsApprove && !quote.needsApproveZero)
        // A smaller allowance appears before the PIN: it would need a reset to 0 first.
        ethereum.allowance = BigInteger.TEN
        assertEquals(HashiRefusal.Reason.COST_CHANGED, refusal { service.startIncoming(testAccount, quote, "USDT") }?.reason)
        assertEquals(0, accounts.derivations)
        assertTrue(ethereum.sent.isEmpty())
    }

    @Test
    fun `a deposit's PIN signs no reset to 0 after its grant`() = runBlocking {
        val service = appStart()
        // The sheet: a smaller allowance is left, so a reset to 0, the approval and the deposit.
        ethereum.allowance = BigInteger.ONE
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        assertTrue(quote.needsApprove && quote.needsApproveZero)
        // Someone else resets it before the PIN: the run reads 0 and signs the grant first.
        ethereum.staleAllowances.add(BigInteger.ZERO)
        // The grant is mined; afterwards the allowance reads as 1 again (another wallet on the
        // same phrase, or a node that is behind). A reset now would undo the grant.
        ethereum.onSend = { _ -> ethereum.confirm(store.history.last().ethSteps.last().latest.hash, emptyList()) }
        assertEquals(HashiRefusal.Reason.COST_CHANGED, refusal { service.startIncoming(testAccount, quote, "USDT") }?.reason)
        assertEquals("only the grant was signed", 1, accounts.derivations)
        assertEquals(1, ethereum.sent.size)
        val record = store.transfers(testAccount.substrateAddress).single()
        assertEquals(listOf(HashiEthIntent.APPROVE), record.ethSteps.map { it.intent })
    }

    @Test
    fun `a speed-up whose transfer cannot be read back after signing sends nothing`() = runBlocking {
        // Reads of the saved transfer fail once its new signature is made (the file went away or
        // stopped decoding): the speed-up is never rebuilt from the copy read before signing.
        var signed = false
        val vanishing = object : HashiTransferStore by store {
            override suspend fun get(wallet: String, id: String) = if (signed) null else store.get(wallet, id)
        }
        val service = HashiBridgeService(
            sora, ethereum, accounts, vanishing, { clock }, { "t${++ids}" }, pollIntervalMillis = 0, backgroundMonitoring = false,
        )
        val deposit = service.broadcastDeposit()
        val sentBefore = ethereum.sent.toList()
        val quote = service.quoteSpeedUp(testAccount, deposit.id)
        accounts.beforeKey = { signed = true }
        assertEquals(HashiRefusal.Reason.NOT_READY, refusal { service.speedUp(testAccount, deposit.id, quote) }?.reason)
        signed = false
        assertEquals(sentBefore, ethereum.sent)
        assertEquals(1, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.attempts.size)
    }

    @Test
    fun `a receipt from a block the chain dropped never moves a deposit on`() = runBlocking {
        val service = appStart()
        val deposit = service.broadcastDeposit()
        val hash = deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash
        // A lagging node serves the receipt from block 100, at a height that is final by now; the
        // chain kept another block at that height.
        ethereum.confirm(hash, listOf(Logs.deposit(destination, million, USDT_TOKEN)), block = 100)
        ethereum.orphanedBlocks += EthHex.encode(ethereum.blockHashAt(100))
        service.refreshOpen()
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, saved(deposit.id).state)
        assertEquals(HashiEthStepState.BROADCAST, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.state)

        // The same for a failure: not "failed", no "Try again".
        ethereum.confirm(hash, emptyList(), status = 0, block = 100)
        service.refreshOpen()
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, saved(deposit.id).state)

        // In the block the chain kept: on its way to SORA.
        ethereum.confirm(hash, listOf(Logs.deposit(destination, million, USDT_TOKEN)), block = 101)
        service.refreshOpen()
        assertEquals(HashiTransferState.WAITING_SORA, saved(deposit.id).state)
    }

    // --- The payout is the one the sheet showed (A-h) ---------------------------------------------

    @Test
    fun `a replacement token with the same decimals invalidates an outgoing quote before signing`() = runBlocking {
        val service = appStart()
        val quote = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient)
        val original = sora.registered.single { it.assetId == USDT_ID }
        sora.registered.remove(original)
        sora.registered.add(HashiRegisteredAsset(original.kind, USDT_ID, 18, ByteArray(20) { 0x12 }, 6))
        assertEquals(HashiRefusal.Reason.NOT_BRIDGEABLE, refusal { service.sendOutgoing(testAccount, quote, "USDT") }?.reason)
        assertTrue(sora.signed.isEmpty())
        assertTrue(sora.submitted.isEmpty())
    }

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
