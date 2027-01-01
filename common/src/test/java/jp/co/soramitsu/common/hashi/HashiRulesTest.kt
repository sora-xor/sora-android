package jp.co.soramitsu.common.hashi

import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthAbi
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.ethereum.EthereumKeyDerivation
import jp.co.soramitsu.common.ethereum.Rlp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dust, conversion, claim selection, halt and codec rules of the bridge. */
class HashiRulesTest {

    private fun hex(text: String) = EthHex.decode(text)

    private val usdt = HashiBridgeAsset(
        HashiAssetKind.SIDECHAIN,
        "0x0083a6b3fbc6edae06f115c8953ddd7cbfba0b74579d6ea190f96853073b76f4",
        18,
        hex("0xdac17f958d2ee523a2206206994597c13d831ec7"),
        6,
    )
    private val ether = HashiBridgeAsset(HashiAssetKind.SIDECHAIN, HashiBridgeContract.ETH_ASSET_ID, 18, ByteArray(20), 18)
    private val xor = HashiBridgeAsset(
        HashiAssetKind.THISCHAIN, HashiBridgeContract.XOR_ASSET_ID, 18, hex("0x1D03EbBd6bE00B805702dDe42313dcF44aC1a6Eb"), 18,
    )
    private val tbcd = HashiBridgeAsset(
        HashiAssetKind.THISCHAIN, HashiBridgeContract.TBCD_ASSET_ID, 18, hex("0xe2f3D42443605Fc4ad5bcE82F0e9BFffBCffA6Ca"), 18,
    )
    private val valAsset = HashiBridgeAsset(
        HashiAssetKind.SIDECHAIN_OWNED, HashiBridgeContract.VAL_ASSET_ID, 18, HashiBridgeContract.valToken, 18,
    )
    private val highDecimals = HashiBridgeAsset(HashiAssetKind.SIDECHAIN, "0x" + "01".repeat(32), 18, ByteArray(20) { 9 }, 24)

    // --- Dust and conversions ------------------------------------------------------------------

    @Test
    fun `outgoing Sidechain amounts are truncated to the token decimals (NonZeroDust)`() {
        assertEquals(BigInteger.TEN.pow(12), HashiAmounts.outgoingStep(usdt))
        assertEquals(6, HashiAmounts.outgoingScale(usdt))
        val amount = BigInteger("1234567891234567891") // 1.234567891234567891 USDT on SORA
        assertTrue(HashiAmounts.hasOutgoingDust(amount, usdt))
        assertFalse(HashiAmounts.hasOutgoingDust(BigInteger("1234567000000000000"), usdt))
        // Typed amounts with more decimals than the token has are refused, never truncated.
        assertNull(HashiAmounts.outgoingUnits(BigDecimal("1.2345671"), usdt))
        assertEquals(BigInteger("1234567000000000000"), HashiAmounts.outgoingUnits(BigDecimal("1.234567"), usdt))
        assertEquals(BigInteger("1234567000000000000"), HashiAmounts.outgoingUnits(BigDecimal("1.234567000"), usdt))
        assertNull(HashiAmounts.outgoingUnits(BigDecimal.ZERO, usdt))
        assertEquals(BigInteger("1"), HashiAmounts.outgoingUnits(BigDecimal("0.000000000000000001"), xor))
        assertNull(HashiAmounts.outgoingUnits(BigDecimal("0.0000000000000000001"), xor))
        assertEquals(BigInteger("1234567"), HashiAmounts.expectedEthAmount(BigInteger("1234567000000000000"), usdt, BigInteger.ONE))
        // 18 → 18 and owned assets have no dust rule.
        assertEquals(BigInteger.ONE, HashiAmounts.outgoingStep(ether))
        assertEquals(BigInteger.ONE, HashiAmounts.outgoingStep(xor))
        assertEquals(BigInteger.ONE, HashiAmounts.outgoingStep(valAsset))
        assertEquals(18, HashiAmounts.outgoingScale(xor))
        // More Ethereum decimals than SORA precision: multiplied, nothing dropped.
        assertEquals(BigInteger.ONE, HashiAmounts.outgoingStep(highDecimals))
        assertEquals(BigInteger.TEN.pow(6), HashiAmounts.expectedEthAmount(BigInteger.ONE, highDecimals, BigInteger.ONE))
    }

