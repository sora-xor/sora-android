// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap

import java.math.BigDecimal
import java.util.Locale
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.GROUPING_SEPARATOR
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class SwapDisplayTest {
    private val locale = Locale.getDefault()
    private val xor = Token("xor", "SORA", "XOR", 18, true, null, .0042, null, "$")
    private val validator = xor.copy(id = "val", symbol = "VAL", fiatPrice = .0215)

    @Before fun useEnglish() = Locale.setDefault(Locale.US)
    @After fun restoreLocale() = Locale.setDefault(locale)

    @Test fun quoteAndNetworkFeeKeepExactTokenPrecision() {
        assertEquals("19.303 VAL", SwapDisplay.exact(BigDecimal("19.3030"), "VAL"))
        assertEquals("0.000000000000000001 XOR", SwapDisplay.exact(BigDecimal("1e-18"), "XOR"))
        assertEquals("<$0.01", SwapDisplay.fiat(xor, BigDecimal("0.0007")))
        assertEquals("$0.41", SwapDisplay.fiat(validator, BigDecimal("19.4")))
        assertEquals("−0.51%", SwapDisplay.impact(BigDecimal("-0.51")))
    }

    @Test fun balanceKeepsTheDecimalPointAndOmitsMissingFiat() {
        assertEquals("512,000 ($2,150.4)", SwapDisplay.balance(xor, BigDecimal("512000")))
        assertEquals("41,000 ($881.5)", SwapDisplay.balance(validator, BigDecimal("41000")))
        Locale.setDefault(Locale.GERMANY)
        assertEquals("−0.51%", SwapDisplay.impact(BigDecimal("-0.51")))
        assertEquals("1${GROUPING_SEPARATOR}234.567", SwapDisplay.balance(xor.copy(fiatPrice = null), BigDecimal("1234.5678")))
    }
}
