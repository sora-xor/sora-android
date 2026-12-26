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

package jp.co.soramitsu.feature_assets_impl.presentation.screens.receiverequest

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.AccountAvatarGenerator
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.io.FileManager
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.QrCodeGenerator
import jp.co.soramitsu.common.util.QrException
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveTokenByQrScreenState
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat.exactInput
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat.transactionBalance
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat.transactionFiat
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.domain.QrCodeInteractor
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.emptySearchTokenFilter
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.RequestTokenConfirmScreenState
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.RequestTokenScreenState
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class QRCodeFlowViewModel @Inject constructor(
    private val interactor: AssetsInteractor,
    private val qrCodeInteractor: QrCodeInteractor,
    private val coroutineManager: CoroutineManager,
    private val qrCodeGenerator: QrCodeGenerator,
    private val avatarGenerator: AccountAvatarGenerator,
    private val clipboardManager: BasicClipboardManager,
    private val numbersFormatter: NumbersFormatter,
    private val resourceManager: ResourceManager,
    private val fileManager: FileManager,
    private val walletRouter: WalletRouter,
) : BaseViewModel() {

    private var currentTokenId: String? = null
    private var accountLoad: Job? = null
    private var selectedAccount: SoraAccount? = null
    private var confirmationDraft: AssetAmountInputState? = null
    private var rebindConfirmation = false
    private var receiveLoad: Job? = null
    private var scanLoad: Job? = null
    private var confirmationLoad: Job? = null
    private var requestLoad: Job? = null

    private val _shareQrCodeLiveData = SingleLiveEvent<Pair<Uri, String>>()
    val shareQrCodeEvent: LiveData<Pair<Uri, String>> = _shareQrCodeLiveData

    private val _receiveTokenByQrScreenState = MutableStateFlow(
        ReceiveTokenByQrScreenState(
            screenStatus = ScreenStatus.LOADING,
            untransformedQrBitmap = null,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null
        )
    )
    val receiveTokenByQrScreenState = _receiveTokenByQrScreenState.asStateFlow()

    private val _requestTokenScreenState = MutableStateFlow(
        RequestTokenScreenState(
            screenStatus = ScreenStatus.LOADING,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null,
            assetAmountInputState = null,
        )
    )
    val requestTokenScreenState = _requestTokenScreenState.asStateFlow()

    private val _selectTokenScreenState = MutableStateFlow(emptySearchTokenFilter)
    val selectTokenScreenState = _selectTokenScreenState.asStateFlow()

    private val _requestTokenConfirmScreenState = MutableStateFlow(
        RequestTokenConfirmScreenState(
            screenStatus = ScreenStatus.LOADING,
            untransformedQrBitmap = null,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null,
            assetAmountInputState = null
        )
    )
    val requestTokenConfirmScreenState = _requestTokenConfirmScreenState.asStateFlow()

    private fun observeAccount() {
        accountLoad?.cancel()
        resetWallet(ScreenStatus.LOADING)
        accountLoad = viewModelScope.launch {
            interactor.flowCurSoraAccount()
                .onStart { emit(interactor.getCurSoraAccount()) }
                .distinctUntilChanged()
                .flowOn(coroutineManager.io)
                .catch { error ->
                    resetWallet(ScreenStatus.ERROR)
                    onError(error)
                }
                .collect { account ->
                    if (selectedAccount != null) resetWallet(ScreenStatus.LOADING)
                    selectedAccount = account
                    loadReceiveByQrCodeScreenData(account)
                    loadRequestByQrCodeScreenData(account)
                }
        }
    }

    /** Invalidate every copy/share target before starting any work for the next wallet. */
    private fun resetWallet(status: ScreenStatus) {
        receiveLoad?.cancel()
        scanLoad?.cancel()
        requestLoad?.cancel()
        confirmationLoad?.cancel()
        selectedAccount = null
        rebindConfirmation = confirmationDraft != null
        _receiveTokenByQrScreenState.value = ReceiveTokenByQrScreenState(status, null, null, null, null)
        _requestTokenConfirmScreenState.value = RequestTokenConfirmScreenState(status, null, null, null, null, null)
        val draft = _requestTokenScreenState.value.assetAmountInputState?.copy(enabled = false, balance = "")
        _requestTokenScreenState.value = RequestTokenScreenState(status, null, null, null, draft)
    }

    private fun loadRequestByQrCodeScreenData(account: SoraAccount) {
        // A failed asset stream has completed. Retry and token selection need a fresh collector.
        requestLoad?.cancel()
        _requestTokenScreenState.update { it.copy(screenStatus = ScreenStatus.LOADING) }
        requestLoad = viewModelScope.launch {
            interactor.subscribeAssetsActiveOfCurAccount()
                .flowOn(coroutineManager.io)
                .catch { error ->
                    onError(error)
                    emit(emptyList())
                }
                .collectLatest { assets -> showRequestAssets(account, assets) }
        }
    }

    private suspend fun showRequestAssets(account: SoraAccount, assets: List<Asset>) {
        // A retry on the confirmation page must still refer to the original request.
        val draft = confirmationDraft.takeIf { rebindConfirmation }
        val wanted = draft?.token?.id ?: currentTokenId
        val selected = assets.find { it.token.id == wanted }
        val asset = selected ?: assets.firstOrNull()
        if (asset == null) {
            clearRequest()
            return
        }
        try {
            val (avatar, balance) = withContext(coroutineManager.io) {
                val avatar = avatarGenerator.createAvatar(account.substrateAddress, AVATAR_SIZE_IN_DP)
                avatar to transactionBalance(asset, numbersFormatter, DEFAULT_TOKEN_PRINT_PRECISION)
            }
            currentCoroutineContext().ensureActive()
            // Keep the initial choice through balance reordering. A fallback when the
            // token disappears must never inherit an amount for the unavailable token.
            currentTokenId = asset.token.id
            val prior = draft?.takeIf { selected != null }
                ?: _requestTokenScreenState.value.assetAmountInputState
                    ?.takeIf { selected != null || it.token.id == asset.token.id }
            val input = AssetAmountInputState(
                token = asset.token,
                balance = balance,
                amountFiat = "",
                enabled = true,
            )
            _requestTokenScreenState.value = RequestTokenScreenState(
                untransformedUserName = account.accountName,
                untransformedAvatarDrawable = avatar,
                untransformedUserAddress = account.substrateAddress,
                assetAmountInputState = input.withRequestAmount(prior?.amount),
                screenStatus = ScreenStatus.READY_TO_RENDER,
            )
            if (draft != null && rebindConfirmation) {
                // A fallback selection must never silently replace the confirmed token.
                val inputNow = _requestTokenScreenState.value.assetAmountInputState
                if (selected != null && inputNow != null && !inputNow.error) {
                    loadRequestConfirmScreenData()
                } else {
                    _requestTokenConfirmScreenState.value = _requestTokenConfirmScreenState.value.copy(
                        screenStatus = ScreenStatus.ERROR,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            onError(error)
            clearRequest()
        }
    }

    private fun clearRequest() {
        if (rebindConfirmation) {
            _requestTokenConfirmScreenState.value = _requestTokenConfirmScreenState.value.copy(screenStatus = ScreenStatus.ERROR)
        }
        _requestTokenScreenState.value = RequestTokenScreenState(ScreenStatus.ERROR, null, null, null, null)
    }

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.SmallCentered(),
            basic = BasicToolbarState(
                title = R.string.qr_code,
                navIcon = jp.co.soramitsu.ui_core.R.drawable.ic_cross,
            ),
        )
        observeAccount()
    }

    override fun startScreen(): String = QRCodeFlowRoute.MainScreen.route

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.copy(
            basic = toolbarState.value!!.basic.copy(
                searchValue = value
            )
        )

        _selectTokenScreenState.value = _selectTokenScreenState.value.copy(
            filter = value,
        )
    }

    override fun onCurrentDestinationChanged(curDest: String) {
        if (curDest == QRCodeFlowRoute.MainScreen.route) {
            confirmationLoad?.cancel()
            confirmationDraft = null
            rebindConfirmation = false
        }
        _toolbarState.value?.let { state ->
            _toolbarState.value = state.copy(
                type = SoramitsuToolbarType.SmallCentered(),
                basic = state.basic.copy(
                    title = when (curDest) {
                        QRCodeFlowRoute.MainScreen.route -> R.string.receive_tokens
                        QRCodeFlowRoute.SelectToken.route -> R.string.choose_token
                        QRCodeFlowRoute.ConfirmRequestByQRCode.route -> R.string.receive_request_title
                        else -> ""
                    },
                    searchEnabled = curDest == QRCodeFlowRoute.SelectToken.route,
                    searchValue = if (curDest == QRCodeFlowRoute.SelectToken.route) _selectTokenScreenState.value.filter else "",
                )
            )
        }
    }

    fun onUserAddressClickInReceiveScreen(displayed: String): Boolean =
        copyAddress(displayed, _receiveTokenByQrScreenState.value.copyableAddress)

    fun onUserAddressClickInRequestScreen(displayed: String): Boolean =
        copyAddress(displayed, _requestTokenScreenState.value.takeIf {
            it.screenStatus == ScreenStatus.READY_TO_RENDER
        }?.untransformedUserAddress)

    // The tapped row may have been drawn just before a wallet change. Never copy the new wallet's
    // address for an old tap, or show a success check if the clipboard rejected the write.
    private fun copyAddress(displayed: String, current: String?): Boolean {
        if (displayed.isBlank() || displayed != current || displayed != selectedAccount?.substrateAddress) return false
        return try {
            clipboardManager.addToClipboard(displayed)
            true
        } catch (error: RuntimeException) {
            onError(error)
            false
        }
    }

    fun onShareQrCodeInReceiveScreen() =
        with(_receiveTokenByQrScreenState.value) {
            // The state now lives in common_wallet: read its values once, so they are checked.
            val qrBitmap = untransformedQrBitmap
            val userAddress = untransformedUserAddress
            if (screenStatus != ScreenStatus.READY_TO_RENDER || qrBitmap == null || userAddress.isNullOrBlank())
                return@with

            shareQrCode(qrBitmap, resourceManager.getString(R.string.xor), userAddress)
        }

    fun onReceiveQRCodeScanUriResult(qrCodeDecodingResult: String): Job {
        scanLoad?.cancel()
        val walletId = selectedAccount?.substrateAddress
        return viewModelScope.launch {
            try {
                val (address, tokenId, amount) = withContext(coroutineManager.io) {
                    // The scanner shortcut can return before the account stream's first value.
                    val owner = walletId ?: interactor.getCurSoraAccount().substrateAddress
                    val request = qrCodeInteractor.processQrResult(qrCodeDecodingResult)
                    currentCoroutineContext().ensureActive()
                    // Selection may already have changed while its flow is catching up.
                    if (interactor.getCurSoraAccount().substrateAddress == owner) request else null
                } ?: return@launch
                currentCoroutineContext().ensureActive()
                walletRouter.showValTransferAmount(
                    recipientId = address,
                    assetId = tokenId,
                    initSendAmount = amount
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (error is QrException) handleError(error) else onError(error)
            }
        }.also { scanLoad = it }
    }

    fun onLoadReceiveScreenDataAgainClick() {
        observeAccount()
    }

    private fun AssetAmountInputState.withRequestAmount(value: BigDecimal?): AssetAmountInputState {
        // Never round a request to fit a different token. Keep blank, amount-free requests valid.
        val negative = value != null && value.signum() < 0
        // The amount editor emits zero when its last digit is deleted. A zero request has no amount.
        val draft = value?.takeUnless { it.signum() == 0 }
        val exact = exactInput(draft, token.precision)
        val incompatible = draft != null && exact == null
        return copy(
            // Keep a rejected draft editable. Only a validated amount may reach confirmation.
            // Keep a typed zero too: replacing it with null makes the editor rewrite "0." as "0".
            amount = exact ?: draft ?: value,
            amountFiat = if (negative) "" else transactionFiat(token, exact, numbersFormatter),
            error = negative || incompatible,
            errorHint = when {
                negative -> resourceManager.getString(R.string.portfolio_positive_amount)
                incompatible -> resourceManager.getString(R.string.hashi_bridge_error_decimals).format(token.precision)
                else -> ""
            },
        )
    }

    fun onRequestAmountChange(amount: BigDecimal) {
        _requestTokenScreenState.update { screen ->
            screen.copy(assetAmountInputState = screen.assetAmountInputState?.withRequestAmount(amount))
        }
    }

    fun onLoadRequestScreenDataClick() {
        val account = selectedAccount ?: return observeAccount()
        loadRequestByQrCodeScreenData(account)
    }

    fun onSelectToken(tokenId: String) {
        val request = _requestTokenScreenState.value
        if (currentTokenId == tokenId && request.screenStatus == ScreenStatus.READY_TO_RENDER &&
            request.assetAmountInputState?.token?.id == tokenId
        ) return
        currentTokenId = tokenId
        onLoadRequestScreenDataClick()
    }

    fun onUserAddressClickInRequestConfirmScreen(displayed: String): Boolean =
        copyAddress(displayed, _requestTokenConfirmScreenState.value.receiveState.copyableAddress)

    fun onShareQrCodeInRequestConfirmScreen() =
        with(_requestTokenConfirmScreenState.value) {
            if (screenStatus != ScreenStatus.READY_TO_RENDER ||
                untransformedQrBitmap == null ||
                untransformedUserAddress.isNullOrBlank() ||
                assetAmountInputState == null
            )
                return@with

            // Share the same snapshot and decimal representation as the generated QR.
            val symbol = assetAmountInputState.token.symbol
            val requested = assetAmountInputState.amount?.let { "${it.toPlainString()} $symbol" } ?: symbol
            shareQrCode(untransformedQrBitmap, requested, untransformedUserAddress)
        }

    private fun shareQrCode(bitmap: Bitmap, requested: String, address: String) {
        val uri = try {
            fileManager.writeExternalCacheBitmap(
                bitmap = bitmap,
                fileName = QR_CODE_FILE_NAME,
                format = Bitmap.CompressFormat.PNG,
                quality = 100
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onError(error)
            return
        }
        _shareQrCodeLiveData.value = uri to generateMessageForUser(requested, address)
    }

    fun onLoadRequestConfirmScreenDataAgainClick() {
        if (rebindConfirmation) onLoadRequestScreenDataClick() else loadRequestConfirmScreenData()
    }

    private fun generateMessageForUser(
        requested: String,
        userAddress: String
    ) = resourceManager.getString(R.string.wallet_qr_share_message_empty_template_v2)
        .format(
            requested,
            WalletNetworkDirectory.current.info(WalletNetworkId.SORA2).name,
            userAddress
        )

    private fun loadReceiveByQrCodeScreenData(account: SoraAccount) {
        receiveLoad?.cancel()
        _receiveTokenByQrScreenState.value = ReceiveTokenByQrScreenState(
            ScreenStatus.LOADING, null, null, null, null,
        )
        receiveLoad = viewModelScope.launch(coroutineManager.io) {
            var verifiedAddress: String? = null
            try {
                // Derive the key from this exact address, never a second active-wallet lookup.
                val userPublicKey = account.substrateAddress.toAccountId().toHexString(true)
                verifiedAddress = account.substrateAddress
                val qrInput = qrCodeInteractor.createQrInput(
                    userAddress = account.substrateAddress,
                    userPublicKey = userPublicKey,
                    userName = account.accountName,
                )
                val bitmap = qrCodeGenerator.generateQrBitmap(qrInput)
                val state = ReceiveTokenByQrScreenState(
                    screenStatus = ScreenStatus.READY_TO_RENDER,
                    untransformedUserName = account.accountName,
                    untransformedAvatarDrawable = avatarGenerator.createAvatar(account.substrateAddress, AVATAR_SIZE_IN_DP),
                    untransformedUserAddress = account.substrateAddress,
                    untransformedQrBitmap = bitmap,
                )
                withContext(coroutineManager.main) { _receiveTokenByQrScreenState.value = state }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(coroutineManager.main) {
                    onError(error)
                    _receiveTokenByQrScreenState.value = _receiveTokenByQrScreenState.value.copy(
                        screenStatus = ScreenStatus.ERROR,
                        untransformedUserName = account.accountName,
                        untransformedUserAddress = verifiedAddress,
                    )
                }
            }
        }
    }

    private fun loadRequestConfirmScreenData() {
        confirmationLoad?.cancel()
        confirmationDraft = null
        rebindConfirmation = false
        val request = _requestTokenScreenState.value
        _requestTokenConfirmScreenState.value = RequestTokenConfirmScreenState(
            ScreenStatus.LOADING, null, null, null, null, null,
        )
        if (!request.isCreateQRRequestEnabled ||
            request.untransformedUserName == null || request.untransformedUserAddress == null ||
            request.assetAmountInputState == null
        ) {
            _requestTokenConfirmScreenState.value = _requestTokenConfirmScreenState.value.copy(
                screenStatus = ScreenStatus.ERROR,
            )
            return
        }
        // Zero stays in the editor only. The request itself has no amount.
        val requested = request.assetAmountInputState.let { input ->
            if (input.amount?.signum() == 0) input.copy(amount = null) else input
        }
        confirmationDraft = requested
        confirmationLoad = viewModelScope.launch(coroutineManager.io) {
            var verifiedAddress: String? = null
            try {
                val userPublicKey = request.untransformedUserAddress.toAccountId().toHexString(true)
                verifiedAddress = request.untransformedUserAddress
                val bitmap = qrCodeGenerator.generateQrBitmap(
                    qrCodeInteractor.createQrInput(
                        userAddress = request.untransformedUserAddress,
                        userPublicKey = userPublicKey,
                        userName = request.untransformedUserName,
                        tokenId = requested.token.id,
                        amount = requested.amount?.toPlainString(),
                    )
                )
                val state = RequestTokenConfirmScreenState(
                    screenStatus = ScreenStatus.READY_TO_RENDER,
                    untransformedQrBitmap = bitmap,
                    untransformedUserName = request.untransformedUserName,
                    untransformedAvatarDrawable = request.untransformedAvatarDrawable,
                    untransformedUserAddress = request.untransformedUserAddress,
                    assetAmountInputState = requested.copy(enabled = false, readOnly = true),
                )
                withContext(coroutineManager.main) { _requestTokenConfirmScreenState.value = state }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withContext(coroutineManager.main) {
                    onError(error)
                    _requestTokenConfirmScreenState.value = _requestTokenConfirmScreenState.value.copy(
                        screenStatus = ScreenStatus.ERROR,
                        untransformedUserName = request.untransformedUserName,
                        untransformedUserAddress = verifiedAddress,
                    )
                }
            }
        }
    }

    private fun handleError(throwable: Throwable) {
        if (throwable !is QrException)
            throw throwable

        when (throwable.kind) {
            QrException.Kind.USER_NOT_FOUND ->
                alertDialogLiveData.value =
                    resourceManager.getString(R.string.status_error) to resourceManager.getString(
                        R.string.invoice_scan_error_user_not_found
                    )

            QrException.Kind.SENDING_TO_MYSELF ->
                alertDialogLiveData.value =
                    resourceManager.getString(R.string.status_error) to resourceManager.getString(
                        R.string.invoice_scan_error_match
                    )

            QrException.Kind.DECODE_ERROR ->
                alertDialogLiveData.value =
                    resourceManager.getString(R.string.status_error) to resourceManager.getString(
                        R.string.invoice_scan_error_no_info
                    )
        }
    }

    private companion object {
        const val AVATAR_SIZE_IN_DP = 32
        const val DEFAULT_TOKEN_PRINT_PRECISION = 3
        const val QR_CODE_FILE_NAME = "qrcodefile.png"
    }
}
