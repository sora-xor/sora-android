package jp.co.soramitsu.feature_blockexplorer_api.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * What the indexer certifies about its data while `_health.ok` is false.
 *
 * The deployed indexer runs in the mode `canonical-stats-history`: prices, pools, statistics and
 * account history are rebuilt from the canonical chain, while account entitlements (referral
 * rewards, markets, positions) are not. It then answers `ok: false` on purpose, and says in
 * `indexerCapabilities` which reads it does stand behind. See [PiReadScope].
 */
@Serializable
data class PiIndexerCapabilities(
    val schemaVersion: Int,
    val genesisHash: String,
    val mode: String,
    val policyHash: String,
    val statsReady: Boolean,
    val historyReady: Boolean,
    val coreViewsReady: Boolean,
) {
    /** Every identity field is exactly the reviewed one; anything else certifies nothing. */
    private val isReviewedPartialMode: Boolean
        get() = schemaVersion == CAPABILITIES_SCHEMA_VERSION &&
            genesisHash.equals(SORA_MAINNET_GENESIS, ignoreCase = true) &&
            mode == PARTIAL_MODE &&
            policyHash == PARTIAL_MODE_POLICY_HASH

    internal fun certifies(scope: PiReadScope): Boolean = isReviewedPartialMode && when (scope) {
        PiReadScope.CORE -> statsReady && coreViewsReady
        PiReadScope.STATS -> statsReady
        PiReadScope.HISTORY -> historyReady
        PiReadScope.FULL -> false
    }

    /**
     * The core views are rebuilt for about half a second round every block. This record is the
     * reviewed one and says just that, so the same question is worth asking again in a moment.
     */
    internal fun certifiesSoon(scope: PiReadScope): Boolean =
        scope == PiReadScope.CORE && isReviewedPartialMode && statsReady && !coreViewsReady

    companion object {
        private const val CAPABILITIES_SCHEMA_VERSION = 1
        private const val PARTIAL_MODE = "canonical-stats-history"
        private const val PARTIAL_MODE_POLICY_HASH =
            "0x1f4e11427a9c0a61a4868af40c9e0bdf263bb44a9ee59886a537c52164f3cdbb"
        private const val SORA_MAINNET_GENESIS =
            "0x7e4e32d0feafd4f9c9414b0be86373f9a1efa904809b683453a9af6856d38ad5"

        /**
         * Null for anything but one complete, exactly typed record. It is parsed apart from the
         * health record, so a malformed one costs a full-mode indexer nothing and opens nothing.
         */
        internal fun fromWire(wire: JsonElement?): PiIndexerCapabilities? {
            val fields = wire as? JsonObject ?: return null
            fun text(name: String): String? =
                (fields[name] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            fun flag(name: String): Boolean? =
                (fields[name] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
            val schemaVersion = (fields["schemaVersion"] as? JsonPrimitive)
                ?.takeUnless(JsonPrimitive::isString)?.content?.toIntOrNull()
            return PiIndexerCapabilities(
                schemaVersion = schemaVersion ?: return null,
                genesisHash = text("genesisHash") ?: return null,
                mode = text("mode") ?: return null,
                policyHash = text("policyHash") ?: return null,
                statsReady = flag("statsReady") ?: return null,
                historyReady = flag("historyReady") ?: return null,
                coreViewsReady = flag("coreViewsReady") ?: return null,
            )
        }
    }
}

/** What one read needs the indexer to stand behind. A read that names nothing needs [FULL]. */
enum class PiReadScope {
    /** `_health.ok` only: rewards, mobile config, Polkamarkt. Never served by a partial mode. */
    FULL,

    /** Current prices and pools. */
    CORE,

    /** Price history and network statistics. */
    STATS,

    /** What an account signed. */
    HISTORY,
}

/** Whether this very answer stands behind [scope]. All other health checks still apply. */
internal fun PiIndexerHealth.serves(scope: PiReadScope): Boolean =
    ok || capabilities?.certifies(scope) == true
