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

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.format.compareNullDesc
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.isMatchFilter
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common.util.StringTriple
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.common_wallet.domain.model.isFilterMatch
import jp.co.soramitsu.common_wallet.presentation.compose.BasicFarmListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.BasicPoolListItemState
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.demeter.domain.DemeterFarmingBasicPool
import jp.co.soramitsu.demeter.domain.DemeterFarmingInteractor
import jp.co.soramitsu.demeter.domain.isFilterMatch
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureManager
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.curve
import jp.co.soramitsu.feature_blockexplorer_api.stats.MarketStatsRepository
import jp.co.soramitsu.feature_blockexplorer_api.stats.NetworkStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.PriceSeries
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_ecosystem_impl.R
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemMapper
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemTokens
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemTokensInteractor
import jp.co.soramitsu.feature_ecosystem_impl.domain.ExploreHighlightsInteractor
import jp.co.soramitsu.feature_ecosystem_impl.domain.deepestFirst
import jp.co.soramitsu.feature_ecosystem_impl.presentation.EcoSystemTokensState
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.ui_core.component.toolbar.BasicToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import jp.co.soramitsu.ui_core.lit.LitCurve
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class ExploreViewModel @Inject constructor(
    private val demeterFarmingInteractor: DemeterFarmingInteractor,
    private val poolsInteractor: PoolsInteractor,
    private val ecoSystemTokensInteractor: EcoSystemTokensInteractor,
    private val exploreHighlightsInteractor: ExploreHighlightsInteractor,
    private val productionFeatureManager: ProductionFeatureManager,
    private val ecoSystemMapper: EcoSystemMapper,
    private val polkaswapRouter: PolkaswapRouter,
    private val assetsRouter: AssetsRouter,
    private val coroutineManager: CoroutineManager,
    private val marketStats: MarketStatsRepository,
) : BaseViewModel() {

    /** The search. The page is shown while it is closed. */
    private val _state = MutableStateFlow(
        ExploreScreenState()
    )
    internal val state = _state.asStateFlow()

    private val highlights = exploreHighlightsInteractor.subscribeHighlights()
        .map { highlights ->
            ExplorePageState(
                tokens = highlights.tokens.mapIndexed { index, token ->
                    ecoSystemMapper.mapToken(token, index + 1, highlights.pricesKnown)
                },
                pools = highlights.pools.mapIndexed { index, pool ->
                    ecoSystemMapper.mapPool(pool, index + 1, highlights.pricesKnown)
                },
                pricesKnown = highlights.pricesKnown,
                isLoading = false,
                poolsPending = highlights.poolsPending,
            )
        }
        .catch {
            onError(it)
            emit(ExplorePageState(isLoading = false))
        }
        .flowOn(coroutineManager.io)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ExplorePageState())

    /** The page stands without its statistics, and takes them as they come. */
    internal val page = combine(highlights, network(), lines()) { page, network, lines ->
        page.copy(network = network, lines = lines)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ExplorePageState())

    /** The saved figures at once, then fresh ones for as long as the page is open. */
    private fun network(): Flow<NetworkStats?> = flow {
        emit(null)
        emit(marketStats.savedNetwork())
        while (true) {
            emit(marketStats.network())
            delay(STATS_REREAD_MILLIS)
        }
    }.catch {
        onBackgroundError(it)
        emit(null)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun lines(): Flow<Map<String, LitCurve>> = highlights
        .map { page -> if (page.pricesKnown) page.tokens.map { it.second.tokenId } else emptyList() }
        .distinctUntilChanged()
        .transformLatest { tokens ->
            emit(marketStats.savedPrices(tokens, StatsRange.MONTH).curves())
            if (tokens.isNotEmpty()) emit(marketStats.prices(tokens, StatsRange.MONTH).curves())
        }
        .onStart { emit(emptyMap()) }
        .catch {
            onBackgroundError(it)
            emit(emptyMap())
        }
        .flowOn(coroutineManager.io)

    private fun Map<String, PriceSeries>.curves(): Map<String, LitCurve> =
        mapNotNull { (token, series) -> series.line.curve()?.let { token to it } }.toMap()

    private val _comparison = MutableStateFlow<TokenComparison?>(null)
    val comparison = _comparison.asStateFlow()
    private var comparisonCatalog: Job? = null
    private var comparisonPrices: Job? = null

    /** Read the full token and pool lists only after Compare is opened. */
    fun openComparison() {
        closeComparison()
        _comparison.value = TokenComparison()
        comparisonCatalog = viewModelScope.launch(coroutineManager.io) {
            launch {
                val all = readOrNull { ecoSystemTokensInteractor.getTokensWithTvl() }
                _comparison.update { state ->
                    state?.copy(tokens = all?.tokens.orEmpty().distinctBy { it.token.id }, pricesKnown = all?.pricesKnown == true)
                }
            }
            launch {
                if (readOrNull { exploreHighlightsInteractor.arePoolsPending() } == true) {
                    guarded { exploreHighlightsInteractor.awaitPools() }
                }
                val pools = readOrNull { poolsInteractor.getBasicPools() }
                _comparison.update { it?.copy(pools = pools) }
            }
        }
    }

    fun closeComparison() {
        comparisonCatalog?.cancel()
        comparisonPrices?.cancel()
        _comparison.value = null
    }

    fun toggleComparison(id: String) {
        val state = _comparison.value ?: return
        val next = when {
            id in state.ids -> state.ids - id
            state.ids.size < 2 && state.tokens.orEmpty().any { it.token.id == id } -> state.ids + id
            else -> return
        }
        compare(next, state.range)
    }

    fun comparisonRange(range: StatsRange) {
        val state = _comparison.value ?: return
        compare(state.ids, range)
    }

    private fun compare(ids: List<String>, range: StatsRange) {
        comparisonPrices?.cancel()
        _comparison.update { it?.copy(ids = ids, range = range, series = null, day = null) }
        if (ids.size != 2) return
        comparisonPrices = viewModelScope.launch(coroutineManager.io) {
            val history = async { readOrNull { marketStats.prices(ids, range) }.orEmpty() }
            val daily = if (range == StatsRange.DAY) history else async {
                readOrNull { marketStats.prices(ids, StatsRange.DAY) }.orEmpty()
            }
            val series = history.await()
            val day = daily.await()
            _comparison.update { state ->
                if (state?.ids == ids && state.range == range) state.copy(series = series, day = day) else state
            }
        }
    }

    private val _marketsVisible = MutableStateFlow(false)
    internal val marketsVisible = _marketsVisible.asStateFlow()

    private var searchOpen = false
    private var searchJob: Job? = null

    /** Read once for each time the search is open, and once more when the first pools arrive meanwhile. */
    private var catalog: MutableStateFlow<ExploreCatalog?>? = null
    private var catalogJob: Job? = null

    init {
        _toolbarState.value = SoramitsuToolbarState(
            type = SoramitsuToolbarType.Small(),
            basic = BasicToolbarState(
                title = R.string.common_explore,
                navIcon = null,
                searchEnabled = true,
                searchPlaceholder = R.string.search_token_placeholder
            ),
        )
    }

    override fun onScreenResumed() {
        super.onScreenResumed()
        viewModelScope.launch {
            guarded { _marketsVisible.value = productionFeatureManager.getState().polkamarktVisible }
        }
    }

    fun onMarketsClicked() {
        polkaswapRouter.showPolkamarkt()
    }

    fun onTokenClicked(tokenId: String) {
        assetsRouter.showAssetDetails(tokenId)
    }

    fun onPoolClicked(pool: StringPair) {
        polkaswapRouter.showPoolDetails(pool)
    }

    fun onFarmClicked(ids: StringTriple) {
        polkaswapRouter.showFarmDetails(ids)
    }

    fun onPoolPlus() {
        polkaswapRouter.showAddLiquidity(SubstrateOptionsProvider.feeAssetId)
    }

    override fun onToolbarSearchOpenChange(open: Boolean) {
        super.onToolbarSearchOpenChange(open)
        searchOpen = open
        updateToolbar { it.copy(searchOpen = open) }
        if (open) search(toolbarState.value?.basic?.searchValue.orEmpty()) else closeSearch()
    }

    override fun onToolbarSearch(value: String) {
        super.onToolbarSearch(value)
        updateToolbar { it.copy(searchValue = value) }
        if (value.isEmpty() && !searchOpen) closeSearch() else search(value)
    }

    private fun updateToolbar(change: (BasicToolbarState) -> BasicToolbarState) {
        _toolbarState.value = toolbarState.value?.let { it.copy(basic = change(it.basic)) }
    }

    private fun closeSearch() {
        searchJob?.cancel()
        catalogJob?.cancel()
        catalog = null
        _state.value = ExploreScreenState()
    }

    /** Lists what matches [text]; with no text, everything. */
    private fun search(text: String) {
        searchJob?.cancel()
        val all = catalog ?: openCatalog()
        if (all.value == null) _state.value = ExploreScreenState(isSearching = true, isLoading = true)
        searchJob = viewModelScope.launch {
            all.filterNotNull().collect { _state.value = it.matching(text) }
        }
    }

    private fun openCatalog() = MutableStateFlow<ExploreCatalog?>(null).also { all ->
        catalog = all
        catalogJob = viewModelScope.launch(coroutineManager.io) {
            val poolsPending = readOrNull { exploreHighlightsInteractor.arePoolsPending() } ?: false
            all.value = loadCatalog(poolsPending)
            if (poolsPending) {
                guarded { exploreHighlightsInteractor.awaitPools() }
                all.value = loadCatalog(poolsPending = false)
            }
        }
    }

    private suspend fun loadCatalog(poolsPending: Boolean): ExploreCatalog = coroutineScope {
        val tokens = async {
            readOrNull { ecoSystemTokensInteractor.getTokensWithTvl() } ?: EcoSystemTokens(emptyList())
        }
        val pools = async { readOrNull { poolsInteractor.getBasicPools() }.orEmpty() }
        // Farms to stake in. An ended one takes no stake; a stake left in it is on the pool's page.
        val farms = async {
            readOrNull { demeterFarmingInteractor.getFarmedBasicPools() }.orEmpty().filterNot { it.isRemoved }
        }
        val pricesKnown = tokens.await().pricesKnown
        val rankedPools = if (pricesKnown) {
            pools.await().sortedWith { o1, o2 -> compareNullDesc(o1.tvl, o2.tvl) }
        } else {
            deepestFirst(pools.await())
        }
        ExploreCatalog(
            tokens = tokens.await().tokens.mapIndexed { index, item ->
                item.token to ecoSystemMapper.mapToken(item, index + 1, pricesKnown)
            },
            pools = rankedPools.mapIndexed { index, pool ->
                pool to ecoSystemMapper.mapPool(pool, index + 1, pricesKnown)
            },
            farms = farms.await().mapIndexed { index, farm ->
                farm to ecoSystemMapper.mapFarm(farm, index + 1, pricesKnown)
            },
            poolsPending = poolsPending,
        )
    }

    /** One list that cannot be read is reported and leaves the other two in place. */
    private suspend fun <T : Any> readOrNull(read: suspend () -> T): T? {
        var result: T? = null
        guarded { result = read() }
        return result
    }
}

