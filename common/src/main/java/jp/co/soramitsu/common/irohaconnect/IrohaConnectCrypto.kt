package jp.co.soramitsu.common.irohaconnect

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

object IrohaConnectEncoding {
    fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun base64Decode(value: String): ByteArray = Base64.getDecoder().decode(value)

    fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun base64UrlDecode(value: String, expectedSize: Int? = null): ByteArray {
        requireCanonicalBase64Url(value, expectedSize)
        return Base64.getUrlDecoder().decode(value)
    }

    internal fun requireCanonicalBase64Url(value: String, expectedSize: Int?) {
        val length = value.length
        require(length != 0 && length % 4 != 1)
        if (expectedSize != null) require(length.toLong() * 6 / 8 == expectedSize.toLong())

        var digit = 0
        for (c in value) {
            digit = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '-' -> 62
                '_' -> 63
                else -> throw IllegalArgumentException("Invalid base64url character")
            }
        }
        // Each unused low bit of the final sextet must be zero (RFC 4648 section 3.5).
        val unusedBits = length % 4 * 6 % 8
        require(digit and ((1 shl unusedBits) - 1) == 0) { "NON_CANONICAL_BASE64URL" }
    }

    fun hex(bytes: ByteArray): String = bytes.toHexString()

    fun hexDecode(value: String): ByteArray {
        val normalized = value.removePrefix("0x").removePrefix("0X")
        require(normalized.isNotEmpty() && normalized.length % 2 == 0 &&
            normalized.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
        return normalized.hexToByteArray()
    }

    fun percentEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun littleEndianU16(value: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()

    fun littleEndianU32(value: Long): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array()

    fun littleEndianU64(value: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array()
}

data class IrohaConnectEncapsulation(
    val ciphertext: ByteArray,
    val keys: IrohaConnectDirectionKeys,
)

data class IrohaConnectDirectionKeys(
    val appToWallet: ByteArray,
    val walletToApp: ByteArray,
) {
    fun destroy() {
        appToWallet.fill(0)
        walletToApp.fill(0)
    }
}

object IrohaConnectCrypto {
    /** An ML-KEM-768 public key. */
    const val APP_KEY_BYTES = 1184
    private val random = SecureRandom()
    private val sessionIdPrefix = "iroha-connect|sid|ml-kem-768|".toByteArray()
    private val sessionSaltPrefix = "iroha-connect|salt|ml-kem-768|".toByteArray()
    private val appInfo = "iroha-connect|k_app".toByteArray()
    private val walletInfo = "iroha-connect|k_wallet".toByteArray()

    fun blake2b256(input: ByteArray): ByteArray {
        val digest = Blake2bDigest(256)
        digest.update(input, 0, input.size)
        return ByteArray(32).also { digest.doFinal(it, 0) }
    }

    fun sha256(input: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(input)

    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm))
        doFinal(message)
    }

    fun constantTimeEquals(left: ByteArray, right: ByteArray): Boolean = MessageDigest.isEqual(left, right)

    fun sessionId(networkIdBytes: ByteArray, appPublicKey: ByteArray, nonce: ByteArray): ByteArray =
        blake2b256(sessionIdPrefix + networkIdBytes + appPublicKey + nonce)

    fun encapsulate(sid: ByteArray, appPublicKey: ByteArray): IrohaConnectEncapsulation {
        require(sid.size == 32 && appPublicKey.size == APP_KEY_BYTES)
        val peer = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, appPublicKey)
        val result = MLKEMGenerator(random).generateEncapsulated(peer)
        try {
            val shared = result.secret
            return try {
                IrohaConnectEncapsulation(result.encapsulation, deriveDirectionKeys(sid, shared))
            } finally {
                shared.fill(0)
            }
        } finally {
            result.destroy()
        }
    }

    fun deriveDirectionKeys(sid: ByteArray, shared: ByteArray): IrohaConnectDirectionKeys {
        require(sid.size == 32 && shared.size == 32)
        val salt = blake2b256(sessionSaltPrefix + sid)
        return IrohaConnectDirectionKeys(hkdf(shared, salt, appInfo), hkdf(shared, salt, walletInfo))
    }

    fun deriveOffchainSeed(controllerSeed: ByteArray, networkId: ByteArray): ByteArray {
        require(controllerSeed.size == 32 && networkId.size == 32)
        return hkdf(controllerSeed, networkId, "sora-wallet:connect:offchain:v1".toByteArray())
    }

    fun publicKey(seed: ByteArray): ByteArray {
        require(seed.size == 32)
        return Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
    }

    fun transactionDigest(payload: ByteArray): ByteArray = blake2b256(payload).also {
        it[31] = (it[31].toInt() or 1).toByte()
    }

    fun signEd25519(privateKeySeed: ByteArray, message: ByteArray): ByteArray {
        require(privateKeySeed.size == 32)
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(privateKeySeed, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verifyEd25519(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return runCatching {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        }.getOrDefault(false)
    }

    fun encrypt(
        key: ByteArray,
        sequence: Long,
        associatedData: ByteArray,
        plaintext: ByteArray,
    ): ByteArray = transform(true, key, sequence, associatedData, plaintext)

    fun decrypt(
        key: ByteArray,
        sequence: Long,
        associatedData: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray = transform(false, key, sequence, associatedData, ciphertext)

    private fun transform(
        encrypt: Boolean,
        key: ByteArray,
        sequence: Long,
        associatedData: ByteArray,
        input: ByteArray,
    ): ByteArray {
        require(key.size == 32 && sequence >= 0)
        val nonce = ByteArray(12)
        IrohaConnectEncoding.littleEndianU64(sequence).copyInto(nonce, 4)
        return try {
            val cipher = ChaCha20Poly1305()
            cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, associatedData))
            val output = ByteArray(cipher.getOutputSize(input.size))
            try {
                val written = cipher.processBytes(input, 0, input.size, output, 0)
                check(written + cipher.doFinal(output, written) == output.size)
                output
            } catch (error: Throwable) {
                // processBytes can write plaintext before doFinal authenticates the tag.
                output.fill(0)
                throw error
            }
        } finally {
            nonce.fill(0)
        }
    }

    private fun hkdf(input: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(input, salt, info))
        return ByteArray(32).also { generator.generateBytes(it, 0, it.size) }
    }
}
