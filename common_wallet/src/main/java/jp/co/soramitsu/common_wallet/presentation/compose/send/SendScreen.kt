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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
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
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.neon.safemode.AccountReadOnlyReason
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.neon.safemode.ReadOnlyReason
import jp.co.soramitsu.common.presentation.compose.neon.safemode.rememberWalletReadOnly
import jp.co.soramitsu.common.presentation.compose.previewDrawable
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.common.view.WarningTextCard
import jp.co.soramitsu.ui_core.component.button.ButtonLabel
import jp.co.soramitsu.ui_core.component.button.buttonLabelEnds
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.litPress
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
 * Review stays above the keyboard. The fee joins it if the form scrolls and there is room to
 * keep editing. On short views (e.g. with a keyboard), the fee scrolls with the amount.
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
    onMaxClick: (() -> Unit)? = null,
    notes: @Composable ColumnScope.() -> Unit = {},
) {
    val recipientFocus = remember { FocusRequester() }
    val amountFocus = remember { FocusRequester() }
    val amountOpen = inputState != null && inputState.enabled && !inputState.readOnly
    // Someone is chosen: what is left to enter is the amount. One that is already entered (a
    // payment request, a move, back from the review) keeps the keyboard away.
    LaunchedEffect(recipient.chosen?.address, amountOpen) {
        if (recipient.chosen != null && amountOpen && inputState.amount.orZero().signum() == 0) {
            amountFocus.requestFocus()
        }
    }
    // Moving this same row out of the scroll viewport shrinks the viewport and its content by
    // exactly the same height. This keeps the overflow decision stable as text and insets change.
    var formSize by remember { mutableStateOf(IntSize.Zero) }
    var feeHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // Reclaim just the side space needed for the amount and token to fit beside each other.
    val margin = with(density) {
        if (fontScale >= 1.5f) ((formSize.width.toDp() - 308.dp) / 2).coerceIn(6.dp, Dimens.x2) else Dimens.x2
    }
    val compact = margin < Dimens.x2
    val editingSpace = with(density) { 280.dp.roundToPx() }
    val pinFee = button is SendButton.Review && feeAmount.isNotBlank() && !readOnly && !accountReadOnly &&
        feeHeight > 0 && formSize.height - feeHeight >= editingSpace &&
        scrollState.maxValue in 1 until Int.MAX_VALUE
    val fee: @Composable () -> Unit = {
        if (feeAmount.isNotBlank()) {
            DetailsItemNetworkFee(
                transaction = true,
                compactFigures = compact,
                modifier = Modifier.onSizeChanged { feeHeight = it.height }
                    .padding(top = if (compact) 0.dp else Dimens.x1, start = Dimens.x1, end = Dimens.x1),
                fee = feeAmount,
                feeFiat = feeFiat,
            )
        }
    }
    Column(modifier.fillMaxSize().onSizeChanged { formSize = it }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .scrollsBehindButton(scrollState)
                .padding(horizontal = margin)
                .padding(top = Dimens.x1, bottom = Dimens.x2),
        ) {
            if (networks != null) {
                SendNetworkPills(
                    networks = networks,
                    enabled = enabled,
                    onNetwork = onNetwork,
                    modifier = Modifier.padding(bottom = if (compact) Dimens.x1 else Dimens.x2),
                )
            }
            SendRecipientCard(
                state = recipient,
                actions = recipientActions,
                enabled = enabled,
                switchable = networks != null,
                compact = compact,
                focusRequester = recipientFocus,
            )
            Spacer(Modifier.size(Dimens.x1_5))
            AssetAmountInput(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(),
                focusRequester = amountFocus,
                state = inputState,
                label = stringResource(R.string.asset_to_send),
                transaction = true,
                onMaxClick = onMaxClick.takeIf { enabled && feeAmount.isNotBlank() },
                onAmountChange = onAmountChange,
                onSelectToken = onSelectToken,
                onFocusChange = onFocusChange,
                tokenSelectable = tokenSelectable,
            )
            if (lockedNote != null) SendScreenNote(lockedNote, modifier = Modifier.testTagAsId("SendLockedBalanceNote"))
            if (!pinFee) fee()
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
                .padding(horizontal = margin)
                .padding(top = Dimens.x1, bottom = Dimens.x2),
        ) {
            if (pinFee) fee()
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

/**
 * The form's one button. It is off while it only says what is wrong; a missing part is one tap away.
 * Red glass is for a transfer that can go on to its review; until then it is a soft white pad.
 */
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
    val modifier = Modifier.testTagAsId("ReviewButton").fillMaxWidth()
    if (enabled && allowed && button is SendButton.Review) {
        NeonButton(
            modifier = modifier,
            text = text,
            size = Size.Large,
            variant = NeonVariant.Transaction,
            maxLines = 2,
            onClick = onClick,
        )
        return
    }
    val ink = when (button) {
        SendButton.EnterRecipient, SendButton.EnterAmount ->
            if (allowed) MaterialTheme.neon.redText else MaterialTheme.customColors.fgSecondary
        is SendButton.NotEnough -> MaterialTheme.customColors.statusError
        else -> MaterialTheme.customColors.fgSecondary
    }
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        SendFormPad(
            text = text,
            ink = ink,
            enabled = enabled && allowed,
            modifier = modifier.semantics { if (button == SendButton.Checking) stateDescription = text },
            onClick = onClick,
        )
        if (button == SendButton.Checking) {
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

/** Keep the explanation legible while the action is disabled. */
@Composable
private fun SendFormPad(text: String, ink: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .litPress(pressed, motion = !LocalFx.current.reduceMotion)
            .background(MaterialTheme.neon.surface, RoundedCornerShape(Lit.ControlRadius))
            .then(
                if (focused) {
                    Modifier.border(2.dp, MaterialTheme.neon.textSecondary, RoundedCornerShape(Lit.ControlRadius))
                } else {
                    Modifier.border(1.dp, MaterialTheme.neon.hairline, RoundedCornerShape(Lit.ControlRadius))
                }
            )
            .heightIn(min = Size.Large),
        contentAlignment = Alignment.Center,
    ) {
        ButtonLabel(
            text = text,
            modifier = Modifier.padding(vertical = Dimens.x1).buttonLabelEnds(start = Dimens.x3, end = Dimens.x3),
            maxLines = 2,
            color = ink,
        )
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
