package jp.co.soramitsu.common.util

internal object Crc64Xz {
    // Reflected CRC-64/XZ polynomial. Each entry advances the eight low bits through one byte.
    private val table = LongArray(256) { index ->
        var crc = index.toLong()
        repeat(8) { crc = (crc ushr 1) xor (if (crc and 1L != 0L) 0xc96c5795d7870f42uL.toLong() else 0L) }
        crc
    }

    fun checksum(bytes: ByteArray, fromIndex: Int = 0): Long {
        var crc = -1L
        require(fromIndex in 0..bytes.size)
        for (i in fromIndex until bytes.size) crc = (crc ushr 8) xor table[(crc.toInt() xor bytes[i].toInt()) and 255]
        return crc.inv()
    }
}
