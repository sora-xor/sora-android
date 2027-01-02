package jp.co.soramitsu.common.irohaconnect

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import jp.co.soramitsu.common.util.Crc64Xz

enum class IrohaConnectDirection(val tag: Long) {
    APP_TO_WALLET(0),
    WALLET_TO_APP(1);

    companion object {
        fun fromTag(tag: Long): IrohaConnectDirection = when (tag) {
            0L -> APP_TO_WALLET
            1L -> WALLET_TO_APP
            else -> throw IrohaConnectWireException("Unsupported IrohaConnect direction")
        }
    }
}

data class IrohaConnectAppMetadata(
    val name: String,
    val url: String?,
    val iconHash: String?,
)

data class IrohaConnectPermissions(
    val methods: List<String>,
    val events: List<String>,
    val resources: List<String>?,
)

sealed interface IrohaConnectConstraint {
    data class NetworkId(val bytes: ByteArray) : IrohaConnectConstraint
}

sealed interface IrohaConnectControl {
    data class Open(
        val appPublicKey: ByteArray,
        val appMetadata: IrohaConnectAppMetadata?,
        val constraint: IrohaConnectConstraint.NetworkId,
        val permissions: IrohaConnectPermissions?,
    ) : IrohaConnectControl

    data class Approve(
        val walletCiphertext: ByteArray,
        val accountPublicKey: ByteArray,
        val accountId: String,
        val permissions: IrohaConnectPermissions?,
        val proof: ByteArray?,
        val signature: IrohaConnectSignature,
    ) : IrohaConnectControl

    data class Reject(val code: Int, val codeId: String, val reason: String) : IrohaConnectControl
    data class Close(val who: String, val code: Int, val reason: String, val retryable: Boolean) : IrohaConnectControl
    data class Ping(val nonce: Long) : IrohaConnectControl
    data class Pong(val nonce: Long) : IrohaConnectControl
    data class ServerEvent(val raw: ByteArray) : IrohaConnectControl
}

sealed interface IrohaConnectFrame {
    val sid: ByteArray
    val direction: IrohaConnectDirection
    val sequence: Long

    data class Control(
        override val sid: ByteArray,
        override val direction: IrohaConnectDirection,
        override val sequence: Long,
        val control: IrohaConnectControl,
    ) : IrohaConnectFrame

    data class Ciphertext(
        override val sid: ByteArray,
        override val direction: IrohaConnectDirection,
        override val sequence: Long,
        val ciphertextDirection: IrohaConnectDirection,
        val aead: ByteArray,
    ) : IrohaConnectFrame
}

class IrohaConnectWireException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

object IrohaConnectWire {
    const val MAX_FRAME_BYTES = 1_048_576
    const val MAX_SIGNING_BYTES = 524_288
    private const val MAX_TEXT_BYTES = 16_384
    // Session ID, three u32 tags and nine u64 sizes/sequence in the ciphertext frame layout.
    private const val CIPHERTEXT_FRAME_OVERHEAD = 32 * 9 + 3 * Int.SIZE_BYTES + 9 * Long.SIZE_BYTES

    fun decodeFrame(bytes: ByteArray): IrohaConnectFrame {
        requireBounded(bytes, "IrohaConnect frame")
        val frame = Reader(bytes)
        val sid = decodeFixed32(frame.fieldReader("frame.sid"), "frame.sid")
        val direction = decodeDirection(frame.fieldReader("frame.direction"))
        val sequence = frame.fieldNumber("frame.sequence", 8).also {
            require(it > 0) { "IrohaConnect frame sequence must be positive" }
        }
        val kindReader = frame.fieldReader("frame.kind")
        frame.done("frame")
        val kind = kindReader.u32("frame.kind.tag")
        val body = kindReader.slice(kindReader.u64Length("frame.kind.length"), "frame.kind.body")
        kindReader.done("frame.kind")
        return when (kind) {
            0L -> IrohaConnectFrame.Control(sid, direction, sequence, decodeControl(body))
            1L -> {
                val ciphertextDirection = decodeDirection(body.fieldReader("ciphertext.direction"))
                val aead = body.fieldReader("ciphertext.aead").byteVector("ciphertext.aead", MAX_FRAME_BYTES)
                body.done("ciphertext")
                IrohaConnectFrame.Ciphertext(sid, direction, sequence, ciphertextDirection, aead)
            }
            else -> throw IrohaConnectWireException("Unsupported IrohaConnect frame kind")
        }
    }

