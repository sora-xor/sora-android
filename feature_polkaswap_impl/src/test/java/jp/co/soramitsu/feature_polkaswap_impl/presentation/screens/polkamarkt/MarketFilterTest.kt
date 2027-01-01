package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.polkamarkt

import jp.co.soramitsu.feature_blockexplorer_api.data.PolkamarktMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketFilterTest {
    private val market = PolkamarktMarket(
        id = "42", marketId = 42, title = "Artemis", category = "Science", tags = null,
        description = "Moon landing", rulesUri = null, resolutionSource = null, closeBlock = null,
        status = "Live", mechanism = null, creator = "CreatorABC", collateralAsset = null,
        creatorFees = null, liquidityUsd = null, volumeUsd = null, chartProbability = null,
        chartPriceYes = null, chartPriceNo = null, virtualDepth = null, dpmCollateral = null,
        realYesShares = null, realNoShares = null, marginalYesPriceBps = null, marginalNoPriceBps = null,
        impliedYesProbabilityBps = null, impliedNoProbabilityBps = null, collateral = null,
        yesShares = null, noShares = null, resolutionOutcome = null, resolutionEvidenceUri = null,
        governanceUrl = null, updatedAtBlock = null, timestamp = null,
    )
    private val state = PolkamarktScreenState(markets = listOf(market), statusFilter = "all")
    private fun PolkamarktScreenState.rows() = MarketFilter(this).applyTo(markets)

    @Test
    fun `all discovery fields still match partial searches without regard to case`() {
        for (query in listOf("ART", "  moon LANDING  ", "sci", "LIV", "creatorabc")) {
            assertEquals(listOf(market), state.copy(search = query).rows())
        }
        assertTrue(state.copy(search = "missing").rows().isEmpty())
        assertSame(state.markets, state.copy(search = " \t ").rows())
    }

    @Test
    fun `untitled markets can be found by the same label shown in the list and details`() {
        for (title in listOf(null, "", " \t ")) {
            val untitled = market.copy(title = title, description = null, category = null, status = null, creator = null)
            assertEquals("Market 42", marketTitle(untitled.title, untitled.marketId))
            val rows = state.copy(markets = listOf(untitled), search = " market 42 ").rows()
            assertEquals(listOf(untitled), rows)
        }
        assertEquals("Artemis", marketTitle(market.title, market.marketId))
        assertTrue(state.copy(search = "Market 42").rows().isEmpty())
    }

    @Test
    fun `mine only requires an exact nonblank account and follows wallet changes`() {
        val other = market.copy(id = "43", marketId = 43, creator = "creatorabc")
        val blank = market.copy(id = "44", marketId = 44, creator = "  ")
        val mine = state.copy(markets = listOf(market, other, blank), mineOnly = true, accountAddress = "CreatorABC")
        assertEquals(listOf(market), mine.rows())
        assertEquals(listOf(other), mine.copy(accountAddress = "creatorabc").rows())
        assertTrue(mine.copy(accountAddress = "").rows().isEmpty())
        assertTrue(mine.copy(accountAddress = "  ").rows().isEmpty())
    }

    @Test
    fun `filters combine without reordering eligible rows or accepting partial statuses`() {
        val ended = market.copy(id = "43", marketId = 43, status = "Closed")
        val unresolved = market.copy(id = "44", marketId = 44, status = "unresolved")
        val wrongCategory = market.copy(id = "45", marketId = 45, category = "Other")
        val open = market.copy(id = "46", marketId = 46, status = " OPEN ")
        val filtered = state.copy(
            markets = listOf(open, unresolved, ended, wrongCategory, market),
            categoryFilter = "science", statusFilter = "active", search = "landing",
        )
        assertEquals(listOf(open, market), filtered.rows())
        assertEquals(listOf(ended), filtered.copy(statusFilter = "finalized").rows())
        assertTrue(filtered.copy(statusFilter = "unknown").rows().isEmpty())
    }

    @Test
    fun `only relevant filter changes invalidate the catalog`() {
        val key = MarketFilter(state)
        assertEquals(key, MarketFilter(state.copy(search = "  ", refreshing = true, accountAddress = "other")))
        assertNotEquals(key, MarketFilter(state.copy(search = "moon")))
        assertNotEquals(key, MarketFilter(state.copy(categoryFilter = "Science")))
        assertNotEquals(key, MarketFilter(state.copy(statusFilter = "active")))
        val mine = state.copy(mineOnly = true, accountAddress = "CreatorABC")
        assertNotEquals(key, MarketFilter(mine))
        assertNotEquals(MarketFilter(mine), MarketFilter(mine.copy(accountAddress = "other")))
    }
}
