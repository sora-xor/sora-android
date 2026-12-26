package jp.co.soramitsu.common.ethereum

import java.math.BigInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SavedEthereumTransactionTest {

    private val order = Secp256k1.order
    private val half = order.shiftRight(1)
    private val one = BigInteger.ONE
    private val zero = BigInteger.ZERO
    private val transaction = Eip1559Transaction(
        1L, zero, one, BigInteger.TWO, BigInteger.valueOf(21_000), ByteArray(20), zero, byteArrayOf(),
    )

    // Build the exact twelve-item wire representation independently of EthSignature's validation.
    private fun wire(
        r: BigInteger = one,
        s: BigInteger = one,
        parity: Long = 0,
        chainId: BigInteger = one,
        nonce: Rlp.Item = Rlp.scalar(0),
        accessList: Rlp.Item = Rlp.list(emptyList()),
    ) = byteArrayOf(2) + Rlp.encode(
        Rlp.list(
            Rlp.scalar(chainId), nonce, Rlp.scalar(1), Rlp.scalar(2), Rlp.scalar(21_000),
            Rlp.bytes(ByteArray(20)), Rlp.scalar(0), Rlp.bytes(byteArrayOf()), accessList,
            Rlp.scalar(parity), Rlp.scalar(r), Rlp.scalar(s),
        ),
    )

    private fun rejected(raw: ByteArray) {
        assertThrows(IllegalArgumentException::class.java) { Eip1559Transaction.readSigned(raw) }
    }

    @Test
    fun `the canonical zero signature from the saved history counterexample is refused`() {
        rejected(wire(zero, zero))
    }

    @Test
    fun `saved r must be positive and smaller than the curve order`() {
        rejected(wire(r = zero))
        rejected(wire(r = order))
        rejected(wire(r = order + one))
    }

    @Test
    fun `saved s must be positive and in the lower half of the order`() {
        rejected(wire(s = zero))
        rejected(wire(s = half + one))
        rejected(wire(s = order - one))
        rejected(wire(s = order))
    }

    @Test
    fun `a high s twin with reversed parity is rejected`() {
        val signed = transaction.sign(EthHex.toFixed(one, 32))
        val signature = signed.signature
        assertArrayEquals(signed.raw, wire(signature.rValue, signature.sValue, signature.yParity.toLong()))
        rejected(wire(signature.rValue, order - signature.sValue, 1L - signature.yParity))
    }

    @Test
    fun `valid scalar widths alone cannot admit an unrecoverable curve point`() {
        // No secp256k1 point has x = 5.
        rejected(wire(r = BigInteger.valueOf(5)))
    }

    @Test
    fun `only parity zero or one and the canonical empty access list are accepted`() {
        rejected(wire(parity = 2))
        rejected(wire(parity = 27))
        rejected(wire(nonce = Rlp.bytes(byteArrayOf(0))))
        rejected(wire(accessList = Rlp.list(Rlp.bytes(ByteArray(20)))))
        rejected(wire() + 0)
    }

    @Test
    fun `signature checks apply before serializing as well as when reading`() {
        fun signature(r: BigInteger, s: BigInteger, parity: Int = 1) =
            EthSignature(EthHex.toFixed(r, 32), EthHex.toFixed(s, 32), parity)
        for ((r, s) in listOf(zero to one, order to one, one to zero, one to half + one)) {
            assertThrows(IllegalArgumentException::class.java) { signature(r, s) }
        }
        assertThrows(IllegalArgumentException::class.java) { signature(one, one, -1) }
        assertThrows(IllegalArgumentException::class.java) { signature(one, one, 2) }
        assertEquals(order - one, signature(order - one, half).rValue)
        assertEquals(half, signature(one, half).sValue)
        for (p in 0L..1L) {
            assertEquals(one, Eip1559Transaction.readSigned(wire(one, half, p)).chainId)
        }
    }

    @Test
    fun `a signature cannot become invalid through a reference to its scalar bytes`() {
        val signed = transaction.sign(EthHex.toFixed(one, 32))
        signed.signature.r.fill(0)
        signed.signature.s.fill(0)
        assertArrayEquals(signed.raw, transaction.signedSerialized(signed.signature))
    }

    @Test
    fun `destination and calldata cannot change after the signing preimage is read`() {
        val to = ByteArray(20) { 1 }
        val data = byteArrayOf(2, 3)
        val tx = Eip1559Transaction(1, zero, one, one, BigInteger.valueOf(21_000), to, zero, data)
        val input = tx.unsignedSerialized()
        to.fill(0)
        data.fill(0)
        tx.to.fill(0)
        tx.data.fill(0)
        assertArrayEquals(input, tx.unsignedSerialized())
        val saved = Eip1559Transaction.readSigned(tx.sign(EthHex.toFixed(one, 32)).raw)
        assertArrayEquals(ByteArray(20) { 1 }, saved.to)
        assertArrayEquals(byteArrayOf(2, 3), saved.data)
    }

    @Test
    fun `reading a signed transaction cannot change its wire bytes or digest`() {
        val signed = transaction.sign(EthHex.toFixed(one, 32))
        val raw = signed.rawHex
        val hash = signed.hashHex
        signed.raw.fill(0)
        signed.hash.fill(0)
        assertEquals(raw, signed.rawHex)
        assertEquals(hash, signed.hashHex)
        assertArrayEquals(signed.hash, Eip1559Transaction.readSigned(signed.raw).hash)
    }

    @Test
    fun `recovered sender and saved payment bytes remain bound to the hash`() {
        val tx = Eip1559Transaction(1, zero, one, one, BigInteger.valueOf(21_000), ByteArray(20) { 1 }, zero, byteArrayOf(2))
        val signed = tx.sign(EthHex.toFixed(one, 32))
        val saved = Eip1559Transaction.readSigned(signed.raw)
        val expected = Eip1559Transaction.readSigned(signed.raw)
        saved.from.fill(0)
        saved.to.fill(0)
        saved.data.fill(0)
        saved.hash.fill(0)
        assertArrayEquals(expected.from, saved.from)
        assertArrayEquals(expected.to, saved.to)
        assertArrayEquals(expected.data, saved.data)
        assertArrayEquals(signed.hash, saved.hash)
    }

    @Test
    fun `signed bytes round trip with the expected sender and hash`() {
        for (scalar in listOf(one, BigInteger.TWO, order - one)) {
            val key = EthHex.toFixed(scalar, 32)
            val sender = EthAddress.fromPublicKey(Secp256k1.publicKeyUncompressed(key))
            val signed = transaction.sign(key, expectedFrom = sender)
            val saved = Eip1559Transaction.readSigned(signed.raw)
            assertArrayEquals(signed.hash, saved.hash)
            assertArrayEquals(sender, saved.from)
            assertArrayEquals(transaction.to, saved.to)
            assertArrayEquals(transaction.data, saved.data)
            assertEquals(transaction.nonce, saved.nonce)
            val recovered = checkNotNull(EthereumSigner.recoverPublicKey(transaction.signingHash(), signed.signature))
            assertArrayEquals(sender, EthAddress.fromPublicKey(recovered))
        }
    }

    @Test
    fun `the reader accepts the full positive Long chain ID range and refuses larger scalars`() {
        rejected(wire(chainId = zero))
        rejected(wire(chainId = one.shiftLeft(63)))
        val key = EthHex.toFixed(one, 32)
        for (id in listOf((1L shl 62) - 1L, 1L shl 62, Long.MAX_VALUE)) {
            val tx = Eip1559Transaction(
                id, zero, one, BigInteger.TWO, BigInteger.valueOf(21_000), ByteArray(20), zero, byteArrayOf(),
            )
            val signed = tx.sign(key)
            val saved = Eip1559Transaction.readSigned(signed.raw)
            assertEquals(BigInteger.valueOf(id), saved.chainId)
            assertArrayEquals(signed.hash, saved.hash)
        }
    }
}
