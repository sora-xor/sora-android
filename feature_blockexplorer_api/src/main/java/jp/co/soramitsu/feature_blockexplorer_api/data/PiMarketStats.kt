package jp.co.soramitsu.feature_blockexplorer_api.data

import java.math.BigDecimal
import java.math.BigInteger

/** The indexer's snapshot sizes that the app reads. */
enum class PiStatsBucket(val seconds: Long) {
    HOUR(3_600L),
    DAY(86_400L),
}

/** Seconds since 1970, [from] included and [until] not. */
data class PiStatsWindow(val from: Long, val until: Long) {
    init {
        require(from in 0 until until) { "PI_INDEXER_INVALID_STATS_WINDOW" }
    }
}

/**
 * The price of one token at the end of one bucket. For showing only: nothing that builds, signs,
 * limits or authorizes a transaction may read it.
 */
data class IndexerPricePoint(
    val timestamp: Long,
    val close: Double,
    val low: Double,
    val high: Double,
    /** What was traded in the bucket; null when it was not asked for or not given. */
    val volumeUsd: Double?,
)

/** One bucket of the whole network. Figures the indexer left out are null, never 0. */
data class IndexerNetworkPoint(
    val bucketStart: Long,
    val timestamp: Long,
    val transactions: Long?,
    /** In the smallest XOR unit. */
    val fees: BigInteger?,
    val liquidityUsd: BigDecimal?,
    val volumeUsd: BigDecimal?,
    val bridgeIncoming: Long?,
    val bridgeOutgoing: Long?,
)

/** Newest last. */
data class IndexerNetworkHistory(
    val days: List<IndexerNetworkPoint>,
    val hours: List<IndexerNetworkPoint>,
)
