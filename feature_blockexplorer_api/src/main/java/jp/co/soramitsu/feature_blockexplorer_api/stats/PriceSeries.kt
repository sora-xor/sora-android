package jp.co.soramitsu.feature_blockexplorer_api.stats

import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerPricePoint
import jp.co.soramitsu.feature_blockexplorer_api.data.PiStatsBucket
import jp.co.soramitsu.feature_blockexplorer_api.data.PiStatsWindow

/** The ranges a chart offers. [key] is what is remembered and must not change. */
enum class StatsRange(
    val key: String,
    val bucket: PiStatsBucket,
    val seconds: Long,
    private val windowCount: Int,
    /** How long an answer is shown without asking again. */
    val freshMillis: Long,
) {
    DAY("24H", PiStatsBucket.HOUR, 24 * HOUR_SECONDS, 1, 5 * MINUTE_MILLIS),
    WEEK("7D", PiStatsBucket.HOUR, 7 * DAY_SECONDS, 2, 5 * MINUTE_MILLIS),
    MONTH("30D", PiStatsBucket.DAY, 30 * DAY_SECONDS, 1, 60 * MINUTE_MILLIS),
    YEAR("1Y", PiStatsBucket.DAY, 365 * DAY_SECONDS, 4, 60 * MINUTE_MILLIS),
    ;

    /**
     * The range cut into parts of fewer than 100 buckets, oldest first and without a seam: each
     * part starts where the one before it stopped. The last one runs one bucket past [now], so a
     * phone clock that is a little slow still gets the newest price.
     */
    fun windows(now: Long): List<PiStatsWindow> {
        val start = (now - seconds).coerceAtLeast(0)
        val end = now + bucket.seconds
        return List(windowCount) { index ->
            PiStatsWindow(
                from = start + (end - start) * index / windowCount,
                until = start + (end - start) * (index + 1) / windowCount,
            )
        }
    }

    companion object {
        fun fromKey(key: String?): StatsRange? = entries.firstOrNull { it.key == key }
    }
}

/** [at] in seconds since 1970; [value] in dollars. */
data class StatsPoint(val at: Long, val value: Double)

/**
 * One line of a chart, oldest first, one point per bucket. For showing only.
 *
 * A step longer than [holeSeconds] means the chain or the indexer stood still in between (the end
 * of October 2026): it is drawn as a gap, never as if it were data.
 */
data class StatsSeries(
    val points: List<StatsPoint>,
    val holeSeconds: Long,
    /** Change due to each price over these exact endpoints. Absent when no history was available. */
    val contributions: Map<String, Double> = emptyMap(),
) {

    /** Fewer points than this say nothing about a course. */
    val isDrawable: Boolean get() = points.size >= MIN_POINTS

    /** The change over the whole line as a fraction (0.1 is ten percent up); null without one. */
    val change: Double?
        get() {
            val first = points.firstOrNull()?.value ?: return null
            val last = points.last().value
            if (first <= 0) return null
            return ((last - first) / first).takeIf(Double::isFinite)
        }

    companion object {
        const val MIN_POINTS = 3
        val EMPTY = StatsSeries(emptyList(), Long.MAX_VALUE)

        fun holeSeconds(bucket: PiStatsBucket): Long = bucket.seconds * 5 / 2
    }
}

