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

package jp.co.soramitsu.common_wallet.domain.model

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.calcAmount
import jp.co.soramitsu.common.domain.fiatChange

data class CommonUserPoolData(
    val basic: BasicPoolData,
    val user: UserPoolData,
) {
    internal fun currentFiat(): Double? = currentFiat(basic, user)

    fun printFiat(): Pair<Double, Double>? = printFiatInternal(basic, user)
}

data class CommonPoolData(
    val basic: BasicPoolData,
    val user: UserPoolData?,
) {
    fun printFiat(): Pair<Double, Double>? = printFiatInternal(basic, user)
}

data class UserPoolData(
    val basePooled: BigDecimal,
    val targetPooled: BigDecimal,
    val poolShare: Double,
    val poolProvidersBalance: BigDecimal,
    val favorite: Boolean,
    val sort: Int,
)

val List<CommonUserPoolData>.fiatSymbol: String
    get() {
        return getOrNull(0)?.basic?.fiatSymbol ?: OptionsProvider.fiatSymbol
    }

private fun currentFiat(basic: BasicPoolData, user: UserPoolData): Double? {
    val basePrice = basic.baseToken.fiatPrice ?: return null
    val targetPrice = basic.targetToken.fiatPrice ?: return null
    if (basePrice < 0 || targetPrice < 0 || user.basePooled.signum() < 0 || user.targetPooled.signum() < 0) return null
    val value = calcAmount(basePrice, user.basePooled) + calcAmount(targetPrice, user.targetPooled)
    return value.takeIf(Double::isFinite)
}

private fun printFiatInternal(basic: BasicPoolData, user: UserPoolData?): Pair<Double, Double>? {
    if (user == null) return null
    val newPoolFiat = currentFiat(basic, user) ?: return null
    val change1 = basic.baseToken.fiatPriceChange ?: 0.0
    val change2 = basic.targetToken.fiatPriceChange ?: 0.0
    val price1 = basic.baseToken.fiatPrice ?: return null
    val price2 = basic.targetToken.fiatPrice ?: return null
    val oldPoolFiat = calcAmount(price1 / (1 + change1), user.basePooled) +
        calcAmount(price2 / (1 + change2), user.targetPooled)
    val changePool = fiatChange(oldPoolFiat, newPoolFiat)
    return newPoolFiat to changePool
}

fun BasicPoolData.isFilterMatch(filter: String): Boolean {
    if (filter.isEmpty()) return true
    val query = filter.lowercase()
    fun matches(token: Token) = query in token.name.lowercase() ||
        query in token.symbol.lowercase() ||
        query in token.id.lowercase()

    return matches(targetToken) || matches(baseToken)
}
