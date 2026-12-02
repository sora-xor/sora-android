/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.common.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.OptionsProvider.nbspace
import kotlin.math.absoluteValue
import kotlin.math.pow

private const val DECIMAL_PATTERN_BASE = "###,###."

private const val DEFAULT_PRECISION = 2

val GROUPING_SEPARATOR: Char
    get() = groupingSeparator(Locale.getDefault())

private val arabicLocale = Locale.forLanguageTag("ar")

private fun groupingSeparator(locale: Locale) = if (locale == arabicLocale) ',' else nbspace

const val DECIMAL_SEPARATOR = '.'

// DecimalFormat is mutable. Each thread lazily fills only the wallet precisions it uses.
private class DecimalFormats(val locale: Locale) {
    val byPrecision = arrayOfNulls<DecimalFormat>(OptionsProvider.defaultScale + 1)
}

private val decimalFormats = ThreadLocal<DecimalFormats>()

class NumbersFormatter {
    fun format(num: BigDecimal, code: String): String {
        val formatter = NumberFormat.getCurrencyInstance(Locale.getDefault())
        formatter.currency = Currency.getInstance(code)

        return formatter.format(num)
    }

    fun format(
        num: Double,
        precision: Int = DEFAULT_PRECISION,
        checkFraction: Boolean = false,
    ): String {
        val newPrecision = if (checkFraction) {
            var nubs = num.absoluteValue
            if (nubs > 0 && nubs < 10.0.pow(-precision)) {
                var p = 1
                val scale = OptionsProvider.defaultScale
                while (p < scale) {
                    nubs *= 10
                    if (nubs > 1) {
                        break
                    }
                    p++
                }
                p.coerceAtLeast(precision)
            } else {
                precision
            }
        } else {
            precision
        }
        return decimalFormatterFor(newPrecision).format(num)
    }

    fun formatBigDecimal(
        num: BigDecimal,
        precision: Int = DEFAULT_PRECISION,
        checkFraction: Boolean = true
    ): String {
        require(precision >= 0)
        val newPrecision = if (checkFraction && num.scale() > precision && num.signum() != 0) {
            // For a nonzero decimal the first significant place after the point is scale - digits + 1.
            maxOf(precision, num.scale() - num.precision() + 1)
        } else precision
        return decimalFormatterFor(newPrecision).format(num)
    }

    private fun decimalFormatterFor(precision: Int): DecimalFormat {
        val locale = Locale.getDefault()
        val formats = decimalFormats.get()?.takeIf { it.locale == locale }
            ?: DecimalFormats(locale).also { decimalFormats.set(it) }
        formats.byPrecision.getOrNull(precision)?.let { return it }
        require(precision >= 0)
        val symbols = DecimalFormatSymbols(locale).apply {
            groupingSeparator = groupingSeparator(locale)
            decimalSeparator = DECIMAL_SEPARATOR
        }
        // A trailing point in the original zero-precision pattern is visible on some runtimes.
        val pattern = if (precision == 0) DECIMAL_PATTERN_BASE else "${DECIMAL_PATTERN_BASE}#"
        return DecimalFormat(pattern, symbols).apply {
            maximumFractionDigits = precision
            roundingMode = RoundingMode.FLOOR
            if (precision < formats.byPrecision.size) formats.byPrecision[precision] = this
        }
    }
}
