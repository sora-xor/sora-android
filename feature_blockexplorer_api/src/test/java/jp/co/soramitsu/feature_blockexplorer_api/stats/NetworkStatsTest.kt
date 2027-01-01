package jp.co.soramitsu.feature_blockexplorer_api.stats

import com.google.common.truth.Truth.assertThat
import java.math.BigDecimal
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkHistory
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerNetworkPoint
import org.junit.Test

class NetworkStatsTest {

    private val now = 1_798_208_000L
    private val hour = now / 3_600 * 3_600
    private val today = now / 86_400 * 86_400

    private fun point(start: Long, transactions: Long? = 1, volume: String? = "2.5", liquidity: String? = "80000") =
        IndexerNetworkPoint(start, start + 10, transactions, null, liquidity?.let(::BigDecimal), volume?.let(::BigDecimal), null, null)

    @Test
    fun `the day comes from the hours, not from the day that has just begun`() {
        val stats = NetworkStats.of(
            IndexerNetworkHistory(
                days = (0L..30).map { point(today - (30 - it) * 86_400, transactions = 100, volume = "1000") },
                hours = (0L..24).map { point(hour - (24 - it) * 3_600, liquidity = "81000") },
            ),
            now, 5,
        )
        assertThat(stats.transactionsDay).isEqualTo(24)
        assertThat(stats.volumeDayUsd!!.compareTo(BigDecimal("60"))).isEqualTo(0)
        assertThat(stats.liquidityUsd!!.compareTo(BigDecimal("81000"))).isEqualTo(0)
        assertThat(stats.days).hasSize(30)
        assertThat(stats.days.map { it.running }).containsExactlyElementsIn(List(29) { false } + true).inOrder()
        assertThat(stats.isEmpty).isFalse()
    }

    @Test
    fun `missing hours make the day unknown and a missing day leaves an empty place`() {
        val history = IndexerNetworkHistory(
            days = listOf(point(today - 5 * 86_400), point(today - 2 * 86_400, volume = null), point(today - 86_400), point(today)),
            hours = (0L..10).map { point(hour - it * 3_600) },
        )
        val stats = NetworkStats.of(history, now, 5)
        assertThat(stats.transactionsDay).isNull()
        assertThat(stats.volumeDayUsd).isNull()
        assertThat(stats.liquidityUsd).isNotNull()
        assertThat(stats.days.takeLast(6).map { it.volumeUsd }).containsExactly(2.5, null, null, null, 2.5, 2.5).inOrder()
        // A few hours may be missing, as when nothing was indexed for a while.
        assertThat(NetworkStats.of(history.copy(hours = (0L..18).map { point(hour - it * 3_600) }), now, 1).transactionsDay).isNull()
        assertThat(NetworkStats.of(history.copy(hours = (0L..19).map { point(hour - it * 3_600) }), now, 1).transactionsDay).isNotNull()
        val unknown = history.copy(hours = (0L..23).map { point(hour - it * 3_600, transactions = 3.takeIf { _ -> it != 4L }?.toLong(), volume = "1") })
        assertThat(NetworkStats.of(unknown, now, 5).transactionsDay).isNull()
        assertThat(NetworkStats.of(unknown, now, 5).volumeDayUsd!!.toInt()).isEqualTo(24)
    }

    @Test
    fun `a missing hour cannot be replaced by yesterday's extra bucket or a duplicate`() {
        val recent = (0L..18).map { point(hour - it * 3_600) }
        val older = point(hour - 24 * 3_600, transactions = 500, volume = "500")
        for (extra in listOf(older, recent.last())) {
            val stats = NetworkStats.of(IndexerNetworkHistory(emptyList(), recent + extra), now, 5)
            assertThat(stats.transactionsDay).isNull()
            assertThat(stats.volumeDayUsd).isNull()
        }
        val earliest = point(hour - 23 * 3_600)
        val stats = NetworkStats.of(IndexerNetworkHistory(emptyList(), listOf(older, earliest) + recent), now, 5)
        assertThat(stats.transactionsDay).isEqualTo(20)
        assertThat(stats.volumeDayUsd).isEqualTo(BigDecimal("50.0"))
    }

    @Test
    fun `transaction overflow leaves the independent dollar volume intact`() {
        val earlier = (1L..19).map { point(hour - it * 3_600) }
        fun stats(count: Long) = NetworkStats.of(
            IndexerNetworkHistory(emptyList(), earlier + point(hour, transactions = count)), now, 5,
        )
        assertThat(stats(Long.MAX_VALUE - 19).transactionsDay).isEqualTo(Long.MAX_VALUE)
        val overflow = stats(Long.MAX_VALUE - 18)
        assertThat(overflow.transactionsDay).isNull()
        assertThat(overflow.volumeDayUsd).isEqualTo(BigDecimal("50.0"))
    }

    @Test
    fun `future snapshots cannot displace current liquidity or fill gaps`() {
        val current = point(hour, liquidity = "123").copy(timestamp = now + 60)
        val ahead = point(today, liquidity = "999").copy(timestamp = now + 61)
        val next = point(hour + 3_600, liquidity = "1000")
        val days = (1L..3).map { point(today - it * 86_400) } + ahead
        val hours = (1L..18).map { point(hour - it * 3_600) } + current + next
        val stats = NetworkStats.of(IndexerNetworkHistory(days, hours), now, 5)
        assertThat(stats.liquidityUsd).isEqualTo(BigDecimal("123"))
        assertThat(stats.days.last().volumeUsd).isNull()
        assertThat(stats.transactionsDay).isNull()
    }

    @Test
    fun `liquidity stays usable for two days even when totals are unknown`() {
        val older = point(hour - 30 * 3_600)
        val stats = NetworkStats.of(IndexerNetworkHistory(emptyList(), listOf(older)), now, 5)
        assertThat(stats.liquidityUsd).isEqualTo(BigDecimal("80000"))
        assertThat(stats.transactionsDay).isNull()
        assertThat(stats.volumeDayUsd).isNull()
    }

    @Test
    fun `a nonfinite bar cannot make a sparse series drawable`() {
        val days = listOf(point(today - 2 * 86_400), point(today - 86_400), point(today, volume = "1e400"))
        val stats = NetworkStats.of(IndexerNetworkHistory(days, emptyList()), now, 5)
        assertThat(stats.days).isEmpty()
    }

    @Test
    fun `old or absent answers say nothing`() {
        val old = IndexerNetworkHistory(days = listOf(point(today - 9 * 86_400)), hours = emptyList())
        assertThat(NetworkStats.of(old, now, 5).isEmpty).isTrue()
        assertThat(NetworkStats.of(old, now, 5).days).isEmpty()
        assertThat(NetworkStats.of(IndexerNetworkHistory(emptyList(), emptyList()), now, 5).isEmpty).isTrue()
    }
}
