package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import java.util.Optional
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_blockexplorer_api.stats.MarketCharts
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedChart
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.SwapInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.LivePortfolioSource
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PinnedTilt
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioDebugHooks
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioPreferences
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioSlotState
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioSource
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.SavedPicture
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioCalculator
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.MAIN
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.SAVINGS
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.holding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.xor
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFreshness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHolding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioLens
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSlots
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSnapshot
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.WalletSync
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The dashboard only picks parameters and hands off; these pin what it hands to which router. */
@OptIn(ExperimentalCoroutinesApi::class)
class PortfolioViewModelTest {

    @get:Rule
    val mainCoroutineRule = MainCoroutineRule()

    private val walletRouter = mockk<WalletRouter>(relaxed = true)
    private val assetsRouter = mockk<AssetsRouter>(relaxed = true)
    private val polkaswapRouter = mockk<PolkaswapRouter>(relaxed = true)
    private val mainRouter = mockk<MainRouter>(relaxed = true)
    private val swapInteractor = mockk<SwapInteractor> {
        every { getPolkaswapDisclaimerVisibility() } returns flowOf(false)
    }
    private val preferences = mockk<PortfolioPreferences>(relaxed = true) {
        coEvery { scope() } returns null
        every { observeSlots() } returns flowOf(PortfolioSlotState(emptyMap(), 1L))
    }

    private val marketCharts = mockk<MarketCharts> {
        every { portfolio(any()) } returns NoChart
    }

    private val mainXor = holding(MAIN, xor, "100", transferable = "90")
    private val savingsXor = holding(SAVINGS, xor, "40")
    private val mainMinamoto = holding(MAIN, xor, "7", network = WalletNetworkId.MINAMOTO)

    private class FakeSource(override val isSample: Boolean, initial: PortfolioSnapshot) : PortfolioSource {
        val snapshots = MutableStateFlow(initial)
        val selected = mutableListOf<String>()
        val refreshes = mutableListOf<List<String>>()
        var selectionFailure: Exception? = null
        var refreshFailure: Exception? = null
        var selectionGate: CompletableDeferred<Unit>? = null
        var publishSelection = true
        override val lastReads: StateFlow<Map<String, Long>> = MutableStateFlow(emptyMap())
        override fun observe(): Flow<PortfolioSnapshot> = snapshots
        override suspend fun refresh(walletIds: Collection<String>) {
            refreshes += walletIds.toList()
            refreshFailure?.let { throw it }
        }
        override suspend fun select(walletId: String) {
            selected += walletId
            selectionGate?.await()
            selectionFailure?.let { throw it }
            if (!publishSelection) return
            snapshots.update { s -> s.copy(wallets = s.wallets.map { it.copy(selected = it.id == walletId) }) }
        }
    }

    private fun source(sample: Boolean = false) = FakeSource(
        sample,
        PortfolioFixtures.snapshot(
            listOf(mainXor, savingsXor, mainMinamoto),
            wallets = listOf(MAIN, SAVINGS),
        ).copy(accountGeneration = 1L),
    )

