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
import java.math.BigDecimal
import java.math.BigInteger
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.common.data.network.dto.SwapFeeDto
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.WhitelistTokensManager
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.common_wallet.domain.model.LiquidityData
import jp.co.soramitsu.common_wallet.domain.model.WithDesired
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.BasicPoolLocal
import jp.co.soramitsu.core_db.model.PoolBaseTokenLocal
import jp.co.soramitsu.core_db.model.TokenBalanceMetadata
import jp.co.soramitsu.core_db.model.UserPoolJoinedLocal
import jp.co.soramitsu.core_db.model.UserPoolLocal
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapSubscriptionRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.model.SwapQuote
import jp.co.soramitsu.feature_polkaswap_impl.data.mappers.SwapMarketMapper
import jp.co.soramitsu.sora.substrate.request.StateKeys
import jp.co.soramitsu.sora.substrate.runtime.Pallete
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import jp.co.soramitsu.sora.substrate.runtime.Storage
import jp.co.soramitsu.sora.substrate.runtime.assetIdFromKey
import jp.co.soramitsu.sora.substrate.runtime.mapToToken
import jp.co.soramitsu.sora.substrate.runtime.poolPropertiesKey
import jp.co.soramitsu.sora.substrate.runtime.poolTotalIssuanceKey
import jp.co.soramitsu.sora.substrate.runtime.reservesKey
import jp.co.soramitsu.sora.substrate.runtime.reservesKeyToken
import jp.co.soramitsu.sora.substrate.runtime.takeInt32
import jp.co.soramitsu.sora.substrate.substrate.PoolPropertiesResponse
import jp.co.soramitsu.sora.substrate.substrate.SubstrateApi
import jp.co.soramitsu.sora.substrate.substrate.SubstrateCalls
import jp.co.soramitsu.sora.substrate.substrate.TotalIssuance
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.composite.Struct
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.fromHex
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.executeAsyncMapped
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.nonNull
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.pojo
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.pojoList
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.RuntimeRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.storage.GetStorageRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class PolkaswapSubscriptionRepositoryImpl @Inject constructor(
    private val db: AppDatabase,
    private val wsConnection: SubstrateApi,
    private val marketMapper: SwapMarketMapper,
    private val substrateCalls: SubstrateCalls,
    private val blockExplorerManager: BlockExplorerManager,
    private val runtimeManager: RuntimeManager,
    private val socketService: SocketService,
    private val whitelistTokensManager: WhitelistTokensManager,
) : PolkaswapSubscriptionRepository,
    PolkaswapBasicRepositoryImpl(db, blockExplorerManager) {

    private suspend fun getPoolBaseTokens(): List<Pair<Int, String>> {
        val metadataStorage =
            runtimeManager.getRuntimeSnapshot().metadata
                .module(Pallete.DEX_MANAGER.palletName)
                .storage(Storage.DEX_INFOS.storageName)
        val partialKey = metadataStorage.storageKey()
        return runCatching {
            socketService.executeAsyncMapped(
                request = StateKeys(listOf(partialKey)),
                mapper = pojoList<String>().nonNull()
            ).let { storageKeys ->
                storageKeys.mapNotNull { storageKey ->
                    socketService.executeAsyncMapped(
                        request = GetStorageRequest(listOf(storageKey)),
                        mapper = pojo<String>().nonNull(),
                    )
                        .let { storage ->
                            val storageType = metadataStorage.type.value!!
                            val storageRawData =
                                storageType.fromHex(runtimeManager.getRuntimeSnapshot(), storage)
                            (storageRawData as? Struct.Instance)?.let { instance ->
                                instance.mapToToken("baseAssetId")?.let { token ->
                                    storageKey.takeInt32() to token
                                }
                            }
                        }
                }
            }
        }
            .onFailure(WalletDiagnostics::recordException)
            .getOrThrow()
    }

    /** The base token of every DEX of the chain, read anew. A failed read leaves the stored ones. */
    private suspend fun storePoolBaseTokens() {
        val baseTokens = getPoolBaseTokens()
        db.withTransaction {
            db.poolDao().clearPoolBaseTokens()
            db.poolDao().insertPoolBaseTokens(
                baseTokens.map {
                    PoolBaseTokenLocal(
                        tokenId = it.second,
                        dexId = it.first,
                    )
                }
            )
        }
    }

    override suspend fun updateAccountPools(address: String) {
        blockExplorerManager.updatePoolsSbApy()
        storePoolBaseTokens()
        // pools
        val pools = mutableListOf<UserPoolJoinedLocal>()
        val tokensIds = wsConnection.getUserPoolsTokenIds(address)
        val poolsLocal = db.poolDao().getPoolsList(address)
        var count = poolsLocal.size
        val poolsPositionAndFavorite = poolsLocal.associate {
            (it.userPoolLocal.userTokenIdTarget + it.userPoolLocal.userTokenIdBase) to (it.userPoolLocal.sortOrder to it.userPoolLocal.favorite)
        }
        val context = currentCoroutineContext()
        tokensIds.forEach { pair ->
            val xorPrecision =
                requireNotNull(db.assetDao().getPrecisionOfToken(pair.first))

            val poolData = wsConnection.getUserPoolsData(address, pair.first, pair.second)
            val targetIds = poolData.mapTo(mutableSetOf()) { it.assetId }
            val tokens = loadTargetTokens(targetIds)
            for (poolDataDto in poolData) {
                context.ensureActive()
                val token = tokens[poolDataDto.assetId] ?: continue
                if (!ownedPoolKept(token.whitelistName, poolDataDto.assetId, whitelistTokensManager.blacklistIds)) continue

                val basicPoolLocal =
                    BasicPoolLocal(
                        tokenIdBase = pair.first,
                        tokenIdTarget = poolDataDto.assetId,
                        reserveBase = mapBalance(
                            poolDataDto.reservesFirst,
                            xorPrecision
                        ),
                        reserveTarget = mapBalance(
                            poolDataDto.reservesSecond,
                            token.precision
                        ),
                        totalIssuance = mapBalance(
                            poolDataDto.totalIssuance,
                            xorPrecision
                        ),
                        reservesAccount = poolDataDto.reservesAccount,
                    )
                val userPoolLocal =
                    UserPoolLocal(
                        accountAddress = address,
                        userTokenIdBase = pair.first,
                        userTokenIdTarget = poolDataDto.assetId,
                        poolProvidersBalance = mapBalance(
                            poolDataDto.poolProvidersBalance,
                            xorPrecision
                        ),
                        favorite = poolsPositionAndFavorite[poolDataDto.assetId + pair.first]?.second
                            ?: true,
                        sortOrder = poolsPositionAndFavorite[poolDataDto.assetId + pair.first]?.first
                            ?: ++count,
                    )

                pools.add(
                    UserPoolJoinedLocal(
                        userPoolLocal = userPoolLocal,
                        basicPoolLocal = basicPoolLocal,
                    )
                )
            }
        }

        db.withTransaction {
            db.poolDao().clearTable(address)
            db.poolDao().insertBasicPools(
                pools.map {
                    it.basicPoolLocal
                }
            )
            db.poolDao().insertUserPools(
                pools.map {
                    it.userPoolLocal
                }
            )
        }
    }

    private suspend fun loadTargetTokens(targetIds: Set<String>): Map<String, TokenBalanceMetadata> {
        if (targetIds.isEmpty()) return emptyMap()
        val dao = db.assetDao()
        val tokens = HashMap<String, TokenBalanceMetadata>(targetIds.size)
        // Stay below the 999 bind parameter limit on older SQLite versions.
        for (batch in targetIds.chunked(900)) {
            dao.getTokenBalanceMetadataByIds(batch).associateByTo(tokens) { it.id }
        }
        return tokens
    }

    override suspend fun getRemotePoolReserves(
        tokenFromId: String,
        tokenFromPrecision: Int,
        tokenToId: String,
        tokenToPrecision: Int,
        enabled: Boolean,
        presented: Boolean,
    ): LiquidityData {
        return if (presented || enabled) {
            val (reservesFirst, reservesSecond) = wsConnection.getPoolReserves(
                tokenFromId,
                tokenToId,
            ) ?: (BigInteger.ZERO to BigInteger.ZERO)

            val poolLocal = db.poolDao().getBasicPool(tokenFromId, tokenToId)

            LiquidityData(
                firstReserves = mapBalance(reservesFirst, tokenFromPrecision),
                secondReserves = mapBalance(reservesSecond, tokenToPrecision),
                firstPooled = mapBalance(BigInteger.ZERO, tokenFromPrecision),
                secondPooled = mapBalance(BigInteger.ZERO, tokenToPrecision),
                sbApy = poolLocal?.reservesAccount?.let {
                    getPoolStrategicBonusAPY(it)?.times(100)
                },
            )
        } else {
            LiquidityData()
        }
    }

    override suspend fun getSwapQuote(
        tokenFrom: Token,
        tokenTo: Token,
        amount: BigDecimal,
        swapVariant: WithDesired,
        markets: List<Market>,
        dexId: Int,
    ): SwapQuote? {
        // The RPC accepts the fixed side in atomic units and returns the other side.
        val fixed = if (swapVariant == WithDesired.INPUT) tokenFrom else tokenTo
        val quoted = if (swapVariant == WithDesired.INPUT) tokenTo else tokenFrom
        if (amount.signum() <= 0 || amount.stripTrailingZeros().scale() > fixed.precision) return null
        val response = socketService.executeAsyncMapped(
            request = RuntimeRequest(
                "liquidityProxy_quote",
                listOf(
                    dexId,
                    tokenFrom.id,
                    tokenTo.id,
                    mapBalance(amount, fixed.precision).toString(),
                    swapVariant.backString,
                    marketMapper.mapMarketsToStrings(markets),
                    marketMapper.mapMarketsToFilter(markets),
                )
            ),
            mapper = pojo<SwapFeeDto>(),
        ).result
        return response?.let {
            SwapQuote(
                mapBalance(it.amount, quoted.precision),
                it.route,
                it.amountWithoutImpact?.takeIf { value -> value.isJsonPrimitive }
                    ?.asString?.takeIf { value -> value.length in 1..39 && value.all { digit -> digit in '0'..'9' } }
                    ?.toBigIntegerOrNull()?.takeIf { value -> value.signum() > 0 && value.bitLength() <= 128 }
                    ?.let { value -> mapBalance(value, quoted.precision) },
            )
        }
    }

    /**
     * Every listed pool of the chain, as one snapshot of its reserves. The reads are batched: the chain
     * has more than 400 pools, and three reads for each, one after the other, took minutes on a first
     * launch. Nothing stored changes unless the whole read succeeded.
     */
    override suspend fun updateBasicPools() {
        val runtime = runtimeManager.getRuntimeSnapshot()
        // Without the DEXes no pool can be asked for, and an empty list would say that there are none.
        val bases = db.poolDao().getPoolBaseTokens().ifEmpty {
            storePoolBaseTokens()
            db.poolDao().getPoolBaseTokens()
        }
        val candidates = bases.flatMap { base ->
            substrateCalls.getStateKeys(runtime.reservesKeyToken(base.base.tokenId)).map { key ->
                Triple(base, key, key.assetIdFromKey())
            }
        }
        // A target can occur on multiple DEXes.
        val targetIds = candidates.mapTo(mutableSetOf()) { it.third }
        val tokens = loadTargetTokens(targetIds)
        val listed = candidates.mapNotNull { (base, reservesKey, target) ->
            val token = tokens[target] ?: return@mapNotNull null
            if (token.whitelistName.isEmpty()) return@mapNotNull null
            ListedPool(reservesKey, base.base.tokenId, base.token.precision, target, token.precision)
        }
        val (reserves, properties) = coroutineScope {
            listOf(
                listed.map { it.reservesKey },
                listed.map { runtime.poolPropertiesKey(it.base, it.target.fromHex()) },
            ).map { keys -> async { substrateCalls.getStorageValues(keys) } }.awaitAll()
        }
        val accounts = properties.map { hex ->
            hex?.let { PoolPropertiesResponse.read(it.fromHex())[PoolPropertiesResponse.first] }
        }
        val known = accounts.filterNotNull()
        val issuances = known.map(ByteArray::toHexString)
            .zip(substrateCalls.getStorageValues(known.map(runtime::poolTotalIssuanceKey))).toMap()
        val reservesType = runtime.metadata.module(Pallete.POOL_XYK.palletName)
            .storage(Storage.RESERVES.storageName).type.value
        val list = listed.mapIndexedNotNull { index, pool ->
            val (base, target) = reserves[index]
                ?.let { reservesType?.fromHex(runtime, it) }
                ?.safeCast<List<BigInteger>>() ?: return@mapIndexedNotNull null
            val account = accounts[index]
            val issuance = account?.let { issuances[it.toHexString()] }
                ?.let { TotalIssuance.read(it.fromHex())[TotalIssuance.totalIssuance] }
            BasicPoolLocal(
                pool.base,
                pool.target,
                mapBalance(base, pool.basePrecision),
                mapBalance(target, pool.targetPrecision),
                issuance?.let { mapBalance(it, pool.basePrecision) } ?: BigDecimal.ZERO,
                account?.let { runtimeManager.toSoraAddress(it) } ?: "",
            )
        }
        // A pool an account has liquidity in is kept, listed or not: its row holds the account's. In one
        // transaction, because the account's pools are stored at the same time on a first launch.
        db.withTransaction {
            val kept = (list + db.poolDao().getOwnedBasicPools()).mapTo(HashSet()) { it.tokenIdBase to it.tokenIdTarget }
            db.poolDao().deleteBasicPools(
                db.poolDao().getBasicPools().filterNot { (it.tokenIdBase to it.tokenIdTarget) in kept }
            )
            db.poolDao().insertBasicPools(list)
        }
    }

    private class ListedPool(
        val reservesKey: String,
        val base: String,
        val basePrecision: Int,
        val target: String,
        val targetPrecision: Int,
    )

    override fun subscribeToBasicPools(): Flow<String> = flow {
        val flows = db.poolDao().getPoolBaseTokens().map { token ->
            subscribeBasicPoolsOfToken(token.base.tokenId).flatMapLatest {
                val poolsFlow = it.map { triple ->
                    subscribeToPoolData(triple.first, triple.second.fromHex(), triple.third)
                }
                if (poolsFlow.isEmpty()) flowOf("") else combine(poolsFlow) { "combined" }
            }
        }
        val combined = if (flows.isEmpty())
            flowOf("")
        else
            combine(flows) {
                it.getOrElse(0) { "" }
            }
        emitAll(combined)
    }

    private fun subscribeBasicPoolsOfToken(tokenId: String): Flow<List<Triple<String, String, ByteArray>>> = flow {
        val key = runtimeManager.getRuntimeSnapshot().reservesKeyToken(tokenId)
        val flows = substrateCalls.getStateKeys(key).mapNotNull { storageKey ->
            val targetToken = storageKey.assetIdFromKey()
            val whitelisted =
                db.assetDao().getWhitelistOfToken(targetToken).isNullOrEmpty().not()
            val reserve = getReserveAccountOfPool(tokenId, targetToken)
            if (whitelisted && reserve != null) {
                substrateCalls.observeStorage(storageKey).map {
                    Triple(tokenId, targetToken, reserve)
                }
            } else {
                null
            }
        }
        val combined = if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { it.toList() }
        emitAll(combined)
    }

    override fun subscribeToPoolsAssets(address: String): Flow<String> {
        val flow = flow {
            val keys = wsConnection.getUserPoolsTokenIdsKeys(address)
            val flows = keys.map {
                substrateCalls.observeStorage(it)
            }
            val combined = if (flows.isEmpty()) flowOf("") else combine(flows) {
                it.getOrElse(0) { "" }
            }
            emitAll(combined)
        }
        return flow
    }

    override fun subscribeToPoolsData(address: String): Flow<String> = flow {
        val tokensPair = wsConnection.getUserPoolsTokenIds(address)
        val poolsFlow = if (tokensPair.isEmpty()) {
            flowOf("")
        } else {
            val flows = tokensPair.map { tokenPair ->
                tokenPair.second.mapNotNull { tToken ->
                    getReserveAccountOfPool(
                        tokenPair.first,
                        tToken.toHexString(),
                    )?.let { resAccount ->
                        subscribeToPoolData(tokenPair.first, tToken, resAccount)
                            .combine(subscribeAccountPoolProviders(address, resAccount)) { a, b ->
                                (a + b).take(5)
                            }
                    }
                }
            }.flatten()
            if (flows.isEmpty())
                flowOf("")
            else
                combine(flows) {
                    it.getOrElse(0) { "" }
                }
        }
        emitAll(poolsFlow)
    }

    private fun subscribeAccountPoolProviders(
        address: String,
        reservesAccount: ByteArray,
    ): Flow<String> = flow {
        val poolProvidersKey =
            runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.POOL_XYK.palletName)
                .storage(Storage.POOL_PROVIDERS.storageName)
                .storageKey(
                    runtimeManager.getRuntimeSnapshot(),
                    reservesAccount,
                    address.toAccountId()
                )
        val poolProvidersFlow = substrateCalls.observeStorage(poolProvidersKey)
        emitAll(poolProvidersFlow)
    }

    private fun subscribeToPoolData(
        baseTokenId: String,
        tokenId: ByteArray,
        reservesAccount: ByteArray,
    ): Flow<String> = flow {
        val reservesKey =
            runtimeManager.getRuntimeSnapshot().reservesKey(baseTokenId, tokenId)
        val reservesFlow = substrateCalls.observeStorage(reservesKey)

        val totalIssuanceKey = runtimeManager.getRuntimeSnapshot().poolTotalIssuanceKey(reservesAccount)
        val totalIssuanceFlow = substrateCalls.observeStorage(totalIssuanceKey)

        val resultFlow = reservesFlow
            .combine(totalIssuanceFlow) { reservesString, totalIssuanceString ->
                (reservesString + totalIssuanceString).take(5)
            }

        emitAll(resultFlow)
    }

    override suspend fun isSwapAvailable(tokenId1: String, tokenId2: String, dexId: Int): Boolean {
        return wsConnection.isSwapAvailable(tokenId1, tokenId2, dexId)
    }

    override suspend fun getAvailableSources(
        tokenId1: String,
        tokenId2: String,
        dexId: Int
    ): List<Market> =
        wsConnection.fetchAvailableSources(tokenId1, tokenId2, dexId).let {
            marketMapper.mapMarket(it)
        }

    override fun isPairEnabled(
        inputAssetId: String,
        outputAssetId: String,
        accountAddress: String
    ): Flow<Boolean> {
        return getUserPool(inputAssetId, outputAssetId, accountAddress).map { pool ->
            val dexId = getPoolBaseTokenDexId(inputAssetId)
            if (pool != null) {
                true
            } else {
                wsConnection.isPairEnabled(inputAssetId, outputAssetId, dexId)
            }
        }
    }

    override fun isPairPresentedInNetwork(
        baseTokenId: String,
        tokenId: String,
        accountAddress: String
    ): Flow<Boolean> {
        return getUserPool(baseTokenId, tokenId, accountAddress).map { pool ->
            if (pool != null) {
                true
            } else {
                // A read that failed is not a pair without a pool: that answer would put the
                // creation of a pool that exists into the deposit, which then fails for its fee.
                wsConnection.getPoolReserveAccount(baseTokenId, tokenId.fromHex()) != null
            }
        }
    }

    override fun subscribeEachBlock(): Flow<String> = flow {
        val key = runtimeManager.getRuntimeSnapshot().metadata
            .module(Pallete.SYSTEM.palletName)
            .storage(Storage.PARENT_HASH.storageName)
            .storageKey()
        emitAll(substrateCalls.observeStorage(key).debounce(5000))
    }

    private suspend fun getReserveAccountOfPool(
        baseToken: String,
        targetToken: String,
    ): ByteArray? {
        val local = db.poolDao().getBasicPool(baseToken, targetToken)
        return local?.reservesAccount?.toAccountId()
            ?: wsConnection.getPoolReserveAccount(baseToken, targetToken.fromHex())
    }
}

/**
 * Whether the account's own liquidity in a pair with [tokenId] is kept on the phone: a token on
 * Polkaswap's whitelist, and also one its blacklist hides, so liquidity the wallet already owns
 * stays listed and can be removed. A token on neither list is left out as before.
 */
internal fun ownedPoolKept(whitelistName: String?, tokenId: String, blacklist: Set<String>): Boolean =
    !whitelistName.isNullOrEmpty() || tokenId in blacklist
