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

package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.CardHub
import jp.co.soramitsu.common.domain.CardHubType
import jp.co.soramitsu.common.domain.fiatSum
import jp.co.soramitsu.common.domain.fiatSymbol
import jp.co.soramitsu.common.domain.formatFiatAmount
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.NexusQuantityContract
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkChoices
import jp.co.soramitsu.common.nexus.TairaSigningPolicy
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.SendSound
import jp.co.soramitsu.common.presentation.WalletIssue
import jp.co.soramitsu.common.presentation.compose.components.initNoToolbar
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.presentation.walletIssue
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.domain.model.CommonUserPoolData
import jp.co.soramitsu.common_wallet.domain.model.fiatSymbol
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveTokenByQrScreenState
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.BackupWalletState
import jp.co.soramitsu.common_wallet.presentation.compose.states.CardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.CardsState
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoriteAssetsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientModel
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientNotice
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRules
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoritePoolsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.ReferralState
import jp.co.soramitsu.common_wallet.presentation.compose.states.TitledAmountCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetsToCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapPoolsData
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.demeter.domain.DemeterFarmingInteractor
import jp.co.soramitsu.demeter.domain.DemeterFarmingPool
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.feature_referral_api.ReferralRouter
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NEXUS_SEND_UNDER_WAY
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioRepository
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPreparedSend
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendProgress
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendRequest
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendResult
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusTransactionCoordinator
import jp.co.soramitsu.feature_wallet_impl.domain.CardsHubInteractorImpl
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioFormat
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NexusSendUiState(
    val visible: Boolean = false,
    val network: NexusPortfolioBalance? = null,
    val recipient: String = "",
    val amount: String = "",
    val preparing: Boolean = false,
    val submitting: Boolean = false,
    val prepared: NexusPreparedSend? = null,
    val result: NexusSendResult? = null,
    val errorCode: String? = null,
    val submissionNeedsCheck: Boolean = false,
    /** The Send screen the home opened shows this send, with its pills; the home's own pages do not. */
    val onSendScreen: Boolean = false,
    /** Retry was tapped on failed checks, and the network has not answered yet. */
    val rechecking: Boolean = false,
    /** How far the confirmed transfer has come; null before Confirm. */
    val stage: NexusSendStage? = null,
    /** When Confirm was tapped and when the transfer was through, by the clock of [SystemClock.elapsedRealtime]. */
    val confirmedAtMillis: Long = 0L,
    val succeededAtMillis: Long? = null,
    /** The transfer's own page is open in place of its status. */
    val detailsShown: Boolean = false,
)

/** Whether the network of an open form can be sent on, read behind the form. */
internal enum class NexusSendChecks { CHECKING, READY, FAILED, UNAVAILABLE }

/**
 * The form opens at once; the balance, the journal and what the network allows are read behind it.
 * Only [NexusSendChecks.READY] lets a review be prepared, and preparing one checks all of it again.
 */
internal fun NexusSendUiState.checks(): NexusSendChecks = when {
    network == null || rechecking -> NexusSendChecks.CHECKING
    network.sendAvailable -> NexusSendChecks.READY
    network.errorCode != null -> NexusSendChecks.FAILED
    network.sendChecking -> NexusSendChecks.CHECKING
    else -> NexusSendChecks.UNAVAILABLE
}

internal fun NexusSendUiState.editableDraft(): NexusSendUiState? =
    if (!visible || preparing || submitting || result != null || submissionNeedsCheck) null
    else copy(prepared = null, errorCode = null)

internal fun NexusSendUiState.canConfirmSend(): Boolean =
    visible && !preparing && !submitting && result == null && !submissionNeedsCheck && prepared != null

/**
 * The network has not said how the transfer ended, or an earlier transfer is still being checked:
 * nothing more can be sent from this draft until Activity shows the outcome.
 */
internal fun NexusSendUiState.needsStatusCheck(): Boolean =
    submissionNeedsCheck || errorCode?.let { walletIssue(it) == WalletIssue.RECOVERY } == true

/**
 * Which step of Send is on screen: the form, its review, the transfer's status from the moment it
 * is confirmed, or its own page. An earlier transfer that is still being checked keeps the form,
 * with its notice and no Review.
 */
internal enum class NexusSendStep { FORM, REVIEW, STATUS, OUTCOME }

internal fun NexusSendUiState.step(): NexusSendStep = when {
    stage != null && !detailsShown -> NexusSendStep.STATUS
    result != null || submissionNeedsCheck -> NexusSendStep.OUTCOME
    prepared != null -> NexusSendStep.REVIEW
    else -> NexusSendStep.FORM
}

/** The receive page of one network's address, built off the main thread like SORA2's. */
data class NexusReceiveUiState(
    val walletId: String = "",
    val networkId: WalletNetworkId? = null,
    val address: String = "",
    val screen: ReceiveTokenByQrScreenState = ReceiveTokenByQrScreenState(
        screenStatus = ScreenStatus.LOADING,
        untransformedQrBitmap = null,
        untransformedUserName = null,
        untransformedAvatarDrawable = null,
        untransformedUserAddress = null,
    ),
) {
    fun isFor(balance: NexusPortfolioBalance): Boolean =
        walletId == balance.walletId && networkId == balance.networkId && address == balance.address
}

/** The bytes have left: the transfer is followed whether or not its status is on screen. */
internal fun NexusSendUiState.isHandedOver(): Boolean = stage?.isHandedOver == true

