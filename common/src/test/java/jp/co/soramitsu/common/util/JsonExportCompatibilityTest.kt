package jp.co.soramitsu.common.util

import java.security.SecureRandom
import jp.co.soramitsu.crypto.ed25519.Ed25519Sha3
import jp.co.soramitsu.xcrypto.encryption.xsalsa20poly1305.SecretBox
import org.bouncycastle.util.encoders.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JsonExportCompatibilityTest {
    private val key = ByteArray(32) { (0xa0 + it).toByte() }
    private val nonce = ByteArray(24) { (0x40 + it).toByte() }

    @Test
    fun matchesLegacyAndroidAndLibsodiumPayloads() {
        // Public synthetic inputs. The first vector is from the former Android AAR's
        // LazysodiumSmoke, the others from libsodium crypto_secretbox_easy.
        val fixed = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                check(bytes.size == nonce.size)
                nonce.copyInto(bytes)
            }
        }
        val exporter = CryptoAssistant(fixed, Ed25519Sha3())
        val vectors = mapOf(
            "sora-wallet-lazysodium" to "eea926490ad1edd9afe218135013ae61457fb51e5b14ac8eb7737b427c5ef0e8eca52e1aa2d7",
            """["資産","₽","🌐"]""" to "8fcb49c18e6ad5420675aea83a685d696d322fccf1845941f93a2d8d9282a8bdbd3ad5ff479867",
            "" to "1d57ec6d5ab8910bc6feda26d253dc05",
        )
        for ((message, sealedHex) in vectors) {
            assertArrayEquals(nonce + Hex.decode(sealedHex), exporter.encryptNaCl(message, key))
        }
    }

    @Test
    fun eachExportRequestsItsOwnNonceAndCanBeReadByTheWallet() {
        var calls = 0
        val random = object : SecureRandom() {
            override fun nextBytes(bytes: ByteArray) {
                bytes.fill((++calls).toByte())
            }
        }
        val exporter = CryptoAssistant(random, Ed25519Sha3())
        val message = """[{"name":"口座"}]"""
        for (sequence in 1..2) {
            val payload = exporter.encryptNaCl(message, key)
            val prefix = payload.copyOfRange(0, SecretBox.NONCE_SIZE)
            assertArrayEquals(ByteArray(24) { sequence.toByte() }, prefix)
            assertArrayEquals(
                message.toByteArray(Charsets.UTF_8),
                SecretBox(key).open(prefix, payload.copyOfRange(prefix.size, payload.size)),
            )
        }
    }

    @Test
    fun invalidKeyDoesNotProduceAnExport() {
        val exporter = CryptoAssistant(SecureRandom(), Ed25519Sha3())
        assertThrows(IllegalArgumentException::class.java) {
            exporter.encryptNaCl("[]", ByteArray(31))
        }
    }
}
