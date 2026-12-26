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

package jp.co.soramitsu.demeter.data

import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap
import jp.co.soramitsu.androidfoundation.format.isZero
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.common_wallet.data.AssetLocalToAssetMapper
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.demeter.domain.DemeterFarmingBasicPool
import jp.co.soramitsu.demeter.domain.DemeterFarmingPool
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapRepository
import jp.co.soramitsu.sora.substrate.models.ExtrinsicSubmitStatus
import jp.co.soramitsu.sora.substrate.runtime.Pallete
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import jp.co.soramitsu.sora.substrate.runtime.Storage
import jp.co.soramitsu.sora.substrate.runtime.assetIdFromKey
import jp.co.soramitsu.sora.substrate.runtime.mapToToken
import jp.co.soramitsu.sora.substrate.substrate.ExtrinsicManager
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionActivity
import jp.co.soramitsu.sora.substrate.substrate.SubstrateCalls
import jp.co.soramitsu.sora.substrate.substrate.claimDemeter
import jp.co.soramitsu.sora.substrate.substrate.depositDemeter
import jp.co.soramitsu.sora.substrate.substrate.withdrawDemeter
import jp.co.soramitsu.xsubstrate.encrypt.keypair.substrate.Sr25519Keypair
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.composite.Struct
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.fromHex
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

interface DemeterFarmingRepository {
    suspend fun getFarmedPools(soraAccountAddress: String): List<DemeterFarmingPool>?
    suspend fun getFarmedBasicPools(): List<DemeterFarmingBasicPool>
    fun subscribeFarms(address: String): Flow<String>
    suspend fun depositDemeterFarm(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        amount: BigDecimal,
        activity: Sora2SubmissionActivity? = null,
    ): ExtrinsicSubmitStatus

    suspend fun calcDepositFarmFee(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int,
    ): BigDecimal?

    suspend fun withdrawDemeterFarm(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        amount: BigDecimal,
        activity: Sora2SubmissionActivity? = null,
    ): ExtrinsicSubmitStatus

    suspend fun calcWithdrawFarmFee(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int,
    ): BigDecimal?

    suspend fun claimDemeterRewards(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        activity: Sora2SubmissionActivity? = null,
    ): ExtrinsicSubmitStatus

    suspend fun calcClaimDemeterRewards(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int,
    ): BigDecimal?
}

private class DemeterStorage(
    val base: String,
    val pool: String,
    val reward: String,
    val farm: Boolean,
    val amount: BigInteger,
    val rewardAmount: BigInteger,
)

private class DemeterBasicStorage(
    val base: String,
    val pool: String,
    val reward: String,
    val multiplier: BigInteger,
    val isCore: Boolean,
    val isFarm: Boolean,
    val isRemoved: Boolean,
    val depositFee: BigInteger,
    val totalTokensInPool: BigInteger,
    val rewards: BigInteger,
    val rewardsToBeDistributed: BigInteger,
)

private class DemeterRewardTokenStorage(
    val token: String,
    val account: String,
    val farmsTotalMultiplier: BigInteger,
    val stakingTotalMultiplier: BigInteger,
    val tokenPerBlock: BigInteger,
    val farmsAllocation: BigInteger,
    val stakingAllocation: BigInteger,
    val teamAllocation: BigInteger,
)

