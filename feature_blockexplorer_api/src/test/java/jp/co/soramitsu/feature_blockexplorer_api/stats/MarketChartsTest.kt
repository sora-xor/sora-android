package jp.co.soramitsu.feature_blockexplorer_api.stats

import com.google.common.truth.Truth.assertThat
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MarketChartsTest {
    private val now = 1_798_208_000L
    private val repository = mockk<MarketStatsRepository>()
    private val manager = mockk<BlockExplorerManager>()
    private val preferences = mockk<SoraPreferences>()
    private val charts = MarketCharts(repository, manager, preferences)

    private val saved = mutableMapOf<StatsRange, Map<String, PriceSeries>>()
    private val live = mutableMapOf<StatsRange, Map<String, PriceSeries>>()

    private fun series(price: Double, range: StatsRange = StatsRange.DAY) = PriceSeries(
        StatsSeries(List(5) { StatsPoint(now - (5 - it) * range.bucket.seconds, price) }, range.bucket.seconds * 3), price / 2, price * 2, 9.0, 1,
    )

    private fun held(owner: String = "wallet", total: Double = 30.0, vararg tokens: String = arrayOf("xor")) =
        HeldNow(owner, tokens.map { HeldToken(it, 10.0, 3.0, null) }, total)

    @Before
    fun setUp() {
        every { repository.now() } returns now
        coEvery { preferences.getString(any()) } returns ""
        coEvery { preferences.putString(any(), any()) } just Runs
        coEvery { repository.savedPrices(any(), any()) } answers {
            saved[secondArg()].orEmpty().filterKeys { it in firstArg<Collection<String>>() }
        }
        coEvery { repository.prices(any(), any()) } coAnswers {
            delay(100)
            val range = secondArg<StatsRange>()
            (saved[range].orEmpty() + live[range].orEmpty().also { saved[range] = saved[range].orEmpty() + it })
                .filterKeys { it in firstArg<Collection<String>>() }
        }
        coEvery { manager.getTokensLiquidity(any()) } returns emptyList()
    }

    private fun <T> TestScope.collect(flow: Flow<T>): List<T> = mutableListOf<T>().also { seen ->
        backgroundScope.launch { flow.collect { seen += it } }
        runCurrent()
    }

    @Test
    fun `the saved line is there at once and the fresh one follows`() = runTest {
        saved[StatsRange.DAY] = mapOf("xor" to series(1.0))
        live[StatsRange.DAY] = mapOf("xor" to series(2.0))
        val seen = collect(charts.portfolio(MutableStateFlow(held())).stats)
        assertThat(seen.last().start()).isEqualTo(10.0)
        advanceTimeBy(101)
        assertThat(seen.last().start()).isEqualTo(20.0)
        assertThat(seen.last()!!.value!!.points.last()).isEqualTo(StatsPoint(now, 30.0))
        // And again when it is no longer fresh, for as long as somebody looks.
        advanceTimeBy(StatsRange.DAY.freshMillis + 1_200)
        coVerify(exactly = 2) { repository.prices(listOf("xor"), StatsRange.DAY) }
    }

    @Test
    fun `a new range keeps the old line until its own has come`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        live[StatsRange.MONTH] = mapOf("xor" to series(4.0, StatsRange.MONTH))
        val chart = charts.portfolio(MutableStateFlow(held()))
        val seen = collect(chart.stats)
        // The place is kept while the first read runs.
        assertThat(seen.last()).isEqualTo(RangedStats(StatsRange.DAY, StatsRange.DAY, null))
        assertThat(seen.last()!!.isWaiting).isTrue()
        advanceTimeBy(101)
        val day = seen.last()!!
        chart.choose(StatsRange.MONTH)
        runCurrent()
        assertThat(seen.last()).isEqualTo(RangedStats(StatsRange.MONTH, StatsRange.DAY, day.value))
        assertThat(seen.last()!!.isWaiting).isTrue()
        coVerify(exactly = 0) { preferences.putString(any(), any()) }
        advanceTimeBy(101)
        assertThat(seen.last()!!.shown).isEqualTo(StatsRange.MONTH)
        assertThat(seen.last().start()).isEqualTo(40.0)
        coVerify { preferences.putString("stats_range_home", "30D") }
        assertThat(seen.dropWhile { it?.value == null }.map { it?.value }).doesNotContain(null)
    }

    @Test
    fun `the control goes back when the chosen range cannot be had, and nothing is remembered`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val chart = charts.portfolio(MutableStateFlow(held()))
        val seen = collect(chart.stats)
        advanceTimeBy(101)
        chart.choose(StatsRange.YEAR)
        advanceTimeBy(250)
        assertThat(seen.last()!!.chosen).isEqualTo(StatsRange.DAY)
        assertThat(seen.last()!!.value!!.isDrawable).isTrue()
        coVerify(exactly = 0) { preferences.putString(any(), any()) }
        // It can be asked for again.
        live[StatsRange.YEAR] = mapOf("xor" to series(5.0, StatsRange.YEAR))
        chart.choose(StatsRange.YEAR)
        advanceTimeBy(101)
        assertThat(seen.last()!!.shown).isEqualTo(StatsRange.YEAR)
    }

    @Test
    fun `the remembered range is the first one`() = runTest {
        coEvery { preferences.getString("stats_range_home") } returns "7D"
        live[StatsRange.WEEK] = mapOf("xor" to series(1.0))
        val seen = collect(charts.portfolio(MutableStateFlow(held())).stats)
        advanceTimeBy(101)
        assertThat(seen.last()!!.shown).isEqualTo(StatsRange.WEEK)
        coVerify(exactly = 0) { repository.prices(any(), StatsRange.DAY) }
    }

    @Test
    fun `a total that ticks while the read runs does not start it again`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val input = MutableStateFlow<HeldNow?>(held())
        val seen = collect(charts.portfolio(input).stats)
        repeat(9) {
            advanceTimeBy(20)
            input.value = held(total = 30.0 + it)
        }
        advanceTimeBy(1)
        assertThat(seen.last()!!.value!!.points.last().value).isEqualTo(38.0)
        coVerify(exactly = 1) { repository.prices(any(), any()) }
    }

    @Test
    fun `a line follows its owner's numbers and never another owner's`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val input = MutableStateFlow<HeldNow?>(held())
        val seen = collect(charts.portfolio(input).stats)
        advanceTimeBy(101)
        input.value = held(total = 31.0)
        runCurrent()
        assertThat(seen.last()!!.value!!.points.last().value).isEqualTo(31.0)
        // A token never read before: the line stays while it is read.
        live[StatsRange.DAY] = live.getValue(StatsRange.DAY) + ("val" to series(2.0))
        input.value = held(total = 60.0, tokens = arrayOf("xor", "val"))
        runCurrent()
        assertThat(seen.last()!!.value!!.points.last().value).isEqualTo(31.0)
        advanceTimeBy(101)
        assertThat(seen.last()!!.value!!.points.last().value).isEqualTo(60.0)

        input.value = held(owner = "another", tokens = arrayOf("pswap"))
        runCurrent()
        assertThat(seen.last()!!.value).isNull()
        advanceTimeBy(101)
        assertThat(seen.last()).isNull()
        input.value = null
        runCurrent()
        assertThat(seen.last()).isNull()
    }

    @Test
    fun `no line is made up when one of the tokens could not be read`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val seen = collect(charts.portfolio(MutableStateFlow(held(total = 60.0, tokens = arrayOf("xor", "val")))).stats)
        advanceTimeBy(500)
        assertThat(seen.mapNotNull { it?.value }).isEmpty()
        assertThat(seen.last()).isNull()
        // It is asked for again a minute later. One that is known to have no history lies flat at today's price.
        live[StatsRange.DAY] = mapOf("xor" to series(1.0), "val" to PriceSeries(StatsSeries.EMPTY, null, null, null, 1))
        advanceTimeBy(60_200)
        assertThat(seen.last().start()).isEqualTo(40.0)
    }

    @Test
    fun `day line and day figures use one saved and one fresh snapshot`() = runTest {
        val ids = listOf("xor")
        val first = series(2.0).copy(volumeUsd = 15.0)
        val next = series(4.0).copy(volumeUsd = 32.0)
        coEvery { repository.savedPrices(ids, StatsRange.DAY) } returnsMany listOf(
            mapOf("xor" to first), mapOf("xor" to series(99.0)),
        )
        coEvery { repository.prices(ids, StatsRange.DAY) } coAnswers {
            delay(100)
            mapOf("xor" to next)
        }
        val seen = collect(charts.token("xor", MutableStateFlow(3.0)).stats)
        val savedMarket = seen.last()!!.value!!
        assertThat(savedMarket.line.points.first().value).isEqualTo(2.0)
        assertThat(listOf(savedMarket.lowDay, savedMarket.highDay, savedMarket.volumeDayUsd))
            .containsExactly(1.0, 4.0, 15.0).inOrder()
        advanceTimeBy(101)
        val fresh = seen.last()!!.value!!
        assertThat(fresh.line.points.first().value).isEqualTo(4.0)
        assertThat(listOf(fresh.lowDay, fresh.highDay, fresh.volumeDayUsd)).containsExactly(2.0, 8.0, 32.0).inOrder()
        coVerify(exactly = 1) { repository.savedPrices(ids, StatsRange.DAY) }
        coVerify(exactly = 1) { repository.prices(ids, StatsRange.DAY) }
        coVerify(exactly = 1) { manager.getTokensLiquidity(ids) }
    }

    @Test
    fun `a single price subscription follows ticks and stops with its chart`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val price = MutableStateFlow<Double?>(3.0)
        val chart = charts.token("xor", price)
        val seen = mutableListOf<RangedStats<TokenMarket>?>()
        val job = backgroundScope.launch { chart.stats.collect { seen += it } }
        runCurrent()
        assertThat(price.subscriptionCount.value).isEqualTo(1)
        price.value = 5.0
        advanceTimeBy(101)
        assertThat(seen.last()!!.value!!.line.points.last()).isEqualTo(StatsPoint(now, 5.0))
        price.value = 7.0
        runCurrent()
        assertThat(seen.last()!!.value!!.price).isEqualTo(7.0)
        coVerify(exactly = 1) { repository.prices(any(), any()) }
        job.cancel()
        runCurrent()
        assertThat(price.subscriptionCount.value).isEqualTo(0)
        advanceTimeBy(StatsRange.DAY.freshMillis + 1_500)
        coVerify(exactly = 1) { repository.prices(any(), any()) }
    }

    @Test
    fun `a cold portfolio source supplies both the owner and the requested tokens once`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        var subscriptions = 0
        val input = flow {
            subscriptions++
            emit(held(owner = "wallet-$subscriptions"))
            awaitCancellation()
        }
        val seen = collect(charts.portfolio(input).stats)
        advanceTimeBy(101)
        assertThat(subscriptions).isEqualTo(1)
        assertThat(seen.last().start()).isEqualTo(10.0)
    }

    @Test
    fun `invalid prices cancel the pending read and recover on the next valid quote`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        val price = MutableStateFlow<Double?>(2.0)
        val seen = collect(charts.token("xor", price).stats)
        advanceTimeBy(20)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, -2.0, 0.0)) {
            price.value = invalid
            advanceTimeBy(120)
            assertThat(seen.last()).isNull()
        }
        coVerify(exactly = 1) { repository.prices(any(), any()) }
        coVerify(exactly = 0) { manager.getTokensLiquidity(any()) }
        price.value = 3.0
        advanceTimeBy(101)
        assertThat(seen.last()!!.value!!.price).isEqualTo(3.0)
        coVerify(exactly = 2) { repository.prices(any(), any()) }
    }

    @Test
    fun `an invalid liquidity update cannot replace the last valid figure`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(1.0))
        coEvery { manager.getTokensLiquidity(any()) } returnsMany listOf(
            listOf("xor" to 84.0), listOf("xor" to Double.POSITIVE_INFINITY),
        )
        val seen = collect(charts.token("xor", MutableStateFlow(3.0)).stats)
        advanceTimeBy(101)
        assertThat(seen.last()!!.value!!.liquidityUsd).isEqualTo(84.0)
        advanceTimeBy(StatsRange.DAY.freshMillis + 1_500)
        coVerify(exactly = 2) { manager.getTokensLiquidity(any()) }
        assertThat(seen.last()!!.value!!.liquidityUsd).isEqualTo(84.0)
    }

    @Test
    fun `tokens that nobody traded for a day show a longer range, and the choice stays`() = runTest {
        StatsRange.entries.forEach { live[it] = mapOf("xor" to PriceSeries(StatsSeries.EMPTY, null, null, null, 1)) }
        live[StatsRange.MONTH] = mapOf("xor" to series(2.0, StatsRange.MONTH))
        val seen = collect(charts.token("xor", MutableStateFlow(9.0)).stats)
        advanceTimeBy(1_000)
        assertThat(seen.last()!!.chosen).isEqualTo(StatsRange.MONTH)
        assertThat(seen.last()!!.value!!.line.isDrawable).isTrue()
        coVerify(exactly = 0) { preferences.putString(any(), any()) }
    }

    @Test
    fun `a token's page keeps its day figures under every range`() = runTest {
        live[StatsRange.DAY] = mapOf("xor" to series(4.0))
        live[StatsRange.YEAR] = mapOf("xor" to series(7.0, StatsRange.YEAR))
        coEvery { manager.getTokensLiquidity(listOf("xor")) } returns listOf("xor" to 81_000.0)
        val chart = charts.token("xor", MutableStateFlow(9.0))
        chart.choose(StatsRange.YEAR)
        val seen = collect(chart.stats)
        advanceTimeBy(500)
        val market = seen.last()!!.value!!
        assertThat(market.line.points.first().value).isEqualTo(7.0)
        assertThat(market.line.points.last()).isEqualTo(StatsPoint(now, 9.0))
        assertThat(listOf(market.lowDay, market.highDay, market.volumeDayUsd, market.liquidityUsd))
            .containsExactly(2.0, 9.0, 9.0, 81_000.0).inOrder()
        coVerify { preferences.putString("stats_range_token", "1Y") }
        // An unknown price has no page of figures.
        assertThat(collect(charts.token("val", MutableStateFlow(null)).stats).last()).isNull()
    }

    @Test
    fun `figures that are unknown stay unknown`() = runTest {
        StatsRange.entries.forEach { live[it] = mapOf("xor" to PriceSeries(StatsSeries.EMPTY, null, null, null, 1)) }
        val seen = collect(charts.token("xor", MutableStateFlow(9.0)).stats)
        advanceTimeBy(1_500)
        assertThat(seen.last()!!.value!!.isEmpty).isTrue()
        assertThat(seen.last()!!.value!!.line.isDrawable).isFalse()
    }

    private fun RangedStats<StatsSeries>?.start() = this!!.value!!.points.first().value
}
