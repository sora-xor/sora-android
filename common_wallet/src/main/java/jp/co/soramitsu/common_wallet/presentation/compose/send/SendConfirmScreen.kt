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

import android.graphics.drawable.Drawable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.AccountIcon
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.components.DetailsItem
import jp.co.soramitsu.common.presentation.compose.components.DetailsItemNetworkFee
import jp.co.soramitsu.common.presentation.compose.components.previewAssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.neon.FilledButton
import jp.co.soramitsu.common.presentation.compose.neon.OpaqueContentCard as ContentCard
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.neon.safemode.rememberWalletReadOnly
import jp.co.soramitsu.common.presentation.compose.previewDrawable
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.button.LoaderWrapper
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/** The network row of a review: shown when the wallet has more than one, or it is not the main one. */
data class SendReviewNetwork(val name: String, val testnet: Boolean)

/**
 * The review of a transfer before it is sent: what goes to whom, as a picture, then the network,
 * its fee and the total. SORA2 tokens and the XOR of the other networks are reviewed on this one
 * screen, and its button sends exactly what stands above it.
 *
 * @param amount the exact amount with its symbol; nothing is rounded.
 * @param total null when the fee is paid in another token than the amount.
 * @param inputState the amount as the form has it: its fiat, and why it cannot be sent now.
 */
@Composable
fun SendConfirmScreen(
    address: String,
    icon: Drawable?,
    onAddressClick: () -> Unit,
    inputState: AssetAmountInputState?,
    amount: String,
    onConfirmClick: () -> Unit,
    inProgress: Boolean,
    feeAmount: String,
    feeFiat: String,
    total: String?,
    reviewEnabled: Boolean,
    modifier: Modifier = Modifier,
    scrollState: ScrollState = rememberScrollState(),
    name: String? = null,
    network: SendReviewNetwork? = null,
    notes: @Composable ColumnScope.() -> Unit = {},
) {
    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .scrollsBehindButton(scrollState)
                .padding(horizontal = Dimens.x2)
                .padding(bottom = Dimens.x2),
        ) {
            ContentCard(
                modifier = Modifier.fillMaxWidth(),
                innerPadding = PaddingValues(horizontal = Dimens.x2, vertical = Dimens.x3),
            ) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    inputState?.token?.let { token ->
                        TokenBadge(assetId = token.id, symbol = token.symbol, uri = token.iconFile, size = 56.dp)
                    }
                    // Every digit of it: a long amount is set smaller, and never cut.
                    FittedText(
                        text = AnnotatedString(amount),
                        style = MaterialTheme.customTypography.displayL.copy(
                            color = MaterialTheme.customColors.fgPrimary,
                            textAlign = TextAlign.Center,
                        ),
                        modifier = Modifier.padding(top = Dimens.x1).testTagAsId("SendReviewAmount"),
                        maxLines = Int.MAX_VALUE,
                        steps = AMOUNT_STEPS,
                        smallest = MaterialTheme.customTypography.textM.fontSize,
                    )
                    if (!inputState?.amountFiat.isNullOrBlank()) {
                        Text(
                            text = inputState.amountFiat,
                            style = MaterialTheme.customTypography.textSBold,
                            color = MaterialTheme.customColors.fgSecondary,
                        )
                    }
                    LineOfLight(Modifier.padding(vertical = Dimens.x1))
                    AccountIcon(drawable = icon, size = SendRecipientModel.AVATAR_SIZE_DP.dp)
                    if (!name.isNullOrBlank()) {
                        Text(
                            text = name,
                            modifier = Modifier.padding(top = Dimens.x1),
                            style = MaterialTheme.customTypography.textMBold,
                            color = MaterialTheme.customColors.fgPrimary,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        text = addressInGroups(
                            address,
                            SpanStyle(color = MaterialTheme.neon.redText, fontWeight = FontWeight.Bold),
                        ),
                        modifier = Modifier
                            .testTagAsId("SendReviewAddress")
                            .clip(RoundedCornerShape(Lit.ControlRadius))
                            .clickable(role = Role.Button, onClick = onAddressClick)
                            .heightIn(min = 48.dp)
                            .padding(Dimens.x1)
                            .semantics { contentDescription = address },
                        style = MaterialTheme.customTypography.textS.copy(
                            fontFamily = FontFamily.Monospace,
                            lineHeight = MaterialTheme.customTypography.textM.lineHeight,
                        ),
                        color = MaterialTheme.customColors.fgPrimary,
                        textAlign = TextAlign.Center,
                    )
                    if (inputState?.error == true && inputState.errorHint.isNotBlank()) {
                        Text(
                            text = inputState.errorHint,
                            style = MaterialTheme.customTypography.textXSBold,
                            color = MaterialTheme.customColors.statusError,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(top = Dimens.x2, start = Dimens.x1, end = Dimens.x1)) {
                if (network != null) {
                    DetailsItem(
                        modifier = Modifier.heightIn(min = 40.dp),
                        text = stringResource(R.string.portfolio_network),
                        value1 = if (network.testnet) {
                            "${network.name} · ${stringResource(R.string.network_tag_testnet)}"
                        } else {
                            network.name
                        },
                    )
                }
                DetailsItemNetworkFee(fee = feeAmount, feeFiat = feeFiat)
                if (total != null) {
                    DetailsItem(
                        modifier = Modifier.heightIn(min = 40.dp),
                        text = stringResource(R.string.send_total),
                        value1 = total,
                        value1Bold = true,
                    )
                }
            }
            Column(modifier = Modifier.fillMaxWidth(), content = notes)
        }
        LoaderWrapper(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.x2)
                .padding(top = Dimens.x1, bottom = Dimens.x2),
            loading = inProgress,
            loaderSize = Size.Large,
        ) { buttonModifier, _ ->
            FilledButton(
                modifier = buttonModifier.testTagAsId("ConfirmButton"),
                enabled = reviewEnabled && !inProgress &&
                    !rememberWalletReadOnly() && !LocalSelectedAccountReadOnly.current,
                text = stringResource(R.string.send_amount, amount),
                size = Size.Large,
                order = Order.PRIMARY,
                maxLines = 2,
                onClick = onConfirmClick,
            )
        }
    }
}

