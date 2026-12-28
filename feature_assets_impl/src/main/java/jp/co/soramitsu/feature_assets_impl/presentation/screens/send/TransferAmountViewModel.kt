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

package jp.co.soramitsu.feature_assets_impl.presentation.screens.send

import androidx.lifecycle.LiveData
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.isZero
import jp.co.soramitsu.androidfoundation.format.nullZero
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.fragment.trigger
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.AccountAvatarGenerator
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.domain.ResponseCode
import jp.co.soramitsu.common.domain.SoraException
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.domain.lockedFree
import jp.co.soramitsu.common.domain.payableAsFee
import jp.co.soramitsu.common.domain.subtractFee
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.SendSound
import jp.co.soramitsu.common.presentation.compose.components.initNoToolbar
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.transaction.TransactionOutcomeTexts
import jp.co.soramitsu.common.presentation.transaction.TransactionResultBadge
import jp.co.soramitsu.common.presentation.transaction.badge
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.ext.truncateUserAddress
import jp.co.soramitsu.common.util.QrException
import jp.co.soramitsu.common.view.ViewHelper
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusModel
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusStep
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworkRules
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworks
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientActions
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientModel
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientNotice
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRules
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendReviewNetwork
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.common_wallet.presentation.compose.util.PolkaswapFormulas
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.domain.QrCodeInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_assets_impl.presentation.states.SendState
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class Sora2TransferFeePreviewRequest(
    val revision: Long,
    val walletId: String,
    val recipientId: String,
    val tokenId: String,
    val precision: Int,
    val amount: BigDecimal,
) {
    fun matches(
        currentRevision: Long,
        currentWalletId: String?,
        currentRecipientId: String,
        currentTokenId: String?,
        currentPrecision: Int?,
        currentAmount: BigDecimal?,
    ): Boolean =
        revision == currentRevision &&
            walletId == currentWalletId &&
            recipientId == currentRecipientId &&
            tokenId == currentTokenId &&
            precision == currentPrecision &&
            currentAmount?.compareTo(amount) == 0
}

