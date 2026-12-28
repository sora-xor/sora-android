package jp.co.soramitsu.xsubstrate.encrypt.json.coders.content

import jp.co.soramitsu.xcrypto.encryption.Keypair
import jp.co.soramitsu.xsubstrate.encrypt.MultiChainEncryption

interface JsonContentEncoder {
    val secretEncoder: SecretEncoder

    val checksumEncoder: ChecksumEncoder

    interface ChecksumEncoder {
        fun encode(values: List<ByteArray>): ByteArray
    }

    interface SecretEncoder {
        fun encode(
            keypair: Keypair,
            seed: ByteArray?,
        ): List<ByteArray>
    }
}

fun JsonContentEncoder.encode(
    keypair: Keypair,
    seed: ByteArray?,
): ByteArray {
    val values = secretEncoder.encode(keypair, seed)
    return try {
        checksumEncoder.encode(values)
    } finally {
        // Some encoders hand back the caller's own arrays: only the copies are wiped.
        values.wipeExcept(seed, keypair.privateKey, keypair.publicKey)
    }
}

private fun List<ByteArray>.wipeExcept(vararg kept: ByteArray?) =
    filter { value -> kept.none { it === value } }.forEach { it.fill(0) }

interface JsonContentDecoder {
    val checksumDecoder: ChecksumDecoder

    val secretDecoder: SecretDecoder

    interface ChecksumDecoder {
        fun decode(data: ByteArray): List<ByteArray>
    }

    interface SecretDecoder {
        class DecodedSecret(
            val seed: ByteArray?,
            val multiChainEncryption: MultiChainEncryption,
            val keypair: Keypair,
        )

        /**
         * @return null if secret is not correct. Decrypted data otherwise
         */
        fun decode(data: List<ByteArray>): DecodedSecret
    }
}

fun JsonContentDecoder.decode(data: ByteArray): JsonContentDecoder.SecretDecoder.DecodedSecret {
    val values = checksumDecoder.decode(data)
    var decoded: JsonContentDecoder.SecretDecoder.DecodedSecret? = null
    return try {
        secretDecoder.decode(values).also { decoded = it }
    } finally {
        // Some decoders return the slices themselves as the key: those stay with the caller.
        values.wipeExcept(decoded?.seed, decoded?.keypair?.privateKey, decoded?.keypair?.publicKey)
    }
}

interface JsonChecksumCoder :
    JsonContentEncoder.ChecksumEncoder,
    JsonContentDecoder.ChecksumDecoder

interface JsonSecretCoder :
    JsonContentEncoder.SecretEncoder,
    JsonContentDecoder.SecretDecoder
