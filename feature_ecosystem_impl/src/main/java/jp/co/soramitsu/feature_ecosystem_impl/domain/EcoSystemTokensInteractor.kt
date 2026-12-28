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

import jp.co.soramitsu.androidfoundation.format.compareNullDesc
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withTimeoutOrNull

interface EcoSystemTokensInteractor {
    /** The listed tokens. The first value waits for the liquidity, though not longer than [LIQUIDITY_WAIT_MILLIS]. */
    fun subscribeTokens(): Flow<EcoSystemTokens>

    suspend fun getTokensWithTvl(): EcoSystemTokens

    companion object {
        const val LIQUIDITY_WAIT_MILLIS = 8_000L
    }
}

internal class EcoSystemTokensInteractorImpl(
    private val assetsRepository: AssetsRepository,
    private val blockExplorerManager: BlockExplorerManager,
) : EcoSystemTokensInteractor {

    /** The indexer's last answer in this session. A later read that fails does not take it back. */
    @Volatile
    private var answered: Map<String, Double>? = null

    override fun subscribeTokens(): Flow<EcoSystemTokens> =
        assetsRepository.subscribeTokensList().combine(liquidity, ::withLiquidity)

    override suspend fun getTokensWithTvl(): EcoSystemTokens {
        val tokens = assetsRepository.tokensList()
        return withLiquidity(tokens, readLiquidity(tokens))
    }

    private val liquidity: Flow<Map<String, Double>> = channelFlow {
        val before = answered
        if (before != null) send(before)
        val read = async { readLiquidity(assetsRepository.tokensList()) }
        // An indexer that does not answer must not hold back what the chain already told.
        if (before == null) {
            withTimeoutOrNull(EcoSystemTokensInteractor.LIQUIDITY_WAIT_MILLIS) { read.join() } ?: send(emptyMap())
        }
        send(read.await())
    }.distinctUntilChanged()

    private suspend fun readLiquidity(tokens: List<Token>): Map<String, Double> {
        val read = blockExplorerManager.getTokensLiquidity(tokens.map { it.id }).toMap()
        if (read.isNotEmpty() || answered == null) answered = read
        return answered.orEmpty()
    }

    private fun withLiquidity(tokens: List<Token>, liquidity: Map<String, Double>) = EcoSystemTokens(
        tokens = tokens.map { EcoSystemToken(it, liquidity[it.id]) }
            .sortedWith { o1, o2 -> compareNullDesc(o1.liquidityFiat, o2.liquidityFiat) },
    )
}