internal class DemeterFarmingRepositoryImpl(
    private val substrateCalls: SubstrateCalls,
    private val extrinsicManager: ExtrinsicManager,
    private val runtimeManager: RuntimeManager,
    private val soraConfigManager: SoraConfigManager,
    private val assetLocalToAssetMapper: AssetLocalToAssetMapper,
    private val db: AppDatabase,
    private val assetsRepository: AssetsRepository,
    private val polkaswapRepository: PolkaswapRepository,
) : DemeterFarmingRepository {

    companion object {
        private const val BLOCKS_PER_YEAR = 5256000
    }

    private val cachedFarmedPools = ConcurrentHashMap<String, List<DemeterFarmingPool>>()
    private val cachedFarmedBasicPools = ConcurrentHashMap<String, List<DemeterFarmingBasicPool>>()

    override fun subscribeFarms(address: String): Flow<String> = flow {
        val storage =
            runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.DEMETER_FARMING.palletName)
                .storage(Storage.POOLS.storageName)
        val storageKey = storage.storageKey(
            runtimeManager.getRuntimeSnapshot(),
        )
        emitAll(
            substrateCalls.observeBulk(storageKey)
                .debounce(300)
                .onEach {
                    cachedFarmedPools.keys.removeAll { it.endsWith(":$address") }
                    cachedFarmedBasicPools.clear()
                }
        )
    }

    override suspend fun depositDemeterFarm(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        amount: BigDecimal,
        activity: Sora2SubmissionActivity?,
    ): ExtrinsicSubmitStatus {
        return extrinsicManager.submitAndWatchExtrinsic(
            from = address,
            keypair = keypair,
            activity = activity,
        ) {
            depositDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
                mapBalance(amount, OptionsProvider.defaultScale)
            )
        }
    }

    override suspend fun calcDepositFarmFee(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int,
    ): BigDecimal? {
        val fee = extrinsicManager.calcFee(
            from = address
        ) {
            depositDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
                mapBalance(BigDecimal.ONE, OptionsProvider.defaultScale)
            )
        }
        return fee?.let {
            mapBalance(it, feeTokenPrecision)
        }
    }

    override suspend fun withdrawDemeterFarm(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        amount: BigDecimal,
        activity: Sora2SubmissionActivity?,
    ): ExtrinsicSubmitStatus {
        // The farm may have ended, and the pallet can refuse to let a stake go for reasons of its
        // own. The wallet asks before it spends the fee.
        return extrinsicManager.submitUnlessCallFailsAndWatchExtrinsic(
            from = address,
            keypair = keypair,
            activity = activity,
        ) {
            withdrawDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
                mapBalance(amount, OptionsProvider.defaultScale)
            )
        }
    }

    override suspend fun calcWithdrawFarmFee(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int,
    ): BigDecimal? {
        val fee = extrinsicManager.calcFee(
            from = address
        ) {
            withdrawDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
                mapBalance(BigDecimal.ONE, OptionsProvider.defaultScale)
            )
        }
        return fee?.let {
            mapBalance(it, feeTokenPrecision)
        }
    }

    override suspend fun claimDemeterRewards(
        address: String,
        keypair: Sr25519Keypair,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        activity: Sora2SubmissionActivity?,
    ): ExtrinsicSubmitStatus {
        return extrinsicManager.submitAndWatchExtrinsic(
            from = address,
            keypair = keypair,
            activity = activity,
        ) {
            claimDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
            )
        }
    }

    override suspend fun calcClaimDemeterRewards(
        address: String,
        baseTokenId: String,
        targetTokenId: String,
        rewardTokenId: String,
        isFarm: Boolean,
        feeTokenPrecision: Int
    ): BigDecimal? {
        val fee = extrinsicManager.calcFee(
            from = address
        ) {
            claimDemeter(
                baseTokenId,
                targetTokenId,
                rewardTokenId,
                isFarm,
            )
        }
        return fee?.let {
            mapBalance(it, feeTokenPrecision)
        }
    }

    override suspend fun getFarmedPools(
        soraAccountAddress: String,
    ): List<DemeterFarmingPool>? {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        val cacheKey = "${selectedCurrency.code}:$soraAccountAddress"
        cachedFarmedPools[cacheKey]?.let { return it }
        val baseFarms = getFarmedBasicPools()
        val calculated = getDemeter(soraAccountAddress)
            ?.filter { it.farm && it.amount.isZero().not() }
            ?.mapNotNull {
                // The stake is the account's own. It is listed whether or not its farm still is, or
                // nothing would say why these pool tokens cannot leave the pool.
                val farm = baseFarms.firstOrNull { base ->
                    base.tokenBase.id == it.base &&
                        base.tokenTarget.id == it.pool &&
                        base.tokenReward.id == it.reward
                }
                try {
                    val baseTokenMapped = assetLocalToAssetMapper.map(
                        tokenLocal = db.assetDao().getToken(it.base, selectedCurrency.code)
                    )
                    val poolTokenMapped = assetLocalToAssetMapper.map(
                        tokenLocal = db.assetDao().getToken(it.pool, selectedCurrency.code)
                    )
                    val rewardTokenMapped = assetLocalToAssetMapper.map(
                        tokenLocal = db.assetDao().getToken(it.reward, selectedCurrency.code)
                    )
                    DemeterFarmingPool(
                        tokenBase = baseTokenMapped,
                        tokenTarget = poolTokenMapped,
                        tokenReward = rewardTokenMapped,
                        apr = farm?.apr ?: 0.0,
                        amount = mapBalance(it.amount, baseTokenMapped.precision),
                        amountReward = mapBalance(it.rewardAmount, rewardTokenMapped.precision),
                    )
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // A token this wallet has never heard of has no units to show the stake in.
                    null
                }
            } ?: return null
        return cachedFarmedPools.getOrPut(cacheKey) { calculated }
    }

    override suspend fun getFarmedBasicPools(): List<DemeterFarmingBasicPool> {
        val selectedCurrency = soraConfigManager.getSelectedCurrency()
        if (!cachedFarmedBasicPools.containsKey(selectedCurrency.code)) {
            val rewardTokens = getRewardTokens()
            cachedFarmedBasicPools[selectedCurrency.code] = getAllFarms()
                .mapNotNull { basic ->
                    runCatching {
                        val baseTokenMapped = assetLocalToAssetMapper.map(
                            tokenLocal = db.assetDao().getToken(basic.base, selectedCurrency.code)
                        )
                        val poolTokenMapped = assetLocalToAssetMapper.map(
                            tokenLocal = db.assetDao().getToken(basic.pool, selectedCurrency.code)
                        )
                        val rewardTokenMapped = assetLocalToAssetMapper.map(
                            tokenLocal = db.assetDao().getToken(basic.reward, selectedCurrency.code)
                        )
                        val rewardToken = rewardTokens.find { it.token == basic.reward }
                        val emission = getEmission(basic, rewardToken, rewardTokenMapped.precision)
                        val total = mapBalance(basic.totalTokensInPool, baseTokenMapped.precision)
                        val poolTokenPrice = BigDecimal(poolTokenMapped.fiatPrice ?: 0.0)
                        val rewardTokenPrice = BigDecimal(rewardTokenMapped.fiatPrice ?: 0.0)
                        val tvl = if (basic.isFarm) {
                            polkaswapRepository.getBasicPool(basic.base, basic.pool)?.let { pool ->
                                if (pool.totalIssuance.isZero()) BigDecimal.ZERO else {
                                    val kf = pool.targetReserves.div(pool.totalIssuance)
                                    kf.times(total).times(2.toBigDecimal()).times(poolTokenPrice)
                                }
                            } ?: BigDecimal.ZERO
                        } else {
                            total.times(poolTokenPrice)
                        }
                        val apr = if (basic.isRemoved || tvl.isZero()) BigDecimal.ZERO else emission
                            .times(BLOCKS_PER_YEAR.toBigDecimal())
                            .times(rewardTokenPrice)
                            .div(tvl).times(100.toBigDecimal())

                        DemeterFarmingBasicPool(
                            tokenBase = baseTokenMapped,
                            tokenTarget = poolTokenMapped,
                            tokenReward = rewardTokenMapped,
                            apr = apr.toDouble(),
                            tvl = tvl,
                            fee = mapBalance(basic.depositFee, baseTokenMapped.precision).toDouble()
                                .times(100.0),
                            isRemoved = basic.isRemoved,
                        )
                    }.getOrElse { error ->
                        if (error is kotlinx.coroutines.CancellationException) throw error
                        null
                    }
                }
        }

        return cachedFarmedBasicPools[selectedCurrency.code] ?: emptyList()
    }

    private fun getEmission(
        basic: DemeterBasicStorage,
        reward: DemeterRewardTokenStorage?,
        precision: Int
    ): BigDecimal {
        val tokenMultiplier =
            ((if (basic.isFarm) reward?.farmsTotalMultiplier else reward?.stakingTotalMultiplier))?.toBigDecimal(
                precision
            ) ?: BigDecimal.ZERO
        if (tokenMultiplier.isZero()) return BigDecimal.ZERO
        val multiplier = basic.multiplier.toBigDecimal(precision).div(tokenMultiplier)
        val allocation =
            mapBalance(
                (if (basic.isFarm) reward?.farmsAllocation else reward?.stakingAllocation)
                    ?: BigInteger.ZERO,
                precision
            )
        val tokenPerBlock = reward?.tokenPerBlock?.toBigDecimal(precision) ?: BigDecimal.ZERO
        return allocation.times(tokenPerBlock).times(multiplier)
    }

    private suspend fun getAllFarms(): List<DemeterBasicStorage> {
        val storage =
            runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.DEMETER_FARMING.palletName)
                .storage(Storage.POOLS.storageName)
        val type = storage.type.value ?: return emptyList()
        val storageKey = storage.storageKey(
            runtimeManager.getRuntimeSnapshot(),
        )
        val farms = substrateCalls.getBulk(storageKey).mapNotNull { hex ->
            hex.value?.let { hexValue ->
                val decoded = type.fromHex(runtimeManager.getRuntimeSnapshot(), hexValue)
                decoded?.safeCast<List<*>>()
                    ?.filterIsInstance<Struct.Instance>()
                    ?.mapNotNull { struct ->
                        runCatching {
                            DemeterBasicStorage(
                                base = struct.mapToToken("baseAsset")!!,
                                pool = hex.key.assetIdFromKey(1),
                                reward = hex.key.assetIdFromKey(),
                                multiplier = struct.get<BigInteger>("multiplier")!!,
                                isCore = struct.get<Boolean>("isCore")!!,
                                isFarm = struct.get<Boolean>("isFarm")!!,
                                isRemoved = struct.get<Boolean>("isRemoved")!!,
                                depositFee = struct.get<BigInteger>("depositFee")!!,
                                totalTokensInPool = struct.get<BigInteger>("totalTokensInPool")!!,
                                rewards = struct.get<BigInteger>("rewards")!!,
                                rewardsToBeDistributed = struct.get<BigInteger>("rewardsToBeDistributed")!!,
                            )
                        }.getOrNull()
                    }
            }
        }.flatten().filter {
            it.isFarm &&
                assetsRepository.isWhitelistedToken(it.base) &&
                assetsRepository.isWhitelistedToken(it.pool) &&
                assetsRepository.isWhitelistedToken(it.reward)
        }
        // A farm can end and be opened again. The open one is the farm then.
        return farms.sortedBy { it.isRemoved }.distinctBy { Triple(it.base, it.pool, it.reward) }
    }

    private suspend fun getDemeter(address: String): List<DemeterStorage>? {
        val storage =
            runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.DEMETER_FARMING.palletName)
                .storage(Storage.USER_INFOS.storageName)
        val storageKey = storage.storageKey(
            runtimeManager.getRuntimeSnapshot(),
            address.toAccountId(),
        )
        return substrateCalls.getStorageHex(storageKey)?.let { hex ->
            storage.type.value
                ?.fromHex(runtimeManager.getRuntimeSnapshot(), hex)
                ?.safeCast<List<*>>()
                ?.filterIsInstance<Struct.Instance>()
                ?.mapNotNull { instance ->
                    val baseToken = instance.mapToToken("baseAsset")
                    val poolToken = instance.mapToToken("poolAsset")
                    val rewardToken = instance.mapToToken("rewardAsset")
                    val isFarm = instance.get<Boolean>("isFarm")
                    val pooled = instance.get<BigInteger>("pooledTokens")
                    val rewards = instance.get<BigInteger>("rewards")
                    if (isFarm != null && baseToken != null && poolToken != null &&
                        rewardToken != null && pooled != null && rewards != null &&
                        assetsRepository.isWhitelistedToken(baseToken) &&
                        assetsRepository.isWhitelistedToken(poolToken)
                    ) {
                        DemeterStorage(
                            base = baseToken,
                            pool = poolToken,
                            reward = rewardToken,
                            farm = isFarm,
                            amount = pooled,
                            rewardAmount = rewards,
                        )
                    } else {
                        null
                    }
                }
        }
    }

    private suspend fun getRewardTokens(): List<DemeterRewardTokenStorage> {
        val storage =
            runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.DEMETER_FARMING.palletName)
                .storage(Storage.TOKEN_INFOS.storageName)
        val type = storage.type.value ?: return emptyList()
        val storageKey = storage.storageKey(
            runtimeManager.getRuntimeSnapshot(),
        )
        return substrateCalls.getBulk(storageKey).mapNotNull { hex ->
            hex.value?.let { hexValue ->
                runCatching {
                    type.fromHex(runtimeManager.getRuntimeSnapshot(), hexValue)
                        ?.safeCast<Struct.Instance>()?.let { decoded ->
                            DemeterRewardTokenStorage(
                                token = hex.key.assetIdFromKey(),
                                account = runtimeManager.toSoraAddressOrNull(decoded["teamAccount"])
                                    .orEmpty(),
                                farmsTotalMultiplier = decoded.get<BigInteger>("farmsTotalMultiplier")!!,
                                stakingTotalMultiplier = decoded.get<BigInteger>("stakingTotalMultiplier")!!,
                                tokenPerBlock = decoded.get<BigInteger>("tokenPerBlock")!!,
                                farmsAllocation = decoded.get<BigInteger>("farmsAllocation")!!,
                                stakingAllocation = decoded.get<BigInteger>("stakingAllocation")!!,
                                teamAllocation = decoded.get<BigInteger>("teamAllocation")!!,
                            )
                        }
                }.getOrNull()
            }
        }
    }
}
