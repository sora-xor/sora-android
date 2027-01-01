package jp.co.soramitsu.feature_blockexplorer_api.stats

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.File
import java.math.BigDecimal
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkHistory
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkPoint
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerPricePoint
import jp.co.soramitsu.feature_blockexplorer_api.data.PiIndexerClock
import jp.co.soramitsu.feature_blockexplorer_api.data.PiStatsBucket
import jp.co.soramitsu.feature_blockexplorer_api.data.PolkaswapIndexerClient
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MarketStatsRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private var nowMillis = 1_798_208_000_000L
    private val client = mockk<PolkaswapIndexerClient>()
    private val directory by lazy { File(folder.root, "stats") }

    private fun repository(cache: File = directory) = MarketStatsRepository(
        client, MarketStatsStore(cache) { nowMillis }, PiIndexerClock(), { nowMillis }, EmptyCoroutineContext,
    )

    private fun points(count: Int = 5, price: Double = 2.0) = List(count) {
        val at = nowMillis / 1_000 - (count - it) * 3_600L
        IndexerPricePoint(at, price, price / 2, price * 2, 1.5)
    }

    private fun answers(vararg priced: String) {
        coEvery { client.getPriceHistory(any(), any(), any(), any()) } answers {
            firstArg<List<String>>().associateWith { if (it in priced) points() else emptyList() }
        }
    }

    @Test
    fun `a fresh answer is not asked for again and an old one is`() = runTest {
        answers("xor")
        val repository = repository()
        assertThat(repository.savedPrices(listOf("xor"), StatsRange.DAY)).isEmpty()
        val read = repository.prices(listOf("xor", "none", "xor"), StatsRange.DAY)
        assertThat(read.getValue("xor").line.points).hasSize(5)
        assertThat(read.getValue("xor").volumeUsd).isEqualTo(7.5)
        assertThat(read.getValue("none").line.points).isEmpty()
        nowMillis += 5 * 60_000
        repository.prices(listOf("xor"), StatsRange.DAY)
        coVerify(exactly = 1) { client.getPriceHistory(listOf("xor", "none"), PiStatsBucket.HOUR, any(), true) }
        nowMillis += 1
        repository.prices(listOf("xor"), StatsRange.DAY)
        coVerify(exactly = 1) { client.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, any(), true) }
        // Volumes are only wanted for one day; a year is read by day.
        repository.prices(listOf("xor"), StatsRange.YEAR)
        coVerify(exactly = 1) { client.getPriceHistory(listOf("xor"), PiStatsBucket.DAY, any(), false) }
    }

    @Test
    fun `price charts keep their original cache filenames across restarts`() = runTest {
        answers("xor")
        val ids = listOf("xor")
        val fresh = repository().prices(ids, StatsRange.MONTH)

        // The original %02x formatter kept the leading zero in the digest of "xor 30D".
        assertThat(directory.listFiles()!!.single().name)
            .isEqualTo("0fca51aefa51c940d5672b5736112403b7054cc364c6936b8c96c68dd337937a.json")
        assertThat(repository().savedPrices(ids, StatsRange.MONTH)).isEqualTo(fresh)
    }

    @Test
    fun `a batch of charts scans the directory once and reads each timestamp once`() = runTest {
        var scans = 0
        var timestamps = 0
        val cache = object : File(directory.path) {
            override fun listFiles(): Array<File> {
                scans++
                return super.listFiles().orEmpty().map { file ->
                    object : File(file.path) {
                        override fun lastModified(): Long {
                            timestamps++
                            return super.lastModified()
                        }
                    }
                }.toTypedArray()
            }
        }
        nowMillis = System.currentTimeMillis()
        cache.mkdirs()
        repeat(96) { File(cache, "saved-$it.json").writeText("{}") }
        val ids = List(32) { "token-$it" }
        answers(*ids.toTypedArray())
        val fresh = repository(cache).prices(ids, StatsRange.DAY)

        assertThat(fresh).hasSize(ids.size)
        assertThat(repository().savedPrices(ids, StatsRange.DAY)).isEqualTo(fresh)
        assertThat(scans to timestamps).isEqualTo(1 to 128)
    }

    @Test
    fun `eviction caps published charts and leaves a concurrent temporary write alone`() = runTest {
        nowMillis = System.currentTimeMillis()
        directory.mkdirs()
        fun oldFile(name: String, ageHours: Int) = File(directory, name).apply {
            writeText("{}")
            check(setLastModified(nowMillis - ageHours * 3_600_000L))
        }
        val writing = oldFile("part123.tmp", 2)
        val abandoned = oldFile("part456.tmp", 25)
        val expired = oldFile("expired.json", 25)
        repeat(128) { oldFile("saved-$it.json", 1) }
        answers("xor", "val")
        val ids = listOf("xor", "val")
        val fresh = repository().prices(ids, StatsRange.DAY)

        assertThat(writing.exists()).isTrue()
        assertThat(abandoned.exists()).isFalse()
        assertThat(expired.exists()).isFalse()
        assertThat(directory.listFiles()!!.count { it.extension == "json" }).isEqualTo(128)
        assertThat(repository().savedPrices(ids, StatsRange.DAY)).isEqualTo(fresh)
    }

    @Test
    fun `a failed replacement never deletes the destination`() {
        nowMillis = System.currentTimeMillis()
        val store = MarketStatsStore(directory) { nowMillis }
        // A directory at the target path makes renameTo fail on the local filesystem.
        val target = File(directory, "network.json")
        check(target.mkdirs())
        val expired = File(directory, "expired.json")
        expired.writeText("{}")
        check(expired.setLastModified(nowMillis - 25 * 3_600_000L))
        store.saveNetwork(NetworkStats(BigDecimal.ONE, null, null, emptyList(), nowMillis))
        assertThat(target.isDirectory).isTrue()
        assertThat(directory.listFiles()!!.toList()).containsExactly(target)
    }

    @Test
    fun `a clock rollback invalidates future charts and network figures in memory as on disk`() = runTest {
        nowMillis = System.currentTimeMillis()
        answers("xor")
        val ids = listOf("xor")
        val read = repository()
        read.prices(ids, StatsRange.DAY)
        val stats = NetworkStats(BigDecimal.ONE, null, null, emptyList(), nowMillis)
        MarketStatsStore(directory) { nowMillis }.saveNetwork(stats)
        assertThat(read.savedNetwork()).isEqualTo(stats)
        nowMillis -= 120_000
        assertThat(read.savedPrices(ids, StatsRange.DAY)).isEmpty()
        assertThat(read.savedNetwork()).isNull()
    }

    @Test
    fun `a response larger than the cache keeps every requested token in memory and bounds disk use`() = runTest {
        nowMillis = System.currentTimeMillis()
        val ids = List(130) { "token-$it" }
        answers(*ids.toTypedArray())
        val read = repository()
        val fresh = read.prices(ids, StatsRange.DAY)
        assertThat(fresh).hasSize(ids.size)
        assertThat(read.savedPrices(ids, StatsRange.DAY)).isEqualTo(fresh)
        assertThat(directory.listFiles()!!.size).isEqualTo(128)
        assertThat(repository().savedPrices(ids, StatsRange.DAY)).hasSize(128)
    }

    @Test
    fun `the last good answer is there after a restart and while the indexer refuses, for a day`() = runTest {
        answers("xor")
        val first = repository().prices(listOf("xor"), StatsRange.WEEK)
        coEvery { client.getPriceHistory(any(), any(), any(), any()) } throws IllegalStateException("PI_INDEXER_NOT_READY")
        nowMillis += 23 * 60 * 60_000L
        val restarted = repository()
        assertThat(restarted.savedPrices(listOf("xor"), StatsRange.WEEK)).isEqualTo(first)
        assertThat(restarted.prices(listOf("xor", "val"), StatsRange.WEEK)).isEqualTo(first)
        nowMillis += 2 * 60 * 60_000L
        assertThat(restarted.prices(listOf("xor"), StatsRange.WEEK)).isEmpty()
        assertThat(repository().savedPrices(listOf("xor"), StatsRange.WEEK)).isEmpty()
    }

    @Test
    fun `cancelling is not taken for a failure`() {
        coEvery { client.getPriceHistory(any(), any(), any(), any()) } throws CancellationException("left")
        assertThrows(CancellationException::class.java) {
            runTest { repository().prices(listOf("xor"), StatsRange.DAY) }
        }
    }

    @Test
    fun `two screens asking at once share one answer`() = runTest {
        coEvery { client.getPriceHistory(any(), any(), any(), any()) } coAnswers {
            delay(100); mapOf("xor" to points())
        }
        val repository = repository()
        List(3) { async { repository.prices(listOf("xor"), StatsRange.DAY) } }.awaitAll()
            .forEach { assertThat(it).hasSize(1) }
        coVerify(exactly = 1) { client.getPriceHistory(any(), any(), any(), any()) }
    }

    @Test
    fun `damaged and foreign files are refused and deleted`() = runTest {
        answers("xor")
        repository().prices(listOf("xor"), StatsRange.DAY)
        val file = directory.listFiles()!!.single()
        val good = file.readText()
        listOf("", "{", "[]", good.replace("\"version\":1", "\"version\":2"), good.replace("\"xor\"", "\"val\""),
            good.replace("\"24H\"", "\"7D\""), good.replace("2.0", "-2.0"), good.replace("\"at\":[", "\"at\":[9,"),
        ).forEach { bad ->
            file.writeText(bad)
            assertThat(repository().savedPrices(listOf("xor"), StatsRange.DAY)).isEmpty()
            if (bad.isNotEmpty()) assertThat(file.exists()).isFalse()
        }
        file.writeText(good)
        assertThat(repository().savedPrices(listOf("xor"), StatsRange.DAY)).hasSize(1)
        assertThat(good).doesNotContain("cn")
    }

    @Test
    fun `network figures are kept five minutes, survive a restart and stand in while offline`() = runTest {
        val hour = nowMillis / 1_000 / 3_600 * 3_600
        val day = nowMillis / 1_000 / 86_400 * 86_400
        fun point(start: Long) = IndexerNetworkPoint(start, start + 5, 2, null, BigDecimal("80000.5"), BigDecimal("1.25"), 0, 0)
        val history = IndexerNetworkHistory(days = (0L..30).map { point(day - it * 86_400) }, hours = (0L..24).map { point(hour - it * 3_600) })
        coEvery { client.getNetworkHistory() } returns history
        val repository = repository()
        assertThat(repository.savedNetwork()).isNull()
        val read = repository.network()!!
        assertThat(read.transactionsDay).isEqualTo(48)
        repository.network()
        coVerify(exactly = 1) { client.getNetworkHistory() }
        assertThat(repository().savedNetwork()).isEqualTo(read)

        nowMillis += 6 * 60_000
        coEvery { client.getNetworkHistory() } throws IllegalStateException("PI_INDEXER_NOT_READY")
        assertThat(repository().network()).isEqualTo(read)
        coEvery { client.getNetworkHistory() } returns IndexerNetworkHistory(emptyList(), emptyList())
        assertThat(repository.network()).isEqualTo(read)
        nowMillis += 25 * 60 * 60_000L
        assertThat(repository().network()).isNull()
    }
}
