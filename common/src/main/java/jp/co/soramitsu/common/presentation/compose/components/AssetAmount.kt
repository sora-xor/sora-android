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

package jp.co.soramitsu.common.presentation.compose.components

import android.content.res.Configuration
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Button
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.orZero
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.input.number.BasicNumberInput
import jp.co.soramitsu.ui_core.component.input.number.DefaultCursorPosition
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.NameAndFigures
import jp.co.soramitsu.ui_core.lit.PickerAndField
import jp.co.soramitsu.ui_core.lit.litPad
import jp.co.soramitsu.ui_core.lit.litCoin
import jp.co.soramitsu.ui_core.lit.litPlate
import jp.co.soramitsu.ui_core.lit.litWell
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/** Keep the transaction canvas quiet while preserving the app's warm day and night palettes. */
val MaterialTheme.transactionCanvas: Color
    @Composable get() = if (colors.isLight) neon.surface else neon.canvas

val MaterialTheme.transactionSurface: Color
    @Composable get() = if (colors.isLight) Color.White else neon.surface

/** Flat, opaque input surface shared by the wallet transaction forms. */
@Composable
fun Modifier.transactionField(focused: Boolean = false): Modifier {
    val shape = RoundedCornerShape(Dimens.x2)
    val colors = MaterialTheme.neon
    val border = when {
        focused -> colors.focusRing
        LocalFx.current.highContrast -> colors.borderInput
        else -> colors.hairline
    }
    return background(MaterialTheme.transactionSurface, shape).border(if (focused) 2.dp else 1.dp, border, shape)
}

/**
 * The amount of a token, with its icon, symbol and balance.
 *
 * @param tokenSelectable false when the amount can only be of this token: the symbol has no
 * chevron and tapping it chooses nothing.
 */
