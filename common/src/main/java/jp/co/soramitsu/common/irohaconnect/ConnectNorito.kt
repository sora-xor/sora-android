package jp.co.soramitsu.common.irohaconnect

import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import jp.co.soramitsu.common.util.Crc64Xz

/** Compact-length Norito archives. Connect's transport uses a different, fixed-length layout. */
internal object ConnectNorito {
    fun frame(type: String, body: ByteArray, flags: Int = 2): ByteArray {
        val schema = IrohaConnectCrypto.sha256(("norito:v1:type-name\u0000" + type).toByteArray())
        return ByteBuffer.allocate(40 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("NRT0".toByteArray()).putShort(0).put(schema, 0, 16).put(0)
            .putLong(body.size.toLong()).putLong(Crc64Xz.checksum(body)).put(flags.toByte()).put(body).array()
    }

    fun elements(bytes: ByteArray): ByteArray =
        ByteArray(bytes.size * 2) { index -> if (index % 2 == 0) 1 else bytes[index / 2] }

    /** Only canonical compact lengths up to the overall input bound are accepted. */
    class Reader(private val data: ByteArray) {
        private var pos = 0
        private val remaining get() = data.size - pos

        fun done() = require(remaining == 0)

        fun take(n: Int): ByteArray {
            require(n in 0..remaining)
            return data.copyOfRange(pos, pos + n).also { pos += n }
        }

        fun rest() = take(remaining)

        fun expect(value: ByteArray) = require(take(value.size).contentEquals(value))
        fun tag(value: Int) = expect(IrohaConnectWire.u32(value.toLong()))
        fun count(value: Int) = expect(IrohaConnectWire.u64(value.toLong()))
        fun byte(): Int {
            require(remaining > 0)
            return data[pos++].toInt() and 255
        }

        fun long(): Long = ByteBuffer.wrap(take(8)).order(ByteOrder.LITTLE_ENDIAN).long.also { require(it >= 0) }

        fun unsignedInt(): Long = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffff_ffffL

        fun optionalLong(): Long? = optional { long() }

        fun optionalInt(): Long? = optional { unsignedInt() }

        private fun optional(value: Reader.() -> Long): Long? = when (byte()) {
            0 -> null
            1 -> nested(value)
            else -> throw IllegalArgumentException("Invalid Norito option")
        }

        fun someLong(): Long = requireNotNull(optionalLong())

        /** Minimal signed 512-bit little-endian integer, zero encoded with an empty mantissa. */
        fun integer(): BigInteger {
            val length = unsignedInt()
            require(length in 0..64)
            if (length == 0L) return BigInteger.ZERO
            val bytes = take(length.toInt()).reversedArray()
            val value = BigInteger(bytes)
            require(value.signum() > 0 && value.toByteArray().contentEquals(bytes))
            return value
        }

        /** A positive decimal without trailing zeros. */
        fun quantity(maxScale: Int): BigDecimal {
            val value = nested { integer() }
            val scale = nested { unsignedInt() }
            require(value.signum() > 0 && scale in 0..maxScale)
            require(scale == 0L || value.mod(BigInteger.TEN) != BigInteger.ZERO)
            return BigDecimal(value, scale.toInt())
        }

        fun vector(): ByteArray {
            val length = long()
            require(length == remaining.toLong())
            return rest()
        }

        fun field(): ByteArray {
            var length = 0
            for (i in 0..2) {
                val digit = byte()
                length = length or ((digit and 127) shl (7 * i))
                if (digit < 128) {
                    require(i == 0 || digit != 0)
                    return take(length)
                }
            }
            throw IllegalArgumentException("Oversized Norito field")
        }

        fun <T> nested(block: Reader.() -> T): T = read(field(), block)

        fun <T> framed(type: String, flags: Int = 2, block: Reader.() -> T): T {
            val bytes = rest()
            require(bytes.size >= 40)
            val body = bytes.copyOfRange(40, bytes.size)
            require(frame(type, body, flags).contentEquals(bytes))
            return read(body, block)
        }
    }

    fun <T> read(data: ByteArray, block: Reader.() -> T): T {
        val reader = Reader(data)
        return reader.block().also { reader.done() }
    }
}
