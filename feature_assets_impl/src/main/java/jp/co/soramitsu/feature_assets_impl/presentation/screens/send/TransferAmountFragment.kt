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

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.fragment.CustomViewModelFactory
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.SoraBaseFragment
import jp.co.soramitsu.common.domain.BottomBarController
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.components.NetworkFeeUnavailableNotice
import jp.co.soramitsu.common.presentation.compose.components.PercentContainer
import jp.co.soramitsu.common.presentation.compose.components.TransactionResultBadgeOverlay
import jp.co.soramitsu.common.presentation.compose.components.WalletErrorMessage
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.ext.runDelayed
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendConfirmScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworks
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientActions
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendScreenNote
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_assets_api.presentation.QrScanPurpose
import jp.co.soramitsu.feature_assets_api.presentation.QrScannerContractFactory
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.TransactionTokenPicker
import jp.co.soramitsu.ui_core.resources.Dimens

@AndroidEntryPoint
class TransferAmountFragment : SoraBaseFragment<TransferAmountViewModel>() {
    override val plainBackground: Boolean = true

    /**
     * Send signs with the selected account. When that account cannot sign on this phone, the
     * screen says so above the form and offers the repair (`SoraBaseFragment`).
     */
    override val explainsReadOnlyAccount: Boolean = true

    @Inject
    lateinit var vmf: TransferAmountViewModel.TransferAmountViewModelFactory

    override val viewModel: TransferAmountViewModel by viewModels {
        CustomViewModelFactory {
            vmf.create(
                requireArguments().getString(ARG_RECIPIENT_ID, ""),
                requireArguments().getString(ARG_TOKEN_ID, ""),
                requireArguments().getString(ARG_INIT_AMOUNT, null),
                requireArguments().getBoolean(ARG_ANY_NETWORK, false),
            )
        }
    }

    @Inject
    lateinit var qrScannerFactory: QrScannerContractFactory

    /** The other networks' sends, shown in this screen's place while their pill is on. */
    @Inject
    lateinit var otherNetworks: OtherNetworkSends

    private lateinit var recipientScanner: ActivityResultLauncher<Unit>

