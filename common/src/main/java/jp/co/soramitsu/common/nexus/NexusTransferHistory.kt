package jp.co.soramitsu.common.nexus

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.booleanOrNull

data class NexusTransferHistoryItem(
    val transactionHash: String,
    val timestampMillis: Long,
    val amount: String,
    val sender: String,
    val receiver: String,
)

data class NexusTransferHistorySlice(
    val items: List<NexusTransferHistoryItem>,
    val nextCursor: String?,
    val sourceItemIds: Set<String> = emptySet(),
)

/** Exact-hash queries may need several empty bounded scans before reaching their evidence. */
internal object NexusHistoryCursorCollector {
    suspend fun collect(fetch: suspend (String?) -> NexusTransferHistorySlice): List<NexusTransferHistoryItem> {
        val items = mutableListOf<NexusTransferHistoryItem>()
        val cursors = mutableSetOf<String>()
        val ids = mutableSetOf<String>()
        var cursor: String? = null
        while (true) {
            val page = fetch(cursor)
            for (id in page.sourceItemIds) {
                check(ids.add(id)) { "NEXUS_HISTORY_DUPLICATE_ITEM" }
            }
            items += page.items
            cursor = page.nextCursor
            if (cursor == null) return items
            check(cursors.add(checkNotNull(cursor))) { "NEXUS_HISTORY_REPEATED_PAGE" }
        }
    }
}

/** Current public account movement projection; no private keys or Norito decoder are needed. */
internal object NexusAccountHistoryParser {
    private const val MAX_ITEM_ID_LENGTH = 2048 + IrohaAddressCodec.MAX_ADDRESS_CHARACTERS
    fun page(result: JsonObject, network: NexusNetwork, account: String, assetDefinitionId: String,
             maximum: Int, expectedHash: String? = null,
             expectedBlockHeight: Long? = null): NexusTransferHistorySlice {
        return pageBody(result["body"] as? JsonObject ?: invalid(), network, account,
            assetDefinitionId, maximum, expectedHash, expectedBlockHeight)
    }

    /**
     * [expectedBlockHeight] is the block a narrowed lookup asked for: a row from any other block
     * means the server did not apply the filter, and the whole page is rejected.
     */
    fun pageBody(body: JsonObject, network: NexusNetwork, account: String, assetDefinitionId: String,
                 maximum: Int, expectedHash: String? = null,
                 expectedBlockHeight: Long? = null): NexusTransferHistorySlice {
        val source = body["items"] as? JsonArray ?: invalid()
        if (source.size > maximum) invalid()
        val nextCursor = cursor(body["next_cursor"])
        val ids = mutableSetOf<String>()
        val maximumScale = if (network.id == WalletNetworkId.TAIRA) {
            TairaTestnetContract.XOR_SCALE
        } else {
            NexusQuantityContract.MAX_SCALE
        }
        var validatedOwner: String? = null
        val items = source.map { raw ->
            val row = raw as? JsonObject ?: invalid()
            fun text(key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
            fun positive(key: String) = (row[key] as? JsonPrimitive)?.takeIf { !it.isString }
                ?.longOrNull?.takeIf { it > 0 } ?: invalid()
            val id = text("id")
            // A movement identifier can contain an I105 account literal.
            if (id.length > MAX_ITEM_ID_LENGTH || id.isBlank() || !ids.add(id)) invalid()
            if (text("source") != "transaction" || text("type") != "TRANSFER" ||
                text("status") != "SUCCESS" ||
                (row["result_ok"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull != true ||
                text("asset_definition_id") != assetDefinitionId) invalid()
            val owner = text("account_id")
            if (owner != validatedOwner) {
                if (IrohaAddressCodec.requireCanonicalAddress(owner, network.chainDiscriminant) != account) invalid()
                validatedOwner = account
            }
            val hash = text("tx_hash")
            if (NexusTransactionHash.normalized(hash) != hash || (expectedHash != null && expectedHash != hash)) invalid()
            val amount = NexusQuantityContract.canonicalWireQuantityOrNull(text("amount"), maximumScale) ?: invalid()
            if (amount == "0") invalid()
            val blockHeight = positive("block_height")
            if (expectedBlockHeight != null && blockHeight != expectedBlockHeight) invalid()
            val direction = text("direction")
            val counterparty = if (direction == "self") account else
                IrohaAddressCodec.requireCanonicalAddress(text("counterparty_account_id"), network.chainDiscriminant)
            val incoming = when (direction) {
                "incoming" -> true
                "outgoing", "self" -> false
                else -> invalid()
            }
            NexusTransferHistoryItem(hash, positive("timestamp_ms"), amount,
                if (incoming) counterparty else account, if (incoming) account else counterparty)
        }
        return NexusTransferHistorySlice(items, nextCursor, ids)
    }

    fun cursor(raw: JsonElement?): String? = when (raw) {
        kotlinx.serialization.json.JsonNull -> null
        is JsonPrimitive -> raw.takeIf { it.isString }?.content
            ?.takeIf(NexusToriiRoutes::isValidCursor) ?: invalid()
        else -> invalid()
    }

    private fun invalid(): Nothing = throw NexusToriiException("NEXUS_HISTORY_INVALID_RESPONSE")
}
