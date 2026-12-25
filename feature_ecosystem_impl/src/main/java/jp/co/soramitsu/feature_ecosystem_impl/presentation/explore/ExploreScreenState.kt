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

package jp.co.soramitsu.feature_ecosystem_impl.presentation.explore

import jp.co.soramitsu.common_wallet.presentation.compose.BasicFarmListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.BasicPoolListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_blockexplorer_api.stats.NetworkStats
import jp.co.soramitsu.feature_ecosystem_impl.presentation.EcoSystemTokensState
import jp.co.soramitsu.ui_core.lit.LitCurve

/** The search over the whole catalog. */
internal data class ExploreScreenState(
    val isSearching: Boolean = false,
    val ecoSystemTokensState: EcoSystemTokensState? = null,
    val pools: List<BasicPoolListItemState> = emptyList(),
    val farms: List<BasicFarmListItemState> = emptyList(),
    val isLoading: Boolean = false,
)

/** The page itself: the largest tokens and pools. */
internal data class ExplorePageState(
    val tokens: List<Pair<String, AssetItemCardState>> = emptyList(),
    val pools: List<BasicPoolListItemState> = emptyList(),
    val pricesKnown: Boolean = false,
    val isLoading: Boolean = true,
    /** The first pools are still on their way from the chain. */
    val poolsPending: Boolean = false,
    /** The last 30 days of the listed tokens' prices, by token id; none for a token without a course. */
    val lines: Map<String, LitCurve> = emptyMap(),
    val network: NetworkStats? = null,
) {
    val poolsLoading get() = isLoading || poolsPending

    /** Without prices the tokens are ranked by the pools, so they wait for them too. */
    val tokensLoading get() = isLoading || (poolsPending && !pricesKnown)
}
