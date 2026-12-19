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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.components.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.tooling.preview.Preview
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.components.TransactionResultBadgeOverlay
import jp.co.soramitsu.common.presentation.compose.components.previewAssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.components.transactionSurface
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.states.ButtonState
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.SwapMainState
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.defaultSwapDetailsState
import jp.co.soramitsu.ui_core.component.button.LoaderWrapper
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

@Composable
internal fun SwapConfirmScreen(
    state: SwapMainState,
    onConfirmClick: () -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        SwapPage(
            action = {
                LoaderWrapper(
                    modifier = Modifier.fillMaxWidth(),
                    loading = state.confirmButtonState.loading,
                    loaderSize = Size.Large,
                ) { modifier, _ ->
                    NeonButton(
                        modifier = modifier,
                        enabled = state.confirmButtonState.enabled && !LocalSelectedAccountReadOnly.current,
                        size = Size.Large,
                        variant = NeonVariant.Transaction,
                        maxLines = Int.MAX_VALUE,
                        text = state.confirmButtonState.text,
                        onClick = onConfirmClick,
                    )
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.transactionSurface, RoundedCornerShape(Dimens.x2))
                    .padding(horizontal = Dimens.x2),
            ) {
                SwapReviewAmount(
                    label = stringResource(R.string.swap_pay_label),
                    state = state.tokenFromState,
                    estimated = state.details.minmaxValue.isNotBlank() && state.details.minmaxTitle == R.string.polkaswap_maximum_sold,
                )
                Divider(color = MaterialTheme.neon.hairline)
                SwapReviewAmount(
                    label = stringResource(R.string.swap_receive_label),
                    state = state.tokenToState,
                    estimated = state.details.minmaxValue.isNotBlank() && state.details.minmaxTitle == R.string.polkaswap_minimum_received,
                )
            }
            SwapMarketSlippageSelector(
                market = stringResource(id = state.market.titleResource),
                slippage = "${state.slippage}%",
                isMarketSelectorEnabled = false,
                isSlippageSelectorEnabled = false,
                onMarketClick = {},
                onSlippageClick = {},
            )
            SwapQuote(state.details, limitExplanation = state.confirmText.text)
        }
        state.confirmResult?.let { badge -> TransactionResultBadgeOverlay(badge) }
    }
}

/** Each side gets a full line so the exact decimal and symbol can wrap together on small phones. */
@Composable
private fun SwapReviewAmount(label: String, state: AssetAmountInputState?, estimated: Boolean) {
    if (state == null) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = Dimens.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TokenBadge(state.token.id, state.token.symbol, state.token.iconFile, Dimens.x5, besideSymbol = true)
        Column(Modifier.weight(1f).padding(start = Dimens.x1_5)) {
            Text(
                label,
                style = MaterialTheme.customTypography.textXSBold,
                color = MaterialTheme.customColors.fgSecondary,
            )
            val amount = "${state.amount?.toPlainString() ?: "—"} ${state.token.symbol}"
            FittedText(
                text = AnnotatedString(if (estimated) "≈ $amount" else amount),
                style = MaterialTheme.customTypography.displayM.copy(color = MaterialTheme.customColors.fgPrimary),
                maxLines = Int.MAX_VALUE,
                steps = 10,
                smallest = MaterialTheme.customTypography.textS.fontSize,
            )
            if (state.amountFiat.isNotBlank()) {
                Text(
                    state.amountFiat,
                    style = MaterialTheme.customTypography.textS,
                    color = MaterialTheme.customColors.fgSecondary,
                )
            }
        }
    }
}

@Preview(showBackground = true, backgroundColor = 16777215)
@Composable
private fun Preview() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) {
        SwapConfirmScreen(
            state = SwapMainState(
                tokenFromState = previewAssetAmountInputState,
                tokenToState = previewAssetAmountInputState,
                slippage = 0.5,
                market = Market.SMART,
                selectMarketState = null,
                details = defaultSwapDetailsState(),
                swapButtonState = ButtonState("", false, false),
                confirmButtonState = ButtonState("Button", true, false),
                confirmText = AnnotatedString("Estimated"),
                confirmResult = null,
            ),
            onConfirmClick = {},
        )
    }
}
