package jp.co.soramitsu.common.irohaconnect

import java.nio.ByteBuffer
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusAccountId
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import org.bouncycastle.crypto.digests.Blake2bDigest

/** The accounts that Connect names: the wallet's own [NexusAccountId], and the one a contract holds. */
object IrohaConnectIdentity {
    fun account(publicKey: ByteArray): ByteArray {
        require(publicKey.size == 32)
        return NexusAccountId.of(publicKey).bytes
    }

    fun literal(account: ByteArray): String =
        IrohaAddressCodec.encode(NexusAccountId.parse(account), TairaTestnetContract.I105_DISCRIMINANT)

    fun address(publicKey: ByteArray): String = literal(account(publicKey))

    private fun digest(input: ByteArray): ByteArray {
        val hash = Blake2bDigest(null, 48, null, "iroha:acct:id:v1".toByteArray())
        hash.update(input, 0, input.size)
        return ByteArray(48).also { hash.doFinal(it, 0) }
    }

    /** ContractAddress::subject_id uses big-endian u64 field lengths, unlike Norito. */
    internal fun vault(contract: String): ByteArray {
        requireUniversalContract(contract)
        val domain = "iroha:contract-subject:v1".toByteArray()
        val address = contract.toByteArray()
        val preimage = ByteBuffer.allocate(25 + domain.size + address.size)
            .put(0x14).putLong(domain.size.toLong()).put(domain)
            .putLong(1).putLong(address.size.toLong()).put(address).array()
        return byteArrayOf(0x14, 0) + digest(preimage)
    }

    private fun requireUniversalContract(contract: String) {
        val hrp = "irohac"
        require(contract.length == 60 && contract.startsWith("irohac1"))
        val generators = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)
        val values = contract.drop(7).map { ch ->
            "qpzry9x8gf2tvdw0s3jn54khce6mua7l".indexOf(ch).also { require(it >= 0) }
        }
        var checksum = 1
        for (value in hrp.map { it.code shr 5 } + 0 + hrp.map { it.code and 31 } + values) {
            val top = checksum ushr 25
            checksum = ((checksum and 0x1ffffff) shl 5) xor value
            for (i in generators.indices) if (top and (1 shl i) != 0) checksum = checksum xor generators[i]
        }
        require(checksum == 0x2bc830a3)
        val bytes = ByteBuffer.allocate(29)
        var accumulator = 0
        var bits = 0
        for (value in values.dropLast(6)) {
            accumulator = (accumulator shl 5) or value
            bits += 5
            if (bits >= 8) {
                bits -= 8
                bytes.put((accumulator ushr bits).toByte())
                accumulator = accumulator and ((1 shl bits) - 1)
            }
        }
        require(accumulator == 0 && !bytes.hasRemaining() && bytes.get(0).toInt() == 1 && bytes.getLong(1) == 0L)
    }
}
