package jp.co.soramitsu.common.nexus

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters

/**
 * Every signing algorithm of Iroha, in the order people see them. I105 curve IDs and Norito
 * algorithm tags are different namespaces. Several algorithms share a public key length, so a key
 * is always passed together with its algorithm.
 */
enum class NexusKeyAlgorithm(
    val label: String,
    /** The name in the network's signing policy. */
    internal val policyName: String,
    val publicKeyBytes: Int,
    val signatureBytes: Int,
    internal val curve: Byte,
    internal val wireTag: Byte,
    private val textPrefix: String,
) {
    ED25519("Ed25519", "ed25519", 32, 64, 1, 0, "ed0120"),
    SECP256K1("secp256k1", "secp256k1", 33, 64, 4, 1, "e70121"),
    ML_DSA_65("ML-DSA-65", "ml-dsa", 1952, 3309, 2, 4, "ee01a00f"),
    ML_DSA_87("ML-DSA-87", "ml-dsa-87", 2592, 4627, 16, 11, "9224a014"),
    AIGIS("Aigis-Sig2", "aigis-sig2-sm3", 1312, 2445, 17, 12, "9180c001a00a"),
    BLS_NORMAL("BLS normal", "bls_normal", 48, 96, 3, 2, "ea0130"),
    BLS_SMALL("BLS small", "bls_small", 96, 48, 5, 3, "eb0160"),
    SM2("SM2", "sm2", 83, 64, 15, 10, "862653"),
    GOST_256_A("GOST 256 A", "gost3410-2012-256-paramset-a", 64, 64, 10, 5, "802440"),
    GOST_256_B("GOST 256 B", "gost3410-2012-256-paramset-b", 64, 64, 11, 6, "812440"),
    GOST_256_C("GOST 256 C", "gost3410-2012-256-paramset-c", 64, 64, 12, 7, "822440"),
    GOST_512_A("GOST 512 A", "gost3410-2012-512-paramset-a", 128, 128, 13, 8, "83248001"),
    GOST_512_B("GOST 512 B", "gost3410-2012-512-paramset-b", 128, 128, 14, 9, "84248001");

    /** A public key as Iroha writes it in text: its multihash. */
    fun text(publicKey: ByteArray): String {
        require(publicKey.size == publicKeyBytes)
        return textPrefix + publicKey.toHexString(HexFormat.UpperCase)
    }

    val isPostQuantum: Boolean get() = this == ML_DSA_65 || this == ML_DSA_87 || this == AIGIS

    /** Taira has always taken the two classic keys. Any other needs a fresh read of its policy. */
    val needsAdmission: Boolean get() = this != ED25519 && this != SECP256K1

    /** Local restoration stays deterministic even when an existing key is no longer admitted. */
    fun canSelect(networkId: WalletNetworkId, policy: TairaSigningPolicy? = null): Boolean = when (networkId) {
        WalletNetworkId.SORA2 -> false
        WalletNetworkId.MINAMOTO -> true
        WalletNetworkId.TAIRA -> !needsAdmission || policy?.allows(this) == true
    }

    /** Keep all installed Ed25519 paths byte-for-byte. Other algorithms use separate hardened children. */
    fun path(profile: NexusDerivationProfile): String =
        if (this == ED25519) profile.derivationPath else "${profile.derivationPath}/$wireTag'"

    internal val parameters: MLDSAParameters
        get() = when (this) {
            ML_DSA_65 -> MLDSAParameters.ml_dsa_65
            ML_DSA_87 -> MLDSAParameters.ml_dsa_87
            else -> error("NEXUS_NOT_ML_DSA")
        }

    /** Iroha KeyPair::from_seed HKDF-SHA512, followed by FIPS 204 KeyGen_internal. */
    internal fun <T> withMlDsaKey(childSeed: ByteArray, use: (MLDSAPrivateKeyParameters) -> T): T {
        require(childSeed.size == 32 && childSeed.any { it != 0.toByte() })
        val info = when (this) {
            ML_DSA_65 -> "iroha:ml-dsa:fips204:keypair"
            ML_DSA_87 -> "iroha:ml-dsa-87:fips204:keypair"
            else -> error("NEXUS_NOT_ML_DSA")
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
        fun forPath(profile: NexusDerivationProfile, path: String): NexusKeyAlgorithm? =
            entries.singleOrNull { it.path(profile) == path }
    }
}