    @Test
    fun `owned outgoing amount converts precision like the pallet`() {
        // A SidechainOwned asset with 18 decimals on SORA and 6 on Ethereum (none is live today;
        // VAL is 18/18). The pallet converts it like a Sidechain asset but skips NonZeroDust.
        val owned = HashiBridgeAsset(HashiAssetKind.SIDECHAIN_OWNED, "0x" + "03".repeat(32), 18, ByteArray(20) { 7 }, 6)
        assertEquals(BigInteger("1234567"), HashiAmounts.expectedEthAmount(BigInteger("1234567000000000000"), owned, BigInteger.ONE))
        assertEquals(6, HashiAmounts.outgoingScale(owned))
        assertEquals(BigInteger.TEN.pow(12), HashiAmounts.outgoingStep(owned))
        // Digits the pallet would drop are refused, never sent.
        assertNull(HashiAmounts.outgoingUnits(BigDecimal("1.2345671"), owned))
        assertTrue(HashiAmounts.hasOutgoingDust(BigInteger("1234567891234567891"), owned))
        // VAL is unchanged.
        assertEquals(BigInteger.valueOf(5), HashiAmounts.expectedEthAmount(BigInteger.valueOf(5), valAsset, BigInteger.ONE))
        assertEquals(18, HashiAmounts.outgoingScale(valAsset))
    }

    @Test
    fun `owned assets multiply by the denomination factor and divide it back on deposit`() {
        val factor = BigInteger.TEN.pow(38)
        assertEquals(factor.multiply(BigInteger.valueOf(5)), HashiAmounts.expectedEthAmount(BigInteger.valueOf(5), tbcd, factor))
        // A deposit that is not a whole multiple of the factor would be cut: never offered.
        assertNull(HashiAmounts.incomingSoraAmount(BigInteger.TEN.pow(18), tbcd, factor))
        assertEquals(BigInteger.valueOf(3), HashiAmounts.incomingSoraAmount(factor.multiply(BigInteger.valueOf(3)), tbcd, factor))
        assertNull(HashiAmounts.incomingUnits(BigDecimal("1"), tbcd, factor))
    }

    @Test
    fun `incoming Max keeps only exact denomination and precision steps`() {
        val factor = BigInteger.TEN.pow(38)
        assertEquals(factor, HashiAmounts.maximumIncoming(factor.add(BigInteger.ONE), tbcd, factor))
        assertEquals(BigInteger.ZERO, HashiAmounts.maximumIncoming(factor.subtract(BigInteger.ONE), tbcd, factor))
        assertEquals(BigInteger.ZERO, HashiAmounts.maximumIncoming(BigInteger.ONE.negate(), ether, BigInteger.ONE))
        assertEquals(BigInteger.ZERO, HashiAmounts.maximumIncoming(BigInteger.ZERO, valAsset, BigInteger.ONE))
        val step = BigInteger.valueOf(3_000_000)
        assertEquals(step, HashiAmounts.maximumIncoming(BigInteger.valueOf(5_999_999), highDecimals, BigInteger.valueOf(3)))
        assertEquals(BigInteger.ONE, HashiAmounts.incomingSoraAmount(step, highDecimals, BigInteger.valueOf(3)))
    }

