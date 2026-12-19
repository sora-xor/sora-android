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

package jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Divider
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.components.LoadingRows
import jp.co.soramitsu.common.presentation.compose.components.transactionSurface
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.ui_core.theme.customTypography

/** Token choice in Send, Request and Swap. The list owns its scroll position independently of the form. */
@Composable
fun TransactionTokenPicker(
    searchTokenFilter: SearchTokenFilter,
    selectedTokenId: String?,
    viewModel: SelectSearchTokenViewModel = hiltViewModel(),
    onAssetSelect: (String) -> Unit,
) {
    val state = viewModel.state.collectAsStateWithLifecycle().value
    LaunchedEffect(searchTokenFilter) { viewModel.onFilterChange(searchTokenFilter) }
    val query = searchTokenFilter.filter.trim()
    val colors = MaterialTheme.neon
    // A new search should start at the first match. A balance update should keep the current position.
    key(query) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().imePadding().padding(16.dp)
                .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.transactionSurface)
                .selectableGroup(),
        ) {
            when {
                // Never offer a stale row while Swap changes which side is being chosen.
                state.loading || state.appliedFilter != searchTokenFilter -> item {
                    LoadingRows(description = stringResource(R.string.common_loading))
                }
                state.failed || state.list.isEmpty() -> item {
                    val message = when {
                        state.failed -> R.string.wallet_assets_unavailable
                        query.isNotEmpty() -> R.string.search_empty_state
                        else -> R.string.asset_picker_empty
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(message), style = MaterialTheme.customTypography.textM, color = colors.textSecondary)
                        if (state.failed) {
                            TextButton(onClick = viewModel::retry, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.common_try_again), color = colors.redText)
                            }
                        }
                    }
                }
                else -> itemsIndexed(state.list, key = { _, asset -> asset.tokenId }) { index, asset ->
                    if (index != 0) Divider(Modifier.padding(horizontal = 16.dp), color = colors.hairline)
                    TokenChoice(
                        asset = asset,
                        selected = selectedTokenId == asset.tokenId,
                        showId = asset.tokenSymbol.uppercase() in state.ambiguousSymbols ||
                            query.startsWith("0x", ignoreCase = true),
                        onSelect = { onAssetSelect(asset.tokenId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TokenChoice(asset: AssetItemCardState, selected: Boolean, showId: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.neon
    val type = MaterialTheme.customTypography
    val amount = asset.assetAmount.removeSuffix(" ${asset.tokenSymbol}")
    val name = listOfNotNull(
        asset.tokenName.takeUnless { it.equals(asset.tokenSymbol, ignoreCase = true) },
        asset.frozenAmount?.let { stringResource(R.string.asset_frozen_amount_suffix, it) },
        stringResource(R.string.asset_not_listed_suffix).takeIf { asset.notListed },
    ).joinToString(" ")
    Row(
        Modifier.fillMaxWidth().testTagAsId("${asset.tokenSymbol}Element")
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TokenBadge(asset.tokenId, asset.tokenSymbol, asset.tokenIcon, 36.dp, besideSymbol = true)
        Column(Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val measurer = rememberTextMeasurer()
                val symbolWidth = measurer.measure(asset.tokenSymbol, type.textMBold).size.width
                val figureWidth = maxOf(
                    measurer.measure(amount, type.textMBold).size.width,
                    measurer.measure(asset.assetFiatAmount, type.textS).size.width,
                )
                val gap = with(LocalDensity.current) { (if (selected) 40.dp else 12.dp).roundToPx() }
                val labelWidth = maxOf(symbolWidth + gap, with(LocalDensity.current) { 96.dp.roundToPx() })
                val stacked = LocalDensity.current.fontScale >= 1.4f || labelWidth + figureWidth > constraints.maxWidth
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(asset.tokenSymbol, Modifier.weight(1f, fill = false), style = type.textMBold, color = colors.textPrimary)
                                if (selected) {
                                    Icon(
                                        painterResource(R.drawable.ic_checkmark_24), contentDescription = null,
                                        modifier = Modifier.size(20.dp), tint = colors.redText,
                                    )
                                }
                            }
                            if (name.isNotBlank()) Text(name, style = type.textS, color = colors.textSecondary)
                        }
                        if (!stacked) TokenBalance(amount, asset.assetFiatAmount, Alignment.End)
                    }
                    if (stacked) TokenBalance(amount, asset.assetFiatAmount, Alignment.Start)
                }
            }
            if (showId) {
                Text(
                    asset.tokenId, Modifier.padding(top = 4.dp),
                    style = type.textS, fontFamily = FontFamily.Monospace, color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun TokenBalance(amount: String, fiat: String, alignment: Alignment.Horizontal) {
    Column(horizontalAlignment = alignment) {
        Text(amount, style = MaterialTheme.customTypography.textMBold, color = MaterialTheme.neon.textPrimary)
        if (fiat.isNotBlank()) Text(fiat, style = MaterialTheme.customTypography.textS, color = MaterialTheme.neon.textSecondary)
    }
}
