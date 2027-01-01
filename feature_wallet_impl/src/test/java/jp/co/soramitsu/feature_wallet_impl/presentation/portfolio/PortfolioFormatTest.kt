package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import java.math.BigDecimal
import java.util.Locale
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.MAIN
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioTotals
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Test

class PortfolioFormatTest {

    private val format = PortfolioFormat(NumbersFormatter(), "$")
    private val originalLocale = Locale.getDefault()

    @Before fun useEnglishFormatting() = Locale.setDefault(Locale.US)

    @After fun restoreLocale() = Locale.setDefault(originalLocale)

    @Test
    fun `fiat totals and contributions group thousands and round to cents`() {
        assertEquals("$12,019.94", format.fiat(12_019.94))
        assertEquals("$3,150.00", format.fiat(3_150.0))
        assertEquals("$7,560.00", format.fiat(1_800_000 * .0042))
        assertEquals(Triple("$", "12,019", ".94"), format.fiatParts(12_019.94))
        assertEquals(Triple("$", "3,150", ".00"), format.fiatParts(3_150.0))
        assertEquals("+$171.55", format.signedFiat(171.55))
        assertEquals("−$2,652.70", format.signedFiat(-2652.70))
    }

    @Test
    fun `token amounts preserve precision and percentages have a sign`() {
        assertEquals("420,000.12345678", format.amount(BigDecimal("420000.123456789")))
        assertEquals("420,000 XOR", format.amount(BigDecimal("420000"), "XOR"))
        assertEquals("+3.4%", format.signedPercent(0.034))
        assertEquals("−0.8%", format.signedPercent(-0.008))
    }

    @Test
    fun `a positive amount under the list's precision is never printed as nothing`() {
        // The list rounds to 8 decimals; a smaller holding is shown to its first digit, rounded down, never as "0".
        assertEquals("0.0000000001 XOR", format.amount(BigDecimal("0.000000000123"), "XOR"))
        assertEquals("0.000000000000000001 XOR", format.amount(BigDecimal("0.000000000000000001"), "XOR"))
        assertEquals("0 XOR", format.amount(BigDecimal.ZERO, "XOR"))
    }

    @Test
    fun `a row with a value shows the amount over the value`() {
        val priced = PortfolioFixtures.holding(MAIN, PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", 2.0), "10")
        assertEquals(RowNumbers("10 XOR", "$20.00"), format.rowNumbers(listOf(priced), priced.total, "XOR"))
    }

    @Test
    fun `the amount is the row's number in every case`() {
        val prices = listOf(2.0, null, 0.0)
        prices.forEach { price ->
            val xor = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", price)
            listOf(WalletNetworkId.SORA2, WalletNetworkId.TAIRA).forEach { network ->
                val held = PortfolioFixtures.holding(MAIN, xor, "7", network = network)
                assertEquals("7 XOR", format.rowNumbers(listOf(held), held.total, "XOR").main)
            }
        }
    }

    @Test
    fun `invalid holding values stay absent in rows and token details`() {
        for (price in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, Double.MAX_VALUE)) {
            val row = PortfolioFixtures.holding(MAIN, PortfolioFixtures.xor.copy(price = price), "2")
            assertEquals(RowNumbers("2 XOR", null), format.rowNumbers(row))
            assertEquals(RowNumbers("2 XOR", null), format.rowNumbers(listOf(row), row.total, "XOR"))
            assertEquals(null, format.holdingValue(listOf(row), row.fiatContribution))
        }
    }

    @Test
    fun `individual and grouped holding rows agree on eligibility and rounded value`() {
        for (price in listOf(null, 0.0, 0.000001, 2.0)) {
            val token = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", price)
            for (network in WalletNetworkId.entries) {
                for (hidden in listOf(false, true)) {
                    val row = PortfolioFixtures.holding(MAIN, token, "0.123", network = network).copy(hidden = hidden)
                    assertEquals(format.rowNumbers(listOf(row), row.total, token.symbol), format.rowNumbers(row))
                }
            }
        }
    }

    @Test
    fun `without a price the amount is the row's number, with nothing under it`() {
        val xor = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", null)
        val held = PortfolioFixtures.holding(MAIN, xor, "25000")
        assertEquals(RowNumbers("25,000 XOR", null), format.rowNumbers(listOf(held), held.total, "XOR"))
    }

    @Test
    fun `a testnet holding shows the amount alone, whatever the token's price`() {
        listOf(null, 2.0).forEach { price ->
            val xor = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", price)
            val held = PortfolioFixtures.holding(MAIN, xor, "25000", network = WalletNetworkId.TAIRA)
            assertEquals(
                RowNumbers("25,000 XOR", null),
                format.rowNumbers(listOf(held), held.total, "XOR"),
            )
        }
    }

    @Test
    fun `a token's value on a mainnet is never lost to its testnet holding`() {
        val xor = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", 2.0)
        val main = PortfolioFixtures.holding(MAIN, xor, "10")
        val test = PortfolioFixtures.holding(MAIN, xor, "25000", network = WalletNetworkId.TAIRA)
        assertEquals(RowNumbers("10 XOR", "$20.00"), format.rowNumbers(listOf(main, test), main.total, "XOR"))
    }

    @Test
    fun `a real price of nothing is a real zero under the amount`() {
        val xor = PortfolioFixtures.token(AssetHolder.XOR_ASSET_ID, "XOR", 0.0)
        val held = PortfolioFixtures.holding(MAIN, xor, "10")
        assertEquals(RowNumbers("10 XOR", "$0.00"), format.rowNumbers(listOf(held), held.total, "XOR"))
    }

    @Test
    fun `a total without a counted holding is unknown, never a zero`() {
        val nothingPriced = PortfolioTotals(0.0, 0.0, false, hidden = 0, unpriced = 3, testnet = 1)
        assertEquals(PortfolioFormat.NO_VALUE, format.total(nothingPriced))
        val unread = PortfolioTotals.ZERO.copy(unread = 2)
        assertEquals(PortfolioFormat.NO_VALUE, format.total(unread))
        val counted = PortfolioTotals(12.5, 0.0, false, hidden = 0, unpriced = 1, testnet = 0, priced = 1)
        assertEquals("$12.50", format.total(counted))
    }

    @Test
    fun `dust is never printed as nothing`() {
        assertEquals("<$0.01", format.fiat(0.004))
        assertEquals("$0.00", format.fiat(0.0))
        assertEquals("$0.01", format.fiat(0.01))
        assertEquals(Triple("<$", "0", ".01"), format.fiatParts(0.004))
    }

    @Test
    fun `shares never show a part as none or as all`() {
        assertEquals("<1%", format.share(0.004))
        assertEquals("94%", format.share(0.9371))
        assertEquals(">99%", format.share(0.996))
        assertEquals("100%", format.share(1.0))
        assertEquals("<1%", format.rays(0, 3.0))
        assertEquals("26%", format.rays(26, 3_150.0))
    }
}
