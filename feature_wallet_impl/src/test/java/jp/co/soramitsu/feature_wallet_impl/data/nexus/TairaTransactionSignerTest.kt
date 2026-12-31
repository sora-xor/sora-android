package jp.co.soramitsu.feature_wallet_impl.data.nexus

import io.mockk.*
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TairaTransactionSignerTest {
    private val phrase = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    private val credentials = mockk<CredentialsRepository>()
    private val users = mockk<UserRepository>()
    private val wallet = mockk<SoraAccount>()
    private var now = 1_700_000_000_000L
    @Volatile private var requests = 0
    private var waiting: suspend () -> Unit = {}
    private val client = TairaSigningClient(transport = { request ->
        requests++
        waiting()
        val body = Json.parseToJsonElement(checkNotNull(request.body).toString(Charsets.UTF_8)).jsonObject.getValue("payload").jsonObject
        assertFalse(request.body!!.toString(Charsets.UTF_8).contains(phrase))
        assertTrue(request.headers.getValue("X-Iroha-Account").startsWith("0x"))
        val authority = body.getValue("authority").jsonPrimitive.content
        buildJsonObject {
            putJsonObject("intent") { put("payer", "authority"); putJsonObject("value") { put("charge_limits", JsonArray(emptyList())); put("gas_limit", JsonNull) } }
            put("components", JsonArray(emptyList())); put("capacities", JsonArray(emptyList()))
            putJsonObject("observation") { put("ledger_time_ms", now); put("next_block_height", 3); put("route_dataspace_id", 0) }
            putJsonObject("decision") { put("status", "accepted"); putJsonObject("value") { put("program_revision", JsonNull); putJsonObject("debit_source") { put("kind", "account"); put("value", authority) } } }
        }.toString().toByteArray()
    }, now = { now })
    private fun request(algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519): NexusTransferSigningRequest {
        val derived = IrohaKeyDerivation.derive(phrase, NexusNetworks.taira, algorithm = algorithm)
        return try {
            NexusTransferSigningRequest(NexusNetworks.taira, NetworkAccountLocal("wallet", "taira", TairaTransferCodec.hex(derived.publicKey),
                derived.address, derived.derivationPath, 1, true), derived.address, TairaTestnetContract.XOR_ASSET_DEFINITION_ID, "1")
        } finally { derived.destroy() }
    }
    private var policy = TairaSigningPolicy(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1))
    private fun signer(): TairaTransactionSigner {
        every { wallet.substrateAddress } returns "wallet"
        coEvery { users.getSoraAccount("wallet") } returns wallet
        coEvery { credentials.retrieveMnemonic(wallet) } returns phrase
        coEvery { credentials.isExplicitWatchOnly(wallet) } returns false
        return TairaTransactionSigner(credentials, users, client, TairaSigningPolicySource { policy }) { now }
    }
    @Test fun `secp256k1 account can quote and sign to either admitted key`() = runBlocking {
        val signer = signer()
        val secp = request(NexusKeyAlgorithm.SECP256K1)
        for (request in listOf(secp, secp.copy(recipient = request().recipient), request().copy(recipient = secp.recipient))) {
            val quote = signer.quote(request)
            val signed = signer.sign(request, quote)
            assertEquals(64, signed.transactionHash.length)
        }
        assertEquals(3, requests)
    }

    @Test fun `denied signing algorithms and mismatched paths cannot authenticate fee requests`() = runBlocking {
        val signer = signer()
        val secp = request(NexusKeyAlgorithm.SECP256K1)
        val denied = request(NexusKeyAlgorithm.ML_DSA_65)
        for (invalid in listOf(denied, secp.copy(recipient = denied.recipient),
            secp.copy(account = secp.account.copy(derivationPath = NexusNetworks.taira.derivationPath)))) {
            assertTrue(runCatching { signer.quote(invalid) }.isFailure)
        }
        assertEquals(0, requests)
    }
    @Test fun `admitted ML-DSA keys sign and authenticate mixed transfers and policy changes invalidate review`() = runBlocking {
        val signer = signer()
        val ed = request()
        policy = TairaSigningPolicy(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87))
        for (key in listOf(NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) {
            val ml = request(key)
            for (transfer in listOf(ml, ed.copy(recipient = ml.recipient), ml.copy(recipient = ed.recipient))) {
                val quote = signer.quote(transfer)
                val signed = signer.sign(transfer, quote)
                assertEquals(64, signed.transactionHash.length)
                // The transaction carries the sender's key and never the recipient's.
                assertEquals(transfer.account == ml.account, signed.noritoBytes.size > key.publicKeyBytes)
            }
        }
        assertEquals(6, requests)
        val ml = request(NexusKeyAlgorithm.ML_DSA_87)
        val outstanding = signer.quote(ml)
        policy = TairaSigningPolicy(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65))
        assertEquals(TairaSigningPolicy.DENIED, runCatching { signer.quote(ml) }.exceptionOrNull()?.message)
        assertTrue(runCatching { signer.sign(ml, outstanding) }.isFailure)
        assertEquals(7, requests)
    }

    @Test fun `requoted draft is stable and can be signed only once`() = runBlocking {
        val signer = signer(); val request = request()
        val quote = signer.quote(request)
        now += 1_000
        assertEquals(quote, signer.quote(request))
        assertEquals("0", quote.fee)
        val signed = signer.sign(request, quote)
        assertEquals(64, signed.transactionHash.length)
        assertTrue(signed.noritoBytes.size > 100)
        // It lives 100 s from its draft, not from the quote that was signed.
        assertEquals(now - 1_000 + 100_000, signed.expiresAtMillis)
        assertEquals(2, requests)
        assertTrue(runCatching { signer.sign(request, quote) }.isFailure)
    }
    @Test fun `signing never waits for another draft's quote`() = runBlocking {
        val signer = signer(); val request = request(); val other = request.copy(amount = "2")
        val quote = signer.quote(request)
        val answer = CompletableDeferred<Unit>()
        waiting = { answer.await() }
        val asked = launch(Dispatchers.Default) { signer.quote(other) }
        while (requests < 2) yield()
        // The network has not answered for the other draft, and this one is signed all the same.
        assertEquals(64, withTimeout(5_000) { signer.sign(request, quote) }.transactionHash.length)
        answer.complete(Unit)
        asked.join()
    }
    @Test fun `a quote that comes back after its draft was signed does not bring it back`() = runBlocking {
        val signer = signer(); val request = request()
        val quote = signer.quote(request)
        val answer = CompletableDeferred<Unit>()
        waiting = { answer.await() }
        val late = async(Dispatchers.Default) { runCatching { signer.quote(request) } }
        while (requests < 2) yield()
        signer.sign(request, quote)
        answer.complete(Unit)
        assertEquals("TAIRA_QUOTE_MISSING", late.await().exceptionOrNull()?.message)
        assertTrue(runCatching { signer.sign(request, quote) }.isFailure)
    }
    @Test fun `a draft that was never quoted is not kept and a quoted one is`() = runBlocking {
        val signer = signer(); val request = request()
        waiting = { error("TAIRA_HTTP_503") }
        assertTrue(runCatching { signer.quote(request) }.isFailure)
        waiting = {}
        now += 30_000
        val quote = signer.quote(request)
        // A later quote that fails leaves the quoted draft as it is.
        waiting = { error("TAIRA_HTTP_503") }
        assertTrue(runCatching { signer.quote(request) }.isFailure)
        val signed = signer.sign(request, quote)
        // Its time began with the quote that worked.
        assertEquals(now + 100_000, signed.expiresAtMillis)
    }
    @Test fun `changed amount expired quote and production cannot sign`() = runBlocking {
        val signer = signer(); val request = request(); val quote = signer.quote(request)
        assertFalse(signer.isQualifiedFor(NexusNetworks.minamoto))
        assertTrue(runCatching { signer.sign(request.copy(amount = "2"), quote) }.isFailure)
        now += 80_000
        assertTrue(runCatching { signer.sign(request, quote) }.isFailure)
        assertTrue(runCatching { signer.quote(request.copy(network = NexusNetworks.minamoto)) }.isFailure)
    }
    @Test fun `watch only wallet cannot authenticate fee request`() = runBlocking {
        val signer = signer(); coEvery { credentials.isExplicitWatchOnly(wallet) } returns true
        assertTrue(runCatching { signer.quote(request()) }.isFailure)
        assertEquals(0, requests)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
}
