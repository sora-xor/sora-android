package jp.co.soramitsu.common.nexus

import jp.co.soramitsu.common.ethereum.Secp256k1
import jp.co.soramitsu.xcrypto.nexus.NexusSigning

/**
 * I105 codec for the account addresses of the Iroha networks. It accepts only canonical literals and can therefore
 * be used as the send-screen network boundary.
 *
 * The text form is the same on every network, but the bytes in it are not. Since 2026-12-11 Taira addresses hold a
 * [NexusAccountId], which commits to the key. Minamoto and the other networks still take the older form, which holds
 * the single key itself, and refuse the new one.
 */
object IrohaAddressCodec {
    private const val MAX_DISCRIMINANT = 0x3fff
    private const val CHECKSUM_LENGTH = 6
    private const val BASE = 105
    private const val DIGITS_PER_GROUP = 4
    private const val GROUP_BASE = BASE * BASE * BASE * BASE
    /** Maximum I105 literal length in UTF-16 code units, including its network prefix. */
    const val MAX_ADDRESS_CHARACTERS = 3110
    private const val BECH32M_CONST = 0x2bc830a3
    private const val HRP = "snx"
    private const val BASE58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    private val poem = listOf(
        '\uff72', '\uff9b', '\uff8a', '\uff86', '\uff8e', '\uff8d', '\uff84', '\uff81',
        '\uff98', '\uff87', '\uff99', '\uff66', '\uff9c', '\uff76', '\uff96', '\uff80',
        '\uff9a', '\uff7f', '\uff82', '\uff88', '\uff85', '\uff97', '\uff91', '\uff73',
        '\u30f0', '\uff89', '\uff75', '\uff78', '\uff94', '\uff8f', '\uff79', '\uff8c',
        '\uff7a', '\uff74', '\uff83', '\uff71', '\uff7b', '\uff77', '\uff95', '\uff92',
        '\uff90', '\uff7c', '\u30f1', '\uff8b', '\uff93', '\uff7e', '\uff7d',
    )

    /** Every character an address can hold after its network prefix; the address screens draw all of them. */
    internal val alphabet: List<Char> = java.util.Collections.unmodifiableList(BASE58.toList() + poem)
    private val digitPages = arrayOfNulls<ByteArray>(256).apply {
        alphabet.forEachIndexed { digit, character ->
            val page = character.code ushr 8
            val entries = this[page] ?: ByteArray(256) { -1 }.also { this[page] = it }
            entries[character.code and 0xff] = digit.toByte()
        }
    }
    private val generators = intArrayOf(
        0x3b6a57b2,
        0x26508e6d,
        0x1ea119fa,
        0x3d4233dd,
        0x2a1462b3,
    )

    private val checksumFeedback = IntArray(32) { bits ->
        var value = 0
        for (index in generators.indices) {
            if ((bits and (1 shl index)) != 0) value = value xor generators[index]
        }
        value
    }
    private val hrpChecksum = run {
        var value = 1
        for (character in HRP) value = checksumStep(value, character.code ushr 5)
        value = checksumStep(value, 0)
        for (character in HRP) value = checksumStep(value, character.code and 31)
        value
    }

    data class Parsed(
        val chainDiscriminant: Int,
        val canonicalHex: String,
        /** Null where the address commits to its key and does not contain it. */
        val publicKeyHex: String?,
        val address: String,
        /**
         * Null for an account no wallet key can own: multisig, one of the network's own, or another curve. History
         * names such accounts, but a transfer never goes to one.
         */
        val algorithm: NexusKeyAlgorithm? = NexusKeyAlgorithm.ED25519,
        /** The account ID where addresses are commitments. */
        val accountId: NexusAccountId? = null,
    ) {
        /** The algorithm of an account that takes part in a transfer. One without a wallet key never does. */
        fun requireAlgorithm(): NexusKeyAlgorithm = checkNotNull(algorithm) { TairaSigningPolicy.DENIED }

        /** Whether this is the address of [publicKey]: a commitment can be checked, but the key is not in it. */
        fun belongsTo(publicKey: ByteArray): Boolean = runCatching {
            if (accountId != null) accountId == NexusAccountId.of(publicKey, requireAlgorithm())
            else publicKeyHex == publicKey.toHexString()
        }.getOrDefault(false)

        /** [belongsTo] for a key saved as lower-case hexadecimal text. */
        fun belongsTo(publicKeyHex: String): Boolean =
            runCatching { publicKeyHex.hexToByteArray() }.getOrNull()
                ?.let { it.toHexString() == publicKeyHex && belongsTo(it) } ?: false
    }

