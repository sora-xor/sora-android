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

package jp.co.soramitsu.feature_polkaswap_impl.domain

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Date
import jp.co.soramitsu.androidfoundation.coroutine.SuspendableProperty
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.domain.PoolDex
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common_wallet.domain.model.WithDesired
import jp.co.soramitsu.feature_account_api.domain.interfaces.CredentialsRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_account_api.domain.interfaces.withKeyPair
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionBuilder
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapExtrinsicRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapSubscriptionRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.SwapInteractor
import jp.co.soramitsu.feature_polkaswap_api.domain.model.SwapDetails
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionActivity
import jp.co.soramitsu.sora.substrate.substrate.sora2TransactionOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@ExperimentalCoroutinesApi
class SwapInteractorImpl(
    private val assetsRepository: AssetsRepository,
    private val credentialsRepository: CredentialsRepository,
    private val userRepository: UserRepository,
    private val transactionHistoryRepository: TransactionHistoryRepository,
    private val polkaswapRepository: PolkaswapRepository,
    private val polkaswapExtrinsicRepository: PolkaswapExtrinsicRepository,
    private val polkaswapSubscriptionRepository: PolkaswapSubscriptionRepository,
    private val transactionBuilder: TransactionBuilder,
) : PolkaswapInteractorImpl(polkaswapRepository), SwapInteractor {

    private var swapResult = SuspendableProperty<Boolean>(1)
    private var selectedSwapMarket = MutableStateFlow(Market.SMART)
    private var poolReservesFlowToken = MutableStateFlow<Pair<String, String>?>(null)
    private val availableMarkets = mutableMapOf<PoolDex, List<Market>>()
    private var swapNetworkFee: BigDecimal? = null

    override suspend fun fetchSwapNetworkFee(feeToken: Token): BigDecimal {
        val fee = polkaswapExtrinsicRepository.calcSwapNetworkFee(
            feeToken,
            userRepository.getCurSoraAccount().substrateAddress,
        )
        return checkNotNull(fee) { "Swap network fee unavailable" }.also { swapNetworkFee = it }
    }

    override suspend fun calcDetails(
        tokenFrom: Token,
        tokenTo: Token,
        feeToken: Token,
        amount: BigDecimal,
        desired: WithDesired,
        slippageTolerance: Double,
    ): SwapDetails? {
        val curMarkets =
            if (selectedSwapMarket.value == Market.SMART) emptyList() else listOf(selectedSwapMarket.value)
        val dexs = availableMarkets.mapNotNull {
            if (it.value.contains(selectedSwapMarket.value)) it.key else null
        }
        val quotes = dexs.mapNotNull {
            polkaswapSubscriptionRepository.getSwapQuote(
                tokenFrom,
                tokenTo,
                amount,
                desired,
                curMarkets,
                it.dexId,
            )?.let { quote ->
                quote to it
            }
        }.filter {
            it.first.amount.signum() > 0
        }

        if (quotes.isEmpty()) return null
        val swapQuote = if (desired == WithDesired.INPUT) quotes.maxBy {
            it.first.amount
        } else quotes.minBy {
            it.first.amount
        }

        // Only whole units of the quoted token can be spent as slippage. Rounding the
        // allowance down keeps both the minimum and maximum within the user's tolerance.
        val quotedAmount = swapQuote.first.amount
        val precision = if (desired == WithDesired.INPUT) tokenTo.precision else tokenFrom.precision
        val allowance = (quotedAmount * BigDecimal.valueOf(slippageTolerance).movePointLeft(2))
            .setScale(precision, RoundingMode.DOWN)
        val minMax = if (desired == WithDesired.INPUT) quotedAmount - allowance else quotedAmount + allowance
        // A quote is made with every block; the fee is asked for once each time the screen opens.
        val networkFee = swapNetworkFee ?: fetchSwapNetworkFee(feeToken)
        return SwapDetails(
            quotedAmount,
            amount.divide(quotedAmount, MathContext.DECIMAL128),
            quotedAmount.divide(amount, MathContext.DECIMAL128),
            minMax,
            networkFee,
            swapQuote.second,
            swapQuote.first.route?.mapNotNull {
                assetsRepository.getToken(it)?.symbol
            },
            priceImpactPercent = swapQuote.first.priceImpactPercent(desired == WithDesired.INPUT),
        )
    }

    override fun setSwapMarket(market: Market) {
        selectedSwapMarket.value = market
    }

    override fun checkSwapBalances(
        fromToken: Token,
        fromTokenBalance: BigDecimal,
        fromAmount: BigDecimal,
        swapFee: BigDecimal,
        feeBalance: BigDecimal,
        feeToken: Token,
        toToken: Token,
        toTokenBalance: BigDecimal,
        toAmount: BigDecimal,
        desired: WithDesired,
        swapDetails: SwapDetails,
    ): Token? {
        // With fixed output the estimate can rise as far as the reviewed maximum sold.
        val requiredInput = if (desired == WithDesired.OUTPUT) swapDetails.minmax else fromAmount
        if (requiredInput > fromTokenBalance) return fromToken
        if (fromToken.id == feeToken.id && requiredInput + swapFee > feeBalance) return feeToken
        if (swapFee > feeBalance) {
            val toAmountFuture =
                toTokenBalance + if (desired == WithDesired.INPUT) swapDetails.minmax else toAmount
            return if (toToken.id == feeToken.id && toAmountFuture >= swapFee) null else feeToken
        }
        return null
    }

    override fun observeSelectedMarket(): Flow<Market> =
        selectedSwapMarket.asStateFlow()

    override fun observeSwap(): Flow<Boolean> =
        swapResult.observe()

    override fun observePoolReserves(): Flow<String> = polkaswapSubscriptionRepository.subscribeEachBlock()

//    override fun observePoolReserves(): Flow<String> {
//        return poolReservesFlowToken.asStateFlow().filterNotNull()
//            .combine(selectedSwapMarket.asStateFlow().filterNotNull()) { tokens, market ->
//                tokens to market
//            }.flatMapLatest { (tokens, market) ->
//                val flows = mutableListOf<Flow<String>>()
//                if (market == Market.XYK || market == Market.SMART) {
//                    val tfrom = tokens.first
//                    val tto = tokens.second
//                    val dexs = getPoolDexList()
//                    if (!dexs.hasToken(tfrom) && !dexs.hasToken(tto)) {
//                        dexs.forEach { dex ->
//                            flows.add(
//                                polkaswapSubscriptionRepository.observePoolXYKReserves(dex.tokenId, tfrom)
//                            )
//                            flows.add(
//                                polkaswapSubscriptionRepository.observePoolXYKReserves(dex.tokenId, tto)
//                            )
//                        }
//                    } else if (dexs.hasToken(tfrom) && dexs.hasToken(tto)) {
//                        flows.add(
//                            polkaswapSubscriptionRepository.observePoolXYKReserves(tto, tfrom)
//                        )
//                        flows.add(
//                            polkaswapSubscriptionRepository.observePoolXYKReserves(tfrom, tto)
//                        )
//                    } else {
//                        val (inDex, inNot) = if (dexs.hasToken(tfrom)) tfrom to tto else tto to tfrom
//                        flows.add(
//                            polkaswapSubscriptionRepository.observePoolXYKReserves(inDex, inNot)
//                        )
//                        dexs.filter { dex ->
//                            dex.tokenId != inDex
//                        }.forEach { dex ->
//                            flows.add(
//                                polkaswapSubscriptionRepository.observePoolXYKReserves(dex.tokenId, inDex)
//                            )
//                            flows.add(
//                                polkaswapSubscriptionRepository.observePoolXYKReserves(dex.tokenId, inNot)
//                            )
//                        }
//                    }
//                    flows.add(
//                        polkaswapSubscriptionRepository.observePoolXYKReserves(
//                            tokens.first,
//                            tokens.second
//                        )
//                    )
//                }
//                if (market == Market.TBC || market == Market.SMART) {
//                    flows.add(polkaswapSubscriptionRepository.observePoolTBCReserves(tokens.first))
//                }
//                flows.merge()
//            }.debounce(500)
//    }

    override suspend fun fetchAvailableSources(tokenId1: String, tokenId2: String): Set<Market>? {
        availableMarkets.clear()
        poolReservesFlowToken.value = tokenId1 to tokenId2
        val allBaseDexs = getPoolDexList()
        val swapsAvailable = allBaseDexs.map {
            polkaswapSubscriptionRepository.isSwapAvailable(tokenId1, tokenId2, it.dexId)
        }
        if (swapsAvailable.none { it }) return null
        allBaseDexs.forEachIndexed { index, poolDex ->
            availableMarkets[poolDex] =
                if (swapsAvailable[index]) polkaswapSubscriptionRepository.getAvailableSources(
                    tokenId1,
                    tokenId2,
                    poolDex.dexId
                ).let { markets ->
                    buildList {
                        add(Market.SMART)
                        addAll(markets)
                    }
                } else emptyList()
        }
        val allMarkets: Set<Market> = buildSet {
            availableMarkets.values.forEach { markets ->
                addAll(markets)
            }
        }
        if (!allMarkets.contains(selectedSwapMarket.value)
        ) {
            selectedSwapMarket.value = allMarkets.firstOrNull() ?: Market.SMART
        }
        return allMarkets
    }

    override fun getPolkaswapDisclaimerVisibility(): Flow<Boolean> =
        polkaswapRepository.getPolkaswapDisclaimerVisibility()

    override suspend fun setPolkaswapDisclaimerVisibility(v: Boolean) {
        polkaswapRepository.setPolkaswapDisclaimerVisibility(v)
    }

    override suspend fun swap(
        tokenInput: Token,
        tokenOutput: Token,
        desired: WithDesired,
        amount: BigDecimal,
        limit: BigDecimal,
        networkFee: BigDecimal,
        dexId: Int,
        amount2: BigDecimal,
        confirmedDuplicate: Boolean,
    ): TransactionOutcome {
        val soraAccount = userRepository.getCurSoraAccount()
        val market = selectedSwapMarket.value
        val amountFrom = if (desired == WithDesired.INPUT) amount else amount2
        val amountTo = if (desired == WithDesired.INPUT) amount2 else amount
        val outcome = credentialsRepository.withKeyPair(soraAccount) { keypair ->
            sora2TransactionOutcome {
                polkaswapExtrinsicRepository.observeSwap(
                    tokenInput,
                    tokenOutput,
                    keypair,
                    soraAccount.substrateAddress,
                    if (market == Market.SMART) emptyList() else listOf(market),
                    desired,
                    amount,
                    limit,
                    dexId,
                    Sora2SubmissionActivity.swap(
                        tokenFromId = tokenInput.id,
                        tokenToId = tokenOutput.id,
                        amountFrom = amountFrom,
                        amountTo = amountTo,
                        fee = networkFee,
                        market = market.name,
                    ).copy(duplicateConfirmed = confirmedDuplicate),
                )
            }
        }
        if (outcome !is TransactionOutcome.RefusedByNode) {
            // The amounts are cleared once a swap is on its way, so it is not sent again by habit.
            swapResult.set(outcome is TransactionOutcome.Confirmed)
        }
        // Every outcome is listed in Activity with what it was; its status comes from the journal.
        saveToActivityBestEffort(soraAccount.substrateAddress) {
            transactionBuilder.buildSwap(
                txHash = outcome.txHash,
                blockHash = (outcome as? TransactionOutcome.Confirmed)?.blockHash,
                fee = networkFee,
                status = TransactionStatus.PENDING,
                date = Date().time,
                tokenFrom = tokenInput,
                tokenTo = tokenOutput,
                amountFrom = amountFrom,
                amountTo = amountTo,
                market = market,
            )
        }
        return outcome
    }

    private fun saveToActivityBestEffort(walletId: String, build: () -> Transaction) {
        try {
            transactionHistoryRepository.saveTransaction(walletId, build())
        } catch (_: Exception) {
            // Activity is rebuilt from the durable journal; it never changes a result.
        }
    }

    private fun List<PoolDex>.hasToken(id: String): Boolean = find { it.tokenId == id } != null
}
