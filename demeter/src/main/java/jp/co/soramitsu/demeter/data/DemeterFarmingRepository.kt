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
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.common_wallet.data.AssetLocalToAssetMapper
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.demeter.domain.DemeterFarmingBasicPool
import jp.co.soramitsu.demeter.domain.DemeterFarmingPool
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_blockexplorer_api.data.models.SoraCurrency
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

private interface FarmAssets {
    val base: String
    val pool: String
    val reward: String
}

private class DemeterStorage(
    override val base: String,
    override val pool: String,
    override val reward: String,
    val amount: BigInteger,
    val rewardAmount: BigInteger,
) : FarmAssets

private class DemeterBasicStorage(
    override val base: String,
    override val pool: String,
    override val reward: String,
    val multiplier: BigInteger,
    val isCore: Boolean,
    val isFarm: Boolean,
    val isRemoved: Boolean,
    val depositFee: BigInteger,
    val totalTokensInPool: BigInteger,
    val rewards: BigInteger,
    val rewardsToBeDistributed: BigInteger,
) : FarmAssets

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
    private val polkaswapRepository: PolkaswapRepository,
) : DemeterFarmingRepository {

    companion object {
        private const val BLOCKS_PER_YEAR = 5256000
        // Leave space for the currency parameter on older SQLite versions.
        private const val TOKEN_BATCH_SIZE = 900
    }

    // A farm update removes the entry itself. A read started before that update
    // can finish, but can only write to its own, now detached, entry.
    private class FarmList<T> {
        @Volatile var value: List<T>? = null
            private set

        @Synchronized fun save(rows: List<T>): List<T> = value ?: rows.also { value = it }
    }

    private val cachedFarmedPools = ConcurrentHashMap<String, FarmList<DemeterFarmingPool>>()
    private val cachedFarmedBasicPools = ConcurrentHashMap<String, FarmList<DemeterFarmingBasicPool>>()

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
        val currency = soraConfigManager.getSelectedCurrency()
        val cache = cachedFarmedPools.getOrPut("${currency.code}:$soraAccountAddress") { FarmList() }
        cache.value?.let { return it }

        // A missing answer is different from an account that has no positions.
        // Neither needs the two bulk reads for the list of available farms.
        val positions = getDemeter(soraAccountAddress) ?: return null
        currentCoroutineContext().ensureActive()
        if (positions.isEmpty()) return cache.save(emptyList())

        // An ended farm or unlisted reward does not erase the wallet's stake.
        val (eligible, known) = listedFarms(positions, requireListedReward = false)
        if (eligible.isEmpty()) {
            currentCoroutineContext().ensureActive()
            return if (known) cache.save(emptyList()) else emptyList()
        }
        val tokens = farmTokens(eligible, currency)
        val catalog = farmCatalog(currency)
        val farms = catalog.pools.associateBy {
            Triple(it.tokenBase.id, it.tokenTarget.id, it.tokenReward.id)
        }
        val calculated = eligible.mapNotNull { position ->
            val base = tokens[position.base] ?: return@mapNotNull null
            val pool = tokens[position.pool] ?: return@mapNotNull null
            val reward = tokens[position.reward] ?: return@mapNotNull null
            DemeterFarmingPool(
                tokenBase = base,
                tokenTarget = pool,
                tokenReward = reward,
                apr = farms[Triple(position.base, position.pool, position.reward)]?.apr ?: 0.0,
                amount = mapBalance(position.amount, base.precision),
                amountReward = mapBalance(position.rewardAmount, reward.precision),
            )
        }
        // The local token catalog can still be syncing. Show the known stakes and
        // retry on the next read instead of saving an incomplete wallet.
        currentCoroutineContext().ensureActive()
        return if (known && catalog.complete && calculated.size == eligible.size) cache.save(calculated) else calculated
    }

    private data class FarmRows<T>(val pools: List<T>, val complete: Boolean)

    private fun List<FarmAssets>.tokenIds(includeRewards: Boolean): Set<String> = buildSet {
        for (farm in this@tokenIds) {
            add(farm.base)
            add(farm.pool)
            if (includeRewards) add(farm.reward)
        }
    }

    private suspend fun <T : FarmAssets> listedFarms(farms: List<T>, requireListedReward: Boolean): FarmRows<T> {
        val ids = farms.tokenIds(includeRewards = requireListedReward)
        val listed = HashMap<String, Boolean>(ids.size)
        val dao = db.assetDao()
        for (batch in ids.chunked(TOKEN_BATCH_SIZE)) {
            currentCoroutineContext().ensureActive()
            for (row in dao.getTokenBalanceMetadataByIds(batch)) {
                listed[row.id] = row.whitelistName.isNotEmpty()
            }
        }
        // An empty name is a known rejection. Only a missing row reached by
        // the short-circuit checks below should force a retry.
        var known = true
        fun isListed(id: String) = listed[id] ?: run {
            known = false
            false
        }
        val eligible = farms.filter {
            isListed(it.base) && isListed(it.pool) && (!requireListedReward || isListed(it.reward))
        }
        return FarmRows(eligible, known)
    }

    private suspend fun farmTokens(positions: List<FarmAssets>, currency: SoraCurrency): Map<String, Token> {
        val ids = positions.tokenIds(includeRewards = true)
        val dao = db.assetDao()
        val tokens = HashMap<String, Token>(ids.size)
        for (batch in ids.chunked(TOKEN_BATCH_SIZE)) {
            for (row in dao.getTokensByList(batch, currency.code)) {
                val id = row.token.id
                check(id in ids && id !in tokens) { "Unexpected farm token metadata" }
                val token = try {
                    assetLocalToAssetMapper.map(row)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A bad local token must not hide unrelated stakes.
                    continue
                }
                // The mapper reads the current symbol. Keep the one belonging to this query.
                tokens[id] = if (token.fiatSymbol == currency.sign) token else token.copy(fiatSymbol = currency.sign)
            }
        }
        return tokens
    }

    override suspend fun getFarmedBasicPools(): List<DemeterFarmingBasicPool> =
        farmCatalog(soraConfigManager.getSelectedCurrency()).pools

    private suspend fun farmCatalog(currency: SoraCurrency): FarmRows<DemeterFarmingBasicPool> {
        val cache = cachedFarmedBasicPools.getOrPut(currency.code) { FarmList() }
        cache.value?.let { return FarmRows(it, complete = true) }
        val rewardTokens = getRewardTokens().associateBy { it.token }
        val (eligible, known) = listedFarms(getAllFarms(), requireListedReward = true)
        val tokens = farmTokens(eligible, currency)
        val calculated =
            eligible
                .mapNotNull { basic ->
                    runCatching {
                        val baseTokenMapped = tokens[basic.base] ?: return@mapNotNull null
                        val poolTokenMapped = tokens[basic.pool] ?: return@mapNotNull null
                        val rewardTokenMapped = tokens[basic.reward] ?: return@mapNotNull null
                        val rewardToken = rewardTokens[basic.reward]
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
                        if (error is CancellationException) throw error
                        null
                    }
                }
        currentCoroutineContext().ensureActive()
        // An absent row can also make the whitelist check fail. Do not remember
        // that as a permanently ended farm or a zero APR on the account.
        val complete = known && calculated.size == eligible.size
        return FarmRows(if (complete) cache.save(calculated) else calculated, complete)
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
        }.flatten().filter { it.isFarm }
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
                    if (isFarm == true && baseToken != null && poolToken != null &&
                        rewardToken != null && pooled != null && !pooled.isZero() && rewards != null
                    ) {
                        DemeterStorage(
                            base = baseToken,
                            pool = poolToken,
                            reward = rewardToken,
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