    enum class ErrorCode {
        INVALID_PUBLIC_KEY,
        INVALID_DISCRIMINANT,
        INVALID_SENTINEL,
        INVALID_CHARACTER,
        INVALID_CHECKSUM,
        INVALID_CANONICAL_PAYLOAD,
        /** A Taira address from before 2026-12-11: see [replacementForRetired]. */
        RETIRED_ADDRESS,
        NETWORK_MISMATCH,
        NON_CANONICAL_ADDRESS,
    }

    class AddressException(
        val code: ErrorCode,
        cause: Throwable? = null,
    ) : IllegalArgumentException(code.name, cause)

    /** Only an Ed25519 key can leave out its algorithm: no other has 32 bytes. */
    fun encode(
        publicKey: ByteArray,
        chainDiscriminant: Int,
        algorithm: NexusKeyAlgorithm = NexusKeyAlgorithm.ED25519,
    ): String {
        if (!algorithm.validPublicKey(publicKey)) {
            throw AddressException(ErrorCode.INVALID_PUBLIC_KEY)
        }
        return literal(checkedDiscriminant(chainDiscriminant), if (holdsAccountId(chainDiscriminant)) {
            try {
                NexusAccountId.of(publicKey, algorithm).bytes
            } catch (error: IllegalArgumentException) {
                throw AddressException(ErrorCode.INVALID_PUBLIC_KEY, error)
            }
        } else {
            algorithm.header() + publicKey
        })
    }

    /** The address of [account] where addresses are account IDs. Taira's contracts have one too, without a key. */
    fun encode(account: NexusAccountId, chainDiscriminant: Int): String {
        val discriminant = checkedDiscriminant(chainDiscriminant)
        if (!holdsAccountId(discriminant)) throw AddressException(ErrorCode.NETWORK_MISMATCH)
        return literal(discriminant, account.bytes)
    }

    /** The network whose addresses commit to their key. */
    private fun holdsAccountId(discriminant: Int) = discriminant == NexusDerivationProfiles.taira.chainDiscriminant

    /**
     * The address Taira takes now for the account that a Taira address from before 2026-12-11 names. Both belong to
     * the same key. Null when [address] is not such an address.
     */
    fun replacementForRetired(address: String): String? = try {
        val (discriminant, payload) = decode(address)
        if (!holdsAccountId(discriminant)) return null
        requireCanonicalPublicKey(payload)
        val algorithm = NexusKeyAlgorithm.entries.single { it.curve == payload[2] }
        encode(payload.copyOfRange(payload.size - algorithm.publicKeyBytes, payload.size), discriminant, algorithm)
    } catch (_: AddressException) {
        null
    }

    /** [address] as its network takes it now. Anything but a retired Taira address is unchanged. */
    fun current(address: String): String = replacementForRetired(address) ?: address

    private fun literal(discriminant: Int, payload: ByteArray): String {
        val checksum = checksum(payload)
        return buildString {
            append(sentinel(discriminant))
            appendPayloadDigits(payload)
            for (shift in (CHECKSUM_LENGTH - 1) * 5 downTo 0 step 5) {
                append(alphabet[(checksum ushr shift) and 31])
            }
        }
    }

    fun parse(address: String, expectedDiscriminant: Int? = null): Parsed {
        val (discriminant, payload) = validatedPayload(address, expectedDiscriminant)
        val canonicalHex = "0x" + payload.toHexString()
        if (holdsAccountId(discriminant)) {
            val id = NexusAccountId.parse(payload)
            return Parsed(discriminant, canonicalHex, publicKeyHex = null, address, id.algorithm, id)
        }
        val algorithm = NexusKeyAlgorithm.entries.single { it.curve == payload[2] }

        return Parsed(
            chainDiscriminant = discriminant,
            canonicalHex = canonicalHex,
            publicKeyHex = canonicalHex.takeLast(algorithm.publicKeyBytes * 2),
            algorithm = algorithm,
            address = address,
        )
    }

    /** Parse the controller even after policy changes, so its owner can recover it and see its history. */
    fun parseAccount(address: String, network: NexusNetwork): Parsed = parse(address, network.chainDiscriminant)

