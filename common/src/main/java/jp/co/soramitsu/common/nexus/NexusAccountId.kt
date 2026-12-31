package jp.co.soramitsu.common.nexus

import jp.co.soramitsu.common.nexus.IrohaAddressCodec.validPublicKey
import org.bouncycastle.crypto.digests.Blake2bDigest

/**
 * The account ID of Taira since 2026-12-11: 50 bytes that commit to the account's key and do not
 * contain it. A transaction carries the key beside its payload. Rules:
 * `specs/account_id_commitment.md` in the Iroha repository.
 */
class NexusAccountId private constructor(private val value: ByteArray) {
    /** In the order the network checks them. [RETIRED_LAYOUT] held the whole key, before 2026-12-11. */
    enum class Failure {
        INVALID_LENGTH, UNEXPECTED_EXTENSION_FLAG, UNKNOWN_ADDRESS_CLASS, INVALID_HEADER_VERSION,
        RETIRED_LAYOUT, INVALID_CURVE_BYTE,
    }

    class FormatException(val failure: Failure) : IllegalArgumentException("NEXUS_ACCOUNT_ID_${failure.name}")

    val bytes: ByteArray get() = value.copyOf()

    /**
     * The algorithm when the account has a single key the wallet can also hold; null for multisig
     * accounts, the network's own and other curves. The curve is in the ID, so a recipient's
     * algorithm is known without its key.
     */
    val algorithm: NexusKeyAlgorithm?
        get() = if (value[0] == SINGLE_KEY) NexusKeyAlgorithm.entries.firstOrNull { it.curve == value[1] } else null

    override fun equals(other: Any?): Boolean = other is NexusAccountId && value.contentEquals(other.value)
    override fun hashCode(): Int = value.contentHashCode()
    override fun toString(): String = value.toHexString()

    companion object {
        const val SIZE = 50
        private const val SINGLE_KEY: Byte = 0x04
        private val personalization = "iroha:acct:id:v1".toByteArray()

        /** The account of a single key. Only an Ed25519 key can leave out its algorithm: no other has 32 bytes. */
        fun of(publicKey: ByteArray, algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519): NexusAccountId {
            require(algorithm.validPublicKey(publicKey) && publicKey.any { it != 0.toByte() }) { "NEXUS_KEY_INVALID" }
            val size = publicKey.size
            val controller = if (size <= 255) {
                byteArrayOf(SINGLE_KEY, 0, algorithm.curve, size.toByte())
            } else {
                byteArrayOf(SINGLE_KEY, 2, algorithm.curve, (size ushr 8).toByte(), size.toByte())
            }
            val id = ByteArray(SIZE)
            id[0] = SINGLE_KEY
            id[1] = algorithm.curve
            Blake2bDigest(null, SIZE - 2, null, personalization).run {
                update(controller, 0, controller.size)
                update(publicKey, 0, size)
                doFinal(id, 2)
            }
            return NexusAccountId(id)
        }

        fun parse(bytes: ByteArray): NexusAccountId {
            if (bytes.isEmpty()) fail(Failure.INVALID_LENGTH)
            val header = bytes[0].toInt() and 0xff
            val accountClass = (header ushr 3) and 0b11
            if (header and 1 != 0) fail(Failure.UNEXPECTED_EXTENSION_FLAG)
            if (accountClass == 0b11) fail(Failure.UNKNOWN_ADDRESS_CLASS)
            if (header ushr 5 != 0) fail(Failure.INVALID_HEADER_VERSION)
            if ((header ushr 1) and 0b11 != 2) fail(Failure.RETIRED_LAYOUT)
            if (bytes.size != SIZE) fail(Failure.INVALID_LENGTH)
            if ((bytes[1] != 0.toByte()) != (accountClass == 0)) fail(Failure.INVALID_CURVE_BYTE)
            return NexusAccountId(bytes.copyOf())
        }

        private fun fail(failure: Failure): Nothing = throw FormatException(failure)
    }
}
