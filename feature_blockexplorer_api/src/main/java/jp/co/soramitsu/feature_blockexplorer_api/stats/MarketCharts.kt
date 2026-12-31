package jp.co.soramitsu.feature_blockexplorer_api.stats

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

/**
 * What a chart with a range control shows. [chosen] is where the control stands, [shown] the range
 * [value] belongs to: another one for as long as the chosen range is being read. [value] is null
 * while the very first read runs.
 */
data class RangedStats<out T : Any>(val chosen: StatsRange, val shown: StatsRange, val value: T?) {
    val isWaiting: Boolean get() = value == null || chosen != shown
}

/**
 * The tokens a total counts, valued as the total values them. [owner] is whose they are: a line is
 * kept on the screen while its numbers change, and never carried over to another owner.
 */
data class HeldNow(val owner: String, val tokens: List<HeldToken>, val total: Double) {
    /** The ones whose past prices are asked for. The rest of the total lies flat under them. */
    val asked: List<String>
        get() = tokens.sortedWith(compareByDescending<HeldToken> { it.amount * it.price }.thenBy { it.tokenId })
            .take(PortfolioValueSeries.MAX_TOKENS).map(HeldToken::tokenId)
}

/** Everything a token's own page says about its market. Null is unknown, never 0. */
data class TokenMarket(
    /** The one its page shows. */
    val price: Double,
    val line: StatsSeries,
    /** The last 24 hours, whatever range the line covers. */
    val lowDay: Double?,
    val highDay: Double?,
    val volumeDayUsd: Double?,
    val liquidityUsd: Double?,
) {
    val isEmpty: Boolean
        get() = !line.isDrawable && lowDay == null && volumeDayUsd == null && liquidityUsd == null
}

