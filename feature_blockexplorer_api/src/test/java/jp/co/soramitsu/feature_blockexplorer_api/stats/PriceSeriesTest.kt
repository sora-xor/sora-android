package jp.co.soramitsu.feature_blockexplorer_api.stats

import com.google.common.truth.Truth.assertThat
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerPricePoint
import org.junit.Test

class PriceSeriesTest {

    private val now = 1_798_208_000L
    private val hour = 3_600L
    private val day = 86_400L

    private fun raw(at: Long, close: Double, low: Double = close, high: Double = close, volume: Double? = null) =
        IndexerPricePoint(at, close, low, high, volume)

    private fun line(range: StatsRange, vararg points: Pair<Long, Double>) =
        StatsSeries(points.map { StatsPoint(it.first, it.second) }, StatsSeries.holeSeconds(range.bucket))

    @Test
    fun `every range is cut into parts of fewer than a hundred buckets without a seam`() {
        assertThat(StatsRange.entries.associate { it.key to it.windows(now).size })
            .containsExactly("24H", 1, "7D", 2, "30D", 1, "1Y", 4)
        StatsRange.entries.forEach { range ->
            val windows = range.windows(now)
            assertThat(windows.first().from).isEqualTo(now - range.seconds)
            assertThat(windows.last().until).isEqualTo(now + range.bucket.seconds)
            windows.zipWithNext().forEach { (a, b) -> assertThat(a.until).isEqualTo(b.from) }
            windows.forEach { assertThat((it.until - it.from) / range.bucket.seconds).isLessThan(100L) }
        }
    }

    @Test
    fun `a remembered range is found by its key and an unknown one is not`() {
        StatsRange.entries.forEach { assertThat(StatsRange.fromKey(it.key)).isEqualTo(it) }
        assertThat(StatsRange.fromKey("5Y")).isNull()
        assertThat(StatsRange.fromKey(null)).isNull()
    }

    @Test
    fun `points are sorted, one per bucket, usable and not from the future`() {
        val start = now / hour * hour
        val series = PriceSeries.of(
            listOf(
                raw(start - hour + 10, 3.0),
                raw(start - 3 * hour + 5, 1.0),
                raw(start - hour + 900, 4.0),
                raw(start - 2 * hour, 0.0),
                raw(start - 4 * hour, Double.NaN),
                raw(start - 5 * hour, -2.0),
                raw(now + 61, 9.0),
                raw(now + 30, 5.0),
            ),
            StatsRange.DAY, now, readAtMillis = 7,
        )
        assertThat(series.line.points.map { it.value }).containsExactly(1.0, 4.0, 5.0).inOrder()
        assertThat(series.line.holeSeconds).isEqualTo(9_000L)
        assertThat(series.line.isDrawable).isTrue()
        assertThat(series.line.change).isWithin(1e-9).of(4.0)
    }

    @Test
    fun `the range of a day is what happened inside the hours, and its volume all of them`() {
        val start = now / hour * hour
        val known = PriceSeries.of(
            listOf(raw(start - hour, 5.0, low = 4.0, high = 5.5, volume = 10.0), raw(start, 5.1, low = 5.0, high = 9.0, volume = 0.5)),
            StatsRange.DAY, now, 0,
        )
        assertThat(listOf(known.low, known.high, known.volumeUsd)).containsExactly(4.0, 9.0, 10.5).inOrder()
        val partly = PriceSeries.of(
            listOf(raw(start - hour, 5.0, volume = 10.0), raw(start, 5.1)), StatsRange.DAY, now, 0,
        )
        assertThat(partly.volumeUsd).isNull()
        val none = PriceSeries.of(emptyList(), StatsRange.DAY, now, 0)
        assertThat(listOf(none.low, none.high, none.volumeUsd, none.line.change)).containsExactly(null, null, null, null)
        assertThat(none.line.isDrawable).isFalse()
    }

