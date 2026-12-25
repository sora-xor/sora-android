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

package jp.co.soramitsu.feature_assets_impl.presentation.screens.assetdetails

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common_wallet.presentation.compose.assetdetails.AssetDetailsBalanceCard
import jp.co.soramitsu.common_wallet.presentation.compose.assetdetails.AssetDetailsRecentActivityCard
import jp.co.soramitsu.common_wallet.presentation.compose.assetdetails.AssetDetailsTokenPriceCard
import jp.co.soramitsu.common_wallet.presentation.compose.assetdetails.AssetIdCard
import jp.co.soramitsu.common_wallet.presentation.compose.states.PoolsListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.states.PoolsListState
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.assetdetails.AssetDetailsPooledCard
import jp.co.soramitsu.feature_assets_impl.presentation.states.AssetCardStateData
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.ui_core.resources.Dimens

@Composable
internal fun AssetDetailsScreen(
    stateData: AssetCardStateData,
    scrollState: ScrollState,
    onBalanceClick: () -> Unit,
    onSendClick: () -> Unit,
    onReceiveClick: () -> Unit,
    onSwapClick: () -> Unit,
    onPoolClick: (StringPair) -> Unit,
    onRecentClick: () -> Unit,
    onHistoryItemClick: (String) -> Unit,
    onAssetIdClick: () -> Unit,
    onBridgeClick: () -> Unit = {},
    market: RangedStats<TokenMarket>? = null,
    onRange: (StatsRange) -> Unit = {},
) {
    if (stateData.xorBalance != null) {
        XorBalancesDialog(
            state = stateData.xorBalance,
            onClick = onBalanceClick,
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
    ) {
        AssetDetailsTokenPriceCard(
            tokenName = stateData.tokenName,
            tokenSymbol = stateData.tokenSymbol,
            tokenPrice = stateData.price,
            tokenPriceChange = stateData.priceChange,
            iconUri = stateData.tokenIcon,
            assetId = stateData.tokenId,
            market = market,
            onRange = onRange,
        )
        Spacer(modifier = Modifier.size(Dimens.x2))
        AssetDetailsBalanceCard(
            amount = stateData.transferableBalance,
            amountFiat = stateData.transferableBalanceFiat,
            frozenAmount = stateData.frozenBalance,
            frozenAmountFiat = stateData.frozenBalanceFiat,
            lockedNote = stateData.lockedNote,
            isTransferableAmountAvailable = stateData.isTransferableBalanceAvailable,
            onSendClick = onSendClick,
            onReceiveClick = onReceiveClick,
            onSwapClick = onSwapClick,
            onBalanceClick = onBalanceClick,
            onBridgeClick = if (stateData.bridgeAvailable) onBridgeClick else null,
        )
        if (stateData.poolsState.pools.isNotEmpty()) {
            Spacer(modifier = Modifier.size(Dimens.x2))
            AssetDetailsPooledCard(
                title = stateData.poolsCardTitle,
                state = stateData.poolsState,
                onPoolClick = onPoolClick,
            )
        }
        if (stateData.events.isNotEmpty()) {
            Spacer(modifier = Modifier.size(Dimens.x2))
            AssetDetailsRecentActivityCard(
                events = stateData.events,
                onShowMoreActivity = onRecentClick,
                onHistoryItemClick = onHistoryItemClick,
            )
        }
        Spacer(modifier = Modifier.size(Dimens.x2))
        AssetIdCard(
            id = stateData.tokenId,
            onClick = onAssetIdClick,
        )
        Spacer(modifier = Modifier.size(Dimens.x2))
    }
}

@Composable
@Preview
private fun PreviewAssetDetailsScreen01() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) {
        AssetDetailsScreen(
            AssetCardStateData(
                "tokenId",
                "tokenName",
                DEFAULT_ICON_URI,
                "XOR",
                "$12.3",
                "+4%",
                "12314324.13",
                "$879.12",
                "123.123",
                "$99.9",
                null,
                "title",
                PoolsListState(
                    listOf(
                        PoolsListItemState(
                            token1Icon = DEFAULT_ICON_URI,
                            token2Icon = DEFAULT_ICON_URI,
                            poolAmounts = "123.456",
                            poolToken1Symbol = "XOR",
                            poolToken2Symbol = "VAL",
                            fiat = "$7908",
                            fiatChange = "+23.1 %",
                            tokenIds = "" to "",
                            rewardTokenIconsList = emptyList()
                        ),
                    )
                ),
                "456",
                true,
                true,
                emptyList(),
            ),
            rememberScrollState(),
            {}, {}, {}, {}, {}, {}, {}, {}
        )
    }
}

@Composable
@Preview
private fun PreviewAssetDetailsScreen02() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentHeight()
    ) {
        AssetDetailsScreen(
            AssetCardStateData(
                "tokenId",
                "tokenName",
                DEFAULT_ICON_URI,
                "XOR",
                "$12.3",
                "+4%",
                "12314324.13",
                "$879.12",
                "123.123",
                "$99.9",
                null,
                "title",
                PoolsListState(
                    listOf(
                        PoolsListItemState(
                            token1Icon = DEFAULT_ICON_URI,
                            token2Icon = DEFAULT_ICON_URI,
                            poolAmounts = "123.456",
                            poolToken1Symbol = "XOR",
                            poolToken2Symbol = "VAL",
                            fiat = "$7908",
                            fiatChange = "+23.1 %",
                            tokenIds = "" to "",
                            rewardTokenIconsList = emptyList()
                        ),
                    )
                ),
                "456",
                true,
                true,
                listOf(
                    EventUiModel.EventTxUiModel.EventTransferInUiModel(
                        "hash",
                        123123123,
                        TransactionStatus.COMMITTED,
                        DEFAULT_ICON_URI,
                        "address",
                        "12.12.1970",
                        "123.456",
                        "$78.23",
                    )
                ),
            ),
            rememberScrollState(),
            {}, {}, {}, {}, {}, {}, {}, {}
        )
    }
}
