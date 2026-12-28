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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.SuspendableProperty
import jp.co.soramitsu.androidfoundation.format.isZero
import jp.co.soramitsu.androidfoundation.format.nullZero
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.domain.subtractFee
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.presentation.compose.states.ButtonState
import jp.co.soramitsu.common.presentation.transaction.TransactionResultBadge
import jp.co.soramitsu.common.presentation.transaction.badge
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.ext.lazyAsync
import jp.co.soramitsu.common.view.ViewHelper
import jp.co.soramitsu.common_wallet.domain.model.WithDesired
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.common_wallet.presentation.compose.util.PolkaswapFormulas
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.emptySearchTokenFilter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.SwapInteractor
import jp.co.soramitsu.feature_polkaswap_api.domain.model.SwapDetails
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.SwapMainState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.defaultSwapDetailsState
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@ExperimentalCoroutinesApi
@FlowPreview
class SwapViewModel @AssistedInject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val walletInteractor: WalletInteractor,
    private val swapInteractor: SwapInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val resourceManager: ResourceManager,
    private val assetsRouter: AssetsRouter,
    @Assisted("idfrom") private val token1Id: String,
    @Assisted("idto") private val token2Id: String,
) : BaseViewModel() {

    @AssistedFactory
    interface AssistedSwapViewModelFactory {
        fun create(
            @Assisted("idfrom") idFrom: String,
            @Assisted("idto") idTo: String,
        ): SwapViewModel
    }

    private val assetsList = mutableListOf<Asset>()
    private var assetCatalogUnavailable = false
    private var catalogSubscription: Job? = null
    private val feeTokenAsync by viewModelScope.lazyAsync { walletInteractor.getFeeToken() }
    private suspend fun feeToken() = feeTokenAsync.await()

    private class PropertyValue(var reloadMarkets: Boolean = false) {
        @Synchronized
        fun reset() {
            reloadMarkets = false
        }

        @Synchronized
        fun newReloadMarkets(v: Boolean): PropertyValue {
            reloadMarkets = reloadMarkets or v
            return this
        }
    }

    val navigationDisclaimerEvent = SingleLiveEvent<Unit>()

    // Edits invalidate an in-flight price even before the debounced collector starts the next one.
    private var quoteRevision = 0L
    private var isExtrinsicSubmitted = false

    private val property = PropertyValue()

    private val onChangedProperty = SuspendableProperty<PropertyValue>(1)

    private val availableMarkets = mutableListOf<Market>()
    private var marketsTokenPair: Pair<String, String>? = null
    private var desired: WithDesired = WithDesired.INPUT
    private val swapDetails: SwapDetails? get() = _swapMainState.value.quote

    /**
     * The last request for a price failed, so there is no quote for the pair and amount now on
     * screen. Review and Confirm stay off until a quote arrives: the minimum received (or maximum
     * sold) of an earlier quote must never be signed for a different amount or pair.
     */
    private var quoteUnavailable = false
    private var networkFee: BigDecimal? = null

    /** A share of the XOR balance taken before the network fee was known. */
    private var shareBeforeFee: Int? = null

    private val _swapMainState = MutableStateFlow(
        SwapMainState(
            tokenFromState = null,
            tokenToState = null,
            slippage = 0.5,
            market = Market.SMART,
            selectMarketState = null,
            details = defaultSwapDetailsState(),
            swapButtonState = ButtonState(
                text = resourceManager.getString(R.string.choose_tokens),
                enabled = false,
                loading = false
            ),
            confirmButtonState = ButtonState(
                text = resourceManager.getString(R.string.common_confirm),
                enabled = false,
                loading = false
            ),
            confirmText = AnnotatedString(""),
            confirmResult = null,
        )
    )
    val swapMainState = _swapMainState.asStateFlow()

    private var pickingFrom: Boolean? = null
    private val _swapTokensFilter = MutableStateFlow(emptySearchTokenFilter)
    val swapTokensFilter = _swapTokensFilter.asStateFlow()

    private val amountFrom: BigDecimal
        get() = _swapMainState.value.tokenFromState?.amount.orZero()
    private val amountTo: BigDecimal
        get() = _swapMainState.value.tokenToState?.amount.orZero()

    override fun startScreen(): String = SwapRoutes.start

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.copy(
            basic = toolbarState.value!!.basic.copy(
                searchValue = value
            )
        )

        _swapTokensFilter.value = _swapTokensFilter.value.copy(
            filter = value,
        )
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        if (curDest != SwapRoutes.selectToken) pickingFrom = null
        _toolbarState.value?.let { state ->
            _toolbarState.value = state.copy(
                type = if (curDest == SwapRoutes.start || curDest == SwapRoutes.confirm) SoramitsuToolbarType.ImageCentered() else SoramitsuToolbarType.SmallCentered(),
                basic = state.basic.copy(
                    title = if (curDest == SwapRoutes.start || curDest == SwapRoutes.confirm) R.drawable.ic_polkaswap_full_title else when (curDest) {
                        SwapRoutes.slippage -> R.string.slippage
                        SwapRoutes.markets -> R.string.polkaswap_market_title
                        SwapRoutes.selectToken -> R.string.choose_token
                        else -> ""
                    },
                    searchEnabled = curDest == SwapRoutes.selectToken,
                    searchValue = if (curDest == SwapRoutes.selectToken) _swapTokensFilter.value.filter else ""
                )
            )
        }
    }

    private val mainToolbarState = SoramitsuToolbarState(
        type = SoramitsuToolbarType.ImageCentered(),
        basic = BasicToolbarState(
            title = R.drawable.ic_polkaswap_full_title,
            navIcon = R.drawable.ic_arrow_left,
        ),
    )

    init {
        _toolbarState.value = mainToolbarState

        swapInteractor.getPolkaswapDisclaimerVisibility()
            .catch {
                onError(it)
            }
            .onEach {
                delay(500)
                if (it) navigationDisclaimerEvent.trigger()
            }
            .launchIn(viewModelScope)
        viewModelScope.launch {
            swapInteractor.observeSelectedMarket()
                .catch {
                    onError(it)
                }
                .collectLatest {
                    _swapMainState.value = _swapMainState.value.copy(
                        market = it
                    )
                    clearQuote()
                    onChangedProperty.set(property.newReloadMarkets(false))
                }
        }
        swapInteractor.observeSwap()
            .catch {
                onError(it)
            }
            .onEach {
                _swapMainState.value = _swapMainState.value.copy(
                    tokenFromState = _swapMainState.value.tokenFromState?.copy(
                        amount = BigDecimal.ZERO,
                        amountFiat = "",
                    ),
                    tokenToState = _swapMainState.value.tokenToState?.copy(
                        amount = BigDecimal.ZERO,
                        amountFiat = "",
                    ),
                    details = defaultSwapDetailsState(),
                    swapButtonState = ButtonState(
                        text = resourceManager.getString(R.string.common_enter_amount),
                        enabled = false,
                        loading = false,
                    ),
                    confirmButtonState = ButtonState(
                        text = resourceManager.getString(R.string.common_confirm),
                        enabled = false,
                        loading = false,
                    ),
                    confirmResult = null,
                )
                clearQuote()
                onChangedProperty.set(property.newReloadMarkets(false))
            }
            // After onEach, so a failure while clearing the form is handled here as well.
            .catch { onError(it) }
            .launchIn(viewModelScope)

        observeAssets()

        swapInteractor.observePoolReserves()
            .catch {
                onError(it)
            }
            .onEach {
                onChangedProperty.set(property.newReloadMarkets(false))
            }
            .launchIn(viewModelScope)

        viewModelScope.launch {
            onChangedProperty.observe()
                .debounce(ViewHelper.debounce)
                .catch {
                    onError(it)
                }
                .collectLatest {
                    // A failed recalculation must not end this collector (the screen would stop
                    // reacting), must not leave the button spinning and must never leave
                    // viewModelScope uncaught.
                    var quoteSettled = false
                    try {
                        if (assetCatalogUnavailable || missingBalance()) {
                            toggleSwapButtonStatus()
                            resetLoading()
                            return@collectLatest
                        }
                        // Markets belong to one token pair: they are read again after a pool
                        // sync, for a new pair, and while none were found for this pair.
                        if (
                            it.reloadMarkets ||
                            selectedTokenPair() != marketsTokenPair ||
                            availableMarkets.isEmpty()
                        ) {
                            getMarkets()
                            property.reset()
                        }
                        // A quote is only calculated from the markets of the selected pair.
                        if (selectedTokenPair() == marketsTokenPair) {
                            recalcDetails()
                        }
                        quoteSettled = true
                        toggleSwapButtonStatus()
                        updateTransactionReminderWarningVisibility()
                        resetLoading()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (t: Throwable) {
                        onError(t)
                        if (!quoteSettled) {
                            // The quote on screen may belong to other input: it is dropped and
                            // Review and Confirm go off. A failure after the quote was settled
                            // (the optional XOR reminder) leaves the valid quote alone.
                            clearQuote(unavailable = true)
                            toggleSwapButtonStatus()
                        }
                        resetLoading()
                    }
                }
        }
    }

    private fun observeAssets() {
        catalogSubscription?.cancel()
        catalogSubscription = assetsInteractor.subscribeAssetsActiveOfCurAccount()
            .catch { failure ->
                WalletDiagnostics.recordException(failure)
                emit(emptyList())
            }
            .distinctUntilChanged()
            .onEach { assets ->
                assetsList.clear()
                assetsList.addAll(assets)
                if (assets.isEmpty()) {
                    showCatalogUnavailable()
                    return@onEach
                }

                if (_swapMainState.value.tokenFromState == null && token1Id.isNotEmpty()) {
                    assetsInteractor.getAssetOrThrow(token1Id).let { assetFrom ->
                        _swapMainState.value = _swapMainState.value.copy(
                            tokenFromState = AssetAmountInputState(
                                token = assetFrom.token,
                                balance = getAssetBalanceText(assetFrom),
                                amount = null,
                                amountFiat = "",
                                enabled = false,
                            ),
                        )
                    }
                }

                if (_swapMainState.value.tokenToState == null && token2Id.isNotEmpty()) {
                    assetsInteractor.getAssetOrThrow(token2Id).let { assetTo ->
                        _swapMainState.value = _swapMainState.value.copy(
                            tokenToState = AssetAmountInputState(
                                token = assetTo.token,
                                balance = getAssetBalanceText(assetTo),
                                amount = null,
                                amountFiat = "",
                                enabled = false,
                            ),
                        )
                    }
                }

                val previous = _swapMainState.value
                val from = previous.tokenFromState?.refreshed()
                val to = previous.tokenToState?.refreshed()
                assetCatalogUnavailable = false
                _swapMainState.value = previous.copy(
                    tokenFromState = from,
                    tokenToState = to,
                    assetCatalogUnavailable = false,
                )
                pickingFrom?.let(::updatePickerTokens)
                // Invalidate synchronously. A tap may arrive before the debounced quote refresh.
                if (missingBalance() || from?.token?.precision != previous.tokenFromState?.token?.precision ||
                    to?.token?.precision != previous.tokenToState?.token?.precision
                ) {
                    clearQuote()
                    toggleSwapButtonStatus()
                } else if (swapDetails != null) {
                    toggleSwapButtonStatus()
                }

                if (networkFee == null) {
                    // A failure here must not end this balance subscription; the fee is asked
                    // again with the next balance update, the next quote or Try again.
                    refreshNetworkFee()
                }

                onChangedProperty.set(property.newReloadMarkets(false))
            }
            .catch { failure ->
                WalletDiagnostics.recordException(failure)
                showCatalogUnavailable()
            }
            .launchIn(viewModelScope)
    }

    private fun missingBalance(): Boolean {
        val (from, to) = selectedTokenPair() ?: return false
        return getAsset(from) == null || getAsset(to) == null || getFeeAsset() == null
    }

    private fun AssetAmountInputState.refreshed(): AssetAmountInputState {
        val asset = getAsset(token.id) ?: return copy(balance = "")
        val exact = AmountFormat.exactInput(amount, asset.token.precision)
        val incompatible = amount != null && exact == null
        return copy(
            token = asset.token,
            balance = getAssetBalanceText(asset),
            amount = exact,
            amountFiat = AmountFormat.transactionFiat(asset.token, exact?.takeIf { it.signum() > 0 }, numbersFormatter),
            error = incompatible || error,
            errorHint = if (incompatible) {
                resourceManager.getString(R.string.hashi_bridge_error_decimals).format(asset.token.precision)
            } else errorHint,
        )
    }

    private fun showCatalogUnavailable() {
        assetsList.clear()
        pickingFrom?.let(::updatePickerTokens)
        assetCatalogUnavailable = true
        availableMarkets.clear()
        marketsTokenPair = null
        clearQuote()
        _swapMainState.value = _swapMainState.value.copy(
            assetCatalogUnavailable = true,
            details = defaultSwapDetailsState(),
            selectMarketState = null,
            feeUnavailable = null,
            tokenFromState = _swapMainState.value.tokenFromState?.copy(balance = ""),
            tokenToState = _swapMainState.value.tokenToState?.copy(balance = ""),
            swapButtonState = _swapMainState.value.swapButtonState.copy(
                text = resourceManager.getString(R.string.wallet_assets_unavailable),
                enabled = false,
                loading = false,
            ),
            confirmButtonState = _swapMainState.value.confirmButtonState.copy(
                text = resourceManager.getString(R.string.wallet_assets_unavailable),
                enabled = false,
            ),
        )
    }

    fun retryAssets() {
        if (_swapMainState.value.refreshingAssets) return
        _swapMainState.value = _swapMainState.value.copy(refreshingAssets = true)
        observeAssets()
        viewModelScope.launch {
            try {
                assetsInteractor.updateBalanceVisibleAssets()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                WalletDiagnostics.recordException(failure)
            } finally {
                _swapMainState.value = _swapMainState.value.copy(refreshingAssets = false)
            }
        }
    }

    fun onDisclaimerClose() {
        viewModelScope.launch {
            guarded { swapInteractor.setPolkaswapDisclaimerVisibility(false) }
        }
    }

    fun onSlippageClick() {
        _swapMainState.value = _swapMainState.value.copy(
            tokenFromState = _swapMainState.value.tokenFromState?.copy(
                amount = _swapMainState.value.tokenFromState?.amount?.nullZero(),
            ),
            tokenToState = _swapMainState.value.tokenToState?.copy(
                amount = _swapMainState.value.tokenToState?.amount?.nullZero(),
            ),
        )
    }

    fun onMarketClick() {
        _swapMainState.value = _swapMainState.value.copy(
            selectMarketState = _swapMainState.value.market to availableMarkets.takeIf { selectedTokenPair() == marketsTokenPair }.orEmpty().toList(),
            tokenFromState = _swapMainState.value.tokenFromState?.copy(
                amount = _swapMainState.value.tokenFromState?.amount?.nullZero(),
            ),
            tokenToState = _swapMainState.value.tokenToState?.copy(
                amount = _swapMainState.value.tokenToState?.amount?.nullZero(),
            ),
        )
    }

    fun fromCardClicked() = openTokenPicker(from = true)

    fun toCardClicked() = openTokenPicker(from = false)

    private fun openTokenPicker(from: Boolean) {
        pickingFrom = from
        _swapTokensFilter.value = emptySearchTokenFilter
        updatePickerTokens(from)
        val state = _swapMainState.value
        _swapMainState.value = state.copy(
            tokenFromState = state.tokenFromState?.let { it.copy(amount = it.amount?.nullZero()) },
            tokenToState = state.tokenToState?.let { it.copy(amount = it.amount?.nullZero()) },
        )
    }

    private fun updatePickerTokens(from: Boolean) {
        val state = _swapMainState.value
        val other = if (from) state.tokenToState else state.tokenFromState
        _swapTokensFilter.value = _swapTokensFilter.value.copy(
            tokenIds = assetsList.map { it.token.id }.filter { it != other?.token?.id },
            restrictToTokenIds = true,
        )
    }

    private suspend fun updateTransactionReminderWarningVisibility() =
        with(_swapMainState.value) {
            if (tokenFromState == null || tokenToState == null)
                return@with
            val change = if (tokenFromState.token.id == SubstrateOptionsProvider.feeAssetId) {
                tokenFromState.amount
            } else if (tokenToState.token.id == SubstrateOptionsProvider.feeAssetId) {
                -tokenToState.amount.orZero()
            } else {
                null
            }
            val result = assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = networkFee.orZero(),
                xorChange = change,
            )

            if (details !== _swapMainState.value.details) return@with
            _swapMainState.value = _swapMainState.value.copy(
                details = details.copy(
                    shouldTransactionReminderInsufficientWarningBeShown = result && swapButtonState.enabled,
                )
            )
        }

    fun fromAssetSelected(tokenId: String) = selectToken(tokenId, WithDesired.INPUT)

    fun toAssetSelected(tokenId: String) = selectToken(tokenId, WithDesired.OUTPUT)

    fun onMarketSelected(market: Market) {
        swapInteractor.setSwapMarket(market)
        _swapMainState.value = _swapMainState.value.copy(
            selectMarketState = null,
        )
    }

    fun onTokensSwapClick() {
        desired = if (desired == WithDesired.INPUT) WithDesired.OUTPUT else WithDesired.INPUT
        _swapMainState.value = _swapMainState.value.copy(
            tokenFromState = _swapMainState.value.tokenToState?.copy(
                amount = _swapMainState.value.tokenToState?.amount?.nullZero(),
            ),
            tokenToState = _swapMainState.value.tokenFromState?.copy(
                amount = _swapMainState.value.tokenFromState?.amount?.nullZero(),
            ),
        )
        clearQuote()
        setSwapButtonLoading(true)
        onChangedProperty.set(property.newReloadMarkets(false))
    }

    private fun selectToken(tokenId: String, side: WithDesired) {
        val asset = getAsset(tokenId) ?: return
        val state = _swapMainState.value
        val from = side == WithDesired.INPUT
        val current = if (from) state.tokenFromState else state.tokenToState
        if (current?.token?.id == tokenId) return
        // Only the edited side carries a draft. The previous quote belongs to another pair.
        val draft = if (desired != side) null else (if (from) amountFrom else amountTo).nullZero()
        val exact = AmountFormat.exactInput(draft, asset.token.precision)
        val incompatible = draft != null && exact == null
        val selected = AssetAmountInputState(
            token = asset.token,
            balance = getAssetBalanceText(asset),
            amount = exact,
            amountFiat = AmountFormat.transactionFiat(asset.token, exact, numbersFormatter),
            enabled = !from || state.tokenToState != null,
            error = incompatible,
            errorHint = if (incompatible) {
                resourceManager.getString(R.string.hashi_bridge_error_decimals).format(asset.token.precision)
            } else "",
        )
        _swapMainState.value = if (from) state.copy(tokenFromState = selected) else state.copy(tokenToState = selected)
        clearQuote()
        onChangedProperty.set(property.newReloadMarkets(true))
    }

    /**
     * Gets the swap network fee. Returns false, and shows the calm fee notice with Try again,
     * when it can't be checked (for example while the reviewed SORA endpoint can't be reached).
     */
    private suspend fun refreshNetworkFee(): Boolean = try {
        networkFee = swapInteractor.fetchSwapNetworkFee(feeToken())
        shareBeforeFee?.let { percent ->
            shareBeforeFee = null
            // The share was taken when the fee it has to leave was not known.
            if (_swapMainState.value.tokenFromState?.token?.id == SubstrateOptionsProvider.feeAssetId) {
                fromInputPercentClicked(percent)
            }
        }
        if (_swapMainState.value.feeUnavailable != null) {
            _swapMainState.value = _swapMainState.value.copy(feeUnavailable = null)
        }
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        WalletDiagnostics.recordException(error)
        _swapMainState.value = _swapMainState.value.copy(
            feeUnavailable = NetworkFeeUnavailable.from(error),
        )
        false
    }

    /** Try again on the fee notice. */
    fun onRetryFee() {
        viewModelScope.launch {
            guarded {
                setSwapButtonLoading(true)
                if (networkFee != null || refreshNetworkFee()) {
                    onChangedProperty.set(property.newReloadMarkets(false))
                } else {
                    toggleSwapButtonStatus()
                    resetLoading()
                }
            }
        }
    }

    private fun toggleSwapButtonStatus() {
        val unavailable = missingBalance()
        val ok = if (unavailable) null else isBalanceOk()

        val (text, enabled) = when {
            // U9: swapping signs a transaction, which is off in read-only mode.
            WalletRecoveryCapabilityGate.isUserMutationBlocked() ->
                resourceManager.getString(R.string.safe_mode_read_only_send_off) to false
            assetCatalogUnavailable -> resourceManager.getString(R.string.wallet_assets_unavailable) to false
            unavailable -> resourceManager.getString(R.string.balance_unavailable) to false
            _swapMainState.value.tokenFromState == null || _swapMainState.value.tokenToState == null -> {
                resourceManager.getString(R.string.choose_tokens) to false
            }

            // Only an answer says so. Markets that could not be read are "Price unavailable" below.
            availableMarkets.isEmpty() && marketsTokenPair == selectedTokenPair() -> {
                resourceManager.getString(R.string.polkaswap_pool_not_created) to false
            }

            _swapMainState.value.tokenFromState != null && amountFrom.isZero() && desired == WithDesired.INPUT -> {
                resourceManager.getString(R.string.common_enter_amount) to false
            }

            _swapMainState.value.tokenToState != null && amountTo.isZero() && desired == WithDesired.OUTPUT -> {
                resourceManager.getString(R.string.common_enter_amount) to false
            }

            _swapMainState.value.feeUnavailable != null -> {
                resourceManager.getString(R.string.network_fee_unavailable_short) to false
            }

            quoteUnavailable -> {
                resourceManager.getString(R.string.tx_outcome_quote_unavailable) to false
            }

            ok?.isEmpty() == true -> {
                resourceManager.getString(R.string.review) to true
            }

            ok?.isNotEmpty() == true -> {
                resourceManager.getString(R.string.polkaswap_insufficient_balance)
                    .format(ok) to false
            }

            swapDetails == null -> {
                resourceManager.getString(R.string.polkaswap_insufficient_liqudity)
                    .format("") to false
            }

            else -> {
                resourceManager.getString(R.string.choose_tokens) to false
            }
        }

        val (text2, enabled2) = when {
            WalletRecoveryCapabilityGate.isUserMutationBlocked() ->
                resourceManager.getString(R.string.safe_mode_read_only_send_off) to false
            assetCatalogUnavailable -> resourceManager.getString(R.string.wallet_assets_unavailable) to false
            unavailable -> resourceManager.getString(R.string.balance_unavailable) to false
            _swapMainState.value.feeUnavailable != null ->
                resourceManager.getString(R.string.network_fee_unavailable_short) to false
            quoteUnavailable ->
                resourceManager.getString(R.string.tx_outcome_quote_unavailable) to false
            ok?.isNotEmpty() == true -> {
                resourceManager.getString(R.string.polkaswap_insufficient_balance)
                    .format(ok) to false
            }

            swapDetails == null -> {
                resourceManager.getString(R.string.polkaswap_insufficient_liqudity)
                    .format("") to false
            }

            ok == null -> resourceManager.getString(R.string.balance_unavailable) to false
            else -> resourceManager.getString(R.string.common_confirm) to true
        }

        _swapMainState.value = _swapMainState.value.copy(
            swapButtonState = _swapMainState.value.swapButtonState.copy(
                text = text,
                enabled = enabled,
            ),
            confirmButtonState = _swapMainState.value.confirmButtonState.copy(
                text = text2,
                enabled = enabled2 && !isExtrinsicSubmitted,
            )
        )
    }

    private fun selectedTokenPair(): Pair<String, String>? {
        val tokenFromId = _swapMainState.value.tokenFromState?.token?.id ?: return null
        val tokenToId = _swapMainState.value.tokenToState?.token?.id ?: return null
        return tokenFromId to tokenToId
    }

    private suspend fun getMarkets() {
        val tokenPair = selectedTokenPair() ?: return
        availableMarkets.clear()
        marketsTokenPair = null
        clearQuote()
        try {
            val markets = swapInteractor.fetchAvailableSources(tokenPair.first, tokenPair.second)
            // Token selection can change before the debounced collector cancels this lookup.
            if (selectedTokenPair() == tokenPair) {
                availableMarkets.addAll(markets.orEmpty())
                marketsTokenPair = tokenPair
                if (_swapMainState.value.selectMarketState != null) {
                    _swapMainState.value = _swapMainState.value.copy(selectMarketState = _swapMainState.value.market to availableMarkets.toList())
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            onError(error)
            clearQuote(unavailable = true)
        }
    }

    /**
     * @return null - can't calculate, empty - ok, not empty - token symbol
     */
    private fun isBalanceOk(): String? {
        return _swapMainState.value.tokenFromState?.let { fromAsset ->
            _swapMainState.value.tokenToState?.let { toAsset ->
                swapDetails?.let { details ->
                    getFeeAsset()?.let { feeAsset ->
                        if (amountFrom > BigDecimal.ZERO) {
                            val result = swapInteractor.checkSwapBalances(
                                fromToken = fromAsset.token,
                                fromTokenBalance = getTransferable(fromAsset.token.id),
                                fromAmount = amountFrom,
                                swapFee = details.networkFee,
                                feeBalance = feeAsset.balance.transferable,
                                feeToken = feeAsset.token,
                                toToken = toAsset.token,
                                toTokenBalance = getTransferable(toAsset.token.id),
                                toAmount = amountTo,
                                desired = desired,
                                swapDetails = details
                            )
                            when (result) {
                                null -> {
                                    ""
                                }

                                fromAsset.token -> {
                                    fromAsset.token.symbol
                                }

                                else -> {
                                    feeAsset.token.symbol
                                }
                            }
                        } else null
                    }
                }
            }
        }
    }

    private fun setSwapButtonLoading(loading: Boolean) {
        _swapMainState.value = _swapMainState.value.copy(
            swapButtonState = _swapMainState.value.swapButtonState.copy(
                loading = loading,
            ),
        )
    }

    private fun resetLoading() {
        setSwapButtonLoading(false)
        _swapMainState.value = _swapMainState.value.copy(
            tokenFromState = _swapMainState.value.tokenFromState?.copy(
                enabled = _swapMainState.value.tokenFromState != null && _swapMainState.value.tokenToState != null,
            ),
        )
        _swapMainState.value = _swapMainState.value.copy(
            tokenToState = _swapMainState.value.tokenToState?.copy(
                enabled = _swapMainState.value.tokenFromState != null && _swapMainState.value.tokenToState != null,
            ),
        )
    }

    private suspend fun recalcDetails() {
        val state = _swapMainState.value
        val from = state.tokenFromState ?: return clearQuote()
        val to = state.tokenToState ?: return clearQuote()
        val input = desired == WithDesired.INPUT
        val amount = if (input) amountFrom else amountTo
        if (amount.signum() <= 0) return clearQuote()

        val revision = quoteRevision
        if (networkFee == null && !refreshNetworkFee()) return clearQuote()
        val fee = feeToken()
        if (revision != quoteRevision) return
        val details = try {
            swapInteractor.calcDetails(from.token, to.token, fee, amount, desired, state.slippage)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (revision == quoteRevision) {
                onError(failure)
                clearQuote(unavailable = true)
            }
            return
        }
        if (revision != quoteRevision) return
        if (details == null) return clearQuote()

        val current = _swapMainState.value
        val quoted = (if (input) current.tokenToState else current.tokenFromState)?.token ?: return clearQuote()
        val limit = AmountFormat.exact(details.minmax, quoted.symbol, numbersFormatter)
        val fiat = AmountFormat.transactionFiat(quoted, details.amount, numbersFormatter)
        val per1 = formatRate(details.per1)
        val per2 = formatRate(details.per2)
        val next = current.copy(
            tokenFromState = if (input) current.tokenFromState else current.tokenFromState?.copy(
                amount = details.amount, amountFiat = fiat,
            ),
            tokenToState = if (!input) current.tokenToState else current.tokenToState?.copy(
                amount = details.amount, amountFiat = fiat,
            ),
            confirmText = confirmationHint(limit),
            quote = details,
            details = current.details.copy(
                transactionFee = AmountFormat.exact(details.networkFee, fee.symbol, numbersFormatter),
                transactionFeeFiat = AmountFormat.transactionFiat(getFeeAsset()?.token ?: fee, details.networkFee, numbersFormatter),
                priceFromTo = if (input) per1 else per2,
                priceFromToTitle = "${from.token.symbol} / ${to.token.symbol}",
                priceToFrom = if (input) per2 else per1,
                priceToFromTitle = "${to.token.symbol} / ${from.token.symbol}",
                minmaxTitle = if (input) R.string.polkaswap_minimum_received else R.string.polkaswap_maximum_sold,
                minmaxHint = if (input) R.string.polkaswap_minimum_received_info else R.string.polkaswap_maximum_sold_info,
                minmaxValue = limit,
                minmaxValueFiat = AmountFormat.transactionFiat(quoted, details.minmax, numbersFormatter),
                route = details.swapRoute?.joinToString("->").orEmpty(),
            ),
        )
        quoteUnavailable = false
        _swapMainState.value = next
    }

    private fun formatRate(rate: BigDecimal): String {
        // Count the leading fractional zeros separately from the significant digits.
        val leadingZeros = (rate.scale() - rate.precision()).coerceAtLeast(0)
        return numbersFormatter.formatBigDecimal(rate, leadingZeros + AssetHolder.ROUNDING)
    }

    /** Keep the amount the user entered. Everything derived from the quote expires together. */
    private fun clearQuote(unavailable: Boolean = false) {
        quoteRevision++
        quoteUnavailable = unavailable
        val state = _swapMainState.value
        _swapMainState.value = state.copy(
            quote = null,
            tokenFromState = if (desired == WithDesired.INPUT) state.tokenFromState else
                state.tokenFromState?.copy(amount = null, amountFiat = "", error = false, errorHint = ""),
            tokenToState = if (desired == WithDesired.OUTPUT) state.tokenToState else
                state.tokenToState?.copy(amount = null, amountFiat = "", error = false, errorHint = ""),
            details = defaultSwapDetailsState(),
            confirmText = AnnotatedString(""),
            swapButtonState = state.swapButtonState.copy(enabled = false),
            confirmButtonState = state.confirmButtonState.copy(enabled = false),
        )
    }

    fun onFromAmountChange(value: BigDecimal) = changeAmount(value, WithDesired.INPUT)

    fun onToAmountChange(value: BigDecimal) = changeAmount(value, WithDesired.OUTPUT)

    private fun changeAmount(value: BigDecimal, side: WithDesired) {
        desired = side
        shareBeforeFee = null
        clearQuote()
        val state = _swapMainState.value
        val input = side == WithDesired.INPUT
        val loading = value.signum() > 0
        fun AssetAmountInputState.edited() = copy(
            amount = value,
            amountFiat = if (loading) AmountFormat.transactionFiat(token, value, numbersFormatter) else "",
            error = false,
            errorHint = "",
        )
        _swapMainState.value = state.copy(
            tokenFromState = if (input) state.tokenFromState?.edited() else state.tokenFromState?.copy(enabled = !loading),
            tokenToState = if (!input) state.tokenToState?.edited() else state.tokenToState?.copy(enabled = !loading),
            swapButtonState = state.swapButtonState.copy(loading = loading),
        )
        // The shared property collector already debounces changes, including Max and repeated edits.
        onChangedProperty.set(property.newReloadMarkets(false))
    }

    fun fromAmountFocused() = focusAmount(WithDesired.INPUT)

    fun toAmountFocused() = focusAmount(WithDesired.OUTPUT)

    private fun focusAmount(side: WithDesired) {
        if (desired == side) return
        // Without a quote the other field is empty. Only an edit can replace the draft.
        val amount = if (side == WithDesired.INPUT) amountFrom else amountTo
        if (amount.signum() <= 0) return
        // The value the user touched is now the fixed side. Expire the opposite side and its limit.
        desired = side
        clearQuote()
        onChangedProperty.set(property.newReloadMarkets(false))
    }

    private fun confirmationHint(limit: String): AnnotatedString {
        val template = if (desired == WithDesired.INPUT) {
            R.string.polkaswap_output_estimated
        } else {
            R.string.polkaswap_input_estimated
        }
        val text = resourceManager.getString(template).format(limit)
        val start = text.indexOf(limit)
        return buildAnnotatedString {
            append(text)
            if (start >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, start + limit.length)
        }
    }

    fun swapClicked(): Boolean {
        if (isExtrinsicSubmitted || resultHeld || swapDetails == null) return false
        val state = _swapMainState.value
        if (!state.swapButtonState.enabled || state.swapButtonState.loading) return false
        _swapMainState.value = state.copy(
            confirmResult = null,
            confirmButtonState = ButtonState(
                text = resourceManager.getString(R.string.common_confirm),
                enabled = true,
                loading = false,
            ),
        )
        return true
    }

    fun onConfirmClicked(review: SwapMainState = swapMainState.value) =
        confirmSwap(review, confirmedDuplicate = false)

    /**
     * Sends the reviewed swap and shows exactly what is known afterwards. A swap that reached the
     * network (confirmed, failed on chain, or still waiting) opens its transaction page, which
     * carries the status and follows it. A swap that did not reach the network (refused by the
     * node, or not prepared) is explained in a dialog and the screen stays, so nothing here ever
     * marks a broadcast swap as rejected.
     *
     * The result arrives after a wait of up to two minutes, so the app can be in the background
     * or behind the PIN lock by then. The dialogs are delivered when the screen is shown again;
     * the transaction page opens when it is in front (see [openTransactionPage]). Until then
     * the result mark stays on the confirm screen and Confirm stays off.
     */
    private fun confirmSwap(review: SwapMainState, confirmedDuplicate: Boolean) {
        // A Confirm is on its way, or a swap of this screen reached the network and its page
        // has not opened yet. (The duplicate question clears the mark before it asks.)
        if (isExtrinsicSubmitted || resultHeld) return
        // Nothing is sent while the button is shown off or busy (a second tap of the same Confirm).
        val current = _swapMainState.value
        val confirmButton = current.confirmButtonState
        if (!confirmButton.enabled || confirmButton.loading) return
        val details = current.quote ?: return
        val fromState = current.tokenFromState ?: return
        val toState = current.tokenToState ?: return
        // A price update can arrive between rendering the review and handling its tap.
        fun AssetAmountInputState.matches(displayed: AssetAmountInputState?) =
            displayed != null && token.id == displayed.token.id &&
                token.precision == displayed.token.precision && amount == displayed.amount
        if (review.quote != details || !fromState.matches(review.tokenFromState) || !toState.matches(review.tokenToState) ||
            review.details.minmaxTitle != current.details.minmaxTitle ||
            review.slippage != current.slippage || review.market != current.market
        ) return
        val direction = desired
        isExtrinsicSubmitted = true
        viewModelScope.launch {
            setConfirmButton(enabled = false, loading = true)
            var outcome: TransactionOutcome? = null
            var notSent: Throwable? = null
            try {
                outcome = swapInteractor.swap(
                    fromState.token,
                    toState.token,
                    direction,
                    if (direction == WithDesired.INPUT) fromState.amount.orZero() else toState.amount.orZero(),
                    details.minmax,
                    details.networkFee,
                    details.dex.dexId,
                    if (direction == WithDesired.OUTPUT) fromState.amount.orZero() else toState.amount.orZero(),
                    confirmedDuplicate,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: DuplicateWaitingTransactionException) {
                isExtrinsicSubmitted = false
                setConfirmButton(enabled = true, loading = false)
                askBeforeSendingAgain(resourceManager) { confirmSwap(review, confirmedDuplicate = true) }
                return@launch
            } catch (t: Throwable) {
                notSent = t
            }
            val reachedNetwork = outcome != null && outcome !is TransactionOutcome.RefusedByNode
            isExtrinsicSubmitted = reachedNetwork
            _swapMainState.value = _swapMainState.value.copy(
                confirmButtonState = _swapMainState.value.confirmButtonState.copy(
                    enabled = false,
                    loading = false,
                ),
                confirmResult = outcome?.badge() ?: TransactionResultBadge.NOT_SENT,
            )
            delay(RESULT_BADGE_MILLIS)
            when (outcome) {
                is TransactionOutcome.Confirmed,
                is TransactionOutcome.Waiting,
                is TransactionOutcome.FailedOnChain ->
                    openTransactionPage(outcome.txHash, outcome.badge())
                is TransactionOutcome.RefusedByNode -> {
                    _swapMainState.value = _swapMainState.value.copy(confirmResult = null)
                    setConfirmButton(enabled = true, loading = false)
                    showTransactionRefused(resourceManager, outcome)
                }
                null -> {
                    _swapMainState.value = _swapMainState.value.copy(confirmResult = null)
                    setConfirmButton(enabled = true, loading = false)
                    showTransactionNotSent(resourceManager, checkNotNull(notSent))
                }
            }
        }
    }

    /**
     * Opens the swap's transaction page in place of this screen, only while this screen is in
     * front. A result that arrives while the app is in the background, or while the PIN lock is
     * on top, is held and the page opens on the next resume; nothing is navigated before that.
     * While it is held the confirm screen shows the result mark and Confirm stays off, also
     * after the form was cleared for the finished swap.
     */
    private fun openTransactionPage(txHash: String, badge: TransactionResultBadge) {
        showWhenInFront { assetsRouter.showTxResult(txHash, TransactionScreen.SWAP) }
        if (resultHeld) {
            _swapMainState.value = _swapMainState.value.copy(
                confirmButtonState = _swapMainState.value.confirmButtonState.copy(
                    enabled = false,
                    loading = false,
                ),
                confirmResult = badge,
            )
        }
    }

    private fun setConfirmButton(enabled: Boolean, loading: Boolean) {
        _swapMainState.value = _swapMainState.value.copy(
            confirmButtonState = _swapMainState.value.confirmButtonState.copy(
                enabled = enabled && _swapMainState.value.swapButtonState.enabled && swapDetails != null,
                loading = loading,
            )
        )
    }

    fun slippageChanged(slippageTolerance: Double) {
        _swapMainState.value = _swapMainState.value.copy(slippage = slippageTolerance)
        clearQuote()
        onChangedProperty.set(property.newReloadMarkets(false))
    }

    fun fromInputPercentClicked(percent: Int) {
        _swapMainState.value.tokenFromState?.let { fromAsset ->
            val transferable = getAsset(fromAsset.token.id)?.balance?.transferable ?: return
            var amount = PolkaswapFormulas.calculateAmountByPercentage(
                transferable,
                percent.toDouble(),
                fromAsset.token.precision
            )

            if (fromAsset.token.id == SubstrateOptionsProvider.feeAssetId && amount > BigDecimal.ZERO) {
                amount = subtractFee(amount, transferable, networkFee)
            }
            onFromAmountChange(amount)
            if (fromAsset.token.id == SubstrateOptionsProvider.feeAssetId && networkFee == null) shareBeforeFee = percent
        }
    }

    private fun getTransferable(tokenId: String): BigDecimal {
        return assetsList.find { it.token.id == tokenId }?.balance?.transferable.orZero()
    }

    private fun getAsset(tokenId: String) =
        assetsList.find { it.token.id == tokenId }

    private fun getFeeAsset() =
        assetsList.find { it.token.id == SubstrateOptionsProvider.feeAssetId }

    private fun getAssetBalanceText(asset: Asset) =
        AmountFormat.transactionBalance(asset, numbersFormatter, 3)

    private companion object {
        const val RESULT_BADGE_MILLIS = 700L
    }
}
