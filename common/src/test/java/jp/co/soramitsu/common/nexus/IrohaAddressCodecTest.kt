package jp.co.soramitsu.common.nexus

import jp.co.soramitsu.common.nexus.IrohaAddressCodec.ErrorCode
import kotlinx.serialization.json.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohaAddressCodecTest {
    // One key in both forms, from Iroha's own vectors, and the all-ones key as earlier builds wrote it.
    private val key = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
    private val current = "testQｺK1ｽevヰhﾄヰKｱCﾀpFﾊsｾW3mヱSPJﾚqｦﾖｾB2ﾉｿWeﾔﾊhpﾒfQqﾓｷScｺｽｶdﾜﾖｽﾇﾂYQFBX1"
    private val onesRetired = "testuﾛ1QGﾎqvpｼDﾜﾘｵ9ﾛxPｶJﾁﾋｷFﾄtVﾆﾍ4mﾊsｻzQSｳﾀoｽc5N37EV"
    private val zerosRetired = "testuﾛ1NcMBm2dﾌBokヱDﾑﾅekAbｶﾍﾜﾇﾐMFｽヱﾋZﾘ2u4WGUMMS63EY6"

    /** The layout before 2026-12-11. The text form does not depend on the network but for its prefix. */
    private fun retired(key: ByteArray, algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519) =
        "test" + IrohaAddressCodec.encode(key, 753, algorithm).removePrefix("sora")

    @Test
    fun tairaAddressesCommitToTheirKey() {
        val bytes = key.hexToByteArray()
        val original = bytes.copyOf()
        assertEquals(current, IrohaAddressCodec.encode(bytes, 369))
        assertArrayEquals(original, bytes)
        assertEquals(current, IrohaAddressCodec.requireCanonicalAddress(current, 369))
        val parsed = IrohaAddressCodec.parse(current, 369)
        val id = NexusAccountId.of(bytes)
        assertEquals(IrohaAddressCodec.Parsed(369, "0x$id", null, current, NexusKeyAlgorithm.ED25519, id), parsed)
        assertTrue(parsed.belongsTo(bytes) && parsed.belongsTo(key))
        for (other in listOf(key.uppercase(), "", "zz", key.dropLast(2), "42".repeat(32))) assertFalse(parsed.belongsTo(other))
        for (algorithm in NexusKeyAlgorithm.entries) {
            val address = IrohaKeyDerivation.derive("abandon ".repeat(11) + "about", NexusNetworks.taira, algorithm = algorithm).address
            assertEquals(69, address.length)
            assertEquals(algorithm, IrohaAddressCodec.parse(address, 369).algorithm)
        }
    }

    @Test
    fun minamotoAddressesStillHoldTheirKey() {
        for (fill in listOf(0, 255)) {
            val bytes = ByteArray(32) { fill.toByte() }
            val hex = bytes.toHexString()
            val address = "sora" + (if (fill == 0) zerosRetired else onesRetired).removePrefix("test")
            assertEquals(address, IrohaAddressCodec.encode(bytes, 753))
            assertEquals(address, IrohaAddressCodec.requireCanonicalAddress(address, 753))
            val parsed = IrohaAddressCodec.parse(address, 753)
            assertEquals(IrohaAddressCodec.Parsed(753, "0x02000120$hex", hex, address), parsed)
            assertTrue(parsed.belongsTo(bytes) && parsed.belongsTo(hex))
        }
        // Each network refuses the other's layout, whatever the prefix says.
        assertError(ErrorCode.INVALID_CANONICAL_PAYLOAD, "sora" + current.removePrefix("test"), 753)
        assertError(ErrorCode.RETIRED_ADDRESS, onesRetired, 369)
    }

    @Test
    fun aRetiredAddressIsReplacedByTheAddressOfTheSameKeyOnly() {
        assertEquals(onesRetired, retired(ByteArray(32) { -1 }))
        for ((bytes, algorithm) in listOf(key.hexToByteArray() to NexusKeyAlgorithm.ED25519, ByteArray(32) { -1 } to NexusKeyAlgorithm.ED25519,
            ByteArray(1952) { 0x42 } to NexusKeyAlgorithm.ML_DSA_65, ByteArray(2592) { 0x42 } to NexusKeyAlgorithm.ML_DSA_87)) {
            val now = IrohaAddressCodec.encode(bytes, 369, algorithm)
            assertEquals(now, IrohaAddressCodec.replacementForRetired(retired(bytes, algorithm)))
            assertEquals(now, IrohaAddressCodec.current(retired(bytes, algorithm)))
            assertError(ErrorCode.RETIRED_ADDRESS, retired(bytes, algorithm), 369)
        }
        // Everything else stays exactly as it was typed, so the ordinary checks still judge it.
        val swapped = onesRetired.toCharArray().also { it[10] = onesRetired[11]; it[11] = onesRetired[10] }.concatToString()
        for (text in listOf(current, swapped, onesRetired.dropLast(1), onesRetired + "1", " $onesRetired", "", "test", "abc",
            "sora" + onesRetired.removePrefix("test"), zerosRetired)) {
            assertNull(text, IrohaAddressCodec.replacementForRetired(text))
            assertEquals(text, IrohaAddressCodec.current(text))
        }
    }

    @Test
    fun accountsNoWalletKeyOwnsAreReadButTakeNoPartInATransfer() {
        // Iroha's vectors: a multisig account, one of the network's own, and a BLS key account.
        val fixture = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/account-ids.json")).readText()).jsonObject
        val addresses = fixture.getValue("positive").jsonArray.map { it.jsonObject }.filter { vector ->
            NexusAccountId.parse(vector.getValue("id_hex").jsonPrimitive.content.hexToByteArray()).algorithm == null
        }.mapNotNull { it["i105"]?.jsonObject?.get("test")?.jsonPrimitive?.contentOrNull }
        assertTrue(addresses.size >= 3)
        for (address in addresses) {
            val parsed = IrohaAddressCodec.parse(address, 369)
            assertEquals(address, parsed.address)
            assertNull(parsed.algorithm)
            assertNull(parsed.publicKeyHex)
            assertThrows(IllegalStateException::class.java) { parsed.requireAlgorithm() }
        }
    }

    @Test
    fun malformedPayloadsWithMatchingChecksumsRetainTheirErrorOrder() {
        // Each literal's checksum covers its exact payload, including the extra zero byte.
        val extraLeadingZero = "sora1uﾛ1NcMBm2dﾌBokヱDﾑﾅekAbｶﾍﾜﾇﾐMFｽヱﾋZﾘ2u4WGUMMVFFVRB"
        val wrongKeyLength = "sorauﾛ1LwヰﾈbﾛﾗﾊxT4ﾔｶ2W4ﾙzﾖq8ﾂｵﾎﾉｶﾋueFesﾑｸｳﾎ8i5P828B3"
        for (text in listOf(extraLeadingZero, wrongKeyLength)) {
            assertError(ErrorCode.INVALID_CANONICAL_PAYLOAD, text, 753)
            assertError(ErrorCode.NETWORK_MISMATCH, text, 369)
            assertError(ErrorCode.INVALID_CHECKSUM, text.dropLast(1) + "1", 369)
        }
        // Taira judges the layout by the first byte, before the length. No key means no replacement.
        for (damaged in listOf(extraLeadingZero, wrongKeyLength).map { "test" + it.drop(4) }) {
            assertError(ErrorCode.RETIRED_ADDRESS, damaged, 369)
            assertNull(IrohaAddressCodec.replacementForRetired(damaged))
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
