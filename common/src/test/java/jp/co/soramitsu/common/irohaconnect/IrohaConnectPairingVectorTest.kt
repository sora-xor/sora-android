package jp.co.soramitsu.common.irohaconnect

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The file comes from Iroha, which writes it with its own encoder. */
class IrohaConnectPairingVectorTest {
    private val vector: JsonObject = JsonParser.parseString(
        requireNotNull(javaClass.getResource("/irohaconnect/pairing_vectors.json")).readText(),
    ).asJsonObject
    private val secret = bytes("pairing_secret_hex")
    private val accountKey = bytes("account_public_key_hex")

    /** The session of the file stands in its preimage. */
    private val session = tagged(bytes("unproven_preimage_hex"))

    @Test fun `the link carries the secret as text of 22 characters`() {
        assertEquals(text("pairing_secret_base64url"), IrohaConnectEncoding.base64Url(secret))
        assertArrayEquals(secret, IrohaConnectEncoding.base64UrlDecode(text("pairing_secret_base64url"), IrohaConnectApprovalPreimage.PAIRING_SECRET_BYTES))
    }

    @Test fun `the proof is the one of the file`() {
        val unproven = bytes("unproven_preimage_hex")
        assertArrayEquals(unproven, preimage(null))
        assertArrayEquals(bytes("tag_hex"), IrohaConnectCrypto.hmacSha256(secret, text("tag_prefix").toByteArray() + unproven))
        assertEquals(text("proof", "nonce"), IrohaConnectEncoding.base64Url(bytes("tag_hex")))
        val proof = IrohaConnectApprovalPreimage.pairingProof(secret, unproven)
        assertArrayEquals(bytes("proof_norito_hex"), proof)
        assertArrayEquals(bytes("proof_hash_hex"), IrohaConnectCrypto.blake2b256(proof))
    }

    @Test fun `the signed preimage and the whole approval frame are the ones of the file`() {
        val proof = bytes("proof_norito_hex")
        val signature = bytes("signature_hex")
        val signed = preimage(proof)
        assertArrayEquals(bytes("approve_preimage_hex"), signed)
        assertEquals(listOf("account_public_key", "proof", "relay_auth"), tagged(signed).keys.toList().takeLast(3))
        assertTrue(IrohaConnectCrypto.verifyEd25519(accountKey, signed, signature))
        // The signature covers the proof: it is not valid for the approval without one, nor the other way round.
        assertFalse(IrohaConnectCrypto.verifyEd25519(accountKey, preimage(null), signature))
        assertTrue(IrohaConnectCrypto.verifyEd25519(accountKey, preimage(null), bytes("unproven_signature_hex")))
        assertFalse(IrohaConnectCrypto.verifyEd25519(accountKey, signed, bytes("unproven_signature_hex")))

        val frame = IrohaConnectWire.encodeApproval(session.getValue("sid"), 1, session.getValue("wallet_ct"), accountKey, text("account_id"), null, proof, signature)
        assertArrayEquals(bytes("approve_frame_hex"), frame)
        val approval = (IrohaConnectWire.decodeFrame(frame) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
        assertArrayEquals(proof, approval.proof)
        assertEquals(text("account_id"), approval.accountId)
    }

    @Test fun `the proof depends on every byte of the secret and of the approval`() {
        val unproven = preimage(null)
        val proof = IrohaConnectApprovalPreimage.pairingProof(secret, unproven)
        for (index in secret.indices) {
            val other = secret.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertFalse(proof.contentEquals(IrohaConnectApprovalPreimage.pairingProof(other, unproven)))
        }
        for (index in listOf(0, unproven.size / 2, unproven.lastIndex)) {
            val other = unproven.copyOf().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertFalse(proof.contentEquals(IrohaConnectApprovalPreimage.pairingProof(secret, other)))
        }
        for (size in listOf(0, 15, 17, 32)) {
            assertThrows(IllegalArgumentException::class.java) { IrohaConnectApprovalPreimage.pairingProof(ByteArray(size), unproven) }
        }
    }

    private fun preimage(proof: ByteArray?) = IrohaConnectApprovalPreimage.modern(
        session.getValue("network_id"), session.getValue("sid"), session.getValue("app_pk"), session.getValue("wallet_ct"),
        accountKey, text("account_id"), "relay-token-vector", null, proof,
    )

    /** Each field is its name with a length of two bytes and its value with a length of eight. */
    private fun tagged(preimage: ByteArray): Map<String, ByteArray> {
        val reader = ByteBuffer.wrap(preimage).order(ByteOrder.LITTLE_ENDIAN)
        val fields = linkedMapOf<String, ByteArray>()
        while (reader.hasRemaining()) {
            val name = ByteArray(reader.short.toInt()).also(reader::get)
            fields[String(name)] = ByteArray(reader.long.toInt()).also(reader::get)
        }
        return fields
    }

    private fun text(vararg path: String): String {
        val parent = path.dropLast(1).fold(vector) { value, name -> value.getAsJsonObject(name) }
        return parent.get(path.last()).asString
    }

    private fun bytes(name: String): ByteArray = IrohaConnectEncoding.hexDecode(text(name))
}