    fun encodeOpen(
        sid: ByteArray,
        appPublicKey: ByteArray,
        networkIdBytes: ByteArray,
        appMetadata: IrohaConnectAppMetadata?,
        permissions: IrohaConnectPermissions?,
    ): ByteArray {
        require(sid.size == 32 && appPublicKey.size == 1184 && networkIdBytes.size == 32)
        val body = struct(
            appPublicKey,
            option(appMetadata) { metadata ->
                struct(
                    string(metadata.name),
                    option(metadata.url, ::string),
                    option(metadata.iconHash, ::string),
                )
            },
            encodeConstraint(networkIdBytes),
            option(permissions, ::encodePermissions),
        )
        return encodeControlFrame(
            sid,
            IrohaConnectDirection.APP_TO_WALLET,
            1,
            0,
            body,
        )
    }

    fun encodeApproval(
        sid: ByteArray,
        sequence: Long,
        walletCiphertext: ByteArray,
        accountPublicKey: ByteArray,
        accountId: String,
        permissions: IrohaConnectPermissions?,
        proof: ByteArray?,
        signature: ByteArray,
    ): ByteArray {
        require(sid.size == 32 && walletCiphertext.size == 1088 && accountPublicKey.size == 32 && signature.size == 64)
        val signaturePayload = struct(u32(0), elementVector(signature))
        val body = struct(
            walletCiphertext,
            string(accountId),
            elementVector(byteArrayOf(0) + accountPublicKey),
            option(permissions, ::encodePermissions),
            option(proof) { it },
            signaturePayload,
        )
        return encodeControlFrame(
            sid,
            IrohaConnectDirection.WALLET_TO_APP,
            sequence,
            1,
            body,
        )
    }

    fun encodeReject(
        sid: ByteArray,
        sequence: Long,
        code: Int,
        codeId: String,
        reason: String,
    ): ByteArray = encodeControlFrame(
        sid,
        IrohaConnectDirection.WALLET_TO_APP,
        sequence,
        2,
        struct(u16(code), string(codeId), string(reason)),
    )

    fun encodeClose(
        sid: ByteArray,
        sequence: Long,
        code: Int,
        reason: String,
        retryable: Boolean = false,
    ): ByteArray = encodeControlFrame(
        sid,
        IrohaConnectDirection.WALLET_TO_APP,
        sequence,
        3,
        struct(u32(1), u16(code), string(reason), byteArrayOf(if (retryable) 1 else 0)),
    )

    fun encodePong(sid: ByteArray, sequence: Long, nonce: Long): ByteArray = encodeControlFrame(
        sid,
        IrohaConnectDirection.WALLET_TO_APP,
        sequence,
        5,
        struct(u64(nonce)),
    )

    fun encodeCiphertext(
        sid: ByteArray,
        sequence: Long,
        aead: ByteArray,
        direction: IrohaConnectDirection = IrohaConnectDirection.WALLET_TO_APP,
    ): ByteArray {
        require(sid.size == 32 && sequence > 0 && aead.size <= MAX_FRAME_BYTES - CIPHERTEXT_FRAME_OVERHEAD)
        val output = ByteBuffer.allocate(CIPHERTEXT_FRAME_OVERHEAD + aead.size).order(ByteOrder.LITTLE_ENDIAN)
        output.putField { put(elements(sid)) }
        output.putField { putInt(direction.tag.toInt()) }
        output.putField { putLong(sequence) }
        output.putField {
            putInt(1) // Ciphertext
            putField {
                putField { putInt(direction.tag.toInt()) }
                putField { putLong(aead.size.toLong()).put(aead) }
            }
        }
        check(!output.hasRemaining())
        return output.array()
    }

    private inline fun ByteBuffer.putField(write: ByteBuffer.() -> Unit) {
        val start = position()
        position(start + Long.SIZE_BYTES)
        write()
        putLong(start, (position() - start - Long.SIZE_BYTES).toLong())
    }

    fun encodePermissions(permissions: IrohaConnectPermissions): ByteArray = struct(
        stringVector(permissions.methods),
        stringVector(permissions.events),
        option(permissions.resources, ::stringVector),
    )

    fun encodeConstraint(networkIdBytes: ByteArray): ByteArray {
        require(networkIdBytes.size == 32)
        return struct(networkIdBytes)
    }

