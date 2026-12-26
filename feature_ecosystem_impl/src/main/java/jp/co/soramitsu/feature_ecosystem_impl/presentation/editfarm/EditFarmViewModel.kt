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

package jp.co.soramitsu.feature_ecosystem_impl.presentation.editfarm

import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.Big100
import jp.co.soramitsu.androidfoundation.format.divideBy
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common.util.StringTriple
import jp.co.soramitsu.demeter.domain.DemeterFarmingInteractor
import jp.co.soramitsu.demeter.domain.FarmChange
import jp.co.soramitsu.demeter.domain.endedFarm
import jp.co.soramitsu.demeter.domain.farmChange
import jp.co.soramitsu.demeter.domain.farmOpeningShare
import jp.co.soramitsu.demeter.domain.farmTarget
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_ecosystem_impl.presentation.editfarm.model.EditFarmScreenState
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class EditFarmViewModel @AssistedInject constructor(
    private val poolsInteractor: PoolsInteractor,
    private val walletInteractor: WalletInteractor,
    private val assetsRouter: AssetsRouter,
    private val assetsInteractor: AssetsInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val resourceManager: ResourceManager,
    private val demeterFarmingInteractor: DemeterFarmingInteractor,
    @Assisted("id1") private val token1Id: String,
    @Assisted("id2") private val token2Id: String,
    @Assisted("id3") private val token3Id: String,
) : BaseViewModel() {

    @AssistedFactory
    interface AssistedEditFarmViewModelFactory {
        fun create(
            @Assisted("id1") id1: String,
            @Assisted("id2") id2: String,
            @Assisted("id3") id3: String
        ): EditFarmViewModel
    }

    private val _state = MutableStateFlow(
        EditFarmScreenState(
            StringTriple(token1Id, token2Id, token3Id),
            "0%",
            0f,
            "1",
            "2",
            "0.1 XOR",
            "0.2 XOR",
        )
    )
    val state = _state.asStateFlow()

    private data class Position(
        val owned: BigDecimal,
        val staked: BigDecimal,
        val feeAsset: Asset,
        val depositFeePercent: BigDecimal,
        val depositNetworkFee: BigDecimal,
        val withdrawNetworkFee: BigDecimal,
        val isRemoved: Boolean,
        /** The share the slider opened with. It stands for the stake itself. */
        val opening: Float,
    )

    private class FarmEdit(
        val farmIds: StringTriple,
        val deposit: Boolean,
        val amount: BigDecimal,
        val networkFee: BigDecimal,
    )

    private var position: Position? = null
    private var selectedEdit: FarmEdit? = null

    /**
     * A tapped Confirm is on its way and reports its own result. Set before the coroutine starts,
     * so a second tap is ignored whatever the button shows at that moment (it stays clickable
     * while its progress mark fades in). Without this a second tap started a second coroutine;
     * the duplicate guard stopped it from signing, but it cleared the progress mark and asked
     * "send again anyway?" about a transaction sent a moment ago.
     */
    private var confirmInFlight = false

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.SmallCentered(),
            basic = BasicToolbarState(
                title = resourceManager.getString(R.string.edit_farm),
                navIcon = R.drawable.ic_cross_24,
                visibility = true,
                searchEnabled = false,
            ),
        )
        load()
    }

    /**
     * The screen is built from fees asked from the SORA network. While it cannot be reached the
     * user is told so, with Try again and Close. Nothing here may end the app.
     */
    private fun onLoadFailed(error: Throwable) {
        onError(error)
        showFeesUnavailable(
            resourceManager = resourceManager,
            error = error,
            onClose = { _navigationPop.trigger() },
            onRetry = ::load,
        )
    }

    private fun load() {
        val ids = StringTriple(token1Id, token2Id, token3Id)
        viewModelScope.launch {
            try {
                loadFarm(ids)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (t: Throwable) {
                onLoadFailed(t)
            }
        }
    }

    private suspend fun loadFarm(ids: StringTriple) {
        val pool = poolsInteractor.getPoolOfCurAccount(StringPair(ids.first, ids.second)) ?: return
        val stake = demeterFarmingInteractor.getFarmedPool(ids)
        val farm = demeterFarmingInteractor.getFarmedBasicPool(ids) ?: stake?.endedFarm() ?: return
        val owned = pool.user.poolProvidersBalance
        val staked = stake?.amount ?: BigDecimal.ZERO
        val current = Position(
            owned = owned,
            staked = staked,
            feeAsset = assetsInteractor.getAssetOrThrow(SubstrateOptionsProvider.feeAssetId),
            depositFeePercent = farm.fee.toBigDecimal(),
            depositNetworkFee = demeterFarmingInteractor.calcDepositDemeterNetworkFee(ids),
            withdrawNetworkFee = demeterFarmingInteractor.calcWithdrawDemeterNetworkFee(ids),
            isRemoved = farm.isRemoved,
            opening = farmOpeningShare(staked, owned).toFloat(),
        )
        position = current
        val percent = sharePercent(current.staked, current.owned)
        _state.value = _state.value.copy(
            poolShareStaked = "${numbersFormatter.format(percent)}%",
            sliderMaximum = if (current.isRemoved) current.opening else 1f,
        )
        onSliderChange(current.opening.toDouble())
    }

    // Display only. The scale of a stripped LP balance is not a percentage precision.
    private fun sharePercent(staked: BigDecimal, owned: BigDecimal): Double =
        if (owned.signum() > 0) (staked * Big100).divideBy(owned, OptionsProvider.defaultScale).toDouble() else 0.0

    fun onConfirm() = confirm(retry = null)

    /**
     * Stakes or unstakes and shows exactly what is known afterwards. A transaction that reached
     * the network (confirmed, failed on chain, or still waiting) opens its transaction page,
     * which carries the status and follows it. One that did not reach the network (refused by
     * the node, or not prepared) is explained in a dialog. The button stops spinning on every
     * path, and no failure may leave viewModelScope uncaught.
     *
     * The result arrives after a wait of up to two minutes, so the app can be in the background
     * or behind the PIN lock by then. The dialogs are delivered when the screen is shown again;
     * the transaction page opens when it is in front (see [openTransactionPage]), and until
     * then the button stays off.
     */
    private fun confirm(retry: FarmEdit?) {
        // One is on its way, or one reached the network and its page has not opened yet.
        if (confirmInFlight || resultHeld || !_state.value.isButtonActive) return
        val edit = selectedEdit ?: return
        // A duplicate warning belongs only to the edit that prompted it.
        if (retry != null && retry !== edit) return
        confirmInFlight = true
        viewModelScope.launch {
            try {
                sendAndShowResult(edit, confirmedDuplicate = retry != null)
            } finally {
                confirmInFlight = false
            }
        }
    }

    private suspend fun sendAndShowResult(
        edit: FarmEdit,
        confirmedDuplicate: Boolean,
    ) {
        _state.value = _state.value.copy(isButtonLoading = true)
        var outcome: TransactionOutcome? = null
        var notSent: Throwable? = null
        try {
            outcome = if (edit.deposit) {
                demeterFarmingInteractor.depositDemeterFarming(
                    edit.farmIds,
                    edit.amount,
                    edit.networkFee,
                    confirmedDuplicate,
                )
            } else {
                demeterFarmingInteractor.withdrawDemeterFarming(
                    edit.farmIds,
                    edit.amount,
                    edit.networkFee,
                    confirmedDuplicate,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: DuplicateWaitingTransactionException) {
            _state.value = _state.value.copy(isButtonLoading = false)
            askBeforeSendingAgain(resourceManager) { confirm(retry = edit) }
            return
        } catch (t: Throwable) {
            notSent = t
        }
        _state.value = _state.value.copy(isButtonLoading = false)
        when (outcome) {
            is TransactionOutcome.Confirmed,
            is TransactionOutcome.Waiting,
            is TransactionOutcome.FailedOnChain -> {
                // This screen is replaced by the transaction's page and sends nothing more.
                _state.value = _state.value.copy(isButtonActive = false)
                openTransactionPage(outcome.txHash)
            }
            is TransactionOutcome.RefusedByNode ->
                showTransactionRefused(resourceManager, outcome)
            null -> showTransactionNotSent(resourceManager, checkNotNull(notSent))
        }
    }

    /**
     * Opens the transaction's page in place of this screen, only while this screen is in front.
     * A result that arrives while the app is in the background, or while the PIN lock is on
     * top, is held and the page opens on the next resume; nothing is navigated before that.
     */
    private fun openTransactionPage(txHash: String) = showWhenInFront {
        assetsRouter.showTxResult(txHash, TransactionScreen.DEMETER_STAKE)
    }

    fun onSliderChange(value: Double) {
        val current = position ?: return
        if (value !in 0.0..1.0) {
            selectedEdit = null
            _state.value = _state.value.copy(isButtonActive = false)
            return
        }

        // Use the same LP difference for the preview, fee choice and submitted call.
        val progress = value.toFloat().coerceAtMost(_state.value.sliderMaximum)
        val fraction = progress.toBigDecimal()
        val target = farmTarget(current.opening.toBigDecimal(), fraction, current.staked, current.owned)
        val change = farmChange(current.isRemoved, current.staked, target)
        val amount = (target - current.staked).abs()
        val deposit = change == FarmChange.DEPOSIT
        val changed = change != null && current.owned.signum() > 0 && current.staked in BigDecimal.ZERO..current.owned
        val networkFee = when {
            !changed -> BigDecimal.ZERO
            deposit -> current.depositNetworkFee
            else -> current.withdrawNetworkFee
        }
        val fee = if (changed && deposit) current.depositFeePercent else BigDecimal.ZERO
        val feeAmount = amount * fee.movePointLeft(2)
        val adjustedOwned = current.owned - feeAmount
        val percentage = (fraction * Big100).toDouble()
        val shareWillBe = when {
            !changed -> sharePercent(current.staked, current.owned)
            !deposit -> percentage
            else -> sharePercent(target - feeAmount, adjustedOwned)
        }
        val enabled = changed && adjustedOwned.signum() > 0 &&
            current.feeAsset.balance.transferable >= networkFee && !resultHeld
        selectedEdit = if (enabled) FarmEdit(_state.value.farmIds, deposit, amount, networkFee) else null
        _state.value = _state.value.copy(
            sliderProgressState = progress,
            fee = "${numbersFormatter.formatBigDecimal(fee)}%",
            networkFee = "$networkFee ${current.feeAsset.token.symbol}",
            isButtonActive = enabled,
            isCardLoading = false,
            percentageText = "${numbersFormatter.format(percentage)}%",
            poolShareStakedWillBe = "${numbersFormatter.format(shareWillBe)}%",
        )
    }
}
