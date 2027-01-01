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

package jp.co.soramitsu.feature_ecosystem_impl.presentation.explore

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.presentation.compose.components.LoadingRows
import jp.co.soramitsu.common.presentation.compose.components.NothingFoundText
import jp.co.soramitsu.common.presentation.compose.neon.ContentCard
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.common_wallet.presentation.compose.BasicPoolListItem
import jp.co.soramitsu.common_wallet.presentation.compose.BasicPoolListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.components.AssetItemEnumerated
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.LARGE_TEXT
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.StatsTags
import jp.co.soramitsu.feature_ecosystem_impl.R
import jp.co.soramitsu.ui_core.component.item.CategoryItem
import jp.co.soramitsu.ui_core.lit.LitSparkline
import jp.co.soramitsu.ui_core.lit.PearlChartPerformance
import jp.co.soramitsu.ui_core.lit.litStanding
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/** Explore: the prediction markets, then the tokens and the pools that hold the most. The rest is in the search. */
@Composable
internal fun ExplorePage(
    state: ExplorePageState,
    marketsVisible: Boolean,
    scrollState: ScrollState,
    onMarketsClicked: () -> Unit,
    onTokenClicked: (String) -> Unit,
    onPoolClicked: (StringPair) -> Unit,
    onCreatePoolClicked: () -> Unit,
    onCompare: (() -> Unit)? = null,
) {
    val motion = LocalFx.current.litMotion && !PearlChartPerformance.isSlow
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(start = Dimens.x2, end = Dimens.x2, top = Dimens.x1, bottom = Dimens.x5),
        verticalArrangement = Arrangement.spacedBy(Dimens.x2),
    ) {
        state.network?.let { NetworkCard(it, Modifier.litStanding(motion, leans = true)) }
        if (marketsVisible) {
            CategoryItem(
                modifier = Modifier
                    .litStanding(motion)
                    .testTagAsId("ExploreMarkets")
                    .fillMaxWidth(),
                title = stringResource(R.string.wallet_market_market_title),
                subtitle = stringResource(R.string.polkamarkt_title),
                icon = R.drawable.ic_chevron_right_24,
                onClick = onMarketsClicked,
            )
        }
        ExploreCard(
            title = stringResource(R.string.common_currencies),
            modifier = Modifier.litStanding(motion, leans = true),
            isLoading = state.tokensLoading,
            isEmpty = state.tokens.isEmpty(),
            headerEnd = {
                if (onCompare != null && !state.tokensLoading) {
                    Text(
                        text = stringResource(R.string.explore_compare),
                        style = MaterialTheme.customTypography.textSBold,
                        color = MaterialTheme.customColors.accentPrimary,
                        modifier = Modifier.testTag("ExploreCompare")
                            .clickable(role = Role.Button, onClick = onCompare)
                            .padding(vertical = 14.dp, horizontal = 6.dp),
                    )
                }
            },
        ) {
            if (!state.tokensLoading && !state.pricesKnown) {
                Text(
                    text = stringResource(R.string.tx_outcome_quote_unavailable),
                    style = MaterialTheme.customTypography.textXSBold,
                    color = MaterialTheme.customColors.fgSecondary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // The figures need the room when the text is large.
            val roomForLines = LocalDensity.current.fontScale < LARGE_TEXT
            state.tokens.forEachIndexed { index, (number, token) ->
                val line = state.lines[token.tokenId].takeIf { roomForLines && state.pricesKnown }
                AssetItemEnumerated(
                    modifier = Modifier.padding(vertical = Dimens.x1),
                    assetState = token,
                    number = number,
                    testTag = "ExploreToken",
                    onClick = onTokenClicked,
                    beforeFigures = line?.let {
                        {
                            LitSparkline(
                                curve = it,
                                motion = !LocalFx.current.reduceMotion,
                                modifier = Modifier.padding(horizontal = 8.dp).size(48.dp, 26.dp).testTag(StatsTags.SPARKLINE),
                                delayMillis = 60 * index,
                            )
                        }
                    },
                )
            }
        }
        ExploreCard(
            title = stringResource(R.string.common_pools),
            modifier = Modifier.litStanding(motion, leans = true),
            isLoading = state.poolsLoading,
            isEmpty = state.pools.isEmpty(),
            headerEnd = {
                Box(
                    modifier = Modifier
                        .testTagAsId("ExploreCreatePool")
                        .heightIn(min = Dimens.x6)
                        .clickable(role = Role.Button, onClick = onCreatePoolClicked),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = stringResource(R.string.explore_create_pool),
                        style = MaterialTheme.customTypography.textSBold,
                        color = MaterialTheme.customColors.accentPrimary,
                        textAlign = TextAlign.End,
                    )
                }
            },
        ) {
            state.pools.forEach { pool ->
                BasicPoolListItem(
                    modifier = Modifier.padding(vertical = Dimens.x1),
                    state = pool,
                    onPoolClick = onPoolClicked,
                )
            }
        }
    }
}

