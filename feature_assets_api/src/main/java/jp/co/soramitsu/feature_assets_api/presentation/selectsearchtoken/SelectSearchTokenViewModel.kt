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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.isMatchFilter
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetsToCardState
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

@HiltViewModel
class SelectSearchTokenViewModel @Inject constructor(
    private val interactor: AssetsInteractor,
    private val numbersFormatter: NumbersFormatter,
) : ViewModel() {

    private val _state = MutableStateFlow(SelectSearchAssetState(emptyList(), loading = true))
    val state = _state.asStateFlow()

    private var searchTokenFilter = emptySearchTokenFilter
    private var assets = emptyList<Asset>()

    init {
        observeAssets()
    }

    fun retry() {
        if (!_state.value.failed) return
        _state.value = SelectSearchAssetState(emptyList(), loading = true, appliedFilter = searchTokenFilter)
        observeAssets()
    }

    private fun observeAssets() {
        viewModelScope.launch {
            flow { emitAll(interactor.subscribeAssetsActiveOfCurAccount()) }
                .catch { error ->
                    if (error is CancellationException) throw error
                    WalletDiagnostics.recordException(error)
                    assets = emptyList()
                    _state.value = SelectSearchAssetState(emptyList(), failed = true, appliedFilter = searchTokenFilter)
                }
                .collect {
                    assets = it.toList()
                    reCalcFilter(loading = false)
                }
        }
    }

    fun onFilterChange(value: SearchTokenFilter) {
        searchTokenFilter = value
        reCalcFilter()
    }

    private fun reCalcFilter(loading: Boolean = _state.value.loading) {
        val allowed = searchTokenFilter.tokenIds.toHashSet()
        val eligible = if (allowed.isEmpty() && !searchTokenFilter.restrictToTokenIds) assets
        else assets.filter { it.token.id in allowed }

        // A search can hide the other token with the same ticker. Keep the ID visible in that case.
        val ambiguous = eligible.groupingBy { it.token.symbol.uppercase() }.eachCount()
            .filterValues { it > 1 }.keys
        val query = searchTokenFilter.filter.trim()
        val matches = if (query.isEmpty()) eligible else eligible.filter { it.token.isMatchFilter(query) }
        // The shared mapper takes one precision cap per list. Preserve every token's smallest unit.
        val precision = matches.maxOfOrNull { it.token.precision } ?: 0
        _state.value = _state.value.copy(
            list = mapAssetsToCardState(matches, numbersFormatter, precision),
            loading = loading,
            appliedFilter = searchTokenFilter,
            ambiguousSymbols = ambiguous,
        )
    }
}
