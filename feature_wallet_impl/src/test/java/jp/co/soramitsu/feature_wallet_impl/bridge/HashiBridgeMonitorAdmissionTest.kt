package jp.co.soramitsu.feature_wallet_impl.bridge

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiBlock
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.common.hashi.HashiRpcErrorException
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The monitor sends the saved bytes of a deposit (or of its approval) only while the bridge would
 * still take what they do. A deposit signed while the bridge was open must not reach Ethereum
 * days later, after a restart, while SORA would no longer credit it.
 */
class HashiBridgeMonitorAdmissionTest {

    private val sora = FakeSora()
    private val ethereum = FakeEthereum()
    private val accounts = FakeAccounts()
    private val store = InMemoryStore()
    private var clock = 1_000_000L
    private var ids = 0

    /** A service as a fresh app start has it: the saved transfers and nothing in memory. */
    private fun appStart() = HashiBridgeService(
        sora, ethereum, accounts, store, { clock }, { "t${++ids}" }, pollIntervalMillis = 0, backgroundMonitoring = false,
    )

    private suspend fun saved(id: String) = checkNotNull(store.get(testAccount.substrateAddress, id))

    /** A deposit whose signed bytes are saved and reached no node: the app stopped right there. */
    private suspend fun signedUnsentDeposit(): HashiTransferRecord {
        ethereum.allowance = BigInteger.valueOf(1_000_000)
        ethereum.failNextSends(IOException("connection lost"))
        val service = appStart()
        val record = service.startIncoming(testAccount, service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        assertEquals(HashiEthStepState.SIGNED, record.step(HashiEthIntent.DEPOSIT)!!.state)
        assertTrue(ethereum.sent.isEmpty())
        ethereum.sendFailure = null
        return record
    }

    /** A deposit a node took, with no receipt yet. */
    private suspend fun broadcastDeposit(): HashiTransferRecord {
        ethereum.allowance = BigInteger.valueOf(1_000_000)
        val service = appStart()
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        val record = service.beginIncomingForTest(quote)
        assertEquals(HashiEthStepState.BROADCAST, record.step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(1, ethereum.sent.size)
        return record
    }

    /** Started and signed without waiting for the receipt (the wait would poll for a quarter of an hour). */
    private suspend fun HashiBridgeService.beginIncomingForTest(quote: IncomingQuote): HashiTransferRecord {
        ethereum.failNextSends(IOException("connection lost"))
        val unsent = startIncoming(testAccount, quote, "USDT")
        ethereum.sendFailure = null
        // The first pass of the monitor delivers the saved bytes while the bridge is open.
        refreshOpen()
        return saved(unsent.id)
    }

    @Test
    fun `a deposit signed before a stop is not sent while the bridge is paused, and comes back to the person`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!

        // Days later the guardians have stopped the bridge. The app starts and the monitor runs.
        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        val restarted = appStart()
        assertTrue(restarted.refreshOpen())
        assertTrue("nothing reaches Ethereum while SORA would not credit it", ethereum.sent.isEmpty())
        val back = saved(deposit.id)
        // No node has the bytes: they are taken back. Not failed: the deposit waits for the
        // person again, and its page says why.
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, back.state)
        assertEquals(HashiEthStepState.REPLACED, back.step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(HashiRefusal.Reason.PAUSED.name, back.refusal)
        assertEquals(HashiBlock.GUARDIAN_HALT.name, back.error)
        assertNull(back.failure)
        // So the account's other Ethereum steps (a claim, say) are not kept waiting by it.
        assertEquals(0, HashiTransfersInFlight.count(store, setOf(testAccount.substrateAddress)))

        // The bridge opens: nothing goes out on its own.
        sora.blocks = emptySet()
        clock += 61_000
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())

        // The person continues: a new sheet, a new PIN, the same nonce (it is still free).
        val derivations = accounts.derivations
        val again = restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false)
        assertEquals(derivations + 1, accounts.derivations)
        assertEquals(1, ethereum.sent.size)
        assertEquals(step.nonce, again.step(HashiEthIntent.DEPOSIT)!!.nonce)
        assertEquals(HashiEthStepState.BROADCAST, again.step(HashiEthIntent.DEPOSIT)!!.state)
        assertNull(again.refusal)
    }

    @Test
    fun `a deposit a node may still have is held while the bridge is paused and goes out when it opens again`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!
        // The first send's answer was lost, and an endpoint does have the transaction pending.
        ethereum.pendingElsewhere += step.latest.hash

        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        val restarted = appStart()
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        val held = saved(deposit.id)
        // Held, not failed, still open: the step stays, and the page says why.
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, held.state)
        assertEquals(HashiEthStepState.SIGNED, held.step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(HashiRefusal.Reason.PAUSED.name, held.refusal)
        assertEquals(HashiBlock.GUARDIAN_HALT.name, held.error)
        assertNull(held.failure)

        // Looked at again a minute later, still paused: still nothing.
        clock += 61_000
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())

        // The bridge opens: the same bytes go out, nothing is signed again, the note is gone.
        sora.blocks = emptySet()
        clock += 61_000
        val derivations = accounts.derivations
        restarted.refreshOpen()
        assertEquals(listOf(step.latest.raw), ethereum.sent)
        assertEquals(derivations, accounts.derivations)
        val out = saved(deposit.id)
        assertEquals(HashiEthStepState.BROADCAST, out.step(HashiEthIntent.DEPOSIT)!!.state)
        assertNull(out.refusal)
        assertNull(out.error)
    }

    @Test
    fun `a broadcast deposit is not sent again once SORA no longer lists the token or the allowance is gone`() = runBlocking {
        val deposit = broadcastDeposit()
        // A node took it: it is pending there.
        ethereum.pendingElsewhere += deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash
        val restarted = appStart()
        restarted.refreshOpen()
        assertEquals(1, ethereum.sent.size)

        // SORA removed the token's registration: a deposit would be taken and never credited.
        val registration = sora.registered.first { it.assetId == USDT_ID }
        sora.registered.remove(registration)
        clock += 61_000
        restarted.refreshOpen()
        assertEquals("not sent again", 1, ethereum.sent.size)
        assertEquals(HashiRefusal.Reason.NOT_BRIDGEABLE.name, saved(deposit.id).refusal)

        // Registered again, but the allowance was taken back meanwhile: the deposit would revert.
        sora.registered.add(registration)
        ethereum.allowance = BigInteger.ZERO
        clock += 61_000
        restarted.refreshOpen()
        assertEquals(1, ethereum.sent.size)
        assertEquals(HashiRefusal.Reason.NOT_READY.name, saved(deposit.id).refusal)

        // Everything is as the person confirmed it again: the same bytes are sent again.
        ethereum.allowance = BigInteger.valueOf(1_000_000)
        clock += 61_000
        restarted.refreshOpen()
        assertEquals(2, ethereum.sent.size)
        assertEquals(ethereum.sent[0], ethereum.sent[1])
        assertNull(saved(deposit.id).refusal)
    }

    @Test
    fun `a node's refusal of bytes no endpoint has is recorded, so the step can be tried again`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val hash = deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash
        ethereum.failNextSends(HashiRpcErrorException(-32000, "insufficient funds for gas * price + value", null))

        // Another endpoint still has the bytes of the first send pending: the refusal says nothing.
        ethereum.pendingElsewhere += hash
        val restarted = appStart()
        restarted.refreshOpen()
        assertEquals(HashiEthStepState.SIGNED, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, saved(deposit.id).state)

        // No endpoint knows them: the node's refusal is the answer. Before, it was swallowed and
        // the deposit waited for ever, to go out whenever funds came back.
        ethereum.pendingElsewhere.clear()
        restarted.refreshOpen()
        val refused = saved(deposit.id)
        assertEquals(HashiEthStepState.REPLACED, refused.step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(HashiTransferState.ETHEREUM_STEP_FAILED, refused.state)
        assertEquals(HashiFailure.ETHEREUM_REFUSED, refused.failure)
        assertEquals("insufficient funds for gas * price + value", refused.error)
        assertTrue(ethereum.sent.isEmpty())
    }

    @Test
    fun `a claim SORA approved is still delivered while new transfers are paused`() = runBlocking {
        // Claims stay available whatever the bridge's status: their bytes are not held.
        val service = appStart()
        val recipient = "0x94b3c5Fc67b0c63beFCC74D7Afcd333baa697B2A"
        val sent = service.sendOutgoing(testAccount, service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient), "USDT")
        val requestHash = ByteArray(32) { 0x11 }
        sora.approved[EthHex.encode(requestHash)] = HashiApprovedRequest(
            currency = HashiCurrency.TokenAddress(USDT_TOKEN),
            amount = BigInteger.valueOf(1_000_000),
            to = EthHex.decode(recipient),
            from = testAccount.substrateAddress.toAccountId().copyOf(20),
            txHash = requestHash,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        service.refresh(testAccount, sent.id)
        ethereum.failNextSends(IOException("connection lost"))
        val claim = service.sendClaim(testAccount, sent.id, service.quoteClaim(testAccount, sent.id))
        ethereum.sendFailure = null
        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        appStart().refreshOpen()
        assertEquals(listOf(claim.step(HashiEthIntent.CLAIM)!!.latest.raw), ethereum.sent)
    }

    // --- A removed account -----------------------------------------------------------------------

    @Test
    fun `the saved transactions of an account that was removed from the phone are never sent`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!
        // "Forget account": the bridge's file of the account is still there.
        accounts.removed += testAccount.substrateAddress
        val restarted = appStart()
        restarted.refreshOpen()
        clock += 61_000
        restarted.refreshOpen()
        assertTrue("a forgotten account's deposit stays unsent", ethereum.sent.isEmpty())
        // No node has the bytes: they are taken back, so they keep no other account of the same
        // Ethereum address waiting.
        assertEquals(HashiEthStepState.REPLACED, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(0, HashiTransfersInFlight.count(store, setOf(testAccount.substrateAddress)))

        // Imported again: nothing goes out on its own; the person continues with a new sheet and PIN.
        accounts.removed.clear()
        clock += 61_000
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, saved(deposit.id).state)
        val again = restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false)
        assertEquals(1, ethereum.sent.size)
        assertEquals("the same nonce, still free", step.nonce, again.step(HashiEthIntent.DEPOSIT)!!.nonce)
    }

    @Test
    fun `a removed account's bytes a node may have stay as they are, unsent`() = runBlocking {
        val deposit = signedUnsentDeposit()
        ethereum.pendingElsewhere += deposit.step(HashiEthIntent.DEPOSIT)!!.latest.hash
        accounts.removed += testAccount.substrateAddress
        appStart().refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        assertEquals(HashiEthStepState.SIGNED, saved(deposit.id).step(HashiEthIntent.DEPOSIT)!!.state)
    }

    // --- Second review of the fixes ---------------------------------------------------------------

    @Test
    fun `a deposit taken back is signed again only at its own nonce while that one can still be mined`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val nonce = deposit.step(HashiEthIntent.DEPOSIT)!!.nonceValue
        // Taken back while the bridge was paused: the two endpoints that answered did not have it.
        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        val restarted = appStart()
        restarted.refreshOpen()
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, saved(deposit.id).state)
        sora.blocks = emptySet()

        // Something is pending at the deposit's nonce now (the first bytes on the endpoint that did
        // not answer, say): a deposit at the next nonce could be mined beside it.
        ethereum.pendingNonce = nonce.add(BigInteger.ONE)
        val derivations = accounts.derivations
        val refused = runCatching { restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false) }.exceptionOrNull()
        assertEquals("DEPOSIT_NONCE_NOT_FINAL", (refused as? HashiRefusal)?.detail)
        assertEquals("nothing was signed", derivations, accounts.derivations)
        assertTrue(ethereum.sent.isEmpty())

        // Mined, but in a block that can still be replaced: still not.
        ethereum.latestNonce = nonce.add(BigInteger.ONE)
        ethereum.finalizedNonce = nonce
        assertEquals(
            "DEPOSIT_NONCE_NOT_FINAL",
            (runCatching { restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false) }.exceptionOrNull() as? HashiRefusal)?.detail,
        )
        assertEquals(derivations, accounts.derivations)

        // The nonce went to another transaction for good, and ours is nowhere: a new nonce is safe.
        ethereum.finalizedNonce = nonce.add(BigInteger.ONE)
        val again = restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false)
        assertEquals(nonce.add(BigInteger.ONE), again.step(HashiEthIntent.DEPOSIT)!!.nonceValue)
        assertEquals(1, ethereum.sent.size)
    }

    @Test
    fun `a deposit signed again in place of refused bytes still finds the first bytes if they are mined after all`() = runBlocking {
        val service = appStart()
        ethereum.allowance = BigInteger.valueOf(1_000_000)
        // The node refuses the deposit (too little Ether for the gas at that moment).
        ethereum.failNextSends(HashiRpcErrorException(-32000, "insufficient funds for gas * price + value", null))
        val refused = service.startIncoming(testAccount, service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        ethereum.sendFailure = null
        val first = refused.step(HashiEthIntent.DEPOSIT)!!
        assertEquals(HashiTransferState.ETHEREUM_STEP_FAILED, refused.state)

        // Try again at the same nonce with other fees: refused too.
        ethereum.baseFee = ethereum.baseFee.add(BigInteger.ONE)
        ethereum.failNextSends(HashiRpcErrorException(-32000, "insufficient funds for gas * price + value", null))
        val second = service.continueConfirmed(testAccount, refused.id, waitForConfirmation = false)
        ethereum.sendFailure = null
        val replaced = second.step(HashiEthIntent.DEPOSIT)!!
        assertEquals(first.nonce, replaced.nonce)
        assertTrue("signed anew", replaced.latest.hash != first.latest.hash)
        assertEquals("the first bytes are still looked up", listOf(first.latest.hash), replaced.superseded.map { it.hash })

        // The first bytes reached a node after all and are mined (final): the nonce is spent by them.
        ethereum.confirm(first.latest.hash, listOf(Logs.deposit(testAccount.substrateAddress.toAccountId(), BigInteger.valueOf(1_000_000), USDT_TOKEN)))
        ethereum.latestNonce = first.nonceValue.add(BigInteger.ONE)
        ethereum.pendingNonce = ethereum.latestNonce
        val derivations = accounts.derivations
        // The monitor finds them on its own (the step was closed by the refusal) and settles the
        // transfer with the first bytes: on its way to SORA, nothing to try again.
        service.refreshOpen()
        assertEquals(HashiTransferState.WAITING_SORA, saved(refused.id).state)
        assertEquals(first.latest.hash, saved(refused.id).step(HashiEthIntent.DEPOSIT)!!.confirmedHash)
        assertTrue(runCatching { service.continueConfirmed(testAccount, refused.id, waitForConfirmation = false) }.isFailure)
        assertEquals("no second deposit", derivations, accounts.derivations)
    }

    @Test
    fun `a saved claim is held, never taken back, while SORA's status of its request is not known`() = runBlocking {
        val service = appStart()
        val recipient = "0x94b3c5Fc67b0c63beFCC74D7Afcd333baa697B2A"
        val sent = service.sendOutgoing(testAccount, service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient), "USDT")
        val requestHash = ByteArray(32) { 0x11 }
        sora.approved[EthHex.encode(requestHash)] = HashiApprovedRequest(
            currency = HashiCurrency.TokenAddress(USDT_TOKEN),
            amount = BigInteger.valueOf(1_000_000),
            to = EthHex.decode(recipient),
            from = testAccount.substrateAddress.toAccountId().copyOf(20),
            txHash = requestHash,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        service.refresh(testAccount, sent.id)
        ethereum.failNextSends(IOException("connection lost"))
        val claim = service.sendClaim(testAccount, sent.id, service.quoteClaim(testAccount, sent.id))
        ethereum.sendFailure = null
        // A lagging SORA node has no status for the request yet; no Ethereum node has the bytes.
        sora.statuses.remove(EthHex.encode(requestHash))
        val restarted = appStart()
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        assertEquals("held, not taken back", HashiEthStepState.SIGNED, saved(sent.id).step(HashiEthIntent.CLAIM)!!.state)
        // The status shows again: the same bytes go out, without a new PIN.
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        clock += 61_000
        restarted.refreshOpen()
        assertEquals(listOf(claim.step(HashiEthIntent.CLAIM)!!.latest.raw), ethereum.sent)
    }

    @Test
    fun `a deposit is not signed at a new nonce when the first one was mined while the count was read`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!
        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        val restarted = appStart()
        restarted.refreshOpen()
        sora.blocks = emptySet()
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, saved(deposit.id).state)
        // The nonce is spent and final by the time it is read, by the first deposit itself, mined
        // while the app was suspended between its reads.
        ethereum.latestNonce = step.nonceValue.add(BigInteger.ONE)
        ethereum.pendingNonce = ethereum.latestNonce
        ethereum.onFinalizedNonce = {
            ethereum.confirm(step.latest.hash, listOf(Logs.deposit(testAccount.substrateAddress.toAccountId(), BigInteger.valueOf(1_000_000), USDT_TOKEN)))
        }
        val derivations = accounts.derivations
        val refused = runCatching { restarted.continueConfirmed(testAccount, deposit.id, waitForConfirmation = false) }.exceptionOrNull()
        assertEquals("ATTEMPT_MINED_OR_PENDING", (refused as? HashiRefusal)?.detail)
        assertEquals(derivations, accounts.derivations)
        assertTrue(ethereum.sent.isEmpty())
    }

    @Test
    fun `bytes are not taken back when the bridge's state could not be read`() = runBlocking {
        val deposit = signedUnsentDeposit()
        val step = deposit.step(HashiEthIntent.DEPOSIT)!!
        // A timeout reading SORA: whether the bridge is open is not known.
        sora.blocks = setOf(HashiBlock.READ_FAILED)
        val restarted = appStart()
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        val held = saved(deposit.id)
        assertEquals("held, not taken back", HashiEthStepState.SIGNED, held.step(HashiEthIntent.DEPOSIT)!!.state)
        assertEquals(HashiTransferState.DEPOSIT_SUBMITTED, held.state)

        // SORA reads again: the same bytes go out, without a new PIN.
        sora.blocks = emptySet()
        clock += 61_000
        val derivations = accounts.derivations
        restarted.refreshOpen()
        assertEquals(listOf(step.latest.raw), ethereum.sent)
        assertEquals(derivations, accounts.derivations)
    }

    @Test
    fun `a saved approval the allowance no longer asks for is not sent`() = runBlocking {
        // The approval is signed and saved; the app stopped before sending it.
        ethereum.allowance = BigInteger.ZERO
        ethereum.failNextSends(IOException("connection lost"))
        val service = appStart()
        val record = service.startIncoming(testAccount, service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE), "USDT")
        ethereum.sendFailure = null
        assertEquals(HashiEthStepState.SIGNED, record.step(HashiEthIntent.APPROVE)!!.state)
        assertTrue(ethereum.sent.isEmpty())

        // Meanwhile another wallet of this Ethereum account approved enough.
        ethereum.allowance = BigInteger.valueOf(1_000_000)
        val restarted = appStart()
        restarted.refreshOpen()
        assertTrue("an approval nobody needs is not sent", ethereum.sent.isEmpty())
        val back = saved(record.id)
        assertEquals(HashiEthStepState.REPLACED, back.step(HashiEthIntent.APPROVE)!!.state)
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, back.state)
        assertEquals("APPROVAL_NOT_NEEDED", back.error)

        // Continuing deposits at once.
        val deposited = restarted.continueConfirmed(testAccount, record.id, waitForConfirmation = false)
        assertEquals(HashiEthStepState.BROADCAST, deposited.step(HashiEthIntent.DEPOSIT)!!.state)
    }

    @Test
    fun `a saved claim is not delivered while SORA has the request frozen, and goes out once it is approved again`() = runBlocking {
        val service = appStart()
        val recipient = "0x94b3c5Fc67b0c63beFCC74D7Afcd333baa697B2A"
        val sent = service.sendOutgoing(testAccount, service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient), "USDT")
        val requestHash = ByteArray(32) { 0x11 }
        sora.approved[EthHex.encode(requestHash)] = HashiApprovedRequest(
            currency = HashiCurrency.TokenAddress(USDT_TOKEN),
            amount = BigInteger.valueOf(1_000_000),
            to = EthHex.decode(recipient),
            from = testAccount.substrateAddress.toAccountId().copyOf(20),
            txHash = requestHash,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        service.refresh(testAccount, sent.id)
        ethereum.failNextSends(IOException("connection lost"))
        val claim = service.sendClaim(testAccount, sent.id, service.quoteClaim(testAccount, sent.id))
        ethereum.sendFailure = null

        val nonce = claim.step(HashiEthIntent.CLAIM)!!.nonce
        sora.status(requestHash, HashiRequestStatus.FROZEN)
        // A node may still have the bytes: held, and no speed-up either.
        ethereum.pendingElsewhere += claim.step(HashiEthIntent.CLAIM)!!.latest.hash
        val restarted = appStart()
        restarted.refreshOpen()
        assertTrue("not delivered while frozen", ethereum.sent.isEmpty())
        assertEquals("REQUEST_FROZEN", saved(sent.id).error)
        assertEquals("REQUEST_FROZEN", (runCatching { restarted.quoteSpeedUp(testAccount, sent.id) }.exceptionOrNull() as? HashiRefusal)?.detail)

        // No node has them: taken back, so this Ethereum account's other steps are not kept waiting.
        ethereum.pendingElsewhere.clear()
        clock += 61_000
        restarted.refreshOpen()
        restarted.refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        assertEquals(HashiEthStepState.REPLACED, saved(sent.id).step(HashiEthIntent.CLAIM)!!.state)
        assertEquals(HashiTransferState.PAUSED_BY_BRIDGE, saved(sent.id).state)
        assertEquals(0, HashiTransfersInFlight.count(store, setOf(testAccount.substrateAddress)))

        // Approved again: the claim is the person's to make again, at the same nonce.
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        restarted.refreshOpen()
        assertEquals(HashiTransferState.READY_TO_CLAIM, saved(sent.id).state)
        val again = restarted.sendClaim(testAccount, sent.id, restarted.quoteClaim(testAccount, sent.id))
        assertEquals(1, ethereum.sent.size)
        assertEquals(nonce, again.step(HashiEthIntent.CLAIM)!!.nonce)
    }

    @Test
    fun `a deposit saved before its first step is refreshed without an error`() = runBlocking {
        val service = appStart()
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        // The transfer is saved, the app stops before anything is signed.
        val record = HashiTransferRecord(
            id = "early", wallet = testAccount.substrateAddress, direction = HashiDirection.ETHEREUM_TO_SORA,
            assetId = USDT_ID, symbol = "USDT", soraPrecision = quote.asset.soraPrecision, ethDecimals = quote.asset.ethDecimals,
            ethToken = EthHex.encode(quote.asset.ethToken), soraAmount = quote.soraAmount.toString(), ethAmount = quote.ethAmount.toString(),
            recipient = EthHex.encode(testAccount.substrateAddress.toAccountId()), ethAccount = TestEthAccount.ADDRESS,
            state = HashiTransferState.READY_TO_DEPOSIT, gasBudget = quote.gasCostEstimate.toString(), createdAt = 1, updatedAt = 1,
        )
        store.put(record)
        assertEquals(HashiTransferState.READY_TO_DEPOSIT, service.refresh(testAccount, "early")!!.state)
    }


    @Test
    fun `an account with a signed bridge transaction on its way counts as in flight, a waiting claim does not`() = runBlocking {
        val wallets = setOf(testAccount.substrateAddress)
        assertEquals(0, HashiTransfersInFlight.count(store, wallets))
        val deposit = signedUnsentDeposit()
        assertEquals(1, HashiTransfersInFlight.count(store, wallets))
        assertEquals(0, HashiTransfersInFlight.count(store, setOf("another account")))
        // Settled on Ethereum and waiting for SORA: nothing of the account is on its way any more.
        store.put(
            deposit.copy(
                state = HashiTransferState.WAITING_SORA,
                ethSteps = deposit.ethSteps.map { it.copy(state = HashiEthStepState.CONFIRMED) },
            )
        )
        assertEquals(0, HashiTransfersInFlight.count(store, wallets))
        // A SORA transfer whose result is not known yet.
        store.put(deposit.copy(id = "sora", direction = HashiDirection.SORA_TO_ETHEREUM, state = HashiTransferState.SORA_SUBMITTED, ethSteps = emptyList()))
        assertEquals(1, HashiTransfersInFlight.count(store, wallets))
        store.put(deposit.copy(id = "sora", direction = HashiDirection.SORA_TO_ETHEREUM, state = HashiTransferState.READY_TO_CLAIM, ethSteps = emptyList()))
        assertEquals(0, HashiTransfersInFlight.count(store, wallets))
    }
}
