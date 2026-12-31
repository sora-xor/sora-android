package jp.co.soramitsu.common.nexus

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters

/**
 * These are distinct account controllers. I105 curve IDs and Norito algorithm tags are
 * different namespaces. Each admitted algorithm has a unique public key length.
 */
enum class NexusKeyAlgorithm(
    val label: String,
    val publicKeyBytes: Int,
    val signatureBytes: Int,
    internal val curve: Byte,
    internal val wireTag: Byte,
    private val textPrefix: String,
) {
    ED25519("Ed25519", 32, 64, 1, 0, "ed0120"),
    SECP256K1("secp256k1", 33, 64, 4, 1, "e70121"),
    ML_DSA_65("ML-DSA-65", 1952, 3309, 2, 4, "ee01a00f"),
    ML_DSA_87("ML-DSA-87", 2592, 4627, 16, 11, "9224a014");

    /** A public key as Iroha writes it in text: its multihash. */
    fun text(publicKey: ByteArray): String {
        require(publicKey.size == publicKeyBytes)
        return textPrefix + publicKey.toHexString(HexFormat.UpperCase)
    }

    val isPostQuantum: Boolean get() = this == ML_DSA_65 || this == ML_DSA_87

    /** Local restoration stays deterministic even when an existing key is no longer admitted. */
    fun canSelect(networkId: WalletNetworkId, policy: TairaSigningPolicy? = null): Boolean = when (networkId) {
        WalletNetworkId.SORA2 -> false
        WalletNetworkId.MINAMOTO -> true
        WalletNetworkId.TAIRA -> !isPostQuantum || policy?.allows(this) == true
    }

    /** Keep all installed Ed25519 paths byte-for-byte. Other algorithms use separate hardened children. */
    fun path(profile: NexusDerivationProfile): String =
        if (this == ED25519) profile.derivationPath else "${profile.derivationPath}/$wireTag'"

    internal val parameters: MLDSAParameters
        get() = when (this) {
            ML_DSA_65 -> MLDSAParameters.ml_dsa_65
            ML_DSA_87 -> MLDSAParameters.ml_dsa_87
            ED25519, SECP256K1 -> error("NEXUS_NOT_ML_DSA")
        }

    /** Iroha KeyPair::from_seed HKDF-SHA512, followed by FIPS 204 KeyGen_internal. */
    internal fun <T> withMlDsaKey(childSeed: ByteArray, use: (MLDSAPrivateKeyParameters) -> T): T {
        require(childSeed.size == 32 && childSeed.any { it != 0.toByte() })
        val info = when (this) {
            ML_DSA_65 -> "iroha:ml-dsa:fips204:keypair"
            ML_DSA_87 -> "iroha:ml-dsa-87:fips204:keypair"
            ED25519, SECP256K1 -> error("NEXUS_NOT_ML_DSA")
        }
        val hmac = Mac.getInstance("HmacSHA512")
        hmac.init(SecretKeySpec("iroha:ml-dsa:keygen:v1".toByteArray(), "HmacSHA512"))
        val extracted = hmac.doFinal(childSeed)
        val block = try {
            hmac.init(SecretKeySpec(extracted, "HmacSHA512"))
            hmac.update(info.toByteArray())
            hmac.update(1.toByte())
            hmac.doFinal()
        } finally {
            extracted.fill(0)
        }
        val seed = block.copyOf(32)
        block.fill(0)
        val key = try {
            MLDSAPrivateKeyParameters(parameters, seed)
        } finally {
            seed.fill(0)
        }
        return try {
            use(key)
        } finally {
            key.destroy()
        }
    }

    companion object {
        fun forKeyLength(bytes: Int): NexusKeyAlgorithm? = entries.singleOrNull { it.publicKeyBytes == bytes }

        fun forPath(profile: NexusDerivationProfile, path: String): NexusKeyAlgorithm? =
            entries.singleOrNull { it.path(profile) == path }
    }
}
