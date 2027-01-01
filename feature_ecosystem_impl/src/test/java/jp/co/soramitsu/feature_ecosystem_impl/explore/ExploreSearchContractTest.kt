package jp.co.soramitsu.feature_ecosystem_impl.explore

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelStore
import io.mockk.*
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.demeter.domain.*
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_ecosystem_impl.domain.*
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.*
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import java.io.IOException
import java.math.BigDecimal

/** Search preserves catalog rank and exact identities while formatting real pool/farm rows. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExploreSearchContractTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val instant = InstantTaskExecutorRule()
    private val store = ViewModelStore()
    private val assets = mockk<AssetsRouter>(relaxed = true)
    private val router = mockk<PolkaswapRouter>(relaxed = true)
    private val pools = mockk<PoolsInteractor>()
    private val farms = mockk<DemeterFarmingInteractor>()
    private val tokens = mockk<EcoSystemTokensInteractor>()
    private fun token(id: String) = Token(id, "Token ${id.uppercase()}", id.uppercase(), 18, true, null, 1.0, 0.0, "$")
    private fun pool(target: String, reserve: String) = BasicPoolData(token("xor"), token(target), BigDecimal(reserve), BigDecimal("200"), BigDecimal("1000"), "reserve", 12.5)
    private fun farm(target: String, reward: String) = DemeterFarmingBasicPool(token("xor"), token(target), token(reward), 12.5, BigDecimal("1000"), 0.1)
    @Before fun setup() {
        coEvery { tokens.getTokensWithTvl() } returns EcoSystemTokens(listOf(EcoSystemToken(token("eth"), 300.0), EcoSystemToken(token("val"), 200.0)))
        coEvery { pools.getBasicPools() } returns listOf(pool("val", "100"), pool("eth", "300"))
        coEvery { farms.getFarmedBasicPools() } returns listOf(farm("eth", "deo"), farm("val", "pswap"))
    }
    @After fun cleanup() { store.clear() }
    private fun TestScope.screen(): ExploreViewModel {
        val dispatchers = mockk<CoroutineManager>()
        every { dispatchers.io } returns StandardTestDispatcher(testScheduler)
        return ExploreViewModel(
            farms, pools, tokens, mockk(relaxed = true), mockk(), EcoSystemMapper(NumbersFormatter()), router, assets, dispatchers,
            mockk(relaxed = true),
        ).also { store.put("explore", it) }
    }

    @Test fun `matching rows retain ranks in their complete catalogs`() = runTest {
        val vm = screen(); vm.onToolbarSearch("vAl"); advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state.isSearching); assertFalse(state.isLoading)
        assertEquals("vAl", vm.toolbarState.value!!.basic.searchValue)
        assertEquals("2", state.ecoSystemTokensState!!.topTokens.single().first)
        assertEquals("val", state.ecoSystemTokensState!!.topTokens.single().second.tokenId)
        val pool = state.pools.single()
        assertEquals("2", pool.number); assertEquals("xor" to "val", pool.ids)
        assertEquals("XOR-VAL", pool.text1); assertTrue(pool.text2.contains("200")); assertEquals("12.5%", pool.text3)
        val farm = state.farms.single()
        assertEquals("2", farm.number); assertEquals(Triple("xor", "val", "pswap"), farm.ids)
        assertEquals("PSWAP", farm.rewardTokenSymbol); assertEquals("XOR-VAL", farm.text1); assertEquals("12.5%", farm.text3)
    }
    @Test fun `unknown pool price and yield remain unavailable in matching results`() = runTest {
        coEvery { pools.getBasicPools() } returns listOf(pool("val", "100").copy(baseToken = token("xor").copy(fiatPrice = null), sbapy = null))
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle()
        val row = vm.state.value.pools.single()
        assertEquals("", row.text2); assertEquals("", row.text3); assertEquals("1", row.number)
    }
    @Test fun `a malformed quote leaves the row searchable and does not interrupt valid prices`() = runTest {
        coEvery { tokens.getTokensWithTvl() } returns EcoSystemTokens(
            listOf(EcoSystemToken(token("eth"), 300.0), EcoSystemToken(token("val"), Double.NaN)),
        )
        coEvery { pools.getBasicPools() } returns listOf(
            pool("val", "100").copy(baseToken = token("xor").copy(fiatPrice = Double.POSITIVE_INFINITY)),
            pool("eth", "300"),
        )
        val vm = screen()
        vm.onToolbarSearchOpenChange(true)
        advanceUntilIdle()
        val state = vm.state.value
        assertFalse(state.isLoading)
        assertEquals(listOf("eth", "val"), state.pools.map { it.ids.second })
        assertTrue(state.pools.first().text2.contains("600"))
        assertEquals("", state.pools.last().text2)
        assertEquals("", state.ecoSystemTokensState!!.topTokens.last().second.assetAmount)
    }
    @Test fun `reward symbol search finds the farm without inventing token or pool matches`() = runTest {
        val vm = screen(); vm.onToolbarSearch("PSWAP"); advanceUntilIdle()
        assertTrue(vm.state.value.pools.isEmpty()); assertTrue(vm.state.value.ecoSystemTokensState!!.topTokens.isEmpty())
        assertEquals("pswap", vm.state.value.farms.single().ids.third)
    }
    @Test fun `a farm that ended is not found and does not count in the ranks`() = runTest {
        coEvery { farms.getFarmedBasicPools() } returns listOf(farm("val", "deo").copy(isRemoved = true), farm("val", "pswap"))
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle()
        val farm = vm.state.value.farms.single()
        assertEquals("pswap", farm.ids.third); assertEquals("1", farm.number)
    }
    @Test fun `the farms found keep their order and their reward identities`() = runTest {
        coEvery { farms.getFarmedBasicPools() } returns listOf(farm("val", "pswap"), farm("val", "deo"))
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle()
        assertEquals(listOf("1" to "pswap", "2" to "deo"), vm.state.value.farms.map { it.number to it.ids.third })
    }
    @Test fun `opening search lists the whole catalog before anything is typed`() = runTest {
        val vm = screen(); vm.onToolbarSearchOpenChange(true)
        assertTrue(vm.state.value.isSearching); assertTrue(vm.state.value.isLoading)
        advanceUntilIdle()
        val state = vm.state.value
        assertTrue(state.isSearching); assertFalse(state.isLoading)
        assertEquals(listOf("1" to "eth", "2" to "val"), state.ecoSystemTokensState!!.topTokens.map { it.first to it.second.tokenId })
        assertEquals(listOf("eth", "val"), state.pools.map { it.ids.second })
        assertEquals(listOf("deo", "pswap"), state.farms.map { it.ids.third })
        assertTrue(vm.toolbarState.value!!.basic.searchOpen)
    }
    @Test fun `clearing the text of an open search lists the whole catalog again from the same read`() = runTest {
        val vm = screen(); vm.onToolbarSearchOpenChange(true); vm.onToolbarSearch("v"); vm.onToolbarSearch("val"); advanceUntilIdle()
        assertEquals(1, vm.state.value.pools.size)
        vm.onToolbarSearch(""); advanceUntilIdle()
        assertTrue(vm.state.value.isSearching); assertEquals(2, vm.state.value.pools.size)
        coVerify(exactly = 1) { tokens.getTokensWithTvl(); pools.getBasicPools(); farms.getFarmedBasicPools() }
    }
    @Test fun `closing the search returns to the page and drops a read still on its way`() = runTest {
        val vm = screen(); vm.onToolbarSearchOpenChange(true); vm.onToolbarSearch("val")
        vm.onToolbarSearchOpenChange(false); vm.onToolbarSearch(""); advanceUntilIdle()
        assertEquals(ExploreScreenState(), vm.state.value)
        assertFalse(vm.toolbarState.value!!.basic.searchOpen); assertEquals("", vm.toolbarState.value!!.basic.searchValue)
    }
    @Test fun `without prices found rows have no rank and nothing in dollars`() = runTest {
        coEvery { tokens.getTokensWithTvl() } returns EcoSystemTokens(listOf(EcoSystemToken(token("eth"), null), EcoSystemToken(token("val"), null)))
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle()
        val (number, token) = vm.state.value.ecoSystemTokensState!!.topTokens.single()
        assertEquals("", number); assertEquals("VAL", token.assetAmount); assertEquals("", token.assetFiatAmount); assertEquals("", token.fiatChange)
        val pool = vm.state.value.pools.single()
        assertEquals("", pool.number); assertEquals("100 XOR", pool.text2)
        val farm = vm.state.value.farms.single()
        assertEquals("", farm.number); assertEquals("", farm.text2); assertEquals("12.5%", farm.text3)
    }
    @Test fun `without prices the pools are listed by depth and those without one come last`() = runTest {
        val xor = SubstrateOptionsProvider.feeAssetId
        fun of(base: String, target: String, reserve: String) = pool(target, reserve).copy(baseToken = token(base))
        coEvery { tokens.getTokensWithTvl() } returns EcoSystemTokens(listOf(EcoSystemToken(token("eth"), null)))
        // KUSD is worth 0.5 XOR: its 50 VAL pool is shallower than the 30 XOR one. The stored prices say otherwise.
        coEvery { pools.getBasicPools() } returns listOf(
            of("lost", "dot", "900000"), of("kusd", "val", "50"), of(xor, "val", "30"), of("alone", "dot", "1"), of(xor, "kusd", "100"),
        )
        val vm = screen(); vm.onToolbarSearchOpenChange(true); advanceUntilIdle()
        assertEquals(listOf(xor to "kusd", xor to "val", "kusd" to "val", "alone" to "dot", "lost" to "dot"), vm.state.value.pools.map { it.ids })
        vm.onToolbarSearch("val"); advanceUntilIdle()
        assertEquals(listOf(xor to "val", "kusd" to "val"), vm.state.value.pools.map { it.ids })
    }
    @Test fun `with prices the pools keep the order of their dollars`() = runTest {
        // Deeper in XOR, but worth less.
        val cheap = pool("eth", "300").copy(baseToken = token(SubstrateOptionsProvider.feeAssetId).copy(fiatPrice = 0.1))
        coEvery { pools.getBasicPools() } returns listOf(cheap, pool("val", "100"))
        val vm = screen(); vm.onToolbarSearchOpenChange(true); advanceUntilIdle()
        assertEquals(listOf("val", "eth"), vm.state.value.pools.map { it.ids.second })
    }
    @Test fun `a list that cannot be read is reported and leaves the others searchable`() = runTest {
        coEvery { farms.getFarmedBasicPools() } throws IOException("offline")
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle()
        val state = vm.state.value
        assertFalse(state.isLoading); assertTrue(state.farms.isEmpty())
        assertEquals(1, state.pools.size); assertEquals(1, state.ecoSystemTokensState!!.topTokens.size)
        assertNotNull(vm.errorFromResourceLiveData.value)
    }
    @Test fun `clearing search restores discovery state without another repository read`() = runTest {
        val vm = screen(); vm.onToolbarSearch("val"); advanceUntilIdle(); vm.onToolbarSearch(""); advanceUntilIdle()
        assertEquals(ExploreScreenState(), vm.state.value)
        coVerify(exactly = 1) { tokens.getTokensWithTvl(); pools.getBasicPools() }
    }
    @Test fun `catalog actions route the complete selected identities`() = runTest {
        val vm = screen(); vm.onTokenClicked("val"); vm.onPoolClicked("xor" to "val"); vm.onFarmClicked(Triple("xor", "val", "pswap")); vm.onPoolPlus()
        verify(exactly = 1) { assets.showAssetDetails("val"); router.showPoolDetails("xor" to "val"); router.showFarmDetails(Triple("xor", "val", "pswap")); router.showAddLiquidity(SubstrateOptionsProvider.feeAssetId) }
    }
}
