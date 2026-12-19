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

package jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest

import android.graphics.drawable.Drawable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.format.TextValue
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.components.AssetAmountInput
import jp.co.soramitsu.common.presentation.compose.components.previewAssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveAddress
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveLoadingState
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat.exactInput
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.resources.Dimens
import kotlinx.coroutines.flow.first

data class RequestTokenScreenState(
    val screenStatus: ScreenStatus,
    val untransformedUserName: String?,
    val untransformedAvatarDrawable: Drawable?,
    val untransformedUserAddress: String?,
    val assetAmountInputState: AssetAmountInputState?,
) {

    val recipientAddressHeader: TextValue
        get() {
            if (untransformedUserName == null)
                return TextValue.StringRes(
                    id = R.string.common_error_general_title
                )

            return TextValue.SimpleText(
                text = untransformedUserName
            )
        }

    val recipientAddressBody: TextValue
        get() {
            if (untransformedUserAddress == null)
                return TextValue.StringRes(
                    id = R.string.common_error_general_title
                )

            return TextValue.SimpleText(
                text = untransformedUserAddress
            )
        }

    val isCreateQRRequestEnabled: Boolean
        get() {
            val input = assetAmountInputState ?: return false
            val amount = input.amount
            return screenStatus == ScreenStatus.READY_TO_RENDER &&
                !untransformedUserAddress.isNullOrBlank() &&
                untransformedAvatarDrawable != null &&
                !input.error && (amount == null || amount.signum() == 0 ||
                    (amount.signum() > 0 && exactInput(amount, input.token.precision) != null))
        }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun RequestTokenScreen(
    index: Int,
    pagerState: PagerState,
    scrollState: ScrollState,
    state: RequestTokenScreenState,
    onUserAddressClick: (String) -> Boolean,
    onAmountChanged: (BigDecimal) -> Unit,
    onTokenSelect: () -> Unit,
    onCreateRequestClick: () -> Unit,
    onTryAgainClick: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    // We want to request focus ONLY when this page in ViewPager is shown;
    // otherwise requestFocus breaks ViewPager
    val requestFocus by remember {
        derivedStateOf {
            pagerState.currentPageOffsetFraction == 0f &&
                index == pagerState.currentPage
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // As in Send, give large type room for the token beside the amount on a narrow phone.
        val inset = if (LocalDensity.current.fontScale >= 1.5f) {
            ((maxWidth - 308.dp) / 2).coerceIn(6.dp, Dimens.x2)
        } else {
            Dimens.x2
        }
        val formGap = if (maxHeight < 320.dp) Dimens.x1 else Dimens.x2
        Column(Modifier.fillMaxSize()) {
            // The keyboard reduces the pager's height. Keep Create visible while the form scrolls.
            Column(
                modifier = Modifier.weight(1f).verticalScroll(scrollState).padding(vertical = Dimens.x2),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(formGap),
            ) {
                // Allow a rejected draft to be displayed and shortened a digit at a time. The
                // selected token and its validation precision in the view model never change.
                val editor = state.assetAmountInputState?.let { input ->
                    val digits = input.amount?.scale() ?: 0
                    val token = if (input.error && digits > input.token.precision) {
                        input.token.copy(precision = digits)
                    } else {
                        input.token
                    }
                    // A payment request is independent of the receiving wallet's balance.
                    input.copy(token = token, balance = "")
                }
                AssetAmountInput(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = inset),
                    label = stringResource(R.string.portfolio_amount),
                    transaction = true,
                    state = editor,
                    focusRequester = focusRequester,
                    onAmountChange = onAmountChanged,
                    onSelectToken = onTokenSelect,
                    onFocusChange = {},
                )
                val window = LocalWindowInfo.current
                val editable = editor?.let { it.enabled && !it.readOnly } == true
                LaunchedEffect(requestFocus, editable) {
                    if (requestFocus && editable) {
                        // The field is subcomposed while measuring. Let it attach before asking
                        // for focus, including when the page first appears in a new window.
                        snapshotFlow { window.isWindowFocused }.first { it }
                        withFrameNanos { }
                        focusRequester.requestFocus()
                    }
                }
                if (state.screenStatus == ScreenStatus.READY_TO_RENDER) {
                    ReceiveAddress(
                        name = state.untransformedUserName,
                        avatar = state.untransformedAvatarDrawable,
                        address = state.untransformedUserAddress,
                        onCopy = onUserAddressClick,
                    )
                } else {
                    ReceiveLoadingState(state.screenStatus, onTryAgainClick)
                }
            }
            NeonButton(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.x2).padding(top = Dimens.x1, bottom = Dimens.x2),
                size = Size.Large,
                maxLines = Int.MAX_VALUE,
                variant = NeonVariant.Transaction,
                text = stringResource(id = R.string.common_create_qr_request),
                enabled = state.isCreateQRRequestEnabled,
                onClick = onCreateRequestClick
            )
        }
    }
}

@Preview
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun PreviewRequestTokenScreen() {
    RequestTokenScreen(
        index = 0,
        pagerState = rememberPagerState(
            initialPage = 0,
            initialPageOffsetFraction = 0f
        ) {
            2
        },
        scrollState = rememberScrollState(),
        state = RequestTokenScreenState(
            screenStatus = ScreenStatus.READY_TO_RENDER,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null,
            assetAmountInputState = previewAssetAmountInputState
        ),
        onUserAddressClick = { false },
        onAmountChanged = {},
        onTokenSelect = {},
        onCreateRequestClick = {},
        onTryAgainClick = {},
    )
}
