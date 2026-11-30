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

package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.components.AssetAmountInput
import jp.co.soramitsu.common.presentation.compose.components.DetailsItemNetworkFee
import jp.co.soramitsu.common.presentation.compose.components.NetworkFeeUnavailableNotice
import jp.co.soramitsu.common.presentation.compose.components.previewAssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.neon.FilledButton
import jp.co.soramitsu.common.presentation.compose.neon.safemode.AccountReadOnlyReason
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.neon.safemode.ReadOnlyReason
import jp.co.soramitsu.common.presentation.compose.neon.safemode.rememberWalletReadOnly
import jp.co.soramitsu.common.presentation.compose.previewDrawable
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.common.view.WarningTextCard
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.sacred.SacredSeal
import jp.co.soramitsu.ui_core.sacred.SacredSealState
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * The Send form: who, how much, the network fee, and one button that says what is missing. SORA2
 * tokens and the XOR of the other networks are sent from this one form; [networks] are its pills,
 * null when there is nothing to choose.
 *
 * The button stands at the bottom of the form, above the keyboard; the rest scrolls behind it.
 *
 * @param enabled false while the exact fee of what is entered is read with the form locked.
 * @param tokenSelectable false when the amount can only be of the token shown.
 * @param notes more lines under the network fee, in the locked note's style ([SendScreenNote]).
 */
@Composable
fun SendScreen(
    recipient: SendRecipientState,
    recipientActions: SendRecipientActions,
    inputState: AssetAmountInputState?,
    onAmountChange: (BigDecimal) -> Unit,
    onSelectToken: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    button: SendButton,
    onReviewClick: () -> Unit,
    feeAmount: String,
    feeFiat: String,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    networks: SendNetworks? = null,
    onNetwork: (WalletNetworkId) -> Unit = {},
    enabled: Boolean = true,
    tokenSelectable: Boolean = true,
    feeUnavailable: NetworkFeeUnavailable? = null,
    onRetryFee: () -> Unit = {},
    lockedNote: String? = null,
    shouldTransactionReminderInsufficientWarningBeShown: Boolean = false,
    readOnly: Boolean = rememberWalletReadOnly(),
    accountReadOnly: Boolean = LocalSelectedAccountReadOnly.current,
    notes: @Composable ColumnScope.() -> Unit = {},
) {
    val recipientFocus = remember { FocusRequester() }
    val amountFocus = remember { FocusRequester() }
    val amountOpen = inputState != null && inputState.enabled && !inputState.readOnly
    // Someone is chosen: what is left to enter is the amount. One that is already entered (a
    // payment request, a move, back from the review) keeps the keyboard away.
    LaunchedEffect(recipient.chosen?.address, amountOpen) {
        if (recipient.chosen != null && amountOpen && inputState?.amount.orZero().signum() == 0) {
            amountFocus.requestFocus()
        }
    }
    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState)
                .padding(horizontal = Dimens.x2)
                .padding(top = Dimens.x1, bottom = Dimens.x2),
        ) {
            if (networks != null) {
                SendNetworkPills(
                    networks = networks,
                    enabled = enabled,
                    onNetwork = onNetwork,
                    modifier = Modifier.padding(bottom = Dimens.x2),
                )
            }
            SendRecipientCard(
                state = recipient,
                actions = recipientActions,
                enabled = enabled,
                switchable = networks != null,
                focusRequester = recipientFocus,
            )
            Spacer(Modifier.size(Dimens.x2))
            AssetAmountInput(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(),
                focusRequester = amountFocus,
                state = inputState,
                onAmountChange = onAmountChange,
                onSelectToken = onSelectToken,
                onFocusChange = onFocusChange,
                tokenSelectable = tokenSelectable,
            )
            if (lockedNote != null) SendScreenNote(lockedNote, modifier = Modifier.testTagAsId("SendLockedBalanceNote"))
            if (feeAmount.isNotBlank()) {
                DetailsItemNetworkFee(
                    modifier = Modifier.padding(top = Dimens.x1, start = Dimens.x1, end = Dimens.x1),
                    fee = feeAmount,
                    feeFiat = feeFiat,
                )
            }
            if (feeUnavailable != null) {
                NetworkFeeUnavailableNotice(
                    modifier = Modifier.padding(top = Dimens.x2),
                    reason = feeUnavailable,
                    onRetry = onRetryFee,
                )
            }
            if (shouldTransactionReminderInsufficientWarningBeShown) {
                Divider(
                    modifier = Modifier.fillMaxWidth(),
                    thickness = Dimens.x2,
                    color = Color.Transparent
                )
                WarningTextCard(
                    text = stringResource(
                        id = R.string.swap_confirmation_screen_warning_balance_afterwards_transaction_is_too_small,
                        formatArgs = arrayOf(feeAmount),
                    )
                )
            }
            Column(modifier = Modifier.fillMaxWidth(), content = notes)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.x2)
                .padding(top = Dimens.x1, bottom = Dimens.x2),
        ) {
            if (readOnly) {
                // U9: sending is off in read-only mode; the reason sits above the disabled button.
                ReadOnlyReason(modifier = Modifier.padding(bottom = Dimens.x2))
            } else if (accountReadOnly) {
                // The selected account cannot sign on this phone. The notice above the form says why
                // and offers the repair; the button is off instead of failing at the last step.
                AccountReadOnlyReason(modifier = Modifier.padding(bottom = Dimens.x2))
            }
            val focusManager = LocalFocusManager.current
            SendFormButton(
                button = button,
                allowed = !readOnly && !accountReadOnly,
                onClick = {
                    when (button) {
                        SendButton.EnterRecipient -> if (recipient.chosen == null) recipientFocus.requestFocus()
                        SendButton.EnterAmount -> if (amountOpen) amountFocus.requestFocus()
                        is SendButton.Review -> {
                            focusManager.clearFocus()
                            onReviewClick()
                        }
                        else -> Unit
                    }
                },
            )
        }
    }
}

