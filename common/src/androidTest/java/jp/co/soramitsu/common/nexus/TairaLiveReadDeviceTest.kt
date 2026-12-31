package jp.co.soramitsu.common.nexus

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.URI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Public reads from live Taira over the phone's own connection. Runs only when asked to, with
 * `-e soraLiveTairaReads 1`, and never signs, creates an account or sends a transaction.
 */
@RunWith(AndroidJUnit4::class)
class TairaLiveReadDeviceTest {
    private val client = NexusToriiClient(Json { ignoreUnknownKeys = true })
    private val network = NexusNetworks.taira

    @Before fun onlyWhenAsked() =
        assumeTrue(InstrumentationRegistry.getArguments().getString("soraLiveTairaReads") == "1")

    @Test fun onlyPhonesBelowAndroid10BringTheirOwnTls() {
        val factory = TairaTls.socketFactoryFor(URI(TairaTestnetContract.TORII_ROOT).host)
        assertEquals(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q, factory != null)
    }

    @Test fun healthPolicyBalancesHistoryAndLatestBlockLoad() = runBlocking {
        assertEquals("Healthy", client.health(network))
        val policy = client.tairaSigningPolicy()
        // The public BIP-39 example. Only the address leaves the phone.
        val mnemonic = "abandon ".repeat(11) + "about"
        for (algorithm in listOf(NexusKeyAlgorithm.ED25519, NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) {
            assertTrue(algorithm.label, policy.allows(algorithm))
            val account = IrohaKeyDerivation.derive(mnemonic, network, algorithm = algorithm)
            val address = try { account.address } finally { account.destroy() }
            val balance = client.getXorBalance(network, address)
            assertEquals(address, balance.accountId)
            assertEquals(TairaTestnetContract.XOR_ASSET_DEFINITION_ID, balance.asset)
            val history = client.committedXorTransferPage(network, address, TairaTestnetContract.XOR_ASSET_DEFINITION_ID, null)
            assertTrue(history.items.all { it.sender == address || it.receiver == address })
        }
        assertTrue(TairaSigningClient().checkpoint().height > 0)
    }
}
