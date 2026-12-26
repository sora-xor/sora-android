package jp.co.soramitsu.androidfoundation.format

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.text.DecimalFormat

val Big100: BigDecimal = BigDecimal.valueOf(100L)
const val HEX_PREFIX = "0x"

fun String.addHexPrefix() = HEX_PREFIX + this
fun String.removeHexPrefix() = removePrefix(HEX_PREFIX)

inline fun <reified T> Any?.safeCast(): T? = this as? T

@Suppress("UNCHECKED_CAST")
fun <T> Any.unsafeCast(): T = this as T

fun BigInteger?.orZero(): BigInteger = this ?: BigInteger.ZERO
fun BigDecimal?.orZero(): BigDecimal = this ?: BigDecimal.ZERO
fun BigInteger.isZero() = signum() == 0
fun BigDecimal.isZero() = signum() == 0
fun BigDecimal.nullZero() = takeUnless { it.isZero() }
fun BigDecimal.equalTo(a: BigDecimal) = compareTo(a) == 0

fun <T : Comparable<T>> compareNullDesc(o1: T?, o2: T?): Int = compareValues(o2, o1)

fun BigDecimal.divideBy(divisor: BigDecimal, scale: Int? = null, defaultScale: Int = 18): BigDecimal {
    // Integer operands still need fractional precision unless the caller explicitly requested zero.
    val operandScale = maxOf(this.scale(), divisor.scale()).coerceAtMost(defaultScale)
    val precision = scale ?: operandScale.takeUnless { it == 0 } ?: defaultScale
    return divide(divisor, precision, RoundingMode.HALF_EVEN)
}

fun BigDecimal.safeDivide(divisor: BigDecimal, scale: Int? = null): BigDecimal =
    if (divisor.isZero()) BigDecimal.ZERO else divideBy(divisor, scale)

fun BigDecimal.formatFiatSuffix(): String {
    val (places, suffix) = when {
        this >= BigDecimal("1E12") -> 12 to "T"
        this >= BigDecimal("1E9") -> 9 to "B"
        this >= BigDecimal("1E6") -> 6 to "M"
        else -> 0 to ""
    }
    val formatter = DecimalFormat("#,##0.00").apply { roundingMode = RoundingMode.FLOOR }
    val display = formatter.format(movePointLeft(places))
    // Preserve the wallet's existing display of two fractional digits in non-Latin numerals.
    val wholeNumberSuffix = formatter.decimalFormatSymbols.decimalSeparator.toString() + "00"
    return display.removeSuffix(wholeNumberSuffix) + suffix
}
