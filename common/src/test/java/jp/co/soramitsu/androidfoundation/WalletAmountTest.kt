package jp.co.soramitsu.androidfoundation

import java.math.BigDecimal
import java.util.Locale
import jp.co.soramitsu.androidfoundation.format.compareNullDesc
import jp.co.soramitsu.androidfoundation.format.divideBy
import jp.co.soramitsu.androidfoundation.format.equalTo
import jp.co.soramitsu.androidfoundation.format.formatFiatSuffix
import jp.co.soramitsu.androidfoundation.format.nullZero
import jp.co.soramitsu.androidfoundation.format.safeDivide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletAmountTest {
    @Test
    fun divisionPreservesOperandPrecisionAndCapsTheDefaultScale() {
        val one = BigDecimal.ONE
        assertEquals(BigDecimal("0.333333333333333333"), one.divideBy(BigDecimal("3")))
        assertEquals(BigDecimal("0.333"), one.divideBy(BigDecimal("3.000")))
        assertEquals(BigDecimal("0.33"), BigDecimal("1.0000").divideBy(BigDecimal("3"), defaultScale = 2))
        assertEquals(BigDecimal("0.333333333333333333"), one.setScale(30).divideBy(BigDecimal("3")))
    }

    @Test
    fun normalizedWholeNumbersKeepFractionalResultsUnlessScaleIsExplicit() {
        val first = BigDecimal("100").stripTrailingZeros()
        val second = BigDecimal("200").stripTrailingZeros()
        assertEquals(BigDecimal("0.500000000000000000"), first.divideBy(second))
        assertEquals(BigDecimal("-0.5000"), first.negate().divideBy(second, defaultScale = 4))
        assertEquals(BigDecimal("0.500"), first.safeDivide(BigDecimal("200.000")))
        assertEquals(BigDecimal.ZERO, first.divideBy(second, scale = 0))
    }

    @Test
    fun explicitPrecisionRoundsHalfEvenIncludingZeroDecimalPlaces() {
        assertEquals(BigDecimal("0.12"), BigDecimal.ONE.divideBy(BigDecimal("8"), scale = 2))
        assertEquals(BigDecimal("0.38"), BigDecimal("3").divideBy(BigDecimal("8"), scale = 2))
        assertEquals(BigDecimal("2"), BigDecimal("5.00").divideBy(BigDecimal("2"), scale = 0))
        assertEquals(BigDecimal("-4"), BigDecimal("-7").safeDivide(BigDecimal("2"), scale = 0))
    }

    @Test
    fun zerosAtDifferentScalesAndMissingPricesStayDistinct() {
        val zero = BigDecimal("0.0000")
        assertNull(zero.nullZero())
        assertTrue(BigDecimal.ONE.equalTo(BigDecimal("1.00")))
        assertEquals(BigDecimal.ZERO, BigDecimal.ONE.safeDivide(zero))
        val prices = listOf(null, zero, BigDecimal.ONE, null)
        assertEquals(listOf(BigDecimal.ONE, zero, null, null), prices.sortedWith(::compareNullDesc))
        assertEquals(0, compareNullDesc(1.5, 1.5))
    }

    @Test
    fun abbreviatedAmountsUseLocalSeparatorsAndRoundDown() {
        val category = Locale.Category.FORMAT
        val previous = Locale.getDefault(category)
        try {
            Locale.setDefault(category, Locale.US)
            assertEquals("999,999.99", BigDecimal("999999.999").formatFiatSuffix())
            assertEquals("1M", BigDecimal("1000000").formatFiatSuffix())
            assertEquals("1.20M", BigDecimal("1209999").formatFiatSuffix())
            assertEquals("2.30B", BigDecimal("2300000000").formatFiatSuffix())
            assertEquals("3T", BigDecimal("3000000000000").formatFiatSuffix())
            assertEquals("-0.01", BigDecimal("-0.001").formatFiatSuffix())
            Locale.setDefault(category, Locale.GERMANY)
            assertEquals("1.234,56", BigDecimal("1234.569").formatFiatSuffix())
            assertEquals("1,20M", BigDecimal("1209999").formatFiatSuffix())
            Locale.setDefault(category, Locale.forLanguageTag("ar-EG-u-nu-arab"))
            assertEquals("١٫٠٠M", BigDecimal("1000000").formatFiatSuffix())
        } finally {
            Locale.setDefault(category, previous)
        }
    }
}
