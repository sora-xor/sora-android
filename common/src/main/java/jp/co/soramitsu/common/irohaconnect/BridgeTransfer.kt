package jp.co.soramitsu.common.irohaconnect

import java.math.BigDecimal
import java.math.BigInteger
import java.util.Base64
import jp.co.soramitsu.common.ethereum.EthAddress
import jp.co.soramitsu.common.irohaconnect.ConnectNorito.Reader
import jp.co.soramitsu.common.irohaconnect.ConnectNorito.read

/** One bridge transfer, as decoded from the bytes that the wallet signs. */
data class IrohaConnectBridgeTransfer(
    val amount: String,
    val symbol: String,
    val destination: String,
    val recipient: String,
    /** In XOR. */
    val maximumFee: String,
    val routeRevision: Long,
    /** More than the network first takes in one transfer. Its Parliament can change that, so this only informs. */
    val isAboveFirstLimit: Boolean,
    val expiresAtMillis: Long,
    /** The bridge page gives every transfer a random one, so that two equal transfers stay two transactions. */
    val nonce: Long?,
)

/** Where a route pays out: the largest amount its token can count in 10^-9, and its form of a recipient. */
private enum class BridgeTarget(val label: String, private val amountBits: Int, private val recipientBytes: Int) {
    TON("TON Testnet", 96, 36),
    SOLANA("Solana Testnet", 64, 32),
    ETHEREUM("Ethereum Sepolia Testnet", 128, 20);

    fun recipient(units: BigInteger, bytes: ByteArray): String {
        require(units.signum() > 0 && units.bitLength() <= amountBits)
        require(bytes.size == recipientBytes)
        // TON: the workchain in four bytes, then the account. The bridge pays only accounts of workchain 0.
        val account = if (this == TON) bytes.copyOfRange(4, 36).also { require(bytes.take(4).all { byte -> byte == 0.toByte() }) } else bytes
        require(account.any { it != 0.toByte() })
        return when (this) {
            TON -> tonAddress(account)
            SOLANA -> base58(account)
            ETHEREUM -> EthAddress.checksum(account)
        }
    }

    /** The form of a wallet on a test network: not bounceable, workchain 0. */
    private fun tonAddress(account: ByteArray): String {
        val body = byteArrayOf(0xd1.toByte(), 0) + account
        var crc = 0
        for (byte in body) {
            crc = crc xor ((byte.toInt() and 0xff) shl 8)
            repeat(8) { crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff }
        }
        return Base64.getUrlEncoder().encodeToString(body + byteArrayOf((crc shr 8).toByte(), crc.toByte()))
    }

    private fun base58(bytes: ByteArray): String {
        val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
        val base = BigInteger.valueOf(58)
        val digits = generateSequence(BigInteger(1, bytes)) { it / base }.takeWhile { it.signum() > 0 }
            .map { alphabet[(it % base).toInt()] }.joinToString("").reversed()
        return "1".repeat(bytes.takeWhile { it == 0.toByte() }.size) + digits
    }
}

/**
 * Reads a transaction whose only instruction is one `RecordSccpMessage`. Every length, number, header and
 * checksum has one accepted spelling, so bytes that differ anywhere either show other values or are refused.
 */
internal object BridgeTransferReview {
    private const val WIRE_ID = "iroha.instruction.v1::sccp::RecordSccpMessage"
    private const val TYPE = "iroha_data_model::isi::sccp::RecordSccpMessage"
    private const val MAX_WIRE_BYTES = 4 * 1024
    /** The bridge counts every asset in 10^-9. */
    private const val SCALE = 9
    private val firstLimit = BigDecimal(1_000)

    private data class Message(val amount: BigDecimal, val symbol: String, val target: BridgeTarget, val recipient: String, val revision: Long)

    /** The testnet routes by their `SccpNetworkV1` tag, with the token each locks. Every other tag is refused. */
    private fun route(tag: Long): Pair<BridgeTarget, String> = when (tag) {
        69L -> BridgeTarget.TON to "XOR"
        70L -> BridgeTarget.TON to "KUSD"
        71L -> BridgeTarget.SOLANA to "XOR"
        72L -> BridgeTarget.ETHEREUM to "XOR"
        else -> throw IllegalArgumentException("Unknown bridge route")
    }

    fun review(bytes: ByteArray, publicKey: ByteArray, networkId: ByteArray, now: Long): IrohaConnectBridgeTransfer? = try {
        decode(bytes, publicKey, networkId, now)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decode(bytes: ByteArray, publicKey: ByteArray, networkId: ByteArray, now: Long): IrohaConnectBridgeTransfer {
        require(bytes.size in 1..MAX_WIRE_BYTES)
        return read(bytes) {
            nested {
                tag(0)
                require(field().contentEquals(networkId))
            }
            nested { require(vector().contentEquals(IrohaConnectIdentity.account(publicKey))) }
            val created = nested { long() }
            val message = nested { instruction() }
            val ttl = nested { someLong() }
            requireCurrent(created, ttl, now)
            val nonce = nested { optionalInt() }
            require(nonce != 0L)
            val fees = nested { fees(gasRequired = false) }
            require(field().contentEquals(ByteArray(8))) // No metadata
            require(field().contentEquals(byteArrayOf(0))) // No attachments
            IrohaConnectBridgeTransfer(
                amount = message.amount.toPlainString(),
                symbol = message.symbol,
                destination = message.target.label,
                recipient = message.recipient,
                maximumFee = fees.total.stripTrailingZeros().toPlainString(),
                routeRevision = message.revision,
                isAboveFirstLimit = message.amount > firstLimit,
                expiresAtMillis = created + ttl,
                nonce = nonce,
            )
        }
    }

    private fun Reader.instruction(): Message {
        tag(0)
        return nested {
            count(1)
            nested {
                nested { require(field().contentEquals(WIRE_ID.toByteArray())) }
                read(nested { vector() }) { framed(TYPE) { message() } }
            }
        }
    }

    private fun Reader.message(): Message {
        val (target, symbol) = route(nested { unsignedInt() })
        val revision = nested { unsignedInt() }
        require(revision > 0)
        val amount = nested { quantity(SCALE) }
        val recipient = nested { vector() }
        return Message(amount, symbol, target, target.recipient(amount.movePointRight(SCALE).toBigIntegerExact(), recipient), revision)
    }
}