    fun associatedData(
        sid: ByteArray,
        direction: IrohaConnectDirection,
        sequence: Long,
    ): ByteArray =
        "connect:v1".toByteArray() + sid + byteArrayOf(direction.tag.toByte()) + u64(sequence) + byteArrayOf(1)

    internal fun struct(vararg fields: ByteArray): ByteArray {
        val size = fields.sumOf { 8L + it.size }
        require(size <= Int.MAX_VALUE)
        val result = ByteBuffer.allocate(size.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        for (field in fields) result.putLong(field.size.toLong()).put(field)
        return result.array()
    }

    internal fun field(payload: ByteArray): ByteArray = u64(payload.size.toLong()) + payload

    internal fun string(value: String): ByteArray {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_TEXT_BYTES)
        return u64(bytes.size.toLong()) + bytes
    }

    internal fun byteVector(value: ByteArray): ByteArray = u64(value.size.toLong()) + value

    internal fun tagged(tag: Long, body: ByteArray): ByteArray = u32(tag) + u64(body.size.toLong()) + body

    internal fun u16(value: Int): ByteArray = IrohaConnectEncoding.littleEndianU16(value)
    internal fun u32(value: Long): ByteArray = IrohaConnectEncoding.littleEndianU32(value)
    internal fun u64(value: Long): ByteArray = IrohaConnectEncoding.littleEndianU64(value)

    private fun decodeControl(control: Reader): IrohaConnectControl {
        val tag = control.u32("control.tag")
        val body = control.slice(control.u64Length("control.length"), "control.body")
        control.done("control")
        return when (tag) {
            0L -> decodeOpen(body)
            1L -> decodeApprove(body)
            2L -> {
                val code = body.fieldNumber("reject.code", 2).toInt()
                val codeId = decodeString(body.fieldReader("reject.code_id"), "reject.code_id")
                val reason = decodeString(body.fieldReader("reject.reason"), "reject.reason")
                body.done("reject")
                IrohaConnectControl.Reject(code, codeId, reason)
            }
            3L -> {
                val role = when (body.fieldNumber("close.who", 4)) {
                    0L -> "app"
                    1L -> "wallet"
                    else -> throw IrohaConnectWireException("Invalid IrohaConnect close role")
                }
                val code = body.fieldNumber("close.code", 2).toInt()
                val reason = decodeString(body.fieldReader("close.reason"), "close.reason")
                val retryableBytes = body.field("close.retryable")
                if (retryableBytes.size != 1 || retryableBytes[0].toInt() !in 0..1) {
                    throw IrohaConnectWireException("Invalid IrohaConnect close retry flag")
                }
                body.done("close")
                IrohaConnectControl.Close(role, code, reason, retryableBytes[0].toInt() == 1)
            }
            4L, 5L -> {
                val nonce = body.fieldNumber("ping.nonce", 8)
                body.done("ping")
                if (tag == 4L) IrohaConnectControl.Ping(nonce) else IrohaConnectControl.Pong(nonce)
            }
            6L -> IrohaConnectControl.ServerEvent(body.bytes(body.remaining, "server_event"))
            else -> throw IrohaConnectWireException("Unsupported IrohaConnect control tag")
        }
    }

    private fun decodeOpen(reader: Reader): IrohaConnectControl.Open {
        val appPublicKey = reader.field("open.app_pk").also { require(it.size == 1184) }
        val metadata = decodeOption(reader.fieldReader("open.app_meta"), "open.app_meta") { meta ->
            val name = decodeString(meta.fieldReader("app_meta.name"), "app_meta.name")
            val url = decodeOption(meta.fieldReader("app_meta.url"), "app_meta.url") { value ->
                decodeString(value, "app_meta.url.value")
            }
            val iconHash =
                decodeOption(meta.fieldReader("app_meta.icon_hash"), "app_meta.icon_hash") { value ->
                    decodeString(value, "app_meta.icon_hash.value")
                }
            meta.done("app_meta")
            IrohaConnectAppMetadata(name, url, iconHash)
        }
        val constraint = decodeConstraint(reader.fieldReader("open.constraints"))
        val permissions =
            decodeOption(reader.fieldReader("open.permissions"), "open.permissions", ::decodePermissions)
        reader.done("open")
        return IrohaConnectControl.Open(appPublicKey, metadata, constraint, permissions)
    }

