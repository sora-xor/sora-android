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
        private const val CLOCK_SLACK_SECONDS = 60L

        /** With fewer of the 24 hours there, their sum would pass for a quiet day. */
        private const val MIN_HOURS = 20

        /**
         * The last 24 hours come from the hour buckets, because today's day bucket has only just
         * begun; they are given only when the indexer has those hours. Days without a bucket are
         * left out of the figures and stand as empty places among the bars.
         */
        fun of(history: IndexerNetworkHistory, now: Long, readAtMillis: Long): NetworkStats {
            var newest: IndexerNetworkPoint? = null

            // Anchor both windows at the current bucket. A gap must not pull in an older bucket.
            fun buckets(points: List<IndexerNetworkPoint>, seconds: Long, size: Int): Array<IndexerNetworkPoint?> {
                val slots = arrayOfNulls<IndexerNetworkPoint>(size)
                val first = now / seconds - size + 1
                for (point in points) {
                    if (point.bucketStart > now || point.timestamp > now + CLOCK_SLACK_SECONDS) continue
                    // Liquidity remains usable for two days even outside the hourly sum.
                    if (point.timestamp > (newest?.timestamp ?: (now - 2 * DAY))) newest = point
                    val index = point.bucketStart / seconds - first
                    if (index < 0 || index >= size) continue
                    val previous = slots[index.toInt()]
                    if (previous == null || point.timestamp > previous.timestamp) slots[index.toInt()] = point
                }
                return slots
            }

            val days = buckets(history.days, DAY, DAYS)
            val hours = buckets(history.hours, HOUR, DAY_HOURS)
            val enoughHours = hours.count { it != null } >= MIN_HOURS
            var volume: BigDecimal? = if (enoughHours) BigDecimal.ZERO else null
            var transactions: Long? = if (enoughHours) 0L else null
            for (point in hours) {
                if (point == null) continue
                val amount = point.volumeUsd
                volume = if (amount == null) null else volume?.add(amount)
                val total = transactions
                val count = point.transactions
                transactions = if (total == null || count == null || count < 0 || count > Long.MAX_VALUE - total) {
                    null
                } else {
                    total + count
                }
            }

            return NetworkStats(
                liquidityUsd = newest?.liquidityUsd,
                volumeDayUsd = volume,
                transactionsDay = transactions,
                days = bars(days, now / DAY - DAYS + 1),
                readAtMillis = readAtMillis,
            )
        }

        private fun bars(days: Array<IndexerNetworkPoint?>, firstDay: Long): List<NetworkDay> {
            if (days.count { it?.volumeUsd != null } < StatsSeries.MIN_POINTS) return emptyList()
            var known = 0
            val bars = List(DAYS) { index ->
                val volume = days[index]?.volumeUsd?.toDouble()?.takeIf(Double::isFinite)
                if (volume != null) known++
                NetworkDay((firstDay + index) * DAY, volume, running = index == DAYS - 1)
            }
            return if (known >= StatsSeries.MIN_POINTS) bars else emptyList()
        }
    }
}

/** [running]: the day has not ended, so its bar is not comparable yet. */
data class NetworkDay(val startsAt: Long, val volumeUsd: Double?, val running: Boolean)
