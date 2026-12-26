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

package jp.co.soramitsu.common_wallet.presentation.compose.components

import androidx.core.net.toUri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.common_wallet.presentation.compose.rankWidth
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.previewAssetItemCardStateList
import jp.co.soramitsu.ui_core.component.asset.Asset
import jp.co.soramitsu.ui_core.component.asset.AssetHolding
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * A held asset: the liquid amount is the row's figure at the end, its value and change small under it. The line under
 * the name is the symbol and the notes on the holding.
 */
@Composable
fun AssetItem(
    assetState: AssetItemCardState,
    testTag: String,
    onClick: (String) -> Unit,
) {
    AssetHolding(
        modifier = Modifier
            .testTagAsId(testTag)
            .padding(horizontal = Dimens.x3),
        icon = assetState.tokenIcon.toUri(),
        tokenBadge = { TokenBadge(assetState.tokenId, assetState.tokenSymbol, assetState.tokenIcon, Dimens.AssetIconSize) },
        name = assetState.tokenName,
        subtitle = holdingNotes(assetState),
        amount = assetState.assetAmount,
        fiat = assetState.assetFiatAmount,
        change = assetState.fiatChange,
        onClick = { onClick.invoke(assetState.tokenId) },
    )
}

/**
 * The symbol, and the notes on the holding. When the account holds more of the asset than it can send now, the line
 * names it ("XOR · 110 XOR frozen"), so that locked funds do not look lost. A token Polkaswap does not list says so on
 * the same line ("ABC · Not listed by Polkaswap").
 */
@Composable
private fun holdingNotes(assetState: AssetItemCardState): String = listOfNotNull(
    assetState.tokenSymbol.takeIf(String::isNotBlank),
    assetState.frozenAmount?.let { stringResource(R.string.asset_frozen_amount_suffix, it) },
    stringResource(R.string.asset_not_listed_suffix).takeIf { assetState.notListed },
).joinToString(" ")

/** A numbered market row (Explore, all currencies): a price and its market figures, no amount held. */
@Composable
fun AssetItemEnumerated(
    modifier: Modifier = Modifier,
    assetState: AssetItemCardState,
    number: String,
    testTag: String,
    onClick: (String) -> Unit,
    beforeFigures: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier
                .wrapContentHeight()
                .width(rankWidth(number)),
            text = number,
            maxLines = 1,
            textAlign = TextAlign.Center,
            style = MaterialTheme.customTypography.textXSBold,
            color = MaterialTheme.customColors.fgSecondary,
        )
        Asset(
            modifier = Modifier
                .testTagAsId(testTag),
            icon = assetState.tokenIcon.toUri(),
            tokenBadge = { TokenBadge(assetState.tokenId, assetState.tokenSymbol, assetState.tokenIcon, Dimens.AssetIconSize) },
            name = assetState.tokenName,
            balance = assetState.assetAmount,
            symbol = "",
            fiat = assetState.assetFiatAmount,
            change = assetState.fiatChange,
            onClick = { onClick.invoke(assetState.tokenId) },
            beforeFigures = beforeFigures,
        )
    }
}

@Composable
@Preview(showBackground = true)
private fun PreviewAssetItemEnumerated() {
    AssetItemEnumerated(
        assetState = previewAssetItemCardStateList.first(),
        number = "123",
        testTag = "",
        onClick = {},
    )
}
