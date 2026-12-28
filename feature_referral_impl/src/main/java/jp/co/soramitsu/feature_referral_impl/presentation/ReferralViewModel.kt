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

package jp.co.soramitsu.feature_referral_impl.presentation

import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.LiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.domain.calcFiat
import jp.co.soramitsu.common.domain.formatFiat
import jp.co.soramitsu.common.domain.formatFiatOrEmpty
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.ext.lazyAsync
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_referral_impl.domain.ReferralAction
import jp.co.soramitsu.feature_referral_impl.domain.ReferralAmount
import jp.co.soramitsu.feature_referral_impl.domain.ReferralInteractor
import jp.co.soramitsu.feature_referral_impl.domain.ReferralReviewChanged
import jp.co.soramitsu.feature_referral_impl.domain.ReferralReviewGate
import jp.co.soramitsu.feature_referral_impl.domain.ReferralTarget
import jp.co.soramitsu.feature_referral_impl.domain.fundedInvitations
import jp.co.soramitsu.feature_referral_impl.domain.referralUnits
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.BOND_XOR
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.REFERRAL_PROGRAM
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.REFERRER_FILLED
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.REFERRER_INPUT
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.UNBOND_XOR
import jp.co.soramitsu.feature_referral_impl.presentation.ReferralFeatureRoutes.WELCOME_PAGE
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.input.InputTextState
import jp.co.soramitsu.ui_core.component.wrappedtext.WrappedTextState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
@HiltViewModel
class ReferralViewModel @Inject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val interactor: ReferralInteractor,
    private val walletInteractor: WalletInteractor,
    private val numbersFormatter: NumbersFormatter,
    private val router: MainRouter,
    private val resourceManager: ResourceManager
) : BaseViewModel() {

    private val feeTokenAsync by viewModelScope.lazyAsync { walletInteractor.getFeeToken() }
    private suspend fun feeToken() = feeTokenAsync.await()

    private val reviews = ReferralReviewGate()
    private var editor: String? = null
    private var programOwner: String? = null
    private var xorBalance: BigDecimal = BigDecimal.ZERO
    private var referrerBalance: BigDecimal = BigDecimal.ZERO
    private var extrinsicFee: BigDecimal = BigDecimal.ZERO
    private var setReferrerFee: BigDecimal = BigDecimal.ZERO
    private var bondInvitationsCount: Int = 1

    private var referralsState: ReferralsCardState = ReferralsCardState()
        set(value) {
            _referralScreenState.value = _referralScreenState.value.copy(
                referralInvitationsCardState = _referralScreenState.value.referralInvitationsCardState.copy(
                    referrals = value
                )
            )
            field = value
        }

    private val _shareLinkEvent = SingleLiveEvent<String>()
    val shareLinkEvent: LiveData<String> = _shareLinkEvent

    private val _referralScreenState = MutableStateFlow(emptyState)
    val referralScreenState = _referralScreenState.asStateFlow()

    private var referrer: String? = null
    private var programJob: Job? = null
    private var programReady = false

    /**
     * A tapped bond, unbond or set-referrer is on its way and reports its own result. Set before
     * the coroutine starts, so a second tap is ignored whatever the button shows at that moment
     * (it stays clickable while its progress mark fades in). Without this a second tap started a
     * second coroutine; the duplicate guard stopped it from signing, but it cleared the progress
     * mark and asked "send again anyway?" about a transaction sent a moment ago.
     */
    private var submitInFlight = false

    override fun startScreen(): String = ReferralFeatureRoutes.WELCOME_PROGRESS

    /**
     * Bond, Unbond and Activate replace their button with a progress indicator while they run.
     * A failure puts the button back, so the person can read the message and try again.
     */
    override fun onErrorResetProgress() {
        val state = _referralScreenState.value
        if (state.common.progress) {
            _referralScreenState.value = state.copy(common = state.common.copy(progress = false))
        }
    }

    init {
        _toolbarState.value = initSmallTitle2(
            title = R.string.referral_toolbar_title,
        )
        loadProgram()
        observeAccountState()
    }

    /**
     * Loads the fees and the bonded balance the whole screen is built from. Both fees are asked
     * from the SORA network, so this fails while it cannot be reached. The failure is told to the
     * user with Try again and Close; it never ends the app and never leaves an endless spinner.
     */
    private fun loadProgram() {
        invalidateReview()
        programJob?.cancel()
        programReady = false
        programJob = interactor.observeReferrerBalance()
            .onStart {
                val owner = interactor.selectedAddress()
                check(owner.isNotBlank() && (programOwner == null || programOwner == owner))
                val token = feeToken()
                val fee = interactor.calcBondFee()
                val price = interactor.getSetReferrerFee()
                check(validQuote(token, price, fee) && interactor.selectedAddress() == owner)
                programOwner = owner
                extrinsicFee = fee
                setReferrerFee = price
            }
            .distinctUntilChanged()
            .onEach {
                invalidateReview()
                referrerBalance = it.orZero()
                val feeToken = feeToken()
                val invitationsCount = calcInvitationsCount()
                _referralScreenState.value =
                    if (currentDestination == ReferralFeatureRoutes.WELCOME_PROGRESS && editor == null) {
                        ReferralProgramState(
                            common = ReferralCommonState(
                                activate = false,
                                progress = false,
                                referrer = referrer,
                                referrerFee = feeToken.printAmountWithFee(
                                    setReferrerFee,
                                    numbersFormatter
                                ),
                                extrinsicFee = feeToken.formatBalance(extrinsicFee),
                                extrinsicFeeFiat = feeToken.formatFiatOrEmpty(
                                    feeToken.calcFiat(extrinsicFee),
                                    numbersFormatter
                                )
                            ),
                            bondState = calcBondState(feeToken),
                            referrerInputState = InputTextState(
                                label = resourceManager.getString(R.string.referral_referral_link)
                            ),
                            referralInvitationsCardState = ReferralInvitationsCardState(
                                if (invitationsCount > 0) {
                                    resourceManager.getString(R.string.referral_invitaion_link_title)
                                } else {
                                    resourceManager.getString(R.string.referral_no_available_invitations)
                                },
                                invitationsCount,
                                WrappedTextState(
                                    title = resourceManager.getString(R.string.referral_invitation_link),
                                    text = interactor.getInvitationLink(),
                                    trailingIcon = R.drawable.ic_share_24
                                ),
                                feeToken.formatBalance(referrerBalance),
                                referrals = referralsState,
                            )
                        )
                    } else {
                        _referralScreenState.value.copy(
                            referralInvitationsCardState = _referralScreenState.value.referralInvitationsCardState.copy(
                                title = if (invitationsCount > 0) {
                                    resourceManager.getString(R.string.referral_invitaion_link_title)
                                } else {
                                    resourceManager.getString(R.string.referral_no_available_invitations)
                                },
                                invitationsCount = invitationsCount,
                                bondedXorString = feeToken.formatBalance(referrerBalance)
                            )
                        )
                    }
                programReady = true
                editor?.let(::refreshReview)
                if (currentDestination == ReferralFeatureRoutes.WELCOME_PROGRESS && editor == null) {
                    _navToStart.value = if (_referralScreenState.value.isInitialized()) REFERRAL_PROGRAM else WELCOME_PAGE
                }
            }
            // After onEach, so a failure while building the state is handled here as well.
            .catch { onProgramUnavailable(it) }
            .launchIn(viewModelScope)
    }

    private fun onProgramUnavailable(error: Throwable) {
        programReady = false
        invalidateReview()
        WalletDiagnostics.recordException(error)
        onErrorResetProgress()
        showFeesUnavailable(
            resourceManager = resourceManager,
            error = error,
            onClose = { router.popBackStack() },
            onRetry = ::loadProgram,
        )
    }

    /**
     * Every collector below handles failures of its own work: an exception thrown inside onEach
     * would otherwise leave viewModelScope uncaught and end the app (seen offline, when the fee
     * could not be read while the XOR balance arrived).
     */
    private fun observeAccountState() {
        interactor.observeMyReferrer()
            .distinctUntilChanged()
            .onEach { newValue ->
                referrer = newValue.ifEmpty { null }
                _referralScreenState.value =
                    _referralScreenState.value.copy(common = _referralScreenState.value.common.copy(referrer = referrer))
            }
            .catch { onBackgroundError(it) }
            .launchIn(viewModelScope)

        interactor.observeReferrals()
            .debounce(1000)
            .distinctUntilChanged()
            .onEach {
                try {
                    interactor.updateReferrals()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    onBackgroundError(failure)
                }
            }
            .catch { onBackgroundError(it) }
            .launchIn(viewModelScope)

        assetsInteractor.subscribeAssetOfCurAccount(SubstrateOptionsProvider.feeAssetId)
            .distinctUntilChanged()
            .onEach { asset ->
                xorBalance = asset?.balance?.transferable ?: BigDecimal.ZERO
                if (programReady) editor?.let(::refreshReview)
            }
            .catch { onBackgroundError(it) }
            .launchIn(viewModelScope)

        interactor.getReferrals()
            .onEach { referrals ->
                var totalAmount = BigDecimal.ZERO
                val feeToken = feeToken()
                referralsState = ReferralsCardState(
                    rewards = referrals.map {
                        totalAmount += it.xorAmount
                        ReferralModel(
                            it.address,
                            feeToken.formatBalance(it.xorAmount)
                        )
                    },
                    totalRewards = feeToken.formatBalance(totalAmount),
                    isExpanded = referralsState.isExpanded,
                )
            }
            .catch { onBackgroundError(it) }
            .launchIn(viewModelScope)
    }

    fun onShareLink() {
        _shareLinkEvent.value =
            _referralScreenState.value.referralInvitationsCardState.wrappedTextState.text
    }

    fun onBondMinus() {
        if (bondInvitationsCount > 1) onBondValueChange(bondInvitationsCount - 1)
    }

    fun onBondPlus() {
        if (bondInvitationsCount < Int.MAX_VALUE) onBondValueChange(bondInvitationsCount + 1)
    }

    fun onBondValueChange(value: Int) {
        if (value >= 0) changeCount(BOND_XOR, value)
    }

    fun onUnbondMinus() {
        if (bondInvitationsCount > 1) changeCount(UNBOND_XOR, bondInvitationsCount - 1)
    }

    fun onUnbondPlus() {
        if (bondInvitationsCount < calcInvitationsCount()) onUnbondValueChange(bondInvitationsCount + 1)
    }

    fun onUnbondValueChange(value: Int) {
        if (value in 0..calcInvitationsCount()) changeCount(UNBOND_XOR, value)
    }

    private fun changeCount(route: String, count: Int) {
        if (editor != route) return
        bondInvitationsCount = count
        refreshReview(route)
    }

    fun onBondButtonClick(action: ReferralAction? = _referralScreenState.value.action) {
        if (action is ReferralAction.Balance && action.bond) submit(action)
    }

    fun onUnbondButtonClick(action: ReferralAction? = _referralScreenState.value.action) {
        if (action is ReferralAction.Balance && !action.bond) submit(action)
    }

    fun onActivateLinkClick(action: ReferralAction? = _referralScreenState.value.action) {
        if (action is ReferralAction.Activate) submit(action)
    }

    /**
     * Sends one referral transaction and shows exactly what is known afterwards. A transaction
     * that reached the network (confirmed, failed on chain, or still waiting) opens its
     * transaction page, which carries the status and follows it. One that did not reach the
     * network (refused by the node, or not prepared) is explained in a dialog. The progress mark
     * is cleared on every path.
     *
     * The result arrives after a wait of up to two minutes, so the app can be in the background
     * or behind the PIN lock by then. The dialogs and the change of page inside this screen are
     * delivered when the screen is shown again; the transaction page opens when it is in front
     * (see [openTransactionPage]), and until then nothing more is sent from here.
     */
    private fun submit(action: ReferralAction, ticket: Any? = null) {
        if (submitInFlight || resultHeld || !programReady || !reviews.start(action, ticket)) return
        submitInFlight = true
        viewModelScope.launch {
            try {
                sendAndShowResult(action, confirmedDuplicate = ticket != null)
            } finally {
                submitInFlight = false
                setProgress(false)
            }
        }
    }

    private suspend fun sendAndShowResult(action: ReferralAction, confirmedDuplicate: Boolean) {
        setProgress(true)
        var outcome: TransactionOutcome? = null
        var notSent: Throwable? = null
        try {
            outcome = when (action) {
                is ReferralAction.Balance -> if (action.bond) {
                    interactor.observeBond(action.terms, confirmedDuplicate)
                } else {
                    interactor.observeUnbond(action.terms, confirmedDuplicate)
                }
                is ReferralAction.Activate -> interactor.observeSetReferrer(action.target, confirmedDuplicate)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: DuplicateWaitingTransactionException) {
            val ticket = reviews.prompt(action) ?: return
            askBeforeSendingAgain(resourceManager) { submit(action, ticket) }
            return
        } catch (changed: ReferralReviewChanged) {
            editor?.let(::refreshReview)
            notSent = changed
        } catch (t: Throwable) {
            notSent = t
        }
        when (outcome) {
            is TransactionOutcome.Confirmed,
            is TransactionOutcome.Waiting,
            is TransactionOutcome.FailedOnChain -> {
                openTransactionPage(outcome.txHash)
                _navToStart.value =
                    if (action is ReferralAction.Balance || _referralScreenState.value.isInitialized()) {
                        REFERRAL_PROGRAM
                    } else {
                        WELCOME_PAGE
                    }
            }
            is TransactionOutcome.RefusedByNode ->
                showTransactionRefused(resourceManager, outcome)
            null -> showTransactionNotSent(resourceManager, checkNotNull(notSent))
        }
    }

    /**
     * Opens the transaction's page on top of this screen, only while this screen is in front. A
     * result that arrives while the app is in the background, or while the PIN lock is on top,
     * is held and the page opens on the next resume; nothing is navigated before that.
     */
    private fun openTransactionPage(txHash: String) = showWhenInFront {
        assetsRouter.showTxResult(txHash, TransactionScreen.REFERRAL)
    }

    private fun setProgress(progress: Boolean) {
        _referralScreenState.value = _referralScreenState.value.copy(
            common = _referralScreenState.value.common.copy(progress = progress)
        )
    }

    private fun invalidateReview(): Any {
        val edit = reviews.invalidate()
        val state = _referralScreenState.value
        _referralScreenState.value = state.copy(
            action = null,
            common = state.common.copy(activate = false),
            bondState = state.bondState.copy(
                invitationsCount = bondInvitationsCount,
                invitationsAmount = if (state.bondState.invitationsCount == bondInvitationsCount) {
                    state.bondState.invitationsAmount
                } else "",
            ),
        )
        return edit
    }

    private fun validQuote(token: Token, price: BigDecimal, fee: BigDecimal): Boolean =
        price.signum() > 0 && fee.signum() > 0 &&
            referralUnits(price, token.precision) != null && referralUnits(fee, token.precision) != null

    private fun refreshReview(route: String) {
        val edit = invalidateReview()
        if (!programReady) return
        val owner = programOwner ?: return
        val count = bondInvitationsCount
        val input = _referralScreenState.value.referrerInputState.value.text
        viewModelScope.launch {
            try {
                if (route == REFERRER_INPUT) {
                    if (input.isBlank()) return@launch
                    val (ok, address) = interactor.isLinkOrAddressOk(input)
                    val action = if (ok && address.isNotBlank() && owner != address) {
                        ReferralAction.Activate(ReferralTarget(owner, address))
                    } else null
                    if (reviews.publish(edit, action)) {
                        val state = _referralScreenState.value
                        _referralScreenState.value = state.copy(
                            action = action,
                            common = state.common.copy(activate = action != null),
                        )
                    }
                    return@launch
                }
                val token = feeToken()
                val bond = route == BOND_XOR
                val fee = if (bond) interactor.calcBondFee() else interactor.calcUnbondFee()
                val price = interactor.getSetReferrerFee()
                if (!reviews.isCurrent(edit)) return@launch
                check(validQuote(token, price, fee) && interactor.selectedAddress() == owner)
                if (!reviews.isCurrent(edit)) return@launch
                val terms = ReferralAmount(owner, token.precision, count, price, fee)
                val action = if (terms.funded(bond, xorBalance, referrerBalance)) {
                    ReferralAction.Balance(bond, terms)
                } else null
                val warning = assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                    xorChange = if (bond) terms.amount else -terms.amount,
                    networkFeeInXor = fee,
                )
                if (!reviews.publish(edit, action)) return@launch
                extrinsicFee = fee
                setReferrerFee = price
                val state = _referralScreenState.value
                val available = calcInvitationsCount()
                _referralScreenState.value = state.copy(
                    action = action,
                    common = state.common.copy(
                        activate = action != null,
                        referrerFee = token.printAmountWithFee(price, numbersFormatter),
                        extrinsicFee = token.formatBalance(fee),
                        extrinsicFeeFiat = token.formatFiatOrEmpty(token.calcFiat(fee), numbersFormatter),
                    ),
                    bondState = calcBondState(token).copy(
                        isBond = bond,
                        shouldTransactionReminderInsufficientWarningBeShown = warning,
                    ),
                    referralInvitationsCardState = state.referralInvitationsCardState.copy(
                        invitationsCount = available,
                        title = resourceManager.getString(
                            if (available > 0) R.string.referral_invitaion_link_title
                            else R.string.referral_no_available_invitations
                        ),
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (reviews.isCurrent(edit)) onProgramUnavailable(error)
            }
        }
    }

    private fun calcInvitationsCount() = fundedInvitations(referrerBalance, setReferrerFee)

    private fun calcInvitationsAmount(count: Int): BigDecimal =
        setReferrerFee.multiply(count.toBigDecimal())

    private fun calcInvitationsAmount(feeToken: Token, count: Int): String {
        val amount = calcInvitationsAmount(count)
        return feeToken.printAmountWithFee(amount, numbersFormatter)
    }

    private fun Token.formatBalance(balance: BigDecimal): String =
        printBalance(balance, numbersFormatter)

    /** "0.07 XOR ($0.01)", or just "0.07 XOR" while the token has no fiat price, never "(0)". */
    private fun Token.printAmountWithFee(
        amount: BigDecimal,
        numbersFormatter: NumbersFormatter
    ): String {
        val balance = printBalance(amount, numbersFormatter)
        val fiat = this.calcFiat(amount) ?: return balance
        return "$balance (${this.formatFiat(fiat, numbersFormatter)})"
    }

    private fun calcBondState(feeToken: Token): ReferralBondState {
        return ReferralBondState(
            balance = feeToken.formatBalance(xorBalance),
            invitationsCount = bondInvitationsCount,
            invitationsAmount = calcInvitationsAmount(feeToken, bondInvitationsCount)
        )
    }

    fun toggleReferralsCard() {
        referralsState = referralsState.copy(isExpanded = referralsState.isExpanded.not())
    }

    private fun toggleToolbarTitle(route: String) {
        _toolbarState.value?.let {
            _toolbarState.value = it.copy(
                basic = it.basic.copy(
                    title = when (route) {
                        BOND_XOR -> R.string.referral_add_invitations_title
                        UNBOND_XOR -> R.string.wallet_unbonded
                        REFERRER_INPUT -> R.string.referral_enter_link_title
                        REFERRER_FILLED -> R.string.referral_your_referrer
                        else -> R.string.referral_toolbar_title
                    },
                ),
            )
        }
    }

    fun onReferrerInputChange(textValue: TextFieldValue) {
        if (editor != REFERRER_INPUT) return
        val state = _referralScreenState.value
        _referralScreenState.value = state.copy(
            referrerInputState = state.referrerInputState.copy(value = textValue),
            action = null,
            common = state.common.copy(activate = false),
        )
        refreshReview(REFERRER_INPUT)
    }

    fun openReferrerInput() {
        editor = REFERRER_INPUT
        onReferrerInputChange(TextFieldValue())
    }

    fun openBond() {
        editor = BOND_XOR
        changeCount(BOND_XOR, 1)
    }

    override fun onNavIcon() {
        when (currentDestination) {
            "", REFERRAL_PROGRAM, WELCOME_PAGE -> {
                router.popBackStack()
            }

            else -> {
                super.onBackPressed()
            }
        }
    }

    override fun onBackPressed() {
        onNavIcon()
    }

    fun openUnbond() {
        editor = UNBOND_XOR
        changeCount(UNBOND_XOR, 1)
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        if (editor != null && editor != curDest) {
            editor = null
            invalidateReview()
        }
        toggleToolbarTitle(curDest)
    }
}
