package jp.co.soramitsu.common.ethereum

import java.math.BigInteger
import jp.co.soramitsu.xcrypto.hash.keccak256

/**
 * An EIP-1559 (type 2) transaction with an empty access list.
 *
 * Signing hash: `keccak256(0x02 ‖ rlp([chainId, nonce, maxPriorityFeePerGas, maxFeePerGas,
 * gasLimit, to, value, data, accessList]))`; the signed form appends `yParity, r, s`.
 */
class Eip1559Transaction(
    val chainId: Long,
    val nonce: BigInteger,
    val maxPriorityFeePerGas: BigInteger,
    val maxFeePerGas: BigInteger,
    val gasLimit: BigInteger,
    to: ByteArray,
    val value: BigInteger,
    data: ByteArray,
) {
    // Neither a constructor argument nor a value returned to a caller may change
    // the bytes between the signing hash and the final serialization.
    val to: ByteArray = to.copyOf()
        get() = field.copyOf()
    val data: ByteArray = data.copyOf()
        get() = field.copyOf()

    init {
        require(chainId > 0) { "ETH_TX_CHAIN_INVALID" }
        require(nonce.signum() >= 0 && value.signum() >= 0 && gasLimit.signum() > 0) { "ETH_TX_FIELD_INVALID" }
        require(maxPriorityFeePerGas.signum() >= 0 && maxFeePerGas >= maxPriorityFeePerGas) { "ETH_TX_FEE_INVALID" }
        require(to.size == EthAddress.SIZE) { "ETH_TX_TO_INVALID" }
    }

    private fun fields(): List<Rlp.Item> = listOf(
        Rlp.scalar(chainId),
        Rlp.scalar(nonce),
        Rlp.scalar(maxPriorityFeePerGas),
        Rlp.scalar(maxFeePerGas),
        Rlp.scalar(gasLimit),
        Rlp.bytes(to),
        Rlp.scalar(value),
        Rlp.bytes(data),
        Rlp.list(emptyList()),
    )

    fun unsignedSerialized(): ByteArray = byteArrayOf(TYPE) + Rlp.encode(Rlp.list(fields()))

    fun signingHash(): ByteArray = unsignedSerialized().keccak256()

    fun signedSerialized(signature: EthSignature): ByteArray = byteArrayOf(TYPE) + Rlp.encode(
        Rlp.list(
            fields() + listOf(
                Rlp.scalar(signature.yParity.toLong()),
                Rlp.scalar(signature.rValue),
                Rlp.scalar(signature.sValue),
            )
        )
    )

    /** Signs with [privateKey] (not kept) and checks that the signature recovers [expectedFrom]. */
    fun sign(privateKey: ByteArray, expectedFrom: ByteArray? = null): SignedEthTransaction {
        val hash = signingHash()
        val signature = EthereumSigner.sign(hash, privateKey)
        if (expectedFrom != null) {
            val recovered = EthereumSigner.recoverPublicKey(hash, signature)
                ?: error("ETH_TX_SIGNATURE_UNRECOVERABLE")
            check(EthAddress.fromPublicKey(recovered).contentEquals(expectedFrom)) { "ETH_TX_SIGNER_MISMATCH" }
        }
        val raw = signedSerialized(signature)
        return SignedEthTransaction(raw = raw, hash = raw.keccak256(), signature = signature)
    }

    companion object {
        const val TYPE: Byte = 0x02

        /**
         * Reads back a signed transaction this wallet saved (never bytes from the network): what it
         * was signed for, and its hash. Throws [IllegalArgumentException] when [raw] is not one.
         */
        fun readSigned(raw: ByteArray): SavedEthTransaction {
            val encoded = raw.copyOf()
            require(encoded.size > 1 && encoded[0] == TYPE) { "ETH_TX_INVALID" }
            val items = Rlp.readList(encoded, 1)
            require(items.size == 12 && items[8] == null && items.withIndex().all { (index, item) -> index == 8 || item != null }) {
                "ETH_TX_INVALID"
            }
            fun scalar(index: Int): BigInteger = BigInteger(1, checkNotNull(items[index]))
            val chainId = scalar(0)
            require(chainId.bitLength() <= 63 && checkNotNull(items[10]).size <= 32 && checkNotNull(items[11]).size <= 32) { "ETH_TX_INVALID" }
            val transaction = Eip1559Transaction(
                chainId = chainId.toLong(),
                nonce = scalar(1),
                maxPriorityFeePerGas = scalar(2),
                maxFeePerGas = scalar(3),
                gasLimit = scalar(4),
                to = checkNotNull(items[5]),
                value = scalar(6),
                data = checkNotNull(items[7]),
            )
            val parity = scalar(9)
            require(parity <= BigInteger.ONE) { "ETH_TX_INVALID" }
            val r = scalar(10)
            val s = scalar(11)
            val signature = EthSignature(EthHex.toFixed(r, 32), EthHex.toFixed(s, 32), parity.toInt())
            // Exactly the bytes the wallet writes for these fields: canonical lengths and scalars,
            // an empty access list, nothing else.
            require(transaction.signedSerialized(signature).contentEquals(encoded)) { "ETH_TX_INVALID" }
            val publicKey = EthereumSigner.recoverPublicKey(transaction.signingHash(), signature)
                ?: throw IllegalArgumentException("ETH_TX_INVALID")
            return SavedEthTransaction(
                from = EthAddress.fromPublicKey(publicKey),
                chainId = chainId,
                nonce = transaction.nonce,
                maxPriorityFeePerGas = transaction.maxPriorityFeePerGas,
                maxFeePerGas = transaction.maxFeePerGas,
                gasLimit = transaction.gasLimit,
                to = transaction.to,
                value = transaction.value,
                data = transaction.data,
                hash = encoded.keccak256(),
            )
        }
    }
}

/** The fields of a saved signed transaction that say what it does (see [Eip1559Transaction.readSigned]). */
class SavedEthTransaction(
    from: ByteArray,
    val chainId: BigInteger,
    val nonce: BigInteger,
    val maxPriorityFeePerGas: BigInteger,
    val maxFeePerGas: BigInteger,
    val gasLimit: BigInteger,
    to: ByteArray,
    val value: BigInteger,
    data: ByteArray,
    hash: ByteArray,
) {
    val from: ByteArray = from.copyOf()
        get() = field.copyOf()
    val to: ByteArray = to.copyOf()
        get() = field.copyOf()
    val data: ByteArray = data.copyOf()
        get() = field.copyOf()
    val hash: ByteArray = hash.copyOf()
        get() = field.copyOf()
}

class SignedEthTransaction(raw: ByteArray, hash: ByteArray, val signature: EthSignature) {
    val raw: ByteArray = raw.copyOf()
        get() = field.copyOf()
    val hash: ByteArray = hash.copyOf()
        get() = field.copyOf()
    val rawHex: String get() = EthHex.encode(raw)
    val hashHex: String get() = EthHex.encode(hash)
}