class TransferAmountViewModel @AssistedInject constructor(
    private val interactor: AssetsInteractor,
    private val walletRouter: WalletRouter,
    private val assetsRouter: AssetsRouter,
    private val numbersFormatter: NumbersFormatter,
    private val clipboardManager: BasicClipboardManager,
    private val resourceManager: ResourceManager,
    avatarGenerator: AccountAvatarGenerator,
    private val recipientBook: SendRecipientBook,
    private val qrCodeInteractor: QrCodeInteractor,
    private val otherNetworks: OtherNetworkSends,
    private val sendSound: SendSound,
    @Assisted("recipientId") initialRecipientId: String,
    @Assisted("assetId") private val assetId: String,
    @Assisted("initAmount") initialSendAmount: String?,
    /** Opened by the home's Send: the form offers every network the wallet can send on. */
    @Assisted private val anyNetwork: Boolean,
) : BaseViewModel() {

    @AssistedFactory
    interface TransferAmountViewModelFactory {
        fun create(
            @Assisted("recipientId") recipientId: String,
            @Assisted("assetId") assetId: String,
            @Assisted("initAmount") initialSendAmount: String?,
            anyNetwork: Boolean,
        ): TransferAmountViewModel
    }

    private val _transactionSuccessEvent = SingleLiveEvent<TransactionResultBadge>()

    /** A pending transfer opens its tracked transaction page with a submission receipt. */
    val transactionSuccessEvent: LiveData<TransactionResultBadge> = _transactionSuccessEvent

    // A repeated amount must still emit so it can refresh or retry its fee quote.
    private val enteredFlow = MutableStateFlow(0L to BigDecimal.ZERO)

    private var curAsset: Asset? = null
    private var feeAsset: Asset? = null
    private var fee: BigDecimal? = null
    private var feeRequest: Sora2TransferFeePreviewRequest? = null

    // Keep the latest review scale through temporary gaps in the catalog.
    private var quotePrecision: Int? = null

    /**
     * What a transfer of this token costs, read before anyone is chosen. It is shown and it keeps
     * the fee out of "100 %"; no check ever uses it.
     */
    private var feeEstimate: BigDecimal? = null
    private var recipientId: String = ""
    private var paymentRequest: Job? = null
    private var balanceLoad: Job? = null

    /** The current draft while the token is loading, initially the amount from the request. */
    private var amountToStart: BigDecimal? = initialSendAmount?.toBigDecimalOrNull()
    private var currentWalletId: String? = null
    private var feeReviewRevision = 0L
    private val assetsList = mutableListOf<Asset>()
    private var curTokenId: String = assetId
    private var xorReminder: Job? = null

    /**
     * The transfer of this screen that reached the network. From then on this screen sends
     * nothing more. Its receipt offers Details and a pending transfer opens its tracked page.
     * Confirm stays off throughout. A second tap would otherwise sign a second transfer, and
     * the duplicate question only covers a transfer that is still waiting.
     */
    private var sentTxHash: String? = null

    /**
     * A tapped Confirm is on its way and reports its own result. Set before the coroutine starts,
     * so a second tap is ignored whatever the button shows at that moment (it stays clickable
     * while its progress mark fades in). Without this a second tap started a second coroutine;
     * the duplicate guard stopped it from signing, but it cleared the progress mark and asked
     * "send again anyway?" about a transfer sent a moment ago.
     */
    private var confirmInFlight = false
    private var pendingDuplicate: Any? = null

    private val _sendState = MutableStateFlow(SendState())
    internal val sendState = _sendState.asStateFlow()

    private val recipientModel = SendRecipientModel(
        avatar = { avatarGenerator.createAvatar(it, SendRecipientModel.AVATAR_SIZE_DP) },
        onRecipient = ::onRecipient,
        onRequest = ::onPaymentRequest,
    )

    /** The recipient part of the form: its field, the people under it, and who was chosen. */
    val recipient = recipientModel.state

    private val _network = MutableStateFlow(WalletNetworkId.SORA2)

    /** Where the form sends: SORA2 here, any other network in that network's own send. */
    val network = _network.asStateFlow()

    private val _networks = MutableStateFlow<SendNetworks?>(null)

    /** The form's pills; null where the caller fixed the network, or there is only one. */
    val networks = _networks.asStateFlow()

    private val _reviewNetwork = MutableStateFlow<SendReviewNetwork?>(null)

    /** The review's network row; null while the wallet has only the one. */
    val reviewNetwork = _reviewNetwork.asStateFlow()

    private var choices = emptyList<WalletNetworkChoice>()
    private var otherSend: OtherNetworkSend? = null
    private var suggestedFor: String? = null
    private var recipientSuggestions: Job? = null

    override fun startScreen(): String = SendRoutes.start

    init {
        _toolbarState.value = initSmallTitle2(
            title = R.string.common_send,
        )
        recipientModel.start(recipientRules())
        if (initialRecipientId.isNotEmpty()) recipientModel.accept(initialRecipientId)
        openStartNetwork()
        // Every collector below handles a failure of its own work: an exception that leaves
        // viewModelScope uncaught would end the app in the middle of a transfer.
        viewModelScope.launch {
            interactor.flowCurSoraAccount()
                .catch { onError(it) }
                .collect { account ->
                    val firstWallet = currentWalletId == null
                    val walletChanged = currentWalletId != account.substrateAddress
                    if (walletChanged) {
                        currentWalletId = account.substrateAddress
                        if (_sendState.value.status != null) {
                            _sendState.value = _sendState.value.copy(status = null)
                            updateToolbar()
                        }
                        if (firstWallet) {
                            // The account flow supersedes an initial fallback lookup.
                            invalidateFeeReview(clearEstimate = true)
                            if (feeAsset != null || curAsset != null) observeBalances()
                        } else {
                            // A different wallet must supply both balances before quoting.
                            observeBalances(walletChanged = true)
                        }
                    }
                    recipientModel.update(recipientRules())
                    suggestRecipients(account.substrateAddress)
                }
        }
        viewModelScope.launch {
            otherNetworks.networks
                .catch { onBackgroundError(it) }
                .collectLatest { known ->
                    choices = known
                    showNetworks()
                    recipientModel.update(recipientRules())
                }
        }
        viewModelScope.launch {
            otherNetworks.current.catch { onBackgroundError(it) }.collect(::followOtherSend)
        }
        observeBalances()
        viewModelScope.launch {
            enteredFlow
                .drop(1)
                .debounce(ViewHelper.debounce)
                .collectLatest { (revision, amount) ->
                    // A wallet change or immediate quote may have superseded this edit.
                    if (revision != feeReviewRevision) return@collectLatest
                    guarded {
                        feeAsset?.let { calcTransactionFee(it, amount) }
                        checkEnteredAmount(amount)
                    }
                }
        }
    }

    fun onRetryBalances() {
        if (_sendState.value.balanceLoadFailed) observeBalances()
    }

    private fun clearBalances(failed: Boolean) {
        assetsList.clear()
        feeAsset = null
        _sendState.value = _sendState.value.copy(
            loaded = failed,
            balanceLoadFailed = failed,
            feeBalanceKnown = false,
        )
        // Preserve the draft, but invalidate the amount, fee and review until fresh balances arrive.
        updateCurAsset()
    }

    private fun observeBalances(walletChanged: Boolean = false) {
        balanceLoad?.cancel()
        clearBalances(failed = false)
        balanceLoad = viewModelScope.launch {
            var requireNewQuote = walletChanged
            try {
                // A held token that Polkaswap does not list can still be sent from its page.
                combine(
                    interactor.subscribeAssetsActiveOfCurAccount(),
                    interactor.subscribeAssetsNotListedOfCurAccount(),
                ) { active, notListed -> active + notListed }.collectLatest { list ->
                    currentCoroutineContext().ensureActive()
                    assetsList.clear()
                    assetsList.addAll(list)
                    // Make XOR available to edits before the initial fee request suspends.
                    val xor = list.find { it.token.id == SubstrateOptionsProvider.feeAssetId }
                    feeAsset = xor
                    _sendState.value = _sendState.value.copy(loaded = true, feeBalanceKnown = xor != null)
                    updateCurAsset()
                    if (curAsset == null) return@collectLatest
                    if (xor == null) {
                        invalidateFeeReview(clearEstimate = true)
                        return@collectLatest
                    }
                    // A changed scale can change the signed integer even with identical text.
                    val precisionChanged = quotePrecision?.let { it != curAsset?.token?.precision } == true
                    if (precisionChanged) {
                        invalidateFeeReview(clearEstimate = true)
                        // A later balance update at this scale must not cancel the next edit.
                        quotePrecision = curAsset?.token?.precision
                    }
                    if ((requireNewQuote || precisionChanged) && recipientId.isNotEmpty()) {
                        // Ask for an explicit retry before using another wallet or token scale.
                        _sendState.value = _sendState.value.copy(
                            feeLoading = false,
                            feeUnavailable = NetworkFeeUnavailable.OTHER,
                        )
                    } else if (fee == null && _sendState.value.feeUnavailable == null &&
                        (recipientId.isNotEmpty() || feeEstimate == null)
                    ) {
                        calcTransactionFee(xor, _sendState.value.input?.amount.orZero())
                    }
                    requireNewQuote = false
                    currentCoroutineContext().ensureActive()
                    checkEnteredAmount(_sendState.value.input?.amount.orZero())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                clearBalances(failed = true)
                onBackgroundError(error)
            }
        }
    }

    /** Reject a draft that would lose a fraction of a unit on chain. Extra zeroes are safe. */
    private fun AssetAmountInputState.withSendAmount(value: BigDecimal?): AssetAmountInputState {
        val exact = AmountFormat.exactInput(value, token.precision)
        val incompatible = value != null && exact == null
        return copy(
            amount = exact,
            amountFiat = AmountFormat.transactionFiat(token, exact, numbersFormatter),
            error = incompatible,
            errorHint = if (incompatible) {
                resourceManager.getString(R.string.hashi_bridge_error_decimals).format(token.precision)
            } else "",
        )
    }

    private fun updateCurAsset() {
        curAsset = assetsList.find { it.token.id == curTokenId }?.also { asset ->
            val previous = _sendState.value.input
            val input = AssetAmountInputState(
                token = asset.token,
                balance = getAssetBalanceText(asset),
                amountFiat = "",
                enabled = true,
                readOnly = currentDestination == SendRoutes.confirm,
            )
            _sendState.value = _sendState.value.copy(
                input = when {
                    previous == null -> input.withSendAmount(amountToStart)
                    // A balance refresh must not dismiss a precision error before the next edit.
                    previous.error && previous.amount == null && previous.token.id == asset.token.id ->
                        input.copy(error = true, errorHint = previous.errorHint)
                    else -> input.withSendAmount(previous.amount)
                },
                lockedNote = lockedNoteOf(asset),
            )
        }
        if (curAsset == null) {
            // The catalog can briefly be empty during a refresh. Preserve the latest edit,
            // including a cleared field, before the amount input is removed.
            _sendState.value.input?.let { amountToStart = it.amount?.nullZero() }
            invalidateFeeReview(clearEstimate = true)
            _sendState.value = _sendState.value.copy(
                input = null, lockedNote = null, shortOf = null,
            )
        }
        showFigures()
    }

    // ── Recipient ─────────────────────────────────────────────────────────────────────────────

    private fun recipientRules() = SendRecipientRules(
        network = WalletNetworkId.SORA2,
        ownAddress = currentWalletId,
        others = choices.filter { it.network.isLive && it.id != WalletNetworkId.SORA2 }.map { it.id },
        isAddress = recipientBook::isAddress,
    )

    /** Someone was chosen, or ("") the choice was taken back. The fee is of this very transfer, so it is read anew. */
    private fun onRecipient(address: String) {
        if (address == recipientId) return
        recipientId = address
        _sendState.value = _sendState.value.copy(address = address)
        invalidateFeeReview()
        requestFee()
    }

    private fun suggestRecipients(walletId: String) {
        if (suggestedFor == walletId) return
        suggestedFor = walletId
        recipientSuggestions?.cancel()
        recipientModel.suggest(emptyList())
        // An optional contact lookup must never delay applying the next wallet and its balances.
        recipientSuggestions = viewModelScope.launch {
            guarded {
                val rows = recipientBook.suggestions(WalletNetworkId.SORA2, walletId)
                if (isActive && currentWalletId == walletId) recipientModel.suggest(rows)
            }
        }
    }

    /** A SORA2 payment request, scanned or pasted: it also sets the token, and the amount when it has one. */
    private fun onPaymentRequest(text: String) {
        paymentRequest?.cancel()
        val wallet = currentWalletId
        val token = curTokenId
        val edit = enteredFlow.value.first
        paymentRequest = viewModelScope.launch {
            // A lookup may finish after another scan, a manual edit or a wallet switch.
            fun stillRequested() = isActive && _network.value == WalletNetworkId.SORA2 &&
                currentDestination == SendRoutes.start && recipient.value.text.trim() == text &&
                (wallet == null || wallet == currentWalletId) && curTokenId == token

            val (address, tokenId, amount) = try {
                qrCodeInteractor.processQrResult(text)
            } catch (error: CancellationException) {
                throw error
            } catch (error: QrException) {
                if (!stillRequested()) return@launch
                recipientModel.say(
                    when (error.kind) {
                        QrException.Kind.SENDING_TO_MYSELF -> SendRecipientNotice.OwnAddress
                        QrException.Kind.USER_NOT_FOUND -> SendRecipientNotice.NotAnAddress
                        QrException.Kind.DECODE_ERROR -> SendRecipientNotice.UnreadableRequest
                    }
                )
                return@launch
            } catch (error: Exception) {
                if (stillRequested()) onError(error)
                return@launch
            }
            if (!stillRequested()) return@launch
            // A newer edit belongs to the token the user saw. Resolve the recipient only
            // if that token matches, and never replace the new amount with the older draft.
            val edited = enteredFlow.value.first != edit
            if (edited && tokenId != curTokenId) return@launch
            guarded {
                if (tokenId != curTokenId) onTokenChange(tokenId)
                recipientModel.accept(address)
                if (!edited) amount?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }?.let(::amountChanged)
            }
        }
    }

    internal val recipientActions = object : SendRecipientActions {
        override fun onEdit(text: String) = recipientModel.edit(text)
        override fun onPaste(text: String) = recipientModel.paste(text)
        override fun onScan() = Unit
        override fun onLeave() = recipientModel.leave()
        override fun onPick(address: String) = recipientModel.pick(address)
        override fun onClear() = recipientModel.clear()
        override fun onCopy(address: String) = copyAddress()
        override fun onSwitchNetwork(network: WalletNetworkId, text: String) = onNetwork(network, text)
    }

    /** True when the scanner may open for the form in front. */
    fun beginScan(): Boolean =
        if (_network.value == WalletNetworkId.SORA2) recipientId.isEmpty() else otherNetworks.beginScan()

    fun finishScan(value: String?, cameraPermissionDenied: Boolean) {
        when {
            _network.value != WalletNetworkId.SORA2 -> otherNetworks.finishScan(value, cameraPermissionDenied)
            // Never under a review: what it shows is what it sends.
            currentDestination != SendRoutes.start -> Unit
            value != null -> recipientModel.paste(value)
            cameraPermissionDenied -> recipientModel.say(SendRecipientNotice.CameraUnavailable)
        }
    }

    // ── Networks ──────────────────────────────────────────────────────────────────────────────

    private fun openStartNetwork() {
        if (!anyNetwork) return
        choices = otherNetworks.choices()
        val start = SendNetworkRules.start(choices)
        if (start != WalletNetworkId.SORA2 && otherNetworks.open(start)) _network.value = start
        showNetworks()
    }

    private fun showNetworks() {
        _networks.value = if (anyNetwork) SendNetworkRules.pills(choices, _network.value) else null
        _reviewNetwork.value = SendNetworkRules.offered(choices)
            .firstOrNull { it.id == WalletNetworkId.SORA2 }
            ?.let { SendReviewNetwork(it.network.name, it.network.isTestnet) }
    }

    /**
     * The form's pill, or the offer to send on the network a pasted address belongs to ([recipient]
     * is then that text). The amount stays; the token, its balance and the recipient are the other
     * network's. Never while a review or a send is running.
     */
    fun onNetwork(id: WalletNetworkId, recipient: String? = null) {
        val from = _network.value
        if (!anyNetwork || id == from || _sendState.value.inProgress || currentDestination != SendRoutes.start) return
        val open = otherSend
        if (from != WalletNetworkId.SORA2 && open != null && (open.busy || open.step != OtherNetworkSend.Step.FORM)) return
        val amount = if (from == WalletNetworkId.SORA2) _sendState.value.input?.amount else open?.amount
        if (id == WalletNetworkId.SORA2) {
            _network.value = id
            otherNetworks.close()
            startAgain(amount)
            recipient?.let(recipientModel::paste)
        } else {
            if (!otherNetworks.open(id, recipient, amount)) return
            _network.value = id
            recipientModel.clear()
        }
        showNetworks()
        updateToolbar()
    }

    /** SORA2's form as it opens, with the amount that was entered on the other network. */
    private fun startAgain(amount: BigDecimal?) {
        recipientModel.clear()
        if (curTokenId != assetId) onTokenChange(assetId)
        amountChanged(amount.orZero())
        _sendState.value = _sendState.value.copy(
            input = _sendState.value.input?.let { it.copy(amount = it.amount?.nullZero()) },
        )
    }

    private fun followOtherSend(send: OtherNetworkSend?) {
        otherSend = send
        if (_network.value == WalletNetworkId.SORA2) return
        // Closed: it is done, or its wallet or network is gone. There is nothing left to show here.
        if (send == null) _navigationPop.trigger() else updateToolbar()
    }

    override fun onBackPressed() {
        when {
            _sendState.value.status != null -> closeSendStatus()
            otherSendInFront() -> otherNetworks.back()
            else -> super.onBackPressed()
        }
    }

    override fun onNavIcon() {
        if (_sendState.value.status != null) closeSendStatus()
        else if (otherSendInFront()) otherNetworks.back() else super.onNavIcon()
    }

    private fun otherSendInFront() =
        _network.value != WalletNetworkId.SORA2 && otherSend != null && currentDestination == SendRoutes.start

    override fun onCleared() {
        if (_network.value != WalletNetworkId.SORA2) otherNetworks.leave()
        super.onCleared()
    }

    /** What the review says is sent, exactly, and what it costs altogether. */
    private fun showFigures() {
        val asset = curAsset
        val amount = _sendState.value.input?.amount.orZero()
        val total = fee?.takeIf { asset?.token?.id == SubstrateOptionsProvider.feeAssetId }?.let { it + amount }
        val state = _sendState.value
        _sendState.value = state.copy(
            // A balance refresh can change the fiat price without changing the network fee.
            feeFiat = feeAsset?.takeIf { state.fee.isNotBlank() }?.let {
                AmountFormat.transactionFiat(it.token, fee ?: feeEstimate, numbersFormatter)
            }.orEmpty(),
            amountText = asset?.let { AmountFormat.exact(amount, it.token.symbol, numbersFormatter) }.orEmpty(),
            total = asset?.let { total?.let { sum -> AmountFormat.exact(sum, asset.token.symbol, numbersFormatter) } },
        )
    }

    private fun clearXorReminder() {
        xorReminder?.cancel()
        xorReminder = null
        if (_sendState.value.shouldTransactionReminderInsufficientWarningBeShown) {
            _sendState.value = _sendState.value.copy(shouldTransactionReminderInsufficientWarningBeShown = false)
        }
    }

    /** The reminder follows the displayed fee, including the estimate before a recipient is picked. */
    private fun checkXorReminder(networkFee: BigDecimal) {
        val input = _sendState.value.input ?: return
        val amount = input.amount ?: return
        if (input.error || amount.signum() <= 0 || networkFee.signum() <= 0) return
        val change = amount.takeIf { input.token.id == SubstrateOptionsProvider.feeAssetId }
        xorReminder = viewModelScope.launch {
            guarded {
                val low = interactor.isNotEnoughXorLeftAfterTransaction(networkFee, change)
                // Even a non-cancellable lookup must not restore a previous draft's warning.
                currentCoroutineContext().ensureActive()
                _sendState.value = _sendState.value.copy(shouldTransactionReminderInsufficientWarningBeShown = low)
            }
        }
    }

    fun onTokenChange(tokenId: String) {
        if (curTokenId == tokenId && _sendState.value.input?.token?.id == tokenId) return
        invalidateFeeReview(clearEstimate = true)
        quotePrecision = null
        curTokenId = tokenId
        updateCurAsset()
        checkEnteredAmount(_sendState.value.input?.amount.orZero())
        requestFee()
    }

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.copy(
            basic = toolbarState.value!!.basic.copy(
                searchValue = value
            )
        )

        _sendState.value = _sendState.value.copy(
            searchFilter = _sendState.value.searchFilter.copy(
                filter = value,
            ),
        )
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        if (curDest != SendRoutes.confirm) pendingDuplicate = null
        when (currentDestination) {
            SendRoutes.start -> _sendState.value = _sendState.value.copy(
                input = _sendState.value.input?.copy(
                    readOnly = false,
                    amount = _sendState.value.input?.amount?.nullZero()
                ),
            )
            SendRoutes.selectToken -> Unit
            else -> _sendState.value = _sendState.value.copy(
                input = _sendState.value.input?.copy(
                    readOnly = true,
                ),
            )
        }
        updateToolbar()
    }

    private fun updateToolbar() {
        val state = _toolbarState.value ?: return
        val step = otherSend?.step.takeIf { otherSendInFront() }
        _toolbarState.value = when {
            // The result is a transaction page, which has its own Close, as on SORA2.
            _sendState.value.status != null || step == OtherNetworkSend.Step.RESULT -> initNoToolbar()
            step != null -> initSmallTitle2(
                title = if (step == OtherNetworkSend.Step.REVIEW) R.string.confirm_sending else R.string.common_send,
            )
            currentDestination == SendRoutes.start -> initSmallTitle2(title = R.string.common_send)
            currentDestination == SendRoutes.selectToken -> state.copy(
                basic = state.basic.copy(
                    title = R.string.choose_token,
                    searchEnabled = true,
                    searchPlaceholder = R.string.search_token_placeholder,
                    searchValue = _sendState.value.searchFilter.filter,
                )
            )
            else -> initSmallTitle2(title = R.string.confirm_sending)
        }
    }

    /**
     * The balance shown on this screen is what can be sent. When the chain holds part of the
     * free balance back (XOR locked by staking, voting or vesting), say how much.
     */
    private fun lockedNoteOf(asset: Asset): String? {
        val locked = asset.balance.lockedFree
        if (locked <= BigDecimal.ZERO) return null
        return resourceManager.getString(R.string.send_locked_balance_note).format(
            asset.token.printBalance(locked, numbersFormatter, AssetHolder.ROUNDING)
        )
    }

    private fun getAssetBalanceText(asset: Asset) =
        AmountFormat.transactionBalance(asset, numbersFormatter, AssetHolder.ROUNDING)

    private suspend fun calcTransactionFee(feeAsset: Asset, amount: BigDecimal) {
        val token = curAsset?.token ?: return
        // A debounced edit from the previous token can still arrive after switching.
        if (amount.compareTo(_sendState.value.input?.amount.orZero()) != 0) return
        if (recipientId.isEmpty() && feeEstimate != null) {
            // The estimate stands until there is someone to send to: then the exact fee is read.
            _sendState.value = _sendState.value.copy(feeLoading = false)
            return
        }
        val revision = invalidateFeeReview()
        quotePrecision = token.precision
        val walletId = currentWalletId ?: run {
            val account = try {
                interactor.getCurSoraAccount()
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (revision == feeReviewRevision) finishFeePreviewWithError(error)
                return
            }
            if (revision != feeReviewRevision) return
            account.substrateAddress.also { currentWalletId = it }
        }
        val request = Sora2TransferFeePreviewRequest(
            revision = revision,
            walletId = walletId,
            recipientId = recipientId,
            tokenId = token.id,
            precision = token.precision,
            amount = amount,
        )
        val calculatedFee = try {
            interactor.calcTransactionFee(
                // Nobody is chosen yet: the wallet itself stands in, for the estimate only. The
                // fee of a transfer does not depend on whom it goes to.
                request.recipientId.ifEmpty { walletId },
                token,
                amount,
                expectedWalletId = walletId,
            )
        } catch (error: Throwable) {
            // A cancelled collector must stop. A cancelled read in a live collector is retryable.
            currentCoroutineContext().ensureActive()
            if (request.matchesCurrent()) {
                finishFeePreviewWithError(error)
            }
            return
        }
        currentCoroutineContext().ensureActive()
        if (!request.matchesCurrent()) return
        if (calculatedFee == null) {
            finishFeePreviewWithError(
                SoraException.businessError(ResponseCode.FEE_RATE_NOT_AVAILABLE),
            )
            return
        }
        feeEstimate = calculatedFee
        if (request.recipientId.isNotEmpty()) {
            fee = calculatedFee
            feeRequest = request
        }
        _sendState.value = _sendState.value.copy(
            feeLoading = false,
            fee = AmountFormat.exact(calculatedFee, feeAsset.token.symbol, numbersFormatter),
        )
        showFigures()
    }

    /**
     * The fee could not be checked. Review stays off and the screen says why, with Try again.
     * Since 3.9.0 the fee, nonce, runtime and submission go to the reviewed SORA endpoint, not to
     * the node chosen in More > Nodes; when it can't be reached this names that calmly instead of
     * showing the generic "unexpected error" dialog on every amount change. Errors with their own
     * message (business errors) still show it.
     */
    private fun finishFeePreviewWithError(error: Throwable) {
        fee = null
        feeRequest = null
        feeEstimate = null
        _sendState.value = _sendState.value.copy(
            feeLoading = false,
            fee = "",
            feeFiat = "",
            feeUnavailable = NetworkFeeUnavailable.from(error),
            reviewEnabled = false,
            total = null,
        )
        // An estimate nobody asked for is not worth a dialog; the form's own line says it.
        if (recipientId.isNotEmpty() && error is SoraException && error.kind == SoraException.Kind.BUSINESS) {
            onError(error)
        } else {
            WalletDiagnostics.recordException(error)
        }
    }

    /** Try again on the fee notice: checks the fee for the current token and amount. */
    fun onRetryFee() {
        if (_sendState.value.feeUnavailable?.retryCanHelp != true) return
        invalidateFeeReview(clearEstimate = true)
        requestFee()
    }

    private fun requestFee() {
        val feeAsset = feeAsset ?: return
        val revision = feeReviewRevision
        val amount = _sendState.value.input?.amount.orZero()
        viewModelScope.launch {
            if (revision != feeReviewRevision) return@launch
            guarded {
                calcTransactionFee(feeAsset, amount)
                checkEnteredAmount(amount)
            }
        }
    }

    private fun Sora2TransferFeePreviewRequest.matchesCurrent(): Boolean = matches(
        currentRevision = feeReviewRevision,
        currentWalletId = currentWalletId,
        currentRecipientId = this@TransferAmountViewModel.recipientId,
        currentTokenId = curAsset?.token?.id,
        currentPrecision = curAsset?.token?.precision,
        currentAmount = _sendState.value.input?.amount.orZero(),
    )

    fun copyAddress() {
        if (recipientId.isEmpty()) return
        clipboardManager.addToClipboard(recipientId)
        copiedToast.trigger()
    }

    fun onConfirmClick() = confirmTransfer(confirmedDuplicate = false)

    /** Keeps the confirmed form closed while the transfer runs and until its outcome is known. */
    private fun confirmTransfer(confirmedDuplicate: Boolean) {
        if (sentTxHash != null || confirmInFlight) return
        // Nothing is sent while a Confirm is still running or before the fee review allows it.
        if (_sendState.value.inProgress || !_sendState.value.reviewEnabled) return
        val curAsset = curAsset ?: return
        val amount = _sendState.value.input?.amount ?: return
        val fee = fee ?: return
        val request = feeRequest ?: return
        if (request.recipientId.isEmpty() || !request.matchesCurrent()) {
            invalidateFeeReview(clearEstimate = true)
            return
        }
        val expectedWalletId = request.walletId
        val recipient = request.recipientId
        pendingDuplicate = null
        confirmInFlight = true
        val status = SendStatusModel(
            amount = AmountFormat.exact(amount, curAsset.token.symbol, numbersFormatter),
            symbol = curAsset.token.symbol,
            tokenId = curAsset.token.id,
            tokenIcon = curAsset.token.iconFile,
            recipient = recipient,
            recipientShort = recipient.truncateUserAddress(),
            step = SendStatusStep.PROCESSING,
            startedAtMillis = System.currentTimeMillis(),
        )
        _sendState.value = _sendState.value.copy(inProgress = true, status = status)
        updateToolbar()
        val reviewedRevision = feeReviewRevision
        viewModelScope.launch {
            try {
                sendTransfer(recipient, curAsset, amount, fee, expectedWalletId, confirmedDuplicate, reviewedRevision)
            } finally {
                // The result was shown. A transfer that reached the network keeps Confirm off
                // through sentTxHash; in every other case Confirm may be used again.
                confirmInFlight = false
                val state = _sendState.value
                _sendState.value = state.copy(inProgress = false, status = state.status.takeIf { sentTxHash != null })
                updateToolbar()
            }
        }
    }

    private suspend fun sendTransfer(
        recipientId: String,
        curAsset: Asset,
        amount: BigDecimal,
        fee: BigDecimal,
        expectedWalletId: String,
        confirmedDuplicate: Boolean,
        reviewedRevision: Long,
    ) {
        _sendState.value = _sendState.value.copy(
            inProgress = true
        )
        var outcome: TransactionOutcome? = null
        var notSent: Throwable? = null
        try {
            outcome = interactor.observeTransfer(
                recipientId,
                curAsset.token,
                amount,
                fee,
                expectedWalletId,
                confirmedDuplicate,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: DuplicateWaitingTransactionException) {
            _sendState.value = _sendState.value.copy(inProgress = false)
            // A dialog can outlive the quote. Its answer only authorizes this reviewed draft.
            if (reviewedRevision != feeReviewRevision) return
            val question = Any()
            pendingDuplicate = question
            askBeforeSendingAgain(resourceManager) {
                if (pendingDuplicate === question && reviewedRevision == feeReviewRevision) {
                    confirmTransfer(confirmedDuplicate = true)
                }
            }
            return
        } catch (t: Throwable) {
            notSent = t
        }
        _sendState.value = _sendState.value.copy(inProgress = false)
        // Switching wallets dismisses the status. A late failure must not reprice the new draft.
        val reachedNetwork = outcome is TransactionOutcome.Confirmed || outcome is TransactionOutcome.Waiting
        if (!reachedNetwork && _sendState.value.status == null) return
        when (outcome) {
            is TransactionOutcome.Confirmed,
            is TransactionOutcome.Waiting -> {
                sentTxHash = outcome.txHash
                val state = _sendState.value
                val status = state.status?.takeIf { currentWalletId == expectedWalletId }
                val step = when {
                    outcome is TransactionOutcome.Waiting && outcome.acceptedByNode -> SendStatusStep.CONFIRMING
                    outcome is TransactionOutcome.Waiting -> SendStatusStep.UNKNOWN
                    else -> SendStatusStep.SUCCEEDED
                }
                _sendState.value = state.copy(
                    reviewEnabled = false,
                    status = status?.copy(
                        step = step,
                        succeededAtMillis = if (step == SendStatusStep.SUCCEEDED) System.currentTimeMillis() else null,
                    ),
                )
                if (status != null && step == SendStatusStep.SUCCEEDED) sendSound.play()
                // The journal continues to follow pending transfers in the transaction page.
                if (outcome is TransactionOutcome.Waiting && status != null) {
                    _transactionSuccessEvent.value = outcome.badge()
                    openTransactionPage(outcome.txHash)
                }
            }
            is TransactionOutcome.FailedOnChain -> {
                val text = TransactionOutcomeTexts.describe(resourceManager, outcome)
                alertDialogLiveData.setValue(text.title to text.message)
            }
            is TransactionOutcome.RefusedByNode ->
                showTransactionRefused(resourceManager, outcome)
            null -> {
                val error = checkNotNull(notSent)
                showTransactionNotSent(resourceManager, error)
                when {
                    error.isFeeChanged() && reviewedRevision == feeReviewRevision -> {
                        // Nothing was sent. Leave Processing now, even if the replacement fee takes time.
                        invalidateFeeReview(clearEstimate = true)
                        requestFee()
                    }
                    error.isBalanceNoLongerEnough() -> showCurrentBalance()
                }
            }
        }
    }

    fun openSendStatusDetails() {
        if (_sendState.value.status?.step?.isEnd == true) sentTxHash?.let(::openTransactionPage)
    }

    fun closeSendStatus() {
        if (_sendState.value.status?.step?.hasLeft == true) assetsRouter.popBackStackFragment()
    }

    /**
     * Opens the transaction's page in place of this screen, only while this screen is in front.
     * A result that arrives while the app is in the background, or while the PIN lock is on
     * top, is held and the page opens on the next resume; nothing is navigated before that.
     */
    private fun openTransactionPage(txHash: String) = showWhenInFront {
        // A queued navigation can run after unlocking; a different wallet must not open it.
        _sendState.value.status == null || assetsRouter.showTxResult(txHash, TransactionScreen.SEND)
    }

    /**
     * The last check before the transfer left the phone read the balance from the network, and
     * it no longer covers the amount and the fee, so nothing was sent. The figures on this screen
     * come from the local database and were out of date: an earlier transfer was included in the
     * meantime, or the funds moved from another device. The dialog says so; here the balances
     * are read again, and when they arrive the amount is checked against them (the balance
     * collector does that), which turns Confirm off and names the amount as too high. Without
     * this every further Confirm ended in the same dialog until the amount was edited.
     *
     * The read is not part of the Confirm that just ended: it can take as long as the network
     * takes, and Confirm must not be held back for it.
     */
    private fun showCurrentBalance() {
        viewModelScope.launch {
            try {
                interactor.updateBalanceVisibleAssets()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                // The dialog was shown. A balance that cannot be read now is read again by the
                // app's own refresh; Confirm keeps checking against the network either way.
                WalletDiagnostics.recordException(error)
            }
        }
    }

    private fun Throwable.isFeeChanged(): Boolean = hasMessageInChain(FEE_CHANGED_CODE)

    /** Also when the XOR left for the fee turned out to be locked: the screen reads it again. */
    private fun Throwable.isBalanceNoLongerEnough(): Boolean =
        TransactionOutcomeTexts.BALANCE_NO_LONGER_ENOUGH_CODES.any { hasMessageInChain(it) } ||
            hasMessageInChain(TransactionOutcomeTexts.XOR_FEE_LOCKED_CODE)

    private fun Throwable.hasMessageInChain(code: String): Boolean {
        var current: Throwable? = this
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (current.message == code) return true
            current = current.cause?.takeIf { it !== current }
            depth += 1
        }
        return false
    }

    private fun checkEnteredAmount(amount: BigDecimal) {
        val curAsset = curAsset ?: return
        val input = _sendState.value.input ?: return
        if (amount.compareTo(input.amount.orZero()) != 0) return
        clearXorReminder()
        if (input.amount == null && input.error) {
            _sendState.value = _sendState.value.copy(reviewEnabled = false, shortOf = null)
            return
        }
        val fee = fee
        val feeAsset = feeAsset
        if (fee == null || feeAsset == null) {
            // More than there is can be said without knowing the fee; everything else waits for it.
            showAmountProblem(
                R.string.amount_error_no_funds.takeIf { curAsset.balance.transferable < amount },
                curAsset.token.symbol,
            )
            if (recipientId.isEmpty() && feeAsset != null) feeEstimate?.let(::checkXorReminder)
            return
        }
        when {
            amount.signum() <= 0 -> showAmountProblem(null)

            feeAsset.balance.transferable < fee ->
                showAmountProblem(R.string.error_transaction_fee_title, feeAsset.token.symbol)

            // The fee is taken before the transfer, and the network does not let it come out of
            // frozen XOR even where a transfer could. Without this the amount passed here and
            // the node refused the transaction.
            feeAsset.balance.payableAsFee < fee ->
                showAmountProblem(R.string.send_fee_locked_hint, feeAsset.token.symbol)

            curAsset.balance.transferable < amount ->
                showAmountProblem(R.string.amount_error_no_funds, curAsset.token.symbol)

            (curAsset.token.id == feeAsset.token.id) && (curAsset.balance.transferable < amount + fee) ->
                showAmountProblem(R.string.amount_error_no_funds, curAsset.token.symbol)

            (curAsset.token.id == feeAsset.token.id) && (curAsset.balance.transferable - amount - fee < SubstrateOptionsProvider.existentialDeposit.toBigDecimal()) ->
                showAmountProblem(R.string.wallet_send_existential_warning_message)

            else -> {
                showAmountProblem(null)
                // A balance update after the transfer must not switch Confirm on again.
                _sendState.value = _sendState.value.copy(reviewEnabled = sentTxHash == null)
                if (sentTxHash == null) checkXorReminder(fee)
            }
        }
    }

    /** The amount's own line says the [problem] (none: the balance is back), and Review stays off. */
    private fun showAmountProblem(problem: Int?, shortOf: String? = null) {
        _sendState.value = _sendState.value.copy(
            input = _sendState.value.input?.copy(
                error = problem != null,
                errorHint = problem?.let(resourceManager::getString).orEmpty(),
            ),
            shortOf = shortOf.takeIf { problem != null },
            reviewEnabled = false,
        )
    }

    /** The quote may have changed since the button was drawn. Only navigate on a current review. */
    fun onReviewClick(): Boolean {
        val state = _sendState.value
        val input = state.input ?: return false
        if (input.error) return false
        if (input.amount == null) {
            _sendState.value = state.copy(input = input.copy(amount = BigDecimal.ZERO))
            return false
        }
        if (state.button != SendButton.Review(true)) return false
        showFigures()
        return true
    }

    fun amountChanged(value: BigDecimal) {
        val revision = invalidateFeeReview()
        val input = _sendState.value.input?.withSendAmount(value)
        if (input == null) amountToStart = value.nullZero()
        _sendState.value = _sendState.value.copy(input = input, shortOf = null)
        showFigures()
        enteredFlow.value = revision to input?.amount.orZero()
    }

    fun optionSelected(percent: Int) {
        val fee = fee ?: feeEstimate ?: return
        val curAsset = curAsset ?: return
        var amount = PolkaswapFormulas.calculateAmountByPercentage(
            curAsset.balance.transferable,
            percent.toDouble(),
            curAsset.token.precision
        )
        if (curAsset.token.id == SubstrateOptionsProvider.feeAssetId && amount > BigDecimal.ZERO) {
            amount = subtractFee(amount, curAsset.balance.transferable, fee)
        }
        amountChanged(amount)
    }

    private fun invalidateFeeReview(clearEstimate: Boolean = false): Long {
        clearXorReminder()
        feeReviewRevision += 1L
        fee = null
        feeRequest = null
        if (clearEstimate) feeEstimate = null
        val state = _sendState.value
        _sendState.value = state.copy(
            feeLoading = !state.loaded || (curAsset != null && feeAsset != null),
            fee = if (clearEstimate) "" else state.fee,
            feeFiat = if (clearEstimate) "" else state.feeFiat,
            feeUnavailable = null,
            reviewEnabled = false,
            total = null,
        )
        return feeReviewRevision
    }

    private companion object {
        // requireExactSora2TransferFee: the fee at signing is not the reviewed one.
        const val FEE_CHANGED_CODE = "SORA2_TRANSFER_FEE_CHANGED"
        const val MAX_CAUSE_DEPTH = 16
    }
}
