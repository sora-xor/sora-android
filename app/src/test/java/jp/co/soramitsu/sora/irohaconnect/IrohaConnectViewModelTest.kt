package jp.co.soramitsu.sora.irohaconnect

import androidx.lifecycle.ViewModelStore
import io.mockk.*
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.irohaconnect.*
import jp.co.soramitsu.common.nexus.IrohaKeyDerivation
import jp.co.soramitsu.common.nexus.NexusNetworks
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.*
import jp.co.soramitsu.feature_account_api.domain.interfaces.*
import jp.co.soramitsu.feature_account_api.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.*
import org.junit.Assert.*
import java.net.URLEncoder

/** Exercises the complete protocol through an in-memory relay and isolated wallet records. */
@OptIn(ExperimentalCoroutinesApi::class, DelicateCoroutinesApi::class, ObsoleteCoroutinesApi::class)
class IrohaConnectViewModelTest {
    private val main = newSingleThreadContext("connect-test-main")
    private val user = mockk<UserRepository>()
    private val credentials = mockk<CredentialsRepository>()
    private val db = mockk<AppDatabase>()
    private val dao = mockk<WalletIdentityDao>()
    private val factory = mockk<IrohaConnectTransportFactory>()
    private val resources = mockk<ResourceManager>(relaxed = true)
    private val wallet = SoraAccount("test-wallet", "Main wallet")
    private val selection = MutableStateFlow(wallet)
    private val store = ViewModelStore()
    private lateinit var vm: IrohaConnectViewModel
    private lateinit var appKeys: MLKEMPrivateKeyParameters
    private lateinit var derived: IrohaKeyDerivation.DerivedAccount
    private lateinit var launch: IrohaConnectLaunch
    private lateinit var uri: String
    private lateinit var networkAccount: NetworkAccountLocal
    private val listeners = mutableListOf<IrohaConnectTransportListener>()
    private val relays = mutableListOf<Relay>()
    private val domain = IrohaConnectSigningPresentation.TORII_DOMAIN
    private val lookup = mockk<IrohaConnectSigningKeyLookup>()
    private fun canonicalRequest() =
        "iroha.app.request.network.v1\u0000".toByteArray() + launch.networkIdBytes +
            ("POST\n/v1/contracts/call\n\n" + "a".repeat(64) + "\n" + System.currentTimeMillis() + "\nfixture").toByteArray()
    private val mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"

