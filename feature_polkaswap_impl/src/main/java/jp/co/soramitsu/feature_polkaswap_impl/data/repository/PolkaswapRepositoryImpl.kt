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

package jp.co.soramitsu.feature_polkaswap_impl.data.repository

import androidx.room.withTransaction
import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.PoolDex
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.WhitelistTokensManager
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.data.AssetLocalToAssetMapper
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.common_wallet.domain.model.CommonPoolData
import jp.co.soramitsu.common_wallet.domain.model.CommonUserPoolData
import jp.co.soramitsu.common_wallet.domain.model.LiquidityData
import jp.co.soramitsu.common_wallet.presentation.compose.util.PolkaswapFormulas.calculatePooledValue
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.BasicPoolLocal
import jp.co.soramitsu.core_db.model.UserPoolJoinedLocal
import jp.co.soramitsu.core_db.model.UserPoolJoinedLocalNullable
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapRepository
import jp.co.soramitsu.feature_polkaswap_impl.data.mappers.PoolLocalMapper
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletDatasource
import jp.co.soramitsu.sora.substrate.substrate.SubstrateCalls
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Leave room for the currency parameter under the 999-bind limit on older phones.
private const val POOL_TOKEN_BATCH_SIZE = 900

@ExperimentalCoroutinesApi
class PolkaswapRepositoryImpl @Inject constructor(
    private val datasource: WalletDatasource,
    private val db: AppDatabase,
    private val assetLocalToAssetMapper: AssetLocalToAssetMapper,
    blockExplorerManager: BlockExplorerManager,
    private val soraConfigManager: SoraConfigManager,
    private val substrateCalls: SubstrateCalls,
    private val whitelistTokensManager: WhitelistTokensManager,
) : PolkaswapRepository, PolkaswapBasicRepositoryImpl(db, blockExplorerManager) {

    /**
     * The pools Explore lists and searches. A pair with a token Polkaswap's blacklist hides is left
     * out. The list is read again whenever the token table changes, which is when a new blacklist
     * has been applied, so an open list follows it.
     */
    override fun subscribeBasicPools(): Flow<List<BasicPoolData>> {
        return db.poolDao().subscribeBasicPoolsWithToken().map { list ->
            val hidden = whitelistTokensManager.blacklistIds
            list.filter { it.basicPoolLocal.isDiscoverable(hidden) }.map { local ->
                PoolLocalMapper.mapBasicPoolTokenFiatLocal(
                    local,
                    assetLocalToAssetMapper,
                ) { getPoolStrategicBonusAPY(it) }
            }
        }.distinctUntilChanged()
    }

    override suspend fun getBasicPool(b: String, t: String): BasicPoolData? {
        val pool = db.poolDao().getBasicPool(b, t) ?: return null
        return pool.toPoolData(loadPoolTokens(sequenceOf(pool)))
    }

    override suspend fun poolFavoriteOn(ids: StringPair, account: SoraAccount) {
        db.poolDao().poolFavoriteOn(ids.first, ids.second, account.substrateAddress)
    }

    override suspend fun poolFavoriteOff(ids: StringPair, account: SoraAccount) {
        db.poolDao().poolFavoriteOff(ids.first, ids.second, account.substrateAddress)
    }

    override suspend fun updatePoolPosition(pools: Map<StringPair, Int>, account: SoraAccount) {
        db.withTransaction {
            pools.entries.forEach {
                db.poolDao().updatePoolPosition(
                    it.key.first, it.key.second, it.value, account.substrateAddress
                )
            }
        }
    }

    override suspend fun getBasicPools(): List<BasicPoolData> {
        val stored = db.poolDao().getBasicPools()
        val hidden = whitelistTokensManager.blacklistIds
        val pools = stored.filter { it.isDiscoverable(hidden) }
        val tokens = loadPoolTokens(pools.asSequence())
        return pools.map { it.toPoolData(tokens) }
    }

    // Only discovery hides these pairs. An owner must still be able to withdraw liquidity.
    private fun BasicPoolLocal.isDiscoverable(hidden: Set<String>) =
        tokenIdBase !in hidden && tokenIdTarget !in hidden

    override suspend fun getPoolBaseTokens(): List<PoolDex> {
        return db.poolDao().getPoolBaseTokens().map {
            PoolDex(it.base.dexId, it.base.tokenId, it.token.symbol)
        }
    }

    override fun getPolkaswapDisclaimerVisibility(): Flow<Boolean> {
        return datasource.getDisclaimerVisibility()
    }

    override suspend fun setPolkaswapDisclaimerVisibility(v: Boolean) {
        datasource.saveDisclaimerVisibility(v)
    }

    override fun subscribePoolOfAccount(
        address: String, baseTokenId: String, targetTokenId: String
    ): Flow<CommonPoolData?> {
        return getUserPool(baseTokenId, targetTokenId, address).map {
            mapPoolLocalToData(it)
        }
    }

    override suspend fun getPoolsCacheOfAccount(address: String): List<CommonUserPoolData> =
        mapUserPools(db.poolDao().getPoolsList(address))

    @OptIn(FlowPreview::class)
    override fun subscribePools(address: String): Flow<List<CommonUserPoolData>> =
        db.poolDao().subscribePoolsList(address).debounce(500).map { mapUserPools(it) }

    private suspend fun mapUserPools(pools: List<UserPoolJoinedLocal>): List<CommonUserPoolData> {
        val tokens = loadPoolTokens(pools.asSequence().map { it.basicPoolLocal })
        return pools.map { it.toPoolData(tokens) }
    }

    private suspend fun mapPoolLocalToData(
        poolLocal: UserPoolJoinedLocalNullable?,
    ): CommonPoolData? {
        if (poolLocal == null) return null
        val pool = poolLocal.basicPoolLocal
        val tokens = loadPoolTokens(sequenceOf(pool))
        val position = poolLocal.userPoolLocal ?: return CommonPoolData(pool.toPoolData(tokens), null)
        val data = UserPoolJoinedLocal(position, pool).toPoolData(tokens)
        return CommonPoolData(data.basic, data.user)
    }

    private fun BasicPoolLocal.toPoolData(tokens: Map<String, Token>) =
        PoolLocalMapper.mapBasicToPoolData(
            this,
            tokens.getValue(tokenIdBase),
            tokens.getValue(tokenIdTarget),
            getPoolStrategicBonusAPY(reservesAccount),
        )

    private fun UserPoolJoinedLocal.toPoolData(tokens: Map<String, Token>) =
        PoolLocalMapper.mapLocal(
            this,
            tokens.getValue(basicPoolLocal.tokenIdBase),
            tokens.getValue(basicPoolLocal.tokenIdTarget),
            getPoolStrategicBonusAPY(basicPoolLocal.reservesAccount),
        )

    /** Resolve shared tokens once per emission. SQL IN results have no guaranteed order. */
    private suspend fun loadPoolTokens(pools: Sequence<BasicPoolLocal>): Map<String, Token> {
        val ids = buildSet {
            for (pool in pools) {
                add(pool.tokenIdBase)
                add(pool.tokenIdTarget)
            }
        }
        if (ids.isEmpty()) return emptyMap()
        val currency = soraConfigManager.getSelectedCurrency()
        val dao = db.assetDao()
        val tokens = HashMap<String, Token>(ids.size)
        for (batch in ids.chunked(POOL_TOKEN_BATCH_SIZE)) {
            for (row in dao.getTokensByList(batch, currency.code)) {
                val id = row.token.id
                check(id in ids && id !in tokens) { "Unexpected pool token metadata" }
                tokens[id] = assetLocalToAssetMapper.map(row)
            }
        }
        check(tokens.size == ids.size) { "Incomplete pool token metadata" }
        return tokens
    }

    override fun subscribeLocalPoolReserves(
        address: String, baseTokenId: String, assetId: String
    ): Flow<LiquidityData?> {
        return getUserPool(baseTokenId, assetId, address).map { pool ->
            val userLocal = pool?.userPoolLocal
            if (userLocal == null) {
                null
            } else {
                val firstPooled = calculatePooledValue(
                    pool.basicPoolLocal.reserveBase,
                    userLocal.poolProvidersBalance,
                    pool.basicPoolLocal.totalIssuance,
                )
                val secondPooled = calculatePooledValue(
                    pool.basicPoolLocal.reserveTarget,
                    userLocal.poolProvidersBalance,
                    pool.basicPoolLocal.totalIssuance,
                )

                LiquidityData(
                    pool.basicPoolLocal.reserveBase,
                    pool.basicPoolLocal.reserveTarget,
                    firstPooled,
                    secondPooled,
                    getPoolStrategicBonusAPY(pool.basicPoolLocal.reservesAccount),
                )
            }
        }
    }
}