/**
 * An address in groups of four, its ends in red ink: the parts worth comparing. A rest too short
 * for a group of its own is part of the last one.
 */
internal fun addressInGroups(address: String, ends: SpanStyle): AnnotatedString = buildAnnotatedString {
    val chunks = address.chunked(ADDRESS_GROUP)
    val groups = if (chunks.size > 1 && chunks.last().length < ADDRESS_GROUP) {
        chunks.dropLast(2) + (chunks[chunks.lastIndex - 1] + chunks.last())
    } else {
        chunks
    }
    groups.forEachIndexed { index, group ->
        if (index == 0 || index == groups.lastIndex) withStyle(ends) { append(group) } else append(group)
        if (index < groups.lastIndex) append(' ')
    }
}

private const val ADDRESS_GROUP = 4
private const val AMOUNT_STEPS = 18

/** A short line from the amount to its recipient, with light running down it. */
@Composable
private fun LineOfLight(modifier: Modifier = Modifier) {
    val line = MaterialTheme.neon.hairline
    val light = MaterialTheme.neon.redText
    val phase = if (LocalFx.current.loops && !LocalFx.current.reduceMotion) {
        rememberInfiniteTransition(label = "lineOfLight").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(LIGHT_MILLIS, easing = LinearEasing), RepeatMode.Restart),
            label = "lineOfLightPhase",
        )
    } else {
        null
    }
    Canvas(modifier.width(3.dp).height(36.dp)) {
        val x = size.width / 2
        fun line(brush: Brush) =
            drawLine(brush, Offset(x, 0f), Offset(x, size.height), strokeWidth = size.width, cap = StrokeCap.Round)
        // It points at the recipient, with or without motion.
        line(Brush.verticalGradient(listOf(line, light.copy(alpha = LIT_END))))
        // Read while drawing: the light moves without laying anything out again.
        phase?.let {
            val reach = size.height * LIGHT_REACH
            val head = -reach + (size.height + 2 * reach) * it.value
            line(
                Brush.verticalGradient(
                    0f to Color.Transparent, 0.5f to light, 1f to Color.Transparent,
                    startY = head - reach, endY = head + reach,
                )
            )
        }
    }
}

private const val LIGHT_MILLIS = 1_600
private const val LIGHT_REACH = 0.45f
private const val LIT_END = 0.6f

@Preview(showBackground = true)
@Composable
private fun PreviewSendConfirmScreen() {
    SendConfirmScreen(
        address = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm",
        icon = previewDrawable,
        onAddressClick = {},
        onConfirmClick = {},
        inputState = previewAssetAmountInputState,
        amount = "2 XOR",
        inProgress = false,
        feeAmount = "0.007 XOR",
        feeFiat = "~$0.2",
        total = "2.007 XOR",
        reviewEnabled = false,
        network = SendReviewNetwork("Taira", testnet = true),
    )
}
