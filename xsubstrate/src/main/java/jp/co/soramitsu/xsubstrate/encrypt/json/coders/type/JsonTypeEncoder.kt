package jp.co.soramitsu.xsubstrate.encrypt.json.coders.type

interface JsonTypeEncoder {
    val encryptionKeyGenerator: EncryptionKeyGenerator

    val encryptor: Encryptor

    class KeyGenerationResult(
        val encryptingPrefix: ByteArray,
        val encryptionKey: ByteArray,
    )

    interface EncryptionKeyGenerator {
        /** Return a fresh encryption key. The encoder clears it after the synchronous call. */
        fun generate(password: ByteArray): KeyGenerationResult
    }

    interface Encryptor {
        fun encrypt(
            keyGenerationResult: KeyGenerationResult,
            data: ByteArray,
        ): ByteArray
    }
}

fun JsonTypeEncoder.encode(
    data: ByteArray,
    password: ByteArray,
): ByteArray {
    val key = encryptionKeyGenerator.generate(password)
    return try {
        encryptor.encrypt(key, data)
    } finally {
        key.encryptionKey.fill(0)
    }
}

interface JsonTypeDecoder {
    val encryptionKeyGenerator: EncryptionKeyGenerator

    val decryptor: Decryptor

    class KeyGenerationResult(
        val encryptedData: ByteArray,
        val secret: ByteArray,
    )

    interface EncryptionKeyGenerator {
        /** Return a fresh secret. The decoder clears it after the synchronous call. */
        fun generate(
            encrypted: ByteArray,
            password: ByteArray,
        ): KeyGenerationResult
    }

    interface Decryptor {
        /**
         * @return null if secret is not correct. Decrypted data otherwise
         */
        fun decrypt(keyGenerationResult: KeyGenerationResult): ByteArray?
    }
}

fun JsonTypeDecoder.decode(
    encrypted: ByteArray,
    password: ByteArray,
): ByteArray? {
    val key = encryptionKeyGenerator.generate(encrypted, password)
    return try {
        decryptor.decrypt(key)
    } finally {
        key.secret.fill(0)
    }
}

interface JsonEncryptionKeyGenerator :
    JsonTypeDecoder.EncryptionKeyGenerator,
    JsonTypeEncoder.EncryptionKeyGenerator

interface JsonCryptor :
    JsonTypeEncoder.Encryptor,
    JsonTypeDecoder.Decryptor
