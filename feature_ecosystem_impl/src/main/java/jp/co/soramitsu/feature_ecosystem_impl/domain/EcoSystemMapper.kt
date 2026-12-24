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

package jp.co.soramitsu.feature_ecosystem_impl.domain

import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.format.formatFiatSuffix
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.domain.printFiat
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.StringTriple
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.common_wallet.presentation.compose.BasicFarmListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.BasicPoolListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapTokensToCardState
import jp.co.soramitsu.demeter.domain.DemeterFarmingBasicPool

/**
 * The rows of the Explore page and its search. Without prices a row has no rank number and nothing
 * in dollars: a token shows its symbol and a pool what it holds of its base token.
 */
class EcoSystemMapper @Inject constructor(
    private val numbersFormatter: NumbersFormatter,
) {
    fun mapToken(item: EcoSystemToken, rank: Int, pricesKnown: Boolean): Pair<String, AssetItemCardState> {
        val token = if (pricesKnown) item.token else item.token.copy(fiatPrice = null, fiatPriceChange = null)
        val row = mapTokensToCardState(listOf(token to item.liquidityFiat?.toBigDecimal()), numbersFormatter).single()
        return number(rank, pricesKnown) to if (pricesKnown) row else row.copy(assetAmount = token.symbol)
    }

    fun mapPool(pool: BasicPoolData, rank: Int, pricesKnown: Boolean) = BasicPoolListItemState(
        ids = pool.baseToken.id to pool.targetToken.id,
        number = number(rank, pricesKnown),
        token1Icon = pool.baseToken.iconUri(),
        token2Icon = pool.targetToken.iconUri(),
        text1 = "%s-%s".format(pool.baseToken.symbol, pool.targetToken.symbol),
        text2 = if (pricesKnown) {
            pool.baseToken.printFiat(pool.tvl?.formatFiatSuffix()).orEmpty()
        } else {
            "%s %s".format(pool.baseReserves.formatFiatSuffix(), pool.baseToken.symbol)
        },
        text3 = pool.sbapy?.let(::percent).orEmpty(),
    )

    fun mapFarm(farm: DemeterFarmingBasicPool, rank: Int, pricesKnown: Boolean) = BasicFarmListItemState(
        StringTriple(farm.tokenBase.id, farm.tokenTarget.id, farm.tokenReward.id),
        number = number(rank, pricesKnown),
        token1Icon = farm.tokenBase.iconUri(),
        token2Icon = farm.tokenTarget.iconUri(),
        rewardTokenIcon = farm.tokenReward.iconUri(),
        rewardTokenSymbol = farm.tokenReward.symbol,
        text1 = "%s-%s".format(farm.tokenBase.symbol, farm.tokenTarget.symbol),
        text2 = if (pricesKnown) farm.tokenBase.printFiat(farm.tvl.formatFiatSuffix()).orEmpty() else "",
        text3 = percent(farm.apr),
    )

    private fun number(rank: Int, pricesKnown: Boolean) = if (pricesKnown) rank.toString() else ""

    private fun percent(value: Double) = "%s%%".format(numbersFormatter.format(value, 2))
}
