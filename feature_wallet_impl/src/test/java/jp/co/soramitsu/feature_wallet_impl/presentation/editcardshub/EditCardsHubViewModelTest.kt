package jp.co.soramitsu.feature_wallet_impl.presentation.editcardshub

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.*
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.feature_wallet_impl.domain.CardsHubInteractorImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class EditCardsHubViewModelTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val instant = InstantTaskExecutorRule()
    private val updates = MutableStateFlow(SoraAccount("wallet", "Main") to listOf(
        CardHub(CardHubType.ASSETS, true, 0, false),
        CardHub(CardHubType.POOLS, true, 1, false),
        CardHub(CardHubType.REFERRAL_SYSTEM, false, 2, false),
        CardHub(CardHubType.BACKUP, true, -1, false),
    ))
    private val interactor = mockk<CardsHubInteractorImpl>(relaxed = true) {
        every { subscribeVisibleCardsHubList() } returns updates
    }
    private fun TestScope.subject(): EditCardsHubViewModel {
        val vm = EditCardsHubViewModel(interactor)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect() }
        runCurrent()
        return vm
    }

    @Test fun `the classic assets card is listed and fixed while optional cards can be toggled`() = runTest {
        val vm = subject()
        assertEquals(listOf(ASSETS_HUB_NAME, POOLS_HUB_NAME, BACKUP_WALLET_HUB_NAME), vm.state.value.enabledCards.map { it.hubName })
        assertEquals(listOf(REFERRAL_SYSTEM_HUB_NAME), vm.state.value.disabledCards.map { it.hubName })
        val enabled = vm.state.value.enabledCards
        assertEquals(HubCardVisibility.VISIBLE_AND_DISABLED, enabled[0].visibility)
        assertEquals(HubCardVisibility.VISIBLE_AND_ENABLED, enabled[1].visibility)
        assertEquals(HubCardVisibility.VISIBLE_AND_DISABLED, enabled[2].visibility)
        assertEquals(HubCardVisibility.NOT_VISIBLE_ENABLED, vm.state.value.disabledCards[0].visibility)
    }

    @Test fun `visibility actions wait for animation and write only the selected card`() = runTest {
        val vm = subject()
        vm.onEnabledCardItemClick(1)
        advanceTimeBy(499)
        coVerify(exactly = 0) { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) }
        advanceTimeBy(1); runCurrent()
        coVerify(exactly = 1) { interactor.updateCardVisibilityOnCardHub("wallet", POOLS_HUB_NAME, false) }
        vm.onDisabledCardItemClick(0)
        advanceTimeBy(500); runCurrent()
        coVerify(exactly = 1) { interactor.updateCardVisibilityOnCardHub("wallet", REFERRAL_SYSTEM_HUB_NAME, true) }
    }

    @Test fun `out of range animation callbacks do not change a different card`() = runTest {
        val vm = subject()
        vm.onEnabledCardItemClick(-1)
        vm.onDisabledCardItemClick(5)
        advanceTimeBy(500); runCurrent()
        coVerify(exactly = 0) { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) }
    }

    @Test fun `an earlier row disappearing during the animation cannot redirect a tap`() = runTest {
        val vm = subject()
        vm.onEnabledCardItemClick(1)
        updates.value = updates.value.first to updates.value.second.drop(1)
        advanceTimeBy(500); runCurrent()
        coVerify(exactly = 1) { interactor.updateCardVisibilityOnCardHub("wallet", POOLS_HUB_NAME, false) }
        coVerify(exactly = 0) { interactor.updateCardVisibilityOnCardHub(any(), BACKUP_WALLET_HUB_NAME, any()) }
    }

    @Test fun `a different wallet with identical cards does not inherit pending taps`() = runTest {
        val vm = subject()
        val original = updates.value
        val rendered = vm.state.value
        vm.onEnabledCardItemClick(1)
        updates.value = SoraAccount("other", "Other") to updates.value.second
        advanceTimeBy(500); runCurrent()
        assertNotEquals(rendered, vm.state.value)
        coVerify(exactly = 0) { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) }
        vm.onEnabledCardItemClick(1)
        advanceTimeBy(500); runCurrent()
        coVerify(exactly = 1) { interactor.updateCardVisibilityOnCardHub("other", POOLS_HUB_NAME, false) }
        updates.value = original
        runCurrent()
        assertEquals(rendered, vm.state.value)
    }

    @Test fun `fixed and already hidden cards cannot be changed by stale callbacks`() = runTest {
        val vm = subject()
        vm.onEnabledCardItemClick(0)
        vm.onEnabledCardItemClick(1)
        vm.onEnabledCardItemClick(2)
        updates.value = updates.value.first to updates.value.second.map {
            if (it.cardType == CardHubType.POOLS) it.copy(visibility = false) else it
        }
        advanceTimeBy(500); runCurrent()
        coVerify(exactly = 0) { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) }
    }

    @Test fun `matching taps share one pending edit through animation and storage`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) } coAnswers { gate.await() }
        val vm = subject()
        repeat(10) { vm.onEnabledCardItemClick(1) }
        advanceTimeBy(500); runCurrent()
        repeat(10) { vm.onEnabledCardItemClick(1) }
        advanceTimeBy(500); runCurrent()
        gate.complete(Unit); runCurrent()
        coVerify(exactly = 1) { interactor.updateCardVisibilityOnCardHub("wallet", POOLS_HUB_NAME, false) }
    }

    @Test fun `a failed card edit releases the pending action for retry`() = runTest {
        val vm = subject()
        var attempts = 0
        coEvery { interactor.updateCardVisibilityOnCardHub(any(), any(), any()) } coAnswers {
            if (++attempts == 1) throw java.io.IOException("busy")
        }
        repeat(2) {
            vm.onDisabledCardItemClick(0)
            advanceTimeBy(500); runCurrent()
        }
        assertEquals(2, attempts)
    }

    @Test fun `changing wallet recomputes both lists including hidden backup and visible referral`() = runTest {
        val vm = subject()
        updates.value = SoraAccount("other", "Other") to listOf(
            CardHub(CardHubType.POOLS, false, 1, false),
            CardHub(CardHubType.REFERRAL_SYSTEM, true, 2, false),
            CardHub(CardHubType.BACKUP, false, -1, false),
            CardHub(CardHubType.ASSETS, false, 0, false),
        )
        runCurrent()
        assertEquals(listOf(REFERRAL_SYSTEM_HUB_NAME), vm.state.value.enabledCards.map { it.hubName })
        assertEquals(HubCardVisibility.VISIBLE_AND_ENABLED, vm.state.value.enabledCards[0].visibility)
        assertEquals(listOf(POOLS_HUB_NAME, BACKUP_WALLET_HUB_NAME, ASSETS_HUB_NAME), vm.state.value.disabledCards.map { it.hubName })
        assertEquals(HubCardVisibility.NOT_VISIBLE_DISABLED, vm.state.value.disabledCards[1].visibility)
    }
}
