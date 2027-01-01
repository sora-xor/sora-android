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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.liquidityremove

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import java.math.RoundingMode
import jp.co.soramitsu.androidfoundation.format.nullZero
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.ConfirmDialogData
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.TransactionOutcome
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
import jp.co.soramitsu.common_wallet.domain.model.CommonUserPoolData
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.common_wallet.presentation.compose.util.PolkaswapFormulas
import jp.co.soramitsu.demeter.domain.DemeterFarmingInteractor
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityRemoveConfirmState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityRemoveEstimatedState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityRemovePricesState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.LiquidityRemoveState
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.Action
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class LiquidityRemoveViewModel @AssistedInject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val router: WalletRouter,
    private val walletInteractor: WalletInteractor,
    private val poolsInteractor: PoolsInteractor,
    private val demeterFarmingInteractor: DemeterFarmingInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val resourceManager: ResourceManager,
    @Assisted("id1") private val token1IdStart: String,
    @Assisted("id2") private val token2IdStart: String,
) : BaseViewModel() {

    @AssistedFactory
    interface AssistedLiquidityRemoveViewModelFactory {
        fun create(
            @Assisted("id1") id1: String,
            @Assisted("id2") id2: String
        ): LiquidityRemoveViewModel
    }

    private var token1Id = token1IdStart
    private var token2Id = token2IdStart

    private companion object {
        const val RESULT_BADGE_MILLIS = 700L
        const val ASSET_PRECISION = 8
    }

    private var amount1 = BigDecimal.ZERO
    private var amount2 = BigDecimal.ZERO
    private var networkFee: BigDecimal? = null
    private var balanceFee = BigDecimal.ZERO
    private val assetList = mutableListOf<Asset>()
    private var poolInFarming = false

    private val feeTokenAsync by viewModelScope.lazyAsync { walletInteractor.getFeeToken() }
    private suspend fun feeToken() = feeTokenAsync.await()

    private var poolDataUsable: CommonUserPoolData? = null
    private var poolDataReal: CommonUserPoolData? = null
    // A share close to 100% must not round up and consume the entire provider balance.
    private data class WithdrawalShare(val part: BigDecimal, val whole: BigDecimal) {
        fun of(value: BigDecimal, precision: Int): BigDecimal = when {
            part.signum() <= 0 || whole.signum() <= 0 -> BigDecimal.ZERO
            part >= whole -> value
            else -> value.multiply(part).divide(whole, precision, RoundingMode.DOWN)
        }
    }

    private var share = WithdrawalShare(BigDecimal.ZERO, BigDecimal.ONE)
    private var amountEdit: Job? = null
    private var editPending = false
    private var withdrawalRevision = 0L
    private var finiteSlippage = true

    /**
     * True from a tapped Confirm until it is known that nothing reached the network. The pool
     * and the balances are read again with every block, and each of those updates rebuilds the
     * buttons; without this the confirm button came back, tappable, in the middle of the wait
     * for the result. Once a withdrawal has reached the network it stays true: this screen is
     * then replaced by the transaction's page and sends nothing more.
     */
    private var confirmLocked = false

    var removeState by mutableStateOf(
        LiquidityRemoveState(
            btnState = ButtonState(
                text = resourceManager.getString(R.string.common_enter_amount),
                enabled = false,
                loading = false,
            ),
            slippage = 0.5,
            assetState1 = null,
            assetState2 = null,
            hintVisible = false,
            estimated = LiquidityRemoveEstimatedState(
                token1 = "",
                token1Value = "",
                token2 = "",
                token2Value = "",
                shareOfPool = "",
            ),
            prices = LiquidityRemovePricesState(
                pair1 = "",
                pair1Value = "",
                pair2 = "",
                pair2Value = "",
                apy = null,
                fee = "",
            ),
            confirm = LiquidityRemoveConfirmState(
                text = "",
                confirmResult = null,
                btnState = ButtonState(
                    text = resourceManager.getString(R.string.common_confirm),
                    enabled = false,
                    loading = false,
                ),
            ),
            shouldTransactionReminderInsufficientWarningBeShown = false,
            poolInFarming = poolInFarming,
        )
    )

    override fun startScreen(): String = LiquidityRemoveRoutes.start

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.SmallCentered(),
            basic = BasicToolbarState(
                title = R.string.remove_liquidity_title,
                navIcon = R.drawable.ic_settings_info,
                menu = listOf(Action.Close()),
            ),
        )
        viewModelScope.launch {
            // A failure while collecting must never leave viewModelScope uncaught.
            tryCatch {
                assetsInteractor.subscribeAssetsActiveOfCurAccount()
                    .catch {
                        onError(it)
                        emit(emptyList())
                    }
                    .distinctUntilChanged()
                    .collectLatest { assets ->
                        assetList.clear()
                        assetList.addAll(assets)
                        onAssetsActiveCollect()
                    }
            }
        }
        observePool()
    }

    private var poolJob: Job? = null

    private fun observePool() {
        poolJob?.cancel()
        poolJob = viewModelScope.launch {
            // A failure while collecting must never leave viewModelScope uncaught.
            tryCatch {
                poolsInteractor.subscribePoolCacheOfCurAccount(token1Id, token2Id)
                    .map { pool -> pool?.user?.let { CommonUserPoolData(pool.basic, it) } }
                    .distinctUntilChanged()
                    .map { poolDataLocal ->
                        poolDataReal = poolDataLocal
                        poolInFarming = false
                        if (poolDataLocal != null) {
                            val farmed = demeterFarmingInteractor.getFarmedPools()?.filter { pool ->
                                pool.tokenBase.id == token1Id && pool.tokenTarget.id == token2Id
                            }?.maxOfOrNull { it.amount }
                            availablePool(poolDataLocal, farmed)
                        } else {
                            null
                        }
                    }
                    .catch {
                        onPoolUnavailable(it)
                        emit(null)
                    }
                    .collectLatest(::onPoolCollect)
            }
        }
    }

    /**
     * The pool, or how much of it is staked, could not be read. Nothing is removed without both:
     * staked tokens cannot leave the pool and the attempt would cost its fee. The flow above ends
     * with the failure, so Try again starts it once more.
     */
    private fun onPoolUnavailable(error: Throwable) {
        WalletDiagnostics.recordException(error)
        confirmDialogLiveData.setValue(
            ConfirmDialogData(
                title = resourceManager.getString(R.string.tx_outcome_pool_unavailable_title),
                message = resourceManager.getString(R.string.tx_outcome_pool_unavailable),
                confirmText = resourceManager.getString(R.string.common_try_again),
                dismissText = resourceManager.getString(R.string.common_close),
                onDismiss = { _navigationPop.trigger() },
                onConfirm = ::observePool,
            )
        )
    }

    private fun availablePool(pool: CommonUserPoolData, farmed: BigDecimal?): CommonUserPoolData {
        if (farmed == null || farmed.signum() <= 0) return pool
        poolInFarming = true
        val position = pool.user
        val available = (position.poolProvidersBalance - farmed).max(BigDecimal.ZERO)
        val usable = WithdrawalShare(available, position.poolProvidersBalance)
        return pool.copy(
            user = position.copy(
                basePooled = usable.of(position.basePooled, pool.basic.baseToken.precision),
                targetPooled = usable.of(position.targetPooled, pool.basic.targetToken.precision),
                poolProvidersBalance = available,
            ),
        )
    }

    private fun onFeeUnavailable(error: Throwable) {
        onError(error)
        showFeesUnavailable(
            resourceManager = resourceManager,
            error = error,
            onClose = { _navigationPop.trigger() },
            onRetry = { viewModelScope.launch { tryCatch { onAssetsActiveCollect() } } },
        )
    }

    private suspend fun onAssetsActiveCollect() {
        val asset1 = assetList.find { it.token.id == token1Id }
        val asset2 = assetList.find { it.token.id == token2Id }
        val xor = assetList.find { it.token.id == SubstrateOptionsProvider.feeAssetId }
        if (asset1 == null || asset2 == null || xor == null) {
            withdrawalRevision++
            networkFee = null
            balanceFee = BigDecimal.ZERO
            removeState = removeState.copy(prices = removeState.prices.copy(fee = ""))
            checkErrors()
            return
        }
        balanceFee = xor.balance.transferable.min(xor.balance.payableAsFee)
        if (networkFee == null) {
            // Asked from the SORA network; while it cannot be reached the user is told so.
            networkFee = try {
                poolsInteractor.fetchRemoveLiquidityNetworkFee(
                    asset1.token,
                    asset2.token,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (t: Throwable) {
                onFeeUnavailable(t)
                return
            }
        }
        fun input(asset: Asset, previous: AssetAmountInputState?) = AssetAmountInputState(
            token = asset.token,
            balance = getAssetBalanceText(asset),
            amount = previous?.amount,
            amountFiat = previous?.amountFiat.orEmpty(),
            enabled = true,
        )
        removeState = removeState.copy(
            assetState1 = input(asset1, removeState.assetState1),
            assetState2 = input(asset2, removeState.assetState2),
        )
        reCalcDetails()
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        _toolbarState.value?.let { state ->
            _toolbarState.value = state.copy(
                basic = state.basic.copy(
                    title = when (curDest) {
                        LiquidityRemoveRoutes.start -> R.string.remove_liquidity_title
                        LiquidityRemoveRoutes.slippage -> R.string.slippage
                        LiquidityRemoveRoutes.confirm -> R.string.remove_pool_confirmation_title
                        else -> R.string.remove_liquidity_title
                    },
                    navIcon = when (curDest) {
                        LiquidityRemoveRoutes.start -> R.drawable.ic_settings_info
                        else -> R.drawable.ic_arrow_left
                    }
                ),
            )
        }
    }

    override fun onNavIcon() {
        if (currentDestination == LiquidityRemoveRoutes.start) {
            removeState = removeState.copy(
                hintVisible = removeState.hintVisible.not()
            )
        } else {
            super.onNavIcon()
        }
    }

    override fun onMenuItem(action: Action) {
        this.onBackPressed()
    }

    fun dismissHint() {
        removeState = removeState.copy(
            hintVisible = removeState.hintVisible.not()
        )
    }

    fun onPercentClick(prc: Int) {
        if (prc !in 0..100) return
        changeShare { WithdrawalShare(prc.toBigDecimal(), BigDecimal(100)) }
    }

    /** Both fields and the shortcuts edit the same share. Only the latest edit can apply. */
    private fun changeShare(debounce: Boolean = false, calculate: (CommonUserPoolData) -> WithdrawalShare) {
        amountEdit?.cancel()
        withdrawalRevision++
        editPending = true
        checkErrors()
        amountEdit = viewModelScope.launch {
            if (debounce) delay(ViewHelper.debounce)
            guarded {
                editPending = false
                val pool = poolDataUsable ?: return@guarded
                share = calculate(pool)
                updateAmounts(pool)
                if (removeState.assetState1?.token?.id == SubstrateOptionsProvider.feeAssetId) {
                    updateTransactionReminderWarningVisibility()
                }
            }
        }
    }

    fun onSlippageClick() {
        removeState = removeState.copy(
            assetState1 = removeState.assetState1?.copy(
                amount = removeState.assetState1?.amount?.nullZero(),
            ),
            assetState2 = removeState.assetState2?.copy(
                amount = removeState.assetState2?.amount?.nullZero(),
            ),
        )
    }

    fun slippageChanged(slippageTolerance: Double) {
        withdrawalRevision++
        // Keep the editor reopenable even if a non-finite result reaches this callback.
        finiteSlippage = slippageTolerance.isFinite()
        if (finiteSlippage) removeState = removeState.copy(slippage = slippageTolerance)
        checkErrors()
    }

    private suspend fun onPoolCollect(pool: CommonUserPoolData?) {
        withdrawalRevision++
        poolDataUsable = pool
        updateAmounts(pool)
    }

    private suspend fun updateAmounts(pool: CommonUserPoolData?) {
        amount1 = pool?.let { share.of(it.user.basePooled, it.basic.baseToken.precision) }.orZero()
        amount2 = pool?.let { share.of(it.user.targetPooled, it.basic.targetToken.precision) }.orZero()
        reCalcDetails()
    }

    private data class Withdrawal(
        val burn: BigDecimal,
        val minA: BigDecimal,
        val minB: BigDecimal,
        val amountA: BigDecimal,
        val amountB: BigDecimal,
    )

    // The displayed outputs and LP amount must all describe the same share.
    private fun reviewedWithdrawal(): Withdrawal? {
        if (editPending || !finiteSlippage) return null
        val pool = poolDataUsable ?: return null
        val first = removeState.assetState1 ?: return null
        val second = removeState.assetState2 ?: return null
        val a = pool.basic.baseToken
        val b = pool.basic.targetToken
        if (first.token.id != a.id || second.token.id != b.id ||
            first.token.precision != a.precision || second.token.precision != b.precision ||
            first.amount?.compareTo(amount1) != 0 || second.amount?.compareTo(amount2) != 0
        ) return null
        val minA = PolkaswapFormulas.poolMinimum(amount1, removeState.slippage, a.precision) ?: return null
        val minB = PolkaswapFormulas.poolMinimum(amount2, removeState.slippage, b.precision) ?: return null
        val burn = share.of(pool.user.poolProvidersBalance, a.precision)
        if (PolkaswapFormulas.poolExactUnits(burn, a.precision) == null) return null
        return Withdrawal(burn, minA, minB, amount1, amount2)
    }

    fun onAmount1Change(value: BigDecimal) {
        removeState = removeState.copy(
            assetState1 = removeState.assetState1?.copy(
                amountFiat = removeState.assetState1?.token?.printFiat(
                    value,
                    numbersFormatter
                ).orEmpty(),
                amount = value
            )
        )
        changeShare(debounce = true) { WithdrawalShare(value, it.user.basePooled) }
    }

    fun onAmount2Change(value: BigDecimal) {
        removeState = removeState.copy(
            assetState2 = removeState.assetState2?.copy(
                amountFiat = removeState.assetState2?.token?.printFiat(
                    value,
                    numbersFormatter
                ).orEmpty(),
                amount = value
            )
        )
        changeShare(debounce = true) { WithdrawalShare(value, it.user.targetPooled) }
    }

    fun onReviewClick(): Boolean {
        if (confirmLocked || resultHeld || !removeState.btnState.enabled || reviewedWithdrawal() == null) return false
        removeState = removeState.copy(
            confirm = removeState.confirm.copy(
                text = resourceManager.getString(R.string.remove_pool_confirmation_description)
                    .format(removeState.slippage),
                btnState = removeState.btnState.copy(
                    text = resourceManager.getString(R.string.common_confirm),
                    enabled = true,
                    loading = false,
                ),
            )
        )
        return true
    }

    fun onConfirmClick() = confirmRemoveLiquidity(confirmedDuplicate = false)

    /**
     * Sends the reviewed withdrawal and shows exactly what is known afterwards. A transaction
     * that reached the network (confirmed, failed on chain, or still waiting) opens its
     * transaction page, which carries the status and follows it. One that did not reach the
     * network is explained in a dialog and this screen stays with Confirm available again.
     *
     * The result arrives after a wait of up to two minutes, so the app can be in the background
     * or behind the PIN lock by then. The dialogs are delivered when the screen is shown again;
     * the transaction page opens when it is in front (see [openTransactionPage]). Until then
     * the result mark stays on the confirm screen and Confirm stays off.
     */
    private fun confirmRemoveLiquidity(confirmedDuplicate: Boolean) {
        // A Confirm is on its way, or a withdrawal of this screen reached the network and its
        // page has not opened yet.
        if (confirmLocked || resultHeld) return
        // Nothing is sent while the button is shown off or busy (a second tap of the same Confirm).
        val confirmButton = removeState.confirm.btnState
        if (!confirmButton.enabled || confirmButton.loading) return
        val fromToken = removeState.assetState1 ?: return
        val toToken = removeState.assetState2 ?: return
        if (!removeState.btnState.enabled) return
        val withdrawal = reviewedWithdrawal() ?: return
        val fee = networkFee ?: return
        val reviewedRevision = withdrawalRevision

        // Locked and shown busy before the coroutine starts, so a second tap is ignored
        // whichever dispatcher runs it.
        confirmLocked = true
        setConfirmButton(enabled = false, loading = true)
        viewModelScope.launch {
            var outcome: TransactionOutcome? = null
            var notSent: Throwable? = null
            try {
                outcome = poolsInteractor.removeLiquidity(
                    fromToken.token,
                    toToken.token,
                    withdrawal.burn,
                    withdrawal.minA,
                    withdrawal.minB,
                    withdrawal.amountA,
                    withdrawal.amountB,
                    fee,
                    confirmedDuplicate,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: DuplicateWaitingTransactionException) {
                unlockConfirmation()
                if (reviewedRevision == withdrawalRevision) {
                    askBeforeSendingAgain(resourceManager) {
                        if (reviewedRevision == withdrawalRevision) confirmRemoveLiquidity(confirmedDuplicate = true)
                    }
                }
                return@launch
            } catch (t: Throwable) {
                notSent = t
            }
            removeState = removeState.copy(
                confirm = removeState.confirm.copy(
                    btnState = removeState.confirm.btnState.copy(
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
                    clearResultMark()
                    unlockConfirmation()
                    showTransactionRefused(resourceManager, outcome)
                }
                null -> {
                    clearResultMark()
                    unlockConfirmation()
                    showTransactionNotSent(resourceManager, checkNotNull(notSent))
                }
            }
        }
    }

    /**
     * Opens the withdrawal's transaction page in place of this screen, only while this screen is
     * in front. A result that arrives while the app is in the background, or while the PIN lock
     * is on top, is held and the page opens on the next resume; nothing is navigated before
     * that.
     */
    private fun openTransactionPage(txHash: String) = showWhenInFront {
        assetsRouter.showTxResult(txHash, TransactionScreen.REMOVE_LIQUIDITY)
    }

    private fun clearResultMark() {
        removeState = removeState.copy(
            confirm = removeState.confirm.copy(confirmResult = null)
        )
    }

    private fun unlockConfirmation() {
        confirmLocked = false
        setConfirmButton(enabled = false, loading = false)
        checkErrors()
    }

    private fun setConfirmButton(enabled: Boolean, loading: Boolean) {
        removeState = removeState.copy(
            confirm = removeState.confirm.copy(
                btnState = removeState.confirm.btnState.copy(
                    enabled = enabled,
                    loading = loading,
                )
            )
        )
    }

    private suspend fun reCalcDetails() {
        if (editPending) return
        removeState.assetState1?.token?.let { firstToken ->
            removeState.assetState2?.token?.let { secondToken ->
                val newPoolShare =
                    if (amount1.signum() > 0 && amount2.signum() > 0) {
                        poolDataReal?.let { poolDataRealLocal ->
                            val share = PolkaswapFormulas.estimateRemovingShareOfPool(
                                amount2,
                                poolDataRealLocal.user.targetPooled,
                                poolDataRealLocal.basic.targetReserves,
                            )
                            "${
                                numbersFormatter.formatBigDecimal(
                                    share,
                                    ASSET_PRECISION,
                                )
                            }%"
                        } ?: ""
                    } else {
                        ""
                    }

                val firstPerSecond = numbersFormatter.formatBigDecimal(
                    PolkaswapFormulas.calculateTokenPerTokenRate(
                        poolDataUsable?.user?.basePooled.orZero(),
                        poolDataUsable?.user?.targetPooled.orZero()
                    ),
                    ASSET_PRECISION
                )

                val secondPerFirst = numbersFormatter.formatBigDecimal(
                    PolkaswapFormulas.calculateTokenPerTokenRate(
                        poolDataUsable?.user?.targetPooled.orZero(),
                        poolDataUsable?.user?.basePooled.orZero()
                    ),
                    ASSET_PRECISION
                )

                val poolDataLocal = poolDataUsable
                val networkFeeString = networkFee?.let { "$it ${feeToken().symbol}" }.orEmpty()
                if (editPending) return
                removeState = removeState.copy(
                    poolInFarming = poolInFarming,
                    prices = removeState.prices.copy(
                        pair1 = "${firstToken.symbol}/${secondToken.symbol}",
                        pair1Value = firstPerSecond,
                        pair2 = "${secondToken.symbol}/${firstToken.symbol}",
                        pair2Value = secondPerFirst,
                        apy = if (poolDataLocal?.basic?.sbapy != null) "${
                            numbersFormatter.format(
                                poolDataLocal.basic.sbapy ?: 0.0,
                                ASSET_PRECISION
                            )
                        }%" else "",
                        fee = networkFeeString,
                    ),
                    estimated = removeState.estimated.copy(
                        token1 = firstToken.symbol,
                        token1Value = if (poolDataLocal == null) "" else numbersFormatter.formatBigDecimal(
                            poolDataLocal.user.basePooled - amount1,
                            ASSET_PRECISION
                        ),
                        token2 = secondToken.symbol,
                        token2Value = if (poolDataLocal == null) "" else numbersFormatter.formatBigDecimal(
                            poolDataLocal.user.targetPooled - amount2,
                            ASSET_PRECISION
                        ),
                        shareOfPool = newPoolShare,
                    )
                )
                if (amount1.compareTo(removeState.assetState1?.amount.orZero()) != 0) {
                    removeState = removeState.copy(
                        assetState1 = removeState.assetState1?.copy(
                            amount = amount1,
                            amountFiat = removeState.assetState1?.token?.printFiat(
                                amount1,
                                numbersFormatter
                            ).orEmpty()
                        )
                    )
                }
                if (amount2.compareTo(removeState.assetState2?.amount.orZero()) != 0) {
                    removeState = removeState.copy(
                        assetState2 = removeState.assetState2?.copy(
                            amount = amount2,
                            amountFiat = removeState.assetState2?.token?.printFiat(
                                amount2,
                                numbersFormatter
                            ).orEmpty()
                        )
                    )
                }
                checkErrors()
            }
        }
    }

    private fun checkErrors() {
        removeState.assetState1?.token?.let {
            val (text, enabled) = when {
                reviewedWithdrawal() == null -> {
                    resourceManager.getString(R.string.common_enter_amount) to false
                }

                networkFee == null || balanceFee < networkFee -> {
                    resourceManager.getString(R.string.polkaswap_insufficient_balance)
                        .format(resourceManager.getString(R.string.xor)) to false
                }

                else -> {
                    null to true
                }
            }

            removeState = removeState.copy(
                btnState = removeState.btnState.copy(
                    text = text ?: resourceManager.getString(R.string.pool_button_remove),
                    enabled = enabled,
                ),
                confirm = removeState.confirm.copy(
                    btnState = if (confirmLocked) {
                        // A pool or balance update must not bring Confirm back while a tapped
                        // Confirm is on its way or its result waits to be shown.
                        removeState.confirm.btnState.copy(enabled = false)
                    } else {
                        // The confirm button keeps its own state; only its text and whether
                        // the amounts allow it follow the screen's checks.
                        removeState.confirm.btnState.copy(
                            text = text ?: resourceManager.getString(R.string.common_confirm),
                            enabled = enabled,
                        )
                    },
                )
            )
        }
    }

    private suspend fun updateTransactionReminderWarningVisibility() =
        with(removeState) {
            if (assetState1 == null)
                return@with

            val result = assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = networkFee.orZero(),
                xorChange = if (assetState1.token.id == SubstrateOptionsProvider.feeAssetId) -assetState1.amount.orZero() else null,
            )

            removeState = removeState.copy(
                shouldTransactionReminderInsufficientWarningBeShown = result,
            )
        }

    private fun getAssetBalanceText(asset: Asset) =
        AmountFormat.getAssetBalanceText(asset, numbersFormatter, 7)
}
