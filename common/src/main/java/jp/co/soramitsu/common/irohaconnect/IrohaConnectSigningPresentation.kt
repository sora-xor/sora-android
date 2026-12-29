package jp.co.soramitsu.common.irohaconnect

/** The committed signing key is independent of the account controller. */
data class IrohaConnectSigningKey(val publicKey: ByteArray, val generation: Long) {
    init {
        require(publicKey.size == 32 && generation in 0..0xffff_ffffL)
    }
}

/** Only these four exact-network authentication requests and decoded Uranai buys and sells are reviewable. */
object IrohaConnectSigningPresentation {
    const val TORII_DOMAIN = "iroha:torii:canonical-request:v1"
    private val paths = setOf(
        "/v1/contracts/view", "/v1/contracts/call", "/v1/contracts/call/batch/prepare", "/v1/fees/quote",
    )
    private val networkPrefix = "iroha.app.request.network.v1\u0000".toByteArray()
    private val network get() = IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)

    internal fun review(
        kind: IrohaConnectSigningKind,
        input: ByteArray,
        accountPublicKey: ByteArray,
        now: Long,
    ): String? = try {
        when (kind) {
            IrohaConnectSigningKind.RAW -> canonicalRequest(input, now)
            IrohaConnectSigningKind.TRANSACTION -> UranaiOrder.review(input, accountPublicKey, now)
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun canonicalRequest(input: ByteArray, now: Long): String {
        val prefix = networkPrefix + network
        require(input.size in (prefix.size + 1)..512 && input.copyOf(prefix.size).contentEquals(prefix))
        val fields = String(input, prefix.size, input.size - prefix.size, Charsets.US_ASCII).split('\n')
        require(fields.size == 6 && fields[0] == "POST" && fields[1] in paths && fields[2].isEmpty())
        require(fields[3].matches(Regex("[0-9a-f]{64}")))
        val timestamp = fields[4].toLongOrNull()
        require(timestamp != null && timestamp > 0 && timestamp.toString() == fields[4])
        require(timestamp in (now - 60_000)..(now + 15_000))
        require(fields[5].matches(Regex("[!-~]{1,256}")))
        return listOf(
            "Authenticate a Torii request",
            "POST " + IrohaConnectUri.TORII_ROOT + fields[1],
            "Only the body hash is provided. This signature authenticates the request, not a transaction.",
            "Body SHA-256 " + fields[3],
            "Timestamp (ms) " + fields[4],
            "Nonce " + fields[5],
            IrohaConnectUri.NETWORK_LITERAL,
        ).joinToString("\n")
    }

    internal fun signingMessage(
        kind: IrohaConnectSigningKind,
        input: ByteArray,
        accountPublicKey: ByteArray,
        registration: IrohaConnectSigningKey?,
    ): ByteArray {
        if (kind == IrohaConnectSigningKind.TRANSACTION) {
            require(registration == null)
            return IrohaConnectCrypto.transactionDigest(input)
        }
        require(registration != null && !registration.publicKey.contentEquals(accountPublicKey))
        val account = IrohaConnectIdentity.account(accountPublicKey)
        val domain = TORII_DOMAIN.toByteArray()
        return "iroha:offchain:v1\u0000".toByteArray() + byteArrayOf(2) + network +
            IrohaConnectWire.u32(account.size.toLong()) + account + IrohaConnectWire.u32(registration.generation) +
            IrohaConnectWire.u32(domain.size.toLong()) + domain + IrohaConnectWire.byteVector(input)
    }
}
