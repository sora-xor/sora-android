package jp.co.soramitsu.common.data

import java.security.MessageDigest

/** V1 deletion journals hash ordered UTF-8 fields, each prefixed by its eight-byte big-endian length. */
class WalletJournalDigest private constructor() {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val buffer = ByteArray(512)
    private var used = 0

    fun field(value: String) {
        // Most journal fields are ASCII addresses, identifiers, or encoded credentials.
        // Stage several complete fields per provider call. For other text use the v1 UTF-8 encoder.
        if (value.length <= buffer.size - Long.SIZE_BYTES) {
            reserve(Long.SIZE_BYTES + value.length)
            val start = used + Long.SIZE_BYTES
            for (i in value.indices) {
                val char = value[i]
                if (char.code > 0x7f) {
                    utf8Field(value)
                    return
                }
                buffer[start + i] = char.code.toByte()
            }
            putLength(value.length)
            used += value.length
        } else {
            utf8Field(value)
        }
    }

    private fun utf8Field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        try {
            reserve(Long.SIZE_BYTES)
            putLength(bytes.size)
            if (bytes.size <= buffer.size - used) {
                bytes.copyInto(buffer, used)
                used += bytes.size
            } else {
                flush()
                digest.update(bytes)
            }
        } finally {
            bytes.fill(0)
        }
    }

    private fun putLength(length: Int) {
        for (shift in 56 downTo 0 step 8) buffer[used++] = (length.toLong() ushr shift).toByte()
    }

    private fun reserve(size: Int) {
        if (size > buffer.size - used) flush()
    }

    private fun flush() {
        digest.update(buffer, 0, used)
        used = 0
    }

    companion object {
        fun hash(fields: WalletJournalDigest.() -> Unit): String {
            val writer = WalletJournalDigest()
            try {
                writer.fields()
                writer.flush()
                return writer.digest.digest().toHexString()
            } finally {
                writer.buffer.fill(0)
            }
        }
    }
}
