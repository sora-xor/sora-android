package jp.co.soramitsu.common.util.json_decoder

import jp.co.soramitsu.xsubstrate.encrypt.json.coders.type.JsonTypeDecoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.type.JsonTypeEncoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.type.decode
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.type.encode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupKeyLifetimeTest {
    private val password = byteArrayOf(3, 4)
    private val content = byteArrayOf(5, 6)

    @Test
    fun derivedEncryptionKeyIsClearedOnSuccessAndFailure() {
        for (fail in listOf(false, true)) {
            val key = byteArrayOf(7, 8)
            val codec = object : JsonTypeEncoder {
                override val encryptionKeyGenerator = object : JsonTypeEncoder.EncryptionKeyGenerator {
                    override fun generate(password: ByteArray) =
                        JsonTypeEncoder.KeyGenerationResult(byteArrayOf(1), key)
                }
                override val encryptor = object : JsonTypeEncoder.Encryptor {
                    override fun encrypt(
                        keyGenerationResult: JsonTypeEncoder.KeyGenerationResult,
                        data: ByteArray,
                    ): ByteArray {
                        assertArrayEquals(byteArrayOf(7, 8), keyGenerationResult.encryptionKey)
                        if (fail) error("encryption failed")
                        return data + keyGenerationResult.encryptionKey
                    }
                }
            }
            if (fail) {
                assertThrows(IllegalStateException::class.java) { codec.encode(content, password) }
            } else {
                assertArrayEquals(byteArrayOf(5, 6, 7, 8), codec.encode(content, password))
            }
            assertArrayEquals(ByteArray(2), key)
            assertArrayEquals(byteArrayOf(3, 4), password)
            assertArrayEquals(byteArrayOf(5, 6), content)
        }
    }

    @Test
    fun derivedDecryptionKeyIsClearedOnSuccessWrongPasswordAndFailure() {
        for (outcome in listOf("opened", "refused", "failed")) {
            val key = byteArrayOf(7, 8)
            val codec = object : JsonTypeDecoder {
                override val encryptionKeyGenerator = object : JsonTypeDecoder.EncryptionKeyGenerator {
                    override fun generate(encrypted: ByteArray, password: ByteArray) =
                        JsonTypeDecoder.KeyGenerationResult(encrypted, key)
                }
                override val decryptor = object : JsonTypeDecoder.Decryptor {
                    override fun decrypt(keyGenerationResult: JsonTypeDecoder.KeyGenerationResult): ByteArray? {
                        assertArrayEquals(byteArrayOf(7, 8), keyGenerationResult.secret)
                        return when (outcome) {
                            "opened" -> keyGenerationResult.encryptedData + keyGenerationResult.secret
                            "refused" -> null
                            else -> error("decryption failed")
                        }
                    }
                }
            }
            when (outcome) {
                "opened" -> assertArrayEquals(byteArrayOf(5, 6, 7, 8), codec.decode(content, password))
                "refused" -> assertNull(codec.decode(content, password))
                else -> assertThrows(IllegalStateException::class.java) { codec.decode(content, password) }
            }
            assertArrayEquals(ByteArray(2), key)
            assertArrayEquals(byteArrayOf(3, 4), password)
            assertArrayEquals(byteArrayOf(5, 6), content)
        }
    }
}
