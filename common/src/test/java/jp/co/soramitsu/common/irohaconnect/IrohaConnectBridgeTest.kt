package jp.co.soramitsu.common.irohaconnect

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.math.BigInteger
import java.net.URLEncoder
import java.util.Base64
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** `bridge-transfer.json` comes from the encoder of the TONSWAP website, by way of Fearless Wallet. */
class IrohaConnectBridgeTest {
    private val vector = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/bridge-transfer.json"))
        .use { JsonParser.parseReader(it.reader()).asJsonObject }
    private fun JsonObject.text(name: String) = get(name).asString
    private fun JsonObject.payload(name: String = "payload"): ByteArray = Base64.getDecoder().decode(text(name))
    private fun route(name: String) = vector.getAsJsonObject(name)
    /** An order of the test wallet on its network. The binding inside does not cover the network. */
    private fun order(name: String) = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/$name")).use { it.readBytes() }
        .also { IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL).copyInto(it, NETWORK_ID) }

    private val key = Base64.getDecoder().decode(vector.text("publicKey"))
    private val networkId = vector.text("networkIdHex").hexToByteArray()
    private val now = vector.get("created").asLong
    private val transfer = vector.payload()

    private val buy = order("uranai-buy.bin")
    private val sell = order("uranai-sell.bin")
    private val appKeys = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ByteArray(64) { it.toByte() })
    private val seed = IrohaConnectStdio.seed
    private val walletKey = IrohaConnectCrypto.publicKey(seed)

    @After fun tearDown() = appKeys.destroy()

    private fun review(
        payload: ByteArray,
        publicKey: ByteArray = key,
        network: ByteArray = networkId,
        clock: Long = now,
    ) = BridgeTransferReview.review(payload, publicKey, network, clock)

    /** Changes the message inside its frame and gives the frame a right checksum again. */
    private fun edited(payload: ByteArray = transfer, change: (ByteArray) -> Unit): ByteArray {
        val start = (0 until payload.size).first { payload.copyOfRange(it, minOf(it + 4, payload.size)).contentEquals("NRT0".toByteArray()) }
        val size = payload[start + 23].toInt()
        val message = payload.copyOfRange(start + FRAME, start + FRAME + size).also(change)
        return payload.copyOf().also {
            ConnectNorito.frame("iroha_data_model::isi::sccp::RecordSccpMessage", message).copyInto(it, start)
        }
    }

    private fun mantissa(value: Long): (ByteArray) -> Unit = { message ->
        for (i in 0..1) message[MANTISSA + i] = (value shr (8 * i)).toByte()
    }

    @Test fun `every route shows what its bytes say`() {
        val ton = vector.text("recipient")
        for ((payload, hash, expected) in listOf(
            Triple(transfer, vector.text("signingHash"), listOf("XOR", "TON Testnet", ton)),
            Triple(vector.payload("kusd"), vector.text("kusdSigningHash"), listOf("KUSD", "TON Testnet", ton)),
            route("solana").let { Triple(it.payload(), it.text("signingHash"), listOf("XOR", "Solana Testnet", it.text("recipient"))) },
            route("ethereum").let { Triple(it.payload(), it.text("signingHash"), listOf("XOR", "Ethereum Sepolia Testnet", it.text("recipient"))) },
        )) {
            val (symbol, destination, recipient) = expected
            assertEquals(
                IrohaConnectBridgeTransfer("12.375", symbol, destination, recipient, "0.25", 3, false, now + 120_000, 7),
                review(payload),
            )
            assertEquals(hash, IrohaConnectCrypto.transactionDigest(payload).toHexString())
        }
    }

    @Test fun `an amount above the first limit is shown with a notice and is not refused`() {
        val above = requireNotNull(review(vector.payload("aboveLimit")))
        assertTrue(above.isAboveFirstLimit)
        assertTrue(above.amount.toBigDecimal() > 1_000.toBigDecimal())
        val at = requireNotNull(review(vector.payload("atLimit")))
        assertEquals("1000", at.amount)
        assertFalse(at.isAboveFirstLimit)
    }

    @Test fun `only the four testnet routes are known`() {
        for (tag in 0..255) {
            // A TON recipient fits only the TON routes, so take the payload of each form.
            for (payload in listOf(transfer, route("solana").payload(), route("ethereum").payload())) {
                val shown = review(edited(payload) { it[NETWORK] = tag.toByte() })
                val fits = when (payload.size) {
                    transfer.size -> tag == 69 || tag == 70
                    route("solana").payload().size -> tag == 71
                    else -> tag == 72
                }
                assertEquals("tag $tag", fits, shown != null)
            }
        }
        for (byte in 1..3) assertNull(review(edited { it[NETWORK + byte] = 1 }))
        assertNull(review(vector.payload("otherRoute")))
        // The tag alone says which token is locked, so a wallet can never show another one for it.
        assertEquals("KUSD", review(edited { it[NETWORK] = 70 })?.symbol)
        assertEquals("XOR", review(edited(vector.payload("kusd")) { it[NETWORK] = 69 })?.symbol)
    }

    @Test fun `a recipient that the bridge cannot pay is refused`() {
        for (name in listOf("masterchain", "emptyAccount", "shortRecipient")) assertNull(name, review(vector.payload(name)))
        for ((name, size) in listOf("solana" to 32, "ethereum" to 20)) {
            assertNull(name, review(edited(route(name).payload()) { it.fill(0, it.size - size) }))
        }
    }

    @Test fun `an amount or revision that the bridge cannot carry is refused`() {
        assertEquals("1.2375", review(edited { it[SCALE] = 4 })?.amount)
        assertEquals("0.000012375", review(edited { it[SCALE] = 9 })?.amount)
        assertNull(review(edited { it[SCALE] = 10 }))
        assertNull(review(edited(change = mantissa(12_370)))) // 12.370
        assertNull(review(edited(change = mantissa(0))))
        assertNull(review(edited(change = mantissa(-12_375))))
        assertNull(review(edited(change = mantissa(75)))) // 75 needs one byte only
        assertNull(review(edited { it.fill(0, REVISION, REVISION + 4) }))
        assertEquals(4L, review(edited { it[REVISION] = 4 })?.routeRevision)
    }

    /** What a target can take is counted in 10^-9: 96 bits on TON, 64 on Solana and 128 on Ethereum. */
    @Test fun `each network has its own largest amount`() {
        fun payload(tag: Int, units: BigInteger, recipient: ByteArray): ByteArray {
            fun u32(value: Int) = IrohaConnectWire.u32(value.toLong())
            fun vector(bytes: ByteArray) = IrohaConnectWire.u64(bytes.size.toLong()) + bytes
            val zeros = generateSequence(0) { it + 1 }.first { it == 9 || units.mod(BigInteger.TEN.pow(it + 1)).signum() != 0 }
            val mantissa = (units / BigInteger.TEN.pow(zeros)).toByteArray().reversedArray()
            val message = field(u32(tag)) + field(u32(3)) +
                field(field(u32(mantissa.size) + mantissa) + field(u32(9 - zeros))) + field(vector(recipient))
            val frame = ConnectNorito.frame("iroha_data_model::isi::sccp::RecordSccpMessage", message)
            val wireId = field("iroha.instruction.v1::sccp::RecordSccpMessage".toByteArray())
            val instruction = field(wireId) + field(vector(frame))
            val executable = u32(0) + field(IrohaConnectWire.u64(1) + field(instruction))
            // The first three fields and everything after the executable stay as the website wrote them.
            val head = 1 + 37 + 1 + 58 + 1 + 8
            val executableLength = (transfer[head].toInt() and 127) or (transfer[head + 1].toInt() shl 7)
            return transfer.copyOfRange(0, head) + field(executable) + transfer.copyOfRange(head + 2 + executableLength, transfer.size)
        }
        val account = ByteArray(32) { 7 }
        assertEquals("12.375", review(payload(69, 12_375_000_000L.toBigInteger(), ByteArray(4) + account))?.amount)
        for ((tag, bits, recipient) in listOf(
            Triple(69, 96, ByteArray(4) + account), Triple(70, 96, ByteArray(4) + account),
            Triple(71, 64, account), Triple(72, 128, ByteArray(20) { 7 }),
        )) {
            val limit = BigInteger.ONE.shiftLeft(bits)
            assertEquals(
                limit.subtract(BigInteger.ONE).toBigDecimal(9).stripTrailingZeros().toPlainString(),
                review(payload(tag, limit - BigInteger.ONE, recipient))?.amount,
            )
            assertNull("tag $tag", review(payload(tag, limit, recipient)))
        }
    }

    @Test fun `every altered missing or extra byte is refused or shown`() {
        val original = requireNotNull(review(transfer))
        // One bit says whether the cap is for the network's own fee or for gas. The account pays at most the same amount.
        val feeKind = transfer.indexOfNonce() + 24
        assertArrayEquals(byteArrayOf(4, 0, 0, 0, 0), transfer.copyOfRange(feeKind - 1, feeKind + 4))
        for (index in transfer.indices) for (bit in 0..7) {
            val changed = review(transfer.copyOf().also { it[index] = (it[index].toInt() xor (1 shl bit)).toByte() })
            if (index != feeKind || bit != 0) assertNotEquals("byte $index bit $bit", original, changed)
            // Only the clock, the nonce and the fee have no checksum of their own. The fee is on the screen, the clock
            // is limited, and the nonce moves nothing.
            if (changed != null) assertEquals(
                original.copy(maximumFee = changed.maximumFee, expiresAtMillis = changed.expiresAtMillis, nonce = changed.nonce), changed)
        }
        for (size in transfer.indices) assertNull(review(transfer.copyOf(size)))
        for (extra in listOf(0, 1, 255)) assertNull(review(transfer + extra.toByte()))
        // With a right checksum a changed message is another transfer, and the screen says so.
        val size = transfer.size
        edited { message ->
            for (index in message.indices) for (bit in 0..7) {
                val changed = edited { it[index] = (it[index].toInt() xor (1 shl bit)).toByte() }
                assertEquals(size, changed.size)
                assertNotEquals("message byte $index bit $bit", original, review(changed))
            }
        }
    }

    @Test fun `a transfer may carry a nonce other than zero`() {
        val at = transfer.indexOfNonce()
        fun with(option: ByteArray) = review(transfer.copyOfRange(0, at) + option + transfer.copyOfRange(at + 7, transfer.size))
        assertEquals(7L, with(byteArrayOf(6, 1, 4, 7, 0, 0, 0))?.nonce)
        assertEquals(0xffff_ffffL, with(byteArrayOf(6, 1, 4, -1, -1, -1, -1))?.nonce)
        val none = requireNotNull(with(byteArrayOf(1, 0)))
        assertNull(none.nonce)
        assertEquals(requireNotNull(review(transfer)).copy(nonce = null), none)
        assertNull(with(byteArrayOf(6, 1, 4, 0, 0, 0, 0)))
        assertNull(with(byteArrayOf(6, 2, 4, 7, 0, 0, 0)))
        assertNull(with(byteArrayOf(5, 1, 3, 7, 0, 0)))
        assertNull(with(byteArrayOf(2, 0, 0)))
    }

    /** The field after the lifetime: its length 6, present, length 4, then the number 7 of the fixture. */
    private fun ByteArray.indexOfNonce(): Int {
        val field = byteArrayOf(6, 1, 4, 7, 0, 0, 0)
        return (0..size - field.size).single { copyOfRange(it, it + field.size).contentEquals(field) }
    }

    @Test fun `only a current transfer of this account on this network can be reviewed`() {
        assertNull(review(transfer, publicKey = ByteArray(32) { 1 }))
        assertNull(review(transfer, network = IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)))
        assertNotNull(review(transfer, clock = now + 119_999))
        assertNull(review(transfer, clock = now + 120_000))
        assertNotNull(review(transfer, clock = now - 15_000))
        assertNull(review(transfer, clock = now - 15_001))
    }

    @Test fun `a link names the network and the address of the wallet and nothing else`() {
        val otherId = "hash:" + "1".repeat(64) + "#4667" // The id of the fixtures. No network has it.
        for (version in 1..2) for (hasBridge in listOf(false, true)) {
            val launch = IrohaConnectUri.parse(link(version), hasBridge)
            assertEquals(hasBridge, launch.hasBridge)
            assertEquals(IrohaConnectUri.TORII_ROOT, launch.node.toString())
            assertTrue(launch.networkName.endsWith(IrohaConnectUri.TORII_ROOT))
            assertEquals(IrohaConnectUri.TORII_ROOT.replace("https:", "wss:") + "/v1/connect/ws?sid=${launch.sidBase64Url}&role=wallet",
                launch.webSocketUri.toString())
            assertEquals(IrohaConnectUriError.NETWORK_MISMATCH, refusal(link(version, otherId), hasBridge))
            for (node in listOf("https://taira.sora.org:9444", "https://minamoto.sora.org", "${IrohaConnectUri.TORII_ROOT}0", "")) {
                assertNotNull(node, refusal(link(version, node = node), hasBridge))
            }
        }
    }

    @Test fun `the switch for the bridge belongs to the network`() {
        for (version in 1..2) assertEquals(TairaTestnetContract.HAS_BRIDGE, IrohaConnectUri.parse(link(version)).hasBridge)
        // No SCCP runs on the network with this id.
        if (TairaTestnetContract.NETWORK_LITERAL.startsWith("hash:2536F59628AD")) assertFalse(TairaTestnetContract.HAS_BRIDGE)
    }

    @Test fun `the Connect texts say SCCP in every language`() {
        val named = listOf("request_bridge", "bridge_title", "bridge_limit_value", "bridge_revision").map { "wallet_connect_$it" }
        // The word for bridge in the languages of the app.
        val word = Regex("bridge|brücke|puente|köprü|körpü|jembatan|jambatan|silta|ブリッジ|桥|橋|جسر|גשר|ब्रिज|(?<!yêu )cầu" +
            "|(?<!\\p{L})(мост|(bro(en|ruten)?|brug|ponte?|پل)(?!\\p{L}))", RegexOption.IGNORE_CASE)
        val entry = Regex("""<string name="(wallet_connect_\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val languages = listOf("main", "nonProduction").flatMap { File("src/$it/res").listFiles().orEmpty().toList() }.associate { dir ->
            dir.name to dir.listFiles { file -> file.extension == "xml" }.orEmpty()
                .flatMap { entry.findAll(it.readText()).map { text -> text.groupValues[1] to text.groupValues[2] } }.toMap()
        }.filterValues { it.isNotEmpty() }
        assertEquals(24, languages.size)
        for ((language, texts) in languages) {
            for (name in named) assertTrue("$language $name", texts.getValue(name).contains("SCCP"))
            for ((name, text) in texts) assertFalse("$language $name: $text", word.containsMatchIn(text))
        }
    }

    @Test fun `every route is signed over the reviewed bytes after pairing from both links`() {
        for (version in 1..2) session(version) { session, keys ->
            for ((index, original) in listOf(transfer, vector.payload("kusd"), route("solana").payload(), route("ethereum").payload()).withIndex()) {
                val request = session.signs(keys, 2L + index, forWallet(original))
                assertNull(request.readableMessage)
                assertEquals(review(original), request.bridgeTransfer)
            }
        }
    }

    @Test fun `one network signs bridge transfers and Uranai orders and shows which one it is`() {
        for (permissions in listOf(transactions, withMessages)) session(2, permissions = permissions) { session, keys ->
            for ((index, payload) in listOf(buy, forWallet(transfer), sell, forWallet(route("solana").payload()), buy).withIndex()) {
                val request = session.signs(keys, 2L + index, payload)
                if (index % 2 == 0) {
                    assertTrue(requireNotNull(request.readableMessage).startsWith(if (payload === sell) "Uranai · Sell" else "Uranai · Buy"))
                    assertNull(request.bridgeTransfer)
                } else {
                    assertNull(request.readableMessage)
                    assertNotNull(request.bridgeTransfer)
                }
            }
        }
    }

    @Test fun `no bridge transfer is signed on a network without the bridge`() = session(2, hasBridge = false) { session, keys ->
        session.signs(keys, 2, buy)
        for ((index, payload) in listOf(transfer, forWallet(transfer), forWallet(vector.payload("kusd"))).withIndex()) {
            session.refuses("$index", keys, 3L + index, payload)
        }
    }

    @Test fun `nothing is signed for an empty network id or one that Taira had before`() {
        val current = IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)
        val earlier = listOf(
            "hash:82531CE8EAE8BFF6BEECA4698BFD13A3BC8BEC5F0EE0D23D428C97FC17AB0F3B#3E94",
            "hash:4978D0BD15FC32B834672B27BBD8A03653B1DF060A1EEE7E9374D29AF3886D91#6774",
        ).map(IrohaNetworkId::parse).filterNot(current::contentEquals)
        val smallest = ByteArray(32).also { it[31] = 1 }
        for (version in 1..2) session(version) { session, keys ->
            var sequence = 2L
            for ((name, own) in listOf("XOR" to forWallet(transfer), "KUSD" to forWallet(vector.payload("kusd")), "buy" to buy, "sell" to sell)) {
                for ((index, id) in (listOf(ByteArray(32), smallest) + earlier).withIndex()) {
                    session.refuses("$name with id $index", keys, sequence++, own.copyOf().also { id.copyInto(it, NETWORK_ID) })
                }
                // The same bytes with the id of the wallet's network are signed.
                session.signs(keys, sequence++, own)
            }
        }
    }

    @Test fun `a transaction that is not exactly one of the two is refused`() {
        val order = fields(buy)
        val sale = fields(sell)
        val bridge = fields(forWallet(transfer))
        assertArrayEquals(buy, join(order))
        // An order is a batch of instructions and calls, and a transfer a list with one instruction.
        fun batch(vararg items: ByteArray) = IrohaConnectWire.u32(4) + field(IrohaConnectWire.u64(items.size.toLong()) + join(items.toList()))
        fun list(vararg items: ByteArray) = IrohaConnectWire.u32(0) + field(IrohaConnectWire.u64(items.size.toLong()) + join(items.toList()))
        fun items(executable: ByteArray) = ConnectNorito.read(executable) {
            take(4)
            nested { List(long().toInt()) { field() } }
        }
        val (deposit, buyCall) = items(order[EXECUTABLE])
        val sellCall = items(sale[EXECUTABLE]).single()
        val record = items(bridge[EXECUTABLE]).single()
        val depositInstruction = ConnectNorito.read(deposit) { tag(0); field() }
        val recordInBatch = IrohaConnectWire.u32(0) + field(record)
        // The same helpers write the two accepted forms.
        assertArrayEquals(order[EXECUTABLE], batch(deposit, buyCall))
        assertArrayEquals(bridge[EXECUTABLE], list(record))

        val mixtures = listOf(
            batch(recordInBatch, deposit, buyCall), batch(deposit, buyCall, recordInBatch), batch(deposit, recordInBatch, buyCall),
            batch(recordInBatch, buyCall), batch(recordInBatch, sellCall), batch(sellCall, recordInBatch), batch(recordInBatch),
            batch(deposit, recordInBatch), batch(sellCall, sellCall), batch(deposit, buyCall, sellCall),
            list(record, depositInstruction), list(depositInstruction, record), list(depositInstruction), list(record, record), list(), batch(),
        )
        session(2) { session, keys ->
            var sequence = 2L
            session.signs(keys, sequence++, buy)
            session.signs(keys, sequence++, join(bridge))
            for ((index, executable) in mixtures.withIndex()) for ((name, rest) in listOf("order" to order, "sale" to sale, "transfer" to bridge)) {
                val payload = join(rest.toMutableList().also { it[EXECUTABLE] = executable })
                session.refuses("$index in the envelope of the $name", keys, sequence++, payload)
            }
            // Either one in the envelope of the other.
            session.refuses("order", keys, sequence++, join(bridge.toMutableList().also { it[EXECUTABLE] = order[EXECUTABLE] }))
            session.refuses("transfer", keys, sequence++, join(order.toMutableList().also { it[EXECUTABLE] = bridge[EXECUTABLE] }))
            session.refuses("other route", keys, sequence, forWallet(vector.payload("otherRoute")))
        }
    }

    @Test fun `a request with two readings cannot be approved`() {
        val shown = requireNotNull(review(transfer))
        val review = IrohaConnectSigningReview("token", IrohaConnectSigningKind.TRANSACTION, null, 1, "00", now, "An order", shown)
        assertFalse(review.isReviewable)
        assertTrue(review.copy(readableMessage = null).isReviewable)
        assertTrue(review.copy(bridgeTransfer = null).isReviewable)
        assertFalse(review.copy(readableMessage = null, bridgeTransfer = null).isReviewable)
    }

    private fun fields(payload: ByteArray): List<ByteArray> = ConnectNorito.read(payload) { List(FIELDS) { field() } }
    private fun join(fields: List<ByteArray>) = fields.fold(ByteArray(0)) { all, next -> all + field(next) }
    private fun field(bytes: ByteArray): ByteArray {
        val length = if (bytes.size < 128) byteArrayOf(bytes.size.toByte())
        else byteArrayOf((bytes.size and 127 or 128).toByte(), (bytes.size shr 7).toByte())
        return length + bytes
    }

    private fun refusal(link: String, hasBridge: Boolean) =
        (runCatching { IrohaConnectUri.parse(link, hasBridge) }.exceptionOrNull() as? IrohaConnectUriException)?.code

    /** The same transfer from the account of the test wallet, on its network. */
    private fun forWallet(payload: ByteArray) = payload.copyOf().also {
        val account = IrohaConnectIdentity.account(key)
        assertArrayEquals(account, it.copyOfRange(ACCOUNT, ACCOUNT + account.size))
        IrohaConnectIdentity.account(walletKey).copyInto(it, ACCOUNT)
        IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL).copyInto(it, NETWORK_ID)
    }

    private fun link(version: Int, networkId: String = IrohaConnectUri.NETWORK_LITERAL, node: String = IrohaConnectUri.TORII_ROOT): String {
        fun q(value: String) = URLEncoder.encode(value, "UTF-8")
        val nonce = ByteArray(16) { (it + 1).toByte() }
        val sid = IrohaConnectCrypto.sessionId(IrohaNetworkId.parse(networkId), appKeys.publicKey, nonce)
        val appKey = if (version == 1) "&app_pk=${IrohaConnectEncoding.base64Url(appKeys.publicKey)}" else ""
        return "iroha://connect?sid=${IrohaConnectEncoding.base64Url(sid)}&network_id=${q(networkId)}$appKey" +
            "&nonce=${IrohaConnectEncoding.base64Url(nonce)}&node=${q(node)}&v=$version&role=wallet" +
            "&token=${IrohaConnectEncoding.base64Url(ByteArray(32) { 17 })}&relay=${IrohaConnectEncoding.base64Url(ByteArray(32) { 34 })}" +
            if (version == 2) "&s=${IrohaConnectEncoding.base64Url(ByteArray(16) { 51 })}" else ""
    }

    /** What the SCCP page asks for, and what Uranai asks for. */
    private val transactions = IrohaConnectPermissions(listOf("sign_transaction"), emptyList(), null)
    private val withMessages = IrohaConnectPermissions(
        listOf("sign_transaction", "sign_raw"), emptyList(), listOf(IrohaConnectSigningPresentation.TORII_DOMAIN))

    private fun session(
        version: Int,
        hasBridge: Boolean = true,
        permissions: IrohaConnectPermissions = transactions,
        block: (IrohaConnectWalletSession, IrohaConnectDirectionKeys) -> Unit,
    ) {
        val launch = IrohaConnectUri.parse(link(version), hasBridge)
        IrohaConnectWalletSession(launch, now).use { session ->
            val open = IrohaConnectWire.encodeOpen(launch.sid, appKeys.publicKey, launch.networkIdBytes, null, permissions)
            val pairing = (session.receive(open, now) as IrohaConnectSessionEvent.PairingRequested).review
            assertEquals(hasBridge, pairing.hasBridge)
            assertEquals(launch.networkName, pairing.networkName)
            val address = jp.co.soramitsu.common.nexus.IrohaAddressCodec.encode(walletKey, launch.network.chainDiscriminant)
            val event = session.approvePairing(address, walletKey, now) { IrohaConnectCrypto.signEd25519(seed, it) }
            val approval = (IrohaConnectWire.decodeFrame(event.bytes) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
            val shared = MLKEMExtractor(appKeys).extractSecret(approval.walletCiphertext)
            block(session, IrohaConnectCrypto.deriveDirectionKeys(launch.sid, shared))
        }
    }

    private fun IrohaConnectWalletSession.signs(keys: IrohaConnectDirectionKeys, sequence: Long, payload: ByteArray): IrohaConnectSigningReview {
        val request = request(keys, sequence, payload)
        assertTrue(request.isReviewable)
        val response = approveRequest(request.requestToken, now, null) { IrohaConnectCrypto.signEd25519(seed, it) }
        assertTrue(response.signed)
        val result = decrypt(launch, keys, response.bytes) as IrohaConnectEnvelopePayload.SignResultOk
        assertTrue(IrohaConnectCrypto.verifyEd25519(walletKey, IrohaConnectCrypto.transactionDigest(payload), result.signature.signature))
        return request
    }

    private fun IrohaConnectWalletSession.refuses(name: String, keys: IrohaConnectDirectionKeys, sequence: Long, payload: ByteArray) {
        val request = request(keys, sequence, payload)
        assertNull(name, request.readableMessage)
        assertNull(name, request.bridgeTransfer)
        assertFalse(name, request.isReviewable)
        val response = approveRequest(request.requestToken, now, null) { fail("nothing may be signed: $name"); ByteArray(64) }
        assertFalse(name, response.signed)
        assertTrue(name, decrypt(launch, keys, response.bytes) is IrohaConnectEnvelopePayload.SignResultError)
    }

    private fun IrohaConnectWalletSession.request(keys: IrohaConnectDirectionKeys, sequence: Long, payload: ByteArray): IrohaConnectSigningReview {
        val sealed = IrohaConnectCrypto.encrypt(keys.appToWallet, sequence,
            IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, sequence),
            IrohaConnectEnvelopeWire.encode(sequence, IrohaConnectEnvelopePayload.SignTransaction(payload)))
        val frame = IrohaConnectWire.encodeCiphertext(launch.sid, sequence, sealed, IrohaConnectDirection.APP_TO_WALLET)
        return (receive(frame, now) as IrohaConnectSessionEvent.SigningRequested).review
    }

    private fun decrypt(launch: IrohaConnectLaunch, keys: IrohaConnectDirectionKeys, bytes: ByteArray): IrohaConnectEnvelopePayload {
        val frame = IrohaConnectWire.decodeFrame(bytes) as IrohaConnectFrame.Ciphertext
        return IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP, frame.sequence, frame.aead).payload
    }

    private companion object {
        const val FRAME = 40
        // Offsets inside the message.
        const val NETWORK = 1
        const val REVISION = 6
        const val MANTISSA = 16
        const val SCALE = 19
        // Offsets inside the transaction.
        const val NETWORK_ID = 6
        const val ACCOUNT = 47
        // Its fields: network, account, creation time, executable, lifetime, nonce, fees, metadata and attachments.
        const val FIELDS = 9
        const val EXECUTABLE = 3
    }
}
