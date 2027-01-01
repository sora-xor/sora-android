package jp.co.soramitsu.common.irohaconnect

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import jp.co.soramitsu.common.nexus.NexusNetwork
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.TairaTestnetContract

/**
 * A checked wallet link. Version 1 carries the application key. Version 2, which websites show as a
 * QR code, leaves it out, because an ML-KEM key makes the code too dense to scan well. The launch
 * therefore holds no key for either version: the session takes it from the Open frame, once
 * [bindsAppKey] has shown that it is the key of this session. Version 2 carries a pairing secret
 * instead, and the approval proves with it that the wallet read this link.
 */
data class IrohaConnectLaunch(
    val sid: ByteArray,
    val sidBase64Url: String,
    val network: NexusNetwork,
    val node: URI,
    val token: String,
    val relayToken: String,
    val networkIdLiteral: String,
    val networkIdBytes: ByteArray,
    val nonce: ByteArray,
    /** Only a version 2 link has it. It stays in memory: no frame, error or log may hold it. */
    val pairingSecret: ByteArray?,
    /** The TONSWAP bridge locks XOR and KUSD here, so the wallet signs bridge transfers as well as Uranai orders. */
    val hasBridge: Boolean,
) {
    /**
     * Whether the session id is the hash of the network, this key and the nonce. No other key has
     * that hash, so a relay cannot put in one of its own.
     */
    fun bindsAppKey(appPublicKey: ByteArray): Boolean =
        appPublicKey.size == IrohaConnectCrypto.APP_KEY_BYTES &&
            appPublicKey.any { it != 0.toByte() } &&
            IrohaConnectCrypto.constantTimeEquals(
                sid,
                IrohaConnectCrypto.sessionId(networkIdBytes, appPublicKey, nonce),
            )

    val networkName: String
        get() = network.displayName + " · " + network.toriiBaseUrl

    val webSocketUri: URI
        get() = URI(
            if (node.scheme == "https") "wss" else "ws",
            null,
            node.host,
            node.port,
            "/v1/connect/ws",
            "sid=${IrohaConnectEncoding.percentEncode(sidBase64Url)}&role=wallet",
            null,
        )

    val tokenProtocol: String
        get() = "iroha-connect.token.v1.${IrohaConnectEncoding.base64Url(token.toByteArray())}"

    /** The generated text would show the tokens and every byte of the pairing secret. */
    override fun toString(): String = "IrohaConnectLaunch(network=$networkIdLiteral, hasBridge=$hasBridge)"
}

enum class IrohaConnectUriError {
    EMPTY,
    INVALID_URI,
    INVALID_SCHEME,
    INVALID_SHAPE,
    DUPLICATE_PARAMETER,
    UNSUPPORTED_PARAMETER,
    MISSING_PARAMETER,
    INVALID_ROLE,
    INVALID_VERSION,
    INVALID_SESSION_ID,
    INVALID_TOKEN,
    INVALID_NETWORK_ID,
    SESSION_ID_MISMATCH,
    UNSUPPORTED_NODE,
    NETWORK_MISMATCH,
}