/** The rows keep this much more room at their start than at their end, for the rank numbers. */
private val TITLE_START = Dimens.x3 - Dimens.x1_2

@Composable
private fun ExploreCard(
    title: String,
    isLoading: Boolean,
    isEmpty: Boolean,
    headerEnd: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    rows: @Composable () -> Unit,
) {
    ContentCard(
        modifier = modifier.fillMaxWidth(),
        innerPadding = PaddingValues(
            start = Dimens.x1_2,
            end = Dimens.x3,
            top = Dimens.x2,
            bottom = Dimens.x2,
        ),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimens.x6)
                    .padding(start = TITLE_START),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.x2),
            ) {
                Text(
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    text = title,
                    style = MaterialTheme.customTypography.headline2,
                    color = MaterialTheme.customColors.fgPrimary,
                )
                headerEnd()
            }
            when {
                isLoading -> LoadingRows(
                    description = stringResource(R.string.common_loading),
                    modifier = Modifier.padding(start = Dimens.x1_2),
                )
                isEmpty -> Box(Modifier.padding(start = TITLE_START)) { NothingFoundText() }
                else -> rows()
            }
        }
    }
}

private val previewTokens = listOf(
    AssetItemCardState(DEFAULT_ICON_URI, "0", "SORA", "", "$21,200", "$0.0000012", "+3.1%"),
    AssetItemCardState(DEFAULT_ICON_URI, "1", "SORA Validator Token", "", "$15,900", "$0.00034", "-1.2%"),
)

private val previewPools = listOf(
    BasicPoolListItemState("0" to "1", "", DEFAULT_ICON_URI, DEFAULT_ICON_URI, "XOR-VAL", "$15,900", "12.5%"),
    BasicPoolListItemState("2" to "3", "", DEFAULT_ICON_URI, DEFAULT_ICON_URI, "XSTUSD-PSWAP", "$1,200", ""),
)

@Composable
private fun PreviewPage(state: ExplorePageState) = ExplorePage(state, true, rememberScrollState(), {}, {}, {}, {})

@Preview
@Composable
private fun PreviewExplorePagePriced() = PreviewPage(
    ExplorePageState(
        tokens = previewTokens.mapIndexed { index, token -> "${index + 1}" to token },
        pools = previewPools.mapIndexed { index, pool -> pool.copy(number = "${index + 1}") },
        pricesKnown = true,
        isLoading = false,
    )
)

@Preview
@Composable
private fun PreviewExplorePageWithoutPrices() = PreviewPage(
    ExplorePageState(
        tokens = previewTokens.map { "" to it.copy(assetAmount = "XOR", assetFiatAmount = "", fiatChange = "") },
        pools = previewPools.map { it.copy(text2 = "1.25M XOR", text3 = "") },
        isLoading = false,
    )
)

@Preview
@Composable
private fun PreviewExplorePageLoading() = PreviewPage(ExplorePageState())
