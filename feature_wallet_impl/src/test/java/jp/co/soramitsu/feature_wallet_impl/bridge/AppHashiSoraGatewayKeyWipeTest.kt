package jp.co.soramitsu.feature_wallet_impl.bridge

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.math.BigInteger
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiSoraRpcClient
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.sora.substrate.substrate.ExtrinsicManager
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bridge's SORA signer keeps no copy of the decrypted signing key after its one use. */
class AppHashiSoraGatewayKeyWipeTest {

    private fun keypair() = Sr25519Keypair(ByteArray(64) { 7 }, ByteArray(32) { 1 }, ByteArray(32) { 9 })

    private val extrinsicManager = mockk<ExtrinsicManager>()
    private val credentials = mockk<CredentialsRepository>()

    private fun gateway() = AppHashiSoraGateway(
        rpc = HashiSoraRpcClient({ _, _ -> error("no network in this test") }),
        signerReports = { error("no network in this test") },
        chainSupport = mockk(),
        extrinsicManager = extrinsicManager,
        runtimeRpcClient = mockk(),
        credentials = credentials,
        assetsInteractor = mockk(),
        pendingSubmissions = mockk(),
    )

    @Test
    fun `the signing key is wiped once the transfer is signed`() = runBlocking {
        val key = keypair()
        var seenWhileSigning: ByteArray? = null
        coEvery { credentials.retrieveKeyPair(testAccount) } returns key
        val prepared = mockk<ExtrinsicManager.PreparedExtrinsic> {
            every { transactionHash } returns "0x" + "ee".repeat(32)
            every { encoded } returns "0x1234"
        }
        coEvery { extrinsicManager.prepareExtrinsic(testAccount.substrateAddress, key, any(), any()) } coAnswers {
            seenWhileSigning = key.privateKey.copyOf()
            prepared
        }
        val signed = gateway().signTransfer(testAccount, HashiBridgeContract.XOR_ASSET_ID, ByteArray(20) { 2 }, BigInteger.ONE)
        assertEquals("0x1234", signed.encoded)
        assertTrue("the signer had the key", seenWhileSigning!!.all { it == 7.toByte() })
        assertTrue("private key wiped", key.privateKey.all { it == 0.toByte() })
        assertTrue("nonce wiped", key.nonce.all { it == 0.toByte() })
    }

    @Test
    fun `the signing key is wiped when signing is refused or fails`() = runBlocking {
        val key = keypair()
        coEvery { credentials.retrieveKeyPair(testAccount) } returns key
        coEvery { extrinsicManager.prepareExtrinsic(any(), any(), any(), any()) } throws IllegalStateException("SIGNING_WALLET_UNAVAILABLE")
        val failure = runCatching {
            gateway().signTransfer(testAccount, HashiBridgeContract.XOR_ASSET_ID, ByteArray(20) { 2 }, BigInteger.ONE)
        }.exceptionOrNull()
        assertEquals("SIGNING_WALLET_UNAVAILABLE", failure?.message)
        assertTrue(key.privateKey.all { it == 0.toByte() })
        assertTrue(key.nonce.all { it == 0.toByte() })
    }
}