    @Before fun setup() = runBlocking {
        Dispatchers.setMain(main)
        derived = IrohaKeyDerivation.derive(mnemonic, NexusNetworks.taira)
        appKeys = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ByteArray(64) { it.toByte() })
        val nonce = ByteArray(16) { (it + 1).toByte() }
        val networkID = IrohaConnectUri.NETWORK_LITERAL
        val sid = IrohaConnectCrypto.blake2b256("iroha-connect|sid|ml-kem-768|".toByteArray() + IrohaNetworkId.parse(networkID) + appKeys.publicKey + nonce)
        fun q(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        uri = "irohaconnect://connect?sid=${IrohaConnectEncoding.base64Url(sid)}&network_id=${q(networkID)}" +
            "&app_pk=${IrohaConnectEncoding.base64Url(appKeys.publicKey)}&nonce=${IrohaConnectEncoding.base64Url(nonce)}" +
            "&node=${q(IrohaConnectUri.TORII_ROOT)}&v=1&role=wallet&token=${IrohaConnectEncoding.base64Url(ByteArray(32) { 17 })}&relay=${IrohaConnectEncoding.base64Url(ByteArray(32) { 34 })}"
        launch = IrohaConnectUri.parse(uri)
        every { db.walletIdentityDao() } returns dao
        coEvery { user.withWalletMutationLocked<Any?>(any()) } coAnswers {
            firstArg<suspend (WalletMutationSnapshot) -> Any?>().invoke(WalletMutationSnapshot(selection.value, OnboardingState.REGISTRATION_FINISHED))
        }
        every { user.flowCurSoraAccount() } returns selection
        coEvery { dao.getWallet(wallet.substrateAddress) } returns WalletIdentityLocal(wallet.substrateAddress, wallet.accountName, "MNEMONIC", "VERIFIED", 1)
        coEvery { dao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1) } returns WalletMigrationJournalLocal(WalletMigrationIds.NETWORK_ACCOUNTS_V1, "VERIFIED", 1, 1, wallet.substrateAddress, "integrity", null, 1, 2)
        coEvery { dao.getActiveDeletionOperation() } returns null
        networkAccount = NetworkAccountLocal(wallet.substrateAddress, launch.network.id.wireId,
            IrohaConnectEncoding.hex(derived.publicKey), derived.address, derived.derivationPath, 1, true)
        coEvery { dao.getNetworkAccount(wallet.substrateAddress, launch.network.id.wireId) } returns networkAccount
        coEvery { credentials.isExplicitWatchOnly(wallet) } returns false
        coEvery { credentials.retrieveMnemonic(wallet) } returns mnemonic
        every { factory.connect(any(), any()) } answers {
            listeners += secondArg<IrohaConnectTransportListener>()
            Relay().also { relays += it }
        }
        var tries = 0
        var timer = 0L
        coEvery { user.retrievePin() } returns "123456"
        coEvery { user.retrievePinTriesUsed() } answers { tries }
        coEvery { user.retrieveTimerStartedTimestamp() } answers { timer }
        coEvery { user.retrieveTimerStartedElapsed() } returns -1L
        coEvery { user.savePinTriesUsed(any()) } coAnswers { tries = firstArg() }
        coEvery { user.saveTimerStartedTimestamp(any()) } coAnswers { timer = firstArg() }
        coEvery { user.resetTriesUsed() } coAnswers { tries = 0 }
        coEvery { user.resetTimerStartedTimestamp() } coAnswers { timer = 0L }
        val authSeed = IrohaConnectCrypto.deriveOffchainSeed(derived.privateKeySeed, launch.networkIdBytes)
        val signingKey = IrohaConnectSigningKey(IrohaConnectCrypto.publicKey(authSeed), 1)
        authSeed.fill(0)
        every { lookup.get(IrohaConnectIdentity.address(derived.publicKey)) } returns signingKey
        vm = withContext(main) { IrohaConnectViewModel(user, credentials, db, factory, resources, signingKeyLookup = lookup).also { store.put("connect", it) } }
    }
    @After fun tearDown() = runBlocking {
        withContext(main) { store.clear() }
        derived.destroy(); appKeys.destroy()
        Dispatchers.resetMain(); main.close()
    }
    private suspend fun phase(expected: IrohaConnectUiPhase) {
        // Observe on the owning dispatcher so a published phase cannot outrun the rest of
        // that transition, including installing its relay listener and transport.
        withTimeout(10_000) { while (withContext(main) { vm.state.value.phase } != expected) delay(5) }
    }
    private suspend fun start() { withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.CONNECTING) }
    private fun shortUri() = uri.replace("&app_pk=${IrohaConnectEncoding.base64Url(appKeys.publicKey)}", "").replace("&v=1&", "&v=2&") +
        "&s=${IrohaConnectEncoding.base64Url(ByteArray(16) { 51 })}"
    private fun open(appPublicKey: ByteArray) = IrohaConnectWire.encodeOpen(launch.sid, appPublicKey, launch.networkIdBytes,
        IrohaConnectAppMetadata("Test application", "https://example.test", null), IrohaConnectPermissions(listOf("sign_transaction", "sign_raw"), emptyList(), listOf(domain)))
    private suspend fun pair() {
        start()
        listeners.last().onConnected(); phase(IrohaConnectUiPhase.WAITING_FOR_APP)
        val frame = open(appKeys.publicKey)
        listeners.last().onBinaryMessage(frame); phase(IrohaConnectUiPhase.PAIRING)
        assertTrue(frame.all { it == 0.toByte() })
    }
    private suspend fun connect(): IrohaConnectDirectionKeys {
        pair()
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }
        phase(IrohaConnectUiPhase.CONNECTED)
        val approval = (IrohaConnectWire.decodeFrame(relays.last().frames.single()) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
        assertEquals(IrohaConnectIdentity.address(derived.publicKey), approval.accountId)
        val shared = MLKEMExtractor(appKeys).extractSecret(approval.walletCiphertext)
        return try { IrohaConnectCrypto.deriveDirectionKeys(launch.sid, shared) } finally { shared.fill(0) }
    }
    private fun request(keys: IrohaConnectDirectionKeys, payload: IrohaConnectEnvelopePayload, sequence: Long = 2) {
        val bytes = IrohaConnectCrypto.encrypt(keys.appToWallet, sequence,
            IrohaConnectWire.associatedData(launch.sid, IrohaConnectDirection.APP_TO_WALLET, sequence), IrohaConnectEnvelopeWire.encode(sequence, payload))
        listeners.last().onBinaryMessage(IrohaConnectWire.encodeCiphertext(launch.sid, sequence, bytes, IrohaConnectDirection.APP_TO_WALLET))
    }

    @Test fun `the short link of a QR code pairs like the full link`() = runBlocking {
        val full = uri
        for (link in listOf(shortUri(), full)) {
            uri = link
            connect().destroy()
            assertEquals("Test application", vm.state.value.appName)
            withContext(main) { vm.closeByUser() }; phase(IrohaConnectUiPhase.CLOSED)
        }
    }

    @Test fun `a relay that puts in its own key ends the connection before any review with both links`() = runBlocking {
        val relayKeys = MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, ByteArray(64) { (it + 1).toByte() })
        try {
            val full = uri
            for (link in listOf(shortUri(), full)) {
                uri = link
                start()
                listeners.last().onConnected(); phase(IrohaConnectUiPhase.WAITING_FOR_APP)
                listeners.last().onBinaryMessage(open(relayKeys.publicKey)); phase(IrohaConnectUiPhase.ERROR)
                assertNull(vm.state.value.pairing)
                assertTrue(relays.last().frames.isEmpty()); assertTrue(relays.last().closed)
            }
            coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        } finally { relayKeys.destroy() }
    }

    @Test fun `wrong wallet PIN cannot pair and a stale review cannot consume authentication`() = runBlocking {
        pair()
        val token = vm.state.value.pairing!!.sessionFingerprint
        withContext(main) { vm.approvePairing("123456", "stale-review"); yield() }
        coVerify(exactly = 0) { user.retrievePin() }
        withContext(main) { vm.approvePairing("654321", token) }
        withTimeout(10_000) { while (vm.state.value.authorizationError == null) delay(5) }
        assertEquals(IrohaConnectUiPhase.PAIRING, vm.state.value.phase)
        assertTrue(relays.last().frames.isEmpty())
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        coVerify { user.savePinTriesUsed(1) }
    }

    @Test fun `backgrounding during PIN verification cancels approval before key access`() = runBlocking {
        pair()
        val checking = CompletableDeferred<Unit>()
        val pin = CompletableDeferred<String>()
        coEvery { user.retrievePin() } coAnswers { checking.complete(Unit); pin.await() }
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing!!.sessionFingerprint) }
        checking.await()
        withContext(main) { vm.onAppBackgrounded() }
        pin.complete("123456")
        phase(IrohaConnectUiPhase.CLOSED)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        assertTrue(relays.last().closed)
    }

    @Test fun `existing wallet lockout prevents even a correct PIN from pairing`() = runBlocking {
        pair()
        coEvery { user.retrievePinTriesUsed() } returns 3
        coEvery { user.retrieveTimerStartedTimestamp() } returns System.currentTimeMillis()
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing!!.sessionFingerprint) }
        withTimeout(10_000) { while (vm.state.value.authorizationError == null) delay(5) }
        coVerify(exactly = 0) { user.retrievePin() }
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        assertTrue(relays.last().frames.isEmpty())
    }

    @Test fun `signature requires its own correct wallet PIN and matching request token`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest()))
            phase(IrohaConnectUiPhase.SIGNING)
            val token = vm.state.value.signing!!.requestToken
            val sent = relays.last().frames.size
            coEvery { user.retrievePin() } returns "654321"
            withContext(main) { vm.approveSigning("654321", "stale-request"); yield() }
            withContext(main) { vm.approveSigning("123456", token) }
            withTimeout(10_000) { while (vm.state.value.authorizationError == null) delay(5) }
            assertEquals(IrohaConnectUiPhase.SIGNING, vm.state.value.phase)
            assertEquals(sent, relays.last().frames.size)
            withContext(main) { vm.approveSigning("654321", token) }
            phase(IrohaConnectUiPhase.CONNECTED)
            assertEquals(sent + 1, relays.last().frames.size)
        } finally { keys.destroy() }
    }

    @Test fun `empty launch fails without reading credentials or opening a relay`() = runBlocking {
        withContext(main) { vm.start(null) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `malformed launch never opens a relay`() = runBlocking {
        withContext(main) { vm.start("https://example.test") }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `verified identity connects without reading the signing secret`() = runBlocking {
        start()
        assertEquals("Main wallet", vm.state.value.accountName)
        assertEquals(IrohaConnectIdentity.address(derived.publicKey), vm.state.value.accountAddress)
        listeners.last().onConnected(); phase(IrohaConnectUiPhase.WAITING_FOR_APP)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `unverified wallet never opens a relay`() = runBlocking {
        coEvery { dao.getWallet(wallet.substrateAddress) } returns WalletIdentityLocal(wallet.substrateAddress, "wallet", "MNEMONIC", "PENDING", 1)
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `journal for a different wallet never opens a relay`() = runBlocking {
        coEvery { dao.getMigrationJournal(any()) } returns WalletMigrationJournalLocal(WalletMigrationIds.NETWORK_ACCOUNTS_V1, "VERIFIED", 1, 1, "other-wallet", "integrity", null, 1, 2)
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `disabled network account never opens a relay`() = runBlocking {
        coEvery { dao.getNetworkAccount(any(), any()) } returns networkAccount.copy(enabled = false)
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `stored key must agree with the canonical address`() = runBlocking {
        coEvery { dao.getNetworkAccount(any(), any()) } returns networkAccount.copy(publicKey = "11".repeat(32))
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `pairing displays app and requested scope before reading secrets`() = runBlocking {
        pair()
        assertEquals("Test application", vm.state.value.appName)
        assertEquals(listOf(domain), vm.state.value.pairing?.permissions?.resources)
        assertTrue(relays.last().frames.isEmpty())
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `declining pairing closes the relay without reading signing secrets`() = runBlocking {
        pair(); withContext(main) { vm.rejectPairing() }; phase(IrohaConnectUiPhase.CLOSED)
        assertNull(vm.state.value.pairing)
        assertTrue(relays.last().closed)
        assertEquals(1, relays.last().frames.size)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `watch only wallet cannot approve pairing`() = runBlocking {
        pair(); coEvery { credentials.isExplicitWatchOnly(wallet) } returns true
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        assertTrue(relays.last().closed)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `account record changes during authorization invalidate approval`() = runBlocking {
        pair(); coEvery { dao.getNetworkAccount(any(), any()) } returns networkAccount.copy(enabled = false)
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        assertTrue(relays.last().frames.isEmpty())
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
    }
    @Test fun `approved pairing binds the derived account and clears review state`() = runBlocking {
        val keys = connect()
        try { assertNull(vm.state.value.pairing); assertFalse(relays.last().closed) } finally { keys.destroy() }
    }
    @Test fun `real funded buy requires a second PIN and emits the marked controller signature`() = runBlocking {
        val keys = connect()
        try {
            // This second TS fixture uses the public test mnemonic from setup. Advance only
            // its creation time, which is outside both the executable and the batch binding.
            val payload = requireNotNull(javaClass.getResourceAsStream("/irohaconnect/vm-buy.bin")).use { it.readBytes() }
            val creation = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            assertEquals(1_800_000_000_000L, creation.getLong(98))
            creation.putLong(98, System.currentTimeMillis())
            request(keys, IrohaConnectEnvelopePayload.SignTransaction(payload))
            phase(IrohaConnectUiPhase.SIGNING)
            val review = requireNotNull(vm.state.value.signing)
            assertEquals(IrohaConnectSigningKind.TRANSACTION, review.kind)
            assertTrue(review.readableMessage!!.contains("Maximum total debit 7.025 XOR"))
            assertEquals(1, relays.last().frames.size)
            withContext(main) { vm.approveSigning("123456", review.requestToken) }
            phase(IrohaConnectUiPhase.CONNECTED)
            assertEquals(2, relays.last().frames.size)
            val frame = IrohaConnectWire.decodeFrame(relays.last().frames.last()) as IrohaConnectFrame.Ciphertext
            val result = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP,
                frame.sequence, frame.aead).payload as IrohaConnectEnvelopePayload.SignResultOk
            val digest = IrohaConnectCrypto.transactionDigest(payload)
            assertTrue(IrohaConnectCrypto.verifyEd25519(derived.publicKey, digest, result.signature.signature))
            verify(exactly = 0) { lookup.get(any()) }
            coVerify(exactly = 2) { credentials.retrieveMnemonic(wallet) }
        } finally { keys.destroy() }
    }
    @Test fun `every bridge route is reviewed and signed on a network with the bridge`() = runBlocking {
        val short = shortUri()
        val full = uri
        val launches = listOf(short, full).associateWith { IrohaConnectUri.parse(it, hasBridge = true) }
        mockkObject(IrohaConnectUri)
        try {
            for ((link, parsed) in launches) every { IrohaConnectUri.parse(link, any()) } returns parsed
            val vector = com.google.gson.JsonParser.parseReader(java.io.File("../common/src/test/resources/irohaconnect/bridge-transfer.json").reader()).asJsonObject
            fun payload(source: com.google.gson.JsonObject, name: String) = java.util.Base64.getDecoder().decode(source.get(name).asString).also {
                // The same transfer, made now by the account of this wallet on its network. No field of them is inside the instruction.
                IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL).copyInto(it, 6)
                IrohaConnectIdentity.account(derived.publicKey).copyInto(it, 47)
                java.nio.ByteBuffer.wrap(it).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(98, System.currentTimeMillis())
            }
            for ((link, parsed) in launches) {
                uri = link
                launch = parsed
                start(); listeners.last().onConnected(); phase(IrohaConnectUiPhase.WAITING_FOR_APP)
                assertEquals(parsed.networkName, vm.state.value.networkName)
                listeners.last().onBinaryMessage(IrohaConnectWire.encodeOpen(launch.sid, appKeys.publicKey, launch.networkIdBytes,
                    IrohaConnectAppMetadata("Test application", "https://example.test", null), IrohaConnectPermissions(listOf("sign_transaction"), emptyList(), null)))
                phase(IrohaConnectUiPhase.PAIRING)
                val pairing = requireNotNull(vm.state.value.pairing)
                assertTrue(pairing.hasBridge)
                withContext(main) { vm.approvePairing("123456", pairing.sessionFingerprint) }; phase(IrohaConnectUiPhase.CONNECTED)
                assertNull(vm.state.value.signingPublicKey)
                val approval = (IrohaConnectWire.decodeFrame(relays.last().frames.single()) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
                val shared = MLKEMExtractor(appKeys).extractSecret(approval.walletCiphertext)
                val keys = IrohaConnectCrypto.deriveDirectionKeys(launch.sid, shared)
                var sequence = 2L
                for ((expected, payload) in listOf(
                    "XOR to TON Testnet" to payload(vector, "payload"),
                    "KUSD to TON Testnet" to payload(vector, "kusd"),
                    "XOR to Solana Testnet" to payload(vector.getAsJsonObject("solana"), "payload"),
                    "XOR to Ethereum Sepolia Testnet" to payload(vector.getAsJsonObject("ethereum"), "payload"),
                )) {
                    request(keys, IrohaConnectEnvelopePayload.SignTransaction(payload), sequence++)
                    phase(IrohaConnectUiPhase.SIGNING)
                    val review = requireNotNull(vm.state.value.signing)
                    assertEquals(expected, review.bridgeTransfer?.let { it.symbol + " to " + it.destination })
                    withContext(main) { vm.approveSigning("000000", review.requestToken) }; phase(IrohaConnectUiPhase.SIGNING)
                    withContext(main) { vm.approveSigning("123456", review.requestToken) }; phase(IrohaConnectUiPhase.CONNECTED)
                    val frame = IrohaConnectWire.decodeFrame(relays.last().frames.last()) as IrohaConnectFrame.Ciphertext
                    val result = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP,
                        frame.sequence, frame.aead).payload as IrohaConnectEnvelopePayload.SignResultOk
                    assertTrue(IrohaConnectCrypto.verifyEd25519(derived.publicKey, IrohaConnectCrypto.transactionDigest(payload), result.signature.signature))
                }
                keys.destroy()
                withContext(main) { vm.closeByUser() }; phase(IrohaConnectUiPhase.CLOSED)
            }
        } finally { unmockkObject(IrohaConnectUri) }
    }
    @Test fun `readable signing requires an explicit authenticated approval`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest()))
            phase(IrohaConnectUiPhase.SIGNING)
            assertTrue(vm.state.value.signing?.readableMessage?.contains("/v1/contracts/call") == true)
            assertEquals(1, relays.last().frames.size)
            withContext(main) { vm.approveSigning("123456", vm.state.value.signing?.requestToken.orEmpty()) }; phase(IrohaConnectUiPhase.CONNECTED)
            assertNull(vm.state.value.signing)
            assertEquals(2, relays.last().frames.size)
            val response = IrohaConnectWire.decodeFrame(relays.last().frames.last()) as IrohaConnectFrame.Ciphertext
            val decoded = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP, response.sequence, response.aead)
            assertTrue(decoded.payload is IrohaConnectEnvelopePayload.SignResultOk)
        } finally { keys.destroy() }
    }
    @Test fun `missing controller or mismatched registration refuses raw without controller fallback`() = runBlocking {
        val keys = connect()
        try {
            val key = vm.state.value.signingPublicKey
            assertTrue(key!!.matches(Regex("ed0120[A-F0-9]{64}")))
            assertNotEquals("ed0120" + derived.publicKey.toHexString().uppercase(), key)
            every { lookup.get(any()) } returnsMany listOf(
                null, IrohaConnectSigningKey(derived.publicKey, 1), IrohaConnectSigningKey(ByteArray(32) { 12 }, 7),
            )
            for (sequence in 2L..4L) {
                request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest()), sequence)
                phase(IrohaConnectUiPhase.SIGNING)
                withContext(main) { vm.approveSigning("123456", vm.state.value.signing!!.requestToken) }
                phase(IrohaConnectUiPhase.CONNECTED)
                val frame = IrohaConnectWire.decodeFrame(relays.last().frames.last()) as IrohaConnectFrame.Ciphertext
                val result = IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid,
                    IrohaConnectDirection.WALLET_TO_APP, frame.sequence, frame.aead).payload
                assertEquals("SIGNING_KEY_UNAVAILABLE", (result as IrohaConnectEnvelopePayload.SignResultError).code)
            }
            verify(exactly = 3) { lookup.get(IrohaConnectIdentity.address(derived.publicKey)) }
            withContext(main) { vm.onAppBackgrounded() }
            phase(IrohaConnectUiPhase.CLOSED)
            assertNull(vm.state.value.signingPublicKey)
        } finally { keys.destroy() }
    }
    @Test fun `declined signing clears request while leaving the paired session open`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest())); phase(IrohaConnectUiPhase.SIGNING)
            clearMocks(credentials, answers = false)
            withContext(main) { vm.rejectSigning() }; phase(IrohaConnectUiPhase.CONNECTED)
            assertNull(vm.state.value.signing)
            assertFalse(relays.last().closed)
            coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        } finally { keys.destroy() }
    }
    @Test fun `unreadable request cannot trigger authenticated signing`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, byteArrayOf(1, 2, 3))); phase(IrohaConnectUiPhase.SIGNING)
            assertNull(vm.state.value.signing?.readableMessage)
            clearMocks(credentials, answers = false)
            withContext(main) { vm.approveSigning("123456", vm.state.value.signing?.requestToken.orEmpty()); yield() }
            assertEquals(IrohaConnectUiPhase.SIGNING, vm.state.value.phase)
            assertEquals(1, relays.last().frames.size)
            coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }
        } finally { keys.destroy() }
    }
    @Test fun `malformed relay bytes are zeroed and close the session`() = runBlocking {
        start(); val invalid = byteArrayOf(1, 2, 3)
        listeners.last().onBinaryMessage(invalid); phase(IrohaConnectUiPhase.ERROR)
        assertTrue(invalid.all { it == 0.toByte() }); assertTrue(relays.last().closed)
    }
    @Test fun `backgrounding closes pending approval and clears sensitive review`() = runBlocking {
        pair(); withContext(main) { vm.onAppBackgrounded() }; phase(IrohaConnectUiPhase.CLOSED)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed)
    }
    @Test fun `wallet switch closes the old account session`() = runBlocking {
        pair(); selection.value = SoraAccount("other-wallet", "Other")
        phase(IrohaConnectUiPhase.ERROR)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed)
    }
    @Test fun `a second link never takes the place of a request or a connection`() = runBlocking {
        suspend fun stays(expected: IrohaConnectUiPhase, link: String?) {
            val before = withContext(main) { vm.state.value }
            withContext(main) { vm.start(link) }
            withTimeout(10_000) { while (withContext(main) { vm.state.value.notice } == null) delay(5) }
            val after = withContext(main) { vm.state.value }
            assertEquals(expected, after.phase)
            assertEquals(before, after.copy(notice = before.notice))
            assertEquals(1, listeners.size); assertFalse(relays.single().closed)
        }
        pair()
        // A second link for the same wallet, a broken one and an empty one.
        for (link in listOf(shortUri(), "https://example.test", null)) stays(IrohaConnectUiPhase.PAIRING, link)
        // The first request still works: its approval goes to the first relay.
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }
        phase(IrohaConnectUiPhase.CONNECTED)
        stays(IrohaConnectUiPhase.CONNECTED, shortUri())
        val approval = (IrohaConnectWire.decodeFrame(relays.single().frames.single()) as IrohaConnectFrame.Control).control as IrohaConnectControl.Approve
        val shared = MLKEMExtractor(appKeys).extractSecret(approval.walletCiphertext)
        val keys = IrohaConnectCrypto.deriveDirectionKeys(launch.sid, shared)
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest())); phase(IrohaConnectUiPhase.SIGNING)
            assertNull("a new request starts without the old notice", vm.state.value.notice)
            stays(IrohaConnectUiPhase.SIGNING, shortUri())
            withContext(main) { vm.rejectSigning() }; phase(IrohaConnectUiPhase.CONNECTED)
            assertEquals(2, relays.single().frames.size)
        } finally { keys.destroy() }
        // Once it is closed, the next link opens.
        withContext(main) { vm.closeByUser() }; phase(IrohaConnectUiPhase.CLOSED)
        start(); assertNull(vm.state.value.notice); assertEquals(2, listeners.size)
    }
    @Test fun `old relay callbacks cannot change a replacement session`() = runBlocking {
        start(); val old = listeners.single()
        withContext(main) { vm.start(uri) }
        withTimeout(10_000) { while (withContext(main) { listeners.size } != 2) delay(5) }
        old.onFailure(); old.onClosed("stale"); old.onConnected()
        withContext(main) { yield() }
        assertEquals(IrohaConnectUiPhase.CONNECTING, vm.state.value.phase)
        assertTrue(relays.first().closed); assertFalse(relays.last().closed)
    }
    @Test fun `relay failure and remote closure clear pending review`() = runBlocking {
        pair(); listeners.last().onFailure(); phase(IrohaConnectUiPhase.ERROR)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed)
    }
    @Test fun `remote closure preserves its reason and releases the relay`() = runBlocking {
        pair(); listeners.last().onClosed("Application finished"); phase(IrohaConnectUiPhase.CLOSED)
        assertEquals("Application finished", vm.state.value.message)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed)
    }
    @Test fun `user closure releases the relay and clears pending review`() = runBlocking {
        pair(); withContext(main) { vm.closeByUser() }; phase(IrohaConnectUiPhase.CLOSED)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed)
    }
    @Test fun `encrypted display is bounded and remote protocol close clears the active account`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.Display("a".repeat(100), "b".repeat(200)))
            withTimeout(10_000) { while (vm.state.value.message != "a".repeat(80) + " — " + "b".repeat(160)) delay(5) }
            assertEquals(IrohaConnectUiPhase.CONNECTED, vm.state.value.phase)
            request(keys, IrohaConnectEnvelopePayload.Close("Application complete"), 3)
            phase(IrohaConnectUiPhase.CLOSED)
            assertEquals("Application complete", vm.state.value.message)
            assertNull(vm.state.value.signing); assertTrue(relays.last().closed)
        } finally { keys.destroy() }
    }
    @Test fun `relay refusing pairing approval cannot leave an authorized session open`() = runBlocking {
        pair(); relays.last().sendFailure = true
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        assertNull(vm.state.value.pairing); assertTrue(relays.last().closed); assertTrue(relays.last().frames.isEmpty())
    }
    @Test fun `relay refusing declined signature closes and clears the review`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest())); phase(IrohaConnectUiPhase.SIGNING)
            relays.last().sendFailure = true
            withContext(main) { vm.rejectSigning() }; phase(IrohaConnectUiPhase.ERROR)
            assertNull(vm.state.value.signing); assertTrue(relays.last().closed)
        } finally { keys.destroy() }
    }
    @Test fun `relay refusing an approved signature still destroys the active session`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest())); phase(IrohaConnectUiPhase.SIGNING)
            relays.last().sendFailure = true
            withContext(main) { vm.approveSigning("123456", vm.state.value.signing?.requestToken.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
            assertNull(vm.state.value.signing); assertTrue(relays.last().closed)
        } finally { keys.destroy() }
    }
    @Test fun `secret replacement during signature review cannot sign another identity`() = runBlocking {
        val keys = connect()
        try {
            request(keys, IrohaConnectEnvelopePayload.SignRaw(domain, canonicalRequest())); phase(IrohaConnectUiPhase.SIGNING)
            coEvery { credentials.retrieveMnemonic(wallet) } returns "legal winner thank year wave sausage worth useful legal winner thank yellow"
            withContext(main) { vm.approveSigning("123456", vm.state.value.signing?.requestToken.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
            assertNull(vm.state.value.signing); assertTrue(relays.last().closed)
            val responses = relays.last().frames.drop(1).mapNotNull { IrohaConnectWire.decodeFrame(it) as? IrohaConnectFrame.Ciphertext }
            assertTrue(responses.none { IrohaConnectEnvelopeWire.decrypt(keys.walletToApp, launch.sid, IrohaConnectDirection.WALLET_TO_APP, it.sequence, it.aead).payload is IrohaConnectEnvelopePayload.SignResultOk })
        } finally { keys.destroy() }
    }
    @Test fun `changed selected wallet under authorization lock prevents pairing`() = runBlocking {
        pair()
        coEvery { user.withWalletMutationLocked<Any?>(any()) } coAnswers {
            firstArg<suspend (WalletMutationSnapshot) -> Any?>().invoke(WalletMutationSnapshot(wallet.copy(substrateAddress = "other"), OnboardingState.REGISTRATION_FINISHED))
        }
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }; assertTrue(relays.last().closed)
    }
    @Test fun `missing selected wallet under authorization lock prevents pairing`() = runBlocking {
        pair()
        coEvery { user.withWalletMutationLocked<Any?>(any()) } coAnswers {
            firstArg<suspend (WalletMutationSnapshot) -> Any?>().invoke(WalletMutationSnapshot(null, OnboardingState.REGISTRATION_FINISHED))
        }
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }; assertTrue(relays.last().closed)
    }
    @Test fun `network record replacement during review prevents even an otherwise valid derivation`() = runBlocking {
        pair(); coEvery { dao.getNetworkAccount(any(), any()) } returns networkAccount.copy(publicKey = "0x" + networkAccount.publicKey)
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()) }; phase(IrohaConnectUiPhase.ERROR)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }; assertTrue(relays.last().closed)
    }
    @Test fun `missing persisted identity or network account never opens a relay`() = runBlocking {
        coEvery { dao.getWallet(wallet.substrateAddress) } returns null
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
        coEvery { dao.getWallet(wallet.substrateAddress) } returns WalletIdentityLocal(wallet.substrateAddress, "Wallet", "MNEMONIC", "VERIFIED", 1)
        coEvery { dao.getNetworkAccount(any(), any()) } returns null
        withContext(main) { vm.start(uri) }; phase(IrohaConnectUiPhase.ERROR)
        verify(exactly = 0) { factory.connect(any(), any()) }
    }
    @Test fun `authentication callbacks outside a pending review have no signing side effects`() = runBlocking {
        start()
        withContext(main) { vm.approvePairing("123456", vm.state.value.pairing?.sessionFingerprint.orEmpty()); vm.approveSigning("123456", vm.state.value.signing?.requestToken.orEmpty()); vm.rejectSigning(); yield() }
        assertEquals(IrohaConnectUiPhase.CONNECTING, vm.state.value.phase)
        coVerify(exactly = 0) { credentials.retrieveMnemonic(any()) }; assertFalse(relays.last().closed)
    }
    @Test fun `delivery after viewmodel cancellation clears its owned bytes`() = runBlocking {
        start()
        val listener = listeners.single()
        withContext(main) { store.clear() }
        val frame = byteArrayOf(1, 2, 3)
        val delivery = listener.onBinaryMessage(frame)
        delivery.join()
        assertTrue(delivery.isCancelled)
        assertArrayEquals(ByteArray(3), frame)
    }

    @Test fun `late ciphertext from a previous relay is zeroed without affecting replacement`() = runBlocking {
        start(); val old = listeners.single()
        withContext(main) { vm.start(uri) }
        withTimeout(10_000) { while (withContext(main) { listeners.size } != 2) delay(5) }
        val frame = byteArrayOf(1, 2, 3); old.onBinaryMessage(frame)
        withTimeout(10_000) { while (frame.any { it != 0.toByte() }) delay(5) }
        assertEquals(IrohaConnectUiPhase.CONNECTING, vm.state.value.phase); assertFalse(relays.last().closed)
    }
    @Test fun `local close remains effective when the relay refuses its final message`() = runBlocking {
        val keys = connect()
        try {
            relays.last().sendFailure = true
            withContext(main) { vm.closeByUser() }; phase(IrohaConnectUiPhase.CLOSED)
            assertTrue(relays.last().closed); assertNull(vm.state.value.pairing); assertNull(vm.state.value.signing)
        } finally { keys.destroy() }
    }
    private class Relay : IrohaConnectTransport {
        val frames = mutableListOf<ByteArray>()
        var closed = false
        var sendFailure = false
        override fun send(bytes: ByteArray) { if (sendFailure) throw IllegalStateException("Relay unavailable"); frames += bytes.copyOf() }
        override fun close() { closed = true }
    }
}
