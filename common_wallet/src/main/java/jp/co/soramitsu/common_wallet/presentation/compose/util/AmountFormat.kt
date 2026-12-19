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

package jp.co.soramitsu.common_wallet.presentation.compose.util

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.calcFiat
import jp.co.soramitsu.common.domain.formatFiatAmount
import jp.co.soramitsu.common.domain.printFiat
import jp.co.soramitsu.common.util.NumbersFormatter

object AmountFormat {
    /** Keep an editable draft only if it fits. Only insignificant trailing zeros may be removed. */
    fun exactInput(value: BigDecimal?, precision: Int): BigDecimal? = when {
        value == null || value.scale() <= precision -> value
        value.stripTrailingZeros().scale() > precision -> null
        else -> value.setScale(precision)
    }

    /** No valuation without a price. A priced zero is distinct from a positive amount below one cent. */
    fun transactionFiat(token: Token, amount: BigDecimal?, nf: NumbersFormatter): String {
        val value = amount?.let { token.calcFiat(it) } ?: return ""
        if (!value.isFinite()) return ""
        return fiatAtLeastCent(value, token.fiatSymbol.orEmpty(), nf)
    }

    fun transactionBalance(asset: Asset, nf: NumbersFormatter, precision: Int) = withFiat(
        asset.printBalance(nf, withSymbol = false, precision = precision),
        transactionFiat(asset.token, asset.balance.transferable, nf),
    )

    fun getAssetBalanceText(asset: Asset, nf: NumbersFormatter, precision: Int) = withFiat(
        asset.printBalance(
            nf,
            withSymbol = false,
            precision = precision,
        ),
        asset.printFiat(nf)
    )

    /** "12.5 ($25)", or just "12.5" for a token without a fiat price, never "12.5 ()". */
    fun withFiat(amount: String, fiat: String): String =
        if (fiat.isBlank()) amount else "%s (%s)".format(amount, fiat)

    /** Every digit of an amount, with its symbol: what is sent is never rounded on the way to the screen. */
    fun exact(amount: BigDecimal, symbol: String, nf: NumbersFormatter): String {
        val value = amount.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
        // At least one optional place, so a whole amount keeps no separator.
        return "${nf.formatBigDecimal(value, value.scale().coerceAtLeast(1), checkFraction = false)} $symbol"
    }

    /** The smallest value printed as itself, as on the Wallet home. */
    const val SMALLEST_FIAT = 0.01

    /** A value as the Wallet home prints it: a positive value under a cent is "<$0.01", never "$0". */
    fun fiatAtLeastCent(value: Double, symbol: String, nf: NumbersFormatter): String =
        if (value > 0.0 && value < SMALLEST_FIAT) {
            "<" + formatFiatAmount(SMALLEST_FIAT, symbol, nf)
        } else {
            formatFiatAmount(value, symbol, nf)
        }
}