    /** Validates the same canonical literal as [parse] when no hexadecimal key is needed. */
    fun requireCanonicalAddress(address: String, expectedDiscriminant: Int): String {
        validatedPayload(address, expectedDiscriminant)
        return address
    }

    private fun checkedDiscriminant(value: Int): Int {
        if (value !in 0..MAX_DISCRIMINANT) throw AddressException(ErrorCode.INVALID_DISCRIMINANT)
        return value
    }

    private fun sentinel(discriminant: Int): String = when (discriminant) {
        NexusDerivationProfiles.minamoto.chainDiscriminant -> "sora"
        NexusDerivationProfiles.taira.chainDiscriminant -> "test"
        0 -> "dev"
        else -> "n$discriminant"
    }

    private fun readDiscriminant(address: String): Int {
        return when {
            address.startsWith("sora") -> NexusDerivationProfiles.minamoto.chainDiscriminant
            address.startsWith("test") -> NexusDerivationProfiles.taira.chainDiscriminant
            address.startsWith("dev") -> 0
            address.startsWith("n") -> address.drop(1)
                .take(5)
                .takeWhile(Char::isDigit)
                .toIntOrNull()
                ?.takeIf { it <= MAX_DISCRIMINANT }
                ?: throw AddressException(ErrorCode.INVALID_SENTINEL)
            else -> throw AddressException(ErrorCode.INVALID_SENTINEL)
        }
    }

    private fun validatedPayload(address: String, expectedDiscriminant: Int?): Pair<Int, ByteArray> {
        val (discriminant, payload) = decode(address, expectedDiscriminant)
        if (holdsAccountId(discriminant)) {
            try {
                NexusAccountId.parse(payload)
            } catch (error: NexusAccountId.FormatException) {
                throw AddressException(
                    if (error.failure == NexusAccountId.Failure.RETIRED_LAYOUT) ErrorCode.RETIRED_ADDRESS
                    else ErrorCode.INVALID_CANONICAL_PAYLOAD,
                    error,
                )
            }
        } else {
            requireCanonicalPublicKey(payload)
        }
        // Neither header begins with a zero byte. A leading zero digit would have produced a
        // leading zero byte. All remaining base-105 digits, the sentinel and checksum are unique.
        return discriminant to payload
    }

    /** The network and the bytes of an address whose text and checksum are right; the bytes are not judged. */
    private fun decode(address: String, expectedDiscriminant: Int? = null): Pair<Int, ByteArray> {
        if (
            address.isEmpty() ||
            address.length > MAX_ADDRESS_CHARACTERS ||
            address.first().isWhitespace() || address.last().isWhitespace()
        ) {
            throw AddressException(ErrorCode.NON_CANONICAL_ADDRESS)
        }
        val discriminant = readDiscriminant(address)
        val prefix = sentinel(discriminant)
        if (!address.startsWith(prefix)) throw AddressException(ErrorCode.NON_CANONICAL_ADDRESS)
        val digits = ByteArray(address.length - prefix.length)
        for (index in digits.indices) {
            val code = address[prefix.length + index].code
            val digit = digitPages[code ushr 8]?.get(code and 0xff) ?: -1
            if (digit < 0) throw AddressException(ErrorCode.INVALID_CHARACTER)
            digits[index] = digit
        }
        val count = digits.size - CHECKSUM_LENGTH
        if (count <= 0) throw AddressException(ErrorCode.INVALID_CANONICAL_PAYLOAD)
        val payload = decodeBase(digits, count)
        val expected = checksum(payload)
        for (index in 0 until CHECKSUM_LENGTH) {
            val shift = (CHECKSUM_LENGTH - 1 - index) * 5
            if (digits[count + index].toInt() != ((expected ushr shift) and 31)) {
                throw AddressException(ErrorCode.INVALID_CHECKSUM)
            }
        }
        if (expectedDiscriminant != null && discriminant != checkedDiscriminant(expectedDiscriminant)) {
            throw AddressException(ErrorCode.NETWORK_MISMATCH)
        }
        return discriminant to payload
    }

