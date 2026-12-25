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

package jp.co.soramitsu.feature_assets_impl.presentation.screens.assetdetails

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.calcFiat
import jp.co.soramitsu.common.domain.formatFiatChange
import jp.co.soramitsu.common.domain.formatFiatOrEmpty
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.data.XorAssetBalance
import jp.co.soramitsu.common_wallet.domain.BalanceWrapper
import jp.co.soramitsu.common_wallet.domain.model.fiatSymbol
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapPoolsData
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.presentation.states.AssetCardState
import jp.co.soramitsu.feature_assets_impl.presentation.states.FrozenXorDetailsModel
import jp.co.soramitsu.feature_assets_impl.presentation.states.emptyAssetCardState
import jp.co.soramitsu.feature_blockexplorer_api.domain.TransactionHistoryHandler
import jp.co.soramitsu.feature_blockexplorer_api.stats.MarketCharts
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.HashiBridgeAssets
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class AssetDetailsViewModel @AssistedInject constructor(
    @Assisted private val assetId: String,
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val walletRouter: WalletRouter,
    private val clipboardManager: BasicClipboardManager,
    private val numbersFormatter: NumbersFormatter,
    private val poolsInteractor: PoolsInteractor,
    private val polkaswapRouter: PolkaswapRouter,
    private val transactionHistoryHandler: TransactionHistoryHandler,
    private val resourceManager: ResourceManager,
    private val coroutineManager: CoroutineManager,
    private val hashiBridgeAssets: HashiBridgeAssets,
    marketCharts: MarketCharts,
) : BaseViewModel() {

    @AssistedFactory
    interface AssetDetailsViewModelFactory {
        fun create(assetId: String): AssetDetailsViewModel
    }

    companion object {
        private const val TX_HISTORY_COUNT = 5

        /** How long the page waits for the selected node before it shows the saved amounts. */
        internal const val XOR_BREAKDOWN_READ_TIMEOUT_MILLIS = 10_000L
    }

    internal var state by mutableStateOf(AssetCardState(true, emptyAssetCardState))
        private set

    /** What the page's price is; null until it is known. */
    private val price = MutableStateFlow<Double?>(null)
    private val chart = marketCharts.token(assetId, price)

    /** The price over time and the token's day. Null: there is nothing to show of it. */
    internal val market: StateFlow<RangedStats<TokenMarket>?> = chart.stats
        .catch {
            onBackgroundError(it)
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var frozenDetails: FrozenXorDetailsModel? = null
    private var walletId: String? = null
    private var walletJob: Job? = null
    private var balanceJob: Job? = null
    private var activitiesJob: Job? = null
    private var poolsJob: Job? = null

    init {
        _toolbarState.value = initSmallTitle2(
            title = "",
        )
        observeWallet()
        // A transaction of this asset that is still waiting for confirmation is listed here as
        // well, and the list follows it when the background status check resolves it.
        transactionHistoryHandler.flowLocalTransactions()
            .catch { }
            .onEach { refreshActivities() }
            .launchIn(viewModelScope)
        if (hashiBridgeAssets.supported) {
            viewModelScope.launch {
                // This page is the SORA network's asset page; Nexus and Taira have their own.
                val registered = hashiBridgeAssets.isRegistered(assetId)
                state = state.copy(state = state.state.copy(bridgeAvailable = registered))
            }
        }
    }

    private fun observeWallet() {
        walletJob?.cancel()
        walletJob = assetsInteractor.flowCurSoraAccount()
            .onStart { emit(assetsInteractor.getCurSoraAccount()) }
            .distinctUntilChangedBy { it.substrateAddress }
            .onEach { account ->
                if (walletId != account.substrateAddress) {
                    walletId = account.substrateAddress
                    frozenDetails = null
                    state = AssetCardState(true, emptyAssetCardState.copy(bridgeAvailable = state.state.bridgeAvailable))
                    observePools()
                }
                getBalance(account.substrateAddress)
                refreshActivities()
            }
            .catch { error ->
                balanceJob?.cancel()
                balanceUnavailable(error)
            }
            .launchIn(viewModelScope)
    }

    private fun observePools() {
        poolsJob?.cancel()
        poolsJob = viewModelScope.launch {
            poolsInteractor.subscribePoolsCacheOfCurAccount()
                .catch { onError(it) }
                .collectLatest {
                    val filtered =
                        it.filter { poolData -> poolData.basic.targetToken.id == assetId || poolData.basic.baseToken.id == assetId }
                    val mapped = mapPoolsData(filtered, numbersFormatter)
                    state = state.copy(
                        state = state.state.copy(
                            poolsState = mapped.first,
                            // Pools none of which has a price show no total, never "$0".
                            poolsSum = mapped.second?.let { sum -> AmountFormat.fiatAtLeastCent(sum, it.fiatSymbol, numbersFormatter) }.orEmpty(),
                        )
                    )
                }
        }
    }

    private fun getBalance(address: String) {
        balanceJob?.cancel()
        state = state.copy(loading = true)
        balanceJob = viewModelScope.launch {
            try {
                val asset = withTimeoutOrNull(XOR_BREAKDOWN_READ_TIMEOUT_MILLIS) {
                    assetsInteractor.getAssetOrThrow(assetId)
                } ?: error("Asset lookup timed out")
                ensureActive()
                val isXor = asset.token.id == SubstrateOptionsProvider.feeAssetId
                // Even an account with no transferable XOR can have frozen funds.
                val xorBalance = if (isXor) readXorBreakdown(asset) else null
                val selected = assetsInteractor.getCurSoraAccount().substrateAddress
                ensureActive()
                if (selected != address) {
                    observeWallet()
                    return@launch
                }
                price.value = asset.token.fiatPrice?.takeIf { it > 0 }
                frozenDetails = xorBalance?.let { asset.token.frozenDetails(it) }
                // For XOR every amount on the card comes from the one breakdown, so that the
                // liquid and the frozen amount always add up to what the account holds.
                val transferable = xorBalance?.transferable ?: asset.balance.transferable
                state = state.copy(
                    loading = false,
                    state = state.state.copy(
                        tokenId = asset.token.id,
                        tokenName = asset.token.name,
                        tokenIcon = asset.token.iconUri(),
                        tokenSymbol = asset.token.symbol,
                        poolsCardTitle = resourceManager.getString(R.string.asset_details_your_pools)
                            .format(asset.token.symbol),
                        price = asset.token.formatFiatOrEmpty(
                            asset.token.fiatPrice,
                            numbersFormatter,
                            true,
                        ),
                        priceChange = asset.token.fiatPriceChange?.let { f ->
                            formatFiatChange(f, numbersFormatter)
                        }.orEmpty(),
                        transferableBalance = asset.token.printBalance(
                            transferable,
                            numbersFormatter,
                            AssetHolder.ROUNDING,
                        ),
                        // With no price there is no value: the amount stands alone, never over a "$0" it is not.
                        transferableBalanceFiat = asset.token.valueOrEmpty(transferable),
                        frozenBalance = xorBalance?.let {
                            asset.token.printBalance(
                                it.frozen,
                                numbersFormatter,
                                AssetHolder.ROUNDING
                            )
                        },
                        frozenBalanceFiat = xorBalance?.let { asset.token.valueOrEmpty(it.frozen) },
                        xorBalance = if (state.state.xorBalance == null) null else frozenDetails,
                        lockedNote = xorBalance?.locked
                            ?.takeIf { it > BigDecimal.ZERO }
                            ?.let { locked ->
                                resourceManager.getString(R.string.send_locked_balance_note).format(
                                    asset.token.printBalance(
                                        locked,
                                        numbersFormatter,
                                        AssetHolder.ROUNDING,
                                    )
                                )
                            },
                        isTransferableBalanceAvailable = transferable > BigDecimal.ZERO,
                    )
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                ensureActive()
                balanceUnavailable(error)
            }
        }
    }

    private fun balanceUnavailable(error: Throwable) {
        onBackgroundError(error)
        frozenDetails = null
        state = AssetCardState(
            loading = false,
            state = state.state.copy(
                transferableBalance = resourceManager.getString(R.string.balance_unavailable),
                transferableBalanceFiat = "",
                frozenBalance = null,
                frozenBalanceFiat = null,
                xorBalance = null,
                lockedNote = null,
                isTransferableBalanceAvailable = false,
            ),
        )
    }

    /**
     * The parts of the XOR balance, from the network when it answers in time and otherwise from
     * the row saved at the last balance update. Never an error and never an endless wait: a
     * selected node that does not answer must not leave the page without its Frozen amount.
     */
    private suspend fun readXorBreakdown(asset: Asset): XorAssetBalance {
        val live = try {
            withTimeoutOrNull(XOR_BREAKDOWN_READ_TIMEOUT_MILLIS) {
                assetsInteractor.getXorBalance(asset.token.precision)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            WalletDiagnostics.recordException(error)
            null
        }
        return live ?: BalanceWrapper.mapStoredXorBalance(asset.balance)
    }

    fun onPullToRefresh() {
        val address = walletId
        if (address == null || walletJob?.isActive != true) {
            observeWallet()
            return
        }
        getBalance(address)
        refreshActivities()
    }

    private fun refreshActivities() {
        activitiesJob?.cancel()
        activitiesJob = viewModelScope.launch {
            // A failed read keeps the list as it is; it is read again on the next refresh.
            guarded {
                val events =
                    withContext(coroutineManager.io) {
                        transactionHistoryHandler.getCachedEvents(TX_HISTORY_COUNT, assetId)
                    }
                state = state.copy(
                    state = state.state.copy(
                        events = events,
                    )
                )
            }
        }
    }

    fun onRangeChosen(range: StatsRange) = chart.choose(range)

    fun onRecentClick() {
        assetsRouter.showTxList(assetId)
    }

    fun onAssetIdClick() {
        clipboardManager.addToClipboard(assetId)
        copiedToast.trigger()
    }

    fun onHistoryItemClick(txHash: String) {
        assetsRouter.showTxDetails(txHash)
    }

    fun sendClicked() {
        assetsRouter.showSend(assetId, anyNetwork = false)
    }

    fun swapClicked() {
        polkaswapRouter.showSwap(tokenFromId = assetId)
    }

    fun receiveClicked() {
        walletRouter.openQrCodeFlow()
    }

    fun bridgeClicked() {
        walletRouter.openHashiBridge(assetId)
    }

    fun onPoolClick(ids: StringPair) {
        polkaswapRouter.showPoolDetails(ids)
    }

    fun onBalanceClick() {
        val shown = state.state.xorBalance
        val details = when {
            shown != null -> null
            state.loading -> return
            else -> frozenDetails ?: return
        }
        state = state.copy(state = state.state.copy(xorBalance = details))
    }

    /** All fields use the same token, price and balance as the card. */
    private fun Token.frozenDetails(balance: XorAssetBalance): FrozenXorDetailsModel {
        fun amount(value: BigDecimal) = printBalance(value, numbersFormatter, AssetHolder.ROUNDING)
        return FrozenXorDetailsModel(
            frozen = amount(balance.frozen),
            frozenFiat = valueOrEmpty(balance.frozen),
            bonded = amount(balance.bonded),
            bondedFiat = valueOrEmpty(balance.bonded),
            locked = amount(balance.locked),
            lockedFiat = valueOrEmpty(balance.locked),
            reserved = amount(balance.reserved),
            reservedFiat = valueOrEmpty(balance.reserved),
            redeemable = amount(balance.redeemable),
            redeemableFiat = valueOrEmpty(balance.redeemable),
            unbonding = amount(balance.unbonding),
            unbondingFiat = valueOrEmpty(balance.unbonding),
        )
    }

    /**
     * What [amount] of this token is worth, or nothing when the token has no price: an amount stands alone rather than
     * over a "$0" it is not worth. A positive value under a cent is "<$0.01", never "$0".
     */
    private fun Token.valueOrEmpty(amount: BigDecimal): String =
        calcFiat(amount)?.let { AmountFormat.fiatAtLeastCent(it, fiatSymbol.orEmpty(), numbersFormatter) }.orEmpty()
}
