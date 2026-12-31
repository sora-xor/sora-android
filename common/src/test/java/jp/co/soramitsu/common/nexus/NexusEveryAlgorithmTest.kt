package jp.co.soramitsu.common.nexus

import java.security.MessageDigest
import jp.co.soramitsu.common.nexus.IrohaAddressCodec.validPublicKey
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/**
 * Every signing algorithm of Iroha against Iroha itself. `iroha-signatures.json` and the accounts in
 * `taira-transfers.json` were written by the release that runs Taira. Only `minamoto_sha256` was not:
 * a separate program made it, because that release no longer writes Minamoto's form of an address.
 */
class NexusEveryAlgorithmTest {
    private val phrase = "abandon ".repeat(11) + "about"
    private fun fixture(name: String) = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/nexus/$name.json")).readText())
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.bytes(name: String) = text(name).hexToByteArray()
    private fun algorithm(name: String) = NexusKeyAlgorithm.entries.single { it.policyName == name }

    private fun account(seed: ByteArray, algorithm: NexusKeyAlgorithm, publicKey: ByteArray) =
        IrohaKeyDerivation.DerivedAccount(WalletNetworkId.TAIRA, "", seed, ByteArray(32), publicKey, "", algorithm)

    @Test fun keysAndSignaturesAreThoseOfIroha() {
        val seen = mutableMapOf<NexusKeyAlgorithm, Int>()
        for (row in fixture("iroha-signatures").jsonArray.map { it.jsonObject }) {
            val algorithm = algorithm(row.text("name"))
            val name = "${algorithm.label} ${row.text("seed").take(8)}"
            val key = row.bytes("publicKey")
            val message = row.bytes("message")
            val signature = row.bytes("signature")
            assertEquals(algorithm.wireTag.toInt(), row.getValue("tag").jsonPrimitive.int)
            assertEquals(name, algorithm.publicKeyBytes, key.size)
            assertEquals(name, algorithm.signatureBytes, signature.size)
            assertEquals(name, row.text("text"), algorithm.text(key))
            assertTrue(name, algorithm.validPublicKey(key))
            assertTrue(name, TairaTransferCodec.verify(key, message, signature, algorithm))
            // The wallet uses its derived secret itself as the secp256k1 key; Iroha hashes a seed first.
            if (algorithm != NexusKeyAlgorithm.SECP256K1) {
                val own = TairaTransferCodec.sign(account(row.bytes("seed"), algorithm, key), message)
                assertEquals(name, algorithm.signatureBytes, own.size)
                assertTrue(name, TairaTransferCodec.verify(key, message, own, algorithm))
                // Iroha signs ML-DSA and GOST with fresh randomness, and so does the wallet.
                val random = algorithm.name.startsWith("ML_DSA") || algorithm.name.startsWith("GOST")
                assertEquals(name, !random, own.contentEquals(signature))
            }
            // No other message, signature, key or algorithm passes.
            val changed = signature.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
            assertFalse(name, TairaTransferCodec.verify(key, message + 0, signature, algorithm))
            assertFalse(name, TairaTransferCodec.verify(key, message, changed, algorithm))
            assertFalse(name, TairaTransferCodec.verify(key, message, signature.copyOf(signature.size - 1), algorithm))
            for (other in NexusKeyAlgorithm.entries - algorithm) {
                assertFalse("$name as $other", TairaTransferCodec.verify(key, message, signature, other))
            }
            seen.merge(algorithm, 1, Int::plus)
        }
        assertEquals(NexusKeyAlgorithm.entries.associateWith { 4 }, seen)
    }

    @Test fun everyWalletAccountIsTheOneIrohaNames() {
        val seen = mutableSetOf<Pair<WalletNetworkId, NexusKeyAlgorithm>>()
        for (row in fixture("taira-transfers").jsonObject.getValue("derived").jsonArray.map { it.jsonObject }) {
            val algorithm = algorithm(row.text("algorithm"))
            val network = if (row.text("network") == "taira") NexusNetworks.taira else NexusNetworks.minamoto
            val name = "${network.displayName} ${algorithm.label}"
            val account = IrohaKeyDerivation.derive(phrase, network, algorithm = algorithm)
            val address = account.address
            assertEquals(name, row.text("path"), account.derivationPath)
            assertEquals(name, row.text("public_key_hex"), account.publicKey.toHexString())
            // Minamoto's address still holds the key; Taira's is the hash that Iroha makes now.
            if (network == NexusNetworks.taira) assertEquals(name, row.text("taira"), address)
            else assertEquals(name, row.text("minamoto_sha256"),
                MessageDigest.getInstance("SHA-256").digest(address.encodeToByteArray()).toHexString())
            assertEquals(name, algorithm, NexusKeyAlgorithm.forPath(network.derivationProfile, account.derivationPath))
            val parsed = IrohaAddressCodec.parseAccount(address, network)
            assertEquals(name, algorithm, parsed.algorithm)
            assertTrue(name, parsed.belongsTo(row.text("public_key_hex")))
            assertFalse(name, parsed.belongsTo(ByteArray(algorithm.publicKeyBytes)))
            val restored = checkNotNull(IrohaKeyDerivation.deriveExisting(phrase, network.derivationProfile, address, account.publicKey))
            assertEquals(name, account.derivationPath, restored.derivationPath)
            assertNull(name, IrohaKeyDerivation.deriveExisting(phrase, network.derivationProfile, address,
                account.publicKey.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }))
            if (network == NexusNetworks.taira) {
                assertEquals(name, row.text("witness_bare_hex"), TairaTransferCodec.witness(account.publicKey, algorithm).toHexString())
                assertEquals(name, 69, address.length)
            }
            seen += network.id to algorithm
        }
        assertEquals(26, seen.size)
    }

    /** The three 256-bit GOST sets share one key length, and so do the two 512-bit ones. */
    @Test fun keysOfOneLengthStayApart() {
        for (algorithms in NexusKeyAlgorithm.entries.groupBy { it.publicKeyBytes }.values.filter { it.size > 1 }) {
            val accounts = algorithms.map { IrohaKeyDerivation.derive(phrase, NexusNetworks.taira, algorithm = it) }
            assertEquals(algorithms.size, accounts.map { it.address }.toSet().size)
            for (account in accounts) for (other in accounts - account) {
                assertFalse(IrohaAddressCodec.parse(account.address, 369).belongsTo(other.publicKey))
                assertNull(IrohaKeyDerivation.deriveExisting(phrase, NexusNetworks.taira.derivationProfile, account.address, other.publicKey))
            }
        }
    }
}
