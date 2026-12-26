package jp.co.soramitsu.common.nexus

/** Android/iOS parity contract for an exact non-sentinel 32-byte transaction hash. */
object NexusTransactionHash {
    private const val HASH_LENGTH = 64
    private const val PREFIX = "hash:"
    private const val BODY_END = PREFIX.length + HASH_LENGTH

    // Four CRC-16/CCITT steps per lookup, polynomial 0x1021, most significant bit first.
    private val crcNibbles = IntArray(16) { nibble ->
        var crc = nibble shl 12
        repeat(4) { crc = (crc shl 1) xor (if (crc and 0x8000 != 0) 0x1021 else 0) }
        crc and 0xffff
    }
    private val prefixCrc = PREFIX.fold(0xffff) { crc, character -> updateCrc(crc, character) }

    fun normalized(value: String): String? {
        val start = when (value.length) {
            HASH_LENGTH -> 0
            HASH_LENGTH + 2 -> if (value.startsWith("0x") || value.startsWith("0X")) 2 else return null
            BODY_END + 5 -> return normalizeLiteral(value)
            else -> return null
        }
        var nonzero = false
        var uppercase = false
        for (index in start until value.length) {
            when (value[index]) {
                '0' -> continue
                in '1'..'9', in 'a'..'f' -> Unit
                in 'A'..'F' -> uppercase = true
                else -> return null
            }
            nonzero = true
        }
        if (!nonzero) return null
        val body = value.substring(start)
        return if (uppercase) body.lowercase() else body
    }

    private fun normalizeLiteral(value: String): String? {
        if (!value.startsWith(PREFIX) || value[BODY_END] != '#') return null
        var crc = prefixCrc
        for (index in PREFIX.length until BODY_END) {
            val character = value[index]
            if (character !in '0'..'9' && character !in 'A'..'F') return null
            crc = updateCrc(crc, character)
        }
        if (value[BODY_END - 1].digitToInt(16) and 1 == 0) return null
        val hex = "0123456789ABCDEF"
        for (digit in 0 until 4) {
            if (value[BODY_END + 1 + digit] != hex[(crc ushr (12 - 4 * digit)) and 15]) return null
        }
        return value.substring(PREFIX.length, BODY_END).lowercase()
    }

    private fun updateCrc(previous: Int, character: Char): Int {
        var crc = previous xor (character.code shl 8)
        repeat(2) { crc = ((crc shl 4) and 0xffff) xor crcNibbles[crc ushr 12] }
        return crc
    }
}