/** What is known about one token's price over one range. */
data class PriceSeries(
    val line: StatsSeries,
    /** The lowest and highest price inside the buckets, not only at their ends. */
    val low: Double?,
    val high: Double?,
    /** Traded in the range; null when unknown, which is not 0. Read for [StatsRange.DAY] only. */
    val volumeUsd: Double?,
    val readAtMillis: Long,
) {
    companion object {
        /**
         * The usable points of [raw] in order, one per bucket (the newest wins), none later than
         * [now] plus a minute.
         */
        fun of(raw: List<IndexerPricePoint>, range: StatsRange, now: Long, readAtMillis: Long): PriceSeries {
            val usable = raw
                .filter { it.close.isFinite() && it.close > 0 && it.timestamp in 1..now + CLOCK_SLACK_SECONDS }
                .sortedBy(IndexerPricePoint::timestamp)
                .associateBy { it.timestamp / range.bucket.seconds }
                .values.toList()
            val volumes = usable.mapNotNull(IndexerPricePoint::volumeUsd)
            return PriceSeries(
                line = StatsSeries(
                    usable.map { StatsPoint(it.timestamp, it.close) },
                    StatsSeries.holeSeconds(range.bucket),
                ),
                low = usable.minOfOrNull(IndexerPricePoint::low),
                high = usable.maxOfOrNull(IndexerPricePoint::high),
                volumeUsd = volumes.takeIf { it.isNotEmpty() && it.size == usable.size }
                    ?.sum()?.takeIf(Double::isFinite),
                readAtMillis = readAtMillis,
            )
        }
    }
}

/** One token of a portfolio: what is held now, today's price, and its past prices if known. */
data class HeldToken(val tokenId: String, val amount: Double, val price: Double, val history: StatsSeries?)

/**
 * What is held NOW, at past prices: Σ amount × price at the time. It is not the account's past
 * balance, and the screen says so.
 */
object PortfolioValueSeries {

    /** At most this many tokens are asked for, the most valuable first. */
    const val MAX_TOKENS = 12

    /**
     * Each token keeps its last known price until the next one. Before its first known price it
     * counts at that first price, and a token without history at today's price, both flat, so
     * nothing seems to rise only because its record starts late. What [total] counts besides these
     * tokens lies under all of it, as it is now. The line ends at [total], the number the card
     * shows, at [now].
     */
    fun of(held: List<HeldToken>, total: Double, range: StatsRange, now: Long): StatsSeries {
        val bucket = range.bucket.seconds
        val counted = held.filter { it.amount > 0 && it.amount.isFinite() && it.price > 0 && it.price.isFinite() }
        val histories = counted.map { token -> token.history?.points.orEmpty().filter { it.at <= now } }
        if (!total.isFinite() || total <= 0 || histories.all { it.isEmpty() }) return StatsSeries.EMPTY
        val today = now / bucket
        // One moment per bucket in which any token has a price; the running bucket is "now".
        val moments = histories.flatten().groupBy { it.at / bucket }
            .filterKeys { it < today }
            .map { (_, points) -> points.maxOf(StatsPoint::at) }
            .filter { it >= now - range.seconds - bucket }
            .sorted()
        val rest = total - counted.sumOf { it.amount * it.price }
        val next = IntArray(counted.size)
        val points = moments.map { moment ->
            var value = rest
            counted.forEachIndexed { index, token ->
                val history = histories[index]
                while (next[index] < history.size && history[next[index]].at <= moment) next[index]++
                val price = when {
                    history.isEmpty() -> token.price
                    else -> history[(next[index] - 1).coerceAtLeast(0)].value
                }
                value += token.amount * price
            }
            StatsPoint(moment, value.coerceAtLeast(0.0))
        }.filter { it.value.isFinite() }
        val first = points.firstOrNull()?.at
        val contributions: Map<String, Double> = if (first == null) emptyMap() else buildMap {
            counted.forEachIndexed { index, token ->
                val history = histories[index]
                val start = history.lastOrNull { it.at <= first } ?: history.firstOrNull() ?: return@forEachIndexed
                val delta = token.amount * (token.price - start.value)
                if (delta.isFinite()) put(token.tokenId, (get(token.tokenId) ?: 0.0) + delta)
            }
        }
        return StatsSeries(points + StatsPoint(now, total), StatsSeries.holeSeconds(range.bucket), contributions)
    }
}

private const val HOUR_SECONDS = 3_600L
private const val DAY_SECONDS = 86_400L
private const val MINUTE_MILLIS = 60_000L
private const val CLOCK_SLACK_SECONDS = 60L