    private fun TestScope.viewModel(
        source: PortfolioSource,
        live: LivePortfolioSource = mockk(relaxed = true),
    ): PortfolioViewModel {
        val hooks = object : PortfolioDebugHooks {
            override val sampleSource: StateFlow<PortfolioSource?> = MutableStateFlow(source)
            override val pinnedTilt: StateFlow<PinnedTilt?> = MutableStateFlow(null)
        }
        val vm = PortfolioViewModel(
            liveSource = live,
            preferences = preferences,
            debugHooks = Optional.of(hooks),
            walletRouter = walletRouter,
            assetsRouter = assetsRouter,
            polkaswapRouter = polkaswapRouter,
            mainRouter = mainRouter,
            swapInteractor = swapInteractor,
            marketCharts = marketCharts,
        )
        backgroundScope.launch { vm.model.collect {} }
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `the saved picture is there before anything has been collected`() = runTest {
        val saved = PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS)).copy(saved = true)
        val live = mockk<LivePortfolioSource>(relaxed = true) {
            every { savedPicture() } returns SavedPicture(saved, PortfolioScope.SELECTED)
            every { observe() } returns flow<PortfolioSnapshot> { awaitCancellation() }
        }
        coEvery { preferences.scope() } returns PortfolioScope.SELECTED
        val vm = PortfolioViewModel(
            liveSource = live,
            preferences = preferences,
            debugHooks = Optional.empty(),
            walletRouter = walletRouter,
            assetsRouter = assetsRouter,
            polkaswapRouter = polkaswapRouter,
            mainRouter = mainRouter,
            swapInteractor = swapInteractor,
            marketCharts = marketCharts,
        )
        // No collector, no dispatcher run: this is what the very first frame draws.
        val first = vm.model.value!!
        assertEquals(PortfolioScope.SELECTED, first.scope)
        assertEquals(listOf(MAIN), first.walletIds)
        assertTrue(first.totals.known)
        // Nothing read yet on this run: the saved picture keeps showing while it stays that way.
        backgroundScope.launch { vm.model.collect {} }
        advanceUntilIdle()
        assertEquals(first.totals, vm.model.value?.totals)
    }

    @Test
    fun `acting on a saved picture waits for what the app says is selected`() = runTest {
        val saved = PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS)).copy(saved = true)
        val live = mockk<LivePortfolioSource>(relaxed = true) {
            every { savedPicture() } returns SavedPicture(saved, PortfolioScope.ALL)
            every { observe() } returns flow<PortfolioSnapshot> { awaitCancellation() }
        }
        val vm = PortfolioViewModel(
            liveSource = live,
            preferences = preferences,
            debugHooks = Optional.empty(),
            walletRouter = walletRouter,
            assetsRouter = assetsRouter,
            polkaswapRouter = polkaswapRouter,
            mainRouter = mainRouter,
            swapInteractor = swapInteractor,
            marketCharts = marketCharts,
        )
        backgroundScope.launch { vm.model.collect {} }
        advanceUntilIdle()
        vm.openAssetDetails(mainXor.key)
        advanceUntilIdle()
        // Nothing live answered within the wait: nothing is switched or opened.
        coVerify(exactly = 0) { live.select(any()) }
        verify(exactly = 0) { assetsRouter.showAssetDetails(any()) }
    }

    @Test
    fun `two wallets default to All wallets`() = runTest {
        val vm = viewModel(source())
        assertEquals(PortfolioScope.ALL, vm.model.value?.scope)
    }

    @Test
    fun `swap hands the pair to Polkaswap and nothing else`() = runTest {
        val vm = viewModel(source())
        vm.openSwap(mainXor.key, PortfolioSlots.VAL_ID)
        advanceUntilIdle()
        verify(exactly = 1) {
            polkaswapRouter.showSwap(tokenFromId = AssetHolder.XOR_ASSET_ID, tokenToId = PortfolioSlots.VAL_ID)
        }
        confirmVerified(polkaswapRouter, walletRouter)
    }

    @Test
    fun `acting on another wallet's holding switches to it first`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.reviewMove(savingsXor.key, destinationWalletId = MAIN, amount = BigDecimal("12.50"))
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        verify(exactly = 1) { walletRouter.showValTransferAmount(MAIN, AssetHolder.XOR_ASSET_ID, "12.5") }
    }

    @Test
    fun `invalid move amounts never switch wallets or open send`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        for (amount in listOf("-1", "0", "40.000000000000000001")) {
            vm.reviewMove(savingsXor.key, destinationWalletId = MAIN, amount = BigDecimal(amount))
            advanceUntilIdle()
        }
        assertTrue(fake.selected.isEmpty())
        assertTrue(effects.isEmpty())
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }
    }

    @Test
    fun `move accepts exact transferable balance without losing precision`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.reviewMove(mainXor.key, destinationWalletId = SAVINGS, amount = mainXor.transferable)
        advanceUntilIdle()
        verify(exactly = 1) { walletRouter.showValTransferAmount(SAVINGS, AssetHolder.XOR_ASSET_ID, "90") }
    }

    @Test
    fun `a destination outside the roster cannot start a move even with a remembered address`() = runTest {
        val fake = source()
        fake.snapshots.update { it.copy(addresses = it.addresses + ("former-wallet" to mapOf(WalletNetworkId.SORA2 to "old-address"))) }
        val vm = viewModel(fake)
        vm.reviewMove(savingsXor.key, "former-wallet", null)
        advanceUntilIdle()
        assertTrue(fake.selected.isEmpty())
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }
    }

    @Test
    fun `a destination address changed during wallet selection needs a fresh review`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = source().apply { selectionGate = gate }
        val vm = viewModel(fake)
        vm.reviewMove(savingsXor.key, MAIN, BigDecimal.TEN)
        runCurrent()
        assertEquals(listOf(SAVINGS), fake.selected)
        fake.snapshots.update { it.copy(addresses = it.addresses + (MAIN to mapOf(WalletNetworkId.SORA2 to "updated-address"))) }
        gate.complete(Unit)
        advanceUntilIdle()
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }

        vm.reviewMove(savingsXor.key, MAIN, BigDecimal.TEN)
        advanceUntilIdle()
        verify(exactly = 1) { walletRouter.showValTransferAmount("updated-address", savingsXor.token.id, "10") }
    }

    @Test
    fun `a wallet switch rechecks the transferable amount before a move or swap handoff`() = runTest {
        for (move in listOf(true, false)) {
            val gate = CompletableDeferred<Unit>()
            val fake = source().apply { selectionGate = gate }
            val vm = viewModel(fake)
            if (move) vm.reviewMove(savingsXor.key, MAIN, savingsXor.transferable)
            else vm.openSwap(savingsXor.key, PortfolioSlots.VAL_ID)
            runCurrent()
            assertEquals(listOf(SAVINGS), fake.selected)
            val available = if (move) BigDecimal("39.999999999999999999") else BigDecimal.ZERO
            fake.snapshots.update { it.copy(holdings = listOf(mainXor, savingsXor.copy(transferable = available))) }
            gate.complete(Unit)
            advanceUntilIdle()
        }
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }
        verify(exactly = 0) { polkaswapRouter.showSwap(any(), any()) }
    }

    @Test
    fun `blank move amount defers entry to the send screen`() = runTest {
        val vm = viewModel(source())
        vm.reviewMove(mainXor.key, destinationWalletId = SAVINGS, amount = null)
        advanceUntilIdle()
        verify(exactly = 1) { walletRouter.showValTransferAmount(SAVINGS, AssetHolder.XOR_ASSET_ID, null) }
    }

    /** Collects effects as they are sent (an unconfined collector, so nothing waits on the scheduler). */
    private fun TestScope.effectsOf(vm: PortfolioViewModel): List<PortfolioEffect> {
        val effects = mutableListOf<PortfolioEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.effects.collect { effects += it }
        }
        return effects
    }

    @Test
    fun `move on a Nexus network goes to the app's Nexus send`() = runTest {
        val vm = viewModel(source())
        val effects = effectsOf(vm)
        vm.reviewMove(mainMinamoto.key, destinationWalletId = SAVINGS, amount = null)
        advanceUntilIdle()
        val expected = PortfolioEffect.OpenNexusSend(
            walletId = MAIN,
            network = WalletNetworkId.MINAMOTO,
            address = mainMinamoto.address,
            recipient = "$SAVINGS-minamoto",
            amount = null,
        )
        assertEquals(listOf(expected), effects)
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }
    }

    @Test
    fun `the sample never hands its invented addresses to Send`() = runTest {
        val fake = source(sample = true)
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.reviewMove(mainXor.key, destinationWalletId = SAVINGS, amount = null)
        advanceUntilIdle()
        assertEquals(listOf(PortfolioEffect.Message(R.string.portfolio_sample_handoff_off)), effects)
        assertTrue(fake.selected.isEmpty())
        coVerify(exactly = 0) { preferences.updateSlots(any(), any()) }
        verify(exactly = 0) { walletRouter.showValTransferAmount(any(), any(), any()) }
    }

    @Test
    fun `a holding that cannot swap opens nothing`() = runTest {
        val vm = viewModel(source())
        vm.openSwap(mainMinamoto.key, PortfolioSlots.VAL_ID)
        advanceUntilIdle()
        verify(exactly = 0) { polkaswapRouter.showSwap(any(), any()) }
    }

    @Test fun `wallet selections close sheets and persist the scope`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.openSheet(PortfolioSheet.Wallets)
        vm.selectWallet(SAVINGS)
        advanceUntilIdle()
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
        assertEquals(SAVINGS, vm.model.value?.selectedWallet?.id)
        val selected = requireNotNull(vm.model.value)
        assertEquals(selected.wallets.single { it.wallet.id == SAVINGS }.totals, selected.totals)
        assertEquals(PortfolioCalculator.scopeTotals(selected.snapshot, listOf(MAIN, SAVINGS)), selected.allTotals)
        assertNull(vm.sheet.value)
        coVerify { preferences.setScope(PortfolioScope.SELECTED) }
        vm.selectAllWallets()
        advanceUntilIdle()
        assertEquals(PortfolioScope.ALL, vm.model.value?.scope)
        assertEquals(selected.allTotals, vm.model.value?.totals)
        coVerify { preferences.setScope(PortfolioScope.ALL) }
    }

    @Test fun `presentation changes reuse the valuation and never resubmit pending colours`() = runTest {
        val colours = MutableStateFlow(PortfolioSlotState(emptyMap(), 1L))
        val disclaimer = MutableStateFlow(false)
        every { preferences.observeSlots() } returns colours
        every { swapInteractor.getPolkaswapDisclaimerVisibility() } returns disclaimer
        var writes = 0
        coEvery { preferences.updateSlots(any(), any()) } coAnswers { writes++ }
        val fake = source()
        val vm = viewModel(fake)
        val first = vm.model.value!!
        assertEquals(1, writes)

        vm.onLegendTap(xor.id)
        runCurrent()
        vm.toggleRow(xor.id)
        runCurrent()
        disclaimer.value = true
        runCurrent()
        val picked = vm.model.value!!
        assertSame(first.groups, picked.groups)
        assertSame(first.wallets, picked.wallets)
        assertSame(first.fan, picked.fan)
        assertEquals(xor.id, picked.highlighted)
        assertEquals(setOf(xor.id), picked.expanded)
        assertTrue(picked.swapDisclaimerPending)
        assertEquals(1, writes)

        colours.value = PortfolioSlotState(mapOf("all|tokens" to mapOf(xor.id to 3)), 1L)
        runCurrent()
        assertSame(first.groups, vm.model.value!!.groups)
        assertEquals(3, vm.model.value!!.slots[xor.id])
        fake.snapshots.value = fake.snapshots.value.copy(holdings = emptyList())
        runCurrent()
        assertNull(vm.model.value!!.highlighted)
        assertTrue(vm.model.value!!.groups.isEmpty())
        assertTrue(vm.model.value!!.empty)
    }

    @Test fun `a temporary colour storage failure retries without another gesture or balance update`() = runTest {
        var writes = 0
        coEvery { preferences.updateSlots(any(), any()) } coAnswers {
            if (++writes == 1) throw java.io.IOException("temporary storage failure")
        }
        val vm = viewModel(source())
        assertEquals(2, writes)
        assertTrue(vm.model.value!!.groups.isNotEmpty())
        vm.toggleRow(xor.id)
        advanceUntilIdle()
        assertEquals(2, writes)
    }

    @Test fun `aging a snapshot updates wallet and price freshness while retaining its exact totals`() = runTest {
        val fake = source()
        val time = System.currentTimeMillis()
        fake.snapshots.value = fake.snapshots.value.copy(
            sync = mapOf(MAIN to WalletSync(time, live = true), SAVINGS to WalletSync(time)),
            pricesReadAtMillis = time,
        )
        val vm = viewModel(fake)
        val first = vm.model.value!!
        for (model in listOf(first, first.atTime(time - PortfolioFreshness.CLOCK_SKEW_MS - 1))) {
            val late = time + PortfolioFreshness.PRICES_OLD_AFTER_MS + 1
            val aged = model.atTime(late)
            assertSame(first.groups, aged.groups)
            assertSame(first.totals, aged.totals)
            assertSame(first.wallets.first().totals, aged.wallets.first().totals)
            assertEquals(PortfolioCalculator.walletSummaries(first.snapshot, late), aged.wallets)
            assertEquals(PortfolioCalculator.worstFreshness(first.snapshot, first.walletIds, late), aged.freshness)
            assertEquals(time, aged.pricesAsOf)
            val recent = aged.atTime(time)
            assertEquals(PortfolioCalculator.walletSummaries(first.snapshot, time), recent.wallets)
            assertNull(recent.pricesAsOf)
        }
        vm.selectWallet(MAIN)
        runCurrent()
        val selected = vm.model.value!!.atTime(time + PortfolioFreshness.LIVE_WINDOW_MS + 1)
        assertEquals(PortfolioCalculator.worstFreshness(first.snapshot, listOf(MAIN), selected.nowMillis), selected.freshness)
        assertEquals(PortfolioCalculator.worstFreshness(first.snapshot, first.walletIds, selected.nowMillis), selected.allFreshness)
    }

    @Test fun `switching sources waits for the first live snapshot before enabling handoffs`() = runTest {
        val sample = source(sample = true)
        val sourceSwitch = MutableStateFlow<PortfolioSource?>(sample)
        val gate = CompletableDeferred<PortfolioSnapshot>()
        val live = mockk<LivePortfolioSource>(relaxed = true) {
            every { observe() } returns flow { emit(gate.await()) }
        }
        val hooks = object : PortfolioDebugHooks {
            override val sampleSource: StateFlow<PortfolioSource?> = sourceSwitch
            override val pinnedTilt: StateFlow<PinnedTilt?> = MutableStateFlow(null)
        }
        val vm = PortfolioViewModel(live, preferences, Optional.of(hooks), walletRouter, assetsRouter, polkaswapRouter, mainRouter, swapInteractor, marketCharts)
        backgroundScope.launch { vm.model.collect {} }
        runCurrent()
        assertTrue(vm.model.value!!.sample)
        sourceSwitch.value = null
        runCurrent()
        assertNull(vm.model.value)
        vm.send(mainMinamoto.key)
        runCurrent()
        coVerify(exactly = 0) { live.select(any()) }
        coVerify(exactly = 0) { preferences.updateSlots(any(), any()) }
        gate.complete(sample.snapshots.value.copy(holdings = emptyList()))
        runCurrent()
        assertFalse(vm.model.value!!.sample)
        assertTrue(vm.model.value!!.groups.isEmpty())
    }

    @Test fun `the first legend tap picks a token, a second one opens where it lives`() = runTest {
        val vm = viewModel(source())
        val effects = effectsOf(vm)
        vm.onLegendTap(xor.id)
        advanceUntilIdle()
        assertEquals(xor.id, vm.model.value?.highlighted)
        assertTrue(effects.isEmpty())
        vm.onLegendTap(xor.id)
        advanceUntilIdle()
        assertEquals(listOf(PortfolioEffect.OpenWhereItLives(xor.id)), effects)
        assertNull(vm.model.value?.highlighted)
    }

    @Test fun `Other in the legend is picked and let go, and opens nothing`() = runTest {
        val many = (1..7).map { holding(MAIN, PortfolioFixtures.token("t$it", "T$it", 1.0), "${it * 10}") }
        val vm = viewModel(FakeSource(false, PortfolioFixtures.snapshot(many, wallets = listOf(MAIN))))
        val effects = effectsOf(vm)
        vm.onLegendTap(OTHER_KEY)
        advanceUntilIdle()
        assertEquals(OTHER_KEY, vm.model.value?.highlighted)
        vm.onLegendTap(OTHER_KEY)
        advanceUntilIdle()
        assertNull(vm.model.value?.highlighted)
        assertTrue(effects.isEmpty())
    }

    @Test fun `Other is not picked where nothing is Other`() = runTest {
        val vm = viewModel(source())
        vm.onLegendTap(OTHER_KEY)
        advanceUntilIdle()
        assertNull(vm.model.value?.highlighted)
    }

    @Test fun `a network on the rings is picked and let go, and never opens a token`() = runTest {
        val vm = viewModel(source())
        val effects = effectsOf(vm)
        val nexus = WalletNetworkId.MINAMOTO.wireId
        vm.onLegendTap(nexus)
        advanceUntilIdle()
        assertEquals(nexus, vm.model.value?.highlighted)
        vm.onLegendTap(nexus)
        advanceUntilIdle()
        assertNull(vm.model.value?.highlighted)
        // A network nothing of value lies on is not on the rings.
        vm.onLegendTap(WalletNetworkId.TAIRA.wireId)
        advanceUntilIdle()
        assertNull(vm.model.value?.highlighted)
        assertTrue(effects.isEmpty())
    }

    @Test fun `the rings lay the scope's tokens along their networks, each network in its own shade`() = runTest {
        val model = viewModel(source()).model.value!!
        assertEquals(listOf(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO), model.rings.networks.map { it.network })
        assertEquals(listOf(xor.id, xor.id), model.rings.groups.map { it.key })
        assertEquals(140.0 / 147.0, model.rings.groups.first().sweep, 1e-9)
        assertEquals(listOf(0, 1), model.rings.networks.map { model.networkSlots[it.key] })
        assertEquals(listOf(95, 5), model.networkFan.map { it.rays })
    }

    @Test fun `a list row opens and closes on its own`() = runTest {
        val vm = viewModel(source())
        vm.toggleRow(xor.id)
        advanceUntilIdle()
        assertEquals(setOf(xor.id), vm.model.value?.expanded)
        vm.toggleRow(xor.id)
        advanceUntilIdle()
        assertTrue(vm.model.value!!.expanded.isEmpty())
    }

    @Test fun `new amounts and timestamps keep the same row label and ring colours`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        val before = vm.model.value!!
        val snapshot = before.snapshot
        val updated = snapshot.copy(
            holdings = listOf(mainXor, holding(SAVINGS, xor, "41.25"), mainMinamoto),
            sync = snapshot.sync + (SAVINGS to WalletSync(2_000L)),
        )
        fake.snapshots.value = updated
        runCurrent()

        val after = vm.model.value!!
        assertEquals(2_000L, after.snapshot.sync.getValue(SAVINGS).refreshedAtMillis)
        assertEquals(BigDecimal("148.25"), after.groups.single().amount)
        assertEquals(before.rowLabel(before.groups.single()), after.rowLabel(after.groups.single()))
        assertEquals(before.ringLook(false), after.ringLook(false))
        assertFalse(before.rings == after.rings)
        assertFalse(after.ringLook(false) == after.ringLook(true))
    }

    @Test fun `row actions and wallet dots follow the latest holding order and scope`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        fun label() = vm.model.value!!.run { rowLabel(groups.single()) }
        val first = label()
        assertEquals(mainXor.key, first.firstHoldingKey)
        assertEquals(2, first.walletSlots.size)
        vm.toggleRow(xor.id)
        fake.snapshots.value = fake.snapshots.value.copy(
            holdings = listOf(holding(MAIN, xor, "40"), holding(SAVINGS, xor, "100"), mainMinamoto),
        )
        runCurrent()
        assertEquals(savingsXor.key, label().firstHoldingKey)
        assertTrue(label().expanded)
        vm.selectWallet(SAVINGS)
        runCurrent()
        assertFalse(label().expandable)
        assertFalse(label().expanded)
        assertTrue(label().walletSlots.isEmpty())
        assertEquals(1, label().networkCount)
    }

    @Test fun `with no saved choice a second wallet opens All wallets`() = runTest {
        val fake = FakeSource(false, PortfolioFixtures.snapshot(listOf(mainXor), wallets = listOf(MAIN)))
        val vm = viewModel(fake)
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
        fake.snapshots.value = PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS))
        advanceUntilIdle()
        assertEquals(PortfolioScope.ALL, vm.model.value?.scope)
    }

    @Test fun `tapping the only wallet is no choice, so a second wallet still opens All wallets`() = runTest {
        val fake = FakeSource(false, PortfolioFixtures.snapshot(listOf(mainXor), wallets = listOf(MAIN)))
        val vm = viewModel(fake)
        vm.openSheet(PortfolioSheet.Wallets)
        vm.selectWallet(MAIN)
        advanceUntilIdle()
        assertNull(vm.sheet.value)
        coVerify(exactly = 0) { preferences.setScope(any()) }
        fake.snapshots.value = PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS))
        advanceUntilIdle()
        assertEquals(PortfolioScope.ALL, vm.model.value?.scope)
    }

    @Test fun `a saved choice of one wallet stays when another wallet appears`() = runTest {
        coEvery { preferences.scope() } returns PortfolioScope.SELECTED
        val fake = FakeSource(false, PortfolioFixtures.snapshot(listOf(mainXor), wallets = listOf(MAIN)))
        val vm = viewModel(fake)
        fake.snapshots.value = PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS))
        advanceUntilIdle()
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
    }

    private val noPrice = PortfolioFixtures.token(xor.id, "XOR", null)

    private fun TestScope.noTotalOf(holdings: List<PortfolioHolding>, vararg sync: Pair<String, WalletSync>, connected: Boolean = true): NoTotal? {
        val snapshot = PortfolioFixtures.snapshot(holdings, wallets = listOf(MAIN, SAVINGS), sync = mapOf(*sync), connected = connected)
        return viewModel(FakeSource(false, snapshot)).model.value!!.noTotal
    }

    private val readOk = WalletSync(1L, live = true)
    private val neverRead = WalletSync(null, unread = true)
    private val readFailed = WalletSync(null, unreachable = setOf(WalletNetworkId.SORA2), unread = true)

    @Test fun `a total valued with old prices says how old they are`() = runTest {
        val old = System.currentTimeMillis() - PortfolioFreshness.PRICES_OLD_AFTER_MS - 60_000L
        fun asOf(holdings: List<PortfolioHolding>, readAt: Long?): Long? {
            val snapshot = PortfolioFixtures.snapshot(holdings, wallets = listOf(MAIN, SAVINGS), sync = mapOf(MAIN to readOk, SAVINGS to readOk))
                .copy(pricesReadAtMillis = readAt)
            return viewModel(FakeSource(false, snapshot)).model.value!!.pricesAsOf
        }
        assertEquals(old, asOf(listOf(mainXor), old))
        assertNull(asOf(listOf(mainXor), System.currentTimeMillis()))
        assertNull(asOf(listOf(mainXor), null))
        // No total, so nothing is valued with them.
        assertNull(asOf(listOf(holding(MAIN, noPrice, "5")), old))
    }

    @Test fun `a total of priced holdings has nothing to explain`() = runTest {
        assertNull(noTotalOf(listOf(mainXor), MAIN to readOk, SAVINGS to readOk))
        assertNull(noTotalOf(listOf(mainXor), MAIN to readOk, SAVINGS to neverRead))
    }

    @Test fun `holdings with no price give Price unavailable`() = runTest {
        assertEquals(NoTotal.PRICE, noTotalOf(listOf(holding(MAIN, noPrice, "5")), MAIN to readOk, SAVINGS to readOk))
    }

    @Test fun `a wallet that could not be read gives Balance unavailable, even next to unpriced holdings`() = runTest {
        assertEquals(NoTotal.FAILED, noTotalOf(emptyList(), MAIN to readFailed, SAVINGS to readFailed))
        assertEquals(NoTotal.FAILED, noTotalOf(listOf(holding(MAIN, noPrice, "5")), MAIN to readOk, SAVINGS to readFailed))
    }

    @Test fun `a network that failed for a wallet with nothing known gives Balance unavailable`() = runTest {
        val taira = WalletSync(1L, unreachable = setOf(WalletNetworkId.TAIRA))
        assertEquals(NoTotal.FAILED, noTotalOf(emptyList(), MAIN to taira, SAVINGS to readOk))
    }

    @Test fun `offline with a wallet never read gives Balance unavailable, not reading`() = runTest {
        assertEquals(NoTotal.FAILED, noTotalOf(emptyList(), MAIN to neverRead, SAVINGS to readOk, connected = false))
    }

    @Test fun `while the first read runs the list says so`() = runTest {
        assertEquals(NoTotal.READING, noTotalOf(emptyList(), MAIN to neverRead, SAVINGS to neverRead))
    }

    @Test fun `only testnet holdings have no monetary value`() = runTest {
        val taira = holding(MAIN, xor, "5", network = WalletNetworkId.TAIRA)
        assertEquals(NoTotal.TESTNET, noTotalOf(listOf(taira), MAIN to readOk, SAVINGS to readOk))
    }

    @Test fun `everything hidden, or nothing held, needs no reason`() = runTest {
        assertNull(noTotalOf(listOf(holding(MAIN, xor, "5", hidden = true)), MAIN to readOk, SAVINGS to readOk))
        assertNull(noTotalOf(emptyList(), MAIN to readOk, SAVINGS to readOk))
    }

    @Test fun `the stored chart colours are never overwritten while they load`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val stored = mapOf("all|tokens" to mapOf(xor.id to 3))
        every { preferences.observeSlots() } returns flow { gate.await(); emit(PortfolioSlotState(stored, 1L)) }
        val vm = viewModel(source())
        assertTrue(vm.model.value != null)
        coVerify(exactly = 0) { preferences.updateSlots(any(), any()) }
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(3, vm.model.value?.slots?.get(xor.id))
    }

    @Test fun `the first picture never waits for the stored chart colours`() = runTest {
        val gate = CompletableDeferred<Unit>()
        every { preferences.observeSlots() } returns flow { gate.await(); emit(PortfolioSlotState(emptyMap(), 1L)) }
        val vm = viewModel(source())
        assertTrue(vm.model.value != null)
        gate.complete(Unit)
    }

    @Test fun `an absent token scope writes a partial palette but can reproduce the complete v1 seed`() = runTest {
        val seed = PortfolioSlots.seed(PortfolioLens.TOKENS)
        val source = source()
        val rows = seed.keys.mapIndexed { i, id -> holding(MAIN, PortfolioFixtures.token(id, "T$i", 1.0), (i + 1).toString()) }
        source.snapshots.value = source.snapshots.value.copy(holdings = rows)
        val vm = viewModel(source)
        assertEquals(seed, vm.model.value!!.slots)
        coVerify(exactly = 0) { preferences.updateSlots(any(), match { "all|tokens" in it }) }

        source.snapshots.value = source.snapshots.value.copy(holdings = rows.take(1))
        runCurrent()
        coVerify { preferences.updateSlots(any(), match { it["all|tokens"] == mapOf(rows.first().token.id to 0) }) }
    }

    @Test fun `wallet colours are global while network and token colours follow the selected scope`() = runTest {
        coEvery { preferences.scope() } returns PortfolioScope.SELECTED
        val wallets = mapOf(MAIN to 3, SAVINGS to 1)
        val networks = mapOf(WalletNetworkId.SORA2.wireId to 2, WalletNetworkId.MINAMOTO.wireId to 1)
        val stored = PortfolioSlotState(mapOf("all|wallets" to wallets, "wallet:$MAIN|networks" to networks), 1L)
        every { preferences.observeSlots() } returns flowOf(stored)
        val model = viewModel(source()).model.value!!
        assertEquals(wallets, model.walletSlots)
        assertEquals(networks, model.networkSlots)
        coVerify(exactly = 1) { preferences.updateSlots(stored, mapOf("wallet:$MAIN|tokens" to mapOf(xor.id to 0))) }
    }

    @Test fun `only matching live account and colour generations may save the chart`() = runTest {
        val source = source()
        val snap = source.snapshots.value
        source.snapshots.value = snap.copy(accountGeneration = null, saved = true)
        val vm = viewModel(source)
        assertTrue(vm.model.value!!.snapshot.saved)
        source.snapshots.value = snap.copy(accountGeneration = 2L)
        runCurrent()
        coVerify(exactly = 0) { preferences.updateSlots(any(), any()) }
        source.snapshots.value = snap
        runCurrent()
        coVerify { preferences.updateSlots(PortfolioSlotState(emptyMap(), 1L), any()) }
    }

    @Test fun `the stored scope is read before the first picture, so it never flashes All wallets`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { preferences.scope() } coAnswers { gate.await(); PortfolioScope.SELECTED }
        val vm = viewModel(source())
        assertNull(vm.model.value)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
    }

    @Test fun `a delayed startup scope cannot reopen other wallets after an explicit selection`() = runTest {
        val loaded = CompletableDeferred<Unit>()
        val fake = source()
        val live = mockk<LivePortfolioSource>(relaxed = true) {
            every { savedPicture() } returns SavedPicture(fake.snapshots.value.copy(saved = true), PortfolioScope.ALL)
            every { observe() } returns fake.snapshots
            every { isSample } returns false
        }
        coEvery { preferences.scope() } coAnswers { loaded.await(); PortfolioScope.ALL }
        val vm = PortfolioViewModel(
            live, preferences, Optional.empty(), walletRouter, assetsRouter, polkaswapRouter, mainRouter, swapInteractor,
            marketCharts,
        )
        backgroundScope.launch { vm.model.collect {} }
        runCurrent()
        vm.selectWallet(MAIN)
        runCurrent()
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
        loaded.complete(Unit)
        runCurrent()
        assertEquals(listOf(MAIN), vm.model.value?.walletIds)
        coVerify(exactly = 1) { preferences.setScope(PortfolioScope.SELECTED) }
        coVerify(exactly = 1) { live.rememberScope(PortfolioScope.SELECTED) }
        coVerify(exactly = 0) { live.rememberScope(PortfolioScope.ALL) }
    }

    @Test fun `scope writes finish in order and a repeated choice repairs both stores`() = runTest {
        val live = mockk<LivePortfolioSource>(relaxed = true)
        val release = CompletableDeferred<Unit>()
        val mirrors = mutableListOf<PortfolioScope?>()
        var cached: PortfolioScope? = null
        var stored: PortfolioScope? = null
        coEvery { preferences.setScope(any()) } answers { stored = firstArg() }
        var skipSelectedOnce = true
        coEvery { live.rememberScope(any()) } coAnswers {
            val scope = firstArg<PortfolioScope?>()
            if (scope == PortfolioScope.ALL) release.await()
            mirrors += scope
            if (scope == PortfolioScope.SELECTED && skipSelectedOnce) skipSelectedOnce = false else cached = scope
        }
        val vm = viewModel(source(), live)
        vm.selectAllWallets()
        runCurrent()
        vm.selectWallet(MAIN)
        runCurrent()
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(PortfolioScope.SELECTED, mirrors.last())
        assertEquals(PortfolioScope.ALL, cached)
        stored = PortfolioScope.ALL // Another dashboard has persisted a choice.
        vm.selectWallet(MAIN)
        advanceUntilIdle()
        assertEquals(PortfolioScope.SELECTED, stored)
        assertEquals(PortfolioScope.SELECTED, cached)
        coVerify(exactly = 2) { preferences.setScope(PortfolioScope.SELECTED) }
        coVerify(exactly = 2) { live.rememberScope(PortfolioScope.SELECTED) }
    }

    @Test fun `opening all wallets during an account switch keeps the newer scope choice`() = runTest {
        val release = CompletableDeferred<Unit>()
        val fake = source().apply { selectionGate = release }
        val vm = viewModel(fake)
        vm.selectWallet(SAVINGS)
        runCurrent()
        assertTrue(vm.busy.value)
        vm.selectAllWallets()
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        assertEquals(SAVINGS, vm.model.value?.selectedWallet?.id)
        assertEquals(PortfolioScope.ALL, vm.model.value?.scope)
        coVerify(exactly = 0) { preferences.setScope(PortfolioScope.SELECTED) }
    }

    @Test fun `a repeated wallet pick during its switch keeps the original selection`() = runTest {
        val release = CompletableDeferred<Unit>()
        val fake = source().apply { selectionGate = release }
        val vm = viewModel(fake)
        vm.selectWallet(SAVINGS)
        runCurrent()
        vm.selectWallet(SAVINGS)
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        assertEquals(PortfolioScope.SELECTED, vm.model.value?.scope)
        assertEquals(SAVINGS, vm.model.value?.selectedWallet?.id)
        coVerify(exactly = 1) { preferences.setScope(PortfolioScope.SELECTED) }
    }

    @Test fun `a wallet that was read and holds nothing is empty, an unread one is not`() = runTest {
        val read = FakeSource(
            false,
            PortfolioFixtures.snapshot(emptyList(), wallets = listOf(MAIN), sync = mapOf(MAIN to WalletSync(1L, live = true))),
        )
        assertTrue(viewModel(read).model.value!!.empty)
        val unread = FakeSource(
            false,
            PortfolioFixtures.snapshot(emptyList(), wallets = listOf(MAIN), sync = mapOf(MAIN to WalletSync(null, unread = true))),
        )
        assertFalse(viewModel(unread).model.value!!.empty)
        val failed = FakeSource(
            false,
            PortfolioFixtures.snapshot(
                emptyList(),
                wallets = listOf(MAIN),
                sync = mapOf(MAIN to WalletSync(1L, unreachable = setOf(WalletNetworkId.TAIRA))),
            ),
        )
        assertFalse(viewModel(failed).model.value!!.empty)
    }

    @Test fun `opening the home reads the wallets at once, and only while it is visible`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        assertTrue(fake.refreshes.isEmpty())
        vm.setVisible(true)
        runCurrent()
        assertEquals(listOf(MAIN, SAVINGS), fake.refreshes.first())
        vm.setVisible(false)
        runCurrent()
        val count = fake.refreshes.size
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(count, fake.refreshes.size)
    }

    @Test fun `the selected wallet is read first even when it is listed last`() = runTest {
        val fake = FakeSource(
            false,
            PortfolioFixtures.snapshot(listOf(mainXor, savingsXor), wallets = listOf(MAIN, SAVINGS), selected = SAVINGS),
        )
        val vm = viewModel(fake)
        vm.setVisible(true)
        runCurrent()
        assertEquals(listOf(SAVINGS, MAIN), fake.refreshes.first())
        vm.setVisible(false)
        runCurrent()
    }

    @Test fun `quick send and receive ask for a wallet in all wallets scope`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.onQuickSend()
        assertEquals(PortfolioSheet.PickWallet(WalletAction.SEND), vm.sheet.value)
        val effects = effectsOf(vm)
        vm.onPickWallet(WalletAction.SEND, SAVINGS)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        assertNull(vm.sheet.value)
        // The host opens the Send form, which has this wallet's networks on top.
        assertEquals(listOf(PortfolioEffect.ContinueAction(WalletAction.SEND, SAVINGS)), effects)
        vm.openSora2Action(WalletAction.SEND)
        verify { assetsRouter.showSend(AssetHolder.XOR_ASSET_ID, anyNetwork = true) }
        vm.onQuickReceive()
        assertEquals(PortfolioSheet.PickWallet(WalletAction.RECEIVE), vm.sheet.value)
        vm.onPickWallet(WalletAction.RECEIVE, SAVINGS)
        advanceUntilIdle()
        assertEquals(PortfolioEffect.ContinueAction(WalletAction.RECEIVE, SAVINGS), effects.last())
        vm.openSora2Action(WalletAction.RECEIVE)
        verify { walletRouter.openQrCodeFlow() }
    }

    @Test fun `selected wallet quick actions open the Send form and receive directly`() = runTest {
        val vm = viewModel(source())
        vm.selectWallet(MAIN)
        advanceUntilIdle()
        vm.onQuickSend()
        vm.onQuickReceive()
        assertNull(vm.sheet.value)
        verify { assetsRouter.showSend(AssetHolder.XOR_ASSET_ID, anyNetwork = true) }
        verify { walletRouter.openQrCodeFlow() }
    }

    @Test fun `quick bridge opens the bridge itself, not a sheet`() = runTest {
        val vm = viewModel(source())
        vm.onQuickBridge()
        assertNull(vm.sheet.value)
        verify { walletRouter.openHashiBridge(AssetHolder.XOR_ASSET_ID) }
    }

    @Test fun `quick swap chooses an eligible holding from the selected wallet`() = runTest {
        val vm = viewModel(source())
        vm.onQuickSwap()
        assertEquals(PortfolioSheet.Swap(mainXor.key), vm.sheet.value)
    }

    @Test fun `polkaswap promotion opens the holding sheet or preselects the destination token`() = runTest {
        val vm = viewModel(source())
        vm.openPolkaswapFor(xor.id, mainXor.key)
        assertEquals(PortfolioSheet.Swap(mainXor.key), vm.sheet.value)
        vm.openPolkaswapFor(PortfolioSlots.VAL_ID, null)
        verify { polkaswapRouter.showSwap(tokenToId = PortfolioSlots.VAL_ID) }
    }

    @Test fun `wallet and asset management dismiss the sheet before routing`() = runTest {
        val vm = viewModel(source())
        vm.openSheet(PortfolioSheet.HowWeCount)
        vm.manageWallets()
        assertNull(vm.sheet.value)
        verify { mainRouter.showAccountList() }
        vm.openSheet(PortfolioSheet.Sync)
        vm.manageAssets()
        assertNull(vm.sheet.value)
        verify { assetsRouter.showFullAssetsSettings() }
    }

    @Test fun `send uses the sora2 form for sora2 and the matching nexus account for nexus holdings`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.send(savingsXor.key)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        verify { assetsRouter.showSend(xor.id, anyNetwork = false) }
        vm.send(mainMinamoto.key)
        advanceUntilIdle()
        assertEquals(listOf(PortfolioEffect.OpenNexusSend(MAIN, WalletNetworkId.MINAMOTO, mainMinamoto.address, null, null)), effects)
    }

    @Test fun `sample nexus send displays an explanation without switching wallets`() = runTest {
        val fake = source(sample = true)
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.send(mainMinamoto.key)
        advanceUntilIdle()
        assertEquals(listOf(PortfolioEffect.Message(R.string.portfolio_sample_handoff_off)), effects)
        assertTrue(fake.selected.isEmpty())
        verify(exactly = 0) { assetsRouter.showSend(any(), any()) }
    }

    @Test fun `send requires a holding that is still present visible and sendable after the switch`() = runTest {
        for (updated in listOf(savingsXor.copy(sendAvailable = false), savingsXor.copy(hidden = true), null)) {
            val gate = CompletableDeferred<Unit>()
            val fake = source().apply { selectionGate = gate }
            val vm = viewModel(fake)
            vm.send(savingsXor.key)
            runCurrent()
            assertEquals(listOf(SAVINGS), fake.selected)
            fake.snapshots.update { it.copy(holdings = listOfNotNull(mainXor, updated)) }
            gate.complete(Unit)
            advanceUntilIdle()
        }
        verify(exactly = 0) { assetsRouter.showSend(any(), any()) }
    }

    @Test fun `nexus send and details require a fresh tap when the source address changes`() = runTest {
        val original = holding(SAVINGS, xor, "7", network = WalletNetworkId.TAIRA)
        val updated = original.copy(address = "updated-taira")
        for (send in listOf(true, false)) {
            val gate = CompletableDeferred<Unit>()
            val fake = source().apply {
                selectionGate = gate
                snapshots.update { it.copy(holdings = listOf(original)) }
            }
            val vm = viewModel(fake)
            val effects = effectsOf(vm)
            val open = if (send) vm::send else vm::openAssetDetails
            open(original.key)
            runCurrent()
            assertEquals(listOf(SAVINGS), fake.selected)
            fake.snapshots.update { it.copy(holdings = listOf(updated)) }
            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue(effects.isEmpty())

            open(updated.key)
            advanceUntilIdle()
            val expected = if (send) PortfolioEffect.OpenNexusSend(SAVINGS, updated.network, updated.address, null, null)
                else PortfolioEffect.OpenNexusPage(SAVINGS, updated.network, updated.address)
            assertEquals(listOf(expected), effects)
        }
    }

    @Test fun `hidden holdings and sample detail links cannot start a wallet switch`() = runTest {
        val hidden = savingsXor.copy(hidden = true)
        val fake = source().apply { snapshots.update { it.copy(holdings = listOf(hidden)) } }
        val vm = viewModel(fake)
        vm.send(hidden.key)
        vm.openAssetDetails(hidden.key)
        val sample = source(sample = true)
        viewModel(sample).openAssetDetails(savingsXor.key)
        advanceUntilIdle()
        assertTrue(fake.selected.isEmpty())
        assertTrue(sample.selected.isEmpty())
        verify(exactly = 0) { assetsRouter.showSend(any(), any()) }
        verify(exactly = 0) { assetsRouter.showAssetDetails(any()) }
    }

    @Test fun `a holding's full page is SORA2's asset page or that network's XOR page`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.openAssetDetails("missing")
        vm.openAssetDetails(mainMinamoto.key)
        advanceUntilIdle()
        verify(exactly = 0) { assetsRouter.showAssetDetails(any()) }
        assertEquals(
            listOf(PortfolioEffect.OpenNexusPage(MAIN, WalletNetworkId.MINAMOTO, mainMinamoto.address)),
            effects,
        )
        vm.openAssetDetails(savingsXor.key)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        verify(exactly = 1) { assetsRouter.showAssetDetails(xor.id) }
    }

    @Test fun `receive selects the requested wallet and dismisses the sheet`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.openSheet(PortfolioSheet.Wallets)
        vm.receiveOnSora2(SAVINGS)
        advanceUntilIdle()
        assertEquals(listOf(SAVINGS), fake.selected)
        assertNull(vm.sheet.value)
        verify { walletRouter.openQrCodeFlow() }
    }

    @Test fun `a cached selected wallet cannot confirm a receive handoff`() = runTest {
        val fake = source().apply { publishSelection = false }
        val vm = viewModel(fake)
        vm.receiveOnSora2(SAVINGS)
        runCurrent()
        val saved = fake.snapshots.value.let { picture ->
            picture.copy(saved = true, wallets = picture.wallets.map { it.copy(selected = it.id == SAVINGS) })
        }
        fake.snapshots.value = saved
        runCurrent()
        verify(exactly = 0) { walletRouter.openQrCodeFlow() }
        assertTrue(vm.busy.value)
        fake.snapshots.value = saved.copy(saved = false)
        runCurrent()
        verify(exactly = 1) { walletRouter.openQrCodeFlow() }
        assertFalse(vm.busy.value)
    }

    @Test fun `a removed wallet cannot be selected from an old picker row`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.onQuickSend()
        fake.snapshots.update { it.copy(wallets = it.wallets.filter { wallet -> wallet.id != SAVINGS }) }
        runCurrent()
        vm.onPickWallet(WalletAction.SEND, SAVINGS)
        advanceUntilIdle()
        assertTrue(fake.selected.isEmpty())
        assertTrue(effects.isEmpty())
    }

    @Test fun `failed wallet switch reports failure and never navigates`() = runTest {
        val fake = source().apply { selectionFailure = IllegalStateException("locked") }
        val vm = viewModel(fake)
        val effects = effectsOf(vm)
        vm.receiveOnSora2(SAVINGS)
        advanceUntilIdle()
        assertEquals(listOf(PortfolioEffect.Message(R.string.portfolio_switch_failed)), effects)
        assertFalse(vm.busy.value)
        verify(exactly = 0) { walletRouter.openQrCodeFlow() }
    }

    @Test fun `a stalled wallet switch times out without routing and clears busy`() = runTest {
        val fake = source().apply { publishSelection = false }
        val vm = viewModel(fake)
        vm.receiveOnSora2(SAVINGS)
        runCurrent()
        assertTrue(vm.busy.value)
        advanceTimeBy(5_001)
        runCurrent()
        assertFalse(vm.busy.value)
        verify(exactly = 0) { walletRouter.openQrCodeFlow() }
    }

    @Test fun `concurrent wallet actions cannot start a second account switch`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = source().apply { selectionGate = gate }
        val vm = viewModel(fake)
        vm.receiveOnSora2(SAVINGS)
        runCurrent()
        vm.selectWallet(SAVINGS)
        vm.send(mainXor.key)
        vm.openAssetDetails(mainXor.key)
        runCurrent()
        assertEquals(listOf(SAVINGS), fake.selected)
        verify(exactly = 0) { assetsRouter.showSend(any(), any()) }
        verify(exactly = 0) { assetsRouter.showAssetDetails(any()) }
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.busy.value)
        verify(exactly = 1) { walletRouter.openQrCodeFlow() }
    }

    @Test fun `forced refresh includes all wallets or only the selected wallet by scope`() = runTest {
        val fake = source()
        val vm = viewModel(fake)
        vm.refreshAll()
        advanceUntilIdle()
        assertEquals(listOf(MAIN, SAVINGS), fake.refreshes.last())
        vm.selectWallet(MAIN)
        advanceUntilIdle()
        vm.refreshAll()
        advanceUntilIdle()
        assertEquals(listOf(MAIN), fake.refreshes.last())
        vm.openSheet(PortfolioSheet.Wallets)
        vm.refreshAll()
        advanceUntilIdle()
        assertEquals(listOf(MAIN, SAVINGS), fake.refreshes.last())
    }

    @Test fun `refresh failures retain the last portfolio and do not surface navigation errors`() = runTest {
        val fake = source().apply { refreshFailure = IllegalStateException("offline") }
        val vm = viewModel(fake)
        val previous = vm.model.value?.snapshot
        val effects = effectsOf(vm)
        vm.refreshAll()
        advanceUntilIdle()
        assertEquals(previous, vm.model.value?.snapshot)
        assertTrue(effects.isEmpty())
    }

}

/** Holdings nobody has past prices for. */
private object NoChart : RangedChart<StatsSeries> {
    override val stats = flowOf<RangedStats<StatsSeries>?>(null)
    override fun choose(range: StatsRange) = Unit
}