    private fun decodeApprove(reader: Reader): IrohaConnectControl.Approve {
        val walletCiphertext = reader.field("approve.wallet_ct").also { require(it.size == 1088) }
        val accountId = decodeString(reader.fieldReader("approve.account_id"), "approve.account_id")
        val key = decodeElementVector(reader.fieldReader("approve.account_public_key"), 33)
        require(key[0] == 0.toByte())
        val permissions = decodeOption(
            reader.fieldReader("approve.permissions"),
            "approve.permissions",
            ::decodePermissions,
        )
        val proof = decodeOption(reader.fieldReader("approve.proof"), "approve.proof") { it.bytes(it.remaining, "approve.proof") }
        val signatureReader = reader.fieldReader("approve.sig_wallet")
        val algorithm = signatureReader.field("approve.sig_wallet.algorithm")
        if (!algorithm.contentEquals(IrohaConnectWire.u32(0))) {
            throw IrohaConnectWireException("IrohaConnect approval signature must use Ed25519")
        }
        val signature = decodeElementVector(signatureReader.fieldReader("approve.sig_wallet.signature"), 64)
        signatureReader.done("approve.sig_wallet")
        if (signature.size != 64) {
            throw IrohaConnectWireException("IrohaConnect approval signature length is invalid")
        }
        reader.done("approve")
        return IrohaConnectControl.Approve(
            walletCiphertext,
            key.copyOfRange(1, 33),
            accountId,
            permissions,
            proof,
            IrohaConnectSignature(signature = signature),
        )
    }

    private fun decodeConstraint(reader: Reader): IrohaConnectConstraint.NetworkId {
        val value = reader.field("constraints.network")
        reader.done("constraints")
        if (value.size != 32) throw IrohaConnectWireException("Open constraint must contain a NetworkId")
        return IrohaConnectConstraint.NetworkId(value)
    }

    private fun decodePermissions(reader: Reader): IrohaConnectPermissions {
        val methods = decodeStringVector(reader.fieldReader("permissions.methods"), "permissions.methods")
        val events = decodeStringVector(reader.fieldReader("permissions.events"), "permissions.events")
        val resources =
            decodeOption(reader.fieldReader("permissions.resources"), "permissions.resources") {
                decodeStringVector(it, "permissions.resources.value")
            }
        reader.done("permissions")
        return IrohaConnectPermissions(methods, events, resources)
    }

    private fun decodeStringVector(reader: Reader, label: String): List<String> {
        val count = reader.u64Length("$label.count")
        require(count <= 128) { "$label has too many entries" }
        val result =
            List(count) { index -> decodeString(reader.fieldReader("$label[$index]"), "$label[$index]") }
        reader.done(label)
        return result
    }

    private fun stringVector(values: List<String>): ByteArray {
        require(values.size <= 128)
        return u64(values.size.toLong()) + struct(*values.map(::string).toTypedArray())
    }

    private fun <T> option(value: T?, encoder: (T) -> ByteArray): ByteArray =
        if (value == null) byteArrayOf(0) else byteArrayOf(1) + field(encoder(value))

    private fun <T> decodeOption(reader: Reader, label: String, decoder: (Reader) -> T): T? {
        val tag = reader.bytes(1, "$label.tag")[0].toInt() and 0xff
        val result = when (tag) {
            0 -> null
            1 -> decoder(reader.fieldReader("$label.value"))
            else -> throw IrohaConnectWireException("Invalid $label option tag")
        }
        reader.done(label)
        return result
    }

    private fun decodeDirection(reader: Reader): IrohaConnectDirection {
        val direction = IrohaConnectDirection.fromTag(reader.u32("direction"))
        reader.done("direction")
        return direction
    }

    private fun decodeFixed32(reader: Reader, label: String): ByteArray {
        return ByteArray(32) { reader.fieldNumber(label, 1).toByte() }.also { reader.done(label) }
    }

    private fun elements(value: ByteArray): ByteArray =
        ByteBuffer.allocate(9 * value.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            value.forEach { putLong(1).put(it) }
        }.array()

    internal fun elementVector(value: ByteArray) = u64(value.size.toLong()) + elements(value)

    internal fun decodeElementVector(reader: Reader, size: Int): ByteArray {
        require(reader.u64("vector.length") == size.toLong())
        return ByteArray(size) { reader.fieldNumber("vector.element", 1).toByte() }.also { reader.done("vector") }
    }

