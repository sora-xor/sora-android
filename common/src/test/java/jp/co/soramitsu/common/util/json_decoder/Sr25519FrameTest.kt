package jp.co.soramitsu.common.util.json_decoder

import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.ContentCoderFactory
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.checksumcoder.IncorrectPkcs8Checksum
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.checksumcoder.Pkcs8ChecksumCoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class Sr25519FrameTest {
    private fun decoder(curve: String) =
        requireNotNull(ContentCoderFactory.getDecoder(listOf("pkcs8", curve))).checksumDecoder

    @Test
    fun `binary markers inside either field and a partial marker at a boundary survive`() {
        val frame = Pkcs8ChecksumCoder.encode(listOf(ByteArray(64), ByteArray(32)))
        val header = frame.copyOfRange(0, 16)
        val divider = frame.copyOfRange(80, 85)
        val secret = ByteArray(64)
        val public = ByteArray(32)
        header.copyInto(secret, 4)
        divider.copyInto(secret, 35)
        secret[63] = divider.first()
        divider.copyInto(public)
        header.copyInto(public, 16)
        val encoded = Pkcs8ChecksumCoder.encode(listOf(secret, public))
        val values = decoder("sr25519").decode(encoded)
        assertArrayEquals(secret, values[0])
        assertArrayEquals(public, values[1])
    }

    @Test
    fun `sr25519 requires both fixed markers and the exact frame length`() {
        val frame = Pkcs8ChecksumCoder.encode(listOf(ByteArray(64), ByteArray(32)))
        val reader = decoder("sr25519")
        for (size in 0 until frame.size) {
            assertThrows(IncorrectPkcs8Checksum::class.java) { reader.decode(frame.copyOf(size)) }
        }
        assertThrows(IncorrectPkcs8Checksum::class.java) { reader.decode(frame + 0.toByte()) }
        for (offset in (0..15) + (80..84)) {
            val changed = frame.copyOf()
            changed[offset] = (changed[offset].toInt() xor 1).toByte()
            assertThrows(IncorrectPkcs8Checksum::class.java) { reader.decode(changed) }
        }
    }

    @Test
    fun `other curves keep their original checksum reader`() {
        for (curve in listOf("ecdsa", "ed25519", "ethereum")) {
            assertSame(Pkcs8ChecksumCoder, decoder(curve))
        }
    }
}
