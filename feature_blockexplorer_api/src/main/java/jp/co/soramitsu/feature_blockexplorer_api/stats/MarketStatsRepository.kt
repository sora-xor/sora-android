package jp.co.soramitsu.feature_blockexplorer_api.stats

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.feature_blockexplorer_api.data.PiIndexerClock
import jp.co.soramitsu.feature_blockexplorer_api.data.PolkaswapIndexerClient
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Price histories and network figures for the charts. For showing only: nothing that builds,
 * signs, limits or authorizes a transaction may read them.
 *
 * [savedPrices] and [savedNetwork] answer from the phone at once; [prices] and [network] ask the
 * indexer when the saved answer is no longer fresh, and fall back to it when the indexer cannot
 * be reached or does not certify its statistics.
 */
@Singleton
class MarketStatsRepository internal constructor(
    private val client: PolkaswapIndexerClient,
    private val store: MarketStatsStore,
    private val indexerClock: PiIndexerClock,
    private val clock: () -> Long,
    private val io: CoroutineContext,
) {
    @Inject
    constructor(client: PolkaswapIndexerClient, store: MarketStatsStore, indexerClock: PiIndexerClock) :
        this(client, store, indexerClock, System::currentTimeMillis, Dispatchers.IO)

    private data class Key(val token: String, val range: StatsRange)

    private val prices = ConcurrentHashMap<Key, PriceSeries>()
    private val lines = StatsRange.entries.associateWith { Mutex() }

    @Volatile
    private var network: NetworkStats? = null
    private val networkLine = Mutex()

    /** What is on the phone, up to a day old. Tokens without a saved answer are left out. */
    suspend fun savedPrices(tokens: Collection<String>, range: StatsRange): Map<String, PriceSeries> =
        withContext(io) {
            tokens.distinct().mapNotNull { token -> saved(Key(token, range))?.let { token to it } }.toMap()
        }

    /**
     * The histories of [tokens]. One that has none answers with an empty line; one that could not
     * be read at all, now or in the last day, is left out.
     */
    suspend fun prices(tokens: Collection<String>, range: StatsRange): Map<String, PriceSeries> =
        withContext(io) {
            val ids = tokens.distinct()
            // One question at a time for a range: two screens asking together share the answer.
            lines.getValue(range).withLock {
                val stale = ids.filterNot { token -> saved(Key(token, range))?.isFresh(range) == true }
                if (stale.isNotEmpty()) {
                    try {
                        ask(stale, range)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Not reached, not certified or not readable: the saved answer stands.
                    }
                }
            }
            ids.mapNotNull { token -> saved(Key(token, range))?.let { token to it } }.toMap()
        }

    /** The indexer's time, in seconds: what charts end at. */
    fun now(): Long = indexerNow()

    private suspend fun ask(tokens: List<String>, range: StatsRange) {
        val now = indexerNow()
        val answer = client.getPriceHistory(
            assetIds = tokens,
            bucket = range.bucket,
            windows = range.windows(now),
            withVolume = range == StatsRange.DAY,
        )
        val readAt = clock()
        val asOf = indexerClock.indexerEpochSeconds(readAt / 1_000)
        val received = tokens.associateWith { token ->
            PriceSeries.of(answer[token].orEmpty(), range, asOf, readAt)
        }
        received.forEach { (token, series) -> prices[Key(token, range)] = series }
        store.savePrices(range, received)
    }

    suspend fun savedNetwork(): NetworkStats? = withContext(io) {
        network?.takeIf { store.isCurrent(it.readAtMillis) } ?: store.loadNetwork()?.also { network = it }
    }

    suspend fun network(): NetworkStats? = withContext(io) {
        networkLine.withLock {
            val known = savedNetwork()
            if (known != null && clock() - known.readAtMillis in 0..NETWORK_FRESH_MILLIS) return@withLock known
            try {
                val history = client.getNetworkHistory()
                NetworkStats.of(history, indexerNow(), clock()).takeUnless(NetworkStats::isEmpty)
                    ?.also {
                        network = it
                        store.saveNetwork(it)
                    } ?: known
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                known
            }
        }
    }

    private fun saved(key: Key): PriceSeries? =
        prices[key]?.takeIf { store.isCurrent(it.readAtMillis) }
            ?: store.loadPrices(key.token, key.range)?.also { prices[key] = it }

    private fun PriceSeries.isFresh(range: StatsRange) = clock() - readAtMillis in 0..range.freshMillis

    /** A phone whose clock is wrong still asks for the right hours. */
    private fun indexerNow(): Long = indexerClock.indexerEpochSeconds(clock() / 1_000)

    private companion object {
        const val NETWORK_FRESH_MILLIS = 5L * 60 * 1_000
    }
}