/** The status came further. [nowMillis] is the clock the status counts its time by. */
internal fun NexusSendUiState.afterProgress(progress: NexusSendProgress, nowMillis: Long): NexusSendUiState {
    val shown = stage
    val next = if (shown == null || progress.stage.follows(shown)) progress.stage else shown
    return copy(
        stage = next,
        submitting = !next.isHandedOver,
        result = progress.result ?: result,
        submissionNeedsCheck = next == NexusSendStage.UNKNOWN,
        succeededAtMillis = succeededAtMillis ?: nowMillis.takeIf { next == NexusSendStage.SUCCEEDED },
    )
}

internal fun NexusSendUiState.afterSubmissionFailure(error: Throwable): NexusSendUiState = copy(
    submitting = false, prepared = null, result = null, stage = null, detailsShown = false,
    errorCode = error.message ?: "NEXUS_SUBMISSION_FAILED",
    submissionNeedsCheck = error !is jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusNotSubmittedException,
)

internal data class NexusRecipientScan(val generation: Long, val walletId: String, val networkId: jp.co.soramitsu.common.nexus.WalletNetworkId, val address: String)

internal fun NexusSendUiState.acceptsScan(scan: NexusRecipientScan, generation: Long): Boolean =
    visible && !preparing && !submitting && prepared == null && result == null && !submissionNeedsCheck &&
        scan.generation == generation && network?.let {
            it.walletId == scan.walletId && it.networkId == scan.networkId && it.address == scan.address
        } == true

data class Sora2PortfolioBalance(
    val address: String,
    val xorQuantity: String?,
    /** XOR's icon and name, for other networks' XOR rows in the same asset list. */
    val xorIcon: String? = null,
    val xorName: String? = null,
)

