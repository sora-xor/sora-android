package jp.co.soramitsu.feature_wallet_impl.bridge

import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.Eip1559Transaction
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.ethereum.Rlp
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.xcrypto.hash.keccak256
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A saved payment must have been signed by the transfer's payer, including every earlier attempt. */
class HashiSavedAttemptTest {

    private val sora = FakeSora()
    private val ethereum = FakeEthereum()
    private val accounts = FakeAccounts()
    private val store = InMemoryStore()
    private val units = BigInteger.valueOf(1_000_000)

    private fun restart() = HashiBridgeService(
        sora, ethereum, accounts, store, { 1_000_000L }, { "record" },
        pollIntervalMillis = 0, backgroundMonitoring = false,
    )

    private val service = restart()

    private suspend fun saved() = checkNotNull(store.get(testAccount.substrateAddress, "record"))

    private fun HashiTransferRecord.deposit() = checkNotNull(step(HashiEthIntent.DEPOSIT))

    private suspend fun unsent(): HashiTransferRecord {
        ethereum.allowance = units
        ethereum.failNextSends()
        val quote = service.quoteIncoming(testAccount, USDT_ID, BigDecimal.ONE)
        val record = service.startIncoming(testAccount, quote, "USDT")
        ethereum.sendFailure = null
        assertEquals(HashiEthStepState.SIGNED, record.deposit().state)
        assertTrue(ethereum.sent.isEmpty())
        return record
    }

    private fun signedAttempt(step: HashiEthStep, key: ByteArray): HashiEthAttempt {
        val attempt = step.latest
        val transaction = Eip1559Transaction(
            HashiBridgeContract.ETHEREUM_CHAIN_ID, step.nonceValue, BigInteger(attempt.maxPriorityFeePerGas),
            BigInteger(attempt.maxFeePerGas), BigInteger(step.gasLimit), EthHex.decode(step.to),
            BigInteger(step.value), EthHex.decode(step.data),
        )
        val other = transaction.sign(key)
        assertNotEquals(attempt.hash, other.hashHex)
        return attempt.copy(raw = other.rawHex, hash = other.hashHex)
    }

    /** Another synthetic account signs the identical transaction, including nonce and fees. */
    private fun otherPayer(step: HashiEthStep) = signedAttempt(step, EthHex.toFixed(BigInteger.TWO, 32))

    private suspend fun storeAttempt(record: HashiTransferRecord, attempt: HashiEthAttempt) {
        store.put(record.withStep(record.deposit().copy(attempts = listOf(attempt))))
    }

    private suspend fun expectMismatch(action: suspend () -> Unit) {
        val derivations = accounts.derivations
        val sent = ethereum.sent.toList()
        val error = runCatching { action() }.exceptionOrNull() as? HashiRefusal
        assertEquals("no key handed to the signer", derivations, accounts.derivations)
        assertEquals("nothing sent", sent, ethereum.sent)
        assertEquals(HashiRefusal.Reason.NOT_READY, error?.reason)
        assertEquals("STEP_NOT_OF_TRANSFER", error?.detail)
    }

    @Test
    fun `a zero signature with the right transaction hash is refused before quoting`() = runBlocking {
        val record = unsent()
        val attempt = record.deposit().latest
        val fields = Rlp.readList(EthHex.decode(attempt.raw), 1).take(9).map {
            if (it == null) Rlp.list(emptyList()) else Rlp.bytes(it)
        }
        val raw = byteArrayOf(2) + Rlp.encode(Rlp.list(fields + List(3) { Rlp.scalar(0) }))
        storeAttempt(record, attempt.copy(raw = EthHex.encode(raw), hash = EthHex.encode(raw.keccak256())))
        expectMismatch { service.quoteSpeedUp(testAccount, record.id) }
    }

    @Test
    fun `another payer signing the same transaction does not qualify for speed up`() = runBlocking {
        val record = unsent()
        storeAttempt(record, otherPayer(record.deposit()))
        expectMismatch { service.quoteSpeedUp(testAccount, record.id) }
    }

    @Test
    fun `the reviewed hash must belong to the payer before signing a replacement`() = runBlocking {
        val record = unsent()
        val quote = service.quoteSpeedUp(testAccount, record.id)
        val other = otherPayer(record.deposit())
        storeAttempt(record, other)
        val changed = SpeedUpQuote(quote.intent, quote.nonce, other.hash, quote.fees, quote.confirmationsBefore, quote.claimAmount)
        expectMismatch { service.speedUp(testAccount, record.id, changed) }
    }

    @Test
    fun `confirmation checks older attempts even when the latest hash is unchanged`() = runBlocking {
        val record = unsent()
        val step = record.deposit()
        val quote = service.quoteSpeedUp(testAccount, record.id)
        val other = otherPayer(step)
        store.put(record.withStep(step.copy(attempts = listOf(other, step.latest))))
        expectMismatch { service.speedUp(testAccount, record.id, quote) }
    }

    @Test
    fun `a superseded attempt from another payer blocks the same nonce replacement`() = runBlocking {
        val record = unsent()
        val step = record.deposit()
        val quote = service.quoteSpeedUp(testAccount, record.id)
        store.put(record.withStep(step.copy(superseded = listOf(otherPayer(step)))))
        expectMismatch { service.speedUp(testAccount, record.id, quote) }
    }

