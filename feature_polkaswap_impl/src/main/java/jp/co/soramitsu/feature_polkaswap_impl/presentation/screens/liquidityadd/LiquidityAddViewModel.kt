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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.liquidityadd

import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.coroutine.SuspendableProperty
import jp.co.soramitsu.androidfoundation.format.isZero
import jp.co.soramitsu.androidfoundation.format.nullZero
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.ConfirmDialogData
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.AssetBalance
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.LiquidityDetails
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.domain.SoraException
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.domain.calcFiat
import jp.co.soramitsu.common.domain.formatFiatOrEmpty
import jp.co.soramitsu.common.domain.payableAsFee
import jp.co.soramitsu.common.domain.printFiat
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.presentation.compose.states.ButtonState
import jp.co.soramitsu.common.presentation.transaction.TransactionResultBadge
import jp.co.soramitsu.common.presentation.transaction.badge
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.ext.lazyAsync
import jp.co.soramitsu.common.view.ViewHelper
import jp.co.soramitsu.common_wallet.domain.model.LiquidityData
import jp.co.soramitsu.common_wallet.domain.model.WithDesired
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.common_wallet.presentation.compose.util.PolkaswapFormulas
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.emptySearchTokenFilter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityAddConfirmState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityAddEstimatedState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityAddPricesState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityAddState
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.Action
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@FlowPreview
@ExperimentalCoroutinesApi
class LiquidityAddViewModel @AssistedInject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val router: WalletRouter,
    private val walletInteractor: WalletInteractor,
    private val poolsInteractor: PoolsInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val resourceManager: ResourceManager,
    private val coroutineManager: CoroutineManager,
    @Assisted("id1") private val token1Id: String,
    @Assisted("id2") private val token2Id: String?,
) : BaseViewModel() {

    @AssistedFactory
    interface AssistedLiquidityAddViewModelFactory {
        fun create(
            @Assisted("id1") id1: String,
            @Assisted("id2") id2: String?,
        ): LiquidityAddViewModel
    }

    private companion object {
        const val RESULT_BADGE_MILLIS = 700L
        const val PER_FORMAT = "%s/%s"
        const val PERCENT_FORMAT = "%s%%"
        const val NETWORK_FEE_FORMAT = "%s %s"
        const val NETWORK_FEE_PRECISION = 8
        const val DEFAULT_PRECISION = 7
    }

    private var addToken1: String? = null
    private var addToken2: String? = null
    private var balance1: BigDecimal = BigDecimal.ZERO
    private var balance2: BigDecimal = BigDecimal.ZERO
    private var balanceFee: BigDecimal = BigDecimal.ZERO
    private var networkFee: BigDecimal = BigDecimal.ZERO

    private val feeTokenAsync by viewModelScope.lazyAsync { walletInteractor.getFeeToken() }
    private suspend fun feeToken() = feeTokenAsync.await()

    private val onChangedProperty = SuspendableProperty<Boolean>(1)

    private var amountFrom: BigDecimal = BigDecimal.ZERO
    private var amountTo: BigDecimal = BigDecimal.ZERO
    private var desired: WithDesired = WithDesired.INPUT
    private var focused: WithDesired = WithDesired.INPUT
    private var liquidityData: LiquidityData = LiquidityData()
    private var liquidityDataSubscriptionJob: Job? = null
    private var pairEnabledJob: Job? = null
    private var pairPresentedJob: Job? = null
    private var liquidityDetails: LiquidityDetails? = null
    private data class PoolAsset(val token: Token, val balance: AssetBalance)
    private data class Picker(val first: Boolean, val dexByToken: Map<String, Int>)

    private var assetsById: Map<String, PoolAsset> = emptyMap()
    private var picker: Picker? = null
    private var pickerJob: Job? = null
    private var catalogJob: Job? = null
    private var estimateVersion = 0
    private var hasXorReminderWarningBeenChecked = false

    private val amount1Flow = MutableStateFlow(BigDecimal.ZERO)

    /**
     * What the network says of the chosen pair, null until it was read. A failed read leaves them
     * null: nothing is estimated or signed as if the pair had a pool, or had none.
     */
    private var pairEnabled: Boolean? = null
    private var pairPresented: Boolean? = null

    /**
     * The reserves of the chosen pair are known (from the local cache or from the network; zero
     * reserves read from the network mean a new pool). Until then the second amount cannot be
     * derived from the first, so nothing is estimated, reviewed or signed: amounts typed at any
     * other ratio than the pool's fail on chain, and the fee is charged for it. The read can
     * also simply take long, for example while the connection is being restored.
     */
    private var reservesReady = false

    private val poolKnown: Boolean
        get() = reservesReady && pairEnabled != null && pairPresented != null

    /**
     * A share of the XOR balance taken before the network fee was known, with its side. The fee is
     * left out of it as soon as the first estimate brings it.
     */
    private var shareBeforeFee: Pair<WithDesired, Int>? = null

    /**
     * True from a tapped Confirm until it is known that nothing reached the network, so the
     * same deposit cannot be reviewed and confirmed again in the middle of the wait for its
     * result. Once a deposit has reached the network it stays true: this screen is then
     * replaced by the transaction's page and sends nothing more.
     */
    private var confirmLocked = false

    /** The last read of the reserves failed; the person is told, with Try again. */
    private var reservesUnavailable = false

    /**
     * The two amounts the last successful estimate was made for, or null when there is none or
     * the last one failed. An estimate checks the amounts against the pool's reserves and reads
     * the network fee, so it fails while the network cannot be reached. Nothing is reviewed or
     * signed unless the amounts on screen are these: amounts typed at any other ratio than the
     * pool's fail on chain, and the fee is charged for it.
     */
    private var estimatedAmounts: Pair<BigDecimal, BigDecimal>? = null

    private val _searchTokenFilter = MutableStateFlow(emptySearchTokenFilter.copy(restrictToTokenIds = true))
    val searchTokenFilter = _searchTokenFilter.asStateFlow()

    private val _stateSlippage = MutableStateFlow(0.5)
    private var finiteSlippage = true
    val stateSlippage = _stateSlippage.asStateFlow()

    private val _addState = MutableStateFlow(
        LiquidityAddState(
            btnState = ButtonState(
                text = resourceManager.getString(R.string.choose_tokens),
                enabled = false,
                loading = false,
            ),
            assetState1 = null,
            assetState2 = null,
            hintVisible = false,
            estimated = LiquidityAddEstimatedState(
                token1 = "",
                token1Value = "",
                token2 = "",
                token2Value = "",
                shareOfPool = "",
            ),
            prices = LiquidityAddPricesState(
                pair1 = "",
                pair1Value = "",
                pair2 = "",
                pair2Value = "",
                apy = null,
                fee = "",
            ),
            confirm = LiquidityAddConfirmState(
                text = "",
                confirmResult = null,
                btnState = ButtonState(
                    text = resourceManager.getString(R.string.common_confirm),
                    enabled = true,
                    loading = false,
                ),
            ),
            shouldTransactionReminderInsufficientWarningBeShown = false,
        )
    )
    val addState = _addState.asStateFlow()
    private val emptyForm = _addState.value

    override fun startScreen(): String = LiquidityAddRoutes.start

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.SmallCentered(),
            basic = BasicToolbarState(
                title = R.string.common_supply_liquidity_title,
                navIcon = R.drawable.ic_settings_info,
                menu = listOf(Action.Close()),
            ),
        )
        onChangedProperty.observe()
            .debounce(ViewHelper.debounce)
            .catch {
                onError(it)
            }
            .onEach {
                // Every collector on this screen handles a failure of its own work: an exception
                // that leaves viewModelScope uncaught would end the app.
                guarded {
                    recalculateData()
                    updateButtonState()
                }
            }
            .launchIn(viewModelScope)

        observeCatalog()
        viewModelScope.launch {
            amount1Flow
                .drop(1)
                .debounce(ViewHelper.debounce)
                .collectLatest {
                    // Losing a selection clears the amount. A refreshed catalog may arrive
                    // during the debounce, while the replacement form is still empty.
                    if (it.signum() <= 0) {
                        hasXorReminderWarningBeenChecked = false
                        _addState.value = _addState.value.copy(shouldTransactionReminderInsufficientWarningBeShown = false)
                        return@collectLatest
                    }
                    if (addToken1 == SubstrateOptionsProvider.feeAssetId || !hasXorReminderWarningBeenChecked) {
                        guarded {
                            updateTransactionReminderWarningVisibility()
                        }
                    }
                }
        }
    }

    /** Invalidate synchronously. Only the network request waits for the amount to settle. */
    private fun requestEstimate() {
        estimateVersion++
        estimatedAmounts = null
        if (!validDeposits()) clearEstimate()
        setButtonLoading(false)
        updateButtonState()
        onChangedProperty.set(false)
    }

    private fun observeCatalog() {
        catalogJob?.cancel()
        catalogJob = viewModelScope.launch {
            try {
                assetsInteractor.subscribeAssetsActiveOfCurAccount()
                    // Asset.balance is mutable. Compare what the pool uses at each emission,
                    // including fee restrictions, independently of wallet preferences.
                    .map { assets -> assets.map { PoolAsset(it.token, it.balance) } }
                    .distinctUntilChanged()
                    .collect(::updateCatalog)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                WalletDiagnostics.recordException(failure)
                updateCatalog(emptyList())
            }
        }
    }

    fun retryAssets() {
        if (_addState.value.refreshingAssets) return
        _addState.value = _addState.value.copy(refreshingAssets = true)
        observeCatalog()
        viewModelScope.launch {
            try {
                assetsInteractor.updateBalanceVisibleAssets()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                WalletDiagnostics.recordException(failure)
            } finally {
                _addState.value = _addState.value.copy(refreshingAssets = false)
            }
        }
    }

    private fun updateCatalog(available: List<PoolAsset>) {
        val byId = available.associateBy { it.token.id }
        // A duplicate ID leaves both the displayed balance and the spendable amount ambiguous.
        assetsById = if (byId.size == available.size) byId else emptyMap()
        val previous = _addState.value
        val first = previous.assetState1?.token?.id ?: token1Id
        val second = previous.assetState2?.token?.id ?: token2Id
        // If an argument becomes available late, keep any explicit selection on the other side.
        val firstAsset = assetsById[first]?.takeUnless { it.token.id == previous.assetState2?.token?.id }
        val secondAsset = assetsById[second]?.takeUnless { it.token.id == firstAsset?.token?.id }
        val lostSelection = (previous.assetState1 != null && firstAsset == null) ||
            (previous.assetState2 != null && secondAsset == null)

        if (assetsById.isEmpty() || lostSelection) {
            estimateVersion++
            cleanUpSubscriptions()
            amountFrom = BigDecimal.ZERO
            amountTo = BigDecimal.ZERO
            amount1Flow.value = BigDecimal.ZERO
            balance1 = BigDecimal.ZERO
            balance2 = BigDecimal.ZERO
            balanceFee = BigDecimal.ZERO
            networkFee = BigDecimal.ZERO
            hasXorReminderWarningBeenChecked = false
            if (assetsById.isEmpty()) closePicker()
            _addState.value = emptyForm.copy(
                assetCatalogUnavailable = assetsById.isEmpty(),
                refreshingAssets = previous.refreshingAssets,
                confirm = previous.confirm.copy(btnState = previous.confirm.btnState.copy(enabled = false)),
            )
        }

        setTokens(firstAsset, secondAsset)
        updatePicker()
    }

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.copy(
            basic = toolbarState.value!!.basic.copy(
                searchValue = value
            )
        )

        _searchTokenFilter.value = _searchTokenFilter.value.copy(filter = value)
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        if (curDest != LiquidityAddRoutes.selectToken && pickerJob != null) closePicker()
        _toolbarState.value?.let { state ->
            _toolbarState.value = state.copy(
                basic = state.basic.copy(
                    title = when (curDest) {
                        LiquidityAddRoutes.start -> R.string.common_supply_liquidity_title
                        LiquidityAddRoutes.slippage -> R.string.slippage
                        LiquidityAddRoutes.confirm -> R.string.add_liquidity_confirmation_title
                        LiquidityAddRoutes.selectToken -> R.string.common_choose_asset
                        else -> R.string.remove_liquidity_title
                    },
                    navIcon = when (curDest) {
                        LiquidityAddRoutes.start -> R.drawable.ic_settings_info
                        else -> R.drawable.ic_arrow_left
                    },
                    menu = if (curDest == LiquidityAddRoutes.selectToken) emptyList() else listOf(Action.Close()),
                    searchEnabled = curDest == LiquidityAddRoutes.selectToken,
                    searchValue = if (curDest == LiquidityAddRoutes.selectToken) _searchTokenFilter.value.filter else "",
                ),
            )
        }
    }

    override fun onNavIcon() {
        if (currentDestination == LiquidityAddRoutes.start) {
            _addState.value = _addState.value.copy(
                hintVisible = _addState.value.hintVisible.not()
            )
        } else {
            super.onNavIcon()
        }
    }

    override fun onMenuItem(action: Action) {
        this.onBackPressed()
    }

    fun dismissHint() {
        _addState.value = _addState.value.copy(
            hintVisible = _addState.value.hintVisible.not()
        )
    }

    private fun setButtonLoading(loading: Boolean) {
        _addState.value = _addState.value.copy(
            btnState = _addState.value.btnState.copy(
                loading = loading,
            ),
        )
    }

    private fun validDeposit(amount: BigDecimal, precision: Int): Boolean =
        finiteSlippage && PolkaswapFormulas.poolExactUnits(amount, precision) != null &&
            PolkaswapFormulas.poolMinimum(amount, _stateSlippage.value, precision) != null

    private fun validDeposits(): Boolean {
        val first = _addState.value.assetState1 ?: return false
        val second = _addState.value.assetState2 ?: return false
        return validDeposit(amountFrom, first.token.precision) && validDeposit(amountTo, second.token.precision)
    }

    private fun balancesAllowSupply(): Boolean {
        val xor = SubstrateOptionsProvider.feeAssetId
        val first = if (addToken1 == xor) amountFrom + networkFee else amountFrom
        val second = if (addToken2 == xor) amountTo + networkFee else amountTo
        return first <= balance1 && second <= balance2 && networkFee <= balanceFee
    }

    private fun updateButtonState() {
        val balanceCheckResult = balancesAllowSupply()
        val (text, enabled) = when {
            (_addState.value.assetState1 == null || _addState.value.assetState2 == null) -> {
                resourceManager.getString(R.string.choose_tokens) to false
            }

            reservesUnavailable -> {
                resourceManager.getString(R.string.tx_outcome_pool_unavailable_title) to false
            }

            !validDeposits() -> {
                resourceManager.getString(R.string.common_enter_amount) to false
            }

            // Still being read: Supply is shown and stays off until the pool is known.
            !poolKnown -> {
                resourceManager.getString(R.string.common_supply) to false
            }

            // The amounts could not be checked; the notice above the button offers Try again.
            _addState.value.estimateUnavailable != null -> {
                resourceManager.getString(R.string.network_fee_unavailable_short) to false
            }

            // An estimate for the amounts on screen is still on its way.
            !estimateReady() -> {
                resourceManager.getString(R.string.common_supply) to false
            }

            balanceCheckResult -> {
                resourceManager.getString(R.string.common_supply) to true
            }

            !balanceCheckResult -> {
                resourceManager.getString(R.string.common_insufficient_balance) to false
            }

            else -> {
                resourceManager.getString(R.string.choose_tokens) to false
            }
        }

        val state = _addState.value
        // Every trade in the pool asks for a new estimate. Confirm waits for it, rather than
        // answering a tap in that second with "Not sent".
        val estimating = !estimateReady() && state.estimateUnavailable == null &&
            poolKnown && validDeposits()
        _addState.value = state.copy(
            btnState = state.btnState.copy(
                text = text,
                enabled = enabled,
            ),
            // A balance update may arrive while the review is open. Keep its own loading
            // state during submission and its existing retry path after an estimate error.
            confirm = when {
                confirmLocked -> state.confirm
                estimating -> state.confirm.copy(btnState = state.confirm.btnState.copy(loading = true))
                !estimateReady() -> state.confirm.copy(btnState = state.confirm.btnState.copy(loading = false))
                else -> state.confirm.copy(
                    btnState = state.confirm.btnState.copy(
                        text = if (enabled) resourceManager.getString(R.string.common_confirm) else text,
                        enabled = enabled,
                        loading = false,
                    ),
                )
            },
        )
    }

    private suspend fun recalculateData() {
        val tokenFrom = _addState.value.assetState1?.token
        val tokenTo = _addState.value.assetState2?.token
        val basedAmount = if (desired == WithDesired.INPUT) amountFrom else amountTo
        val targetAmount = if (desired == WithDesired.INPUT) amountTo else amountFrom

        if (basedAmount.isZero() && targetAmount.isZero()) {
            // Nothing to estimate, so there is nothing to try again either.
            clearEstimate()
            return
        }
        if (tokenFrom == null || tokenTo == null || basedAmount < BigDecimal.ZERO || targetAmount < BigDecimal.ZERO) {
            return
        }
        // Nothing is estimated against reserves that were never read.
        val enabled = pairEnabled
        val presented = pairPresented
        if (!reservesReady || enabled == null || presented == null) return

        // On existing pairs only the edited side is known until the pool ratio is applied.
        val fixed = if (desired == WithDesired.INPUT) tokenFrom else tokenTo
        if (!validDeposit(basedAmount, fixed.precision) || (!presented && !validDeposits())) {
            clearEstimate()
            return
        }

        val version = estimateVersion
        setButtonLoading(true)
        try {
            val details = poolsInteractor.calcLiquidityDetails(
                tokenFrom,
                tokenTo,
                liquidityData.firstReserves,
                liquidityData.secondReserves,
                liquidityData.secondPooled,
                basedAmount,
                targetAmount,
                desired,
                _stateSlippage.value,
                enabled,
                presented
            )

            if (version != estimateVersion) return
            details.targetAmount.let {
                if (desired == WithDesired.INPUT) {
                    _addState.value = _addState.value.copy(
                        assetState2 = _addState.value.assetState2?.copy(
                            amount = it,
                            amountFiat = _addState.value.assetState2?.token?.printFiat(
                                it,
                                numbersFormatter
                            ).orEmpty(),
                            enabled = true,
                        ),
                    )
                    amountTo = it
                } else {
                    _addState.value = _addState.value.copy(
                        assetState1 = _addState.value.assetState1?.copy(
                            amount = it,
                            amountFiat = _addState.value.assetState1?.token?.printFiat(
                                it,
                                numbersFormatter
                            ).orEmpty(),
                            enabled = true,
                        ),
                    )
                    amountFrom = it
                }
            }

            // A valid input can still produce a counterpart whose minimum rounds to zero.
            if (!validDeposits()) {
                clearEstimate()
                return
            }
            updateLiquidityDetails(details, version)
            if (version != estimateVersion) return
            networkFee = details.networkFee
            liquidityDetails = details
            estimatedAmounts = amountFrom to amountTo
            clearEstimateNotice()
            settleShare()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            if (version == estimateVersion) onEstimateUnavailable(t)
        } finally {
            if (version == estimateVersion) setButtonLoading(false)
        }
    }

    /** Leaves the fee, now that it is known, out of a share of XOR that was taken before it was. */
    private fun settleShare() {
        val (side, percent) = shareBeforeFee ?: return
        shareBeforeFee = null
        val amount = shareAmount(side, percent) ?: return
        // A balance the fee does not fit in is said by the button; it is no amount of zero.
        if (amount.signum() > 0 && networkFee.signum() > 0) enterAmount(side, amount)
    }

    /** True when the amounts on screen are the ones the last successful estimate was made for. */
    private fun estimateReady(): Boolean = estimatedAmounts?.let { (from, to) ->
        from.compareTo(amountFrom) == 0 && to.compareTo(amountTo) == 0
    } == true

    /**
     * The estimate failed, typically because the network fee could not be read while the SORA
     * endpoint cannot be reached. Before, the failure was passed over in silence for anything
     * but a business error: the second amount stayed empty with no explanation, and once both
     * amounts were typed by hand Supply and Confirm were on, at a ratio never checked against
     * the pool and with a blank fee. Now the earlier estimate is dropped, Supply stays off and
     * the screen shows the same notice with Try again as Send and Swap.
     */
    private fun onEstimateUnavailable(error: Throwable) {
        if (error is SoraException && error.kind == SoraException.Kind.BUSINESS) {
            // A business error names its own reason.
            onError(error)
        } else {
            WalletDiagnostics.recordException(error)
        }
        clearEstimate(NetworkFeeUnavailable.from(error))
    }

    private fun clearEstimate(unavailable: NetworkFeeUnavailable? = null) {
        liquidityDetails = null
        estimatedAmounts = null
        // MAX still reserves the last known fee. The edited amounts have no quoted fee.
        val state = _addState.value
        _addState.value = state.copy(
            estimateUnavailable = unavailable,
            estimated = emptyForm.estimated,
            prices = state.prices.copy(pair1Value = "", pair2Value = "", fee = ""),
        )
    }

    private fun clearEstimateNotice() {
        if (_addState.value.estimateUnavailable != null) {
            _addState.value = _addState.value.copy(estimateUnavailable = null)
        }
    }

    /** Try again on the estimate notice: checks the amounts on screen once more. */
    fun onRetryEstimate() {
        viewModelScope.launch {
            guarded {
                recalculateData()
                updateButtonState()
            }
        }
    }

    private suspend fun updateLiquidityDetails(details: LiquidityDetails, version: Int) {
        val tokenFrom = _addState.value.assetState1?.token
        val tokenTo = _addState.value.assetState2?.token

        if (tokenFrom == null || tokenTo == null) {
            return
        }

        val feeSymbol = feeToken().symbol
        if (version != estimateVersion) return
        _addState.value = _addState.value.copy(
            estimated = _addState.value.estimated.copy(
                token1 = tokenFrom.symbol,
                token2 = tokenTo.symbol,
                token1Value = numbersFormatter.formatBigDecimal(
                    liquidityData.firstPooled + amountFrom,
                    DEFAULT_PRECISION
                ),
                token2Value = numbersFormatter.formatBigDecimal(
                    liquidityData.secondPooled + amountTo,
                    DEFAULT_PRECISION
                ),
                shareOfPool = PERCENT_FORMAT.format(
                    numbersFormatter.formatBigDecimal(
                        details.shareOfPool,
                        DEFAULT_PRECISION
                    )
                ),
            ),
            prices = _addState.value.prices.copy(
                pair1 = PER_FORMAT.format(tokenFrom.symbol, tokenTo.symbol),
                pair1Value = numbersFormatter.formatBigDecimal(
                    details.perFirst,
                    DEFAULT_PRECISION
                ),
                pair2 = PER_FORMAT.format(tokenTo.symbol, tokenFrom.symbol),
                pair2Value = numbersFormatter.formatBigDecimal(
                    details.perSecond,
                    DEFAULT_PRECISION
                ),
                fee = NETWORK_FEE_FORMAT.format(
                    numbersFormatter.formatBigDecimal(
                        details.networkFee,
                        NETWORK_FEE_PRECISION
                    ),
                    feeSymbol,
                ),
                apy = liquidityData.sbApy?.let { d ->
                    PERCENT_FORMAT.format(
                        numbersFormatter.format(
                            d,
                            DEFAULT_PRECISION
                        )
                    )
                }
            )
        )
    }

    private suspend fun updateTransactionReminderWarningVisibility() =
        with(_addState.value) {
            if (assetState1?.amount == null) return@with

            val result = assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = networkFee,
                xorChange = if (assetState1.token.id == SubstrateOptionsProvider.feeAssetId) assetState1.amount else null,
            )

            if (assetState1 != _addState.value.assetState1 || assetState2?.token?.id != addToken2) return@with
            hasXorReminderWarningBeenChecked = true
            _addState.value = _addState.value.copy(
                shouldTransactionReminderInsufficientWarningBeShown = result,
            )
        }

    fun onToken1Click() = openPicker(first = true)

    fun onToken2Click() = openPicker(first = false)

    private fun closePicker() {
        pickerJob?.cancel()
        pickerJob = null
        picker = null
        _searchTokenFilter.value = _searchTokenFilter.value.copy(tokenIds = emptyList(), restrictToTokenIds = true)
    }

    private fun openPicker(first: Boolean) {
        closePicker()
        if (assetsById.isEmpty()) return
        pickerJob = viewModelScope.launch {
            guarded {
                // Pool sync can change the DEX list between openings. Keep its original
                // first match for each base and filter the current catalog in its own order.
                val bases = poolsInteractor.getPoolDexList()
                ensureActive()
                val dexByToken = HashMap<String, Int>()
                for (base in bases) dexByToken.putIfAbsent(base.tokenId, base.dexId)
                picker = Picker(first, dexByToken)
                val state = _addState.value
                _addState.value = state.copy(
                    assetState1 = state.assetState1?.copy(amount = state.assetState1.amount?.nullZero()),
                    assetState2 = state.assetState2?.copy(amount = state.assetState2.amount?.nullZero()),
                )
                updatePicker()
            }
        }
    }

    private fun updatePicker() {
        val open = picker ?: return
        val currentDex = open.dexByToken[addToken1]
        val ids = assetsById.keys.filter { id ->
            val dex = open.dexByToken[id]
            if (open.first) {
                id != addToken2 && dex != null
            } else {
                id != addToken1 && (currentDex == null || dex == null || dex > currentDex)
            }
        }
        _searchTokenFilter.value = _searchTokenFilter.value.copy(tokenIds = ids, restrictToTokenIds = true)
    }

    fun onToken1Change(id: String) {
        if (id == addToken1 || id == addToken2) return
        val asset = assetsById[id] ?: return
        closePicker()
        hasXorReminderWarningBeenChecked = false
        setTokens(asset, assetsById[addToken2])
    }

    fun onToken2Change(id: String) {
        if (id == addToken1 || id == addToken2) return
        val asset = assetsById[id] ?: return
        closePicker()
        setTokens(assetsById[addToken1], asset)
    }

    private fun setTokens(first: PoolAsset?, second: PoolAsset?) {
        val previous = _addState.value
        val pairChanged = first?.token?.id != addToken1 || second?.token?.id != addToken2 ||
            first?.token?.precision != previous.assetState1?.token?.precision ||
            second?.token?.precision != previous.assetState2?.token?.precision
        if (pairChanged) cleanUpSubscriptions()
        addToken1 = first?.token?.id
        addToken2 = second?.token?.id
        balanceFee = assetsById[SubstrateOptionsProvider.feeAssetId]?.balance?.let {
            it.transferable.min(it.payableAsFee)
        }.orZero()
        balance1 = first?.balance?.transferable.orZero()
        balance2 = second?.balance?.transferable.orZero()
        val state = _addState.value
        _addState.value = state.copy(
            assetCatalogUnavailable = assetsById.isEmpty(),
            assetState1 = first?.inputState(state.assetState1),
            assetState2 = second?.inputState(state.assetState2),
        )
        if (first != null && second != null) {
            subscribePoolChanges(first.token.id, second.token.id)
            subscribeReserves(first.token.id, second.token.id)
            // The reserves of a newly chosen pair can take long to arrive (or not arrive while
            // offline), and the button must not keep the text of the previous state.
            if (pairChanged) requestEstimate() else updateButtonState()
        } else {
            requestEstimate()
        }
    }

    private fun cleanUpSubscriptions() {
        pairEnabledJob?.cancel()
        pairPresentedJob?.cancel()
        liquidityDataSubscriptionJob?.cancel()
        liquidityData = LiquidityData()
        reservesReady = false
        reservesUnavailable = false
        pairEnabled = null
        pairPresented = null
        shareBeforeFee = null
        // An estimate belongs to the pair it was made for.
        clearEstimate()
    }

    private fun subscribePoolChanges(tokenFromId: String, tokenToId: String) {
        if (pairEnabledJob == null ||
            pairEnabledJob?.isCancelled == true || pairEnabledJob?.isCompleted == true
        ) {
            pairEnabledJob = poolsInteractor.isPairEnabled(tokenFromId, tokenToId)
                .catch {
                    onReservesUnavailable(it)
                }
                .distinctUntilChanged()
                .onEach {
                    pairEnabled = it
                    requestEstimate()
                }
                .launchIn(viewModelScope)
        }

        if (pairPresentedJob == null ||
            pairPresentedJob?.isCancelled == true || pairPresentedJob?.isCompleted == true
        ) {
            pairPresentedJob = poolsInteractor.isPairPresentedInNetwork(tokenFromId, tokenToId)
                .catch {
                    onReservesUnavailable(it)
                }
                .distinctUntilChanged()
                .onEach {
                    pairPresented = it
                    requestEstimate()
                }
                .launchIn(viewModelScope)
        }
    }

    private fun subscribeReserves(baseTokenId: String, tokenToId: String) {
        if (liquidityDataSubscriptionJob == null ||
            liquidityDataSubscriptionJob?.isCancelled == true || liquidityDataSubscriptionJob?.isCompleted == true
        ) {
            liquidityDataSubscriptionJob =
                poolsInteractor.subscribeReservesCache(baseTokenId, tokenToId)
                    .distinctUntilChanged()
                    .debounce(500)
                    .catch {
                        onError(it)
                    }
                    .onEach { localData ->
                        guarded {
                            if (localData == null) {
                                fetchLiquidityData()
                            } else {
                                liquidityData = localData
                                reservesReady = true
                                reservesUnavailable = false
                                _addState.value = _addState.value.copy(
                                    pairNotExist = false,
                                )
                            }
                        }
                        requestEstimate()
                    }
                    .launchIn(viewModelScope)
        }
    }

    /**
     * Reads the reserves of a pair that is not cached from the network. The read fails while the
     * network cannot be reached. The screen then must not go on with reserves of zero, which
     * would treat an existing pool like a new one: Supply stays off and the person is told, with
     * Try again. The cache flow does not emit a second time for the same pair, so Try again is
     * the way the read is repeated.
     */
    private suspend fun fetchLiquidityData() {
        val tokenFrom = _addState.value.assetState1?.token
        val tokenTo = _addState.value.assetState2?.token
        if (tokenFrom == null || tokenTo == null) {
            return
        }

        val fetched = try {
            withContext(coroutineManager.io) {
                poolsInteractor.getLiquidityData(
                    tokenFrom, tokenTo, pairEnabled != false, pairPresented != false,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (t: Throwable) {
            if (tokenFrom.id == addToken1 && tokenTo.id == addToken2) onReservesUnavailable(t)
            return
        }
        // The pair may have been changed while the answer was on its way.
        if (tokenFrom.id != addToken1 || tokenTo.id != addToken2) return
        liquidityData = fetched
        reservesReady = true
        reservesUnavailable = false
        _addState.value = _addState.value.copy(
            pairNotExist = liquidityData.secondReserves.isZero() && liquidityData.firstReserves.isZero(),
        )
    }

    private fun onReservesUnavailable(error: Throwable) {
        WalletDiagnostics.recordException(error)
        reservesReady = false
        reservesUnavailable = true
        liquidityDetails = null
        updateButtonState()
        confirmDialogLiveData.setValue(
            ConfirmDialogData(
                title = resourceManager.getString(R.string.tx_outcome_pool_unavailable_title),
                message = resourceManager.getString(R.string.tx_outcome_pool_unavailable),
                confirmText = resourceManager.getString(R.string.common_try_again),
                dismissText = resourceManager.getString(R.string.common_close),
                onDismiss = { _navigationPop.trigger() },
                onConfirm = ::retryReserves,
            )
        )
    }

    /** Try again on the pool notice: reads what failed of the chosen pair once more. */
    private fun retryReserves() {
        viewModelScope.launch {
            guarded {
                setButtonLoading(true)
                try {
                    val from = addToken1
                    val to = addToken2
                    // Starts only the reads that ended.
                    if (from != null && to != null) subscribePoolChanges(from, to)
                    fetchLiquidityData()
                } finally {
                    setButtonLoading(false)
                }
            }
            requestEstimate()
        }
    }

    fun onSlippageClick() {
        _addState.value = _addState.value.copy(
            assetState1 = _addState.value.assetState1?.copy(
                amount = _addState.value.assetState1?.amount?.nullZero(),
            ),
            assetState2 = _addState.value.assetState2?.copy(
                amount = _addState.value.assetState2?.amount?.nullZero(),
            ),
        )
    }

    fun slippageChanged(slippageTolerance: Double) {
        // The editor converts its display value to BigDecimal when reopened.
        finiteSlippage = slippageTolerance.isFinite()
        if (finiteSlippage) _stateSlippage.value = slippageTolerance
        requestEstimate()
    }

    fun onAmount1Change(value: BigDecimal) {
        _addState.value = _addState.value.copy(
            assetState1 = _addState.value.assetState1?.copy(
                amount = value,
                amountFiat = _addState.value.assetState1?.token?.printFiat(
                    value,
                    numbersFormatter
                ).orEmpty(),
            ),
        )
        amountFrom = value
        shareBeforeFee = null
        desired = WithDesired.INPUT
        focused = desired
        amount1Flow.value = value
        requestEstimate()
    }

    fun onAmount2Change(value: BigDecimal) {
        _addState.value = _addState.value.copy(
            assetState2 = _addState.value.assetState2?.copy(
                amount = value,
                amountFiat = _addState.value.assetState2?.token?.printFiat(
                    value,
                    numbersFormatter
                ).orEmpty(),
            )
        )
        amountTo = value
        shareBeforeFee = null
        desired = WithDesired.OUTPUT
        focused = desired
        requestEstimate()
    }

    fun onAmount1Focused() {
        focused = WithDesired.INPUT
    }

    fun onAmount2Focused() {
        focused = WithDesired.OUTPUT
    }

    fun optionSelected(percent: Int) {
        if (percent !in 0..100) return
        val side = focused
        val amount = shareAmount(side, percent) ?: return
        enterAmount(side, amount)
        val token = if (side == WithDesired.INPUT) addToken1 else addToken2
        if (token == SubstrateOptionsProvider.feeAssetId && networkFee.isZero()) shareBeforeFee = side to percent
    }

    /** [percent] of what can be supplied: the fee is paid from the same balance when that is XOR. */
    private fun shareAmount(side: WithDesired, percent: Int): BigDecimal? {
        val state = _addState.value
        val first = side == WithDesired.INPUT
        val token = (if (first) state.assetState1 else state.assetState2)?.token ?: return null
        val balance = if (first) balance1 else balance2
        val available = if (token.id == SubstrateOptionsProvider.feeAssetId) {
            (balance - networkFee).max(BigDecimal.ZERO)
        } else balance
        return PolkaswapFormulas.calculateAmountByPercentage(available, percent.toDouble(), token.precision)
    }

    private fun enterAmount(side: WithDesired, amount: BigDecimal) =
        if (side == WithDesired.INPUT) onAmount1Change(amount) else onAmount2Change(amount)

    fun onConfirmClick() = confirmAddLiquidity(confirmedDuplicate = false)

    /**
     * Sends the reviewed deposit and shows exactly what is known afterwards. A transaction that
     * reached the network (confirmed, failed on chain, or still waiting) opens its transaction
     * page, which carries the status and follows it. One that did not reach the network is
     * explained in a dialog and this screen stays with Confirm available again.
     *
     * The result arrives after a wait of up to two minutes, so the app can be in the background
     * or behind the PIN lock by then. The dialogs are delivered when the screen is shown again;
     * the transaction page opens when it is in front (see [openTransactionPage]). Until then
     * the result mark stays on the confirm screen and Confirm stays off.
     */
    private fun confirmAddLiquidity(confirmedDuplicate: Boolean) {
        // A Confirm is on its way, or a deposit of this screen reached the network and its page
        // has not opened yet.
        if (confirmLocked || resultHeld) return
        // Nothing is sent while the button is shown off or busy (a second tap of the same Confirm).
        val confirmButton = _addState.value.confirm.btnState
        if (!confirmButton.enabled || confirmButton.loading) return
        val state1 = _addState.value.assetState1 ?: return
        val state2 = _addState.value.assetState2 ?: return
        // Never sign amounts that were not checked against the pool's reserves.
        val enabled = pairEnabled
        val presented = pairPresented
        if (!reservesReady || enabled == null || presented == null || !estimateReady()) {
            showAmountsNotChecked()
            return
        }
        if (!balancesAllowSupply() || !validDeposits() || !_addState.value.btnState.enabled) return
        val reviewedVersion = estimateVersion
        val from = amountFrom
        val to = amountTo
        val slippage = _stateSlippage.value
        confirmLocked = true
        viewModelScope.launch {
            setConfirmButton(enabled = false, loading = true)
            var outcome: TransactionOutcome? = null
            var notSent: Throwable? = null
            try {
                outcome = poolsInteractor.observeAddLiquidity(
                    state1.token,
                    state2.token,
                    from,
                    to,
                    enabled,
                    presented,
                    slippage,
                    confirmedDuplicate,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: DuplicateWaitingTransactionException) {
                confirmLocked = false
                setConfirmButton(enabled = true, loading = false)
                if (reviewedVersion == estimateVersion) {
                    askBeforeSendingAgain(resourceManager) {
                        if (reviewedVersion == estimateVersion) confirmAddLiquidity(confirmedDuplicate = true)
                    }
                }
                return@launch
            } catch (t: Throwable) {
                notSent = t
            }
            _addState.value = _addState.value.copy(
                confirm = _addState.value.confirm.copy(
                    btnState = _addState.value.confirm.btnState.copy(
                        enabled = false,
                        loading = false,
                    ),
                    confirmResult = outcome?.badge() ?: TransactionResultBadge.NOT_SENT,
                )
            )
            delay(RESULT_BADGE_MILLIS)
            when (outcome) {
                is TransactionOutcome.Confirmed,
                is TransactionOutcome.Waiting,
                is TransactionOutcome.FailedOnChain ->
                    // The result mark stays until the page has taken this screen's place.
                    openTransactionPage(outcome.txHash)
                is TransactionOutcome.RefusedByNode -> {
                    confirmLocked = false
                    clearResultMark()
                    setConfirmButton(enabled = true, loading = false)
                    showTransactionRefused(resourceManager, outcome)
                }
                null -> {
                    confirmLocked = false
                    clearResultMark()
                    setConfirmButton(enabled = true, loading = false)
                    showTransactionNotSent(resourceManager, checkNotNull(notSent))
                }
            }
        }
    }

    /**
     * Confirm was tapped while the amounts on screen have no successful estimate: the reserves
     * or the fee could not be read after the review, or an estimate for an edited amount has
     * not arrived yet. Nothing is signed. The person is told so, and the amounts are checked
     * once more, so that "try again" can succeed as soon as the network answers.
     */
    private fun showAmountsNotChecked() {
        alertDialogLiveData.setValue(
            resourceManager.getString(R.string.tx_outcome_not_sent_title) to
                resourceManager.getString(R.string.tx_outcome_not_sent_estimate)
        )
        if (reservesReady) onRetryEstimate()
    }

    /**
     * Opens the deposit's transaction page in place of this screen, only while this screen is in
     * front. A result that arrives while the app is in the background, or while the PIN lock is
     * on top, is held and the page opens on the next resume; nothing is navigated before that.
     */
    private fun openTransactionPage(txHash: String) = showWhenInFront {
        assetsRouter.showTxResult(txHash, TransactionScreen.ADD_LIQUIDITY)
    }

    private fun clearResultMark() {
        _addState.value = _addState.value.copy(
            confirm = _addState.value.confirm.copy(confirmResult = null)
        )
    }

    private fun setConfirmButton(enabled: Boolean, loading: Boolean) {
        _addState.value = _addState.value.copy(
            confirm = _addState.value.confirm.copy(
                btnState = _addState.value.confirm.btnState.copy(
                    enabled = enabled,
                    loading = loading,
                )
            )
        )
        if (enabled) updateButtonState()
    }

    fun onReviewClick(): Boolean {
        // Nothing new is reviewed while a Confirm is on its way or its result waits to be shown.
        if (confirmLocked || resultHeld || !_addState.value.btnState.enabled || !validDeposits()) return false
        val tokenFrom = _addState.value.assetState1?.token
        val tokenTo = _addState.value.assetState2?.token
        if (tokenFrom == null || tokenTo == null) return false
        _addState.value = _addState.value.copy(
            confirm = _addState.value.confirm.copy(
                text = resourceManager.getString(R.string.remove_pool_confirmation_description)
                    .format(_stateSlippage.value),
                btnState = _addState.value.btnState.copy(
                    text = resourceManager.getString(R.string.common_confirm),
                    enabled = true,
                    loading = false,
                ),
            )
        )
        return true
    }

    private fun PoolAsset.inputState(previous: AssetAmountInputState?): AssetAmountInputState {
        val text = AmountFormat.withFiat(
            numbersFormatter.formatBigDecimal(balance.transferable, DEFAULT_PRECISION),
            token.formatFiatOrEmpty(token.calcFiat(balance.transferable), numbersFormatter),
        )
        return previous?.copy(
            token = token,
            balance = text,
            amountFiat = previous.amount?.let { token.printFiat(it, numbersFormatter) }.orEmpty(),
        ) ?: AssetAmountInputState(token = token, balance = text, amountFiat = "", enabled = true)
    }
}
