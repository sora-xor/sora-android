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

import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsUpdateSubscription
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

interface ExploreHighlightsInteractor {
    /** The rows of the Explore page, ranked anew when the tokens, the pools or the prices change. */
    fun subscribeHighlights(): Flow<ExploreHighlights>

    /** Whether no pool is stored yet and the first ones are still on their way from the chain. */
    suspend fun arePoolsPending(): Boolean

    /** Returns when [arePoolsPending] is over: pools are stored, or the read of them has ended. */
    suspend fun awaitPools()
}

internal class ExploreHighlightsInteractorImpl(
    private val tokensInteractor: EcoSystemTokensInteractor,
    private val polkaswapRepository: PolkaswapRepository,
    private val poolsUpdateSubscription: PoolsUpdateSubscription,
) : ExploreHighlightsInteractor {

    override fun subscribeHighlights(): Flow<ExploreHighlights> =
        tokensInteractor.subscribeTokens().combine(pools) { tokens, (stored, pending) ->
            exploreHighlights(tokens, stored, pending)
        }

    override suspend fun arePoolsPending(): Boolean = pools.first().second

    override suspend fun awaitPools() {
        pools.first { (_, pending) -> !pending }
    }

    /**
     * The stored pools, and whether an empty list is still to be filled. The table is read anew when
     * the sync ends: what the sync has just written is then in the first list after it.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val pools: Flow<Pair<List<BasicPoolData>, Boolean>> =
        poolsUpdateSubscription.isPending.flatMapLatest { pending ->
            polkaswapRepository.subscribeBasicPools().map { it to (pending && it.isEmpty()) }
        }
}
