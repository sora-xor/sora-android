package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import java.math.BigDecimal
import java.math.RoundingMode
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.util.WalletDisplayFormat
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHolding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioTotals
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.isTestnet
import kotlin.math.abs

/** A row's number (the amount held), and the smaller one under it (its value) if it has one. */
internal data class RowNumbers(val main: String, val detail: String?)

/** The hero, contribution sheet and holding breakdown share the same display precision. */
internal class PortfolioFormat(
    private val numbers: NumbersFormatter,
    val fiatSymbol: String,
) {
    fun fiat(value: Double): String = WalletDisplayFormat.fiat(value, fiatSymbol)

    /** A total, or [NO_VALUE] while nothing counts towards it: a missing price is never a zero. */
    fun total(totals: PortfolioTotals): String = if (totals.known) fiat(totals.fiat) else NO_VALUE

    /**
     * Currency sign, whole part and cents (".55") for the hero total, where the cents are smaller.
     * Dust is never printed as nothing: "<$", "0", ".01".
     */
    fun fiatParts(value: Double): Triple<String, String, String> = WalletDisplayFormat.fiatParts(value, fiatSymbol)

    /**
     * What a row of [holdings] shows: the amount held is always the row's number, with its value
     * under it. Without a price, or on a testnet (no value at all), the amount stands alone: no
     * dash and no price note on every line while prices are out. A real price of nothing retains its currency precision.
     */
    fun rowNumbers(holdings: List<PortfolioHolding>, total: BigDecimal, symbol: String): RowNumbers {
        val held = amount(total, symbol)
        return RowNumbers(held, holdingValue(holdings, holdings.sumOf { it.fiatContribution }))
    }

    fun holdingValue(holdings: List<PortfolioHolding>, value: Double): String? = when {
        !value.isFinite() -> null
        value > 0.0 -> fiat(value)
        holdings.all { it.network.isTestnet } || holdings.any { !it.priced && !it.network.isTestnet } -> null
        else -> fiat(0.0)
    }

    fun rowNumbers(holding: PortfolioHolding): RowNumbers {
        val value = holding.fiatContribution
        val detail = when {
            value > 0.0 -> fiat(value)
            !holding.priced -> null
            else -> fiat(0.0)
        }
        return RowNumbers(amount(holding.total, holding.token.symbol), detail)
    }

    fun signedFiat(value: Double): String = (if (value < 0) "−" else "+") + fiat(abs(value))

    fun signedPercent(fraction: Double): String = WalletDisplayFormat.percent(fraction)

    /**
     * Share of the total as a whole percent, rounded as the fan rounds. A part is never shown as
     * nothing or as everything: "<1%" and ">99%".
     */
    fun share(fraction: Double): String {
        val percent = fraction * 100
        return when {
            fraction <= 0.0 -> "0%"
            percent < 1.0 -> "<1%"
            fraction >= 1.0 -> "100%"
            percent > 99.0 -> ">99%"
            else -> numbers.formatBigDecimal(BigDecimal.valueOf(percent).setScale(0, RoundingMode.HALF_UP), 0).removeSuffix(".") + "%"
        }
    }

    /** Ray count as a percentage (the fan's own rounding), "<1%" for a share without a ray. */
    fun rays(rays: Int, value: Double): String = if (rays == 0 && value > 0.0) "<1%" else "$rays%"

    /** A token amount as the asset list prints it (its precision, rounded down). */
    fun amount(value: BigDecimal): String = WalletDisplayFormat.amount(value, AssetHolder.ROUNDING)

    fun amount(value: BigDecimal, symbol: String): String = amount(value) + " " + symbol

    companion object {
        /** What stands for a value the app does not have. */
        const val NO_VALUE = "—"
    }
}