@HiltViewModel
class CardsHubViewModel @Inject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val poolsInteractor: PoolsInteractor,
    private val cardsHubInteractorImpl: CardsHubInteractorImpl,
    private val demeterFarmingInteractor: DemeterFarmingInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val router: WalletRouter,
    private val mainRouter: MainRouter,
    private val assetsRouter: AssetsRouter,
    private val referralRouter: ReferralRouter,
    private val polkaswapRouter: PolkaswapRouter,
    private val coroutineManager: CoroutineManager,
    private val nexusPortfolioRepository: NexusPortfolioRepository,
    private val nexusTransactionCoordinator: NexusTransactionCoordinator,
    private val nexusPresentation: NexusAssetPresentation,
    private val sendSound: SendSound,
) : BaseViewModel() {

    private val _state = MutableStateFlow(
        CardsState(
            loading = true,
            cards = emptyList(),
            curAccount = "",
            accountAddress = "",
        )
    )
    val state = _state.asStateFlow()

    private val _nexusPortfolio = MutableStateFlow<List<NexusPortfolioBalance>>(emptyList())
    val nexusPortfolio = _nexusPortfolio.asStateFlow()

    private val _sora2Portfolio = MutableStateFlow<Sora2PortfolioBalance?>(null)
    val sora2Portfolio = _sora2Portfolio.asStateFlow()

    private val _nexusSend = MutableStateFlow(NexusSendUiState())
    val nexusSend = _nexusSend.asStateFlow()

    private val _nexusReceive = MutableStateFlow(NexusReceiveUiState())
    val nexusReceive = _nexusReceive.asStateFlow()
    private var nexusReceiveLoad: Job? = null

    private val _nexusShare = SingleLiveEvent<Pair<Uri, String>>()

    /** The QR code file and message to share, as SORA2's Receive shares them. */
    val nexusShare: LiveData<Pair<Uri, String>> = _nexusShare

    /** The recipient part of the Send form: its field, its suggestions, and who was chosen. */
    val nexusRecipient = SendRecipientModel(
        avatar = { address -> _nexusSend.value.network?.let { nexusAvatar(it.networkId, address) } },
        onRecipient = ::applyNexusRecipient,
        // A late form callback must not change the displayed recipient after Review.
        canEdit = { _nexusSend.value.draftIsOpen() },
    )
    private var nexusSuggestions: Job? = null
    private var nexusSentTo: List<String>? = null

    private var nexusSendOperation: Job? = null
    private var nexusSendGeneration = 0L
    private var recipientScan: NexusRecipientScan? = null
    private var selectedPortfolioAccount: SoraAccount? = null
    private val selectedPortfolioWalletId: String? get() = selectedPortfolioAccount?.substrateAddress

    init {
        viewModelScope.launch {
            // Send's title follows its step: the form, its review, then the outcome page.
            _nexusSend.collect { if (currentDestination == NexusRoutes.SEND) updateToolbar() }
        }
        viewModelScope.launch {
            // For the upgrade-complete sheet: it only ticks accounts that can really sign.
            runCatching {
                val counts = cardsHubInteractorImpl.accountSigningCounts()
                _state.value = _state.value.copy(
                    accountCount = counts.first,
                    signingAccountCount = counts.second,
                )
            }
        }
        viewModelScope.launch {
            assetsInteractor.flowCurSoraAccount()
                .distinctUntilChanged()
                .flatMapLatest { account ->
                    selectedPortfolioAccount = account
                    _sora2Portfolio.value = Sora2PortfolioBalance(
                        address = account.substrateAddress,
                        xorQuantity = null,
                    )
                    // A prepared Nexus confirmation belongs to the wallet
                    // that reviewed it. Account switching dismisses that UI;
                    // the durable transaction coordinator still owns any
                    // already-staged status reconciliation.
                    resetNexusSend()
                    val receive = _nexusReceive.value
                    if (receive.walletId != account.substrateAddress) {
                        nexusReceiveLoad?.cancel()
                        _nexusReceive.value = NexusReceiveUiState()
                    } else if (receive.screen.screenStatus == ScreenStatus.READY_TO_RENDER) {
                        // A rename does not change the QR or restart the destination's address effect.
                        _nexusReceive.value = receive.copy(
                            screen = receive.screen.copy(untransformedUserName = account.accountTitle()),
                        )
                    }
                    assetsInteractor.subscribeAssetOfAccount(
                        account,
                        SubstrateOptionsProvider.feeAssetId,
                    ).map { asset ->
                        check(
                            asset == null ||
                                asset.token.id == SubstrateOptionsProvider.feeAssetId
                        ) { "SORA2_XOR_ASSET_IDENTITY_MISMATCH" }
                        Sora2PortfolioBalance(
                            address = account.substrateAddress,
                            xorQuantity = asset?.balance?.transferable
                                ?.stripTrailingZeros()
                                ?.toPlainString(),
                            xorIcon = asset?.token?.iconUri(),
                            xorName = asset?.token?.name,
                        )
                    }.onStart {
                        // Replace the previous wallet row before waiting for
                        // this explicitly bound account's asset stream.
                        emit(
                            Sora2PortfolioBalance(
                                address = account.substrateAddress,
                                xorQuantity = null,
                            )
                        )
                    }.catch { error ->
                        if (error is CancellationException) throw error
                        emit(
                            Sora2PortfolioBalance(
                                address = account.substrateAddress,
                                xorQuantity = null,
                            )
                        )
                    }
                }
                .collectLatest { _sora2Portfolio.value = it }
        }
        viewModelScope.launch {
            nexusPortfolioRepository.observeCurrentWallet()
                .catch { emit(emptyList()) }
                .collectLatest { balances ->
                    _nexusPortfolio.value = balances
                    followNexusSendChecks()
                }
        }
        viewModelScope.launch {
            cardsHubInteractorImpl
                .subscribeVisibleCardsHubList()
                .catch { onError(it) }
                .distinctUntilChanged()
                .withIndex()
                .flatMapLatest { indexed ->
                    val data = indexed.value
                    val address = data.first.substrateAddress
                    val previous = _state.value
                    _state.value = previous.copy(
                        accountAddress = address,
                        curAccount = data.first.accountTitle(),
                        cards = if (address == previous.accountAddress) previous.cards else emptyList(),
                    )
                    val flows = data.second.filter { it.visibility }.map { cardHub ->
                        when (cardHub.cardType) {
                            CardHubType.ASSETS -> {
                                assetsInteractor.subscribeAssetsFavoriteOfAccount(data.first)
                                    .onStart {
                                        if (indexed.index == 0) this.emit(emptyList())
                                    }
                                    .map {
                                        cardHub to it
                                    }
                            }

                            CardHubType.POOLS -> {
                                val poolsFlow =
                                    poolsInteractor.subscribePoolsCacheOfAccount(data.first)
                                        .onStart {
                                            if (indexed.index == 0) this.emit(emptyList())
                                        }
                                val demeterFlow =
                                    demeterFarmingInteractor.subscribeFarms(data.first.substrateAddress)
                                        .onStart {
                                            this.emit("")
                                        }
                                poolsFlow.combine(demeterFlow) { f1, _ -> f1 }
                                    .transformLatest<List<CommonUserPoolData>, Pair<CardHub, Any>> { list ->
                                        val favorites = list.filter { it.user.favorite }
                                        // Farm rewards are read from the chain. The cached pools
                                        // show at once and get their reward icons when the node
                                        // answers, so a slow or unreachable node cannot hold back
                                        // every card on the home.
                                        emit(cardHub to (favorites to emptyList<DemeterFarmingPool>()))
                                        val farms = try {
                                            demeterFarmingInteractor.getFarmedPools() ?: emptyList()
                                        } catch (cancellation: CancellationException) {
                                            throw cancellation
                                        } catch (failure: Exception) {
                                            // Only the reward icons are missing without it.
                                            jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(failure)
                                            emptyList()
                                        }
                                        emit(cardHub to (favorites to farms))
                                    }
                            }

                            CardHubType.REFERRAL_SYSTEM -> {
                                flowOf(
                                    cardHub to ReferralState
                                )
                            }

                            CardHubType.BACKUP -> {
                                flowOf(cardHub to BackupWalletState)
                            }
                        }
                    }
                    if (flows.isEmpty()) flowOf(address to emptyList<Pair<CardHub, Any>>())
                    // A wallet reopened before its replacement emitted still needs its first list.
                    else combine(flows) { address to it.toList() }.distinctUntilChanged()
                }
                .catch { error ->
                    if (error is CancellationException) throw error
                    // A failed balance/pool read must not crash the host or leave another
                    // wallet's holdings visible. Network rows independently show availability.
                    jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(error)
                    _state.value = _state.value.copy(loading = false, cards = emptyList())
                }
                .collectLatest { (address, cards) ->
                    if (address != _state.value.accountAddress) return@collectLatest
                    val usableCards = cards.filterNot {
                        (it.first.cardType != CardHubType.ASSETS) &&
                            ((it.second.safeCast<List<*>>()?.size == 0) || (it.second.safeCast<Pair<*, *>>()?.first?.safeCast<List<*>>())?.size == 0)
                    }
                    _state.value = _state.value.copy(
                        loading = false,
                        cards = mapCardsState(address, usableCards)
                    )
                }
        }
    }

    fun refreshNexusPortfolio() = nexusPortfolioRepository.refresh()

    internal suspend fun tairaSigningPolicy(): TairaSigningPolicy {
        val result = runCatching {
            withContext(coroutineManager.io) { nexusPortfolioRepository.tairaSigningPolicy() }
        }
        // A retry in Compare keys can detect a change before the asset or Receive page refreshes.
        val active = _nexusPortfolio.value.firstOrNull {
            it.networkId == WalletNetworkId.TAIRA && it.keyAlgorithm.needsAdmission
        }
        if (active != null && result.exceptionOrNull() !is CancellationException) {
            val allowed = result.getOrNull()?.allows(active.keyAlgorithm) == true
            if (allowed != (active.keyAccessError == null)) refreshNexusPortfolio()
        }
        return result.getOrThrow()
    }

    internal suspend fun previewNexusKey(balance: NexusPortfolioBalance, algorithm: NexusKeyAlgorithm): String {
        val current = checkNotNull(currentNexusBalance(balance))
        return withContext(coroutineManager.io) { nexusPortfolioRepository.previewKey(current, algorithm) }
    }

    internal suspend fun selectNexusKey(
        balance: NexusPortfolioBalance,
        algorithm: NexusKeyAlgorithm,
        previewAddress: String,
    ) {
        val current = checkNotNull(currentNexusBalance(balance))
        check(!nexusTransactionCoordinator.isSending(current.walletId, current.networkId)) { "NEXUS_KEY_TRANSFER_PENDING" }
        withContext(coroutineManager.io) { nexusPortfolioRepository.selectKey(current, algorithm, previewAddress) }
    }

    fun loadMoreNexusHistory(balance: NexusPortfolioBalance) {
        val current = currentNexusBalance(balance) ?: return
        if (current.historyHasMore) {
            nexusPortfolioRepository.loadMoreHistory(current.walletId, current.networkId)
        }
    }

    /** The form opens at once, whether or not its checks are done: nothing can be reviewed before they are. */
    fun openNexusSend(balance: NexusPortfolioBalance, onSendScreen: Boolean = false) {
        if (_nexusSend.value.preparing || _nexusSend.value.submitting) return
        val currentBalance = currentNexusBalance(balance)
            ?.takeIf { it.networkLive }
            ?: return
        invalidateNexusSendOperation()
        _nexusSend.value = NexusSendUiState(
            visible = true,
            network = currentBalance,
            // A transfer that is still on its way comes first, whatever page this is opened from.
            errorCode = NEXUS_SEND_UNDER_WAY.takeIf {
                nexusTransactionCoordinator.isSending(currentBalance.walletId, currentBalance.networkId)
            },
            onSendScreen = onSendScreen,
        )
        nexusRecipient.start(nexusRecipientRules(currentBalance))
        nexusSentTo = null
        suggestNexusRecipients(currentBalance)
        warmNexusSend()
    }

    /** The connections Review and Confirm read over, opened and kept open while the draft is filled in. */
    fun warmNexusSend() {
        val current = _nexusSend.value
        val network = current.network?.takeIf { current.visible && current.stage == null } ?: return
        viewModelScope.launch { runCatching { nexusTransactionCoordinator.warm(network.networkId) } }
    }

    /** The transfer's own page, from its status. */
    fun showNexusSendDetails() {
        val current = _nexusSend.value
        if (current.step() == NexusSendStep.STATUS && current.isHandedOver()) {
            _nexusSend.value = current.copy(detailsShown = true)
        }
    }

    /** Nothing is left once a transfer is on its way; a review that is still prepared is given up. */
    fun closeNexusSend() {
        if (_nexusSend.value.submitting) return
        resetNexusSend()
    }

    /** The Send screen that showed this send is gone: what is on its way is followed from the home. */
    fun leaveSendScreen() {
        if (!_nexusSend.value.onSendScreen) return
        if (_nexusSend.value.submitting) {
            _nexusSend.value = _nexusSend.value.copy(onSendScreen = false)
        } else {
            resetNexusSend()
        }
    }

    /** Retry on failed checks: the balance and the journal are read again behind the form. */
    fun retryNexusSendChecks() {
        val current = _nexusSend.value
        if (!current.visible || current.checks() != NexusSendChecks.FAILED) return
        _nexusSend.value = current.copy(rechecking = true)
        nexusPortfolioRepository.refresh()
    }

    /** New rows arrived: an open form follows its own, and only its own. */
    private fun followNexusSendChecks() {
        val send = _nexusSend.value
        val bound = send.network ?: return
        // What became of a handed-over transfer stays on screen: it offers nothing to confirm, and
        // its balance is read again just then.
        if (send.isHandedOver()) return
        val current = currentNexusBalance(bound)
        when {
            // This also closes a Taira dialog as soon as Test Networks is disabled. A removed
            // row can never remain an actionable confirmation surface.
            current == null -> resetNexusSend()
            // Nor can one that stopped being sendable after its checks had passed.
            bound.sendAvailable && !current.sendAvailable -> resetNexusSend()
            else -> {
                // The form shows what was read last; a review and what follows keep what they were made from.
                if (send.step() == NexusSendStep.FORM && !send.preparing) {
                    _nexusSend.value = send.copy(network = current, rechecking = false)
                }
                suggestNexusRecipients(current)
            }
        }
    }

    private fun nexusRecipientRules(balance: NexusPortfolioBalance) = SendRecipientRules(
        network = balance.networkId,
        ownAddress = balance.address,
        others = networkChoices(WalletNetworkAction.SEND).filter { it.network.isLive && it.id != balance.networkId }.map { it.id },
        isAddress = nexusPresentation.recipients::isAddress,
    )

    /** The other wallets on this network and whom this one sent to; again when its history arrives. */
    private fun suggestNexusRecipients(balance: NexusPortfolioBalance) {
        val sentTo = balance.sentTo()
        if (sentTo == nexusSentTo) return
        nexusSentTo = sentTo
        nexusSuggestions?.cancel()
        nexusSuggestions = viewModelScope.launch {
            val rows = nexusPresentation.recipients.suggestions(balance.networkId, balance.walletId, sentTo)
            // A newer history snapshot may already have replaced this read on the same wallet.
            if (!isActive) return@launch
            val bound = _nexusSend.value.network
            if (bound?.walletId == balance.walletId && bound.networkId == balance.networkId) nexusRecipient.suggest(rows)
        }
    }

    fun editNexusSend() {
        val current = _nexusSend.value
        val draft = current.editableDraft() ?: return
        invalidateNexusSendOperation()
        _nexusSend.value = draft
        // The reviewed snapshot stays fixed, but Back must restore the latest balance.
        followNexusSendChecks()
    }

    fun beginNexusRecipientScan(): Boolean {
        if (recipientScan != null) return false
        val state = _nexusSend.value
        val network = state.network?.let(::currentNexusBalance) ?: return false
        val scan = NexusRecipientScan(nexusSendGeneration, network.walletId, network.networkId, network.address)
        if (!state.acceptsScan(scan, nexusSendGeneration)) return false
        recipientScan = scan
        return true
    }

    fun finishNexusRecipientScan(value: String?, cameraPermissionDenied: Boolean = false) {
        val scan = recipientScan ?: return
        recipientScan = null
        val current = _nexusSend.value
        if (!current.acceptsScan(scan, nexusSendGeneration) ||
            current.network?.let(::currentNexusBalance) == null) return
        // Scanning only fills this immutable draft. Canonical network/address validation remains in prepare.
        when {
            value != null -> nexusRecipient.paste(value)
            cameraPermissionDenied -> nexusRecipient.say(SendRecipientNotice.CameraUnavailable)
        }
    }

    /** The recipient the caller filled in (the Portfolio view's Move); "" clears it. */
    fun setNexusRecipient(value: String) {
        if (!_nexusSend.value.draftIsOpen()) return
        if (value.isBlank()) nexusRecipient.clear() else nexusRecipient.accept(value.trim())
    }

    /** Who the form's recipient part settled on, "" while that is nobody. */
    private fun applyNexusRecipient(value: String) {
        val current = _nexusSend.value
        if (!current.draftIsOpen()) return
        invalidateNexusSendOperation()
        _nexusSend.value = current.copy(
            recipient = value.trim(),
            preparing = false,
            prepared = null,
            result = null,
            errorCode = null,
        )
    }

    fun setNexusAmount(value: String) {
        val current = _nexusSend.value
        if (!current.draftIsOpen()) return
        if (value.isEmpty() || NexusQuantityContract.isInputQuantity(value)) {
            invalidateNexusSendOperation()
            _nexusSend.value = current.copy(
                amount = value,
                preparing = false,
                prepared = null,
                result = null,
                errorCode = null,
            )
        }
    }

    fun prepareNexusSend() {
        val current = _nexusSend.value
        if (!current.draftIsOpen() || current.button() != SendButton.Review(true)) return
        val network = current.network
            ?.let(::currentNexusBalance)
            ?.takeIf { it.sendAvailable }
            ?: run {
                resetNexusSend()
                return
            }
        // The immutable row owns the request. CardsState is fed by a separate
        // stream and can briefly still describe the previous selected wallet.
        val walletId = network.walletId
        val generation = beginNexusSendOperation()
        _nexusSend.value = current.copy(
            network = network,
            preparing = true,
            errorCode = null,
        )
        nexusSendOperation = viewModelScope.launch {
            try {
                val prepared = nexusTransactionCoordinator.prepare(
                    NexusSendRequest(
                        walletId = walletId,
                        networkId = network.networkId,
                        recipient = current.recipient,
                        amount = current.amount,
                    )
                )
                if (!nexusSendOperationIsCurrent(generation, network)) return@launch
                _nexusSend.value = _nexusSend.value.copy(
                    preparing = false,
                    prepared = prepared,
                )
            } catch (error: Throwable) {
                if (error is CancellationException && !isActive) throw error
                if (!nexusSendOperationIsCurrent(generation, network)) return@launch
                _nexusSend.value = _nexusSend.value.copy(
                    preparing = false,
                    prepared = null,
                    errorCode = if (error is CancellationException) "NEXUS_QUOTE_FAILED" else error.message ?: "NEXUS_QUOTE_FAILED",
                )
                followNexusSendChecks()
            } finally {
                if (generation == nexusSendGeneration) nexusSendOperation = null
            }
        }
    }

    fun confirmNexusSend() {
        val current = _nexusSend.value
        if (!current.canConfirmSend()) return
        val prepared = current.prepared ?: return
        val network = current.network
            ?.let(::currentNexusBalance)
            ?: run {
                resetNexusSend()
                return
            }
        if (!network.sendAvailable) {
            // It says why, and the draft stays.
            invalidateNexusSendOperation()
            _nexusSend.value = current.copy(prepared = null, errorCode = "NEXUS_SEND_DISABLED")
            return
        }
        if (
            prepared.request.walletId != network.walletId ||
            prepared.request.networkId != network.networkId
        ) {
            resetNexusSend()
            return
        }
        val generation = beginNexusSendOperation()
        // Its status is on screen with this very tap, before anything is asked of the network.
        _nexusSend.value = current.copy(
            network = network,
            submitting = true,
            errorCode = null,
            stage = NexusSendStage.PREPARING,
            confirmedAtMillis = SystemClock.elapsedRealtime(),
        )
        nexusSendOperation = viewModelScope.launch {
            try {
                nexusTransactionCoordinator.send(prepared).collect { progress ->
                    if (!nexusSendIsShown(generation, network, progress.stage)) return@collect
                    val before = _nexusSend.value
                    val after = before.afterProgress(progress, SystemClock.elapsedRealtime())
                    _nexusSend.value = after
                    // Reconciliation can update the result after the transfer already succeeded.
                    if (after.stage == NexusSendStage.SUCCEEDED && before.stage != after.stage) sendSound.play()
                }
            } catch (error: Throwable) {
                // A cancelled request with an active screen is ambiguous until checked.
                // A closed screen and a transfer already handed over keep their own state.
                if (error is CancellationException && (!isActive || !_nexusSend.value.submitting)) throw error
                if (!nexusSendIsShown(generation, network, NexusSendStage.SENDING)) return@launch
                _nexusSend.value = _nexusSend.value.afterSubmissionFailure(error)
                if (_nexusSend.value.draftIsOpen()) followNexusSendChecks()
            } finally {
                if (generation == nexusSendGeneration) nexusSendOperation = null
            }
        }
    }

    /**
     * Back on Send, from the system or the toolbar: the review goes back to its form, as on
     * SORA2; the form (also while its review is prepared, which is given up), the status and the
     * transfer's page close Send. Nothing happens before a confirmed transfer is on its way.
     */
    fun nexusSendBack() {
        val current = _nexusSend.value
        when {
            !current.visible -> Unit
            current.submitting -> Unit
            current.step() == NexusSendStep.REVIEW -> editNexusSend()
            else -> closeNexusSend()
        }
    }

    override fun onNavIcon() {
        if (sendInFront()) nexusSendBack() else super.onNavIcon()
    }

    override fun onBackPressed() {
        if (sendInFront()) nexusSendBack() else super.onBackPressed()
    }

    private fun sendInFront(): Boolean =
        currentDestination == NexusRoutes.SEND && _nexusSend.value.visible

    override fun onCurrentDestinationChanged(curDest: String) = updateToolbar()

    /** The toolbar of each page, as on the SORA2 page it matches; the home has none. */
    private fun updateToolbar() {
        _toolbarState.value = when (currentDestination) {
            NexusRoutes.ASSET -> initSmallTitle2(title = "")
            // As SORA2's Receive. SORA Nexus before its launch only has an address to copy.
            NexusRoutes.RECEIVE -> SoramitsuToolbarState(
                type = SoramitsuToolbarType.SmallCentered(),
                basic = BasicToolbarState(
                    title = if (_nexusReceive.value.networkId?.let { it in NexusNetworks.liveIds } == false) {
                        jp.co.soramitsu.common.R.string.nexus_production_address
                    } else {
                        jp.co.soramitsu.common.R.string.wallet_receive_xor
                    },
                    navIcon = jp.co.soramitsu.ui_core.R.drawable.ic_cross,
                ),
            )
            NexusRoutes.SEND -> when (_nexusSend.value.step()) {
                NexusSendStep.FORM -> initSmallTitle2(title = jp.co.soramitsu.common.R.string.common_send)
                NexusSendStep.REVIEW -> initSmallTitle2(title = jp.co.soramitsu.common.R.string.confirm_sending)
                // Its status has its own close, and the outcome is a transaction page, as on SORA2.
                NexusSendStep.STATUS, NexusSendStep.OUTCOME -> initNoToolbar()
            }
            else -> initNoToolbar()
        }
    }

    /** Builds the receive page of [balance]: its QR code and avatar, off the main thread. */
    fun loadNexusReceive(balance: NexusPortfolioBalance) {
        val current = currentNexusBalance(balance) ?: return
        val loaded = _nexusReceive.value
        if (loaded.isFor(current) && loaded.screen.screenStatus != ScreenStatus.ERROR) return
        nexusReceiveLoad?.cancel()
        _nexusReceive.value = NexusReceiveUiState(current.walletId, current.networkId, current.address)
        if (currentDestination == NexusRoutes.RECEIVE) updateToolbar()
        // An address that holds an ML-DSA key exceeds a single QR code. Receive offers full text copying.
        if (current.address.isTooLongForQr()) return
        nexusReceiveLoad = viewModelScope.launch {
            try {
                val (qrCode, avatar) = withContext(coroutineManager.io) {
                    nexusPresentation.qrCode(current.address) to
                        nexusPresentation.avatar(current.networkId, current.address)
                }
                if (!_nexusReceive.value.isFor(current)) return@launch
                _nexusReceive.value = _nexusReceive.value.copy(
                    screen = ReceiveTokenByQrScreenState(
                        screenStatus = ScreenStatus.READY_TO_RENDER,
                        untransformedQrBitmap = qrCode,
                        // Home cards may still name the previous wallet when its replacement loads.
                        untransformedUserName = selectedPortfolioAccount?.accountTitle() ?: current.networkName,
                        untransformedAvatarDrawable = avatar,
                        untransformedUserAddress = current.address,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(error)
                if (_nexusReceive.value.isFor(current)) {
                    _nexusReceive.value = _nexusReceive.value.copy(
                        screen = _nexusReceive.value.screen.copy(
                            screenStatus = ScreenStatus.ERROR,
                            untransformedUserName = selectedPortfolioAccount?.accountTitle() ?: current.networkName,
                            untransformedUserAddress = currentNexusBalance(current)?.address,
                        ),
                    )
                }
            }
        }
    }

    /** Copies the address of the selected wallet's row; [announce] shows "Copied" as SORA2 does. */
    fun copyNexusAddress(balance: NexusPortfolioBalance, announce: Boolean = true): Boolean {
        val current = currentNexusBalance(balance) ?: return false
        if (current.keyAccessError != null) return false
        return try {
            nexusPresentation.copy(current.address)
            if (announce) copiedToast.trigger()
            true
        } catch (error: RuntimeException) {
            onError(error)
            false
        }
    }

    /** Copies a value of a transfer page or review (a hash or an address). */
    fun copyNexusValue(value: String) {
        if (value.isBlank()) return
        nexusPresentation.copy(value)
        copiedToast.trigger()
    }

    /** Shares the receive page's QR code with its message, once the page is built. */
    fun shareNexusAddress(balance: NexusPortfolioBalance) {
        val current = currentNexusBalance(balance) ?: return
        if (current.keyAccessError != null || current.address.isTooLongForQr()) return
        val receive = _nexusReceive.value
        val qrCode = receive.screen.untransformedQrBitmap
        if (!receive.isFor(current) || receive.screen.screenStatus != ScreenStatus.READY_TO_RENDER || qrCode == null) return
        val share = try {
            nexusPresentation.shareFile(qrCode) to nexusPresentation.shareMessage(current.networkName, current.address)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onError(error)
            return
        }
        _nexusShare.value = share
    }

    /** The avatar of an address on [network], for Send's recipients. */
    fun nexusAvatar(network: WalletNetworkId, address: String) =
        nexusPresentation.avatar(network, address, SendRecipientModel.AVATAR_SIZE_DP)

    /** A date in the format of the SORA2 transaction page. */
    fun nexusDateTime(timestampMillis: Long): String = nexusPresentation.dateTime(timestampMillis)

    fun isCurrentNexusBalance(balance: NexusPortfolioBalance): Boolean =
        currentNexusBalance(balance) != null

    fun isCurrentSora2Wallet(walletId: String): Boolean =
        walletId == selectedPortfolioWalletId &&
            walletId == _sora2Portfolio.value?.address

    fun openSora2Receive(walletId: String) {
        if (isCurrentSora2Wallet(walletId)) router.openQrCodeFlow()
    }

    /**
     * What Send or Receive can offer for the selected wallet, main network first. Only that
     * wallet's rows count: account selection is a privacy boundary.
     */
    fun networkChoices(action: WalletNetworkAction): List<WalletNetworkChoice> {
        val sora2 = _sora2Portfolio.value?.takeIf { isCurrentSora2Wallet(it.address) } ?: return emptyList()
        val nexus = _nexusPortfolio.value.filter { it.walletId == sora2.address }
        val addresses = mapOf(WalletNetworkId.SORA2 to sora2.address) +
            nexus.associate { it.networkId to it.address }
        val balances = buildMap {
            sora2.xorQuantity?.let { put(WalletNetworkId.SORA2, it) }
            nexus.forEach { balance -> balance.xorQuantity?.let { put(balance.networkId, it) } }
        }
        val sendable = nexus.filter { it.sendAvailable }.mapTo(mutableSetOf(WalletNetworkId.SORA2)) { it.networkId }
        return WalletNetworkChoices.make(action, addresses, balances, canSend = { it in sendable })
    }

    /** [networkChoices] for Send, as balances and networks arrive. */
    val sendNetworks: Flow<List<WalletNetworkChoice>> =
        combine(_sora2Portfolio, _nexusPortfolio) { _, _ -> networkChoices(WalletNetworkAction.SEND) }
            .distinctUntilChanged()

    /** The selected wallet's row of [network], when it has one. */
    fun nexusRow(network: WalletNetworkId): NexusPortfolioBalance? =
        _nexusPortfolio.value.firstOrNull { it.networkId == network && isCurrentNexusBalance(it) }

    fun openSora2Xor(walletId: String) {
        if (isCurrentSora2Wallet(walletId)) {
            assetsRouter.showAssetDetails(SubstrateOptionsProvider.feeAssetId)
        }
    }

    private fun currentNexusBalance(
        expected: NexusPortfolioBalance,
    ): NexusPortfolioBalance? {
        if (
            expected.walletId != selectedPortfolioWalletId ||
            expected.walletId != _sora2Portfolio.value?.address
        ) return null
        return _nexusPortfolio.value.firstOrNull {
            it.walletId == expected.walletId &&
                it.networkId == expected.networkId &&
                it.address == expected.address
        }
    }

    private fun nexusSendOperationIsCurrent(
        generation: Long,
        network: NexusPortfolioBalance,
    ): Boolean =
        generation == nexusSendGeneration &&
            _nexusSend.value.visible &&
            currentNexusBalance(network)?.sendAvailable == true

    /**
     * Whether progress of the send [generation] belongs on screen. Once it is handed over it needs
     * no network that could send again, only the wallet it was sent from.
     */
    private fun nexusSendIsShown(
        generation: Long,
        network: NexusPortfolioBalance,
        stage: NexusSendStage,
    ): Boolean = if (stage.isHandedOver) {
        generation == nexusSendGeneration && _nexusSend.value.visible &&
            network.walletId == selectedPortfolioWalletId
    } else {
        nexusSendOperationIsCurrent(generation, network)
    }

    private fun beginNexusSendOperation(): Long {
        invalidateNexusSendOperation()
        return nexusSendGeneration
    }

    private fun invalidateNexusSendOperation() {
        nexusSendGeneration += 1
        recipientScan = null
        nexusSendOperation?.cancel()
        nexusSendOperation = null
    }

    private fun resetNexusSend() {
        invalidateNexusSendOperation()
        nexusSuggestions?.cancel()
        nexusSentTo = null
        _nexusSend.value = NexusSendUiState()
        nexusRecipient.stop()
    }

    fun openQrScanner() {
        router.openQrCodeFlow(shouldNavigateToScannerDirectly = true)
    }

    fun onAssetClick(tokenId: String) {
        assetsRouter.showAssetDetails(tokenId)
    }

    fun onPoolClick(poolId: StringPair) {
        polkaswapRouter.showPoolDetails(poolId)
    }

    fun onAccountClick() {
        mainRouter.showAccountList()
    }

    fun onEditViewClick() {
        router.openEditCardsHub()
    }

    @Suppress("UNCHECKED_CAST")
    private fun mapCardsState(address: String, data: List<Pair<CardHub, Any>>): List<CardState> {
        return data.map {
            when (it.first.cardType) {
                CardHubType.ASSETS -> mapAssetsCard(address, it.first.collapsed, it.second as List<Asset>)
                CardHubType.POOLS -> mapPoolsCard(
                    address,
                    it.first.collapsed,
                    it.second as Pair<List<CommonUserPoolData>, List<DemeterFarmingPool>>
                )

                CardHubType.BACKUP -> (it.second as BackupWalletState)
                CardHubType.REFERRAL_SYSTEM -> (it.second as ReferralState)
            }
        }
    }

    private fun mapAssetsCard(address: String, collapsed: Boolean, assets: List<Asset>): CardState {
        return TitledAmountCardState(
            amount = formatFiatAmount(assets.fiatSum(), assets.fiatSymbol(), numbersFormatter),
            title = CardHubType.ASSETS.userName,
            state = FavoriteAssetsCardState(mapAssetsToCardState(assets, numbersFormatter)),
            collapsedState = collapsed,
            onCollapseClick = { collapseCardToggle(address, CardHubType.ASSETS.hubName, !collapsed) },
            loading = false,
        )
    }

    private fun mapPoolsCard(
        address: String,
        collapsed: Boolean,
        pools: Pair<List<CommonUserPoolData>, List<DemeterFarmingPool>>
    ): CardState {
        val rewardTokensList = pools.first.map { pool ->
            pools.second.filter {
                it.tokenBase.id == pool.basic.baseToken.id && it.tokenTarget.id == pool.basic.targetToken.id
            }.map {
                it.tokenReward.iconUri()
            }
        }

        val data = mapPoolsData(pools.first, numbersFormatter, rewardTokensList)
        return TitledAmountCardState(
            // A sum over pools without a price (or over no pools) is no value, not a zero.
            amount = data.second?.takeIf { pools.first.isNotEmpty() }
                ?.let { AmountFormat.fiatAtLeastCent(it, pools.first.fiatSymbol, numbersFormatter) }
                ?: PortfolioFormat.NO_VALUE,
            title = CardHubType.POOLS.userName,
            state = FavoritePoolsCardState(
                state = data.first
            ),
            loading = false,
            onCollapseClick = { collapseCardToggle(address, CardHubType.POOLS.hubName, !collapsed) },
            collapsedState = collapsed
        )
    }

    private fun collapseCardToggle(address: String, cardString: String, collapsed: Boolean) {
        viewModelScope.launch {
            if (address != _state.value.accountAddress) return@launch
            guarded { cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(address, cardString, collapsed) }
        }
    }

    fun onOpenFullCard(state: AssetCardState) {
        when (state) {
            is FavoriteAssetsCardState -> {
                router.showAssetSettings()
            }

            is FavoritePoolsCardState -> {
                polkaswapRouter.showPoolSettings()
            }
        }
    }

    fun onRemoveReferralCard() {
        viewModelScope.launch {
            cardsHubInteractorImpl.updateCardVisibilityOnCardHub(
                _state.value.accountAddress,
                CardHubType.REFERRAL_SYSTEM.hubName,
                visible = false,
            )
        }
    }

    fun onStartReferral() {
        referralRouter.showReferrals()
    }

    fun onBackupBannerClick() {
        mainRouter.showAccountDetails(_state.value.accountAddress)
    }

    /**
     * A claim of an older SORA balance is known on this phone for the selected account. The
     * home then shows a "Claim" entry for as long as that is true, and nothing is put in front
     * of the wallet for it. Read only while the home shows it; an unreadable answer shows none.
     */
    val claimPending: StateFlow<Boolean> = flow { emitAll(cardsHubInteractorImpl.flowClaimPending()) }
        .catch { error ->
            onBackgroundError(error)
            emit(false)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(CLAIM_ENTRY_STOP_TIMEOUT_MS), false)

    /** The home's "Claim" entry: opens the claim screen; Back returns to the wallet. */
    fun onClaimClick() {
        mainRouter.showClaim()
    }

    private companion object {
        const val CLAIM_ENTRY_STOP_TIMEOUT_MS = 5_000L
    }
}

/** The draft can still be changed: no review, no transfer, and no outcome that must be checked first. */
internal fun NexusSendUiState.draftIsOpen(): Boolean =
    visible && !submitting && result == null && prepared == null && stage == null && !submissionNeedsCheck

/**
 * Where the wallet has sent on this network, newest first: the receivers of its own transfers.
 * Whoever only sent something to it is left out.
 */
internal fun NexusPortfolioBalance.sentTo(): List<String> =
    (pendingTransactions.map { it.recipient } +
        confirmedTransfers.filter { it.sender == address }.map { it.receiver })
        .filter { it != address }
        .distinct()
