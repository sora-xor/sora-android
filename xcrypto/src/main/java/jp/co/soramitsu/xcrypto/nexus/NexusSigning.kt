package jp.co.soramitsu.xcrypto.nexus

/**
 * The signing algorithms of Iroha that the wallet has no Java code for: BLS, GOST, SM2 and Aigis.
 * The library is built from src/main/rust. An algorithm is named by its tag in Iroha.
 */
object NexusSigning {
    init {
        System.loadLibrary("nexus_signing")
    }

    /** The public key that Iroha makes from this 32-byte seed. Null when either is not usable. */
    @JvmStatic
    external fun publicKey(algorithm: Int, seed: ByteArray): ByteArray?

    /** A signature over [message] with the key of this seed. */
    @JvmStatic
    external fun sign(algorithm: Int, seed: ByteArray, message: ByteArray): ByteArray?

    /** Whether Iroha takes these bytes as a public key of the algorithm. */
    @JvmStatic
    external fun checkKey(algorithm: Int, publicKey: ByteArray): Boolean

    @JvmStatic
    external fun verify(algorithm: Int, publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean
}
