package jp.co.soramitsu.feature_assets_impl.presentation.assetsettings

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelStore
import io.mockk.*
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.domain.AssetsInteractorImpl
import jp.co.soramitsu.feature_assets_impl.presentation.screens.fullassetsettings.FullAssetSettingsViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.*
import kotlinx.coroutines.withContext
import org.junit.*
import org.junit.Assert.*
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class AssetSettingsInteractionModelTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val instant = InstantTaskExecutorRule()
    private val account = SoraAccount("wallet-a", "A")
    private val interactor = mockk<AssetsInteractor>(relaxed = true)
    private val router = mockk<AssetsRouter>(relaxed = true)
    private val store = ViewModelStore()
    private fun asset(id: String) = Asset(Token(id, id.uppercase(), id.uppercase(), 18, true, null, 2.0, 0.0, "$"),
        false, 0, createAssetBalance().copy(transferable = BigDecimal("2"), total = BigDecimal("2")), true)
    private val catalog = listOf(asset("alpha"), asset("beta"), asset("gamma"))
    @Before fun setup() {
        coEvery { interactor.getCurSoraAccount() } returns account
        coEvery { interactor.getWhitelistAssets(account) } returns catalog
    }
    @After fun cleanup() { store.clear() }
    private fun TestScope.screen(assets: AssetsInteractor = interactor) = FullAssetSettingsViewModel(assets, router, NumbersFormatter()).also {
        store.put("settings", it)
        it.onScreenResumed()
        runCurrent()
    }

    @Test fun `search preserves displayed balances and addresses the selected token`() = runTest {
        val vm = screen(); vm.onToolbarSearch("BETA")
        assertEquals("beta", vm.settingsState.value!!.single().token.id)
        assertEquals("2 BETA", vm.settingsState.value!!.single().assetAmount)
        assertFalse(vm.dragList.value!!)
        vm.onToolbarSearch("missing"); assertTrue(vm.settingsStateEmpty.value); assertEquals("", vm.fiatSum.value)
        vm.onToolbarSearch(""); assertEquals(3, vm.settingsState.value!!.size); assertTrue(vm.dragList.value!!)
    }
    @Test fun `rapid favorite toggles use the current row state`() = runTest {
        val vm = screen(); val row = vm.settingsState.value!!.first()
        vm.onFavoriteClick(row); vm.onFavoriteClick(row); runCurrent()
        assertFalse(vm.settingsState.value!!.first().favorite)
        coVerify(exactly = 1) { interactor.tokenFavoriteOn(listOf("alpha"), account) }
        coVerify(exactly = 1) { interactor.tokenFavoriteOff(listOf("alpha"), account) }
    }
    @Test fun `outdated drag indices leave token order unchanged`() = runTest {
        val vm = screen()
        for ((from, to) in listOf(-1 to 0, 0 to -1, 5 to 0, 0 to 5)) assertFalse(vm.assetPositionChanged(from, to))
        assertEquals(listOf("alpha", "beta", "gamma"), vm.settingsState.value!!.map { it.token.id })
        coVerify(exactly = 0) { interactor.updateAssetPositions(any(), account) }
    }
    @Test fun `filtered list cannot reorder tokens hidden by the search`() = runTest {
        val vm = screen(); vm.onToolbarSearch("GAMMA")
        assertFalse(vm.assetPositionChanged(0, 1)); runCurrent()
        vm.onToolbarSearch("")
        assertEquals(listOf("alpha", "beta", "gamma"), vm.settingsState.value!!.map { it.token.id })
        coVerify(exactly = 0) { interactor.updateAssetPositions(any(), account) }
    }
    @Test fun `valid drag persists exact token positions`() = runTest {
        val vm = screen(); assertTrue(vm.assetPositionChanged(0, 2)); runCurrent()
        assertEquals(listOf("beta", "gamma", "alpha"), vm.settingsState.value!!.map { it.token.id })
        coVerify { interactor.updateAssetPositions(mapOf("beta" to 0, "gamma" to 1, "alpha" to 2), account) }
    }
    @Test fun `a drag while storage is busy saves only the first and final order`() = runTest {
        val rows = List(64) { asset("row$it") }
        coEvery { interactor.getWhitelistAssets(account) } returns rows
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<Map<String, Int>>()
        val completed = mutableListOf<Map<String, Int>>()
        coEvery { interactor.updateAssetPositions(any(), account) } coAnswers {
            val order = firstArg<Map<String, Int>>()
            started.add(order)
            if (started.size == 1) release.await()
            completed += order
        }
        val vm = screen()
        repeat(32) { from ->
            assertTrue(vm.assetPositionChanged(from, from + 1))
            runCurrent()
        }
        vm.onAction()
        runCurrent()
        val writesBeforeRelease = started.size
        release.complete(Unit)
        runCurrent()
        assertEquals(1, writesBeforeRelease)
        assertEquals(2, started.size)
        assertEquals(started, completed)
        assertEquals(1, completed.first()["row0"])
        val expected = rows.map { it.token.id }.toMutableList().apply { add(32, removeAt(0)) }
        assertEquals(expected.withIndex().associate { it.value to it.index }, completed.last())
        coVerify(exactly = 1) { interactor.updateBalanceVisibleAssets(account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `done waits for the drag and does not save the same order or close twice`() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { interactor.updateAssetPositions(any(), account) } coAnswers { release.await() }
        val vm = screen()
        vm.assetPositionChanged(0, 2)
        runCurrent()
        vm.onAction()
        vm.onNavIcon()
        runCurrent()
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(account) }
        verify(exactly = 0) { router.popBackStackFragment() }
        release.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { interactor.updateAssetPositions(any(), account) }
        coVerify(exactly = 1) { interactor.updateBalanceVisibleAssets(account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `queued edits keep their original wallet when the selection changes during a save`() = runTest {
        var selected = account
        val users = mockk<UserRepository>()
        val repository = mockk<AssetsRepository>(relaxed = true)
        val release = CompletableDeferred<Unit>()
        val writes = mutableListOf<Pair<SoraAccount, Map<String, Int>>>()
        coEvery { users.getCurSoraAccount() } coAnswers { selected }
        coEvery { repository.getAssetsWhitelist(account.substrateAddress) } returns catalog
        coEvery { repository.updateAssetPositions(any(), any()) } coAnswers {
            writes += secondArg<SoraAccount>() to firstArg<Map<String, Int>>()
            if (writes.size == 1) release.await()
        }
        val vm = screen(AssetsInteractorImpl(repository, mockk(), mockk(), mockk(), mockk(), users))
        assertTrue(vm.assetPositionChanged(0, 1))
        runCurrent()
        assertTrue(vm.assetPositionChanged(1, 2))
        vm.onAction()
        runCurrent()
        selected = SoraAccount("wallet-b", "B")
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(account, account), writes.map { it.first })
        assertEquals(mapOf("beta" to 0, "gamma" to 1, "alpha" to 2), writes.last().second)
        coVerify(exactly = 0) { repository.updateBalancesVisibleAssets(any()) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `done waits for both favorite and visibility writes even when positions are already saved`() = runTest {
        val favorite = CompletableDeferred<Unit>()
        val visibility = CompletableDeferred<Unit>()
        coEvery { interactor.tokenFavoriteOn(listOf("beta"), account) } coAnswers { favorite.await() }
        coEvery { interactor.toggleVisibilityOfToken("alpha", false, account) } coAnswers { visibility.await() }
        val vm = screen()
        assertTrue(vm.assetPositionChanged(0, 1))
        runCurrent()
        val rows = vm.settingsState.value!!
        vm.onFavoriteClick(rows[0])
        vm.onVisibilityClick(rows[1])
        vm.onAction()
        runCurrent()
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(any()) }
        verify(exactly = 0) { router.popBackStackFragment() }
        visibility.complete(Unit)
        runCurrent()
        assertFalse(rows[1].visible)
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(any()) }
        favorite.complete(Unit)
        runCurrent()
        coVerify(exactly = 1) { interactor.updateAssetPositions(any(), account) }
        coVerify(exactly = 1) { interactor.updateBalanceVisibleAssets(account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `a failed favorite during close restores its row and allows another edit`() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { interactor.tokenFavoriteOn(listOf("gamma"), account) } coAnswers {
            release.await()
            throw IllegalStateException("write failed")
        }
        val vm = screen()
        vm.onFavoriteClick(vm.settingsState.value!!.last())
        vm.onAction()
        runCurrent()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.popBackStackFragment() }
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(any()) }
        assertFalse(vm.settingsState.value!!.last().favorite)
        coEvery { interactor.tokenFavoriteOn(listOf("gamma"), account) } returns Unit
        vm.onFavoriteClick(vm.settingsState.value!!.last())
        vm.onAction()
        runCurrent()
        coVerify { interactor.updateAssetPositions(mapOf("gamma" to 0, "alpha" to 1, "beta" to 2), account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `a cancellation after commit cannot hide a later return to the previous order`() = runTest {
        val writes = mutableListOf<Map<String, Int>>()
        coEvery { interactor.updateAssetPositions(any(), account) } coAnswers {
            writes += firstArg<Map<String, Int>>()
            if (writes.size == 2) throw CancellationException()
        }
        val vm = screen()
        assertTrue(vm.assetPositionChanged(0, 2))
        runCurrent()
        assertTrue(vm.assetPositionChanged(0, 2))
        runCurrent()
        assertTrue(vm.assetPositionChanged(2, 0))
        runCurrent()
        assertEquals(3, writes.size)
        assertEquals(writes.first(), writes.last())
    }
    @Test fun `a failed list read can be closed without saving an empty order`() = runTest {
        coEvery { interactor.getWhitelistAssets(account) } throws IllegalStateException("read failed")
        val vm = screen()
        vm.onToolbarSearch("alpha")
        assertNull(vm.settingsState.value)
        vm.onAction()
        runCurrent()
        coVerify(exactly = 0) { interactor.updateAssetPositions(any(), any()) }
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(any()) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `a delayed save can only close its own screen`() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { interactor.updateAssetPositions(any(), account) } coAnswers { release.await() }
        val vm = screen()
        vm.onAction()
        runCurrent()
        vm.onScreenPaused()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.popBackStackFragment() }
        vm.onScreenResumed()
        vm.onScreenResumed()
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `failed saving stays open and done retries the current order`() = runTest {
        val vm = screen()
        coEvery { interactor.updateAssetPositions(any(), account) } throws IllegalStateException("test save failed")
        vm.onAction()
        runCurrent()
        verify(exactly = 0) { router.popBackStackFragment() }
        coVerify(exactly = 0) { interactor.updateBalanceVisibleAssets(account) }
        coEvery { interactor.updateAssetPositions(any(), account) } returns Unit
        vm.onAction()
        runCurrent()
        coVerify(exactly = 2) { interactor.updateAssetPositions(mapOf("alpha" to 0, "beta" to 1, "gamma" to 2), account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `a cancelled individual save does not disable later saves`() = runTest {
        val vm = screen()
        coEvery { interactor.updateAssetPositions(any(), account) } throws CancellationException()
        vm.assetPositionChanged(0, 2)
        runCurrent()
        coEvery { interactor.updateAssetPositions(any(), account) } returns Unit
        vm.onAction()
        runCurrent()
        coVerify(exactly = 2) { interactor.updateAssetPositions(mapOf("beta" to 0, "gamma" to 1, "alpha" to 2), account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `done closes after saving when the node does not answer or fails`() = runTest {
        coEvery { interactor.updateBalanceVisibleAssets(account) } coAnswers { CompletableDeferred<Unit>().await() }
        val silent = screen()
        silent.onAction()
        runCurrent()
        coVerify(exactly = 1) { interactor.updateAssetPositions(any(), account) }
        verify(exactly = 0) { router.popBackStackFragment() }
        advanceTimeBy(2_001)
        verify(exactly = 1) { router.popBackStackFragment() }
        coEvery { interactor.updateBalanceVisibleAssets(account) } throws IllegalStateException("node failed")
        val failing = screen()
        failing.onAction()
        runCurrent()
        verify(exactly = 2) { router.popBackStackFragment() }
    }
    @Test fun `clearing the screen during a late refresh never closes a different screen`() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { interactor.updateBalanceVisibleAssets(account) } coAnswers {
            withContext(NonCancellable) { release.await() }
        }
        val vm = screen()
        vm.onAction()
        runCurrent()
        store.clear()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.popBackStackFragment() }
    }
    @Test fun `visibility response updates its token even after a concurrent reorder`() = runTest {
        val saved = CompletableDeferred<Unit>()
        coEvery { interactor.toggleVisibilityOfToken("alpha", false, account) } coAnswers { saved.await() }
        val vm = screen(); vm.onVisibilityClick(vm.settingsState.value!!.first()); runCurrent()
        vm.assetPositionChanged(0, 2); runCurrent(); saved.complete(Unit); runCurrent()
        assertFalse(vm.settingsState.value!!.single { it.token.id == "alpha" }.visible)
        assertTrue(vm.settingsState.value!!.single { it.token.id == "beta" }.visible)
    }
    @Test fun `favorite changes can be saved when the catalog omits default tokens`() = runTest {
        coEvery { interactor.getWhitelistAssets(account) } returns catalog.map { it.copy(favorite = true) }
        val vm = screen(); vm.onFavoriteClick(vm.settingsState.value!!.first()); runCurrent()
        vm.onAction(); runCurrent()
        coVerify { interactor.updateAssetPositions(mapOf("beta" to 0, "gamma" to 1, "alpha" to 2), account) }
        verify(exactly = 1) { router.popBackStackFragment() }
    }
    @Test fun `unknown row callbacks never mutate another token`() = runTest {
        val vm = screen(); val unknown = vm.settingsState.value!!.first().copy(token = asset("unknown").token)
        vm.onFavoriteClick(unknown); vm.onVisibilityClick(unknown); runCurrent()
        coVerify(exactly = 0) { interactor.tokenFavoriteOn(any(), account) }
        coVerify(exactly = 0) { interactor.toggleVisibilityOfToken(any(), any(), account) }
    }
}
