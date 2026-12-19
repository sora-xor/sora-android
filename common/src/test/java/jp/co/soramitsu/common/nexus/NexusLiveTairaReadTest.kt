package jp.co.soramitsu.common.nexus

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in, anonymous public reads only. Never signs, creates accounts or submits transactions. */
class NexusLiveTairaReadTest {
    @Test
    fun `Taira chain and node admit Ed25519 secp256k1 ML-DSA-65 and ML-DSA-87`() = runBlocking {
        assumeTrue(System.getenv("SORA_LIVE_TAIRA_READS") == "1")
        val policy = NexusToriiClient(Json { ignoreUnknownKeys = true }).tairaSigningPolicy()
        val required = listOf(
            NexusKeyAlgorithm.ED25519,
            NexusKeyAlgorithm.SECP256K1,
            NexusKeyAlgorithm.ML_DSA_65,
            NexusKeyAlgorithm.ML_DSA_87
        )
        for (key in required) {
            assertTrue("Missing Taira admission for ${key.label}", policy.allows(key))
            assertTrue(key.canSelect(WalletNetworkId.TAIRA, policy))
        }
    }

    @Test
    fun `Taira reads XOR balances and movement pages for both long ML-DSA addresses`() = runBlocking {
        assumeTrue(System.getenv("SORA_LIVE_TAIRA_READS") == "1")
        val client = NexusToriiClient(Json { ignoreUnknownKeys = true })
        val network = NexusNetworks.taira
        val xor = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
        // Public BIP-39 fixture from NexusMlDsaTest. Only the address leaves the device.
        val mnemonic = "abandon ".repeat(11) + "about"
        for (algorithm in listOf(NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) {
            val account = IrohaKeyDerivation.derive(mnemonic, network, algorithm = algorithm)
            val address = try {
                account.address
            } finally {
                account.destroy()
            }
            assertEquals(algorithm, IrohaAddressCodec.parseAccount(address, network).algorithm)
            val balance = client.getXorBalance(network, address)
            assertEquals(address, balance.accountId)
            assertEquals(xor, balance.asset)
            assertTrue(balance.quantity.toBigDecimal().signum() >= 0)

            val first = client.committedXorTransferPage(network, address, xor, null)
            assertTrue(first.items.size <= 25)
            assertTrue(first.items.all { it.sender == address || it.receiver == address })
            first.nextCursor?.let { cursor ->
                val next = client.committedXorTransferPage(network, address, xor, cursor)
                assertNotEquals(cursor, next.nextCursor)
                assertTrue(first.sourceItemIds.intersect(next.sourceItemIds).isEmpty())
            }
        }
    }

    @Test
    fun `canonical Taira HTTPS checkpoint binds a fresh applied block`() = runBlocking {
        assumeTrue(System.getenv("SORA_LIVE_TAIRA_READS") == "1")
        val checkpoint = TairaSigningClient().checkpoint()
        assertTrue(checkpoint.height > 0)
        assertEquals(checkpoint.hash, NexusTransactionHash.normalized(checkpoint.hash))
    }

    @Test
    fun `canonical public Taira serves health XOR balance and account movements`() = runBlocking {
        assumeTrue(System.getenv("SORA_LIVE_TAIRA_READS") == "1")
        val json = Json { ignoreUnknownKeys = true }
        val fixture = json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/taira-2026-10-13/balance.json")).readText()).jsonObject
        val account = fixture.getValue("result").jsonObject.getValue("structuredContent").jsonObject.getValue("body").jsonObject
            .getValue("items").jsonArray.single().jsonObject.getValue("account_id").jsonPrimitive.content
        val client = NexusToriiClient(json)
        assertEquals("Healthy", client.health(NexusNetworks.taira))
        assertEquals(TairaTestnetContract.XOR_ASSET_DEFINITION_ID, client.getXorBalance(NexusNetworks.taira, account).asset)
        val page = client.committedXorTransferPage(NexusNetworks.taira, account, TairaTestnetContract.XOR_ASSET_DEFINITION_ID, null)
        assertTrue(page.items.size <= 100)
    }
}
