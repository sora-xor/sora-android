// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.common.util

import java.util.Locale
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.domain.tokenIconUri
import org.junit.Assert.assertEquals
import org.junit.Test

class WalletDisplayFormatTest {
    private fun inLocale(locale: Locale, test: () -> Unit) {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(locale)
            test()
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test fun centsAndRoundingAreConsistentAcrossLabels() = inLocale(Locale.US) {
        with(WalletDisplayFormat) {
            assertEquals("$7,560.00", fiat(1_800_000 * .0042, "$"))
            assertEquals("$0.00", fiat(0.0, "$"))
            assertEquals("<$0.01", fiat(.0001, "$"))
            assertEquals("$0.0042", price(.0042, "$"))
            assertEquals("$0.02", price(.0215, "$"))
            assertEquals("−17.7%", percent(-.1769))
            assertEquals("+38.5%", percent(.3848))
            assertEquals("+0.04%", percent(.0004))
            assertEquals("−3.45%", percent(-.0345))
            assertEquals("$1,554.71", compactFiat(1554.7093, "$"))
            assertEquals("$2.45M", compactFiat(2_450_000.0, "$"))
            assertEquals("$2.4M", compactFiat(2_400_000.0, "$"))
            assertEquals("$940K", compactFiat(940_000.0, "$"))
            assertEquals("$999.9K", compactFiat(999_949.0, "$"))
            assertEquals("$1M", compactFiat(999_950.0, "$"))
            assertEquals("$1B", compactFiat(999_999_999.0, "$"))
            assertEquals("$940,000", poolValue(939_999.9999999999, "$"))
            assertEquals("$310,000.50", poolValue(310_000.5, "$"))
            assertEquals("<$0.01", poolValue(.0005, "$"))
            assertEquals("—", fiat(Double.NaN, "$"))
            assertEquals(Triple("$", "2,652", ".70"), fiatParts(2652.70, "$"))
        }
    }

    @Test fun tokenAmountsDoNotRoundUpOrDisappear() = inLocale(Locale.US) {
        assertEquals("512,000", WalletDisplayFormat.amount("512000.0000".toBigDecimal()))
        assertEquals("0.000000000000000001", WalletDisplayFormat.amount("1e-18".toBigDecimal()))
        assertEquals("19.303", WalletDisplayFormat.amount("19.3039".toBigDecimal(), 3))
    }

    @Test fun theSameThreadTracksLocaleChanges() = inLocale(Locale.US) {
        assertEquals("$1,234.50", WalletDisplayFormat.fiat(1234.5, "$"))
        inLocale(Locale.GERMANY) {
            assertEquals(Triple("€", "1${GROUPING_SEPARATOR}234", ".50"), WalletDisplayFormat.fiatParts(1234.5, "€"))
            assertEquals("12.5", WalletDisplayFormat.amount("12.50".toBigDecimal()))
        }
        assertEquals("1,234", WalletDisplayFormat.integer(1234))
    }

    /** The history list writes transfers with one formatter and swaps with the other. */
    @Test fun anAmountNeverReadsAsAnotherAmountOfTheOtherFormatter() {
        val other = NumbersFormatter()
        val amounts = listOf("1.234", "1234", "1234.5", "12.5", "125", "1234567.891").map { it.toBigDecimal() }
        for (tag in listOf("en", "de", "es", "tr", "in", "fr", "ru", "ja", "ar", "fa", "hi")) inLocale(Locale.forLanguageTag(tag)) {
            for (a in amounts) for (b in amounts) {
                val same = WalletDisplayFormat.amount(a) == other.formatBigDecimal(b, 8)
                assertEquals("$tag $a $b", false, same && a.compareTo(b) != 0)
            }
        }
    }

    @Test fun onlyExactAssetIdsGetBundledArtwork() {
        val id = "0x020004" + "0".repeat(58)
        assertEquals("file:///android_asset/tokens/val.png", tokenIconUri(id, DEFAULT_ICON_URI))
        assertEquals("file:///custom.svg", tokenIconUri(id, "file:///custom.svg"))
        assertEquals(DEFAULT_ICON_URI, tokenIconUri("VAL", null))
        assertEquals(DEFAULT_ICON_URI, tokenIconUri(id + "0", null))
    }
}
