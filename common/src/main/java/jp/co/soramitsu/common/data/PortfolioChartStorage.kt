package jp.co.soramitsu.common.data

import java.util.Collections
import jp.co.soramitsu.common.domain.AssetHolder
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The chart's per-device colour maps. Wallet addresses occur in scope keys and wallet assignments. */
object PortfolioChartStorage {
    const val KEY = "portfolio.slots.v1"
    const val VAL_ID = "0x0200040000000000000000000000000000000000000000000000000000000000"
    const val PSWAP_ID = "0x0200050000000000000000000000000000000000000000000000000000000000"
    const val ETH_ID = "0x0200070000000000000000000000000000000000000000000000000000000000"
    const val XSTUSD_ID = "0x0200080000000000000000000000000000000000000000000000000000000000"

    /** The complete colour assignment reconstructed by v1 readers for an absent token scope. */
    val tokenSeed: Map<String, Int> = Collections.unmodifiableMap(
        mapOf(AssetHolder.XOR_ASSET_ID to 0, VAL_ID to 1, PSWAP_ID to 2, XSTUSD_ID to 3, ETH_ID to 4),
    )

    private val serializer = MapSerializer(String.serializer(), MapSerializer(String.serializer(), Int.serializer()))

    fun encode(maps: Map<String, Map<String, Int>>): String = Json.encodeToString(serializer, maps)

    fun decode(raw: String): Map<String, Map<String, Int>> =
        if (raw.isBlank()) emptyMap() else runCatching { Json.decodeFromString(serializer, raw) }.getOrDefault(emptyMap())

    fun retain(raw: String?, keepWallet: (String) -> Boolean): String? {
        if (raw == null) return null
        val previous = decode(raw)
        val retained = retain(previous, keepWallet)
        return when {
            retained.isEmpty() -> null
            retained === previous -> raw
            else -> encode(retained)
        }
    }

    fun retain(maps: Map<String, Map<String, Int>>, keepWallet: (String) -> Boolean): Map<String, Map<String, Int>> {
        var edited: MutableMap<String, Map<String, Int>>? = null
        for ((key, slots) in maps) {
            val allowed = if (isImplicitTokenMap(key, slots)) null else retainedSlots(key, slots, keepWallet)
            if (allowed === slots) continue
            val result = edited ?: LinkedHashMap(maps).also { edited = it }
            if (allowed == null) result.remove(key) else result[key] = allowed
        }
        return edited ?: maps
    }

    fun isImplicitTokenMap(key: String, slots: Map<String, Int>): Boolean {
        if (slots.size != tokenSeed.size) return false
        val tokenScope = key == "all|tokens" ||
            (key.startsWith(WALLET_PREFIX) && key.endsWith("|tokens") && key.length > "wallet:|tokens".length)
        return tokenScope && slots == tokenSeed
    }

    fun retainedSlots(key: String, slots: Map<String, Int>, keepWallet: (String) -> Boolean): Map<String, Int>? {
        if (key.startsWith(WALLET_PREFIX)) {
            val end = key.lastIndexOf('|')
            val wallet = key.substring(WALLET_PREFIX.length, if (end < 0) key.length else end)
            if (!keepWallet(wallet)) return null
        }
        return if (key.endsWith("|wallets") && slots.keys.any { !keepWallet(it) }) slots.filterKeys(keepWallet) else slots
    }

    private const val WALLET_PREFIX = "wallet:"
}
