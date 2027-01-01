package jp.co.soramitsu.common.util.json_decoder

import jp.co.soramitsu.xcrypto.encryption.BaseKeypair
import jp.co.soramitsu.xcrypto.encryption.Keypair
import jp.co.soramitsu.xsubstrate.encrypt.MultiChainEncryption
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.JsonContentDecoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.JsonContentEncoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.checksumcoder.Pkcs8ChecksumCoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.decode
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.encode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The copies of a key that a JSON export or import makes on the way are wiped, the key is not. */
class JsonContentWipeTest {
    private val key = ByteArray(32) { 1 }
    private val public = ByteArray(32) { 2 }
    private val copy = ByteArray(64) { 3 }

    private fun encoder(secret: ByteArray, frame: (List<ByteArray>) -> ByteArray) = object : JsonContentEncoder {
        override val secretEncoder = object : JsonContentEncoder.SecretEncoder {
            override fun encode(keypair: Keypair, seed: ByteArray?) = listOf(secret, keypair.publicKey)
        }
        override val checksumEncoder = object : JsonContentEncoder.ChecksumEncoder {
            override fun encode(values: List<ByteArray>) = frame(values)
        }
    }

    private fun decoder(slices: List<ByteArray>, read: (List<ByteArray>) -> Keypair) = object : JsonContentDecoder {
        override val checksumDecoder = object : JsonContentDecoder.ChecksumDecoder {
            override fun decode(data: ByteArray) = slices
        }
        override val secretDecoder = object : JsonContentDecoder.SecretDecoder {
            override fun decode(data: List<ByteArray>) =
                JsonContentDecoder.SecretDecoder.DecodedSecret(null, MultiChainEncryption.Ethereum, read(data))
        }
    }

    @Test
    fun `an export wipes the encoded copy and never the key it was given`() {
        val keypair = BaseKeypair(privateKey = key, publicKey = public)
        val expected = Pkcs8ChecksumCoder.encode(listOf(copy.copyOf(), public))

        assertArrayEquals(expected, encoder(copy, Pkcs8ChecksumCoder::encode).encode(keypair, null))
        assertArrayEquals(ByteArray(64), copy)

        // Other curves put the caller's own key in the frame.
        encoder(key, Pkcs8ChecksumCoder::encode).encode(keypair, null)
        assertArrayEquals(ByteArray(32) { 1 }, key)
        assertArrayEquals(ByteArray(32) { 2 }, public)
    }

    @Test
    fun `an export that fails wipes the encoded copy`() {
        assertThrows(IllegalStateException::class.java) {
            encoder(copy) { error("no frame") }.encode(BaseKeypair(key, public), null)
        }
        assertArrayEquals(ByteArray(64), copy)
    }

    @Test
    fun `an import wipes the slice it read and never the key it returns`() {
        val result = decoder(listOf(copy, public)) { BaseKeypair(privateKey = key, publicKey = it[1]) }
            .decode(ByteArray(0))
        assertArrayEquals(ByteArray(64), copy)
        assertArrayEquals(ByteArray(32) { 1 }, result.keypair.privateKey)
        assertArrayEquals(ByteArray(32) { 2 }, result.keypair.publicKey)

        val slice = ByteArray(32) { 4 }
        val kept = decoder(listOf(slice, public)) { BaseKeypair(privateKey = it[0], publicKey = it[1]) }
            .decode(ByteArray(0))
        assertArrayEquals(ByteArray(32) { 4 }, kept.keypair.privateKey)
    }

    @Test
    fun `an import that fails wipes the slice it read`() {
        assertThrows(IllegalStateException::class.java) {
            decoder(listOf(copy, public)) { error("not a key") }.decode(ByteArray(0))
        }
        assertArrayEquals(ByteArray(64), copy)
    }
}
