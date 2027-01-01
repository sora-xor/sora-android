// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.common.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs

/** Display-only formatting. Editable amounts and transaction calculations keep their own precision. */
object WalletDisplayFormat {
    private val cent = BigDecimal("0.01")
    private val halfCent = BigDecimal("0.005")
    private val scales = listOf(1_000_000_000_000L to "T", 1_000_000_000L to "B", 1_000_000L to "M", 1_000L to "K")

    // DecimalFormat is mutable. Reuse one per thread and refresh it when the app locale changes.
    // The rest of the app always writes a decimal point (NumbersFormatter). A comma may group thousands
    // only where the language writes a decimal point too, so the same digits never mean two amounts.
    private class Formats(val locale: Locale) {
        val symbols = DecimalFormatSymbols(locale).apply {
            groupingSeparator = if (decimalSeparator == DECIMAL_SEPARATOR) ',' else GROUPING_SEPARATOR
            decimalSeparator = DECIMAL_SEPARATOR
        }
        val decimal = DecimalFormat("#,##0", symbols)
    }

    private val cached = ThreadLocal<Formats>()

    private fun formats(): Formats {
        val locale = Locale.getDefault()
        return cached.get()?.takeIf { it.locale == locale } ?: Formats(locale).also(cached::set)
    }

    private fun decimal(value: BigDecimal, digits: Int, minimum: Int = 0, mode: RoundingMode = RoundingMode.HALF_EVEN): String =
        formats().decimal.apply {
            roundingMode = mode
            maximumFractionDigits = digits
            minimumFractionDigits = minimum
        }.format(value)

    fun integer(value: Int): String = decimal(value.toBigDecimal(), 0)

    /** Show at least the first nonzero token digit, without rounding a spendable balance up. */
    fun amount(value: BigDecimal, decimals: Int = 8): String {
        require(decimals >= 0)
        val digits = if (value.signum() == 0) 0 else maxOf(decimals, value.scale() - value.precision() + 1)
        return decimal(value, digits, mode = RoundingMode.DOWN)
    }

    fun fiatParts(value: Double, symbol: String): Triple<String, String, String> {
        if (!value.isFinite()) return Triple("", "—", "")
        val absolute = abs(value).toBigDecimal()
        val dust = absolute.signum() > 0 && absolute <= halfCent
        val number = decimal(if (dust) cent else absolute, 2, 2)
        val split = number.indexOf(formats().symbols.decimalSeparator)
        val prefix = when {
            value < 0 && dust -> ">−"
            value < 0 -> "−"
            dust -> "<"
            else -> ""
        }
        return Triple(prefix + symbol, number.substring(0, split), number.substring(split))
    }

    fun fiat(value: Double, symbol: String): String {
        val (prefix, whole, cents) = fiatParts(value, symbol)
        return prefix + whole + cents
    }

    /** Pool totals use whole currency units when the rounded cent component is zero. */
    fun poolValue(value: Double, symbol: String): String {
        val (prefix, whole, cents) = fiatParts(value, symbol)
        return if (cents.drop(1).all { it.digitToIntOrNull() == 0 }) prefix + whole else prefix + whole + cents
    }

    /** A token's unit price can legitimately be far smaller than one cent. */
    fun price(value: Double, symbol: String): String {
        if (value <= 0 || value >= 0.01 || !value.isFinite()) return fiat(value, symbol)
        val price = value.toBigDecimal()
        return symbol + decimal(price, maxOf(4, price.scale() - price.precision() + 2))
    }

    fun percent(fraction: Double): String {
        if (!fraction.isFinite()) return "—"
        val sign = if (fraction < 0) "−" else "+"
        val percent = abs(fraction).toBigDecimal().movePointRight(2)
        return sign + decimal(percent, if (percent < BigDecimal.TEN) 2 else 1) + "%"
    }

    fun compactFiat(value: Double, symbol: String): String {
        if (!value.isFinite()) return "—"
        if (abs(value) < 10_000) return fiat(value, symbol)
        // 999,950 rounds to a thousand thousands: write it in the next unit.
        val (scale, suffix) = scales.last { abs(value) < it.first * 999.95 || it == scales.first() }
        val part = value.toBigDecimal().divide(BigDecimal.valueOf(scale))
        return symbol + decimal(part, if (part.abs() < BigDecimal.valueOf(100)) 2 else 1) + suffix
    }
}