    private fun decodeString(reader: Reader, label: String): String = try {
        reader.string(label)
    } catch (error: java.nio.charset.CharacterCodingException) {
        throw IrohaConnectWireException("$label is not UTF-8", error)
    }

    private fun encodeControlFrame(
        sid: ByteArray,
        direction: IrohaConnectDirection,
        sequence: Long,
        controlTag: Long,
        controlBody: ByteArray,
    ): ByteArray {
        require(sid.size == 32 && sequence > 0)
        val control = tagged(controlTag, controlBody)
        val kind = tagged(0, control)
        return struct(elements(sid), u32(direction.tag), u64(sequence), kind)
    }

    private fun requireBounded(bytes: ByteArray, label: String) {
        if (bytes.isEmpty() || bytes.size > MAX_FRAME_BYTES) throw IrohaConnectWireException("$label size is invalid")
    }

    /** Views borrow their input only during decoding. Byte arrays returned to callers are owned copies. */
    internal class Reader private constructor(private val data: ByteArray, private var offset: Int, private val end: Int) {
        constructor(data: ByteArray, start: Int = 0) : this(data, start, data.size) {
            require(start in 0..data.size)
        }

        val remaining: Int get() = end - offset

        private fun take(length: Int, label: String): Int {
            if (length < 0 || length > remaining) throw IrohaConnectWireException("$label is truncated")
            val start = offset
            offset += length
            return start
        }

        fun bytes(length: Int, label: String): ByteArray {
            val start = take(length, label)
            return data.copyOfRange(start, offset)
        }

        fun slice(length: Int, label: String): Reader {
            val start = take(length, label)
            return Reader(data, start, offset)
        }

        private fun unsigned(width: Int, label: String): Long {
            val start = take(width, label)
            var value = 0L
            for (i in offset - 1 downTo start) value = (value shl 8) or (data[i].toLong() and 255)
            if (value < 0) throw IrohaConnectWireException("$label exceeds the supported range")
            return value
        }

        fun u32(label: String): Long = unsigned(4, label)
        fun u64(label: String): Long = unsigned(8, label)

        fun u64Length(label: String): Int {
            val value = u64(label)
            if (value > Int.MAX_VALUE) throw IrohaConnectWireException("$label is too large")
            return value.toInt()
        }

        fun fieldReader(label: String): Reader = slice(u64Length("$label.length"), label)
        fun field(label: String): ByteArray = bytes(u64Length("$label.length"), label)

        fun fieldNumber(label: String, width: Int): Long {
            val field = fieldReader(label)
            val value = field.unsigned(width, label)
            field.done(label)
            return value
        }

        fun byteVector(label: String, maximum: Int): ByteArray {
            val count = u64Length("$label.count")
            if (count > maximum) throw IrohaConnectWireException("$label is too large")
            val start = take(count, label)
            done(label)
            return data.copyOfRange(start, end)
        }

        fun string(label: String): String {
            val count = u64Length("$label.length")
            if (count > MAX_TEXT_BYTES) throw IrohaConnectWireException("$label is too long")
            val start = take(count, label)
            done(label)
            return Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data, start, count)).toString()
        }

        fun done(label: String) {
            if (remaining != 0) throw IrohaConnectWireException("$label has trailing bytes")
        }
    }
}

data class IrohaConnectSignature(
    val algorithmCode: Int = 0,
    val signature: ByteArray,
)

sealed interface IrohaConnectEnvelopePayload {
    data class SignRaw(val domainTag: String, val message: ByteArray) : IrohaConnectEnvelopePayload
    data class SignTransaction(val transaction: ByteArray) : IrohaConnectEnvelopePayload
    data class SignResultOk(val signature: IrohaConnectSignature) : IrohaConnectEnvelopePayload
    data class SignResultError(val code: String, val message: String) : IrohaConnectEnvelopePayload
    data class Display(val title: String, val body: String) : IrohaConnectEnvelopePayload
    data class Close(val reason: String) : IrohaConnectEnvelopePayload
    data class Reject(val code: Int, val codeId: String, val reason: String) : IrohaConnectEnvelopePayload
}

data class IrohaConnectEnvelope(val sequence: Long, val payload: IrohaConnectEnvelopePayload)