/** The network's figures are kept for five minutes. */
private const val STATS_REREAD_MILLIS = 5 * 60 * 1_000L + 1_000L

/** Every listed token, pool and farm with its row, whose rank is the one in the whole list. */
private class ExploreCatalog(
    private val tokens: List<Pair<Token, Pair<String, AssetItemCardState>>>,
    private val pools: List<Pair<BasicPoolData, BasicPoolListItemState>>,
    private val farms: List<Pair<DemeterFarmingBasicPool, BasicFarmListItemState>>,
    private val poolsPending: Boolean,
) {
    fun matching(text: String): ExploreScreenState {
        val tokens = tokens.rows { it.isMatchFilter(text) }
        val pools = pools.rows { it.isFilterMatch(text) }
        val farms = farms.rows { it.isFilterMatch(text) }
        return ExploreScreenState(
            isSearching = true,
            ecoSystemTokensState = EcoSystemTokensState(tokens),
            pools = pools,
            farms = farms,
            // Pools still on their way may match: nothing found so far is not yet nothing.
            isLoading = poolsPending && tokens.isEmpty() && pools.isEmpty() && farms.isEmpty(),
        )
    }

    private fun <T, R> List<Pair<T, R>>.rows(matches: (T) -> Boolean): List<R> =
        filter { matches(it.first) }.map { it.second }
}
