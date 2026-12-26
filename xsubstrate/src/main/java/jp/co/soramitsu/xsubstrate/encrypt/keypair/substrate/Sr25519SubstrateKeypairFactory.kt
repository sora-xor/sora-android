package jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate

import jp.co.soramitsu.xcrypto.encryption.Keypair
import jp.co.soramitsu.xcrypto.encryption.sr25519.Sr25519JNI
import jp.co.soramitsu.xsubstrate.encrypt.junction.Junction
import jp.co.soramitsu.xsubstrate.encrypt.junction.JunctionType
import jp.co.soramitsu.xsubstrate.encrypt.keypair.KeypairFactory

class Sr25519Keypair(
    override val privateKey: ByteArray,
    override val publicKey: ByteArray,
    val nonce: ByteArray,
) : Keypair

/** Overwrites the private parts of [keypair]: nothing can be signed with it afterwards. */
fun wipeKeypair(keypair: Sr25519Keypair) {
    keypair.privateKey.fill(0)
    keypair.nonce.fill(0)
}

internal object Sr25519SubstrateKeypairFactory : KeypairFactory<Sr25519Keypair> {
    override fun deriveFromSeed(seed: ByteArray): Sr25519Keypair =
        takeKeypair(Sr25519JNI.keypairFromSeed(seed))

    override fun deriveChild(
        parent: Sr25519Keypair,
        junction: Junction,
    ): Sr25519Keypair = withKeypairBytes(parent) { keypair ->
        when (junction.type) {
            JunctionType.SOFT -> Sr25519JNI.deriveKeypairSoft(keypair, junction.chaincode)
            JunctionType.HARD -> Sr25519JNI.deriveKeypairHard(keypair, junction.chaincode)
        }
    }

    override fun discard(keypair: Sr25519Keypair) = wipeKeypair(keypair)

    /** Gives [derive] the library's form of [keypair], a copy that is overwritten afterwards. */
    internal fun withKeypairBytes(keypair: Sr25519Keypair, derive: (ByteArray) -> ByteArray): Sr25519Keypair {
        val (key, nonce, public) = listOf(keypair.privateKey, keypair.nonce, keypair.publicKey)
        val bytes = ByteArray(key.size + nonce.size + public.size)
        return try {
            key.copyInto(bytes)
            nonce.copyInto(bytes, key.size)
            public.copyInto(bytes, key.size + nonce.size)
            takeKeypair(derive(bytes))
        } finally {
            bytes.fill(0)
        }
    }

    /** Splits what the library returned and overwrites it: the parts are the only copy left. */
    internal fun takeKeypair(bytes: ByteArray): Sr25519Keypair = try {
        Sr25519Keypair(
            privateKey = bytes.copyOfRange(0, PART_SIZE),
            publicKey = bytes.copyOfRange(PART_SIZE + PART_SIZE, bytes.size),
            nonce = bytes.copyOfRange(PART_SIZE, PART_SIZE + PART_SIZE),
        )
    } finally {
        bytes.fill(0)
    }

    private const val PART_SIZE = 32
}
