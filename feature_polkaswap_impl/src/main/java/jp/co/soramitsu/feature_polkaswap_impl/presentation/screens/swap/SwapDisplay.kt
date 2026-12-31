// SPDX-License-Identifier: Apache-2.0
package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap

import java.math.BigDecimal
import java.math.RoundingMode
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.WalletDisplayFormat
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat

internal object SwapDisplay {
    fun balance(token: Token, available: BigDecimal): String =
        AmountFormat.withFiat(WalletDisplayFormat.amount(available, 3), fiat(token, available))

    fun impact(percent: BigDecimal): String {
        val sign = when (percent.signum()) {
            -1 -> "−"
            1 -> "+"
            else -> ""
        }
        return "$sign${WalletDisplayFormat.amount(percent.abs(), 2)}%"
    }

    /** Preserve the exact quote and fee. Only the fiat estimate is rounded down to cents. */
    fun exact(amount: BigDecimal, symbol: String): String =
        "${WalletDisplayFormat.amount(amount, amount.scale().coerceAtLeast(0))} $symbol"

    fun fiat(token: Token, amount: BigDecimal?): String {
        val price = token.fiatPrice?.takeIf { it.isFinite() && it >= 0 } ?: return ""
        if (amount == null) return ""
        val value = amount * price.toBigDecimal()
        val cents = value.setScale(2, RoundingMode.DOWN)
        val symbol = token.fiatSymbol.orEmpty()
        if (cents.signum() == 0 && value.signum() > 0) return "<" + WalletDisplayFormat.fiat(.01, symbol)
        return symbol + WalletDisplayFormat.amount(cents, 2)
    }
}
