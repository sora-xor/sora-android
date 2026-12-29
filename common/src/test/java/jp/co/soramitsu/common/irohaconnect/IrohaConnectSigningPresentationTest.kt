package jp.co.soramitsu.common.irohaconnect

import org.junit.Assert.*
import org.junit.Test

class IrohaConnectSigningPresentationTest {
    private val now = IrohaConnectStdio.NOW
    private val key = IrohaConnectCrypto.publicKey(IrohaConnectStdio.seed)
    private val network = IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)
    private val payload = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/uranai-buy.bin")).use { it.readBytes() }

    @Test fun `actual TypeScript funded buy binds the controller deployment fees and transaction hash`() {
        assertEquals("0401f21f6f4663a7d5537360bbdab215f74258c9461b7ed284a678cf12e5f953624d128951abaa77e534eafebe148a5c3745",
            IrohaConnectIdentity.account(key).toHexString())
        assertEquals("testQｺUS3ｷaaｶヰﾛRkﾃgyYﾚMQｱFQ3ｶﾚﾁbPKﾔﾁﾕuﾕ98FJFｾzｽﾍﾙr4jWNKヰHｦfAﾒvgDDU8SJ",
            IrohaConnectIdentity.address(key))
        val review = UranaiOrder.review(payload, key, now)
        for (expected in listOf(
            "Market test-market", "Outcome index 0", "Transfer to vault 7 XOR", "Minimum shares 1",
            "Gas limit 200000", "Maximum fees 0.025 XOR", "Maximum total debit 7.025 XOR",
            "irohac1qyqqqqqqqqqqqq9rdnnncuwseflztqwhmppl0fyvc37w8gq9q6pxl",
            "test2F8zﾎtﾄNﾄij9B5EJXcヱhWJKtBxxﾄmﾛｶDqcﾍｻヱ79ｱjQヰcwｷﾏﾗtｾｺisﾜcﾀ3ﾏubDET7Q8",
            UranaiOrder.CODE, UranaiOrder.ABI, IrohaConnectUri.NETWORK_LITERAL,
        )) assertTrue(expected, review.contains(expected))
        val digest = IrohaConnectSigningPresentation.signingMessage(IrohaConnectSigningKind.TRANSACTION, payload, key, null)
        assertEquals("a4193dbffca57cdcc35b06eeff21387ee887a7c3678043b557b26b706e00be83", digest.toHexString())
    }

    @Test fun `standalone sale displays shares and proceeds and rejects lost bounds or inserted data`() {
        fun load(name: String) = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/$name.bin")).use { it.readBytes() }
        val sale = load("uranai-sell")
        fun review(bytes: ByteArray) =
            IrohaConnectSigningPresentation.review(IrohaConnectSigningKind.TRANSACTION, bytes, key, now)
        val details = requireNotNull(review(sale))
        for (line in listOf(
            "Uranai · Sell on Taira", "Market test-market", "Outcome index 1",
            "Shares to sell 7", "Minimum proceeds 4 XOR before fees",
            "Maximum fees 0.000000001 XOR", "Entrypoint sell · universal",
            UranaiOrder.CODE, UranaiOrder.ABI,
        )) assertTrue(line, details.contains(line))
        assertFalse(details.contains("Transfer to vault"))
        assertEquals("ca1ff7e8666b5ae1841be63a582acb0910080e124846f7c09083963fa6f5d9a5", IrohaConnectCrypto.transactionDigest(sale).toHexString())
        assertNull(review(load("uranai-sell-zero-floor")))
        assertNull(review(sale + 0))
        assertNull(review(sale.copyOf(sale.size - 1)))
        for (offset in listOf(6, 47, 114, 132, 227, 389, 1401, 1298, 966, 884, 1056)) {
            assertNull("Unexpected review for byte $offset",
                review(sale.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }))
        }
    }

    @Test fun `tampering or ambiguous payloads cannot receive a signing review`() {
        fun rejected(bytes: ByteArray, publicKey: ByteArray = key, clock: Long = now) {
            assertNull(IrohaConnectSigningPresentation.review(IrohaConnectSigningKind.TRANSACTION, bytes, publicKey, clock))
        }
        rejected(payload, ByteArray(32))
        rejected(payload, clock = now - 61_000)
        rejected(payload, clock = now + 900_000)
        rejected("Transfer XOR".toByteArray())
        rejected(payload.copyOf(32))
        rejected(payload + 0)
        rejected(ByteArray(16_385))
        // Network, authority, batch count and order, source, asset, amount, vault, deployment,
        // buy selector, argument frame, pointers, nonce, payer, fee asset, metadata and attachments.
        for (i in listOf(6, 47, 114, 124, 221, 263, 306, 322, 390, 443, 476, 506,
                562, 625, 730, 781, 830, 900, 985, 987, 1011, 1130, 1670, payload.lastIndex)) {
            rejected(payload.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() })
        }
    }

    @Test fun `fee caps are typed ordered and exact even for two components`() {
        // Rebuild only field 6 of the real fixture. No fee bytes are inferred from metadata.
        val nexus = payload.copyOfRange(1002, 1052)
        val pipeline = nexus.copyOf().also { it[1] = 1 }
        val gas = payload.copyOfRange(1053, 1063)
        fun field(bytes: ByteArray): ByteArray {
            require(bytes.size <= 127)
            return byteArrayOf(bytes.size.toByte()) + bytes
        }
        fun review(vararg limits: ByteArray, gasOption: ByteArray = gas, payer: Long = 0): String? {
            val vector = limits.fold(IrohaConnectWire.u64(limits.size.toLong())) { acc, item -> acc + field(item) }
            val fee = IrohaConnectWire.u32(payer) + field(field(vector) + field(gasOption))
            val changed = payload.copyOfRange(0, 986) + field(fee) + payload.copyOfRange(1063, payload.size)
            return IrohaConnectSigningPresentation.review(IrohaConnectSigningKind.TRANSACTION, changed, key, now)
        }
        val both = requireNotNull(review(nexus, pipeline))
        assertTrue(both.contains("Maximum Nexus fee 0.025 XOR"))
        assertTrue(both.contains("Maximum pipeline gas fee 0.025 XOR"))
        assertTrue(both.contains("Maximum total debit 7.050 XOR"))
        // Pinned executor::validate_signed_charge_limits rejects any charge with no matching cap.
        assertTrue(requireNotNull(review()).contains("Maximum fees 0 XOR"))
        assertNull(review(nexus, nexus))
        assertNull(review(pipeline, nexus))
        assertNull(review(nexus, payer = 1))
        assertNull(review(nexus, gasOption = byteArrayOf(0)))
        assertNull(review(nexus, gasOption = byteArrayOf(1, 8) + ByteArray(8)))
        assertNull(review(nexus.copyOf().also { it[1] = 2 })) // unknown charge
        assertNull(review(nexus.copyOf().also { it[7]++ })) // wrong asset
        assertNull(review(nexus.copyOf().also { it[44] = 0 })) // zero
        assertNull(review(nexus.copyOf().also { it[44] = -1 })) // negative
        assertNull(review(nexus.copyOf().also { it[46] = 10 })) // unsupported scale
    }

    @Test fun `only canonical recent Taira requests can be authenticated`() {
        val prefix = "iroha.app.request.network.v1\u0000".toByteArray() + network
        fun request(path: String) = prefix + ("POST\n" + path + "\n\n" + "a".repeat(64) + "\n" + now + "\n123").toByteArray()
        fun review(input: ByteArray, clock: Long = now) =
            IrohaConnectSigningPresentation.review(IrohaConnectSigningKind.RAW, input, key, clock)
        for (path in listOf("/v1/contracts/view", "/v1/contracts/call", "/v1/contracts/call/batch/prepare", "/v1/fees/quote")) {
            assertTrue(review(request(path))!!.contains(path))
        }
        val valid = request("/v1/contracts/view")
        assertNull(review(valid, now + 61_000))
        for (bad in listOf(
            valid + 10, valid + 0, valid.copyOf().also { it[31]++ }, ByteArray(32) { 65 },
            request("/v1/contracts/call?submit=true"), request("/v1/transactions"),
            "Please sign".toByteArray(), byteArrayOf(0, 0xff.toByte()), ByteArray(4097) { 65 },
        )) assertNull(review(bad))
        for (registration in listOf(null, IrohaConnectSigningKey(key, 1))) {
            assertThrows(IllegalArgumentException::class.java) {
                IrohaConnectSigningPresentation.signingMessage(IrohaConnectSigningKind.RAW, valid, key, registration)
            }
        }
    }
}
