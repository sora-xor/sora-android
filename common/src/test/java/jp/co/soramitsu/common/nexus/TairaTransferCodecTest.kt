package jp.co.soramitsu.common.nexus

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TairaTransferCodecTest {
    @Test fun `hash normalization accepts only the supported exact lengths alphabets and checksum`() {
        fun literal(body: String): String {
            var crc = 0xffff
            for (c in "hash:$body") {
                crc = crc xor (c.code shl 8)
                repeat(8) { crc = ((crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0)) and 0xffff }
            }
            return "hash:$body#" + crc.toString(16).uppercase().padStart(4, '0')
        }
        val body = "0123456789ABCDEF".repeat(4)
        val lower = body.lowercase()
        assertSame(lower, NexusTransactionHash.normalized(lower))
        for (raw in listOf(body, "0x$body", "0X$lower", literal(body))) {
            assertEquals(lower, NexusTransactionHash.normalized(raw))
        }
        for (raw in listOf("0".repeat(64), "0X" + "0".repeat(64), literal("0".repeat(63) + "2"),
            literal(body).replace('#', ':'), body + " ", " " + body, "０" + body.drop(1),
            "ß" + body.drop(1), " ".repeat(100_000))) {
            assertNull(NexusTransactionHash.normalized(raw))
        }
    }

    @Test fun `live canary receipt hash validates its checksum and preserves exact transaction`() {
        val literal = "hash:4A48384AD05A8E1669BAF4CD0ED83773F006F178E486AD421BCF2ABCADD658A1#EC45"
        assertEquals("4a48384ad05a8e1669baf4cd0ed83773f006f178e486ad421bcf2abcadd658a1", NexusTransactionHash.normalized(literal))
        assertNull(NexusTransactionHash.normalized(literal.dropLast(1) + "4"))
        assertNull(NexusTransactionHash.normalized(literal.lowercase()))
        assertEquals(TairaTestnetContract.NETWORK_HEX, NexusTransactionHash.normalized(TairaTestnetContract.NETWORK_LITERAL))
    }

    private fun fixture(name: String) = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/$name.json")).readText()).jsonObject
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun account(address: String) = checkNotNull(IrohaAddressCodec.parse(address, 369).accountId)

    /** Iroha's own SDK fixtures: an Ed25519 and an ML-DSA-65 sender, the second with its whole signed wire. */
    @Test fun `payload hashes and envelope match the release's SDK fixtures`() {
        for (name in listOf("nexus_connect_transfer_v1", "nexus_connect_transfer_ml_dsa_v1")) {
            val fixture = fixture(name)
            val input = fixture.getValue("transfer_input").jsonObject
            val expected = fixture.getValue("expected").jsonObject
            val payload = TairaTransferCodec.payload(
                TairaTransferCodec.unhex(input.text("network_id").substring(5, 69)),
                account(input.text("authority")), account(input.text("destination_account_id")),
                input.text("source_asset_id").substringBefore('#'), input.text("quantity"), input.text("creation_time_ms").toLong(),
                input.text("ttl_ms").toLong(), input.text("nonce").toLong(), metadata = mapOf("purpose" to "nexus-app-fixture"),
            )
            assertEquals(expected.text("payload_bytes_hex"), TairaTransferCodec.hex(payload))
            assertEquals(expected.text("payload_hash_hex"), TairaTransferCodec.hex(TairaTransferCodec.signingMessage(payload)))
            assertEquals(expected.text("signed_transaction_hash_hex"), TairaTransferCodec.transactionHash(payload))
            val approval = fixture.getValue("connect").jsonObject.getValue("approval_frame").jsonObject
            val key = TairaTransferCodec.unhex(approval.text("signing_public_key_hex"))
            val algorithm = checkNotNull(account(input.text("authority")).algorithm)
            assertEquals(account(input.text("authority")), NexusAccountId.of(key, algorithm))
            val wire = TairaTransferCodec.envelope(payload, TairaTransferCodec.unhex(expected.text("wallet_signature_hex")), key, algorithm)
            expected["signed_transaction_versioned_hex"]?.let { assertEquals(it.jsonPrimitive.content, TairaTransferCodec.hex(wire)) }
        }
    }

    /**
     * Written by the Iroha release that runs Taira, for each algorithm the wallet signs with:
     * payload, hashes, signed envelope and the body of the fee quote.
     */
    @Test fun `every algorithm matches the release's own transfers`() {
        val root = fixture("taira-transfers")
        assertEquals(TairaTestnetContract.NETWORK_LITERAL, root.text("network"))
        assertEquals(TairaTestnetContract.NETWORK_HEX, root.text("network_hex"))
        val network = TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        val algorithms = mutableSetOf<NexusKeyAlgorithm?>()
        var quotes = 0
        for (transfer in root.getValue("transfers").jsonArray.map { it.jsonObject }) {
            val name = transfer.text("name")
            val sender = transfer.getValue("sender").jsonObject
            val recipient = transfer.getValue("recipient").jsonObject
            val key = TairaTransferCodec.unhex(sender.text("public_key_hex"))
            val algorithm = NexusKeyAlgorithm.entries.single { it.policyName == sender.text("algorithm") }
            val authority = NexusAccountId.of(key, algorithm)
            val receiver = NexusAccountId.of(TairaTransferCodec.unhex(recipient.text("public_key_hex")),
                NexusKeyAlgorithm.entries.single { it.policyName == recipient.text("algorithm") })
            assertEquals(name, sender.text("account_id_hex"), "0x$authority")
            assertEquals(name, sender.text("taira"), IrohaAddressCodec.encode(key, 369, algorithm))
            assertEquals(name, sender.text("witness_bare_hex"), TairaTransferCodec.hex(TairaTransferCodec.witness(key, algorithm)))
            assertEquals(name, sender.getValue("witness_json"), TairaTransferCodec.witnessJSON(key, algorithm))
            val nonce = transfer.getValue("nonce").jsonPrimitive.longOrNull
            val fees = transfer.getValue("fees").jsonArray.map { it.jsonObject }.map {
                TairaTransferCodec.FeeLimit(it.text("kind").toInt(), TairaTestnetContract.XOR_ASSET_DEFINITION_ID, it.text("maximum"))
            }
            val payload = TairaTransferCodec.payload(network, authority, receiver, transfer.text("asset_definition"),
                transfer.text("amount"), transfer.text("creation_time_ms").toLong(), transfer.text("ttl_ms").toLong(), nonce, fees,
                transfer.getValue("metadata").jsonObject.mapValues { it.value.jsonPrimitive.content })
            assertEquals(name, transfer.text("payload_hex"), TairaTransferCodec.hex(payload))
            assertEquals(name, transfer.text("payload_hash_hex"), TairaTransferCodec.hex(TairaTransferCodec.signingMessage(payload)))
            assertEquals(name, transfer.text("transaction_hash_hex"), TairaTransferCodec.transactionHash(payload))
            val wire = TairaTransferCodec.envelope(payload, TairaTransferCodec.unhex(transfer.text("signature_hex")), key, algorithm)
            assertEquals(name, transfer.text("envelope_hex"), TairaTransferCodec.hex(wire))
            algorithms += authority.algorithm
            // The app's own draft: always XOR, 100 s and a nonce.
            if (transfer.text("asset_definition") != TairaTestnetContract.XOR_ASSET_DEFINITION_ID ||
                transfer.text("ttl_ms") != "100000" || nonce == null) continue
            val draft = TairaSigningClient.Draft(sender.text("taira"), recipient.text("taira"), key,
                transfer.text("amount"), transfer.text("creation_time_ms").toLong(), nonce)
            assertArrayEquals(name, payload, draft.payload(fees))
            assertEquals(name, transfer.getValue("quote_request"), Json.parseToJsonElement(draft.quoteBody().decodeToString()))
            quotes++
        }
        assertEquals(NexusKeyAlgorithm.entries.toSet(), algorithms)
        assertTrue(quotes >= 3)
    }

    @Test fun `an envelope carries only a valid signature by the key of the payload's account`() {
        fun seed(first: Int) = ByteArray(32) { (it + first).toByte() }
        fun key(seed: ByteArray) = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        val owner = seed(1)
        val other = seed(2)
        val asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        val network = TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        val payload = TairaTransferCodec.payload(network, NexusAccountId.of(key(owner)), NexusAccountId.of(key(other)), asset, "1", 1)
        val message = TairaTransferCodec.signingMessage(payload)
        val signature = TairaTransferCodec.sign(owner, message)
        assertTrue(TairaTransferCodec.envelope(payload, signature, key(owner)).isNotEmpty())
        val changed = payload.clone().also { it[it.lastIndex] = 1 }
        assertThrows(IllegalArgumentException::class.java) { TairaTransferCodec.envelope(changed, signature, key(owner)) }
        // A valid signature by a key that is not the account's would be refused by the network.
        val error = assertThrows(IllegalArgumentException::class.java) {
            TairaTransferCodec.envelope(payload, TairaTransferCodec.sign(other, message), key(other))
        }
        assertEquals("TAIRA_AUTHORITY_KEY_MISMATCH", error.message)
        for (short in listOf(ByteArray(0), byteArrayOf(1, 2, 3), payload.copyOf(60))) {
            val signed = TairaTransferCodec.sign(owner, TairaTransferCodec.signingMessage(short))
            assertThrows(IllegalArgumentException::class.java) { TairaTransferCodec.envelope(short, signed, key(owner)) }
        }
    }

    @Test fun `quantity bounds and asset checksum are enforced`() {
        assertEquals("1.01", TairaTransferCodec.canonicalQuantity("1.010000000"))
        assertEquals("0", TairaTransferCodec.canonicalQuantity("0.000", true))
        listOf("0", "01", "1e3", "1.0000000001", "-1").forEach { amount ->
            assertThrows(IllegalArgumentException::class.java) { TairaTransferCodec.canonicalQuantity(amount) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            TairaTransferCodec.instructionJSON(NexusAccountId.of(ByteArray(32) { 1 }), NexusAccountId.of(ByteArray(32) { 2 }), "6TEAJqbb8oEPmLncoNiMRbLEK6tx", "1")
        }
    }

    @Test fun `signing requires canonical asset ids in both the transfer and the fee limits`() {
        val asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        val padded = "1" + asset
        val network = TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        val authority = NexusAccountId.of(ByteArray(32) { 1 })
        val recipient = NexusAccountId.of(ByteArray(32) { 2 })
        assertThrows(IllegalArgumentException::class.java) {
            TairaTransferCodec.instructionJSON(authority, recipient, padded, "1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TairaTransferCodec.payload(network, authority, recipient, asset, "1", 1,
                fees = listOf(TairaTransferCodec.FeeLimit(0, padded, "1")))
        }
    }

    @Test fun `payloads own their bytes and metadata keys are serialized in wire order`() {
        val network = TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        val asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        val fees = listOf(TairaTransferCodec.FeeLimit(0, asset, "0.01"), TairaTransferCodec.FeeLimit(1, asset, "0"))
        fun encode(meta: Map<String, String>) = TairaTransferCodec.payload(
            network, NexusAccountId.of(ByteArray(32) { 1 }), NexusAccountId.of(ByteArray(32) { 2 }), asset, "100.0100", 1,
            nonce = 0xffffffffL, fees = fees, metadata = meta,
        )
        val a = "A" to "界".repeat(43)
        val z = "z" to "\"quoted\""
        val result = encode(linkedMapOf(z, a))
        val expected = result.clone()
        result.fill(0)
        assertArrayEquals(expected, encode(linkedMapOf(a, z)))
    }

    @Test fun `length-prefixed transaction hashes match an independent stream at each width transition`() {
        for (size in listOf(0, 1, 127, 128, 16_383, 16_384, 2_097_151, 2_097_152)) {
            val payload = ByteArray(size) { it.toByte() }
            val reference = org.bouncycastle.crypto.digests.Blake2bDigest(256)
            repeat(4) { reference.update(0.toByte()) }
            var remaining = size
            do {
                val digit = remaining % 128
                remaining /= 128
                reference.update((if (remaining == 0) digit else digit + 128).toByte())
            } while (remaining != 0)
            reference.update(payload, 0, payload.size)
            val digest = ByteArray(32)
            reference.doFinal(digest, 0)
            digest[31] = (digest[31].toInt() or 1).toByte()
            assertEquals(digest.toHexString(), TairaTransferCodec.transactionHash(payload))
        }
    }

    @Test fun `authenticated quote binds body path method timestamp nonce and genesis`() {
        val one = TairaSigningClient.authMessage("{}".toByteArray(), 12, "abc")
        val two = TairaSigningClient.authMessage("{ }".toByteArray(), 12, "abc")
        assertFalse(one.contentEquals(two))
        val prefix = "iroha.app.request.network.v1\u0000".toByteArray() + TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        assertTrue(one.copyOf(prefix.size).contentEquals(prefix))
        assertTrue(one.toString(Charsets.UTF_8).endsWith("\n12\nabc"))
    }
}
