package jp.co.soramitsu.common.nexus

import java.math.BigInteger
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import jp.co.soramitsu.common.ethereum.Secp256k1
import jp.co.soramitsu.common.nexus.IrohaAddressCodec.validPublicKey
import jp.co.soramitsu.common.util.Crc64Xz
import jp.co.soramitsu.xcrypto.nexus.NexusSigning
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.util.BigIntegers
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.digests.Blake3Digest
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.signers.MLDSASigner

/**
 * Narrow fixed-V1 Norito writer; parity with upstream nexus_connect_transfer_v1 is tested.
 *
 * An account is its [NexusAccountId], which does not hold the key. The sender's key travels in the
 * envelope beside the signature, outside the signed payload and the transaction hash.
 */
object TairaTransferCodec {
    private val transferSchema = "a4174c78d6341f8f98fc2adae8ed67b9".hexToByteArray()
    private val instructionSchema = "862a7d77075d4d23ff6c1261db027811".hexToByteArray()
    private val transferName = "iroha.transfer".toByteArray()
    private val frameMagic = "NRT0".toByteArray()
    private val absent = byteArrayOf(0)
    private val present = byteArrayOf(1)
    private val empty = byteArrayOf()
    // Private wire fragment for the immutable network asset. fields() copies it into each result.
    private val xorAsset by lazy { encodeAsset(TairaTestnetContract.XOR_ASSET_DEFINITION_ID) }

    // The payload begins with its network (a length, the variant, a length and 32 bytes), then the authority's length.
    private const val AUTHORITY_OFFSET = 1 + 4 + 1 + 32 + 1

    data class FeeLimit(val kind: Int, val assetDefinition: String, val maximum: String)

    fun payload(network: ByteArray, authority: NexusAccountId, recipient: NexusAccountId,
        assetDefinition: String, amount: String, creationTimeMs: Long, ttlMs: Long = 100_000,
        nonce: Long? = null, fees: List<FeeLimit> = emptyList(), metadata: Map<String, String> = emptyMap(),
    ): ByteArray {
        require(network.size == 32 && network.last().toInt() and 1 == 1)
        require(creationTimeMs > 0 && ttlMs in 1..100_000 && creationTimeMs <= Long.MAX_VALUE - ttlMs)
        require(nonce == null || nonce in 1..0xffffffffL)
        require(fees.size <= 2) // Only the two distinct, sorted fee kinds below are representable.
        val instruction = instructionBody(authority, recipient, assetDefinition, amount)
        val executable = fields(fields(instruction, prefix = u64(1)), prefix = u32(0))
        val limits = fees.mapIndexed { index, fee ->
            require(fee.kind in 0..1 && (index == 0 || fees[index - 1].kind < fee.kind))
            fields(u32(fee.kind), asset(fee.assetDefinition), quantity(fee.maximum, true))
        }
        val charges = fields(*limits.toTypedArray(), prefix = u64(fees.size.toLong()))
        val feePayment = fields(fields(charges, absent), prefix = u32(0))

        val entries = metadata.toSortedMap().map { (name, value) ->
            require(name.isNotEmpty() && name.length <= 255 && name.all { it.code in 33..126 && it !in "#$@" })
            val json = JsonPrimitive(value).toString().toByteArray()
            fields(fields(name.toByteArray()), fields(fields(json)))
        }
        return fields(
            fields(network, prefix = u32(0)), account(authority), u64(creationTimeMs), executable,
            fields(u64(ttlMs), prefix = present), nonce?.let { fields(u32(it.toInt()), prefix = present) } ?: absent,
            feePayment, fields(*entries.toTypedArray(), prefix = u64(metadata.size.toLong())), absent,
        )
    }

