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
import java.util.Locale
import javax.inject.Inject
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetToCardState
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
    private var assets = emptyMap<String, Choice?>()
    private var allowedIds: Set<String>? = null
    private var eligible = emptyList<Choice>()
    private var ambiguous = emptySet<String>()
    private var locale = Locale.getDefault()

    private class Choice(val asset: Asset) {
        private var fields: Array<String>? = null
        var card: AssetItemCardState? = null

        fun matches(query: String): Boolean {
            if (query.isEmpty()) return true
            val search = fields ?: with(asset.token) {
                arrayOf(name.lowercase(), symbol.lowercase(), id.lowercase()).also { fields = it }
            }
            return search.any { query in it }
        }
    }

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
                    replaceAssets(emptyList())
                    _state.value = SelectSearchAssetState(emptyList(), failed = true, appliedFilter = searchTokenFilter)
                }
                .collect {
                    replaceAssets(it)
                    reCalcFilter(loading = false)
                }
        }
    }

    fun onFilterChange(value: SearchTokenFilter) {
        val idsChanged = value.tokenIds != searchTokenFilter.tokenIds
        val eligibilityChanged = idsChanged || value.restrictToTokenIds != searchTokenFilter.restrictToTokenIds
        // The caller can reuse its list. An in-place edit must never widen the current selection.
        searchTokenFilter = value.copy(tokenIds = if (idsChanged) value.tokenIds.toList() else searchTokenFilter.tokenIds)
        if (eligibilityChanged) {
            // An explicit empty allowlist means no choices. Null means unrestricted.
            allowedIds = searchTokenFilter.tokenIds.takeIf { it.isNotEmpty() || value.restrictToTokenIds }?.toHashSet()
            updateEligibility()
        }
        reCalcFilter()
    }

    private fun replaceAssets(snapshot: List<Asset>) {
        // The ID is both the selectable identity and the Compose key. Do not choose between conflicting rows.
        val unique = LinkedHashMap<String, Choice?>(snapshot.size)
        for (asset in snapshot) {
            val id = asset.token.id
            if (id.isBlank()) continue
            // Asset.balance is mutable. Compare against a frozen copy before reusing any formatted values.
            unique[id] = if (id in unique || asset.token.precision !in 0..255) {
                null
            } else {
                assets[id]?.takeIf { it.asset == asset } ?: Choice(asset.copy())
            }
        }
        assets = unique
        updateEligibility()
    }

    private fun updateEligibility() {
        val allowed = allowedIds
        val previous = eligible
        eligible = assets.values.mapNotNull { choice -> choice?.takeIf { allowed == null || it.asset.token.id in allowed } }
        val sameSymbols = previous.size == eligible.size && eligible.indices.all {
            previous[it].asset.token.symbol == eligible[it].asset.token.symbol
        }
        if (sameSymbols) return

        // A search can hide the other token with the same ticker. Keep the ID visible in that case.
        ambiguous = eligible.groupingBy { it.asset.token.symbol.uppercase() }.eachCount()
            .filterValues { it > 1 }.keys
    }

    private fun reCalcFilter(loading: Boolean = _state.value.loading) {
        val currentLocale = Locale.getDefault()
        if (locale != currentLocale) {
            locale = currentLocale
            assets.values.forEach { it?.card = null }
        }
        val query = searchTokenFilter.filter.trim().lowercase()
        val matches = eligible.mapNotNull { choice ->
            if (!choice.matches(query)) return@mapNotNull null
            choice.card ?: mapAssetToCardState(choice.asset, numbersFormatter).also { choice.card = it }
        }
        _state.value = _state.value.copy(
            list = matches,
            loading = loading,
            appliedFilter = searchTokenFilter,
            ambiguousSymbols = ambiguous,
        )
    }
}
