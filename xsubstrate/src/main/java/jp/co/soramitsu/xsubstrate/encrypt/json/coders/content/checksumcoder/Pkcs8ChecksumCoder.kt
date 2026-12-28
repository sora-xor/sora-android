package jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.checksumcoder

import java.lang.Exception
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.JsonChecksumCoder
import jp.co.soramitsu.xsubstrate.encrypt.json.coders.content.JsonContentDecoder
import jp.co.soramitsu.xsubstrate.extensions.split

private val PKCS8_HEADER =
    intArrayOf(48, 83, 2, 1, 1, 48, 5, 6, 3, 43, 101, 112, 4, 34, 4, 32)
        .map(Int::toByte)
        .toByteArray()

private val PKCS8_DIVIDER =
    intArrayOf(161, 35, 3, 33, 0)
        .map(Int::toByte)
        .toByteArray()

object IncorrectPkcs8Checksum : Exception("Incorrect Pkcs8 checksum")

object Pkcs8ChecksumCoder : JsonChecksumCoder {
    override fun encode(values: List<ByteArray>): ByteArray {
        // One array of the final size: growing the frame would leave copies of the secret behind.
        val parts = values.flatMapIndexed { index, element ->
            if (index > 0) listOf(PKCS8_DIVIDER, element) else listOf(element)
        }
        val frame = PKCS8_HEADER.copyOf(PKCS8_HEADER.size + parts.sumOf { it.size })
        parts.fold(PKCS8_HEADER.size) { offset, part ->
            part.copyInto(frame, offset)
            offset + part.size
        }
        return frame
    }

    override fun decode(data: ByteArray): List<ByteArray> {
        val headerAndRest = data.split(PKCS8_HEADER)

        if (headerAndRest.size != 2) throw IncorrectPkcs8Checksum

        val rest = headerAndRest[1]

        val encodedSecrets = try {
            rest.split(PKCS8_DIVIDER)
        } finally {
            rest.fill(0)
        }

        if (encodedSecrets.size != 2) throw IncorrectPkcs8Checksum

        return encodedSecrets
    }
}

/** The sr25519 secret and public key are binary data and may contain the delimiter bytes. */
internal object Sr25519Pkcs8Decoder : JsonContentDecoder.ChecksumDecoder {
    private const val SECRET_BYTES = 64
    private const val PUBLIC_BYTES = 32

    override fun decode(data: ByteArray): List<ByteArray> {
        val secretStart = PKCS8_HEADER.size
        val dividerStart = secretStart + SECRET_BYTES
        val publicStart = dividerStart + PKCS8_DIVIDER.size
        if (
            data.size != publicStart + PUBLIC_BYTES ||
            PKCS8_HEADER.indices.any { data[it] != PKCS8_HEADER[it] } ||
            PKCS8_DIVIDER.indices.any { data[dividerStart + it] != PKCS8_DIVIDER[it] }
        ) {
            throw IncorrectPkcs8Checksum
        }
        return listOf(data.copyOfRange(secretStart, dividerStart), data.copyOfRange(publicStart, data.size))
    }
}