/** Reads what the charts of the home and of the token pages draw. */
@Singleton
class MarketCharts @Inject constructor(
    private val repository: MarketStatsRepository,
    private val manager: BlockExplorerManager,
    private val preferences: SoraPreferences,
) {
    private val liquidity = ConcurrentHashMap<String, Double>()

    /** What the tokens held now were worth over the chosen range. */
    fun portfolio(held: Flow<HeldNow?>): RangedChart<StatsSeries> = Reader(
        inputs = held,
        request = { it.owner to it.asked },
        saved = { (_, ids), range -> repository.savedPrices(ids, range) },
        read = { (_, ids), range ->
            // An absent token means a failed read. Keep the last complete set and retry soon.
            repository.prices(ids, range).takeIf { it.keys.containsAll(ids) }
        },
        value = ::valueOf,
        drawable = StatsSeries::isDrawable,
        rangeKey = "stats_range_home",
    )

    /** One token's market. [price] is the price its page shows, which the line ends at. */
    fun token(tokenId: String, price: Flow<Double?>): RangedChart<TokenMarket> = Reader(
        inputs = price.map { it?.takeIf { value -> value.isFinite() && value > 0 } }.distinctUntilChanged(),
        request = { tokenId to emptyList() },
        saved = { _, range -> tokenReading(tokenId, range, saved = true) },
        read = { _, range -> tokenReading(tokenId, range, saved = false) },
        value = { now, _, reading -> marketOf(now, reading) },
        drawable = { it.line.isDrawable },
        rangeKey = "stats_range_token",
    )

    private suspend fun tokenReading(id: String, range: StatsRange, saved: Boolean): TokenReading? {
        val ids = listOf(id)
        suspend fun series(period: StatsRange) = if (saved) {
            repository.savedPrices(ids, period)[id]
        } else {
            repository.prices(ids, period)[id]
        }

        val line = series(range) ?: return null
        // The day line and the low, high and volume underneath must describe the same snapshot.
        val day = if (range == StatsRange.DAY) line else series(StatsRange.DAY)
        return TokenReading(line, day, if (saved) liquidity[id] else liquidityOf(id))
    }

    /** The last one known stands while a new one cannot be read. */
    private suspend fun liquidityOf(id: String): Double? {
        manager.getTokensLiquidity(listOf(id)).firstOrNull { it.first == id }?.second
            ?.takeIf { it.isFinite() && it > 0 }?.let { liquidity[id] = it }
        return liquidity[id]
    }

    /** Null when one of the asked tokens could not be read: a flat line in its place would be made up. */
    private fun valueOf(held: HeldNow, range: StatsRange, histories: Map<String, PriceSeries>): StatsSeries? {
        if (held.asked.any { it !in histories }) return null
        return PortfolioValueSeries.of(
            held.tokens.map { it.copy(history = histories[it.tokenId]?.line) }, held.total, range, repository.now(),
        )
    }

    private class TokenReading(val line: PriceSeries, val day: PriceSeries?, val liquidity: Double?)

    private fun marketOf(price: Double, reading: TokenReading): TokenMarket {
        val now = repository.now()
        val history = reading.line.line
        // The newest bucket is still running: its last price is older than the one the page shows.
        val points = history.points.filter { it.at < now }
        return TokenMarket(
            price = price,
            line = if (points.isEmpty()) StatsSeries.EMPTY else StatsSeries(points + StatsPoint(now, price), history.holeSeconds),
            lowDay = reading.day?.low?.let { minOf(it, price) },
            highDay = reading.day?.high?.let { maxOf(it, price) },
            volumeDayUsd = reading.day?.volumeUsd,
            liquidityUsd = reading.liquidity,
        )
    }

    /**
     * [K] is what changes all the time (a total, a price), [D] what is read for the [request] made
     * out of it. A read goes on while [K] ticks, and is only dropped for another request or range.
     */
    private inner class Reader<K : Any, D : Any, T : Any>(
        private val inputs: Flow<K?>,
        private val request: (K) -> Pair<String, List<String>>,
        private val saved: suspend (Pair<String, List<String>>, StatsRange) -> D?,
        private val read: suspend (Pair<String, List<String>>, StatsRange) -> D?,
        private val value: (K, StatsRange, D) -> T?,
        private val drawable: (T) -> Boolean,
        private val rangeKey: String,
    ) : RangedChart<T> {
        private val chosen = MutableStateFlow<StatsRange?>(null)

        /** A range the owner picked whose line has not been seen yet. Only a range that has one is remembered. */
        @Volatile private var picked: StatsRange? = null

        override fun choose(range: StatsRange) {
            picked = range
            chosen.value = range
        }

        private inner class Answer(val request: Pair<String, List<String>>, val range: StatsRange, val data: D?, val settled: Boolean)

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun answers(requests: Flow<Pair<String, List<String>>?>): Flow<Answer?> = combine(
            requests.distinctUntilChanged(), chosen.filterNotNull(), ::Pair,
        ).transformLatest { (request, range) ->
            if (request == null) {
                emit(null)
                return@transformLatest
            }
            var data = saved(request, range)
            emit(Answer(request, range, data, settled = false))
            while (true) {
                val fresh = read(request, range)
                data = fresh ?: data
                emit(Answer(request, range, data, settled = true))
                delay(if (fresh == null) AFTER_FAILURE_MILLIS else range.freshMillis + REREAD_SLACK_MILLIS)
            }
        }

        override val stats: Flow<RangedStats<T>?> = flow {
            if (chosen.value == null) {
                chosen.compareAndSet(null, StatsRange.fromKey(preferences.getString(rangeKey)) ?: StatsRange.DAY)
            }
            var last: RangedStats<T>? = null
            var owner: String? = null
            // Collect the input once. Replaying its request also covers a synchronous first emission.
            val requests = MutableSharedFlow<Pair<String, List<String>>?>(replay = 1)
            val frames = inputs.map { input ->
                val asked = input?.let(request)
                requests.emit(asked)
                input to asked
            }
            emitAll(
                combine(frames, answers(requests)) { (input, asked), answer ->
                    if (asked == null || asked.first != owner) last = null
                    owner = asked?.first
                    if (input == null) return@combine null
                    val current = answer?.takeIf { it.request == asked }
                    val range = current?.range ?: chosen.value ?: StatsRange.DAY
                    val now = current?.data?.let { value(input, range, it) }
                    val before = last
                    when {
                        now != null && drawable(now) -> {
                            if (picked == range) {
                                picked = null
                                preferences.putString(rangeKey, range.key)
                            }
                            RangedStats(range, range, now).also { last = it }
                        }
                        current?.settled != true -> RangedStats(range, before?.shown ?: range, before?.value)
                        // Not to be had: the control goes back to the line that is there.
                        before != null -> {
                            chosen.compareAndSet(range, before.shown)
                            before
                        }
                        // Nothing was traded in so short a time. A longer one may have a line.
                        now != null && range != StatsRange.entries.last() -> {
                            chosen.compareAndSet(range, StatsRange.entries[range.ordinal + 1])
                            RangedStats(range, range, null)
                        }
                        else -> now?.let { RangedStats(range, range, it) }
                    }
                }.distinctUntilChanged()
            )
        }
    }

    private companion object {
        const val REREAD_SLACK_MILLIS = 1_000L
        const val AFTER_FAILURE_MILLIS = 60_000L
    }
}

/** A chart that is kept up to date for as long as [stats] is collected. */
interface RangedChart<out T : Any> {
    /**
     * The saved answer at once, then a fresh one, and another whenever that is no longer fresh.
     * While a newly chosen range is read the line before it stays. Null: there is nothing to show.
     */
    val stats: Flow<RangedStats<T>?>

    fun choose(range: StatsRange)
}
