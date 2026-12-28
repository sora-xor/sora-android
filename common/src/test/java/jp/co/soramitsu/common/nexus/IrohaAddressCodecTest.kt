package jp.co.soramitsu.common.nexus

import jp.co.soramitsu.common.nexus.IrohaAddressCodec.ErrorCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IrohaAddressCodecTest {
    @Test
    fun allZeroAndAllOneKeyBitsMatchCanonicalI105Literals() {
        for ((fill, literal) in listOf(
            0 to "testuﾛ1NcMBm2dﾌBokヱDﾑﾅekAbｶﾍﾜﾇﾐMFｽヱﾋZﾘ2u4WGUMMS63EY6",
            255 to "testuﾛ1QGﾎqvpｼDﾜﾘｵ9ﾛxPｶJﾁﾋｷFﾄtVﾆﾍ4mﾊsｻzQSｳﾀoｽc5N37EV",
        )) {
            val key = ByteArray(32) { fill.toByte() }
            val original = key.copyOf()
            assertEquals(literal, IrohaAddressCodec.encode(key, 369))
            assertArrayEquals(original, key)
            assertEquals(literal, IrohaAddressCodec.requireCanonicalAddress(literal, 369))
            val keyHex = if (fill == 0) "00".repeat(32) else "ff".repeat(32)
            assertEquals(
                IrohaAddressCodec.Parsed(369, "0x02000120$keyHex", keyHex, literal),
                IrohaAddressCodec.parse(literal, 369),
            )
        }
    }

    @Test
    fun malformedPayloadsWithMatchingChecksumsRetainTheirErrorOrder() {
        // Each literal's checksum covers its exact payload, including the extra zero byte.
        val extraLeadingZero = "test1uﾛ1NcMBm2dﾌBokヱDﾑﾅekAbｶﾍﾜﾇﾐMFｽヱﾋZﾘ2u4WGUMMVFFVRB"
        val wrongKeyLength = "testuﾛ1LwヰﾈbﾛﾗﾊxT4ﾔｶ2W4ﾙzﾖq8ﾂｵﾎﾉｶﾋueFesﾑｸｳﾎ8i5P828B3"
        for (text in listOf(extraLeadingZero, wrongKeyLength)) {
            assertError(ErrorCode.INVALID_CANONICAL_PAYLOAD, text, 369)
            assertError(ErrorCode.NETWORK_MISMATCH, text, 753)
            assertError(ErrorCode.INVALID_CHECKSUM, text.dropLast(1) + "1", 753)
        }
        assertError(ErrorCode.INVALID_CHARACTER, "test1\uFF10", 369)
        assertError(ErrorCode.NON_CANONICAL_ADDRESS, "test1\u2003", 369)
        assertError(ErrorCode.NON_CANONICAL_ADDRESS, "n0369" + extraLeadingZero.drop(4), 369)
    }

    private fun assertError(code: ErrorCode, text: String, discriminant: Int) {
        val error = assertThrows(IrohaAddressCodec.AddressException::class.java) {
            IrohaAddressCodec.parse(text, discriminant)
        }
        assertEquals(code, error.code)
        assertEquals(code, assertThrows(IrohaAddressCodec.AddressException::class.java) {
            IrohaAddressCodec.requireCanonicalAddress(text, discriminant)
        }.code)
    }
}