object IrohaConnectEnvelopeWire {
    private val magic = "NRT0".toByteArray()
    private val schema = byteArrayOf(
        0x69, 0x47, 0xaf.toByte(), 0xe3.toByte(), 0xe8.toByte(), 0xa8.toByte(), 0x54, 0x46,
        0xd6.toByte(), 0xa3.toByte(), 0xee.toByte(), 0x7b, 0xb1.toByte(), 0xa3.toByte(), 0x7c, 0x0a,
    )

    fun decrypt(
        key: ByteArray,
        sid: ByteArray,
        direction: IrohaConnectDirection,
        sequence: Long,
        aead: ByteArray,
    ): IrohaConnectEnvelope {
        val plaintext = IrohaConnectCrypto.decrypt(
            key,
            sequence,
            IrohaConnectWire.associatedData(sid, direction, sequence),
            aead,
        )
        return try {
            decode(plaintext, sequence)
        } finally {
            plaintext.fill(0)
        }
    }

    fun encryptResult(
        key: ByteArray,
        sid: ByteArray,
        sequence: Long,
        payload: IrohaConnectEnvelopePayload,
    ): ByteArray {
        val envelope = encode(sequence, payload)
        return try {
            IrohaConnectCrypto.encrypt(
                key,
                sequence,
                IrohaConnectWire.associatedData(sid, IrohaConnectDirection.WALLET_TO_APP, sequence),
                envelope,
            )
        } finally {
            envelope.fill(0)
        }
    }

    fun decode(bytes: ByteArray): IrohaConnectEnvelope = decode(bytes, null)

    private fun decode(bytes: ByteArray, expectedSequence: Long?): IrohaConnectEnvelope {
        if (bytes.size > IrohaConnectWire.MAX_FRAME_BYTES) throw IrohaConnectWireException("IrohaConnect envelope is too large")
        if (bytes.size < 40 || !bytes.copyOfRange(0, 4).contentEquals(magic)) {
            throw IrohaConnectWireException("IrohaConnect envelope header is invalid")
        }
        if (bytes[4].toInt() != 0 || bytes[5].toInt() != 0 || !bytes.copyOfRange(6, 22).contentEquals(schema)) {
            throw IrohaConnectWireException("IrohaConnect envelope schema is unsupported")
        }
        if (bytes[22].toInt() != 0 || bytes[39].toInt() != 0) {
            throw IrohaConnectWireException("IrohaConnect envelope layout is unsupported")
        }
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val payloadLength = header.getLong(23)
        val expectedCrc = header.getLong(31)
        if (payloadLength < 0 || payloadLength != (bytes.size - 40).toLong()) {
            throw IrohaConnectWireException("IrohaConnect envelope length is invalid")
        }
        if (Crc64Xz.checksum(bytes, 40) != expectedCrc) {
            throw IrohaConnectWireException("IrohaConnect envelope checksum is invalid")
        }
        val reader = IrohaConnectWire.Reader(bytes, 40)
        val sequence = reader.fieldNumber("envelope.sequence", 8)
        if (expectedSequence != null && sequence != expectedSequence) {
            throw IrohaConnectWireException("IrohaConnect envelope sequence mismatch")
        }
        val payload = reader.fieldReader("envelope.payload")
        reader.done("envelope")
        return IrohaConnectEnvelope(sequence, decodePayload(payload))
    }

    fun encode(sequence: Long, payload: IrohaConnectEnvelopePayload): ByteArray {
        val barePayload = IrohaConnectWire.struct(
            IrohaConnectWire.u64(sequence),
            encodePayload(payload),
        )
        val output = ByteArray(40 + barePayload.size)
        magic.copyInto(output, 0)
        schema.copyInto(output, 6)
        val header = ByteBuffer.wrap(output).order(ByteOrder.LITTLE_ENDIAN)
        header.putLong(23, barePayload.size.toLong())
        header.putLong(31, Crc64Xz.checksum(barePayload))
        barePayload.copyInto(output, 40)
        return output
    }