    /** Converts the nonzero canonical payload to base 105, using its private buffer for division. */
    private fun StringBuilder.appendPayloadDigits(payload: ByteArray) {
        val digits = CharArray(payload.size * 2) // 105² > 256
        var first = 0
        var cursor = digits.size
        while (first < payload.size) {
            var remainder = 0L
            for (index in first until payload.size) {
                val value = (remainder shl 8) or (payload[index].toLong() and 0xff)
                payload[index] = (value / GROUP_BASE).toByte()
                remainder = value % GROUP_BASE
            }
            while (first < payload.size && payload[first] == 0.toByte()) first++
            var chunk = remainder.toInt()
            var written = 0
            do {
                digits[--cursor] = alphabet[chunk % BASE]
                chunk /= BASE
                written++
            } while (written < DIGITS_PER_GROUP && (first < payload.size || chunk != 0))
        }
        append(digits, cursor, digits.size - cursor)
    }

    private fun decodeBase(digits: ByteArray, count: Int): ByteArray {
        // A base-105 digit fits in one byte, including each explicit leading zero.
        val bytes = ByteArray(count)
        var leadingZeros = 0
        while (leadingZeros < count && digits[leadingZeros] == 0.toByte()) leadingZeros++
        var cursor = leadingZeros
        var first = bytes.size
        while (cursor < count) {
            val end = minOf(cursor + DIGITS_PER_GROUP, count)
            var multiplier = 1
            var chunk = 0
            while (cursor < end) {
                chunk = chunk * BASE + digits[cursor++]
                multiplier *= BASE
            }
            var carry = chunk.toLong()
            for (index in bytes.lastIndex downTo first) {
                // The product plus carry is below 256 * 105⁴.
                carry += (bytes[index].toLong() and 0xff) * multiplier
                bytes[index] = carry.toByte()
                carry = carry ushr 8
            }
            while (carry != 0L) {
                bytes[--first] = carry.toByte()
                carry = carry ushr 8
            }
        }
        return bytes.copyOfRange(first - leadingZeros, bytes.size)
    }

    private fun checksumStep(state: Int, value: Int): Int =
        ((state and 0x1ffffff) shl 5) xor checksumFeedback[state ushr 25] xor value

    private fun checksum(payload: ByteArray): Int {
        var state = hrpChecksum
        var accumulator = 0
        var bits = 0
        for (byte in payload) {
            accumulator = ((accumulator shl 8) or (byte.toInt() and 0xff)) and 0xfff
            bits += 8
            while (bits >= 5) {
                bits -= 5
                state = checksumStep(state, (accumulator ushr bits) and 31)
            }
        }
        if (bits > 0) state = checksumStep(state, (accumulator shl (5 - bits)) and 31)
        repeat(CHECKSUM_LENGTH) { state = checksumStep(state, 0) }
        return state xor BECH32M_CONST
    }

    // The extended single-key controller uses a big-endian u16 length.
    private fun NexusKeyAlgorithm.header(): ByteArray = if (publicKeyBytes <= 255) {
        byteArrayOf(2, 0, curve, publicKeyBytes.toByte())
    } else {
        byteArrayOf(2, 2, curve, (publicKeyBytes ushr 8).toByte(), publicKeyBytes.toByte())
    }

    internal fun NexusKeyAlgorithm.validPublicKey(publicKey: ByteArray): Boolean {
        if (publicKey.size != publicKeyBytes) return false
        return when (this) {
            NexusKeyAlgorithm.ED25519 -> true // Preserve the existing fixed-width I105 codec.
            NexusKeyAlgorithm.SECP256K1 -> try {
                publicKey[0].toInt() in 2..3 && Secp256k1.decodePoint(publicKey).getEncoded(true).contentEquals(publicKey)
            } catch (_: IllegalArgumentException) {
                false
            }
            NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87 -> publicKey.any { it != 0.toByte() }
            else -> NexusSigning.checkKey(wireTag.toInt(), publicKey)
        }
    }

    private fun requireCanonicalPublicKey(payload: ByteArray) {
        val algorithm = NexusKeyAlgorithm.entries.singleOrNull { it.curve == payload.getOrNull(2) }
            ?: throw AddressException(ErrorCode.INVALID_CANONICAL_PAYLOAD)
        val header = algorithm.header()
        if (payload.size != header.size + algorithm.publicKeyBytes ||
            !header.indices.all { payload[it] == header[it] } ||
            (algorithm != NexusKeyAlgorithm.ED25519 && !algorithm.validPublicKey(payload.copyOfRange(header.size, payload.size)))
        ) {
            throw AddressException(ErrorCode.INVALID_CANONICAL_PAYLOAD)
        }
    }
}
