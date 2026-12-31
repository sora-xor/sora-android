package jp.co.soramitsu.feature_ecosystem_impl.explore

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelStore
import io.mockk.*
import java.io.IOException
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.domain.model.*
import jp.co.soramitsu.demeter.domain.*
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureManager
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureState
import jp.co.soramitsu.feature_blockexplorer_api.stats.MarketStatsRepository
import jp.co.soramitsu.feature_ecosystem_impl.domain.*
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExplorePageState
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExploreViewModel
import jp.co.soramitsu.feature_ecosystem_impl.presentation.farmdetails.FarmDetailsViewModel
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsUpdateSubscription
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

/** Exercises repositories-to-screen mapping with real sorting, formatting, and stream lifecycles. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExploreDataFlowTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val instant = InstantTaskExecutorRule()
    private val store = ViewModelStore()
    private val assets = mockk<AssetsRepository>()
    private val explorer = mockk<BlockExplorerManager>()
    private val repository = mockk<PolkaswapRepository>()
    private val pools = mockk<PoolsInteractor>()
    private val syncPending = MutableStateFlow(false)
    private val sync = mockk<PoolsUpdateSubscription> { every { isPending } returns syncPending }
    private val farming = mockk<DemeterFarmingInteractor>()
    private val router = mockk<PolkaswapRouter>(relaxed = true)
    private val resources = mockk<ResourceManager>(relaxed = true)
    private val dispatchers = mockk<CoroutineManager>()
    private val features = mockk<ProductionFeatureManager>()
    private val mapper = EcoSystemMapper(NumbersFormatter())
    private fun token(id: String) = Token(id, "Token ${id.uppercase()}", id.uppercase(), 18, true, null, 1.0, 0.0, "$")
    private fun basic(target: String = "val", reserve: String = "100") = BasicPoolData(token("xor"), token(target), BigDecimal(reserve), BigDecimal("200"), BigDecimal("1000"), "reserve", 12.0)
    private fun user() = CommonUserPoolData(basic(), UserPoolData(BigDecimal("2"), BigDecimal("4"), 2.0, BigDecimal("10"), false, 0))
    private val ids = Triple("xor", "val", "pswap")
    private fun basicFarm(reward: String = "pswap") = DemeterFarmingBasicPool(token("xor"), token("val"), token(reward), 12.5, BigDecimal("1000"), 0.1)
    private fun farm(reward: String = "2.000000000000000001") = DemeterFarmingPool(token("xor"), token("val"), token("pswap"), 12.5, BigDecimal("5"), BigDecimal(reward))
    @Before fun setup() {
        coEvery { pools.getPoolOfCurAccount("xor" to "val") } returns user()
        coEvery { pools.getBasicPool("xor" to "val") } returns basic()
        coEvery { farming.getFarmedBasicPools() } returns listOf(basicFarm())
        coEvery { farming.getFarmedPool(ids) } returns farm()
    }
    @After fun cleanup() { store.clear() }
    private fun TestScope.farmScreen() = FarmDetailsViewModel(pools, router, NumbersFormatter(), resources, farming, "xor", "val", "pswap").also {
        store.put("farm", it); runCurrent()
    }
    /** The Explore page as its screen sees it, on the real interactors. */
    private fun TestScope.explore(tokens: EcoSystemTokensInteractor = EcoSystemTokensInteractorImpl(assets, explorer)): ExploreViewModel {
        every { dispatchers.io } returns UnconfinedTestDispatcher(testScheduler)
        return ExploreViewModel(
            farming, pools, tokens, ExploreHighlightsInteractorImpl(tokens, repository, sync), features, mapper, router, mockk(relaxed = true), dispatchers, marketStats,
        ).also { store.put("explore", it) }
    }
    private val marketStats = mockk<MarketStatsRepository> {
        coEvery { savedNetwork() } returns null
        coEvery { network() } returns null
        coEvery { savedPrices(any(), any()) } returns emptyMap()
        coEvery { prices(any(), any()) } returns emptyMap()
    }

    private fun TestScope.explorePage(tokens: EcoSystemTokensInteractor = EcoSystemTokensInteractorImpl(assets, explorer)) = explore(tokens).also {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { it.page.collect {} }
        runCurrent()
    }
    private fun listed(vararg tokens: Token) {
        every { assets.subscribeTokensList() } returns flowOf(tokens.toList())
        coEvery { assets.tokensList() } returns tokens.toList()
    }
    private fun xorBasic(target: String = "val", reserve: String = "100") =
        basic(target, reserve).copy(baseToken = token("xor").copy(id = SubstrateOptionsProvider.feeAssetId))
    @Test fun `with prices the page shows the ranked rows with their dollars`() = runTest {
        listed(token("xor"), token("val"), token("eth"), token("dust"))
        coEvery { explorer.getTokensLiquidity(listOf("xor", "val", "eth", "dust")) } returns listOf("eth" to 3000.0, "xor" to 1000.0, "dust" to 999.0)
        every { repository.subscribeBasicPools() } returns flowOf(listOf(basic("val", "600"), basic("eth", "21200"), basic("dust", "499")))
        val page = explorePage().page.value
        assertFalse(page.isLoading); assertTrue(page.pricesKnown)
        assertEquals(listOf("1" to "eth", "2" to "xor"), page.tokens.map { it.first to it.second.tokenId })
        val token = page.tokens.first().second
        assertEquals("$3,000", token.assetAmount); assertEquals("$1", token.assetFiatAmount); assertEquals("0\u00A0%", token.fiatChange)
        assertEquals(listOf("1" to ("xor" to "eth"), "2" to ("xor" to "val")), page.pools.map { it.number to it.ids })
        assertEquals("$42,400", page.pools.first().text2); assertEquals("12%", page.pools.first().text3)
    }
    @Test fun `without prices the page ranks by depth and shows no number and nothing in dollars`() = runTest {
        // Prices of an earlier session are still stored: every token here has one.
        listed(token("xor").copy(id = SubstrateOptionsProvider.feeAssetId), token("val"), token("eth"))
        coEvery { explorer.getTokensLiquidity(any()) } returns emptyList()
        every { repository.subscribeBasicPools() } returns flowOf(listOf(xorBasic("val", "100"), xorBasic("eth", "1250000").copy(sbapy = null)))
        val page = explorePage().page.value
        assertFalse(page.isLoading); assertFalse(page.pricesKnown)
        assertEquals(listOf(SubstrateOptionsProvider.feeAssetId, "eth", "val"), page.tokens.map { it.second.tokenId })
        assertEquals(listOf("XOR", "ETH", "VAL"), page.tokens.map { it.second.assetAmount })
        assertTrue(page.tokens.all { it.first == "" && it.second.assetFiatAmount == "" && it.second.fiatChange == "" })
        assertEquals(listOf("eth", "val"), page.pools.map { it.ids.second })
        assertEquals(listOf("1.25M XOR", "100 XOR"), page.pools.map { it.text2 })
        assertEquals(listOf("", "12%"), page.pools.map { it.text3 })
        assertTrue(page.pools.all { it.number == "" })
    }
    @Test fun `the page loads until the price read has answered`() = runTest {
        listed(token("xor"))
        val answer = CompletableDeferred<List<Pair<String, Double>>>()
        coEvery { explorer.getTokensLiquidity(any()) } coAnswers { answer.await() }
        every { repository.subscribeBasicPools() } returns flowOf(listOf(basic()))
        val vm = explorePage()
        assertTrue(vm.page.value.isLoading)
        answer.complete(listOf("xor" to 5000.0)); runCurrent()
        assertFalse(vm.page.value.isLoading); assertTrue(vm.page.value.pricesKnown)
    }
    @Test fun `an indexer that never answers does not leave the page loading, and a late answer brings the prices`() = runTest {
        listed(token("xor"))
        val answer = CompletableDeferred<List<Pair<String, Double>>>()
        coEvery { explorer.getTokensLiquidity(any()) } coAnswers { answer.await() }
        every { repository.subscribeBasicPools() } returns flowOf(listOf(xorBasic()))
        val vm = explorePage()
        advanceTimeBy(EcoSystemTokensInteractor.LIQUIDITY_WAIT_MILLIS - 1); runCurrent(); assertTrue(vm.page.value.isLoading)
        advanceTimeBy(2); runCurrent()
        assertFalse(vm.page.value.isLoading); assertFalse(vm.page.value.pricesKnown); assertEquals(1, vm.page.value.pools.size)
        answer.complete(listOf("xor" to 5000.0)); runCurrent()
        assertTrue(vm.page.value.pricesKnown); assertEquals("1", vm.page.value.tokens.single().first)
    }
    @Test fun `a later read that fails does not take back the prices of this session`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returnsMany listOf(listOf("xor" to 5000.0), emptyList())
        val interactor = EcoSystemTokensInteractorImpl(assets, explorer)
        assertTrue(interactor.getTokensWithTvl().pricesKnown)
        assertEquals(5000.0, interactor.getTokensWithTvl().tokens.single().liquidityFiat!!, 0.0)
    }
    @Test fun `prices that come back after a failed read are shown`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returnsMany listOf(emptyList(), listOf("xor" to 5000.0))
        every { repository.subscribeBasicPools() } returns flowOf(emptyList())
        val interactor = EcoSystemTokensInteractorImpl(assets, explorer)
        assertFalse(interactor.getTokensWithTvl().pricesKnown)
        assertTrue(explorePage(interactor).page.value.pricesKnown)
    }
    @Test fun `a page opened again shows the earlier answer while the new read is on its way`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returns listOf("xor" to 5000.0)
        every { repository.subscribeBasicPools() } returns flowOf(emptyList())
        val interactor = EcoSystemTokensInteractorImpl(assets, explorer); interactor.getTokensWithTvl()
        coEvery { explorer.getTokensLiquidity(any()) } coAnswers { awaitCancellation() }
        val page = explorePage(interactor).page.value
        assertFalse(page.isLoading); assertTrue(page.pricesKnown)
    }
    @Test fun `late token catalog updates replace removed assets`() = runTest {
        val tokens = MutableStateFlow(listOf(token("xor"), token("val")))
        every { assets.subscribeTokensList() } returns tokens
        coEvery { assets.tokensList() } returns tokens.value
        coEvery { explorer.getTokensLiquidity(listOf("xor", "val")) } returns listOf("xor" to 5000.0, "val" to 2000.0)
        every { repository.subscribeBasicPools() } returns flowOf(emptyList())
        val vm = explorePage()
        assertEquals(listOf("xor", "val"), vm.page.value.tokens.map { it.second.tokenId })
        tokens.value = listOf(token("val")); runCurrent()
        assertEquals(listOf("1" to "val"), vm.page.value.tokens.map { it.first to it.second.tokenId })
    }
    @Test fun `only full catalog reads sort all rows and invalid quotes cannot replace a usable answer`() = runTest {
        listed(token("xor"), token("val"), token("eth"))
        coEvery { explorer.getTokensLiquidity(any()) } returnsMany listOf(
            listOf("val" to 2000.0, "xor" to 1000.0),
            listOf("val" to Double.NaN, "xor" to -1.0, "eth" to Double.POSITIVE_INFINITY),
        )
        val interactor = EcoSystemTokensInteractorImpl(assets, explorer)
        val streamed = interactor.subscribeTokens().first()
        assertEquals(listOf("xor", "val", "eth"), streamed.tokens.map { it.token.id })
        assertEquals(listOf("val", "xor"), exploreHighlights(streamed, emptyList()).tokens.map { it.token.id })
        val ranked = interactor.getTokensWithTvl()
        assertEquals(listOf("val", "xor", "eth"), ranked.tokens.map { it.token.id })
        assertEquals(listOf(2000.0, 1000.0, null), ranked.tokens.map { it.liquidityFiat })
    }
    @Test fun `one shot token discovery uses descending missing last order`() = runTest {
        val tokens = listOf(token("xor"), token("val"), token("eth"))
        coEvery { assets.tokensList() } returns tokens
        coEvery { explorer.getTokensLiquidity(any()) } returns listOf("val" to 200.0, "xor" to 100.0)
        val result = EcoSystemTokensInteractorImpl(assets, explorer).getTokensWithTvl()
        assertEquals(listOf("val", "xor", "eth"), result.tokens.map { it.token.id })
        assertNull(result.tokens.last().liquidityFiat)
    }
    @Test fun `empty token catalog completes loading with an empty result`() = runTest {
        listed()
        coEvery { explorer.getTokensLiquidity(emptyList()) } returns emptyList()
        every { repository.subscribeBasicPools() } returns flowOf(emptyList())
        val page = explorePage().page.value
        assertFalse(page.isLoading); assertTrue(page.tokens.isEmpty()); assertTrue(page.pools.isEmpty())
    }
    @Test fun `pool sorting keeps exact TVL order below double precision`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returns listOf("xor" to 5000.0)
        val smaller = basic("val", "1000.000000000000000001")
        val larger = basic("eth", "1000.000000000000000002")
        every { repository.subscribeBasicPools() } returns flowOf(listOf(smaller, larger))
        val page = explorePage().page.value
        assertEquals(listOf("xor" to "eth", "xor" to "val"), page.pools.map { it.ids })
        assertEquals(listOf("1", "2"), page.pools.map { it.number })
    }
    @Test fun `empty pool update removes prior rows and ends loading`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returns listOf("xor" to 5000.0)
        val flow = MutableStateFlow(listOf(basic(reserve = "1000")))
        every { repository.subscribeBasicPools() } returns flow
        val vm = explorePage(); assertEquals(1, vm.page.value.pools.size)
        flow.value = emptyList(); runCurrent()
        assertFalse(vm.page.value.isLoading); assertTrue(vm.page.value.pools.isEmpty())
    }
    @Test fun `a page read failure is reported without crashing or leaving a spinner`() = runTest {
        listed(token("xor"))
        coEvery { explorer.getTokensLiquidity(any()) } returns emptyList()
        every { repository.subscribeBasicPools() } returns flow { throw IOException("offline") }
        val vm = explorePage()
        assertFalse(vm.page.value.isLoading); assertTrue(vm.page.value.tokens.isEmpty()); assertTrue(vm.page.value.pools.isEmpty())
        assertNotNull(vm.errorFromResourceLiveData.value)
    }
    /** A fresh install: nothing is stored, and the sync that reads the pools from the chain has not ended. */
    private fun freshInstall(vararg liquidity: Pair<String, Double>): MutableStateFlow<List<BasicPoolData>> {
        listed(token("xor").copy(id = SubstrateOptionsProvider.feeAssetId), token("val"))
        coEvery { explorer.getTokensLiquidity(any()) } returns liquidity.toList()
        syncPending.value = true
        return MutableStateFlow<List<BasicPoolData>>(emptyList()).also { every { repository.subscribeBasicPools() } returns it }
    }
    @Test fun `both cards load until the first sync has stored the pools`() = runTest {
        val stored = freshInstall(); val vm = explorePage()
        assertTrue(vm.page.value.tokensLoading); assertTrue(vm.page.value.poolsLoading)
        stored.value = listOf(xorBasic()); syncPending.value = false; runCurrent()
        val page = vm.page.value
        assertFalse(page.tokensLoading); assertFalse(page.poolsLoading)
        assertEquals(1, page.pools.size); assertEquals(2, page.tokens.size)
    }
    @Test fun `a first sync that ends with nothing ends the loading`() = runTest {
        freshInstall(); val vm = explorePage()
        syncPending.value = false; runCurrent()
        val page = vm.page.value
        assertFalse(page.tokensLoading); assertFalse(page.poolsLoading); assertTrue(page.pools.isEmpty()); assertTrue(page.tokens.isEmpty())
    }
    @Test fun `with prices the tokens do not wait for the first sync`() = runTest {
        freshInstall("val" to 5000.0); val page = explorePage().page.value
        assertFalse(page.tokensLoading); assertEquals("val", page.tokens.single().second.tokenId); assertTrue(page.poolsLoading)
    }
    @Test fun `stored pools are shown while a sync runs`() = runTest {
        freshInstall().value = listOf(xorBasic()); val page = explorePage().page.value
        assertFalse(page.tokensLoading); assertFalse(page.poolsLoading); assertEquals(1, page.pools.size)
    }
    @Test fun `the page never claims there is nothing between the end of the sync and its rows`() = runTest {
        freshInstall()
        // The open list has not been told of the write yet when the sync reports its end.
        every { repository.subscribeBasicPools() } returnsMany listOf(MutableStateFlow(emptyList()), flowOf(listOf(xorBasic())))
        val vm = explore(); val seen = mutableListOf<ExplorePageState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.page.collect { seen += it } }; runCurrent()
        syncPending.value = false; runCurrent()
        assertEquals(1, seen.last().pools.size)
        assertTrue(seen.none { !it.poolsLoading && it.pools.isEmpty() }); assertTrue(seen.none { !it.tokensLoading && it.tokens.isEmpty() })
    }
    @Test fun `a search opened during the first sync lists the pools once they are stored`() = runTest {
        val stored = freshInstall()
        coEvery { pools.getBasicPools() } answers { stored.value }
        val vm = explore(); vm.onToolbarSearchOpenChange(true); runCurrent()
        assertFalse(vm.state.value.isLoading); assertTrue(vm.state.value.pools.isEmpty())
        assertEquals(2, vm.state.value.ecoSystemTokensState!!.topTokens.size)
        stored.value = listOf(xorBasic()); syncPending.value = false; runCurrent()
        assertEquals("val", vm.state.value.pools.single().ids.second)
    }
    @Test fun `a search with no match yet does not say so before the first sync ends`() = runTest {
        freshInstall(); coEvery { pools.getBasicPools() } returns emptyList()
        val vm = explore(); vm.onToolbarSearch("kusd"); runCurrent()
        assertTrue(vm.state.value.isLoading)
        syncPending.value = false; runCurrent()
        assertFalse(vm.state.value.isLoading); assertTrue(vm.state.value.pools.isEmpty())
    }
    @Test fun `prediction markets follow the feature state each time the screen is shown`() = runTest {
        listed(); every { repository.subscribeBasicPools() } returns flowOf(emptyList())
        val state = mockk<ProductionFeatureState>()
        coEvery { features.getState() } returns state
        every { state.polkamarktVisible } returnsMany listOf(true, false)
        val vm = explore()
        assertFalse(vm.marketsVisible.value)
        vm.onScreenResumed(); runCurrent(); assertTrue(vm.marketsVisible.value)
        vm.onScreenResumed(); runCurrent(); assertFalse(vm.marketsVisible.value)
        vm.onMarketsClicked(); verify(exactly = 1) { router.showPolkamarkt() }
    }
    @Test fun `a stake in an ended farm opens with its rewards and offers no more staking`() = runTest {
        coEvery { farming.getFarmedBasicPools() } returns listOf(basicFarm().copy(isRemoved = true, apr = 0.0))
        val vm = farmScreen(); val state = vm.state.value
        assertTrue(state.isRemoved); assertEquals(50f, state.poolShareStacked); assertTrue(state.hasRewardsAvailable)
        vm.onSupplyStacking(); vm.onClaim()
        verify { router.showEditFarm(ids) }
        verify { router.showClaimDemeter(ids, BigDecimal("2.000000000000000001")) }
    }
    @Test fun `a stake opens when its farm is not in the list`() = runTest {
        coEvery { farming.getFarmedBasicPools() } returns listOf(basicFarm("deo"))
        val state = farmScreen().state.value
        assertEquals(ids, state.farmIds); assertEquals("XOR-VAL", state.poolTitle); assertTrue(state.isRemoved)
        assertEquals(50f, state.poolShareStacked); assertTrue(state.hasRewardsAvailable)
        assertEquals("", state.apr); assertEquals("", state.tvlSubtitle)
    }
    @Test fun `farm detail combines pool share precise rewards and optional yield`() = runTest {
        val vm = farmScreen(); val state = vm.state.value
        assertFalse(state.loading); assertEquals(ids, state.farmIds)
        assertEquals("XOR-VAL", state.poolTitle); assertEquals("PSWAP", state.rewardsTokenSymbol)
        assertEquals("50%", state.poolShareStackedText); assertEquals(50f, state.poolShareStacked)
        assertTrue(state.hasSupplyInPool); assertTrue(state.hasRewardsAvailable)
        assertEquals("12%", state.apyText)
        vm.onClaim(); verify { router.showClaimDemeter(ids, BigDecimal("2.000000000000000001")) }
    }
    @Test fun `a zero reward with a decimal scale is not claimable`() = runTest {
        coEvery { farming.getFarmedPool(ids) } returns farm("0.000000000000000000")
        assertFalse(farmScreen().state.value.hasRewardsAvailable)
    }
    @Test fun `farm without a personal pool position cannot offer staking from missing shares`() = runTest {
        coEvery { pools.getPoolOfCurAccount(any()) } returns null
        val state = farmScreen().state.value
        assertFalse(state.hasSupplyInPool); assertEquals(0f, state.poolShareStacked)
    }
    @Test fun `farm without a user reward position has no claimable reward`() = runTest {
        coEvery { farming.getFarmedPool(ids) } returns null
        val state = farmScreen().state.value
        assertFalse(state.hasRewardsAvailable); assertNull(state.poolShareStacked)
    }
    @Test fun `farm routes pool staking and claim to the complete identifier`() = runTest {
        val vm = farmScreen(); vm.onSupplyLiquidity(); vm.onSupplyStacking(); vm.onClaim()
        verify { router.showPoolDetails("xor" to "val") }
        verify { router.showEditFarm(ids) }
        verify { router.showClaimDemeter(ids, BigDecimal("2.000000000000000001")) }
    }
    @Test fun `missing farm ends loading without inventing a reward`() = runTest {
        coEvery { farming.getFarmedBasicPools() } returns listOf(basicFarm("deo"))
        coEvery { farming.getFarmedPool(ids) } returns null
        val state = farmScreen().state.value
        assertFalse(state.loading); assertFalse(state.hasRewardsAvailable)
    }
    @Test fun `farm read failure ends loading and reports the failure`() = runTest {
        coEvery { pools.getBasicPool(any()) } throws IOException("offline")
        val vm = farmScreen()
        assertFalse(vm.state.value.loading); assertNotNull(vm.errorFromResourceLiveData.value)
    }
}
