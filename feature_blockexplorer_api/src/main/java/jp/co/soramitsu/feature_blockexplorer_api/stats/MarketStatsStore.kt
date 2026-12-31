package jp.co.soramitsu.feature_blockexplorer_api.stats

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.logger.WalletDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The last good price histories and network figures, so a chart is there at once and without a
 * connection. Public market data only: no address and no amount. Files older than a day, of
 * another shape or damaged are no use and are deleted.
 */
@Singleton
class MarketStatsStore internal constructor(
    private val directory: File,
    private val clock: () -> Long,
) {
    @Inject
    constructor(@ApplicationContext context: Context) :
        this(File(context.noBackupFilesDir, DIRECTORY), System::currentTimeMillis)

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class SavedPrices(
        val version: Int,
        val token: String,
        val range: String,
        val readAt: Long,
        val at: List<Long>,
        val price: List<Double>,
        val low: Double? = null,
        val high: Double? = null,
        val volume: Double? = null,
    )

    @Serializable
    private class SavedNetwork(
        val version: Int,
        val readAt: Long,
        val liquidity: String? = null,
        val volume: String? = null,
        val transactions: Long? = null,
        val dayStart: List<Long>,
        val dayVolume: List<Double?>,
    )

    fun loadPrices(token: String, range: StatsRange): PriceSeries? =
        load(priceFile(token, range), SavedPrices.serializer()) { saved ->
            if (
                saved.version != VERSION || saved.token != token || saved.range != range.key ||
                !isCurrent(saved.readAt) || saved.at.size != saved.price.size ||
                saved.at.zipWithNext().any { (a, b) -> a >= b } ||
                saved.price.any { !it.isFinite() || it <= 0 }
            ) {
                return@load null
            }
            PriceSeries(
                line = StatsSeries(
                    saved.at.zip(saved.price, ::StatsPoint),
                    StatsSeries.holeSeconds(range.bucket),
                ),
                low = saved.low,
                high = saved.high,
                volumeUsd = saved.volume,
                readAtMillis = saved.readAt,
            )
        }

    fun savePrices(token: String, range: StatsRange, series: PriceSeries) =
        savePrices(range, mapOf(token to series))

    /** Prune once per response, in bounded batches when it exceeds the entire cache. */
    internal fun savePrices(range: StatsRange, prices: Map<String, PriceSeries>) {
        prices.entries.forEachIndexed { index, (token, series) ->
            save(
                priceFile(token, range),
                SavedPrices.serializer(),
                SavedPrices(
                    version = VERSION,
                    token = token,
                    range = range.key,
                    readAt = series.readAtMillis,
                    at = series.line.points.map(StatsPoint::at),
                    price = series.line.points.map(StatsPoint::value),
                    low = series.low,
                    high = series.high,
                    volume = series.volumeUsd,
                ),
                pruneAfter = index + 1 == prices.size || (index + 1) % MAX_FILES == 0,
            )
        }
    }

    fun loadNetwork(): NetworkStats? = load(File(directory, NETWORK_FILE), SavedNetwork.serializer()) { saved ->
        if (saved.version != VERSION || !isCurrent(saved.readAt) || saved.dayStart.size != saved.dayVolume.size) {
            return@load null
        }
        NetworkStats(
            liquidityUsd = saved.liquidity?.let(::BigDecimal),
            volumeDayUsd = saved.volume?.let(::BigDecimal),
            transactionsDay = saved.transactions,
            days = saved.dayStart.zip(saved.dayVolume) { start, volume ->
                NetworkDay(start, volume, running = start == saved.dayStart.last())
            },
            readAtMillis = saved.readAt,
        )
    }

    fun saveNetwork(stats: NetworkStats) = save(
        File(directory, NETWORK_FILE),
        SavedNetwork.serializer(),
        SavedNetwork(
            version = VERSION,
            readAt = stats.readAtMillis,
            liquidity = stats.liquidityUsd?.toPlainString(),
            volume = stats.volumeDayUsd?.toPlainString(),
            transactions = stats.transactionsDay,
            dayStart = stats.days.map(NetworkDay::startsAt),
            dayVolume = stats.days.map(NetworkDay::volumeUsd),
        ),
    )

    /** Also refuses a time from the future: the phone's clock was set back since. */
    internal fun isCurrent(readAt: Long): Boolean = clock() - readAt in -CLOCK_SLACK_MILLIS..MAX_AGE_MILLIS

    @Synchronized
    private fun <W, R> load(file: File, serializer: KSerializer<W>, map: (W) -> R?): R? {
        val length = file.length()
        if (length == 0L) return null
        val value = try {
            if (length > MAX_FILE_BYTES) null else map(json.decodeFromString(serializer, file.readText()))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (value == null) file.delete()
        return value
    }

    private fun <W> save(file: File, serializer: KSerializer<W>, value: W, pruneAfter: Boolean = true) {
        bestEffort {
            directory.mkdirs()
            val part = File.createTempFile("part", null, directory)
            var published = false
            try {
                part.writeText(json.encodeToString(serializer, value))
                // A reader deleting a damaged file or a concurrent prune must not delete its replacement.
                published = synchronized(this) { part.renameTo(file) }
            } finally {
                if (!published) part.delete()
            }
        }
        // Earlier writes in this batch still count if the final write failed.
        if (pruneAfter) bestEffort { prune() }
    }

    private inline fun bestEffort(action: () -> Unit) {
        try {
            action()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Without the file the next start only has to ask again.
            WalletDiagnostics.recordException(error)
        }
    }

    @Synchronized
    private fun prune() {
        val now = clock()
        val files = directory.listFiles().orEmpty().mapNotNull { file ->
            val modified = file.lastModified()
            when {
                now - modified > MAX_AGE_MILLIS -> {
                    file.delete()
                    null
                }
                // A writer in another range may still be filling its temporary file.
                !file.name.endsWith(".json") -> null
                else -> file to modified
            }
        }
        if (files.size > MAX_FILES) {
            files.sortedByDescending { it.second }.drop(MAX_FILES).forEach { it.first.delete() }
        }
    }

    private fun priceFile(token: String, range: StatsRange): File {
        val name = MessageDigest.getInstance("SHA-256").digest("$token ${range.key}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$name.json")
    }

    private companion object {
        const val DIRECTORY = "market-stats-v1"
        const val NETWORK_FILE = "network.json"
        const val VERSION = 1
        const val MAX_FILES = 128
        const val MAX_FILE_BYTES = 256L * 1_024
        const val MAX_AGE_MILLIS = 24L * 60 * 60 * 1_000
        const val CLOCK_SLACK_MILLIS = 60_000L
    }
}
