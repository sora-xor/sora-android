package jp.co.soramitsu.sora.irohaconnect

import java.net.URI
import javax.inject.Inject
import javax.net.ssl.HttpsURLConnection
import jp.co.soramitsu.common.irohaconnect.IrohaConnectEncoding
import jp.co.soramitsu.common.irohaconnect.IrohaConnectSigningKey
import jp.co.soramitsu.common.irohaconnect.IrohaConnectUri

/** Public, uncached, read-only lookup. Never follow a redirect to a different ledger. */
class IrohaConnectSigningKeyLookup @Inject constructor() {
    fun get(accountId: String): IrohaConnectSigningKey? {
        val account = IrohaConnectEncoding.percentEncode(accountId)
        val started = System.nanoTime()
        val connection = URI(IrohaConnectUri.TORII_ROOT + "/v1/accounts/" + account + "/signing-key")
            .toURL().openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (connection.responseCode == 404) return null
            require(connection.responseCode == 200)
            val bytes = ByteArray(1025)
            var size = 0
            connection.inputStream.use { stream ->
                while (size < bytes.size) {
                    val count = stream.read(bytes, size, bytes.size - size)
                    // A peer can deliver one byte per read without tripping the idle timeout.
                    require(System.nanoTime() - started <= 10_000_000_000L)
                    if (count < 0) break
                    require(count > 0)
                    size += count
                }
            }
            require(size in 1 until bytes.size)
            return parse(String(bytes, 0, size, Charsets.US_ASCII))
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(json: String): IrohaConnectSigningKey {
        // Only two scalar fields are valid. Refuse duplicates, exponent notation, escaped
        // names, noncanonical key literals and conflicting generations.
        val whitespace = "[ \\t\\n\\r]*"
        val key = """"public_key"$whitespace:$whitespace"ed0120([A-F0-9]{64})""""
        val generation = """"generation"$whitespace:${whitespace}(0|[1-9][0-9]{0,9})"""
        val separator = "$whitespace,$whitespace"
        fun fields(a: String, b: String) = Regex(
            "$whitespace\\{$whitespace$a$separator$b$whitespace\\}$whitespace",
        ).matchEntire(json)?.groupValues
        val first = fields(key, generation)
        val second = if (first == null) requireNotNull(fields(generation, key)) else first
        return IrohaConnectSigningKey(
            IrohaConnectEncoding.hexDecode(second[if (first == null) 2 else 1]),
            second[if (first == null) 1 else 2].toLong(),
        )
    }
}
