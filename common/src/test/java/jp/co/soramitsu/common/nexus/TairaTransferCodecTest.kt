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

    @Test fun `payload and both hashes match current upstream golden fixture`() {
        val fixture = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/nexus_connect_transfer_v1.json")).readText()).jsonObject
        val input = fixture.getValue("transfer_input").jsonObject
        val expected = fixture.getValue("expected").jsonObject
        fun text(key: String) = input.getValue(key).jsonPrimitive.content
        val payload = TairaTransferCodec.payload(
            TairaTransferCodec.unhex(text("network_id").substring(5, 69)),
            TairaTransferCodec.unhex(IrohaAddressCodec.parse(text("authority"), 369).publicKeyHex),
            TairaTransferCodec.unhex(IrohaAddressCodec.parse(text("destination_account_id"), 369).publicKeyHex),
            text("source_asset_id").substringBefore('#'), text("quantity"), text("creation_time_ms").toLong(),
            text("ttl_ms").toLong(), text("nonce").toLong(), metadata = mapOf("purpose" to "nexus-app-fixture"),
        )
        assertEquals(expected.getValue("payload_bytes_hex").jsonPrimitive.content, TairaTransferCodec.hex(payload))
        assertEquals(expected.getValue("payload_hash_hex").jsonPrimitive.content, TairaTransferCodec.hex(TairaTransferCodec.signingMessage(payload)))
        assertEquals(expected.getValue("signed_transaction_hash_hex").jsonPrimitive.content, TairaTransferCodec.transactionHash(payload))
    }

    @Test fun `signatures bind exact payload and key before envelope construction`() {
        val seed = ByteArray(32) { (it + 1).toByte() }
        val key = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        val payload = byteArrayOf(1, 2, 3)
        val signature = TairaTransferCodec.sign(seed, TairaTransferCodec.signingMessage(payload))
        assertTrue(TairaTransferCodec.envelope(payload, signature, key).isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { TairaTransferCodec.envelope(byteArrayOf(1, 2, 4), signature, key) }
        seed.fill(0)
    }

    @Test fun `quantity bounds and asset checksum are enforced`() {
        assertEquals("1.01", TairaTransferCodec.canonicalQuantity("1.010000000"))
        assertEquals("0", TairaTransferCodec.canonicalQuantity("0.000", true))
        listOf("0", "01", "1e3", "1.0000000001", "-1").forEach { amount ->
            assertThrows(IllegalArgumentException::class.java) { TairaTransferCodec.canonicalQuantity(amount) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            TairaTransferCodec.instructionJSON(ByteArray(32) { 1 }, ByteArray(32) { 2 }, "6TEAJqbb8oEPmLncoNiMRbLEK6tx", "1")
        }
    }

    @Test fun `signing requires canonical asset ids in both the transfer and the fee limits`() {
        val asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        val padded = "1" + asset
        val network = TairaTransferCodec.unhex(TairaTestnetContract.NETWORK_HEX)
        val authority = ByteArray(32) { 1 }
        val recipient = ByteArray(32) { 2 }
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
            network, ByteArray(32) { 1 }, ByteArray(32) { 2 }, asset, "100.0100", 1,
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