    @Test
    fun `the value is what is held now at each past price, ending at the total shown`() {
        val today = now / day * day
        val xor = line(StatsRange.MONTH, today - 3 * day + 80_000 to 5.0, today - 2 * day + 80_000 to 6.0, today - day + 80_000 to 4.0, today + 100 to 7.0)
        val value = PortfolioValueSeries.of(
            listOf(HeldToken("xor", 10.0, 5.5, xor)), total = 55.0, StatsRange.MONTH, now,
        )
        assertThat(value.points.map { it.value }).containsExactly(50.0, 60.0, 40.0, 55.0).inOrder()
        assertThat(value.points.last().at).isEqualTo(now)
        assertThat(value.change).isWithin(1e-9).of(0.1)
        // Whatever else the total counts lies under the whole line.
        val more = PortfolioValueSeries.of(listOf(HeldToken("xor", 10.0, 5.5, xor)), total = 155.0, StatsRange.MONTH, now)
        assertThat(more.points.map { it.value }).containsExactly(150.0, 160.0, 140.0, 155.0).inOrder()
    }

    @Test
    fun `a token keeps its last price, starts flat, and without history counts at today's`() {
        val today = now / day * day
        val value = PortfolioValueSeries.of(
            listOf(
                HeldToken("a", 1.0, 9.0, line(StatsRange.MONTH, today - 4 * day to 1.0, today - 3 * day to 2.0, today - day to 4.0)),
                HeldToken("late", 1.0, 9.0, line(StatsRange.MONTH, today - 2 * day to 10.0)),
                HeldToken("none", 2.0, 50.0, null),
                HeldToken("empty", 1.0, 1_000.0, StatsSeries.EMPTY),
            ),
            total = 1_118.0, StatsRange.MONTH, now,
        )
        assertThat(value.points.map { it.value })
            .containsExactly(1_111.0, 1_112.0, 1_112.0, 1_114.0, 1_118.0).inOrder()
        assertThat(value.contributions).containsExactly("a", 8.0, "late", -1.0)
        assertThat(value.contributions.values.sum()).isEqualTo(value.points.last().value - value.points.first().value)
    }

    @Test
    fun `tokens updated at different seconds of one bucket give one point`() {
        val start = now / hour * hour
        val value = PortfolioValueSeries.of(
            listOf(
                HeldToken("a", 1.0, 1.0, line(StatsRange.DAY, start - 2 * hour + 5 to 1.0, start - hour + 7 to 2.0)),
                HeldToken("b", 1.0, 1.0, line(StatsRange.DAY, start - 2 * hour + 900 to 10.0, start - hour + 3 to 20.0)),
            ),
            total = 2.0, StatsRange.DAY, now,
        )
        assertThat(value.points).containsExactly(
            StatsPoint(start - 2 * hour + 900, 11.0), StatsPoint(start - hour + 7, 22.0), StatsPoint(now, 2.0),
        ).inOrder()
    }

    @Test
    fun `a stretch without data stays a hole`() {
        val today = now / day * day
        val value = PortfolioValueSeries.of(
            listOf(HeldToken("a", 1.0, 1.0, line(StatsRange.YEAR, today - 60 * day to 1.0, today - 59 * day to 1.0, today - day to 1.0))),
            total = 1.0, StatsRange.YEAR, now,
        )
        val steps = value.points.zipWithNext { a, b -> b.at - a.at > value.holeSeconds }
        assertThat(steps).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun `without a price, an amount or a total there is no line`() {
        val today = now / day * day
        val history = line(StatsRange.MONTH, today - 3 * day to 1.0, today - 2 * day to 1.0, today - day to 1.0)
        fun points(held: List<HeldToken>, total: Double) = PortfolioValueSeries.of(held, total, StatsRange.MONTH, now).points
        assertThat(points(emptyList(), 5.0)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 1.0, 5.0, null)), 5.0)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 0.0, 5.0, history)), 5.0)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 1.0, 0.0, history)), 5.0)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 1.0, 5.0, history)), 0.0)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 1.0, 5.0, history)), Double.NaN)).isEmpty()
        assertThat(points(listOf(HeldToken("a", 1.0, 5.0, history)), 5.0)).hasSize(4)
    }

    @Test
    fun `only the asked range is drawn even when more is known`() {
        val today = now / day * day
        val value = PortfolioValueSeries.of(
            listOf(HeldToken("a", 1.0, 1.0, line(StatsRange.MONTH, today - 200 * day to 9.0, today - 2 * day to 1.0, today - day to 1.0))),
            total = 1.0, StatsRange.MONTH, now,
        )
        assertThat(value.points.map { it.value }).containsExactly(1.0, 1.0, 1.0)
    }
}