    @Test
    fun `incoming Max respects u128 before and after precision conversion`() {
        val limit = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        val huge = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)
        val factor = BigInteger.TEN.pow(38)
        assertNull(HashiAmounts.incomingSoraAmount(huge.add(BigInteger.ONE), tbcd, huge.add(BigInteger.ONE)))
        assertEquals(huge, HashiAmounts.maximumIncoming(huge.shiftLeft(1), tbcd, huge))
        assertEquals(limit.multiply(factor), HashiAmounts.maximumIncoming(huge, tbcd, factor))
        assertEquals(limit, HashiAmounts.maximumIncoming(huge, valAsset, BigInteger.ONE))
        val step = BigInteger.TEN.pow(6)
        assertEquals(limit.divide(step).multiply(step), HashiAmounts.maximumIncoming(huge, highDecimals, BigInteger.ONE))
        val maxUsdt = HashiAmounts.maximumIncoming(huge, usdt, BigInteger.ONE)
        assertEquals(limit.divide(BigInteger.TEN.pow(12)), maxUsdt)
        assertTrue(HashiSoraCalls.isU128(checkNotNull(HashiAmounts.incomingSoraAmount(maxUsdt, usdt, BigInteger.ONE))))
        assertNull(HashiAmounts.incomingSoraAmount(maxUsdt.add(BigInteger.ONE), usdt, BigInteger.ONE))
        val over = limit.divide(step).add(BigInteger.ONE).multiply(step)
        assertNull(HashiAmounts.incomingSoraAmount(over, highDecimals, BigInteger.ONE))
        assertNull(HashiAmounts.incomingUnits(BigDecimal(over, highDecimals.ethDecimals), highDecimals, BigInteger.ONE))
    }

    @Test
    fun `outgoing Max and typed amounts fit u128 and the converted uint256 payout`() {
        val limit = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        val wide = HashiBridgeAsset(HashiAssetKind.SIDECHAIN, usdt.assetId, 0, ByteArray(20) { 9 }, 77)
        assertEquals(BigInteger.ONE, HashiAmounts.maximumOutgoing(limit, wide, BigInteger.ONE))
        assertEquals(BigInteger.ZERO, HashiAmounts.maximumOutgoing(limit, wide, BigInteger.valueOf(2)))
        assertEquals(BigInteger.ONE, HashiAmounts.outgoingUnits(BigDecimal.ONE, wide))
        assertNull(HashiAmounts.outgoingUnits(BigDecimal("2"), wide))
        assertNull(HashiAmounts.outgoingUnits(BigDecimal.ONE, wide, BigInteger.valueOf(2)))
        assertEquals(limit, HashiAmounts.maximumOutgoing(limit.add(BigInteger.ONE), valAsset, BigInteger.ONE))
        assertNull(HashiAmounts.outgoingUnits(BigDecimal(limit.add(BigInteger.ONE), valAsset.soraPrecision), valAsset))
    }

    @Test
    fun `incoming amounts convert to SORA precision without losing anything`() {
        assertEquals(BigInteger("1500000000000000000"), HashiAmounts.incomingSoraAmount(BigInteger("1500000"), usdt, BigInteger.ONE))
        assertEquals(BigInteger.ONE, HashiAmounts.incomingStep(usdt, BigInteger.ONE))
        assertEquals(BigInteger.TEN.pow(6), HashiAmounts.incomingStep(highDecimals, BigInteger.ONE))
        assertNull(HashiAmounts.incomingSoraAmount(BigInteger("1000001"), highDecimals, BigInteger.ONE))
        assertEquals(BigInteger.ONE, HashiAmounts.incomingSoraAmount(BigInteger("1000000"), highDecimals, BigInteger.ONE))
        assertNull(HashiAmounts.incomingUnits(BigDecimal("0.000000000000000001999999"), highDecimals, BigInteger.ONE))
        assertEquals(BigInteger("1000000"), HashiAmounts.incomingUnits(BigDecimal("0.000000000000000001"), highDecimals, BigInteger.ONE))
        assertNull(HashiAmounts.incomingUnits(BigDecimal("1.0000001"), usdt, BigInteger.ONE))
        assertEquals(BigInteger("1500000"), HashiAmounts.incomingUnits(BigDecimal("1.5"), usdt, BigInteger.ONE))
        assertNull(HashiAmounts.incomingSoraAmount(BigInteger.ZERO, usdt, BigInteger.ONE))
        assertEquals(BigInteger("7"), HashiAmounts.incomingSoraAmount(BigInteger("7"), xor, BigInteger.ONE))
    }

    @Test
    fun `units convert back to decimals and precision conversion keeps the remainder`() {
        assertEquals(BigDecimal("1.234567"), HashiAmounts.fromUnits(BigInteger("1234567"), 6))
        assertEquals(3, HashiAmounts.decimalsOf(BigDecimal("1.23400")))
        assertEquals(0, HashiAmounts.decimalsOf(BigDecimal("100")))
        assertEquals(BigInteger.ZERO to BigInteger("5"), HashiAmounts.convertPrecision(18, 17, BigInteger("5")))
    }

    // --- Claim selection -----------------------------------------------------------------------

    private val recipient = ByteArray(20) { 0x42 }
    private val sig = listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1))

    private val approved = BigInteger("1234567")

    private fun request(currency: HashiCurrency, to: ByteArray = recipient) = HashiApprovedRequest(
        currency = currency, amount = approved, to = to, from = ByteArray(20) { 3 },
        txHash = ByteArray(32) { 4 }, signatures = sig,
    )

    @Test
    fun `token address of a Sidechain asset claims on the bridge by token`() {
        val claim = HashiClaimPlanner.plan(usdt, request(HashiCurrency.TokenAddress(usdt.ethToken)), recipient, approved)
        assertEquals(HashiClaimCall.Method.RECEIVE_BY_ETHEREUM_ASSET_ADDRESS, claim.method)
        assertArrayEquals(HashiBridgeContract.bridge, claim.contract)
        assertArrayEquals(EthAbi.selector("receiveByEthereumAssetAddress(address,uint256,address,address,bytes32,uint8[],bytes32[],bytes32[])"), claim.data.copyOf(4))
        // v = recovery id + 27 = 28 in the encoded array.
        assertTrue(EthHex.encode(claim.data).contains("000000000000000000000000000000000000000000000000000000000000001c"))
    }

    @Test
    fun `VAL claims mint on the VAL master with from last`() {
        val claim = HashiClaimPlanner.plan(valAsset, request(HashiCurrency.TokenAddress(HashiBridgeContract.valToken)), recipient, approved)
        assertEquals(HashiClaimCall.Method.MINT_TOKENS_BY_PEERS, claim.method)
        assertArrayEquals(HashiBridgeContract.valMaster, claim.contract)
        assertArrayEquals(
            EthAbi.selector("mintTokensByPeers(address,uint256,address,bytes32,uint8[],bytes32[],bytes32[],address)"),
            claim.data.copyOf(4),
        )
        assertFalse(claim.contract.contentEquals(HashiBridgeContract.legacyXorMaster))
    }

    @Test
    fun `asset id of a Thischain asset claims on the bridge by asset id`() {
        val claim = HashiClaimPlanner.plan(xor, request(HashiCurrency.AssetId(hex(xor.assetId))), recipient, approved)
        assertEquals(HashiClaimCall.Method.RECEIVE_BY_SIDECHAIN_ASSET_ID, claim.method)
        assertArrayEquals(HashiBridgeContract.bridge, claim.contract)
    }

    @Test
    fun `every other combination is refused`() {
        listOf(
            { HashiClaimPlanner.plan(xor, request(HashiCurrency.TokenAddress(xor.ethToken)), recipient, approved) },
            { HashiClaimPlanner.plan(usdt, request(HashiCurrency.AssetId(hex(usdt.assetId))), recipient, approved) },
            { HashiClaimPlanner.plan(usdt, request(HashiCurrency.TokenAddress(ByteArray(20) { 5 })), recipient, approved) },
            { HashiClaimPlanner.plan(xor, request(HashiCurrency.AssetId(hex(HashiBridgeContract.VAL_ASSET_ID))), recipient, approved) },
            { HashiClaimPlanner.plan(valAsset, request(HashiCurrency.TokenAddress(ByteArray(20) { 5 })), recipient, approved) },
            { HashiClaimPlanner.plan(usdt, request(HashiCurrency.TokenAddress(usdt.ethToken), to = ByteArray(20)), recipient, approved) },
            { HashiClaimPlanner.plan(usdt, request(HashiCurrency.TokenAddress(usdt.ethToken), to = ByteArray(20)), ByteArray(20), approved) },
            { HashiClaimPlanner.plan(usdt, request(HashiCurrency.TokenAddress(usdt.ethToken)), recipient, approved.add(BigInteger.ONE)) },
        ).forEach { attempt ->
            assertTrue(runCatching { attempt() }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun `fallback claim gas follows the web app`() {
        assertEquals(BigInteger.valueOf(211_000), HashiClaimPlanner.fallbackGas(valAsset))
        assertEquals(BigInteger.valueOf(184_000), HashiClaimPlanner.fallbackGas(xor))
        assertEquals(BigInteger.valueOf(155_000), HashiClaimPlanner.fallbackGas(ether))
        assertEquals(BigInteger.valueOf(181_000), HashiClaimPlanner.fallbackGas(usdt))
        assertTrue(ether.isNativeEther)
        assertFalse(usdt.isNativeEther)
    }

    @Test
    fun `dispatch errors that mean paused are recognised`() {
        assertTrue(HashiSoraErrors.meansPaused("EthBridge.RecoveryHalted"))
        assertFalse(HashiSoraErrors.meansPaused("EthBridge.NonZeroDust"))
        assertFalse(HashiSoraErrors.meansPaused(null))
    }

    // --- Codecs -----------------------------------------------------------------------------------

    @Test
    fun `RLP encodes the yellow paper examples`() {
        assertEquals("0x83646f67", EthHex.encode(Rlp.encode(Rlp.bytes("dog".toByteArray()))))
        assertEquals(
            "0xc88363617483646f67",
            EthHex.encode(Rlp.encode(Rlp.list(Rlp.bytes("cat".toByteArray()), Rlp.bytes("dog".toByteArray())))),
        )
        assertEquals("0x80", EthHex.encode(Rlp.encode(Rlp.scalar(0))))
        assertEquals("0x0f", EthHex.encode(Rlp.encode(Rlp.scalar(15))))
        assertEquals("0x820400", EthHex.encode(Rlp.encode(Rlp.scalar(1024))))
        assertEquals("0xc0", EthHex.encode(Rlp.encode(Rlp.list(emptyList()))))
        val lorem = "Lorem ipsum dolor sit amet, consectetur adipisicing elit".toByteArray()
        assertEquals("0xb838" + EthHex.encode(lorem, withPrefix = false), EthHex.encode(Rlp.encode(Rlp.bytes(lorem))))
    }

    @Test
    fun `the wallet's own RLP reads back item for item, and anything damaged is refused`() {
        val long = ByteArray(60) { it.toByte() }
        val encoded = Rlp.encode(
            Rlp.list(Rlp.scalar(1), Rlp.scalar(0), Rlp.bytes(long), Rlp.list(emptyList()), Rlp.bytes("dog".toByteArray())),
        )
        val items = Rlp.readList(encoded)
        assertEquals(5, items.size)
        assertArrayEquals(byteArrayOf(1), items[0])
        assertArrayEquals(ByteArray(0), items[1])
        assertArrayEquals(long, items[2])
        assertNull("a nested list", items[3])
        assertArrayEquals("dog".toByteArray(), items[4])
        // With a type byte in front (EIP-1559), read from offset 1.
        assertEquals(5, Rlp.readList(byteArrayOf(2) + encoded, 1).size)
        // Cut short, with bytes after it, a length past the end, not a list, empty.
        for (damaged in listOf(encoded.copyOf(encoded.size - 1), encoded + 0, byteArrayOf(0xc3.toByte(), 0x83.toByte(), 1), byteArrayOf(0x83.toByte(), 1, 2, 3), ByteArray(0))) {
            assertTrue(runCatching { Rlp.readList(damaged) }.exceptionOrNull() is IllegalArgumentException)
        }
        // A long length that does not need the long form, or a length of length too big.
        assertTrue(runCatching { Rlp.readList(byteArrayOf(0xf8.toByte(), 1, 0x01)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { Rlp.readList(byteArrayOf(0xff.toByte(), 0x7f, -1, -1, -1, -1, -1, -1, -1)) }.exceptionOrNull() is IllegalArgumentException)
        // One byte below 0x80 written with a length in front.
        assertTrue(runCatching { Rlp.readList(byteArrayOf(0xc2.toByte(), 0x81.toByte(), 0x05)) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `a saved transaction reads back only when it is exactly what the wallet writes`() {
        val to = ByteArray(20) { 7 }
        val signature = jp.co.soramitsu.common.ethereum.EthSignature(ByteArray(32) { 2 }, ByteArray(32) { 3 }, 1)
        val transaction = jp.co.soramitsu.common.ethereum.Eip1559Transaction(
            1_337_001L, BigInteger.ZERO, BigInteger.ONE, BigInteger.TEN, BigInteger.valueOf(60_000), to, BigInteger.ZERO, ByteArray(0),
        )
        val raw = transaction.signedSerialized(signature)
        val saved = jp.co.soramitsu.common.ethereum.Eip1559Transaction.readSigned(raw)
        assertEquals(BigInteger.valueOf(1_337_001), saved.chainId)
        assertEquals(BigInteger.ZERO, saved.nonce)
        assertEquals(BigInteger.valueOf(60_000), saved.gasLimit)
        assertArrayEquals(to, saved.to)
        assertEquals(0, saved.data.size)
        fun signed(nonce: Rlp.Item, accessList: Rlp.Item) = byteArrayOf(2) + Rlp.encode(
            Rlp.list(
                Rlp.scalar(1_337_001L), nonce, Rlp.scalar(1), Rlp.scalar(10), Rlp.scalar(60_000), Rlp.bytes(to), Rlp.scalar(0),
                Rlp.bytes(ByteArray(0)), accessList, Rlp.scalar(1), Rlp.bytes(ByteArray(32) { 2 }), Rlp.bytes(ByteArray(32) { 3 }),
            ),
        )
        assertArrayEquals(raw, signed(Rlp.scalar(0), Rlp.list(emptyList())))
        // A nonce with a leading zero, or an access list that is not empty: not the wallet's bytes.
        for (damaged in listOf(signed(Rlp.bytes(byteArrayOf(0, 5)), Rlp.list(emptyList())), signed(Rlp.scalar(0), Rlp.list(Rlp.bytes(to))))) {
            assertTrue(runCatching { jp.co.soramitsu.common.ethereum.Eip1559Transaction.readSigned(damaged) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test
    fun `revert reasons are read from Error(string) data`() {
        val data = EthAbi.selector("Error(string)") +
            EthAbi.uintWord(BigInteger.valueOf(32)) + EthAbi.uintWord(BigInteger.valueOf(19)) +
            "txHash already used".toByteArray().copyOf(32)
        assertEquals("txHash already used", EthAbi.decodeRevertReason(data))
        assertNull(EthAbi.decodeRevertReason(ByteArray(4)))
        assertNull(EthAbi.decodeRevertReason(EthAbi.selector("Error(string)") + ByteArray(31)))
    }

    @Test
    fun `quantities and fixed values are strict`() {
        assertEquals(BigInteger.ZERO, EthHex.parseQuantity("0x0"))
        assertEquals(BigInteger.valueOf(255), EthHex.parseQuantity("0xff"))
        assertEquals("0x0", EthHex.quantity(BigInteger.ZERO))
        assertTrue(runCatching { EthHex.parseQuantity("12") }.isFailure)
        assertTrue(runCatching { EthHex.decode("0x123") }.isFailure)
        assertTrue(runCatching { EthHex.decode("0xzz") }.isFailure)
        assertTrue(runCatching { EthHex.toFixed(BigInteger.ONE.shiftLeft(256), 32) }.isFailure)
        assertTrue(runCatching { EthAbi.decodeBool(EthAbi.uintWord(BigInteger.TWO)) }.isFailure)
        assertTrue(runCatching { EthAbi.decodeAddress(ByteArray(32) { 1 }) }.isFailure)
    }

    @Test
    fun `BIP-32 paths are parsed strictly and an invalid phrase is refused`() {
        assertEquals(
            listOf(0x8000002cL, 0x8000003cL, 0x80000000L, 0L, 0L),
            EthereumKeyDerivation.parsePath("m/44'/60'/0'/0/0"),
        )
        assertTrue(runCatching { EthereumKeyDerivation.parsePath("44'/60'") }.isFailure)
        assertTrue(runCatching { EthereumKeyDerivation.parsePath("m/2147483648") }.isFailure)
        assertTrue(runCatching { EthereumKeyDerivation.derive("abandon abandon") }.isFailure)
        // Separators and spacing of the stored text do not change the account.
        val canonical = EthereumKeyDerivation.derive("bottom drive obey lake curtain smoke basket hold race lonely fit walk")
        val spaced = EthereumKeyDerivation.derive("  bottom drive obey lake curtain smoke\nbasket hold  race lonely fit walk ")
        assertArrayEquals(canonical.address, spaced.address)
        canonical.destroy()
        spaced.destroy()
    }
}