    private fun decodePayload(reader: IrohaConnectWire.Reader): IrohaConnectEnvelopePayload {
        val tag = reader.u32("envelope.payload.tag")
        val payload = when (tag) {
            0L -> decodeEncryptedControl(reader.fieldReader("envelope.control"))
            1L -> {
                val domain = reader.fieldReader("sign_raw.domain").string("sign_raw.domain")
                val message = reader.fieldReader("sign_raw.message").byteVector("sign_raw.message", IrohaConnectWire.MAX_SIGNING_BYTES)
                IrohaConnectEnvelopePayload.SignRaw(domain, message)
            }
            2L -> IrohaConnectEnvelopePayload.SignTransaction(
                reader.fieldReader("sign_tx.transaction").byteVector("sign_tx.transaction", IrohaConnectWire.MAX_SIGNING_BYTES),
            )
            3L -> IrohaConnectEnvelopePayload.SignResultOk(
                decodeSignature(reader.fieldReader("sign_result.signature")),
            )
            4L -> IrohaConnectEnvelopePayload.SignResultError(
                reader.fieldReader("sign_error.code").string("sign_error.code"),
                reader.fieldReader("sign_error.message").string("sign_error.message"),
            )
            5L -> IrohaConnectEnvelopePayload.Display(
                reader.fieldReader("display.title").string("display.title"),
                reader.fieldReader("display.body").string("display.body"),
            )
            else -> throw IrohaConnectWireException("Unsupported IrohaConnect envelope payload tag")
        }
        reader.done("envelope.payload")
        return payload
    }

    private fun encodePayload(payload: IrohaConnectEnvelopePayload): ByteArray = when (payload) {
        is IrohaConnectEnvelopePayload.SignRaw ->
            IrohaConnectWire.u32(1) +
                IrohaConnectWire.field(IrohaConnectWire.string(payload.domainTag)) +
                IrohaConnectWire.field(IrohaConnectWire.byteVector(payload.message))
        is IrohaConnectEnvelopePayload.SignTransaction ->
            IrohaConnectWire.u32(2) +
                IrohaConnectWire.field(IrohaConnectWire.byteVector(payload.transaction))
        is IrohaConnectEnvelopePayload.SignResultOk ->
            IrohaConnectWire.u32(3) + IrohaConnectWire.field(encodeSignature(payload.signature))
        is IrohaConnectEnvelopePayload.SignResultError ->
            IrohaConnectWire.u32(4) +
                IrohaConnectWire.field(IrohaConnectWire.string(payload.code)) +
                IrohaConnectWire.field(IrohaConnectWire.string(payload.message))
        is IrohaConnectEnvelopePayload.Display ->
            IrohaConnectWire.u32(5) +
                IrohaConnectWire.field(IrohaConnectWire.string(payload.title)) +
                IrohaConnectWire.field(IrohaConnectWire.string(payload.body))
        is IrohaConnectEnvelopePayload.Close ->
            IrohaConnectWire.u32(0) + IrohaConnectWire.field(
                IrohaConnectWire.u32(0) +
                    IrohaConnectWire.field(IrohaConnectWire.u32(1)) +
                    IrohaConnectWire.field(IrohaConnectWire.u16(1000)) +
                    IrohaConnectWire.field(IrohaConnectWire.string(payload.reason)) +
                    IrohaConnectWire.field(byteArrayOf(0)),
            )
        is IrohaConnectEnvelopePayload.Reject ->
            IrohaConnectWire.u32(0) + IrohaConnectWire.field(
                IrohaConnectWire.u32(1) +
                    IrohaConnectWire.field(IrohaConnectWire.u16(payload.code)) +
                    IrohaConnectWire.field(IrohaConnectWire.string(payload.codeId)) +
                    IrohaConnectWire.field(IrohaConnectWire.string(payload.reason)),
            )
    }

    private fun encodeSignature(signature: IrohaConnectSignature): ByteArray {
        require(signature.algorithmCode == 0 && signature.signature.size == 64)
        return IrohaConnectWire.struct(IrohaConnectWire.u32(0), IrohaConnectWire.elementVector(signature.signature))
    }

    private fun decodeSignature(reader: IrohaConnectWire.Reader): IrohaConnectSignature {
        val algorithm = reader.field("signature.algorithm")
        if (!algorithm.contentEquals(IrohaConnectWire.u32(0))) {
            throw IrohaConnectWireException("IrohaConnect wallet signature must be Ed25519")
        }
        val signature = IrohaConnectWire.decodeElementVector(reader.fieldReader("signature.bytes"), 64)
        reader.done("signature")
        if (signature.size != 64) throw IrohaConnectWireException("Invalid Ed25519 signature length")
        return IrohaConnectSignature(signature = signature)
    }

