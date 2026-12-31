package jp.co.soramitsu.common.nexus

import java.math.BigInteger
import java.security.MessageDigest
import jp.co.soramitsu.common.ethereum.Secp256k1
import org.bouncycastle.util.BigIntegers
import org.junit.Assert.*
import org.junit.Test

class NexusMlDsaTest {
    private val mnemonic = "abandon ".repeat(11) + "about"
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    @Test
    fun crossPlatformVectors() {
        // SHA-256 of the complete compressed/raw key and UTF-8 I105 address, respectively.
        vector(NexusNetworks.minamoto, NexusKeyAlgorithm.SECP256K1, "02000421",
            "36bc5f595f92ede330123d90ebb6939f07b0944f9a25f6b085eef528a4adf32e",
            "0bd7465398cd59836dcab899874bbc346ad9166cb92804e9d75863d620556dd4")
        vector(NexusNetworks.minamoto, NexusKeyAlgorithm.ML_DSA_65, "02020207a0",
            "358b5609d507c52aab6fefb2544be4b2194d6468c7581f7710a382a02bc0804a",
            "62bb946e5d21c4de600188b34cb8434fff6ee58c00c51f662b1b78c3201f9337")
        vector(NexusNetworks.minamoto, NexusKeyAlgorithm.ML_DSA_87, "0202100a20",
            "14977ca5f5c8ba92f2278bfe63cb02c7f10094f568b97fbfec393c22dde41142",
            "44eefc2c17be3c0ad8b23ba6ed3576d76d3ac712f89ee5167f749ffed2c4cb56")
        vector(NexusNetworks.taira, NexusKeyAlgorithm.SECP256K1, "02000421",
            "4478ef74293dce64005d6a0c5239271be3b9b693e7eed25a82d31be42c86811a",
            "34f0b3d949472766a0972d50929a5c02af10805fad4fcb948e131fe69e2cccd5")
        vector(NexusNetworks.taira, NexusKeyAlgorithm.ML_DSA_65, "02020207a0",
            "1dcb9d980324d83ae058d80292e1c90cd111011888abe24f479026255ebf2130",
            "63e8d62a2984564661f580d8b0f762f87e338aeea60cad4491e8f7841f4fae7a")
        vector(NexusNetworks.taira, NexusKeyAlgorithm.ML_DSA_87, "0202100a20",
            "30b0cf90fc4c5997f0cad4644f84eb70561b6af9316beb9a026296874a1671ec",
            "8fa509cdab13b6350f17cbb87eb06e9337405e4333d5e6c39fa55a2fe3e19848")
    }

    private fun vector(network: NexusNetwork, algorithm: NexusKeyAlgorithm, prefix: String, publicKey: String, address: String) {
        val account = IrohaKeyDerivation.derive(mnemonic, network, algorithm = algorithm)
        try {
            val parsed = IrohaAddressCodec.parse(account.address, network.chainDiscriminant)
            assertEquals(algorithm, parsed.algorithm)
            // Minamoto's address holds the key; Taira's holds its commitment.
            val canonical = if (network == NexusNetworks.taira) NexusAccountId.of(account.publicKey, algorithm).toString()
                else prefix + account.publicKey.toHexString()
            assertEquals("0x$canonical", parsed.canonicalHex)
            assertTrue(parsed.belongsTo(account.publicKey))
            assertEquals(publicKey, digest(account.publicKey))
            assertEquals(address, digest(account.address.toByteArray()))
            val restored = checkNotNull(IrohaKeyDerivation.deriveExisting(mnemonic.replace(" ", ", "),
                network.derivationProfile, account.address, account.publicKey))
            try {
                assertEquals(algorithm, restored.algorithm)
                assertEquals(account.derivationPath, restored.derivationPath)
                val message = "Nexus".toByteArray()
                val signature = TairaTransferCodec.sign(restored, message)
                assertEquals(algorithm.signatureBytes, signature.size)
                assertTrue(TairaTransferCodec.verify(account.publicKey, message, signature, algorithm))
                assertFalse(TairaTransferCodec.verify(account.publicKey, message + 0, signature, algorithm))
                if (network == NexusNetworks.taira && algorithm == NexusKeyAlgorithm.SECP256K1) {
                    assertEquals(
                        "c99217065ca7921f81f96dd29d3b74c0ae01cf56db60f282c75e823a66e34e24" +
                            "1437af1f66d6d3f49bdef340f486088973f443985b3b588dc4e9e4fde19bb380",
                        signature.toHexString(),
                    )
                    val s = BigInteger(1, signature.copyOfRange(32, 64))
                    val high = signature.copyOf(32) + BigIntegers.asUnsignedByteArray(32, Secp256k1.order - s)
                    assertFalse(TairaTransferCodec.verify(account.publicKey, message, high, algorithm))
                }
            } finally {
                restored.destroy()
            }
            assertEquals(parsed, IrohaAddressCodec.parseAccount(account.address, network))
        } finally {
            account.destroy()
        }
        assertTrue(account.privateKeySeed.all { it.toInt() == 0 })
        assertTrue(account.chainCode.all { it.toInt() == 0 })
    }

    @Test
    fun malformedAndUnsupportedControllersCannotBecomePaymentAddresses() {
        for (length in listOf(33, 34, 1951, 1952, 2592)) {
            assertThrows(IllegalArgumentException::class.java) { IrohaAddressCodec.encode(ByteArray(length), 369) }
        }
        for (algorithm in NexusKeyAlgorithm.entries) for (key in listOf(ByteArray(algorithm.publicKeyBytes),
            ByteArray(algorithm.publicKeyBytes - 1) { 1 }, ByteArray(algorithm.publicKeyBytes + 1) { 1 })) {
            assertThrows(IllegalArgumentException::class.java) { IrohaAddressCodec.encode(key, 369, algorithm) }
        }
        for (algorithm in NexusKeyAlgorithm.entries) {
            assertFalse(algorithm.canSelect(WalletNetworkId.SORA2))
            assertTrue(algorithm.canSelect(WalletNetworkId.MINAMOTO))
            assertEquals(!algorithm.needsAdmission, algorithm.canSelect(WalletNetworkId.TAIRA))
        }
        for (algorithm in listOf(NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) {
            assertTrue(algorithm.canSelect(WalletNetworkId.TAIRA, TairaSigningPolicy(setOf(algorithm))))
            val key = ByteArray(algorithm.publicKeyBytes) { 1 }
            val instruction = TairaTransferCodec.instructionJSON(NexusAccountId.of(ByteArray(32) { 1 }), NexusAccountId.of(key, algorithm),
                TairaTestnetContract.XOR_ASSET_DEFINITION_ID, "1")
            assertTrue(instruction.isNotBlank())
        }
    }
}
