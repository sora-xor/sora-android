package jp.co.soramitsu.common.nexus

import jp.co.soramitsu.common.nexus.NexusAccountId.Failure
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** `account-ids.json` is Iroha's own `fixtures/account/id_commitment_vectors.json`. */
class NexusAccountIdTest {
    private val fixture = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/account-ids.json")).readText()).jsonObject
    private fun vectors(name: String) = fixture.getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull
    private val names = NexusKeyAlgorithm.entries.associateBy { it.policyName }

    @Test fun `every single key the wallet can hold has the network's ID`() {
        val checked = mutableSetOf<NexusKeyAlgorithm>()
        for (vector in vectors("positive")) {
            val controller = vector["controller"] as? JsonObject ?: continue
            val algorithm = names[controller.text("algorithm")].takeIf { controller.text("kind") == "single" } ?: continue
            // Iroha also names two SM2 keys with an identity of their own. The wallet has only the standard one.
            if (checkNotNull(controller.text("public_key_hex")).length != algorithm.publicKeyBytes * 2) continue
            val id = NexusAccountId.of(TairaTransferCodec.unhex(checkNotNull(controller.text("public_key_hex"))), algorithm)
            assertEquals(vector.text("id_hex"), id.toString())
            assertEquals(algorithm, id.algorithm)
            checked += algorithm
        }
        // `taira-transfers.json` holds an account of every algorithm.
        assertEquals(setOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.SECP256K1, NexusKeyAlgorithm.ML_DSA_65,
            NexusKeyAlgorithm.ML_DSA_87), checked)
    }

    @Test fun `the parser reads every account class and knows whose key it can hold`() {
        val classes = mutableSetOf<String?>()
        for (vector in vectors("positive")) {
            val bytes = TairaTransferCodec.unhex(checkNotNull(vector.text("id_hex")))
            val id = NexusAccountId.parse(bytes)
            assertArrayEquals(bytes, id.bytes)
            assertEquals(id, NexusAccountId.parse(id.bytes))
            // What is handed out is a copy.
            id.bytes.fill(0)
            assertArrayEquals(bytes, id.bytes)
            val controller = vector["controller"] as? JsonObject
            assertEquals(if (vector.text("class") == "single") names[controller?.text("algorithm")] else null, id.algorithm)
            classes += vector.text("class")
        }
        assertEquals(setOf("single", "multisig", "protocol"), classes)
    }

    @Test fun `the parser refuses what the network refuses`() {
        val failures = mapOf("ERR_INVALID_LENGTH" to Failure.INVALID_LENGTH,
            "ERR_UNEXPECTED_EXTENSION_FLAG" to Failure.UNEXPECTED_EXTENSION_FLAG,
            "ERR_INVALID_NORM_VERSION" to Failure.RETIRED_LAYOUT, "ERR_INVALID_HEADER_VERSION" to Failure.INVALID_HEADER_VERSION,
            "ERR_UNKNOWN_ADDRESS_CLASS" to Failure.UNKNOWN_ADDRESS_CLASS, "ERR_INVALID_CURVE_BYTE" to Failure.INVALID_CURVE_BYTE)
        var refused = 0
        for (vector in vectors("negative").filter { it.text("layer") == "id_bytes" }) {
            val bytes = TairaTransferCodec.unhex(checkNotNull(vector.text("input_hex")))
            if (vector.text("outcome") == "parses") { NexusAccountId.parse(bytes); continue }
            val error = assertThrows(NexusAccountId.FormatException::class.java) { NexusAccountId.parse(bytes) }
            assertEquals(failures.getValue(checkNotNull(vector.text("expected_error"))), error.failure)
            refused++
        }
        assertTrue(refused >= 9)
    }

    @Test fun `unusable keys have no account`() {
        for (key in listOf(ByteArray(0), ByteArray(32), ByteArray(31) { 1 }, ByteArray(33) { 1 }, ByteArray(1952), ByteArray(2592))) {
            assertThrows(IllegalArgumentException::class.java) { NexusAccountId.of(key) }
        }
    }
}
