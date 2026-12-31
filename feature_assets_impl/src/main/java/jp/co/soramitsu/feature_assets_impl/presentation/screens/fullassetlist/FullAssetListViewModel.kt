/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: BSD-4-Clause

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

Redistributions of source code must retain the above copyright notice, this list
of conditions and the following disclaimer.
Redistributions in binary form must reproduce the above copyright notice, this
list of conditions and the following disclaimer in the documentation and/or other
materials provided with the distribution.

All advertising materials mentioning features or use of this software must display
the following acknowledgement: This product includes software developed by Polka Biome
Ltd., SORA, and Polkaswap.

Neither the name of the Polka Biome Ltd. nor the names of its contributors may be used
to endorse or promote products derived from this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY Polka Biome Ltd. AS IS AND ANY EXPRESS OR IMPLIED WARRANTIES,
INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL Polka Biome Ltd. BE LIABLE FOR ANY
DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING,
BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS;
OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT,
STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE
USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
*/

package jp.co.soramitsu.feature_assets_impl.presentation.screens.fullassetlist

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.isMatchFilter
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetsToCardState
import jp.co.soramitsu.common_wallet.presentation.compose.util.AmountFormat
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.presentation.states.FullAssetListState
import jp.co.soramitsu.ui_core.R
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class FullAssetListViewModel @Inject constructor(
    private val assetsInteractor: AssetsInteractor,
    private val assetsRouter: AssetsRouter,
    private val numbersFormatter: NumbersFormatter,
) : BaseViewModel() {

    private val thresholdBalance: Double = 1.0
    private val filter = MutableStateFlow("")
    private val emptyState = FullAssetListState(false, "", emptyList(), emptyList())
    private val _state = MutableStateFlow(emptyState)
    val state = _state.asStateFlow()

    init {
        _toolbarState.value = SoramitsuToolbarState(
            basic = BasicToolbarState(
                title = "",
                navIcon = R.drawable.ic_cross_24,
                actionLabel = jp.co.soramitsu.common.R.string.common_edit,
                searchValue = "",
                searchEnabled = true,
                searchPlaceholder = jp.co.soramitsu.common.R.string.search_token_placeholder,
            ),
            type = SoramitsuToolbarType.Small(),
        )
        viewModelScope.launch {
            guarded {
                assetsInteractor.flowCurSoraAccount()
                    .distinctUntilChangedBy { it.substrateAddress }
                    .collectLatest { account ->
                        _state.value = emptyState
                        guarded { observeAccount(account) }
                    }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private suspend fun observeAccount(account: SoraAccount) = coroutineScope {
        // Creates missing rows for this wallet. Only the live queries below supply displayed balances.
        guarded { assetsInteractor.getWhitelistAssets(account) }
        val queries = filter.debounce { if (it.isEmpty()) 0L else 400L }
            .stateIn(this, SharingStarted.Eagerly, filter.value)
        val listed = queries.map { it.isNotEmpty() }.distinctUntilChanged().flatMapLatest { search ->
            // Switch Room queries only when entering or leaving search, never per keystroke.
            assetsInteractor.subscribeAssetsOfAccount(account, includeHidden = search)
                .catch {
                    onError(it)
                    emit(emptyList())
                }
                .map { search to it }
        }
        val notListed = assetsInteractor.subscribeAssetsNotListedOfAccount(account)
            .onStart { emit(emptyList()) }
            .catch { onError(it) }
            .distinctUntilChanged()
        combine(listed, notListed, queries) { (search, assets), held, query ->
            // Never retain hidden rows while waiting for the visible-only query (or vice versa).
            val current = if (search == query.isNotEmpty()) assets else emptyList()
            buildState(current, held, query)
        }.collect { _state.value = it }
    }

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.let {
            it.copy(basic = it.basic.copy(searchValue = value))
        }
        filter.value = value.trim().lowercase()
    }

    private fun buildState(assets: List<Asset>, notListed: List<Asset>, query: String): FullAssetListState {
        val search = query.isNotEmpty()
        // Room can briefly emit a token in both queries during a listing change. Keep only its marked row.
        val unlistedIds = notListed.mapTo(hashSetOf()) { it.token.id }
        val listed = if (!search && notListed.isEmpty()) assets else assets.filter {
            it.token.id !in unlistedIds && (!search || it.token.isMatchFilter(query))
        }
        val held = if (search) notListed.filter { it.token.isMatchFilter(query) } else notListed
        val (top, bottom) = if (search) {
            // Same visibility rule as AssetDao's visible-only query.
            listed.partition { it.visibility || !it.token.isHidable }
        } else {
            listed.partition { (it.fiat ?: 0.0) >= thresholdBalance }
        }
        val marked = mapAssetsToCardState(held, numbersFormatter).map { it.copy(notListed = true) }
        return FullAssetListState(
            searchMode = search,
            topList = mapAssetsToCardState(top, numbersFormatter) + marked,
            bottomList = mapAssetsToCardState(bottom, numbersFormatter),
            fiatSum = headerSum(listed, held),
        )
    }

    /**
     * The list's total as its rows print values: "<$0.01" for a positive total under a cent, nothing when none of the
     * listed holdings has a price (never "$0" over rows that show no value). Nothing either when the priced rows are
     * all empty while a token that is held has no price: that list is not worth "$0", its worth is not known.
     */
    private fun headerSum(assets: List<Asset>, alsoShown: List<Asset>): String {
        var sum = 0.0
        var symbol: String? = null
        for (asset in assets) {
            val value = asset.fiat ?: continue
            val currency = asset.token.fiatSymbol.orEmpty()
            if (symbol != null && symbol != currency) return ""
            symbol = currency
            sum += value
        }
        if (symbol == null || !sum.isFinite()) return ""
        // A reserved or frozen balance counts as held even with no transferable amount.
        if (sum <= 0.0 && (assets.any { it.heldWithoutPrice() } || alsoShown.any { it.heldWithoutPrice() })) return ""
        return AmountFormat.fiatAtLeastCent(sum, symbol, numbersFormatter)
    }

    private fun Asset.heldWithoutPrice() =
        fiat == null && (balance.transferable.signum() > 0 || balance.total.signum() > 0)

    override fun onAction() {
        assetsRouter.showFullAssetsSettings()
    }

    fun onAssetClick(tokenId: String) {
        assetsRouter.showAssetDetails(tokenId)
    }
}
