package jp.co.soramitsu.common.irohaconnect

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusNetworks
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohaConnectProtocolTest {
    @Test
    fun `a link for a network that Taira was before is refused`() {
        for (version in 1..2) for (hasBridge in listOf(false, true)) {
            assertEquals(NexusNetworks.taira, IrohaConnectUri.parse(launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = version).uri, hasBridge).network)
            for (earlier in listOf(TairaNetworkId.literal, "hash:4978D0BD15FC32B834672B27BBD8A03653B1DF060A1EEE7E9374D29AF3886D91#6774")) {
                if (earlier == IrohaConnectUri.NETWORK_LITERAL) continue
                val link = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, earlier, version).uri
                val error = assertThrows(IrohaConnectUriException::class.java) { IrohaConnectUri.parse(link, hasBridge) }
                assertEquals(IrohaConnectUriError.NETWORK_MISMATCH, error.code)
            }
        }
    }

    @Test
    fun `a link without a network id or with an id of no network is refused`() {
        for (version in 1..2) for (hasBridge in listOf(false, true)) {
            val link = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = version).uri
            val id = query(IrohaConnectUri.NETWORK_LITERAL)
            val zero = "hash:" + "0".repeat(64) + "#D52F"
            // The second one is the smallest id that is well formed. Its session id is right, too.
            val smallest = "hash:" + "0".repeat(63) + "1#C50E"
            for (other in listOf("", "%20", "hash%3A", "hash%3A%23", query(zero), query(smallest), query(IrohaConnectUri.NETWORK_LITERAL.dropLast(1)))) {
                val error = assertThrows(other, IrohaConnectUriException::class.java) { IrohaConnectUri.parse(link.replace(id, other), hasBridge) }
                assertTrue("$other: ${error.code}", error.code in setOf(IrohaConnectUriError.MISSING_PARAMETER,
                    IrohaConnectUriError.INVALID_NETWORK_ID, IrohaConnectUriError.NETWORK_MISMATCH))
            }
            val own = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, smallest, version).uri
            assertEquals(IrohaConnectUriError.NETWORK_MISMATCH,
                assertThrows(IrohaConnectUriException::class.java) { IrohaConnectUri.parse(own, hasBridge) }.code)
        }
    }

    @Test
    fun `no text about a version 2 link shows its pairing secret`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = 2)
        val encoded = IrohaConnectEncoding.base64Url(PAIRING_SECRET)
        val shown = listOf(encoded, encoded.take(12), IrohaConnectEncoding.hex(PAIRING_SECRET), PAIRING_SECRET.contentToString(),
            PAIRING_SECRET.take(4).joinToString(", "))
        fun check(text: String) = shown.forEach { assertFalse(text, text.contains(it, ignoreCase = true)) }
        val launch = IrohaConnectUri.parse(fixture.uri)
        check(launch.toString())
        check(IrohaConnectWalletSession(launch, 1_000).use { it.toString() })
        val broken = listOf(
            fixture.uri + "&s=$encoded", fixture.uri + "&$encoded=1", fixture.uri + "&$encoded", fixture.uri + "&$encoded=1&$encoded=1",
            fixture.uri + "&app_pk=1", fixture.uri + " ", fixture.uri + "&x=^", fixture.uri + "#$encoded", fixture.uri.replace("&s=", "&s=A"),
            fixture.uri.replace("&s=", "&s=%ZZ"), fixture.uri + "==", fixture.uri.replace("&v=2", "&v=1"), fixture.uri.replace("&v=2", "&v=$encoded"),
            fixture.uri.replace("sid=", "sid=A"), fixture.uri.replace("iroha://connect", "iroha://$encoded"),
            fixture.uri.replace("iroha://connect", "https://connect"), fixture.uri.replace("&node=", "&node=$encoded"),
        )
        for (link in broken) {
            var error: Throwable? = assertThrows(link, IrohaConnectUriException::class.java) { IrohaConnectUri.parse(link) }
            while (error != null) {
                check(error.toString())
                error = error.cause
            }
        }
    }

    @Test
    fun `launch accepts both schemes but only current network-bound v1 fields`() {
        val fixture = launchFixture("irohaconnect", IrohaConnectUri.TORII_ROOT)
        val parsed = IrohaConnectUri.parse(fixture.uri)

        assertEquals(NexusNetworks.taira, parsed.network)
        assertArrayEquals(fixture.sid, parsed.sid)
        assertTrue(parsed.bindsAppKey(fixture.appKeys.publicKey))
        assertArrayEquals(fixture.nonce, parsed.nonce)
        assertEquals(
            IrohaConnectUri.TORII_ROOT.replace("https:", "wss:") + "/v1/connect/ws?sid=${IrohaConnectEncoding.base64Url(fixture.sid)}&role=wallet",
            parsed.webSocketUri.toString(),
        )
        assertTrue(parsed.tokenProtocol.startsWith("iroha-connect.token.v1."))
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri.replace(query(IrohaConnectUri.TORII_ROOT), query(IrohaConnectUri.TORII_ROOT.replace("https:", "http:"))))
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri.replace(IrohaConnectEncoding.base64Url(fixture.appKeys.publicKey),
                IrohaConnectEncoding.base64Url(ByteArray(32) { 9 })))
        }

        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri + "&chain_id=fc56984b-2be7-431d-840e-21514d1883f0")
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(
                fixture.uri + "&sid=${IrohaConnectEncoding.base64Url(fixture.sid)}",
            )
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(
                fixture.uri.replace("node=", "node=${query("https://evil.example")}"),
            )
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri.replace("taira.sora.org", "reset.sorafs.taira.sora.org"))
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri.replace("sid=", "sid=A"))
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(" ${fixture.uri}")
        }
        assertThrows(IrohaConnectUriException::class.java) {
            IrohaConnectUri.parse(fixture.uri.replace("irohaconnect://connect", "irohaconnect://connect/"))
        }
        fixture.appKeys.destroy()
    }

    @Test
    fun `approval binds both account identity and ciphertext with the scoped permissions`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        try {
            IrohaConnectWalletSession(launch, 1_000).use { session ->
                val grant = IrohaConnectPermissions(listOf("sign_transaction", "sign_raw"), emptyList(), listOf(URANAI_SIGNING_DOMAIN))
                val open = IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, grant)
                session.receive(open, 1_100)
                val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
                try {
                    val event = session.approvePairing(account.address, account.publicKey, 1_200) { IrohaConnectCrypto.signEd25519(account.privateKeySeed, it) }
                    val approval = (IrohaConnectWire.decodeFrame(event.bytes) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
                    assertEquals(1088, approval.walletCiphertext.size)
                    assertArrayEquals(account.publicKey, approval.accountPublicKey)
                    assertEquals(IrohaConnectIdentity.address(account.publicKey), approval.accountId)
                    val preimage = IrohaConnectApprovalPreimage.modern(launch.networkIdBytes, launch.sid, fixture.appKeys.publicKey,
                        approval.walletCiphertext, approval.accountPublicKey, approval.accountId, launch.relayToken, grant)
                    assertTrue(IrohaConnectCrypto.verifyEd25519(account.publicKey, preimage, approval.signature.signature))
                    preimage[preimage.lastIndex]++
                    assertFalse(IrohaConnectCrypto.verifyEd25519(account.publicKey, preimage, approval.signature.signature))
                } finally { account.destroy() }
            }
        } finally { fixture.appKeys.destroy() }
    }

    @Test
    fun `a version 1 link carries the application key and a version 2 link the pairing secret`() {
        val full = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val short = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = 2)
        try {
            assertFalse("app_pk" in short.uri)
            assertTrue("${short.uri.length} characters", short.uri.length < 425)
            assertArrayEquals(null, IrohaConnectUri.parse(full.uri).pairingSecret)
            assertArrayEquals(PAIRING_SECRET, IrohaConnectUri.parse(short.uri).pairingSecret)
            for (fixture in listOf(full, short)) {
                val launch = IrohaConnectUri.parse(fixture.uri)
                assertArrayEquals(fixture.sid, launch.sid)
                assertArrayEquals(fixture.nonce, launch.nonce)
                assertTrue(launch.bindsAppKey(fixture.appKeys.publicKey))
                assertFalse(launch.bindsAppKey(otherAppKey()))
                assertFalse(launch.bindsAppKey(ByteArray(32) { 9 }))
            }
            val key = "&app_pk=${IrohaConnectEncoding.base64Url(full.appKeys.publicKey)}"
            val secret = "&s=${IrohaConnectEncoding.base64Url(PAIRING_SECRET)}"
            fun code(uri: String) = assertThrows(IrohaConnectUriException::class.java) { IrohaConnectUri.parse(uri) }.code
            assertEquals(IrohaConnectUriError.MISSING_PARAMETER, code(full.uri.replace(key, "")))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(short.uri + key))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(short.uri + "&app_pk="))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(short.uri.replace(secret, key)))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(full.uri + secret))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(full.uri + "&s="))
            assertEquals(IrohaConnectUriError.INVALID_VERSION, code(full.uri.replace(key, secret)))
            assertEquals(IrohaConnectUriError.DUPLICATE_PARAMETER, code(short.uri + secret))
            val encoded = IrohaConnectEncoding.base64Url(PAIRING_SECRET)
            val wrong = listOf("", "%20", "A", encoded.dropLast(1), encoded + "A", encoded.dropLast(1) + "x", "$encoded==", "$encoded%3D%3D",
                encoded.dropLast(1) + "%2B", IrohaConnectEncoding.base64Url(ByteArray(15) { 1 }), IrohaConnectEncoding.base64Url(ByteArray(17) { 1 }),
                IrohaConnectEncoding.base64Url(ByteArray(32) { 1 }), IrohaConnectEncoding.hex(PAIRING_SECRET))
            for (value in wrong) assertEquals("'$value'", IrohaConnectUriError.INVALID_URI, code(short.uri.replace(secret, "&s=$value")))
            for (version in listOf("0", "3", "02", "2.0")) {
                assertEquals(IrohaConnectUriError.INVALID_VERSION, code(short.uri.replace("&v=2", "&v=$version")))
                assertEquals(IrohaConnectUriError.INVALID_VERSION, code(full.uri.replace("&v=1", "&v=$version")))
            }
            for (field in listOf("sid", "network_id", "nonce", "node", "v", "role", "token", "relay", "s")) {
                val (start, query) = short.uri.split("?")
                val others = query.split("&").filterNot { it.startsWith("$field=") }
                assertEquals(8, others.size)
                assertEquals(field, IrohaConnectUriError.MISSING_PARAMETER, code("$start?${others.joinToString("&")}"))
            }
        } finally { full.appKeys.destroy(); short.appKeys.destroy() }
    }

    @Test
    fun `both links pair with the key of the Open frame and agree on the same session keys`() {
        for (version in 1..2) {
            val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = version)
            val launch = IrohaConnectUri.parse(fixture.uri)
            val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
            try {
                IrohaConnectWalletSession(launch, 1_000).use { session ->
                    val grant = IrohaConnectPermissions(listOf("sign_transaction"), emptyList(), null)
                    session.receive(IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, grant), 1_100)
                    val event = session.approvePairing(account.address, account.publicKey, 1_200) { IrohaConnectCrypto.signEd25519(account.privateKeySeed, it) }
                    val approval = (IrohaConnectWire.decodeFrame(event.bytes) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
                    fun preimage(proof: ByteArray?) = IrohaConnectApprovalPreimage.modern(launch.networkIdBytes, launch.sid, fixture.appKeys.publicKey,
                        approval.walletCiphertext, approval.accountPublicKey, approval.accountId, launch.relayToken, grant, proof)
                    val proof = if (version == 1) null else IrohaConnectApprovalPreimage.pairingProof(PAIRING_SECRET, preimage(null))
                    assertArrayEquals("version $version", proof, approval.proof)
                    val preimage = preimage(proof)
                    assertTrue("version $version", IrohaConnectCrypto.verifyEd25519(account.publicKey, preimage, approval.signature.signature))
                    val keys = fixture.keys(approval.walletCiphertext)
                    try {
                        val cipher = IrohaConnectCrypto.encrypt(keys.appToWallet, 2,
                            IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, 2),
                            IrohaConnectEnvelopeWire.encode(2, IrohaConnectEnvelopePayload.SignTransaction(ByteArray(32) { 65 })))
                        val request = session.receive(IrohaConnectWire.encodeCiphertext(launch.sid, 2, cipher,
                            IrohaConnectDirection.APP_TO_WALLET), 1_300) as IrohaConnectSessionEvent.SigningRequested
                        val reply = IrohaConnectWire.decodeFrame(session.rejectRequest(request.review.requestToken, 1_400).bytes) as IrohaConnectFrame.Ciphertext
                        val payload = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid,
                            IrohaConnectDirection.WALLET_TO_APP, reply.sequence, reply.aead).payload as IrohaConnectEnvelopePayload.SignResultError
                        assertEquals("USER_REJECTED", payload.code)
                    } finally { keys.destroy() }
                }
            } finally { account.destroy(); fixture.appKeys.destroy() }
        }
    }

    @Test
    fun `an Open frame with another key or network is refused before any approval with both links`() {
        for (version in 1..2) {
            val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = version)
            val launch = IrohaConnectUri.parse(fixture.uri)
            val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
            val earlier = IrohaNetworkId.parse(TairaNetworkId.literal)
            val almost = fixture.appKeys.publicKey.apply { this[lastIndex] = (this[lastIndex] + 1).toByte() }
            try {
                val refused = listOf(
                    otherAppKey() to launch.networkIdBytes, almost to launch.networkIdBytes,
                    ByteArray(1184) to launch.networkIdBytes, fixture.appKeys.publicKey to earlier,
                )
                for ((key, network) in refused) IrohaConnectWalletSession(launch, 1_000).use { session ->
                    val open = IrohaConnectWire.encodeOpen(launch.sid, key, network, null, null)
                    val error = assertThrows(IrohaConnectSessionException::class.java) { session.receive(open, 1_100) }
                    assertEquals("IrohaConnect Open does not match the scanned session identity", error.message)
                    assertThrows(IrohaConnectSessionException::class.java) {
                        session.approvePairing(account.address, account.publicKey, 1_200) { throw AssertionError("The signer must not run") }
                    }
                    assertThrows(IrohaConnectSessionException::class.java) { session.rejectPairing() }
                    assertEquals(null, session.approvedAccountId)
                    assertEquals(null, session.closeWithFrame())
                }
            } finally { account.destroy(); fixture.appKeys.destroy() }
        }
    }

    @Test
    fun `an all-zero key is refused even when the short link's session id is made for it`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT, version = 2)
        val network = IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)
        try {
            val sid = IrohaConnectCrypto.sessionId(network, ByteArray(1184), fixture.nonce)
            val launch = IrohaConnectUri.parse(fixture.uri.replace(IrohaConnectEncoding.base64Url(fixture.sid), IrohaConnectEncoding.base64Url(sid)))
            IrohaConnectWalletSession(launch, 1_000).use { session ->
                assertThrows(IrohaConnectSessionException::class.java) {
                    session.receive(IrohaConnectWire.encodeOpen(sid, ByteArray(1184), network, null, null), 1_100)
                }
            }
        } finally { fixture.appKeys.destroy() }
    }

    @Test
    fun `reviewed funded buy signs only the marked digest with the controller key`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        val now = IrohaConnectStdio.NOW
        val seed = IrohaConnectStdio.seed
        val key = IrohaConnectCrypto.publicKey(seed)
        val payload = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/uranai-buy.bin")).use { it.readBytes() }
        val address = jp.co.soramitsu.common.nexus.IrohaAddressCodec.encode(key, launch.network.chainDiscriminant)
        try {
            IrohaConnectWalletSession(launch, now).use { session ->
                val grant = IrohaConnectPermissions(listOf("sign_transaction", "sign_raw"), emptyList(), listOf(URANAI_SIGNING_DOMAIN))
                session.receive(IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, grant), now)
                val event = session.approvePairing(address, key, now) { IrohaConnectCrypto.signEd25519(seed, it) }
                val approval = (IrohaConnectWire.decodeFrame(event.bytes) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
                val keys = fixture.keys(approval.walletCiphertext)
                try {
                    val cipher = IrohaConnectCrypto.encrypt(keys.appToWallet, 2,
                        IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, 2),
                        IrohaConnectEnvelopeWire.encode(2, IrohaConnectEnvelopePayload.SignTransaction(payload)))
                    val incoming = IrohaConnectWire.encodeCiphertext(launch.sid, 2, cipher, IrohaConnectDirection.APP_TO_WALLET)
                    val review = (session.receive(incoming, now) as IrohaConnectSessionEvent.SigningRequested).review
                    assertTrue(review.readableMessage!!.contains("Market test-market"))
                    val response = session.approveRequest(review.requestToken, now) {
                        assertArrayEquals(IrohaConnectCrypto.transactionDigest(payload), it)
                        IrohaConnectCrypto.signEd25519(seed, it)
                    }
                    assertTrue(response.signed)
                    val frame = IrohaConnectWire.decodeFrame(response.bytes) as IrohaConnectFrame.Ciphertext
                    val result = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid,
                        IrohaConnectDirection.WALLET_TO_APP, frame.sequence, frame.aead).payload as IrohaConnectEnvelopePayload.SignResultOk
                    assertTrue(IrohaConnectCrypto.verifyEd25519(key, IrohaConnectCrypto.transactionDigest(payload), result.signature.signature))
                    assertFalse(IrohaConnectCrypto.verifyEd25519(key, payload, result.signature.signature))
                    assertThrows(IrohaConnectSessionException::class.java) { session.approveRequest(review.requestToken, now) { error("replay") } }
                } finally { keys.destroy() }
            }
        } finally { fixture.appKeys.destroy(); seed.fill(0) }
    }

    @Test
    fun `current envelope uses canonical schema and authenticated round trip`() {
        val message = ByteArray(32) { index -> (index + 1).toByte() }
        val encoded = IrohaConnectEnvelopeWire.encode(
            2,
            IrohaConnectEnvelopePayload.SignRaw("FI_PROPOSAL_SIGN", message),
        )
        assertEquals(
            "4e52543000006947afe3e8a85446d6a3ee7bb1a37c0a",
            IrohaConnectEncoding.hex(encoded.copyOfRange(0, 22)),
        )
        val decoded = IrohaConnectEnvelopeWire.decode(encoded)
        assertEquals(2, decoded.sequence)
        val raw = decoded.payload as IrohaConnectEnvelopePayload.SignRaw
        assertEquals("FI_PROPOSAL_SIGN", raw.domainTag)
        assertArrayEquals(message, raw.message)

        val key = ByteArray(32) { (it + 9).toByte() }
        val sid = ByteArray(32) { (it + 45).toByte() }
        val ciphertext = IrohaConnectCrypto.encrypt(
            key,
            2,
            IrohaConnectWire.associatedData(sid, IrohaConnectDirection.APP_TO_WALLET, 2),
            encoded,
        )
        val authenticated = IrohaConnectEnvelopeWire.decrypt(
            key,
            sid,
            IrohaConnectDirection.APP_TO_WALLET,
            2,
            ciphertext,
        )
        assertEquals(2, authenticated.sequence)

        ciphertext[0] = (ciphertext[0].toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            IrohaConnectEnvelopeWire.decrypt(
                key,
                sid,
                IrohaConnectDirection.APP_TO_WALLET,
                2,
                ciphertext,
            )
        }
    }

    @Test
    fun `session binds open approval permission request and signed response`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        val session = IrohaConnectWalletSession(launch, startedAtMillis = 1_000)
        val permissionDomain = URANAI_SIGNING_DOMAIN
        val permissions = IrohaConnectPermissions(
            methods = listOf("sign_transaction", "sign_raw"),
            events = emptyList(),
            resources = listOf(permissionDomain),
        )
        val open = IrohaConnectWire.encodeOpen(
            sid = launch.sid,
            appPublicKey = fixture.appKeys.publicKey,
            networkIdBytes = launch.networkIdBytes,
            appMetadata = IrohaConnectAppMetadata(
                name = "Uranai",
                url = "https://uranai.sora.org",
                iconHash = null,
            ),
            permissions = permissions,
        )
        val pairing = session.receive(open, 1_100) as IrohaConnectSessionEvent.PairingRequested
        assertEquals("Uranai", pairing.review.appName)
        assertEquals(listOf(permissionDomain), pairing.review.permissions?.resources)

        val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
        try {
            val approvalEvent = session.approvePairing(account.address, account.publicKey, 1_200) {
                IrohaConnectCrypto.signEd25519(account.privateKeySeed, it)
            }
            val approval = IrohaConnectWire.decodeFrame(approvalEvent.bytes)
                as IrohaConnectFrame.Control
            assertEquals(1, approval.sequence)
            assertEquals(IrohaConnectDirection.WALLET_TO_APP, approval.direction)
            val approvalControl = approval.control as IrohaConnectControl.Approve
            assertEquals(IrohaConnectIdentity.address(account.publicKey), approvalControl.accountId)
            assertEquals(permissions, approvalControl.permissions)

            val appDirectionKeys = fixture.keys(approvalControl.walletCiphertext)
            try {
                val message = canonicalRequest()
                val seed = IrohaConnectCrypto.deriveOffchainSeed(account.privateKeySeed, launch.networkIdBytes)
                val registration = IrohaConnectSigningKey(IrohaConnectCrypto.publicKey(seed), 1)
                val requestEnvelope = IrohaConnectEnvelopeWire.encode(
                    2,
                    IrohaConnectEnvelopePayload.SignRaw(permissionDomain, message),
                )
                val requestCiphertext = IrohaConnectCrypto.encrypt(
                    appDirectionKeys.appToWallet,
                    2,
                    IrohaConnectWire.associatedData(
                        launch.sid,
                        IrohaConnectDirection.APP_TO_WALLET,
                        2,
                    ),
                    requestEnvelope,
                )
                val requestFrame = IrohaConnectWire.encodeCiphertext(
                    launch.sid,
                    2,
                    requestCiphertext,
                    IrohaConnectDirection.APP_TO_WALLET,
                )
                val request = session.receive(requestFrame, 1_300)
                    as IrohaConnectSessionEvent.SigningRequested
                assertEquals(IrohaConnectSigningKind.RAW, request.review.kind)
                assertEquals(permissionDomain, request.review.domainTag)
                assertTrue(request.review.readableMessage!!.contains("/v1/contracts/call"))

                val concurrentEnvelope = IrohaConnectEnvelopeWire.encode(
                    3,
                    IrohaConnectEnvelopePayload.SignRaw(
                        permissionDomain,
                        "must not replace the pending request".toByteArray(),
                    ),
                )
                val concurrentCiphertext = IrohaConnectCrypto.encrypt(
                    appDirectionKeys.appToWallet,
                    3,
                    IrohaConnectWire.associatedData(
                        launch.sid,
                        IrohaConnectDirection.APP_TO_WALLET,
                        3,
                    ),
                    concurrentEnvelope,
                )
                val concurrentFrame = IrohaConnectWire.encodeCiphertext(
                    launch.sid,
                    3,
                    concurrentCiphertext,
                    IrohaConnectDirection.APP_TO_WALLET,
                )
                val concurrentResponse = session.receive(concurrentFrame, 1_350)
                    as IrohaConnectSessionEvent.SendFrame
                assertFalse(concurrentResponse.signed)
                val concurrentResponseFrame = IrohaConnectWire.decodeFrame(concurrentResponse.bytes)
                    as IrohaConnectFrame.Ciphertext
                val concurrentError = IrohaConnectEnvelopeWire.decrypt(
                    appDirectionKeys.walletToApp,
                    launch.sid,
                    IrohaConnectDirection.WALLET_TO_APP,
                    2,
                    concurrentResponseFrame.aead,
                ).payload as IrohaConnectEnvelopePayload.SignResultError
                assertEquals("REQUEST_IN_FLIGHT", concurrentError.code)

                assertThrows(IrohaConnectSessionException::class.java) {
                    session.approveRequest("wrong-token", 1_400) {
                        IrohaConnectCrypto.signEd25519(account.privateKeySeed, it)
                    }
                }
                val responseEvent = session.approveRequest(request.review.requestToken, 1_400, registration) {
                    IrohaConnectCrypto.signEd25519(seed, it)
                }
                seed.fill(0)
                assertTrue(responseEvent.signed)
                val response = IrohaConnectWire.decodeFrame(responseEvent.bytes)
                    as IrohaConnectFrame.Ciphertext
                val responseEnvelope = IrohaConnectEnvelopeWire.decrypt(
                    appDirectionKeys.walletToApp,
                    launch.sid,
                    IrohaConnectDirection.WALLET_TO_APP,
                    3,
                    response.aead,
                )
                val result = responseEnvelope.payload as IrohaConnectEnvelopePayload.SignResultOk
                assertTrue(
                    IrohaConnectCrypto.verifyEd25519(
                        registration.publicKey,
                        IrohaConnectSigningPresentation.signingMessage(request.review.kind, message, account.publicKey, registration),
                        result.signature.signature,
                    ),
                )

                assertThrows(IrohaConnectSessionException::class.java) {
                    session.receive(requestFrame, 1_500)
                }

                val deniedEnvelope = IrohaConnectEnvelopeWire.encode(
                    4,
                    IrohaConnectEnvelopePayload.SignRaw(
                        "uranai.irohaconnect.unapproved-domain.v1",
                        "must not be signed".toByteArray(),
                    ),
                )
                val deniedCiphertext = IrohaConnectCrypto.encrypt(
                    appDirectionKeys.appToWallet,
                    4,
                    IrohaConnectWire.associatedData(
                        launch.sid,
                        IrohaConnectDirection.APP_TO_WALLET,
                        4,
                    ),
                    deniedEnvelope,
                )
                val deniedFrame = IrohaConnectWire.encodeCiphertext(
                    launch.sid,
                    4,
                    deniedCiphertext,
                    IrohaConnectDirection.APP_TO_WALLET,
                )
                val deniedResponse = session.receive(deniedFrame, 1_550)
                    as IrohaConnectSessionEvent.SendFrame
                assertFalse(deniedResponse.signed)
                val deniedResponseFrame = IrohaConnectWire.decodeFrame(deniedResponse.bytes)
                    as IrohaConnectFrame.Ciphertext
                val deniedError = IrohaConnectEnvelopeWire.decrypt(
                    appDirectionKeys.walletToApp,
                    launch.sid,
                    IrohaConnectDirection.WALLET_TO_APP,
                    4,
                    deniedResponseFrame.aead,
                ).payload as IrohaConnectEnvelopePayload.SignResultError
                assertEquals("PERMISSION_DENIED", deniedError.code)

                val closeFrame = IrohaConnectWire.decodeFrame(
                    requireNotNull(session.closeWithFrame("Interop test complete")),
                ) as IrohaConnectFrame.Ciphertext
                assertEquals(5, closeFrame.sequence)
                val closeEnvelope = IrohaConnectEnvelopeWire.decrypt(
                    appDirectionKeys.walletToApp,
                    launch.sid,
                    IrohaConnectDirection.WALLET_TO_APP,
                    5,
                    closeFrame.aead,
                )
                assertEquals(
                    "Interop test complete",
                    (closeEnvelope.payload as IrohaConnectEnvelopePayload.Close).reason,
                )
            } finally {
                appDirectionKeys.destroy()
            }
        } finally {
            session.close()
            account.destroy()
            fixture.appKeys.destroy()
        }
        assertTrue(session.isClosed)
    }

    @Test
    fun `unsupported transaction and unsafe raw payload never invoke signer`() {
        listOf(
            IrohaConnectEnvelopePayload.SignTransaction("opaque transaction".toByteArray()),
            IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, byteArrayOf(1, 2, 3)),
            IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, ByteArray(32) { 65 }),
        ).forEach { payload ->
            val transaction = payload is IrohaConnectEnvelopePayload.SignTransaction
            val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
            val launch = IrohaConnectUri.parse(fixture.uri)
            val session = IrohaConnectWalletSession(launch, startedAtMillis = 1_000)
            val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
            try {
                val permissions = IrohaConnectPermissions(
                    methods = if (transaction) listOf("sign_transaction") else listOf("sign_transaction", "sign_raw"),
                    events = emptyList(),
                    resources = if (transaction) null else listOf(URANAI_SIGNING_DOMAIN),
                )
                val open = IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey,
                    launch.networkIdBytes, IrohaConnectAppMetadata("Example", "https://example.com", null), permissions)
                session.receive(open, 1_100)
                val approval = IrohaConnectWire.decodeFrame(session.approvePairing(account.address, account.publicKey, 1_200) {
                    IrohaConnectCrypto.signEd25519(account.privateKeySeed, it)
                }.bytes) as IrohaConnectFrame.Control
                val walletKey = (approval.control as IrohaConnectControl.Approve).walletCiphertext
                val keys = fixture.keys(walletKey)
                try {
                    val ciphertext = IrohaConnectCrypto.encrypt(keys.appToWallet, 2,
                        IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, 2),
                        IrohaConnectEnvelopeWire.encode(2, payload))
                    val request = session.receive(IrohaConnectWire.encodeCiphertext(launch.sid, 2,
                        ciphertext, IrohaConnectDirection.APP_TO_WALLET), 1_300) as IrohaConnectSessionEvent.SigningRequested
                    assertEquals(null, request.review.readableMessage)
                    var signerCalled = false
                    val result = session.approveRequest(request.review.requestToken, 1_400) {
                        signerCalled = true
                        IrohaConnectCrypto.signEd25519(account.privateKeySeed, it)
                    }
                    assertFalse(signerCalled)
                    assertFalse(result.signed)
                    val frame = IrohaConnectWire.decodeFrame(result.bytes) as IrohaConnectFrame.Ciphertext
                    val error = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid,
                        IrohaConnectDirection.WALLET_TO_APP, 2, frame.aead).payload as IrohaConnectEnvelopePayload.SignResultError
                    assertEquals("UNSUPPORTED_SIGNING_CONTENT", error.code)
                } finally { keys.destroy() }
            } finally { session.close(); account.destroy(); fixture.appKeys.destroy() }
        }
    }

    @Test
    fun `retired key width and noncanonical ML-KEM keys are refused`() {
        assertThrows(IllegalArgumentException::class.java) { IrohaConnectCrypto.encapsulate(ByteArray(32), ByteArray(32)) }
        assertThrows(IllegalArgumentException::class.java) { IrohaConnectCrypto.encapsulate(ByteArray(32), ByteArray(1184) { -1 }) }
    }

    @Test
    fun `pairing rejects invalid metadata and permissions without authorizing`() {
        val metadata = IrohaConnectAppMetadata("Fixture", "https://example.com", "a".repeat(64))
        val permissions = IrohaConnectPermissions(listOf("sign_transaction", "sign_raw"), emptyList(), listOf(URANAI_SIGNING_DOMAIN))
        val invalidMetadata = listOf(
            metadata.copy(name = " "), metadata.copy(name = " leading"), metadata.copy(name = "x".repeat(129)),
            metadata.copy(name = "app\u202e"), metadata.copy(url = "https://example.test/\u202e"),
            metadata.copy(name = "bad\nname"), metadata.copy(url = "not a uri"), metadata.copy(url = "http://example.com"),
            metadata.copy(url = "https:///path"), metadata.copy(url = "https://user@example.com"), metadata.copy(iconHash = "g".repeat(64)),
        )
        val invalidPermissions = listOf(
            permissions.copy(methods = List(17) { "sign_raw" }), permissions.copy(events = List(17) { "event$it" }),
            permissions.copy(resources = List(65) { "resource$it" }), permissions.copy(methods = listOf("sign_raw", "sign_raw")),
            permissions.copy(events = listOf("changed", "changed")), permissions.copy(resources = listOf("same", "same")),
            permissions.copy(methods = listOf("admin")), permissions.copy(events = listOf("changed")),
            permissions.copy(resources = listOf("")), permissions.copy(resources = listOf(" resource")),
            permissions.copy(resources = listOf("x".repeat(257))), permissions.copy(resources = listOf("bad\nresource")),
            permissions.copy(resources = null), permissions.copy(resources = emptyList()),
            permissions.copy(methods = listOf("sign_transaction")),
            permissions.copy(methods = listOf("sign_raw")),
            permissions.copy(methods = listOf("sign_raw", "sign_transaction")),
            permissions.copy(resources = listOf(URANAI_SIGNING_DOMAIN, "extra")),
            permissions.copy(resources = listOf("other")),
        )
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        try {
            (invalidMetadata.map { it to permissions } + invalidPermissions.map { metadata to it }).forEach { (meta, scope) ->
                IrohaConnectWalletSession(launch, 1_000).use { session ->
                    val open = IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, meta, scope)
                    assertThrows(IrohaConnectSessionException::class.java) { session.receive(open, 1_100) }
                    assertEquals(null, session.approvedAccountId)
                    assertThrows(IrohaConnectSessionException::class.java) { session.rejectPairing() }
                }
            }
            IrohaConnectWalletSession(launch, Long.MAX_VALUE - 1).use { session ->
                val open = IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, null)
                val review = (session.receive(open, Long.MAX_VALUE) as IrohaConnectSessionEvent.PairingRequested).review
                assertEquals("Unnamed application", review.appName)
                assertEquals(Long.MAX_VALUE, review.expiresAtMillis)
                assertThrows(IrohaConnectSessionException::class.java) { session.receive(open, Long.MAX_VALUE) }
                val rejection = session.rejectPairing(" ")
                val control = (IrohaConnectWire.decodeFrame(rejection.bytes) as IrohaConnectFrame.Control).control as IrohaConnectControl.Reject
                assertEquals("IrohaConnect request was declined", control.reason)
                assertEquals("USER_REJECTED", control.codeId)
                assertTrue(session.isClosed)
                assertEquals(null, session.closeWithFrame())
            }
        } finally { fixture.appKeys.destroy() }
    }

    @Test
    fun `expired launch pairing and failed pairing signatures close the session`() {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
        val open = IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, null)
        try {
            IrohaConnectWalletSession(launch, 1_000).use { session ->
                assertThrows(IrohaConnectSessionException::class.java) { session.approvePairing(account.address, account.publicKey, 1_100) { error("not called") } }
                assertThrows(IrohaConnectSessionException::class.java) { session.receive(open, 121_001) }
                assertTrue(session.isClosed)
            }
            IrohaConnectWalletSession(launch, 1_000).use { session ->
                session.receive(open, 1_100)
                assertThrows(IrohaConnectSessionException::class.java) { session.approvePairing(account.address, account.publicKey, 121_101) { error("not called") } }
                assertTrue(session.isClosed)
            }
            listOf(false, true).forEach { throwing ->
                IrohaConnectWalletSession(launch, 1_000).use { session ->
                    session.receive(open, 1_100)
                    assertThrows(IrohaConnectSessionException::class.java) { session.approvePairing("invalid account", account.publicKey, 1_200) { error("not called") } }
                    var input: ByteArray? = null
                    assertThrows(IrohaConnectSessionException::class.java) { session.approvePairing(account.address, account.publicKey, 1_200) {
                        input = it
                        if (throwing) error("fixture unavailable key") else ByteArray(64)
                    } }
                    assertTrue(requireNotNull(input).all { it == 0.toByte() })
                    assertTrue(session.isClosed)
                }
            }
        } finally { account.destroy(); fixture.appKeys.destroy() }
    }

    @Test
    fun `active session processes server events ping display and peer close independently`() = withActiveSession { peer ->
        assertEquals(IrohaConnectIdentity.address(peer.account.publicKey), peer.session.approvedAccountId)
        assertEquals(IrohaConnectSessionEvent.ServerEvent, peer.session.receive(peer.control(1, 6, byteArrayOf(7)), 1_300))
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(peer.control(1, 6, byteArrayOf(7)), 1_300) }
        val pong = peer.session.receive(peer.control(2, 4, IrohaConnectWire.struct(IrohaConnectWire.u64(45))), 1_300) as IrohaConnectSessionEvent.SendFrame
        assertEquals(IrohaConnectControl.Pong(45), (IrohaConnectWire.decodeFrame(pong.bytes) as IrohaConnectFrame.Control).control)
        assertEquals(IrohaConnectSessionEvent.DisplayRequested("Fixture", "Public information"), peer.send(3, IrohaConnectEnvelopePayload.Display("Fixture", "Public information")))
        val close = peer.control(4, 3, IrohaConnectWire.struct(IrohaConnectWire.u32(0), IrohaConnectWire.u16(1000), IrohaConnectWire.string("Peer finished"), byteArrayOf(1)))
        assertEquals(IrohaConnectSessionEvent.Closed("Peer finished"), peer.session.receive(close, 1_400))
        assertTrue(peer.session.isClosed)
        assertEquals(null, peer.session.approvedAccountId)
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(close, 1_500) }
    }

    @Test
    fun `encrypted peer close and rejection terminate active sessions`() {
        listOf(IrohaConnectEnvelopePayload.Close("Done"), IrohaConnectEnvelopePayload.Reject(9, "REJECTED", "Done")).forEach { payload ->
            withActiveSession { peer ->
                assertEquals(IrohaConnectSessionEvent.Closed("Done"), peer.send(2, payload))
                assertTrue(peer.session.isClosed)
            }
        }
        val close = IrohaConnectWire.decodeFrame(IrohaConnectWire.encodeClose(ByteArray(32), 5, 1000, "Goodbye", true)) as IrohaConnectFrame.Control
        assertEquals(IrohaConnectControl.Close("wallet", 1000, "Goodbye", true), close.control)
    }

    @Test
    fun `signing expiration failure and user rejection clear the pending request`() {
        listOf("expired", "throws", "wrong-key", "reject", "reject-expired").forEach { outcome ->
            withActiveSession { peer ->
                val review = (peer.send(2, IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, canonicalRequest())) as IrohaConnectSessionEvent.SigningRequested).review
                var called = false
                var input: ByteArray? = null
                val result = if (outcome.startsWith("reject")) peer.session.rejectRequest(review.requestToken, if (outcome.endsWith("expired")) review.expiresAtMillis + 1 else 1_400)
                else peer.session.approveRequest(review.requestToken, if (outcome == "expired") review.expiresAtMillis + 1 else 1_400, IrohaConnectSigningKey(ByteArray(32) { 2 }, 1)) {
                    called = true; input = it
                    if (outcome == "throws") error("fixture signer failed") else ByteArray(64)
                }
                val code = when (outcome) { "expired", "reject-expired" -> "REQUEST_EXPIRED"; "reject" -> "USER_REJECTED"; else -> "SIGNING_FAILED" }
                assertEquals(code, (peer.decode(result) as IrohaConnectEnvelopePayload.SignResultError).code)
                assertEquals(outcome == "throws" || outcome == "wrong-key", called)
                input?.let { assertTrue(it.all { byte -> byte == 0.toByte() }) }
                assertThrows(IrohaConnectSessionException::class.java) { peer.session.rejectRequest(review.requestToken, 1_500) }
                assertTrue(peer.send(3, IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, "Next request".toByteArray())) is IrohaConnectSessionEvent.SigningRequested)
            }
        }
    }

    @Test
    fun `empty requests and ungranted methods produce encrypted errors`() {
        withActiveSession { peer ->
            assertEquals("INVALID_REQUEST", (peer.decode(peer.send(2, IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, byteArrayOf())) as IrohaConnectSessionEvent.SendFrame) as IrohaConnectEnvelopePayload.SignResultError).code)
            assertEquals("PERMISSION_DENIED", (peer.decode(peer.send(3, IrohaConnectEnvelopePayload.SignRaw("ungranted", byteArrayOf(1))) as IrohaConnectSessionEvent.SendFrame) as IrohaConnectEnvelopePayload.SignResultError).code)
            assertThrows(IrohaConnectSessionException::class.java) { peer.send(4, IrohaConnectEnvelopePayload.SignResultError("FAIL", "Wallet only")) }
        }
        withActiveSession(null) { peer ->
            assertEquals("PERMISSION_DENIED", (peer.decode(peer.send(2, IrohaConnectEnvelopePayload.SignRaw(URANAI_SIGNING_DOMAIN, "Fixture".toByteArray())) as IrohaConnectSessionEvent.SendFrame) as IrohaConnectEnvelopePayload.SignResultError).code)
        }
    }

    @Test
    fun `active session rejects foreign directions and tampered ciphertext`() = withActiveSession { peer ->
        val encrypted = peer.frame(2, IrohaConnectEnvelopePayload.Display("Title", "Body"))
        // The outer SID field and each individual byte have their own u64 lengths.
        val foreign = encrypted.copyOf().also { it[16] = (it[16].toInt() xor 1).toByte() }
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(foreign, 1_300) }
        val wrongDirection = IrohaConnectWire.encodePong(peer.launch.sid, 2, 7)
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(wrongDirection, 1_300) }
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(encrypted, 1_300) }
        assertThrows(IrohaConnectSessionException::class.java) { peer.session.receive(peer.control(3, 5, IrohaConnectWire.struct(IrohaConnectWire.u64(7))), 1_400) }
    }

    @Test
    fun `envelope rejects every corrupted header field and authenticated sequence mismatch`() {
        val encoded = IrohaConnectEnvelopeWire.encode(2, IrohaConnectEnvelopePayload.Display("Title", "Body"))
        listOf(0, 4, 5, 6, 22, 23, 31, 39, encoded.lastIndex).forEach { offset ->
            val corrupt = encoded.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            assertThrows(IrohaConnectWireException::class.java) { IrohaConnectEnvelopeWire.decode(corrupt) }
        }
        assertThrows(IrohaConnectWireException::class.java) { IrohaConnectEnvelopeWire.decode(encoded.copyOf(39)) }
        val key = ByteArray(32) { 1 }; val sid = ByteArray(32) { 2 }
        val cipher = IrohaConnectCrypto.encrypt(key, 3, IrohaConnectWire.associatedData(sid, IrohaConnectDirection.APP_TO_WALLET, 3), encoded)
        assertThrows(IrohaConnectWireException::class.java) { IrohaConnectEnvelopeWire.decrypt(key, sid, IrohaConnectDirection.APP_TO_WALLET, 3, cipher) }
    }

    private class ActivePeer(val session: IrohaConnectWalletSession, val launch: IrohaConnectLaunch, val keys: IrohaConnectDirectionKeys, val account: IrohaKeyDerivation.DerivedAccount) {
        fun control(sequence: Long, tag: Long, body: ByteArray): ByteArray = IrohaConnectWire.struct(sidElements(launch.sid), IrohaConnectWire.u32(0), IrohaConnectWire.u64(sequence), IrohaConnectWire.tagged(0, IrohaConnectWire.tagged(tag, body)))
        fun frame(sequence: Long, payload: IrohaConnectEnvelopePayload): ByteArray {
            val cipher = IrohaConnectCrypto.encrypt(keys.appToWallet, sequence, IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, sequence), IrohaConnectEnvelopeWire.encode(sequence, payload))
            return IrohaConnectWire.encodeCiphertext(launch.sid, sequence, cipher, IrohaConnectDirection.APP_TO_WALLET)
        }
        fun send(sequence: Long, payload: IrohaConnectEnvelopePayload) = session.receive(frame(sequence, payload), 1_300)
        fun decode(result: IrohaConnectSessionEvent.SendFrame): IrohaConnectEnvelopePayload {
            assertFalse(result.signed)
            val frame = IrohaConnectWire.decodeFrame(result.bytes) as IrohaConnectFrame.Ciphertext
            return IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP, frame.sequence, frame.aead).payload
        }
    }

    private fun withActiveSession(permissions: IrohaConnectPermissions? = IrohaConnectPermissions(listOf("sign_transaction", "sign_raw"), emptyList(), listOf(URANAI_SIGNING_DOMAIN)), block: (ActivePeer) -> Unit) {
        val fixture = launchFixture("iroha", IrohaConnectUri.TORII_ROOT)
        val launch = IrohaConnectUri.parse(fixture.uri)
        val session = IrohaConnectWalletSession(launch, 1_000)
        val account = IrohaKeyDerivation.derive(MNEMONIC, NexusNetworks.taira)
        try {
            session.receive(IrohaConnectWire.encodeOpen(launch.sid, fixture.appKeys.publicKey, launch.networkIdBytes, null, permissions), 1_100)
            val approval = IrohaConnectWire.decodeFrame(session.approvePairing(account.address, account.publicKey, 1_200) { IrohaConnectCrypto.signEd25519(account.privateKeySeed, it) }.bytes) as IrohaConnectFrame.Control
            val keys = fixture.keys((approval.control as IrohaConnectControl.Approve).walletCiphertext)
            try { block(ActivePeer(session, launch, keys, account)) } finally { keys.destroy() }
        } finally { session.close(); account.destroy(); fixture.appKeys.destroy() }
    }

    @Test
    fun `padded numeric fields are refused and retained payloads own their storage`() {
        val sid = ByteArray(32) { it.toByte() }
        val sequence = IrohaConnectWire.u64(2)
        fun pong(frameSequence: ByteArray, nonce: ByteArray) = IrohaConnectWire.struct(
            sidElements(sid), IrohaConnectWire.u32(0), frameSequence,
            IrohaConnectWire.tagged(0, IrohaConnectWire.tagged(5, IrohaConnectWire.struct(nonce))),
        )
        assertThrows(IrohaConnectWireException::class.java) { IrohaConnectWire.decodeFrame(pong(sequence + 0, sequence)) }
        assertThrows(IrohaConnectWireException::class.java) { IrohaConnectWire.decodeFrame(pong(sequence, sequence + 0)) }
        val message = ByteArray(513) { it.toByte() }
        val envelope = IrohaConnectEnvelopeWire.encode(2, IrohaConnectEnvelopePayload.SignRaw("domain", message))
        val decoded = IrohaConnectEnvelopeWire.decode(envelope).payload as IrohaConnectEnvelopePayload.SignRaw
        envelope.fill(0)
        assertArrayEquals(message, decoded.message)
        val frame = IrohaConnectWire.encodeCiphertext(sid, 2, message)
        val ciphertext = IrohaConnectWire.decodeFrame(frame) as IrohaConnectFrame.Ciphertext
        frame.fill(0)
        assertArrayEquals(message, ciphertext.aead)
        assertArrayEquals(sid, ciphertext.sid)
    }

    @Test
    fun `fixed fields check base64url width and canonical unused bits`() {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        for (size in listOf(1, 2, 3, 16, 32)) {
            val prefix = IrohaConnectEncoding.base64Url(ByteArray(size)).dropLast(1)
            for ((index, c) in alphabet.withIndex()) {
                val text = prefix + c
                val lowMask = when (size % 3) { 1 -> 15; 2 -> 3; else -> 0 }
                if ((index and lowMask) == 0) {
                    val bytes = IrohaConnectEncoding.base64UrlDecode(text, size)
                    assertEquals(text, IrohaConnectEncoding.base64Url(bytes))
                } else {
                    assertThrows(IllegalArgumentException::class.java) { IrohaConnectEncoding.base64UrlDecode(text, size) }
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { IrohaConnectEncoding.base64UrlDecode("A".repeat(8192), 32) }
        val fixture = launchFixture("irohaconnect", IrohaConnectUri.TORII_ROOT + "/")
        try {
            val raw = fixture.uri + "&unknown=" + "a".repeat(8193)
            assertEquals(IrohaConnectUriError.INVALID_URI, assertThrows(IrohaConnectUriException::class.java) {
                IrohaConnectUri.parse(raw)
            }.code)
        } finally { fixture.appKeys.destroy() }
    }

    @Test
    fun `ciphertext frame matches the reference layout through the maximum complete frame size`() {
        val sid = ByteArray(32) { it.toByte() }
        val maximum = IrohaConnectWire.MAX_FRAME_BYTES - 372
        for (direction in IrohaConnectDirection.entries) {
            for (size in listOf(0, 1, 16, 255, 4096, maximum)) {
                val data = ByteArray(size) { (it * 37).toByte() }
                val reference = with(IrohaConnectWire) {
                    val body = struct(u32(direction.tag), byteVector(data))
                    struct(sidElements(sid), u32(direction.tag), u64(Long.MAX_VALUE), tagged(1, body))
                }
                val frame = IrohaConnectWire.encodeCiphertext(sid, Long.MAX_VALUE, data, direction)
                assertArrayEquals(reference, frame)
                val decoded = IrohaConnectWire.decodeFrame(frame) as IrohaConnectFrame.Ciphertext
                assertArrayEquals(data, decoded.aead)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            IrohaConnectWire.encodeCiphertext(sid, 1, ByteArray(maximum + 1))
        }
    }

    private data class LaunchFixture(
        val uri: String,
        val sid: ByteArray,
        val nonce: ByteArray,
        val appKeys: MLKEMPrivateKeyParameters,
    ) {
        fun keys(ciphertext: ByteArray): IrohaConnectDirectionKeys {
            val shared = MLKEMExtractor(appKeys).extractSecret(ciphertext)
            return try { IrohaConnectCrypto.deriveDirectionKeys(sid, shared) } finally { shared.fill(0) }
        }
    }

    private fun launchFixture(
        scheme: String,
        node: String,
        networkId: String = IrohaConnectUri.NETWORK_LITERAL,
        version: Int = 1,
    ): LaunchFixture {
        val keys = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ByteArray(64) { it.toByte() })
        val nonce = ByteArray(16) { (it + 1).toByte() }
        val networkBytes = IrohaNetworkId.parse(networkId)
        val sid = IrohaConnectCrypto.blake2b256(
            "iroha-connect|sid|ml-kem-768|".toByteArray() + networkBytes + keys.publicKey + nonce,
        )
        val token = IrohaConnectEncoding.base64Url(ByteArray(32) { 0x11 })
        val relay = IrohaConnectEncoding.base64Url(ByteArray(32) { 0x22 })
        val uri = "$scheme://connect" +
            "?sid=${IrohaConnectEncoding.base64Url(sid)}" +
            "&network_id=${query(networkId)}" +
            (if (version == 1) "&app_pk=${IrohaConnectEncoding.base64Url(keys.publicKey)}" else "") +
            "&nonce=${IrohaConnectEncoding.base64Url(nonce)}" +
            "&node=${query(node)}" +
            "&v=$version&role=wallet&token=$token&relay=$relay" +
            (if (version == 2) "&s=${IrohaConnectEncoding.base64Url(PAIRING_SECRET)}" else "")
        return LaunchFixture(uri, sid, nonce, keys)
    }

    private fun otherAppKey(): ByteArray =
        MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ByteArray(64) { (it + 1).toByte() }).publicKey

    private fun query(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun canonicalRequest() =
        "iroha.app.request.network.v1\u0000".toByteArray() + IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL) +
            ("POST\n/v1/contracts/call\n\n" + "a".repeat(64) + "\n1200\nfixture").toByteArray()

    /** The network of the shared Iroha fixture: Taira before its reset of 2026-10-22. */
    private object TairaNetworkId {
        const val literal =
            "hash:82531CE8EAE8BFF6BEECA4698BFD13A3BC8BEC5F0EE0D23D428C97FC17AB0F3B#3E94"
    }

    private companion object {
        val PAIRING_SECRET = ByteArray(16) { (0xA0 + it).toByte() }
        fun sidElements(sid: ByteArray): ByteArray = IrohaConnectWire.elementVector(sid).copyOfRange(8, 296)
        const val MNEMONIC =
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        const val URANAI_SIGNING_DOMAIN = IrohaConnectSigningPresentation.TORII_DOMAIN
    }
}