/** The form's one button. It is off while it only says what is wrong; a missing part is one tap away. */
@Composable
private fun SendFormButton(button: SendButton, allowed: Boolean, onClick: () -> Unit) {
    val text = when (button) {
        SendButton.Checking -> stringResource(R.string.send_checking)
        SendButton.EnterRecipient -> stringResource(R.string.select_recipient)
        SendButton.EnterAmount -> stringResource(R.string.common_enter_amount)
        is SendButton.NotEnough -> stringResource(R.string.send_not_enough, button.symbol)
        SendButton.BalanceUnavailable -> stringResource(R.string.balance_unavailable)
        SendButton.FeeUnavailable -> stringResource(R.string.network_fee_unavailable_short)
        is SendButton.Review -> stringResource(R.string.review)
    }
    val enabled = when (button) {
        SendButton.EnterRecipient, SendButton.EnterAmount -> true
        is SendButton.Review -> button.enabled
        else -> false
    }
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        FilledButton(
            modifier = Modifier
                .testTagAsId("ReviewButton")
                .fillMaxWidth()
                .semantics { if (button == SendButton.Checking) stateDescription = text },
            enabled = enabled && allowed,
            text = text,
            size = Size.Large,
            order = Order.PRIMARY,
            maxLines = 2,
            onClick = onClick,
        )
        if (button == SendButton.Checking) {
            val ink = MaterialTheme.customColors.fgSecondary
            SacredSeal(
                state = SacredSealState.WORKING,
                working = ink,
                settled = ink,
                broken = ink,
                modifier = Modifier.padding(start = Dimens.x2).testTagAsId("SendChecking"),
                diameter = 24.dp,
                loops = LocalFx.current.loops,
            )
        }
    }
}

/** A note of the Send form, in the style of the locked balance note. */
@Composable
fun SendScreenNote(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.customColors.fgSecondary,
) {
    Text(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Dimens.x1, start = Dimens.x1, end = Dimens.x1),
        text = text,
        style = MaterialTheme.customTypography.paragraphS,
        color = color,
    )
}

private object PreviewRecipientActions : SendRecipientActions {
    override fun onEdit(text: String) = Unit
    override fun onPaste(text: String) = Unit
    override fun onScan() = Unit
    override fun onLeave() = Unit
    override fun onPick(address: String) = Unit
    override fun onClear() = Unit
    override fun onCopy(address: String) = Unit
    override fun onSwitchNetwork(network: WalletNetworkId, text: String) = Unit
}

@Preview(showBackground = true)
@Composable
private fun PreviewSendScreen() {
    SendScreen(
        recipient = SendRecipientState(
            rows = listOf(
                SendRecipientItem("cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm", "Savings", previewDrawable),
                SendRecipientItem("cnTQ1kbv7PBNNQrEb1tZpmK7hZnwvhmLVfshNbRf2YkbbTZqK", null, previewDrawable),
            ),
        ),
        recipientActions = PreviewRecipientActions,
        inputState = previewAssetAmountInputState,
        onAmountChange = {},
        onSelectToken = {},
        onFocusChange = {},
        button = SendButton.EnterRecipient,
        onReviewClick = {},
        feeAmount = "0.007 XOR",
        feeFiat = "~$0.2",
        shouldTransactionReminderInsufficientWarningBeShown = true,
    )
}