@Composable
fun AssetAmountInput(
    modifier: Modifier,
    state: AssetAmountInputState?,
    focusRequester: FocusRequester? = null,
    onAmountChange: (BigDecimal) -> Unit,
    onSelectToken: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    tokenSelectable: Boolean = true,
    label: String? = null,
    transaction: Boolean = false,
    raised: Boolean = false,
    onMaxClick: (() -> Unit)? = null,
) {
    val focusedInput = remember { mutableStateOf(false) }
    val amountStyle = if (transaction) MaterialTheme.customTypography.displayL else MaterialTheme.customTypography.displayS
    val alignment = if (transaction) TextAlign.Start else TextAlign.End
    val surface = if (raised) {
        val shape = RoundedCornerShape(Dimens.x2)
        val ring = if (focusedInput.value) MaterialTheme.neon.focusRing else MaterialTheme.neon.borderInput
        Modifier.litPlate(shape, elevation = 5.dp).then(
            if (focusedInput.value || LocalFx.current.highContrast) Modifier.border(2.dp, ring, shape) else Modifier
        )
    } else if (transaction) {
        Modifier.transactionField(focusedInput.value)
    } else {
        Modifier.litWell(radius = Lit.ControlRadius, depth = 2.dp, ruled = true)
            .then(
                if (focusedInput.value) {
                    Modifier.border(1.5.dp, MaterialTheme.neon.textSecondary, RoundedCornerShape(Lit.ControlRadius))
                } else Modifier
            )
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(surface)
            .padding(horizontal = Dimens.x2, vertical = Dimens.x1),
    ) {
        if (transaction) {
            TransactionHeader(label, state, onMaxClick)
        } else if (label != null) {
            Text(label, style = MaterialTheme.customTypography.textXSBold, color = MaterialTheme.customColors.fgSecondary)
        }
        val selectable = tokenSelectable && state?.readOnly != true
        AmountRow(transaction, picker = {
            val selector = if (raised) {
                Modifier.litPad(CircleShape, elevation = 3.dp).clip(CircleShape)
            } else if (transaction) {
                Modifier.clip(RoundedCornerShape(Dimens.x1_5)).background(MaterialTheme.transactionCanvas)
            } else Modifier
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTagAsId("SelectToken" + state?.token?.symbol.orEmpty())
                    .then(selector)
                    .then(if (selectable) Modifier.clickable(role = Role.Button, onClick = onSelectToken) else Modifier)
                    .then(if (transaction) Modifier.padding(horizontal = Dimens.x1) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (state == null) {
                    val placeholder = if (transaction) {
                        Modifier.background(MaterialTheme.neon.surfaceVariant, CircleShape)
                    } else Modifier.litPad(CircleShape, elevation = 2.dp)
                    Box(Modifier.size(34.dp).then(placeholder), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_neu_plus_24), null, Modifier.size(18.dp), tint = MaterialTheme.neon.cyan)
                    }
                } else {
                    TokenBadge(
                        assetId = state.token.id,
                        symbol = state.token.symbol,
                        uri = state.token.iconFile,
                        size = if (transaction) 28.dp else 34.dp,
                        modifier = Modifier.testTagAsId("TokenIcon").then(if (raised) Modifier.litCoin() else Modifier),
                        besideSymbol = transaction,
                    )
                }
                Text(
                    modifier = Modifier.weight(1f, fill = false).padding(start = Dimens.x1),
                    text = state?.token?.symbol ?: stringResource(R.string.choose_token),
                    style = MaterialTheme.customTypography.textMBold,
                    color = MaterialTheme.customColors.fgPrimary,
                )
                if (selectable) {
                    Icon(
                        modifier = Modifier.size(16.dp),
                        painter = painterResource(R.drawable.ic_chevron_down_rounded_16),
                        tint = MaterialTheme.customColors.fgSecondary,
                        contentDescription = null,
                    )
                }
            }
        }) {
            if (state != null) {
                BasicNumberInput(
                    modifier = Modifier.fillMaxWidth().testTagAsId("InputAmountField" + state.token.symbol),
                    onFocusChanged = {
                        focusedInput.value = it
                        onFocusChange(it)
                    },
                    textStyle = amountStyle.copy(textAlign = alignment, color = MaterialTheme.customColors.fgPrimary),
                    enabled = state.enabled && !state.readOnly,
                    precision = state.token.precision,
                    defaultCursorPosition = DefaultCursorPosition.START,
                    initial = state.amount,
                    onValueChanged = onAmountChange,
                    focusRequester = focusRequester,
                    placeholder = {
                        Text(
                            modifier = Modifier.fillMaxWidth(),
                            text = "0",
                            style = amountStyle,
                            textAlign = alignment,
                            color = MaterialTheme.customColors.fgSecondary,
                        )
                    },
                )
            } else if (transaction) {
                Text("0", style = amountStyle, color = MaterialTheme.customColors.fgSecondary)
            }
        }
        if (state?.error == true) {
            Text(state.errorHint, style = MaterialTheme.customTypography.textXSBold, color = MaterialTheme.customColors.statusError)
        } else if (transaction) {
            state?.amountFiat?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.customTypography.textXS, color = MaterialTheme.customColors.fgSecondary)
            }
        } else if (state != null && (state.balance.isNotBlank() || state.amountFiat.isNotBlank())) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    modifier = Modifier.weight(1f),
                    text = if (state.balance.isNotBlank()) stringResource(R.string.asset_balance_value, state.balance) else "",
                    style = MaterialTheme.customTypography.textXSBold,
                    color = MaterialTheme.customColors.fgSecondary,
                )
                if (state.amountFiat.isNotBlank()) {
                    Crossfade(
                        targetState = state.amountFiat,
                        modifier = Modifier.weight(0.65f).padding(start = Dimens.x1),
                        animationSpec = tween(if (LocalFx.current.reduceMotion) 0 else 150),
                        label = "Fiat value",
                    ) { fiat ->
                        Text(
                            text = fiat,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.End,
                            style = MaterialTheme.customTypography.textXSBold,
                            color = MaterialTheme.customColors.fgSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransactionHeader(label: String?, state: AssetAmountInputState?, onMaxClick: (() -> Unit)?) {
    // Keep the label intact. A long balance and Max can take their own line.
    NameAndFigures(
        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
        name = {
            if (label != null) {
                Text(
                    label,
                    style = MaterialTheme.customTypography.textSBold,
                    color = MaterialTheme.customColors.fgSecondary,
                )
            }
        },
        figures = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(Dimens.x1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state?.balance?.takeIf { it.isNotBlank() }?.let { balance ->
                    Text(
                        text = stringResource(R.string.asset_balance_value, balance),
                        modifier = Modifier.weight(1f, fill = false),
                        textAlign = TextAlign.End,
                        style = MaterialTheme.customTypography.textXS,
                        color = MaterialTheme.customColors.fgSecondary,
                    )
                }
                if (onMaxClick != null && state != null && state.enabled && !state.readOnly && state.balance.isNotBlank()) {
                    Box(
                        Modifier.testTagAsId("TransactionMax")
                            .clickable(role = Role.Button, onClick = onMaxClick)
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.portfolio_max),
                            modifier = Modifier.background(MaterialTheme.neon.redText.copy(alpha = .08f), CircleShape)
                                .padding(horizontal = Dimens.x1_5, vertical = Dimens.x1_2),
                            style = MaterialTheme.customTypography.textXSBold,
                            color = MaterialTheme.neon.redText,
                        )
                    }
                }
            }
        },
    )
}

