package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioCalculator
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioLens
import org.junit.Assert.assertEquals
import org.junit.Test

class PriceChangeTest {
    @Test
    fun `daily rows match the total across wallets and missing prices are never zero`() = with(PortfolioFixtures) {
        val snapshot = snapshot(listOf(
            holding(MAIN, xor, "10"), holding(SAVINGS, xor, "10"), holding(MAIN, valToken, "200"),
            holding(MAIN, dai, "100"), holding(MAIN, eth, "10", hidden = true),
            holding(MAIN, kxor, "2"), holding(SAVINGS, xstusd, "4", WalletNetworkId.TAIRA),
        ))
        val ids = listOf(MAIN, SAVINGS)
        val groups = PortfolioCalculator.groups(snapshot, ids, PortfolioLens.TOKENS)
        val daily = contributions(groups, StatsRange.DAY, null)
        assertEquals(listOf(valToken.id, xor.id, dai.id), daily.map { it.token.id })
        assertEquals(null, daily.last().change)
        assertEquals(PortfolioCalculator.scopeTotals(snapshot, ids).change, daily.sumOf { it.change ?: 0.0 }, 1e-10)
        val week = StatsSeries(emptyList(), 0, mapOf(xor.id to -5.0, valToken.id to 2.0))
        assertEquals(listOf(-5.0, 2.0, null), contributions(groups, StatsRange.WEEK, week).map { it.change })
    }
}
