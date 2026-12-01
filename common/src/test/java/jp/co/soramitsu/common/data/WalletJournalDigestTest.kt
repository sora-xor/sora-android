package jp.co.soramitsu.common.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test

class WalletJournalDigestTest {
    @Test
    fun `field lengths and UTF-8 bytes match v1 across buffer boundaries`() {
        for (length in listOf(0, 1, 255, 503, 504, 505, 511, 512, 513, 1024, 65536)) {
            val ascii = "x".repeat(length)
            val fields = listOf("entry", ascii, "a".repeat(30) + "日", "", ascii + "🍃", "\u0000", "\ud800", "end")
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { reference ->
                for (field in fields) {
                    val utf8 = field.toByteArray(Charsets.UTF_8)
                    reference.writeLong(utf8.size.toLong())
                    reference.write(utf8)
                }
            }
            val expected = MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).toHexString()
            assertEquals(expected, WalletJournalDigest.hash { fields.forEach(::field) })
        }
    }
}
