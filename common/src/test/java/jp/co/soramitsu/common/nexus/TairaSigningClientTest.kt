package jp.co.soramitsu.common.nexus

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TairaSigningClientTest {
    private val key = ByteArray(32) { 1 }
    private val authority = IrohaAddressCodec.encode(key, 369)
    private val recipient = IrohaAddressCodec.encode(ByteArray(32) { 2 }, 369)
    private fun draft() = TairaSigningClient.Draft(authority, recipient, key, "1", 100, 7)
    private fun quote(authority: String = this.authority) = buildJsonObject {
        putJsonObject("intent") { put("payer", "authority"); putJsonObject("value") { put("charge_limits", JsonArray(emptyList())); put("gas_limit", JsonNull) } }
        put("components", JsonArray(emptyList())); put("capacities", JsonArray(emptyList()))
        putJsonObject("observation") { put("ledger_time_ms", 100); put("next_block_height", 3); put("route_dataspace_id", 0) }
        putJsonObject("decision") { put("status", "accepted"); putJsonObject("value") { put("program_revision", JsonNull); putJsonObject("debit_source") { put("kind", "account"); put("value", authority) } } }
    }
    @Test fun `authenticated empty charge limits means exactly zero fee`() {
        val result = TairaSigningClient.decodeQuote(quote().toString().toByteArray(), draft())
        assertEquals("0", result.total)
        assertEquals(TairaTransferCodec.hex(TairaTransferCodec.signingMessage(result.payload)), result.identity)
        assertThrows(IllegalStateException::class.java) { TairaSigningClient.decodeQuote(quote("different").toString().toByteArray(), draft()) }
    }
    @Test fun `a priced quote becomes the payload the release writes`() {
        val root = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/taira-transfers.json")).readText()).jsonObject
        val reference = root.getValue("transfers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "ml-dsa-to-ed25519" }
        fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
        val sender = reference.getValue("sender").jsonObject
        val draft = TairaSigningClient.Draft(sender.text("taira"), reference.getValue("recipient").jsonObject.text("taira"),
            TairaTransferCodec.unhex(sender.text("public_key_hex")), reference.text("amount"),
            reference.text("creation_time_ms").toLong(), reference.text("nonce").toLong())
        val maximum = reference.getValue("fees").jsonArray.single().jsonObject.text("maximum")
        val fees = JsonArray(listOf(buildJsonObject {
            putJsonObject("kind") { put("kind", "nexus"); put("value", JsonNull) }
            put("asset_definition_id", TairaTestnetContract.XOR_ASSET_DEFINITION_ID)
            put("max_amount", maximum)
        }))
        val priced = JsonObject(quote(draft.authority) + mapOf(
            "components" to fees,
            "intent" to buildJsonObject {
                put("payer", "authority")
                putJsonObject("value") { put("charge_limits", fees); put("gas_limit", JsonNull) }
            },
        ))
        val result = TairaSigningClient.decodeQuote(priced.toString().toByteArray(), draft)
        assertEquals(maximum, result.total)
        assertEquals(reference.text("payload_hex"), TairaTransferCodec.hex(result.payload))
        assertEquals(reference.text("payload_hash_hex"), result.identity)
        assertEquals(reference.text("transaction_hash_hex"), TairaTransferCodec.transactionHash(result.payload))
        val mismatched = JsonObject(priced + ("components" to JsonArray(emptyList())))
        assertThrows(IllegalStateException::class.java) {
            TairaSigningClient.decodeQuote(mismatched.toString().toByteArray(), draft)
        }
    }

    @Test fun `a draft names current Taira accounts a key can own`() {
        // The layout before 2026-12-11, which Minamoto still has.
        val retired = "test" + IrohaAddressCodec.encode(key, 753).removePrefix("sora")
        for (address in listOf(retired, "authority", "", IrohaAddressCodec.encode(key, 753))) {
            assertThrows(IrohaAddressCodec.AddressException::class.java) { TairaSigningClient.Draft(address, recipient, key, "1", 100, 7) }
            assertThrows(IrohaAddressCodec.AddressException::class.java) { TairaSigningClient.Draft(authority, address, key, "1", 100, 7) }
        }
        val vectors = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/account-ids.json")).readText()).jsonObject
        val multisig = vectors.getValue("positive").jsonArray.map { it.jsonObject }
            .first { it.getValue("class").jsonPrimitive.content == "multisig" }
            .getValue("i105").jsonObject.getValue("test").jsonPrimitive.content
        val error = assertThrows(IllegalStateException::class.java) { TairaSigningClient.Draft(authority, multisig, key, "1", 100, 7) }
        assertEquals(TairaSigningPolicy.DENIED, error.message)
    }

    @Test fun `a fee request shows the key of the account and is never sent for another`() = runBlocking {
        val seed = ByteArray(32) { 5 }
        val owner = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        var sent: TairaSigningClient.Request? = null
        val client = TairaSigningClient(transport = { sent = it; quote(IrohaAddressCodec.encode(owner, 369)).toString().toByteArray() }, now = { 100 })
        val own = TairaSigningClient.Draft(IrohaAddressCodec.encode(owner, 369), recipient, owner, "1", 100, 7)
        client.quote(own) { TairaTransferCodec.sign(seed, it) }
        val request = checkNotNull(sent)
        assertEquals("0x" + NexusAccountId.of(owner), request.headers["X-Iroha-Account"])
        assertEquals(java.util.Base64.getEncoder().encodeToString(owner), request.headers["X-Iroha-Public-Key"])
        val message = TairaSigningClient.authMessage(checkNotNull(request.body), 100, request.headers.getValue("X-Iroha-Nonce"))
        assertTrue(TairaTransferCodec.verify(owner, message, java.util.Base64.getDecoder().decode(request.headers.getValue("X-Iroha-Signature"))))
        sent = null
        val error = runCatching { client.quote(draft().copy(authorityKey = owner)) { TairaTransferCodec.sign(seed, it) } }.exceptionOrNull()
        assertEquals("TAIRA_AUTH_KEY_MISMATCH", error?.message)
        assertNull(sent)
    }

    @Test fun `quote rejects unknown fee policy fields and stale draft`() {
        val changed = JsonObject(quote() + ("unreviewed" to JsonPrimitive(true)))
        assertThrows(IllegalStateException::class.java) { TairaSigningClient.decodeQuote(changed.toString().toByteArray(), draft()) }
        assertThrows(IllegalStateException::class.java) { draft().requireFresh(80_100) }
    }
    @Test fun `HTTPS checkpoint binds fresh challenge network height and exact explorer block`() = runBlocking {
        var calls = 0
        val client = TairaSigningClient(transport = { request ->
            calls++
            if (calls == 1) {
                assertEquals("/v1/bridge/finality/attestation/latest", request.path)
                buildJsonObject { putJsonObject("body") {
                    put("challenge", request.headers.getValue("X-Iroha-Finality-Challenge").uppercase())
                    put("network_id", TairaTestnetContract.NETWORK_LITERAL); put("genesis_block_hash", TairaTestnetContract.NETWORK_LITERAL)
                    put("observed_at_unix_ms", 100)
                    putJsonObject("status") { put("applied_height", 3); put("committed_height", 4) }
                } }.toString().toByteArray()
            } else {
                assertEquals("/v1/explorer/blocks/3", request.path)
                buildJsonObject { put("height", 3); put("hash", TairaTestnetContract.NETWORK_LITERAL) }.toString().toByteArray()
            }
        }, now = { 100 })
        assertEquals(3, client.checkpoint().height)
        assertEquals(2, calls)
    }
    private fun latestBlocks(vararg heights: Int) = buildJsonObject {
        putJsonArray("items") { heights.forEach { height -> addJsonObject { put("height", height); put("hash", TairaTestnetContract.NETWORK_LITERAL) } } }
        put("next_cursor", "older")
    }.toString().toByteArray()
    @Test fun `checkpoint answers from the node's latest block while it cannot attest its tip`() = runBlocking {
        for (status in listOf(409, 503)) {
            val paths = mutableListOf<String>()
            val client = TairaSigningClient(transport = { request ->
                paths += request.path
                if (request.path.startsWith("/v1/bridge/")) throw TairaHttpStatusException(status)
                latestBlocks(12471)
            })
            assertEquals(12471, client.checkpoint().height)
            assertEquals(listOf("/v1/bridge/finality/attestation/latest", "/v1/explorer/blocks?limit=1"), paths)
        }
    }
    @Test fun `other attestation failures are not answered from the block list`() {
        var calls = 0
        val client = TairaSigningClient(transport = { calls++; throw TairaHttpStatusException(500) })
        val error = assertThrows(TairaHttpStatusException::class.java) { runBlocking { client.checkpoint() } }
        assertEquals("TAIRA_HTTP_500", error.message)
        assertEquals(1, calls)
    }
    @Test fun `latest block answer must hold exactly one valid block`() {
        for (answer in listOf(
            latestBlocks(),
            latestBlocks(5, 4),
            latestBlocks(0),
            buildJsonObject { putJsonArray("items") { addJsonObject { put("height", 5); put("hash", "not-a-hash") } } }.toString().toByteArray(),
        )) {
            val client = TairaSigningClient(transport = { request ->
                if (request.path.startsWith("/v1/bridge/")) throw TairaHttpStatusException(409)
                answer
            })
            assertThrows(IllegalStateException::class.java) { runBlocking { client.checkpoint() } }
        }
    }
    @Test fun `checkpoint rejects challenge replay before block lookup`() {
        var calls = 0
        val client = TairaSigningClient(transport = {
            calls++
            """{"body":{"challenge":"old","network_id":"${TairaTestnetContract.NETWORK_LITERAL}","genesis_block_hash":"${TairaTestnetContract.NETWORK_LITERAL}"}}""".toByteArray()
        })
        assertThrows(IllegalStateException::class.java) { runBlocking { client.checkpoint() } }
        assertEquals(1, calls)
    }
}
