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

package jp.co.soramitsu.feature_blockexplorer_api.presentation.screen

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.view.LoadMoreHandler
import jp.co.soramitsu.feature_blockexplorer_api.data.PiHistoryCoverage
import jp.co.soramitsu.feature_blockexplorer_api.domain.HistoryState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.common.presentation.compose.neon.FilledButton
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.common.presentation.compose.neon.ContentCardEndless
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

@OptIn(ExperimentalMaterialApi::class)
@Composable
fun TxHistoryScreenContainer(
    modifier: Modifier,
    historyState: HistoryState,
    onRefreshClick: () -> Unit,
    onHistoryItemClick: (String) -> Unit,
    onMoreHistoryItemRequested: () -> Unit,
) {
    val pullRefreshState = rememberPullRefreshState(
        refreshing = historyState.safeCast<HistoryState.History>()?.pullToRefresh ?: false,
        onRefresh = onRefreshClick
    )
    Box(modifier = modifier.pullRefresh(pullRefreshState, historyState is HistoryState.History)) {
        ContentCardEndless(
            innerPadding = PaddingValues(top = Dimens.x2),
            modifier = Modifier.fillMaxSize(),
        ) {
            TxHistoryScreen(
                historyState = historyState,
                onRefresh = onRefreshClick,
                onHistoryItemClick = onHistoryItemClick,
                onMoreHistoryItemRequested = onMoreHistoryItemRequested,
            )
        }
        PullRefreshIndicator(
            historyState.safeCast<HistoryState.History>()?.pullToRefresh ?: false,
            pullRefreshState,
            Modifier.align(Alignment.TopCenter)
        )
    }
}

@Composable
private fun TxHistoryScreen(
    historyState: HistoryState,
    onRefresh: () -> Unit,
    onHistoryItemClick: (String) -> Unit,
    onMoreHistoryItemRequested: () -> Unit
) {
    when (historyState) {
        HistoryState.Error -> {
            TxHistoryErrorScreen(onRefresh)
        }

        is HistoryState.History -> {
            Column(
                modifier = Modifier
                    .background(color = MaterialTheme.customColors.bgSurface)
                    .fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ReceivedTransfersNote(
                    modifier = Modifier.padding(
                        start = Dimens.x3,
                        end = Dimens.x3,
                        bottom = Dimens.x1,
                    ),
                )
                if (historyState.hasErrorLoadingNew) {
                    Text(
                        modifier = Modifier.padding(top = Dimens.x2),
                        textAlign = TextAlign.Center,
                        text = stringResource(id = R.string.activity_data_not_up_to_date_title),
                        style = MaterialTheme.customTypography.paragraphM,
                        color = MaterialTheme.customColors.fgSecondary
                    )

                    FilledButton(
                        modifier = Modifier
                            .padding(top = Dimens.x2),
                        text = stringResource(id = R.string.common_refresh),
                        onClick = onRefresh,
                        size = Size.ExtraSmall,
                        order = Order.SECONDARY,
                    )
                }
                TxHistoryList(
                    listItems = historyState.events,
                    canLoadMore = !historyState.endReached && !historyState.hasErrorLoadingNew &&
                        !historyState.pullToRefresh,
                    onItemClick = onHistoryItemClick,
                    onLoadMore = onMoreHistoryItemRequested
                )
            }
        }

        HistoryState.Loading -> {
            Box(
                modifier = Modifier
                    .background(color = MaterialTheme.customColors.bgSurface)
                    .fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.customColors.accentPrimary
                )
            }
        }

        HistoryState.NoData -> {
            Box(
                modifier = Modifier
                    .background(color = MaterialTheme.customColors.bgSurface)
                    .fillMaxSize()
                    .padding(horizontal = Dimens.x6),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        textAlign = TextAlign.Center,
                        text = stringResource(id = R.string.activity_empty_content_title),
                        style = MaterialTheme.customTypography.paragraphM,
                        color = MaterialTheme.customColors.fgSecondary
                    )
                    ReceivedTransfersNote(modifier = Modifier.padding(top = Dimens.x2))
                }
            }
        }
    }
}

/**
 * While the PI indexer lists only operations the account signed ([PiHistoryCoverage]), say so
 * calmly wherever account history is shown, so a missing incoming transfer is not mistaken for a
 * lost payment. The note goes away by itself as soon as a history read was answered with
 * received transfers included; no app update is needed for that.
 */
@Composable
fun ReceivedTransfersNote(modifier: Modifier = Modifier) {
    val listsReceivedTransfers by PiHistoryCoverage.listsReceivedTransfers.collectAsState()
    if (listsReceivedTransfers) return
    Text(
        modifier = modifier,
        textAlign = TextAlign.Center,
        text = stringResource(id = R.string.activity_received_transfers_note),
        style = MaterialTheme.customTypography.paragraphS,
        color = MaterialTheme.customColors.fgSecondary,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TxHistoryList(
    listItems: List<EventUiModel>,
    canLoadMore: Boolean,
    onLoadMore: () -> Unit,
    onItemClick: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    val keys = remember(listItems) { historyListKeys(listItems) }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .background(color = MaterialTheme.customColors.bgSurface)
            .fillMaxSize(),
    ) {
        listItems.forEachIndexed { index, event ->
            if (event is EventUiModel.EventTimeSeparatorUiModel) {
                stickyHeader(key = keys[index]) {
                    EventUiModelItem(event = event, onItemClick = onItemClick, modifier = Modifier)
                }
            } else {
                item(key = keys[index]) {
                    EventUiModelItem(
                        event = event,
                        onItemClick = onItemClick,
                        modifier = Modifier.padding(horizontal = Dimens.x3)
                    )
                }
            }
        }
        // A whole batch can have no matches for this token. The scroll position then never
        // changes and cannot trigger another read. Leave the same action as on Activity.
        if (canLoadMore) {
            item("show-more") {
                Box(Modifier.fillMaxWidth().padding(vertical = Dimens.x2), contentAlignment = Alignment.Center) {
                    FilledButton(
                        text = stringResource(R.string.show_more),
                        onClick = onLoadMore,
                        size = Size.ExtraSmall,
                        order = Order.SECONDARY,
                    )
                }
            }
        }
    }

    if (canLoadMore && listItems.isNotEmpty()) {
        LoadMoreHandler(state = listState) { onLoadMore() }
    }
}

@Composable
private fun EventUiModelItem(
    modifier: Modifier,
    event: EventUiModel,
    onItemClick: (String) -> Unit,
) {
    Spacer(
        modifier = Modifier
            .background(MaterialTheme.customColors.bgSurface)
            .fillMaxWidth()
            .height(Dimens.x1)
    )
    TxHistoryListItem(
        modifier = modifier,
        onTxHistoryItemClick = onItemClick,
        eventUiModel = event,
    )
}
