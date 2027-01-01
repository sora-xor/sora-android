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
import java.util.Locale
import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetToCardState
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
        val listedCatalog = Catalog(notListed = false)
        val heldCatalog = Catalog(notListed = true)
        val queries = filter.debounce { if (it.isEmpty()) 0L else 400L }
            .stateIn(this, SharingStarted.Eagerly, filter.value)
        val listed = queries.map { it.isNotEmpty() }.distinctUntilChanged().flatMapLatest { search ->
            // Switch Room queries only when entering or leaving search, never per keystroke.
            assetsInteractor.subscribeAssetsOfAccount(account, includeHidden = search)
                .catch {
                    onError(it)
                    emit(emptyList())
                }
                .map { listedCatalog.replace(it) }
                .distinctUntilChanged { old, new -> old === new }
                .map { search to it }
        }
        val notListed = assetsInteractor.subscribeAssetsNotListedOfAccount(account)
            .onStart { emit(emptyList()) }
            .catch { onError(it) }
            .map { heldCatalog.replace(it) }
            .distinctUntilChanged { old, new -> old === new }
        combine(listed, notListed, queries) { (search, assets), held, query ->
            // Never retain hidden rows while waiting for the visible-only query (or vice versa).
            val current = if (search == query.isNotEmpty()) assets else emptyMap()
            buildState(current, held, query)
        }.collect { _state.value = it }
    }

    override fun onToolbarSearch(value: String) {
        _toolbarState.value = toolbarState.value?.let {
            it.copy(basic = it.basic.copy(searchValue = value))
        }
        filter.value = value.trim().lowercase()
    }

    // Each account owns one catalog per query source. Keep only its latest rows. A null
    // entry reserves an ambiguous ID so it cannot reappear as a listed token during a transition.
    private class Catalog(private val notListed: Boolean) {
        private var rows = emptyMap<String, Row?>()
        private var locale = Locale.getDefault()

        fun replace(snapshot: List<Asset>): Map<String, Row?> {
            // Room can invalidate both queries for a single changed balance. Compare in
            // display order since Map equality would discard a drag that only reorders tokens.
            val currentLocale = Locale.getDefault()
            if (rows.size == snapshot.size && locale == currentLocale) {
                val previous = rows.values.iterator()
                if (snapshot.all { previous.next()?.asset == it }) return rows
            }
            locale = currentLocale
            val next = LinkedHashMap<String, Row?>(snapshot.size)
            for (asset in snapshot) {
                val id = asset.token.id
                if (id.isBlank()) continue
                next[id] = when {
                    id in next || asset.token.precision !in 0..255 -> null
                    // Asset.balance can change in place, and Asset.fiat is lazy. Freeze both together.
                    else -> rows[id]?.takeIf { it.asset == asset } ?: Row(asset.copy(), notListed)
                }
            }
            rows = next
            return next
        }
    }

    private class Row(val asset: Asset, private val notListed: Boolean) {
        private val fields by lazy(LazyThreadSafetyMode.NONE) {
            with(asset.token) { arrayOf(name.lowercase(), symbol.lowercase(), id.lowercase()) }
        }
        private var card: AssetItemCardState? = null
        private var locale: Locale? = null

        fun matches(query: String) = query.isEmpty() || fields.any { query in it }

        fun card(formatter: NumbersFormatter, currentLocale: Locale): AssetItemCardState {
            card?.takeIf { locale == currentLocale }?.let { return it }
            val formatted = mapAssetToCardState(asset, formatter, AssetHolder.ROUNDING)
            val result = if (notListed) formatted.copy(notListed = true) else formatted
            locale = currentLocale
            card = result
            return result
        }
    }

    private fun buildState(assets: Map<String, Row?>, notListed: Map<String, Row?>, query: String): FullAssetListState {
        val search = query.isNotEmpty()
        val locale = Locale.getDefault()
        val top = mutableListOf<AssetItemCardState>()
        val bottom = mutableListOf<AssetItemCardState>()
        var sum = 0.0
        var symbol: String? = null
        var mixedCurrencies = false
        var heldWithoutPrice = false
        for ((id, row) in assets) {
            // During a listing change the token can briefly appear in both Room queries.
            if (row == null || id in notListed || !row.matches(query)) continue
            val asset = row.asset
            val value = asset.fiat
            val onTop = if (search) asset.visibility || !asset.token.isHidable else (value ?: 0.0) >= thresholdBalance
            val card = row.card(numbersFormatter, locale)
            if (onTop) top += card else bottom += card
            if (value == null) {
                if (asset.heldWithoutPrice()) heldWithoutPrice = true
            } else {
                val currency = asset.token.fiatSymbol.orEmpty()
                if (symbol != null && symbol != currency) mixedCurrencies = true
                symbol = currency
                sum += value
            }
        }
        for (row in notListed.values) {
            if (row == null || !row.matches(query)) continue
            top += row.card(numbersFormatter, locale)
            if (row.asset.heldWithoutPrice()) heldWithoutPrice = true
        }
        // Only listed holdings contribute. A held token with no price (even all reserved)
        // makes a zero total misleading. Positive dust uses the same threshold as the rows.
        val total = if (symbol == null || mixedCurrencies || !sum.isFinite() || (sum <= 0.0 && heldWithoutPrice)) {
            ""
        } else {
            AmountFormat.fiatAtLeastCent(sum, symbol, numbersFormatter)
        }
        return FullAssetListState(search, total, top, bottom)
    }

    private fun Asset.heldWithoutPrice() =
        fiat == null && (balance.transferable.signum() > 0 || balance.total.signum() > 0)

    override fun onAction() {
        assetsRouter.showFullAssetsSettings()
    }

    fun onAssetClick(tokenId: String) {
        val shown = state.value
        if (shown.topList.none { it.tokenId == tokenId } && shown.bottomList.none { it.tokenId == tokenId }) return
        assetsRouter.showAssetDetails(tokenId)
    }
}
