package jp.co.soramitsu.xsubstrate.encrypt.keypair

import jp.co.soramitsu.xsubstrate.encrypt.junction.Junction
import jp.co.soramitsu.xsubstrate.encrypt.junction.JunctionType
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519SubstrateKeypairFactory
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.wipeKeypair
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Deriving a signing key leaves no copy of it, or of a key on the way to it, in memory. */
class KeypairCopiesTest {
    private val packed = ByteArray(96) { (it + 1).toByte() }

    private fun assertIs(first: Int, keypair: Sr25519Keypair) {
        assertArrayEquals(ByteArray(32) { (it + first).toByte() }, keypair.privateKey)
        assertArrayEquals(ByteArray(32) { (it + first + 32).toByte() }, keypair.nonce)
        assertArrayEquals(ByteArray(32) { (it + first + 64).toByte() }, keypair.publicKey)
    }

    @Test
    fun `what the library returned is overwritten once it is split`() {
        assertIs(1, Sr25519SubstrateKeypairFactory.takeKeypair(packed))
        assertArrayEquals(ByteArray(96), packed)
        val short = ByteArray(40) { 7 }
        assertThrows(IllegalArgumentException::class.java) { Sr25519SubstrateKeypairFactory.takeKeypair(short) }
        assertArrayEquals(ByteArray(40), short)
    }

    @Test
    fun `a derivation gets the exact key bytes and leaves neither them nor its answer`() {
        val parent = Sr25519SubstrateKeypairFactory.takeKeypair(packed.copyOf())
        val answer = ByteArray(96) { (it + 100).toByte() }
        lateinit var given: ByteArray
        val child = Sr25519SubstrateKeypairFactory.withKeypairBytes(parent) {
            assertArrayEquals(packed, it)
            given = it
            answer
        }
        assertIs(100, child)
        assertIs(1, parent)
        assertArrayEquals(ByteArray(96), given)
        assertArrayEquals(ByteArray(96), answer)

        assertThrows(IllegalStateException::class.java) {
            Sr25519SubstrateKeypairFactory.withKeypairBytes(parent) { given = it; error("no key") }
        }
        assertArrayEquals(ByteArray(96), given)
    }

    @Test
    fun `every key on the way to the last one is overwritten`() {
        val made = mutableListOf<Sr25519Keypair>()
        val factory = object : KeypairFactory<Sr25519Keypair> {
            override fun deriveFromSeed(seed: ByteArray) = next()
            override fun deriveChild(parent: Sr25519Keypair, junction: Junction): Sr25519Keypair {
                check(parent.privateKey.any { it != 0.toByte() })
                if (junction.type == JunctionType.SOFT) error("no child")
                return next()
            }
            override fun discard(keypair: Sr25519Keypair) = wipeKeypair(keypair)
            private fun next() = made.size.let { index ->
                Sr25519Keypair(ByteArray(32) { 9 }, ByteArray(32) { index.toByte() }, ByteArray(32) { 9 }).also(made::add)
            }
        }
        val hard = Junction(JunctionType.HARD, ByteArray(32))
        assertArrayEquals(ByteArray(32) { 2 }, factory.generate(ByteArray(32), listOf(hard, hard)).publicKey)
        assertArrayEquals(ByteArray(32) { 9 }, made.last().privateKey)
        made.dropLast(1).forEach {
            assertArrayEquals(ByteArray(32), it.privateKey)
            assertArrayEquals(ByteArray(32), it.nonce)
        }
        assertThrows(IllegalStateException::class.java) {
            factory.generate(ByteArray(32), listOf(Junction(JunctionType.SOFT, ByteArray(32))))
        }
        assertArrayEquals(ByteArray(32), made.last().privateKey)
    }
}
