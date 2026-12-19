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

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.components.previewAssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveTokenByQrScreen
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveTokenByQrScreenState

data class RequestTokenConfirmScreenState(
    val screenStatus: ScreenStatus,
    val untransformedQrBitmap: Bitmap?,
    val untransformedUserName: String?,
    val untransformedAvatarDrawable: Drawable?,
    val untransformedUserAddress: String?,
    val assetAmountInputState: AssetAmountInputState?
) {

    val receiveState = ReceiveTokenByQrScreenState(
        screenStatus, untransformedQrBitmap, untransformedUserName, untransformedAvatarDrawable, untransformedUserAddress,
    )

    val userAddressTitle get() = receiveState.userAddressTitle
    val userAddressBody get() = receiveState.userAddressBody
    val isShareQRCodeEnabled get() = receiveState.isShareQRCodeEnabled
}

@Composable
fun RequestTokenConfirmScreen(
    scrollState: ScrollState,
    state: RequestTokenConfirmScreenState,
    onUserAddressClick: (String) -> Boolean,
    onShareCodeClick: () -> Unit,
    onTryAgainClick: () -> Unit
) {
    ReceiveTokenByQrScreen(
        scrollState = scrollState,
        state = state.receiveState,
        onUserAddressClick = onUserAddressClick,
        onShareCodeClick = onShareCodeClick,
        onScanQrClick = {},
        onTryAgainClick = onTryAgainClick,
        scanQrAvailable = false,
        requestedAmount = state.assetAmountInputState,
    )
}

@Preview
@Composable
fun PreviewRequestTokenConfirmScreen() {
    RequestTokenConfirmScreen(
        scrollState = rememberScrollState(),
        state = RequestTokenConfirmScreenState(
            screenStatus = ScreenStatus.READY_TO_RENDER,
            untransformedQrBitmap = null,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null,
            assetAmountInputState = previewAssetAmountInputState
        ),
        onUserAddressClick = { false },
        onShareCodeClick = {},
        onTryAgainClick = {},
    )
}