    fun signingMessage(payload: ByteArray): ByteArray = hash(payload)
    fun transactionHash(payload: ByteArray): String {
        // The transaction variant is four zero bytes, followed by the length-prefixed payload.
        val header = ByteArray(4 + lengthWidth(payload.size))
        writeLength(header, 4, payload.size)
        return hex(hash(payload, header))
    }

    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32)
        return Ed25519Signer().run {
            init(true, Ed25519PrivateKeyParameters(seed, 0)); update(message, 0, message.size); generateSignature()
        }
    }

    /** Fee quote authentication and transfer signatures always use the selected account's key. */
    fun sign(account: IrohaKeyDerivation.DerivedAccount, message: ByteArray): ByteArray =
        when (account.algorithm) {
            NexusKeyAlgorithm.ED25519 -> sign(account.privateKeySeed, message)
            NexusKeyAlgorithm.SECP256K1 -> {
                // Iroha's secp256k1 signs SHA-256(message) with compact low-S r || s.
                val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
                signer.init(true, ECPrivateKeyParameters(BigInteger(1, account.privateKeySeed), Secp256k1.domain))
                val (r, s) = signer.generateSignature(MessageDigest.getInstance("SHA-256").digest(message))
                BigIntegers.asUnsignedByteArray(32, r) + BigIntegers.asUnsignedByteArray(32, Secp256k1.normalizeS(s))
            }
            NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87 -> account.algorithm.withMlDsaKey(account.privateKeySeed) { key ->
                MLDSASigner().run {
                    init(true, ParametersWithRandom(key))
                    update(message, 0, message.size)
                    generateSignature()
                }
            }
            else -> checkNotNull(NexusSigning.sign(account.algorithm.wireTag.toInt(), account.privateKeySeed, message)) {
                "TAIRA_SIGNATURE_INVALID"
            }
        }

    /** Here and below, only an Ed25519 key can leave out its algorithm: no other has 32 bytes. */
    fun verify(
        publicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
        algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ): Boolean {
        if (signature.size != algorithm.signatureBytes || !algorithm.validPublicKey(publicKey)) return false
        if (algorithm == NexusKeyAlgorithm.SECP256K1) {
            val r = BigInteger(1, signature.copyOfRange(0, 32))
            val s = BigInteger(1, signature.copyOfRange(32, 64))
            if (!Secp256k1.isLowS(s)) return false
            val verifier = ECDSASigner()
            verifier.init(false, ECPublicKeyParameters(Secp256k1.decodePoint(publicKey), Secp256k1.domain))
            return verifier.verifySignature(MessageDigest.getInstance("SHA-256").digest(message), r, s)
        }
        if (algorithm == NexusKeyAlgorithm.ML_DSA_65 || algorithm == NexusKeyAlgorithm.ML_DSA_87) {
            return MLDSASigner().run {
                init(false, MLDSAPublicKeyParameters(algorithm.parameters, publicKey))
                update(message, 0, message.size)
                verifySignature(signature)
            }
        }
        if (algorithm != NexusKeyAlgorithm.ED25519) {
            return NexusSigning.verify(algorithm.wireTag.toInt(), publicKey, message, signature)
        }
        return Ed25519Signer().run {
            init(false, Ed25519PublicKeyParameters(publicKey, 0)); update(message, 0, message.size); verifySignature(signature)
        }
    }

    fun envelope(
        payload: ByteArray,
        signature: ByteArray,
        publicKey: ByteArray,
        algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ): ByteArray {
        require(payload.isNotEmpty() && verify(publicKey, signingMessage(payload), signature, algorithm)) { "TAIRA_SIGNATURE_INVALID" }
        // The network takes a key only for the account that commits to it.
        val authority = account(NexusAccountId.of(publicKey, algorithm))
        require(payload.size > AUTHORITY_OFFSET + authority.size && payload[AUTHORITY_OFFSET - 1].toInt() == authority.size &&
            authority.indices.all { payload[AUTHORITY_OFFSET + it] == authority[it] }) { "TAIRA_AUTHORITY_KEY_MISMATCH" }
        return fields(fields(u64(signature.size.toLong()) + byteFields(signature)), payload, absent, witness(publicKey, algorithm), prefix = present)
    }

    /** `AuthorityWitness::Single`: the key that the payload's authority commits to. */
    fun witness(publicKey: ByteArray, algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519): ByteArray {
        require(algorithm.validPublicKey(publicKey))
        return fields(u32(algorithm.wireTag.toInt()), u64(publicKey.size.toLong()) + publicKey, prefix = u32(0))
    }

    /** [witness] in the JSON form of a fee quote. */
    fun witnessJSON(publicKey: ByteArray, algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519): JsonObject = buildJsonObject {
        put("kind", "Single")
        put("payload", algorithm.text(publicKey))
    }

    fun instructionJSON(authority: NexusAccountId, recipient: NexusAccountId, assetDefinition: String, amount: String): String =
        Base64.getEncoder().encodeToString(frame(instructionBody(authority, recipient, assetDefinition, amount), instructionSchema))

    fun canonicalQuantity(raw: String, allowZero: Boolean = false): String {
        require(raw.length <= 164) { "TAIRA_QUANTITY_INVALID" }
        val canonical = requireNotNull(NexusQuantityContract.canonicalWireQuantityOrNull(raw, TairaTestnetContract.XOR_SCALE)) {
            "TAIRA_QUANTITY_INVALID"
        }
        require(allowZero || canonical != "0") { "TAIRA_QUANTITY_NOT_POSITIVE" }
        return canonical
    }

    fun unhex(value: String): ByteArray {
        require(value.length % 2 == 0 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return value.hexToByteArray()
    }

    fun hex(value: ByteArray): String = value.toHexString()

    private fun instructionBody(authority: NexusAccountId, recipient: NexusAccountId, definition: String, amount: String): ByteArray {
        val source = fields(account(authority), asset(definition), u32(0))
        val transfer = fields(source, quantity(amount, false), account(recipient))
        val framed = frame(fields(transfer, prefix = u32(2)), transferSchema)
        return fields(fields(transferName), u64(framed.size.toLong()) + framed)
    }

    private fun account(id: NexusAccountId): ByteArray = u64(NexusAccountId.SIZE.toLong()) + id.bytes

    private fun asset(literal: String): ByteArray =
        if (literal == TairaTestnetContract.XOR_ASSET_DEFINITION_ID) xorAsset else encodeAsset(literal)

    private fun encodeAsset(literal: String): ByteArray {
        val payload = ByteArray(21)
        require(NexusAssetDefinitionIdentity.decodeTaggedPayload(literal, payload))
        val digest = ByteArray(32)
        Blake3Digest().run { update(payload, 0, 17); doFinal(digest, 0) }
        require((0 until 4).all { payload[17 + it] == digest[it] }) { "TAIRA_ASSET_CHECKSUM_INVALID" }
        require((payload[7].toInt() and 0xf0) == 0x40 && (payload[9].toInt() and 0xc0) == 0x80)
        return byteFields(payload.copyOfRange(1, 17))
    }

    private fun quantity(raw: String, allowZero: Boolean): ByteArray {
        val value = canonicalQuantity(raw, allowZero).toBigDecimal()
        val magnitude = value.unscaledValue().toByteArray()
        require(magnitude.size <= 64)
        magnitude.reverse()
        return fields(u32(magnitude.size) + magnitude, u32(value.scale()))
    }

    private fun hash(bytes: ByteArray, prefix: ByteArray = empty): ByteArray = ByteArray(32).also { out ->
        Blake2bDigest(256).run {
            update(prefix, 0, prefix.size)
            update(bytes, 0, bytes.size)
            doFinal(out, 0)
        }
        out[31] = (out[31].toInt() or 1).toByte()
    }

    private fun byteFields(bytes: ByteArray): ByteArray = ByteArray(2 * bytes.size).also { out ->
        for (index in bytes.indices) {
            out[2 * index] = 1
            out[2 * index + 1] = bytes[index]
        }
    }

    private fun lengthWidth(length: Int): Int = maxOf(1, (Int.SIZE_BITS - length.countLeadingZeroBits() + 6) / 7)

    private fun writeLength(output: ByteArray, start: Int, length: Int): Int {
        var offset = start
        var remaining = length
        while (remaining >= 128) {
            output[offset++] = (remaining or 0x80).toByte()
            remaining = remaining ushr 7
        }
        output[offset] = remaining.toByte()
        return offset + 1
    }

    /** Raw prefix followed by one unsigned length and byte sequence per field. */
    private fun fields(vararg values: ByteArray, prefix: ByteArray = empty): ByteArray {
        var size = prefix.size.toLong()
        for (value in values) size += lengthWidth(value.size).toLong() + value.size
        require(size <= Int.MAX_VALUE)
        val output = prefix.copyOf(size.toInt())
        var offset = prefix.size
        for (value in values) {
            offset = writeLength(output, offset, value.size)
            value.copyInto(output, offset)
            offset += value.size
        }
        return output
    }

    private fun u32(value: Int) = ByteArray(4) { (value ushr (8 * it)).toByte() }
    private fun u64(value: Long) = ByteArray(8) { (value ushr (8 * it)).toByte() }

    private fun frame(body: ByteArray, schema: ByteArray): ByteArray =
        ByteBuffer.allocate(Math.addExact(40, body.size)).order(ByteOrder.LITTLE_ENDIAN)
            .put(frameMagic).putShort(0).put(schema).put(0)
            .putLong(body.size.toLong()).putLong(Crc64Xz.checksum(body)).put(2).put(body).array()
}