    private fun decodeEncryptedControl(reader: IrohaConnectWire.Reader): IrohaConnectEnvelopePayload {
        val tag = reader.u32("encrypted_control.tag")
        val result = when (tag) {
            0L -> {
                val who = reader.fieldNumber("encrypted_control.who", 4)
                if (who !in 0L..1L) {
                    throw IrohaConnectWireException("Encrypted IrohaConnect close role is invalid")
                }
                reader.fieldNumber("encrypted_control.code", 2)
                val reason =
                    reader.fieldReader("encrypted_control.reason").string("encrypted_control.reason")
                val retryable = reader.field("encrypted_control.retryable")
                if (retryable.size != 1 || retryable[0].toInt() !in 0..1) {
                    throw IrohaConnectWireException("Encrypted IrohaConnect close is malformed")
                }
                IrohaConnectEnvelopePayload.Close(reason)
            }
            1L -> {
                val code = reader.fieldNumber("encrypted_control.code", 2).toInt()
                val codeId = reader.fieldReader("encrypted_control.code_id").string("encrypted_control.code_id")
                val reason = reader.fieldReader("encrypted_control.reason").string("encrypted_control.reason")
                IrohaConnectEnvelopePayload.Reject(code, codeId, reason)
            }
            else -> throw IrohaConnectWireException("Unsupported encrypted IrohaConnect control tag")
        }
        reader.done("encrypted_control")
        return result
    }
}

object IrohaConnectApprovalPreimage {
    private val approveDomain = "iroha-connect|approve|v1".toByteArray()
    private val relayDomain = "iroha-connect|relay-auth|v1".toByteArray()
    private const val PAIRING_DOMAIN = "iroha-connect|pairing|v1"
    internal const val PAIRING_SECRET_BYTES = 16

    /**
     * The sign-in proof in the approval of a version 2 link. Its nonce is the HMAC of the approval
     * preimage without a proof, so it proves that the wallet read this link. The protocol does not
     * use the other texts here.
     */
    fun pairingProof(secret: ByteArray, unprovenPreimage: ByteArray): ByteArray {
        require(secret.size == PAIRING_SECRET_BYTES) { "INVALID_PAIRING_SECRET" }
        val tag = IrohaConnectCrypto.hmacSha256(secret, "$PAIRING_DOMAIN|".toByteArray() + unprovenPreimage)
        val fields = listOf(PAIRING_DOMAIN, "-", "-", "-", IrohaConnectEncoding.base64Url(tag))
        return IrohaConnectWire.struct(*fields.map(IrohaConnectWire::string).toTypedArray())
    }

    fun modern(
        networkIdBytes: ByteArray,
        sid: ByteArray,
        appPublicKey: ByteArray,
        walletCiphertext: ByteArray,
        accountPublicKey: ByteArray,
        accountId: String,
        relayToken: String,
        permissions: IrohaConnectPermissions?,
        proof: ByteArray? = null,
    ): ByteArray {
        require(networkIdBytes.size == 32 && sid.size == 32 && appPublicKey.size == 1184 && walletCiphertext.size == 1088 && accountPublicKey.size == 32)
        val fields = mutableListOf(
            taggedField("domain", approveDomain),
            taggedField("kem", "ml-kem-768".toByteArray()),
            taggedField("network_id", networkIdBytes),
            taggedField("constraints", IrohaConnectCrypto.blake2b256(IrohaConnectWire.encodeConstraint(networkIdBytes))),
            taggedField("sid", sid),
            taggedField("app_pk", appPublicKey),
            taggedField("wallet_ct", walletCiphertext),
            taggedField("account_id", accountId.toByteArray()),
            taggedField("account_public_key", ConnectNorito.frame(
                "iroha_crypto::PublicKey",
                IrohaConnectWire.u64(33) + ConnectNorito.elements(byteArrayOf(0) + accountPublicKey),
            )),
        )
        permissions?.let {
            fields += taggedField("permissions", IrohaConnectCrypto.blake2b256(IrohaConnectWire.encodePermissions(it)))
        }
        proof?.let { fields += taggedField("proof", IrohaConnectCrypto.blake2b256(it)) }
        fields += taggedField(
            "relay_auth",
            IrohaConnectCrypto.sha256(relayDomain + sid + relayToken.toByteArray()),
        )
        return fields.fold(ByteArray(0), ByteArray::plus)
    }

    private fun taggedField(tag: String, value: ByteArray): ByteArray {
        val tagBytes = tag.toByteArray()
        return IrohaConnectWire.u16(tagBytes.size) + tagBytes + IrohaConnectWire.u64(value.size.toLong()) + value
    }
}