    companion object {
        private const val ARG_TOKEN_ID = "arg_asset_id"
        private const val ARG_RECIPIENT_ID = "arg_recipient_id"
        private const val ARG_INIT_AMOUNT = "arg_initial_amount"
        private const val ARG_ANY_NETWORK = "arg_any_network"

        /** [anyNetwork]: the form offers the networks the wallet can send on; otherwise it sends on SORA2. */
        fun createBundle(
            recipientId: String,
            assetId: String,
            initAmount: String?,
            anyNetwork: Boolean = false,
        ): Bundle {
            return Bundle().apply {
                putString(ARG_RECIPIENT_ID, recipientId)
                putString(ARG_TOKEN_ID, assetId)
                initAmount?.let { putString(ARG_INIT_AMOUNT, it) }
                putBoolean(ARG_ANY_NETWORK, anyNetwork)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recipientScanner = registerForActivityResult(qrScannerFactory.create(QrScanPurpose.RECIPIENT)) { value ->
            val cameraDenied = value == null && context?.let {
                ContextCompat.checkSelfPermission(it, Manifest.permission.CAMERA)
            } == PackageManager.PERMISSION_DENIED
            viewModel.finishScan(value, cameraDenied)
        }
    }

    private fun scanRecipient() {
        if (viewModel.beginScan()) recipientScanner.launch(Unit)
    }

    override fun NavGraphBuilder.content(
        scrollState: ScrollState,
        navController: NavHostController
    ) {
        val onTokenChange: (String) -> Unit = {
            navController.popBackStack()
            viewModel.onTokenChange(it)
        }
        composable(SendRoutes.confirm) {
            val state = viewModel.sendState.collectAsStateWithLifecycle().value
            state.status?.let { status ->
                SendStatusScreen(
                    model = status,
                    onDone = viewModel::closeSendStatus,
                    onDetails = viewModel::openSendStatusDetails,
                    onClose = viewModel::closeSendStatus,
                )
                return@composable
            }
            // A live snapshot may temporarily lose the selected asset or the XOR fee balance.
            // Keep observing it, without showing blank amounts or an unexplained disabled Send.
            if (!state.loaded || state.input == null || !state.feeBalanceKnown) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Dimens.x2)) {
                    when {
                        !state.loaded -> SendScreenNote(stringResource(R.string.send_checking))
                        state.balanceLoadFailed -> BalanceRetry()
                        else -> SendScreenNote(stringResource(R.string.balance_unavailable))
                    }
                    TextButton(onClick = viewModel::onBackPressed) { Text(stringResource(R.string.common_back)) }
                }
                return@composable
            }
            val recipient = viewModel.recipient.collectAsStateWithLifecycle().value.chosen
            val network = viewModel.reviewNetwork.collectAsStateWithLifecycle().value
            SendConfirmScreen(
                address = state.address,
                name = recipient?.name,
                icon = recipient?.avatar,
                onAddressClick = viewModel::copyAddress,
                inputState = state.input,
                amount = state.amountText,
                onConfirmClick = viewModel::onConfirmClick,
                inProgress = state.inProgress,
                feeFiat = state.feeFiat,
                feeAmount = state.fee,
                total = state.total,
                reviewEnabled = state.reviewEnabled,
                scrollState = scrollState,
                network = network,
                notes = {
                    state.feeUnavailable?.takeUnless { state.feeLoading }?.let { reason ->
                        NetworkFeeUnavailableNotice(reason = reason, onRetry = viewModel::onRetryFee)
                    }
                },
            )
        }
        composable(SendRoutes.selectToken) {
            val state = viewModel.sendState.collectAsStateWithLifecycle().value
            TransactionTokenPicker(
                selectedTokenId = state.input?.token?.id,
                onAssetSelect = onTokenChange,
                searchTokenFilter = state.searchFilter,
            )
        }
        composable(
            route = SendRoutes.start,
        ) {
            val network = viewModel.network.collectAsStateWithLifecycle().value
            val networks = viewModel.networks.collectAsStateWithLifecycle().value
            val still = LocalFx.current.reduceMotion
            // The pill swaps the form in place.
            Crossfade(
                targetState = network == WalletNetworkId.SORA2,
                animationSpec = tween(if (still) 0 else FORM_SWAP_MILLIS),
                label = "Send network",
            ) { sora2 ->
                if (sora2) {
                    Sora2Form(scrollState, networks, navController)
                } else {
                    otherNetworks.Page(
                        scrollState = scrollState,
                        networks = networks,
                        onNetwork = { viewModel.onNetwork(it) },
                        onSwitchNetwork = { id, recipient -> viewModel.onNetwork(id, recipient) },
                        onScan = ::scanRecipient,
                    )
                }
            }
        }
    }

    @Composable
    private fun Sora2Form(scrollState: ScrollState, networks: SendNetworks?, navController: NavHostController) {
        val percentageVisibility = remember { mutableStateOf(false) }
        PercentContainer(
            modifier = Modifier.fillMaxSize(),
            onSelectPercent = viewModel::optionSelected,
            barVisible = percentageVisibility.value,
        ) {
            val state = viewModel.sendState.collectAsStateWithLifecycle().value
            val recipient = viewModel.recipient.collectAsStateWithLifecycle().value
            val actions = remember(viewModel) {
                object : SendRecipientActions by viewModel.recipientActions {
                    override fun onScan() = scanRecipient()
                }
            }
            SendScreen(
                recipient = recipient,
                recipientActions = actions,
                networks = networks,
                onNetwork = { viewModel.onNetwork(it) },
                scrollState = scrollState,
                inputState = state.input,
                onAmountChange = viewModel::amountChanged,
                onMaxClick = { viewModel.optionSelected(100) },
                onSelectToken = { navController.navigate(SendRoutes.selectToken) },
                onFocusChange = { percentageVisibility.value = it },
                button = state.button,
                onReviewClick = {
                    if (viewModel.onReviewClick()) navController.navigate(SendRoutes.confirm)
                },
                feeFiat = state.feeFiat,
                feeAmount = state.fee,
                enabled = !state.inProgress,
                shouldTransactionReminderInsufficientWarningBeShown = state.shouldTransactionReminderInsufficientWarningBeShown,
                feeUnavailable = state.feeUnavailable.takeIf { !state.feeLoading },
                onRetryFee = viewModel::onRetryFee,
                lockedNote = state.lockedNote,
                notes = {
                    if (state.balanceLoadFailed) BalanceRetry(state.button == SendButton.BalanceUnavailable)
                },
            )
        }
    }

    @Composable
    private fun BalanceRetry(alreadyShown: Boolean = false) {
        WalletErrorMessage(
            code = "SORA2_BALANCE_UNAVAILABLE",
            onRetry = viewModel::onRetryBalances,
            balanceUnavailableShown = alreadyShown,
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as BottomBarController).hideBottomBar()
        viewModel.transactionSuccessEvent.observe { badge ->
            val host = activity ?: return@observe
            val content = host.findViewById<FrameLayout>(android.R.id.content)
            // The result page opens immediately. Keep the one-second receipt on the activity
            // so navigation can replace the send fragment without removing the announcement.
            val dark = darkThemeManager.darkModeStatusFlow.value
            val receipt = ComposeView(host).apply {
                setContent { SoraAppTheme(darkTheme = dark) { TransactionResultBadgeOverlay(badge) } }
            }
            content.addView(receipt, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            host.runDelayed(1_000) { content.removeView(receipt) }
        }
    }
}

private const val FORM_SWAP_MILLIS = 220
