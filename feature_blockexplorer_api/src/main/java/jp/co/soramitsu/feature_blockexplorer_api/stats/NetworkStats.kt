package jp.co.soramitsu.feature_blockexplorer_api.stats

import java.math.BigDecimal
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkHistory
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkPoint

/** SORA as a whole. A figure that is not known is null, never 0. */
data class NetworkStats(
    val liquidityUsd: BigDecimal?,
    val volumeDayUsd: BigDecimal?,
    val transactionsDay: Long?,
    val days: List<NetworkDay>,
    val readAtMillis: Long,
) {
    val isEmpty: Boolean get() = liquidityUsd == null && volumeDayUsd == null && transactionsDay == null

    companion object {
        const val DAYS = 30
        private const val HOUR = 3_600L
        private const val DAY = 86_400L
        private const val DAY_HOURS = 24

        /** With fewer of the 24 hours there, their sum would pass for a quiet day. */
        private const val MIN_HOURS = 20

        /**
         * The last 24 hours come from the hour buckets, because today's day bucket has only just
         * begun; they are given only when the indexer has those hours. Days without a bucket are
         * left out of the figures and stand as empty places among the bars.
         */
        fun of(history: IndexerNetworkHistory, now: Long, readAtMillis: Long): NetworkStats {
            val hours = history.hours
                .filter { it.bucketStart > now - (DAY_HOURS + 1) * HOUR && it.bucketStart <= now }
                .takeLast(DAY_HOURS)
            val recent = hours.takeIf { it.size >= MIN_HOURS }
            val newest = (history.days + history.hours).maxByOrNull(IndexerNetworkPoint::timestamp)
                ?.takeIf { it.timestamp > now - 2 * DAY }
            val byDay = history.days.associateBy { it.bucketStart / DAY }
            val today = now / DAY
            return NetworkStats(
                liquidityUsd = newest?.liquidityUsd,
                volumeDayUsd = recent?.sumOrNull(IndexerNetworkPoint::volumeUsd),
                transactionsDay = recent?.map { it.transactions ?: return@map null }
                    ?.takeIf { null !in it }?.filterNotNull()?.sum(),
                days = (today - DAYS + 1..today).map { day ->
                    NetworkDay(
                        startsAt = day * DAY,
                        volumeUsd = byDay[day]?.volumeUsd?.toDouble()?.takeIf(Double::isFinite),
                        running = day == today,
                    )
                }.takeIf { days -> days.count { it.volumeUsd != null } >= StatsSeries.MIN_POINTS }.orEmpty(),
                readAtMillis = readAtMillis,
            )
        }

        private fun List<IndexerNetworkPoint>.sumOrNull(of: (IndexerNetworkPoint) -> BigDecimal?): BigDecimal? =
            fold(BigDecimal.ZERO as BigDecimal?) { sum, point -> of(point)?.let { sum?.add(it) } }
    }
}

/** [running]: the day has not ended, so its bar is not comparable yet. */
data class NetworkDay(val startsAt: Long, val volumeUsd: Double?, val running: Boolean)
