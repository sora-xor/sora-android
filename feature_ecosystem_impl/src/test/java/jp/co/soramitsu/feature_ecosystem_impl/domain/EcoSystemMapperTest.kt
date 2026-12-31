package jp.co.soramitsu.feature_ecosystem_impl.domain

import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.formatFiatSuffix
import jp.co.soramitsu.common.domain.OptionsProvider.nbspace
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapTokensToCardState
import jp.co.soramitsu.demeter.domain.DemeterFarmingBasicPool
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.NO_FIGURE
import org.junit.Assert.assertEquals
import org.junit.Test

class EcoSystemMapperTest {
    private val numbers = NumbersFormatter()
    private val mapper = EcoSystemMapper(numbers)
    private val base = Token("base", "Base", "AAA", 18, true, null, 2.5, 0.125, "$")
    private val target = base.copy(id = "target", symbol = "BBB")
    private val pool = BasicPoolData(base, target, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, "pool", 12.5)
    private val farm = DemeterFarmingBasicPool(base, target, base, 3.25, BigDecimal.TEN, 0.0)

    @Test
    fun `priced token rows keep rank and match the list mapper`() {
        val (rank, row) = mapper.mapToken(EcoSystemToken(base, 1250.0), 3, true)
        assertEquals("3", rank)
        assertEquals("$2.5", row.assetFiatAmount)
        assertEquals("+12.5$nbspace%", row.fiatChange)
        assertEquals("$" + BigDecimal("1250.0").formatFiatSuffix(), row.assetAmount)
        assertEquals(listOf(row), mapTokensToCardState(listOf(base to BigDecimal("1250.0")), numbers))
    }

    @Test
    fun `unknown prices never expose cached amounts or day changes`() {
        val item = EcoSystemToken(base, 123.0)
        val (rank, row) = mapper.mapToken(item, 2, false)
        assertEquals("", rank)
        assertEquals("AAA", row.assetAmount)
        assertEquals("", row.assetFiatAmount)
        assertEquals("", row.fiatChange)
        assertEquals("$2.5", mapper.mapToken(item, 2, true).second.assetFiatAmount)
    }

    @Test
    fun `invalid quotes and overflowing percent changes stay blank`() {
        for (price in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            val token = base.copy(fiatPrice = price, fiatPriceChange = Double.MAX_VALUE)
            val row = mapper.mapToken(EcoSystemToken(token, Double.NaN), 1, true).second
            assertEquals("", row.assetFiatAmount)
            assertEquals("", row.fiatChange)
            assertEquals("", row.assetAmount)
        }
        val zero = mapper.mapToken(EcoSystemToken(base.copy(fiatPrice = 0.0, fiatPriceChange = 0.0), null), 1, true)
        assertEquals("$0", zero.second.assetFiatAmount)
        assertEquals("0$nbspace%", zero.second.fiatChange)
    }

    @Test
    fun `missing currency symbols never become literal null prefixes`() {
        val token = base.copy(fiatSymbol = null)
        val row = mapper.mapToken(EcoSystemToken(token, 10.0), 1, true).second
        assertEquals("2.5", row.assetFiatAmount)
        assertEquals(BigDecimal("10.0").formatFiatSuffix(), row.assetAmount)
        assertEquals(BigDecimal.TEN.formatFiatSuffix(), mapper.mapFarm(farm.copy(tokenBase = token), 1, true).text2)
    }

    @Test
    fun `pool and farm labels retain symbols and finite rates when fiat is unavailable`() {
        val poolRow = mapper.mapPool(pool, 4, false)
        val farmRow = mapper.mapFarm(farm, 4, false)
        assertEquals("AAA-BBB", poolRow.text1)
        assertEquals(poolRow.text1, farmRow.text1)
        assertEquals(BigDecimal.TEN.formatFiatSuffix() + " AAA", poolRow.text2)
        assertEquals("", farmRow.text2)
        assertEquals("12.5%", poolRow.text3)
        assertEquals("3.25%", farmRow.text3)
    }

    @Test
    fun `nonfinite rates are unavailable and a missing optional APY remains hidden`() {
        assertEquals(NO_FIGURE, mapper.mapFarm(farm.copy(apr = Double.NaN), 1, true).text3)
        assertEquals(NO_FIGURE, mapper.mapPool(pool.copy(sbapy = Double.POSITIVE_INFINITY), 1, true).text3)
        assertEquals("", mapper.mapPool(pool.copy(sbapy = null), 1, true).text3)
    }
}
