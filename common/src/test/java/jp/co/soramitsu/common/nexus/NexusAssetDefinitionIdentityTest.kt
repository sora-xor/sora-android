package jp.co.soramitsu.common.nexus

import java.math.BigInteger
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusAssetDefinitionIdentityTest {
    private val alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val radix = BigInteger.valueOf(58)

    @Test
    fun acceptsExactlyTheTagAndUuidMarkersForGeneratedPayloads() {
        val random = Random(47239)
        repeat(128) {
            val payload = random.nextBytes(21)
            payload[0] = 1
            payload[7] = ((payload[7].toInt() and 0x0f) or 0x40).toByte()
            payload[9] = ((payload[9].toInt() and 0x3f) or 0x80).toByte()
            assertTrue(NexusAssetDefinitionIdentity.hasCanonicalWireShape(encode(payload)))

            for (bit in 0..7) {
                val changed = payload.clone()
                changed[0] = (changed[0].toInt() xor (1 shl bit)).toByte()
                assertFalse(NexusAssetDefinitionIdentity.hasCanonicalWireShape(encode(changed)))
            }
            for (offset in listOf(7, 9, 20)) {
                for (bit in 0..7) {
                    val changed = payload.clone()
                    changed[offset] = (changed[offset].toInt() xor (1 shl bit)).toByte()
                    val expected = when (offset) {
                        7 -> bit < 4
                        9 -> bit < 6
                        else -> true // The native SDK validates the checksum after this shape check.
                    }
                    assertEquals(expected, NexusAssetDefinitionIdentity.hasCanonicalWireShape(encode(changed)))
                }
            }
        }
    }

    @Test
    fun matchesIndependentIntegerOracleAcrossTheAlphabetAndRejectsMalformedInput() {
        val random = Random(9312)
        repeat(2048) {
            val text = buildString { repeat(28) { append(alphabet[random.nextInt(alphabet.length)]) } }
            assertEquals(oracle(text), NexusAssetDefinitionIdentity.hasCanonicalWireShape(text))
        }
        val valid = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        assertTrue(oracle(valid))
        for (position in valid.indices) {
            for (character in listOf('0', 'I', 'O', 'l', ' ', '\t', '\u0000', '\u0131', '\uff51', '\ud800')) {
                val text = valid.replaceRange(position, position + 1, character.toString())
                assertFalse(NexusAssetDefinitionIdentity.hasCanonicalWireShape(text))
            }
        }
        for (text in listOf("", valid.drop(1), valid + "1", "1".repeat(28), "z".repeat(28))) {
            assertFalse(NexusAssetDefinitionIdentity.hasCanonicalWireShape(text))
        }
    }

    private fun encode(payload: ByteArray): String {
        var value = BigInteger(1, payload)
        return buildString {
            while (value.signum() != 0) {
                val (quotient, remainder) = value.divideAndRemainder(radix)
                append(alphabet[remainder.toInt()])
                value = quotient
            }
        }.reversed().padStart(28, '1')
    }

    private fun oracle(text: String): Boolean {
        if (text.length != 28) return false
        var value = BigInteger.ZERO
        for (character in text) {
            val digit = alphabet.indexOf(character)
            if (digit < 0) return false
            value = value.multiply(radix).add(BigInteger.valueOf(digit.toLong()))
        }
        val bytes = value.toByteArray()
        return bytes.size == 21 && bytes[0] == 1.toByte() &&
            (bytes[7].toInt() and 0xf0) == 0x40 && (bytes[9].toInt() and 0xc0) == 0x80
    }
}