    @Test
    fun `a restart never sends a saved payment signed by another account`() = runBlocking {
        val record = unsent()
        storeAttempt(record, otherPayer(record.deposit()))
        val derivations = accounts.derivations
        restart().refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
        assertEquals(derivations, accounts.derivations)
    }

    @Test
    fun `a restart never sends a payment stored under a different hash`() = runBlocking {
        val record = unsent()
        val attempt = record.deposit().latest
        storeAttempt(record, attempt.copy(hash = EthHex.encode(ByteArray(32) { 7 })))
        restart().refreshOpen()
        assertTrue(ethereum.sent.isEmpty())
    }

    private fun receipt(attempt: HashiEthAttempt) {
        val destination = testAccount.substrateAddress.toAccountId()
        ethereum.confirm(attempt.hash, listOf(Logs.deposit(destination, units, USDT_TOKEN)))
    }

    @Test
    fun `a matching deposit event cannot settle an attempt from another payer`() = runBlocking {
        val record = unsent()
        val other = otherPayer(record.deposit())
        storeAttempt(record, other)
        receipt(other)
        restart().refreshOpen()
        assertNull(saved().deposit().confirmedHash)
        assertTrue(ethereum.sent.isEmpty())
    }

    @Test
    fun `a late receipt cannot revive a superseded attempt from another payer`() = runBlocking {
        val record = unsent()
        val step = record.deposit()
        val other = otherPayer(step)
        store.put(record.withStep(step.copy(state = HashiEthStepState.REPLACED, superseded = listOf(other))))
        receipt(other)
        restart().refreshOpen()
        assertNull(saved().deposit().confirmedHash)
        assertTrue(ethereum.sent.isEmpty())
    }

    @Test
    fun `the original payer can replace twice and an earlier valid receipt still counts`() = runBlocking {
        val record = unsent()
        val step = record.deposit()
        val first = service.speedUpConfirmed(testAccount, record.id)
        val faster = first.deposit()
        assertEquals(step.nonce, faster.nonce)
        assertEquals(2, faster.attempts.size)
        assertEquals(listOf(faster.latest.raw), ethereum.sent)
        store.put(first.withStep(faster.copy(superseded = listOf(step.latest), attempts = listOf(faster.latest))))
        val second = service.speedUpConfirmed(testAccount, record.id)
        val fastest = second.deposit()
        assertEquals(3, fastest.everyAttempt.size)
        assertEquals(listOf(faster.latest.raw, fastest.latest.raw), ethereum.sent)
        receipt(step.latest)
        restart().refreshOpen()
        assertEquals(step.latest.hash, saved().deposit().confirmedHash)
        assertEquals(HashiEthStepState.CONFIRMED, saved().deposit().state)
    }

    /** A claim already sent by this payer. The gateway need not retain the peer approvals. */
    private suspend fun watchClaim(changedByte: Int? = null): HashiEthStep {
        val request = ByteArray(32) { 0x11 }
        val recipient = TestEthAccount.ADDRESS
        val quote = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, recipient)
        val record = service.sendOutgoing(testAccount, quote, "USDT")
        sora.approved[EthHex.encode(request)] = HashiApprovedRequest(
            currency = HashiCurrency.TokenAddress(USDT_TOKEN),
            amount = units,
            to = EthHex.decode(recipient),
            from = testAccount.substrateAddress.toAccountId().copyOf(20),
            txHash = request,
            signatures = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 0)),
        )
        sora.status(request, HashiRequestStatus.APPROVALS_READY)
        service.refresh(testAccount, record.id)
        val sent = service.sendClaim(testAccount, record.id, service.quoteClaim(testAccount, record.id))
        val original = checkNotNull(sent.step(HashiEthIntent.CLAIM))
        val claim = if (changedByte == null) original else {
            val data = EthHex.decode(original.data)
            data[changedByte] = (data[changedByte].toInt() xor 1).toByte()
            val changed = original.copy(data = EthHex.encode(data))
            changed.copy(attempts = listOf(signedAttempt(changed, TestEthAccount.privateKey)))
        }
        store.put(sent.withStep(claim))
        sora.approved.clear()
        ethereum.confirm(claim.latest.hash, listOf(Logs.withdrawal(request)))
        restart().refreshOpen()
        return checkNotNull(saved().step(HashiEthIntent.CLAIM))
    }

    @Test
    fun `the payer's signature cannot turn a different contract method into a settled claim`() = runBlocking {
        assertNull(watchClaim(changedByte = 0).confirmedHash)
    }

    @Test
    fun `the payer's signature cannot turn another token into a settled claim`() = runBlocking {
        // Last byte of the token address in the first ABI argument.
        assertNull(watchClaim(changedByte = 4 + 31).confirmedHash)
    }

    @Test
    fun `the original claim can settle after the approved request is no longer available`() = runBlocking {
        val step = watchClaim()
        assertEquals(HashiEthStepState.CONFIRMED, step.state)
        assertEquals(step.latest.hash, step.confirmedHash)
    }
}
