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

package jp.co.soramitsu.common_wallet.presentation.compose.states

import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.domain.model.CommonUserPoolData
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat

class PoolsListState(
    val pools: List<PoolsListItemState>
)

data class PoolsListItemState(
    val token1Icon: String,
    val token2Icon: String,
    val poolToken1Symbol: String,
    val poolToken2Symbol: String,
    val poolAmounts: String,
    val fiat: String,
    val fiatChange: String,
    val tokenIds: StringPair,
    val rewardTokenIconsList: List<String?>
)

fun mapPoolsData(
    poolsData: List<CommonUserPoolData>,
    numbersFormatter: NumbersFormatter,
    rewardTokenIconsList: List<List<String>> = emptyList()
): Pair<PoolsListState, Double?> {
    // Icons are matched by position. A partial list could attach a reward to the wrong pool.
    val icons = rewardTokenIconsList.takeIf { it.size == poolsData.size }
    var sum = 0.0
    // An empty list totals zero. A nonempty list without any prices has no known total.
    var hasValue = poolsData.isEmpty()
    val rows = poolsData.mapIndexed { index, pool ->
        val base = pool.basic.baseToken
        val target = pool.basic.targetToken
        val value = pool.currentFiat()
        if (value != null) {
            sum += value
            hasValue = true
        }
        val baseAmount = base.printBalance(pool.user.basePooled, numbersFormatter, AssetHolder.ROUNDING)
        val targetAmount = target.printBalance(pool.user.targetPooled, numbersFormatter, AssetHolder.ROUNDING)
        PoolsListItemState(
            poolToken1Symbol = base.symbol,
            poolToken2Symbol = target.symbol,
            poolAmounts = "$baseAmount - $targetAmount",
            token1Icon = base.iconUri(),
            token2Icon = target.iconUri(),
            fiat = value?.let { AmountFormat.fiatAtLeastCent(it, base.fiatSymbol.orEmpty(), numbersFormatter) }.orEmpty(),
            fiatChange = "",
            tokenIds = base.id to target.id,
            rewardTokenIconsList = icons?.get(index).orEmpty(),
        )
    }
    return PoolsListState(rows) to sum.takeIf { hasValue && it.isFinite() }
}