class IrohaConnectUriException(
    val code: IrohaConnectUriError,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

object IrohaConnectUri {
    // Connect binds the genesis and endpoint that the wallet's own transfers use.
    const val NETWORK_LITERAL = TairaTestnetContract.NETWORK_LITERAL
    const val TORII_ROOT = TairaTestnetContract.TORII_ROOT

    // The nine fields of a version 1 link fit comfortably even when each ASCII byte is percent-escaped.
    private const val MAX_LINK_CHARACTERS = 8_192
    private val schemes = setOf("iroha", "irohaconnect")
    private const val APP_KEY_FIELD = "app_pk"
    private const val PAIRING_SECRET_FIELD = "s"
    private val requiredFields = setOf(
        "sid",
        "network_id",
        "nonce",
        "node",
        "v",
        "role",
        "token",
        "relay",
    )

    fun parse(value: String, hasBridge: Boolean = TairaTestnetContract.HAS_BRIDGE): IrohaConnectLaunch {
        if (value.length > MAX_LINK_CHARACTERS) fail(IrohaConnectUriError.INVALID_URI, "IrohaConnect link is too long")
        val raw = value.trim()
        if (raw.isEmpty()) fail(IrohaConnectUriError.EMPTY, "IrohaConnect link is empty")
        if (raw != value) {
            fail(IrohaConnectUriError.INVALID_URI, "IrohaConnect link contains surrounding whitespace")
        }
        val uri = try {
            URI(raw)
        } catch (_: Exception) {
            // The parser's own error repeats the whole link, so it is not passed on as the cause.
            throw IrohaConnectUriException(IrohaConnectUriError.INVALID_URI, "IrohaConnect link is invalid")
        }
        if (uri.scheme?.lowercase() !in schemes) {
            fail(IrohaConnectUriError.INVALID_SCHEME, "Unsupported IrohaConnect link scheme")
        }
        if (
            uri.host != "connect" ||
            !uri.path.isNullOrEmpty() ||
            uri.fragment != null ||
            uri.userInfo != null ||
            uri.port != -1
        ) {
            fail(IrohaConnectUriError.INVALID_SHAPE, "IrohaConnect link has an invalid target")
        }

        val parameters = parseQuery(uri.rawQuery)
        // The name is not repeated: in a broken link, any part of it can stand there.
        if (parameters.keys.any { it !in requiredFields && it != APP_KEY_FIELD && it != PAIRING_SECRET_FIELD }) {
            fail(IrohaConnectUriError.UNSUPPORTED_PARAMETER, "Unsupported IrohaConnect parameter")
        }
        requiredFields.firstOrNull { it !in parameters }?.let {
            fail(IrohaConnectUriError.MISSING_PARAMETER, "IrohaConnect link is missing $it")
        }
        val sidText = required(parameters, "sid")
        val sid = try {
            IrohaConnectEncoding.base64UrlDecode(sidText, 32)
        } catch (error: Exception) {
            throw IrohaConnectUriException(
                IrohaConnectUriError.INVALID_SESSION_ID,
                "IrohaConnect session id must be canonical 32-byte base64url",
                error,
            )
        }
        if (required(parameters, "role") != "wallet") {
            fail(IrohaConnectUriError.INVALID_ROLE, "Open the wallet-role IrohaConnect link")
        }
        val carriesAppKey = APP_KEY_FIELD in parameters
        when (val version = required(parameters, "v")) {
            "1" -> requireOnly(parameters, version, field = APP_KEY_FIELD, other = PAIRING_SECRET_FIELD)
            "2" -> requireOnly(parameters, version, field = PAIRING_SECRET_FIELD, other = APP_KEY_FIELD)
            else -> fail(IrohaConnectUriError.INVALID_VERSION, "IrohaConnect link version must be 1 or 2")
        }
        val token = required(parameters, "token")
        val relayToken = required(parameters, "relay")
        try {
            IrohaConnectEncoding.requireCanonicalBase64Url(token, 32)
            IrohaConnectEncoding.requireCanonicalBase64Url(relayToken, 32)
        } catch (error: Exception) {
            throw IrohaConnectUriException(
                IrohaConnectUriError.INVALID_TOKEN,
                "IrohaConnect tokens must be canonical 32-byte base64url",
                error,
            )
        }
        val networkIdLiteral = required(parameters, "network_id")
        val networkIdBytes = try {
            IrohaNetworkId.parse(networkIdLiteral)
        } catch (error: Exception) {
            throw IrohaConnectUriException(
                IrohaConnectUriError.INVALID_NETWORK_ID,
                "IrohaConnect NetworkId is invalid",
                error,
            )
        }
        val appPublicKey = if (carriesAppKey) {
            decodeFixed(parameters, APP_KEY_FIELD, IrohaConnectCrypto.APP_KEY_BYTES)
        } else {
            null
        }
        val nonce = decodeFixed(parameters, "nonce", 16)
        val pairingSecret = if (carriesAppKey) {
            null
        } else {
            decodeFixed(parameters, PAIRING_SECRET_FIELD, IrohaConnectApprovalPreimage.PAIRING_SECRET_BYTES)
        }
        if (appPublicKey?.all { it == 0.toByte() } == true || nonce.all { it == 0.toByte() }) {
            fail(IrohaConnectUriError.INVALID_URI, "IrohaConnect app key and nonce must not be all zero")
        }
        val network = resolveNetwork(networkIdLiteral, parameters.getValue("node"))
        val launch = IrohaConnectLaunch(
            sid = sid,
            sidBase64Url = sidText,
            network = network,
            node = URI(network.toriiBaseUrl),
            token = token,
            relayToken = relayToken,
            networkIdLiteral = networkIdLiteral,
            networkIdBytes = networkIdBytes,
            nonce = nonce,
            pairingSecret = pairingSecret,
            hasBridge = hasBridge,
        )
        if (appPublicKey != null && !launch.bindsAppKey(appPublicKey)) {
            fail(
                IrohaConnectUriError.SESSION_ID_MISMATCH,
                "IrohaConnect session does not bind its network, app key, and nonce",
            )
        }
        return launch
    }

    /** Each link version has one field that the other version must not carry. */
    private fun requireOnly(parameters: Map<String, String>, version: String, field: String, other: String) {
        if (other in parameters) {
            fail(IrohaConnectUriError.INVALID_VERSION, "A version $version IrohaConnect link must not carry $other")
        }
        if (field !in parameters) fail(IrohaConnectUriError.MISSING_PARAMETER, "IrohaConnect link is missing $field")
    }

    private fun resolveNetwork(networkIdLiteral: String, rawNode: String): NexusNetwork {
        val network = when (networkIdLiteral) {
            NETWORK_LITERAL -> NexusNetworks.taira
            else -> fail(
                IrohaConnectUriError.NETWORK_MISMATCH,
                "This wallet does not have a verified account for that Iroha network",
            )
        }
        val admitted = URI(network.toriiBaseUrl)
        val candidate = try {
            URI(rawNode)
        } catch (error: Exception) {
            throw IrohaConnectUriException(
                IrohaConnectUriError.UNSUPPORTED_NODE,
                "IrohaConnect node is invalid",
                error,
            )
        }
        if (
            candidate.scheme != "https" ||
            candidate.userInfo != null ||
            candidate.query != null ||
            candidate.fragment != null ||
            candidate.port != admitted.port ||
            (!candidate.path.isNullOrEmpty() && candidate.path != "/")
        ) {
            fail(IrohaConnectUriError.UNSUPPORTED_NODE, "IrohaConnect requires an admitted HTTPS SORA node")
        }
        if (
            !candidate.host.equals(admitted.host, ignoreCase = true) ||
            candidate.scheme != admitted.scheme
        ) {
            fail(IrohaConnectUriError.UNSUPPORTED_NODE, "IrohaConnect node does not match its NetworkId")
        }
        return network
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) {
            fail(IrohaConnectUriError.MISSING_PARAMETER, "IrohaConnect link has no session parameters")
        }
        val result = linkedMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            val separator = pair.indexOf('=')
            if (separator <= 0 || '+' in pair) {
                fail(IrohaConnectUriError.INVALID_URI, "IrohaConnect query encoding is invalid")
            }
            val key = decodeQueryPart(pair.substring(0, separator))
            val value = decodeQueryPart(pair.substring(separator + 1))
            if (result.put(key, value) != null) {
                fail(IrohaConnectUriError.DUPLICATE_PARAMETER, "Duplicate IrohaConnect parameter")
            }
        }
        return result
    }

    private fun decodeQueryPart(value: String): String = try {
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
    } catch (error: Exception) {
        throw IrohaConnectUriException(
            IrohaConnectUriError.INVALID_URI,
            "IrohaConnect query encoding is invalid",
            error,
        )
    }

    private fun required(parameters: Map<String, String>, name: String): String =
        parameters[name]?.takeIf(String::isNotBlank)
            ?: fail(IrohaConnectUriError.MISSING_PARAMETER, "IrohaConnect link is missing $name")

    private fun decodeFixed(parameters: Map<String, String>, name: String, size: Int): ByteArray = try {
        IrohaConnectEncoding.base64UrlDecode(required(parameters, name), size)
    } catch (error: Exception) {
        throw IrohaConnectUriException(
            IrohaConnectUriError.INVALID_URI,
            "IrohaConnect $name must be canonical $size-byte base64url",
            error,
        )
    }

    private fun fail(code: IrohaConnectUriError, message: String): Nothing =
        throw IrohaConnectUriException(code, message)
}

object IrohaNetworkId {
    private val pattern = Regex("^hash:([0-9A-F]{64})#([0-9A-F]{4})$")

    fun parse(literal: String): ByteArray {
        val match = pattern.matchEntire(literal) ?: throw IllegalArgumentException("INVALID_NETWORK_ID")
        val body = match.groupValues[1]
        require(crc16CcittFalse("hash:$body".toByteArray()).toString(16).uppercase().padStart(4, '0') == match.groupValues[2]) {
            "INVALID_NETWORK_ID_CHECKSUM"
        }
        val bytes = IrohaConnectEncoding.hexDecode(body)
        require(bytes.size == 32 && bytes.last().toInt() and 1 == 1) { "INVALID_NETWORK_ID_MARKER" }
        return bytes
    }

    private fun crc16CcittFalse(bytes: ByteArray): Int {
        var crc = 0xffff
        bytes.forEach { byte ->
            crc = crc xor ((byte.toInt() and 0xff) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) {
                    ((crc shl 1) xor 0x1021) and 0xffff
                } else {
                    (crc shl 1) and 0xffff
                }
            }
        }
        return crc
    }
}