/** On narrow devices the token moves below the amount instead of compressing the input. */
@Composable
private fun AmountRow(transaction: Boolean, picker: @Composable () -> Unit, field: @Composable () -> Unit) {
    if (transaction) {
        val minimum = with(LocalDensity.current) { AMOUNT_MIN_WIDTH.roundToPx() }
        NameAndFigures(
            modifier = Modifier.fillMaxWidth(),
            name = field,
            figures = picker,
            nameFits = { room, _ -> room >= minimum },
        )
    } else {
        PickerAndField(fieldMin = AMOUNT_MIN_WIDTH, picker = picker, field = field)
    }
}

/** The least an amount being typed gets beside its token: about ten digits at the usual text size. */
private val AMOUNT_MIN_WIDTH = 140.dp

val previewAssetAmountInputState = AssetAmountInputState(
    token = previewToken,
    balance = "10.234 ($2.234.23)",
    amountFiat = "$2.342.12",
    amount = null,
    enabled = true,
    error = false,
    errorHint = "",
)

@Preview(uiMode = Configuration.UI_MODE_NIGHT_NO)
@Composable
private fun PreviewAssetAmountInput01() {
    SoraAppTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(color = MaterialTheme.customColors.bgPage)
                .padding(10.dp)
        ) {
            val bb = remember { mutableStateOf(BigDecimal.valueOf(12345.67890988765)) }
            val state = remember { mutableStateOf(previewAssetAmountInputState) }
            Button(onClick = {
                state.value = state.value.copy(
                    amount = bb.value,
                )
                bb.value = bb.value.plus(BigDecimal.ONE)
            }) {
                Text(text = "click")
            }
            AssetAmountInput(
                modifier = Modifier,
                state = state.value,
                onAmountChange = {
                    state.value = state.value.copy(
                        amount = it,
                    )
                },
                onSelectToken = {},
                onFocusChange = {},
            )
            Spacer(modifier = Modifier.size(10.dp))
            Text(text = state.value.amount.orZero().toPlainString())
            AssetAmountInput(
                modifier = Modifier,
                state = previewAssetAmountInputState,
                onAmountChange = {},
                onSelectToken = {},
                onFocusChange = {},
            )
        }
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PreviewAssetAmountInput02() {
    SoraAppTheme {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
                .background(color = MaterialTheme.customColors.bgPage)
                .padding(10.dp)
        ) {
            val bb = remember { mutableStateOf(BigDecimal.valueOf(12345.67890988765)) }
            val state = remember { mutableStateOf(previewAssetAmountInputState) }
            Button(onClick = {
                state.value = state.value.copy(
                    amount = bb.value,
                )
                bb.value = bb.value.plus(BigDecimal.ONE)
            }) {
                Text(text = "click")
            }
            AssetAmountInput(
                modifier = Modifier,
                state = state.value,
                onAmountChange = {
                    state.value = state.value.copy(
                        amount = it,
                    )
                },
                onSelectToken = {},
                onFocusChange = {},
            )
            Spacer(modifier = Modifier.size(10.dp))
            Text(text = state.value.amount.orZero().toPlainString())
            AssetAmountInput(
                modifier = Modifier,
                state = previewAssetAmountInputState,
                onAmountChange = {},
                onSelectToken = {},
                onFocusChange = {},
            )
        }
    }
}
