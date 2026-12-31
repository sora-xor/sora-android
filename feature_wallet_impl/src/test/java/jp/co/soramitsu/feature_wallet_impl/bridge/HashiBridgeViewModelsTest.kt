package jp.co.soramitsu.feature_wallet_impl.bridge

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.SavedStateHandle
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.createAssetBalance
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.ethereum.EthHex
import jp.co.soramitsu.common.hashi.HashiApprovedRequest
import jp.co.soramitsu.common.hashi.HashiBlock
import jp.co.soramitsu.common.hashi.HashiBridgeContract
import jp.co.soramitsu.common.hashi.HashiCurrency
import jp.co.soramitsu.common.hashi.HashiPeerSignature
import jp.co.soramitsu.common.hashi.HashiRequestStatus
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_main_api.domain.model.PinCodeAction
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.feature_wallet_impl.presentation.bridge.transferGuidance
import jp.co.soramitsu.feature_wallet_impl.presentation.bridge.HashiAvailabilityUi
import jp.co.soramitsu.feature_wallet_impl.presentation.bridge.HashiBridgeViewModel
import jp.co.soramitsu.feature_wallet_impl.presentation.bridge.HashiTransferAction
import jp.co.soramitsu.feature_wallet_impl.presentation.bridge.HashiTransferViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@OptIn(ExperimentalCoroutinesApi::class)
class HashiBridgeViewModelsTest {

    @get:Rule
    val instant: TestRule = InstantTaskExecutorRule()

    @get:Rule
    val main = MainCoroutineRule()

    private val sora = FakeSora()
    private val ethereum = FakeEthereum()
    private val accounts = FakeAccounts()
    private val store = InMemoryStore()
    // No monitor loop of its own: with no poll interval it would spin on real threads, holding the
    // service's lock, and a confirmation resumed from that thread lands after advanceUntilIdle().
    // The pages read the transfer themselves; the tests drive every read.
    private val service = HashiBridgeService(sora, ethereum, accounts, store, pollIntervalMillis = 0, backgroundMonitoring = false)
    private val walletRouter = mockk<WalletRouter>(relaxed = true)
    private val mainRouter = mockk<MainRouter>(relaxed = true)
    private val resources = mockk<ResourceManager> { every { getString(any()) } answers { "s${firstArg<Int>()}" } }
    private val usdt = Token(USDT_ID, "Tether", "USDT", 18, true, null, null, null, null)
    private val assets = mockk<AssetsInteractor> {
        coEvery { getCurSoraAccount() } returns testAccount
        coEvery { getWhitelistAssets() } returns listOf(
            Asset(usdt, false, 0, createAssetBalance(BigDecimal.TEN), true),
        )
    }

    private fun bridgeViewModel(assetId: String? = USDT_ID, service: HashiBridgeService = this.service) = HashiBridgeViewModel(
        SavedStateHandle(if (assetId != null) mapOf(HashiBridgeViewModel.ARG_ASSET_ID to assetId) else emptyMap()),
        service, assets, walletRouter, mainRouter, mockk<BasicClipboardManager>(relaxed = true), resources, NumbersFormatter(),
    )

    /**
     * A service whose background work (the submission that goes on after the screen hands it over)
     * runs on the test's clock as ordinary (foreground) work, so advanceUntilIdle() runs it to the end
     * instead of racing a real thread. (TestScope.backgroundScope would not do: advanceUntilIdle()
     * stops once only background work is left.) The caller cancels [scope] when the test ends.
     */
    private fun serviceOnTestClock(scope: CoroutineScope) =
        HashiBridgeService(sora, ethereum, accounts, store, pollIntervalMillis = 0, backgroundScope = scope, backgroundMonitoring = false)

    @Test
    fun `today's paused bridge shows the banner and keeps Continue off`() = runTest {
        sora.blocks = setOf(HashiBlock.SIGNERS_UNVERIFIED)
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        val state = viewModel.state.value
        assertEquals(HashiAvailabilityUi.PAUSED, state.availability)
        assertNotNull(state.input)
        assertEquals(TestEthAccount.ADDRESS, state.recipient)
        assertFalse(state.canContinue)
        viewModel.onContinue()
        advanceUntilIdle()
        assertNull(viewModel.state.value.confirm)
        assertTrue(sora.signed.isEmpty())
    }

    @Test
    fun `a failed Max balance read leaves the typed amount intact`() = runTest {
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        coEvery { assets.getAssetOrThrow(USDT_ID) } throws java.io.IOException("offline")
        viewModel.onMax()
        advanceUntilIdle()
        assertEquals(BigDecimal.ONE, viewModel.state.value.input?.amount)
        assertEquals("s${R.string.hashi_bridge_error_read}", viewModel.state.value.notice)
    }

    @Test
    fun `Max ignores a late balance after an edit and propagates cancellation without an error`() = runTest {
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        val balance = kotlinx.coroutines.CompletableDeferred<Asset>()
        coEvery { assets.getAssetOrThrow(USDT_ID) } coAnswers { balance.await() }
        viewModel.onMax()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        balance.complete(Asset(usdt, false, 0, createAssetBalance(BigDecimal.TEN), true))
        advanceUntilIdle()
        assertEquals(BigDecimal.ONE, viewModel.state.value.input?.amount)
        coEvery { assets.getAssetOrThrow(USDT_ID) } throws kotlinx.coroutines.CancellationException("cancelled")
        viewModel.onMax()
        advanceUntilIdle()
        assertNull(viewModel.state.value.notice)
        assertEquals(BigDecimal.ONE, viewModel.state.value.input?.amount)
    }

    @Test
    fun `a failed status read is unreadable, not open`() = runTest {
        val failing = object : HashiSoraGateway by sora {
            override suspend fun availability() = throw java.io.IOException("offline")
        }
        val viewModel = HashiBridgeViewModel(
            SavedStateHandle(), HashiBridgeService(failing, ethereum, accounts, store), assets, walletRouter, mainRouter,
            mockk(relaxed = true), resources, NumbersFormatter(),
        )
        advanceUntilIdle()
        assertEquals(HashiAvailabilityUi.UNREADABLE, viewModel.state.value.availability)
        assertFalse(viewModel.state.value.canContinue)
    }

    @Test
    fun `Continue quotes, Confirm asks for the PIN and only the PIN result sends`() = runTest {
        val background = CoroutineScope(StandardTestDispatcher(testScheduler))
        try {
            continueConfirmAndPin(bridgeViewModel(service = serviceOnTestClock(background)))
        } finally {
            background.cancel()
        }
    }

    private suspend fun TestScope.continueConfirmAndPin(viewModel: HashiBridgeViewModel) {
        advanceUntilIdle()
        assertEquals(HashiAvailabilityUi.OPEN, viewModel.state.value.availability)
        // The amount field takes USDT's 6 Ethereum decimals.
        assertEquals(6, viewModel.state.value.input!!.token.precision)
        viewModel.onAmount(BigDecimal("1.5"))
        assertTrue(viewModel.state.value.canContinue)
        viewModel.onContinue()
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.confirm)
        assertTrue(sora.signed.isEmpty())
        viewModel.onConfirm()
        verify(exactly = 1) { mainRouter.showPin(PinCodeAction.CONFIRM_BRIDGE) }
        assertTrue(sora.signed.isEmpty())
        viewModel.onPinConfirmed()
        advanceUntilIdle()
        assertEquals(1, sora.submitted.size)
        val record = store.transfers(testAccount.substrateAddress).single()
        assertEquals("1500000", record.ethAmount)
        viewModel.onScreenResumed()
        // The new transfer's page replaces the form: Back does not return to a form that could start it again.
        verify { walletRouter.openHashiBridgeTransfer(record.id, replacingForm = true) }
    }

    @Test
    fun `a sheet refused after the PIN because the bridge paused meanwhile says why, and the banner shows it`() = runTest {
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        viewModel.onContinue()
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.confirm)
        // The guardians halt the signers while the sheet is open.
        sora.blocks = setOf(HashiBlock.GUARDIAN_HALT)
        viewModel.onConfirm()
        viewModel.onPinConfirmed()
        advanceUntilIdle()
        val paused = "s${jp.co.soramitsu.common.R.string.hashi_bridge_paused}"
        val halt = "s${jp.co.soramitsu.common.R.string.hashi_bridge_reason_guardian_halt}"
        assertEquals("$paused\n$halt", viewModel.state.value.notice)
        assertEquals(HashiAvailabilityUi.PAUSED, viewModel.state.value.availability)
        assertEquals(listOf(halt), viewModel.state.value.pauseReasons)
        assertTrue(sora.signed.isEmpty())
    }

    @Test
    fun `a refused quote is explained and nothing is signed`() = runTest {
        sora.locked[USDT_ID] = BigInteger.ONE
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        viewModel.onContinue()
        advanceUntilIdle()
        assertEquals("s${jp.co.soramitsu.common.R.string.hashi_bridge_error_liquidity}", viewModel.state.value.notice)
        assertNull(viewModel.state.value.confirm)
        assertTrue(sora.signed.isEmpty())
    }

    @Test
    fun `an account without a recovery phrase has no Ethereum account and cannot continue`() = runTest {
        accounts.address = null
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal.ONE)
        assertTrue(viewModel.state.value.noEthereumAccount)
        assertFalse(viewModel.state.value.canContinue)
    }

    @Test
    fun `the progress page claims an approved withdrawal through the PIN, even while paused`() = runTest {
        val quote = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, TestEthAccount.ADDRESS)
        val record = service.sendOutgoing(testAccount, quote, "USDT")
        val requestHash = EthHex.decode(record.requestHash!!)
        sora.approved[record.requestHash!!] = HashiApprovedRequest(
            HashiCurrency.TokenAddress(USDT_TOKEN), BigInteger.valueOf(1_000_000), TestEthAccount.address,
            ByteArray(20) { 3 }, requestHash, listOf(HashiPeerSignature(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 1)),
        )
        sora.status(requestHash, HashiRequestStatus.APPROVALS_READY)
        service.refresh(testAccount, record.id)
        sora.blocks = setOf(HashiBlock.SIGNERS_DOWN)
        val viewModel = HashiTransferViewModel(
            SavedStateHandle(mapOf(HashiTransferViewModel.ARG_TRANSFER_ID to record.id)),
            service, assets, mainRouter, mockk(relaxed = true), resources, NumbersFormatter(),
        )
        advanceUntilIdle()
        assertEquals(HashiTransferAction.CLAIM, viewModel.state.value.action)
        assertEquals(R.string.bridge_review_claim, viewModel.state.value.guidance)
        viewModel.onPrimaryAction()
        advanceUntilIdle()
        assertNotNull(viewModel.state.value.confirm)
        assertTrue(ethereum.sent.isEmpty())
        viewModel.onConfirm()
        verify(exactly = 1) { mainRouter.showPin(PinCodeAction.CONFIRM_BRIDGE) }
        viewModel.onPinConfirmed()
        advanceUntilIdle()
        assertEquals(1, ethereum.sent.size)
        assertEquals(HashiTransferState.CLAIM_SUBMITTED, store.get(testAccount.substrateAddress, record.id)!!.state)
        assertTrue(viewModel.state.value.canSpeedUp)
        assertEquals(R.string.bridge_wait_eth, viewModel.state.value.guidance)
        assertEquals(HashiBridgeContract.BRIDGE_ADDRESS.lowercase(), store.get(testAccount.substrateAddress, record.id)!!.step(HashiEthIntent.CLAIM)!!.to)
    }

    @Test
    fun `a transfer whose tokens never left the wallet is not told to stop sending`() = runTest {
        val quote = service.quoteOutgoing(testAccount, USDT_ID, BigDecimal.ONE, TestEthAccount.ADDRESS)
        val sent = service.sendOutgoing(testAccount, quote, "USDT").copy(state = HashiTransferState.FAILED)
        for (failure in listOf(HashiFailure.NOT_SENT, HashiFailure.REFUSED_BEFORE_SEND, HashiFailure.FAILED_ON_SORA)) {
            assertNull(transferGuidance(sent.copy(failure = failure), null))
        }
        assertEquals(R.string.bridge_verify, transferGuidance(sent.copy(failure = HashiFailure.FAILED_BY_BRIDGE), null))
    }

    @Test
    fun `the deposit sheet names the token approvals its one PIN also signs`() = runTest {
        every { resources.getString(R.string.hashi_bridge_confirm_approval) } returns "approve %1\$s to %2\$s"
        // An older, smaller allowance exists: it is reset to 0 first, then the amount is approved.
        ethereum.allowance = java.math.BigInteger.TEN
        val viewModel = bridgeViewModel()
        advanceUntilIdle()
        viewModel.onDirection(HashiDirection.ETHEREUM_TO_SORA)
        advanceUntilIdle()
        viewModel.onAmount(BigDecimal("1.000009"))
        viewModel.onContinue()
        advanceUntilIdle()
        val sheet = checkNotNull(viewModel.state.value.confirm)
        assertEquals("1.000009 USDT", sheet.amount)
        assertEquals(
            listOf(
                "approve 1.000009 USDT to ${jp.co.soramitsu.common.hashi.HashiBridgeContract.BRIDGE_ADDRESS}",
                "s${R.string.hashi_bridge_confirm_approval_reset}",
            ),
            sheet.notes,
        )

        // With the allowance in place the PIN signs the deposit alone: nothing else is named.
        viewModel.onDismissConfirm()
        ethereum.allowance = java.math.BigInteger.valueOf(2_000_000)
        viewModel.onContinue()
        advanceUntilIdle()
        assertTrue(checkNotNull(viewModel.state.value.confirm).notes.isEmpty())
    }

    @Test
    fun `the token picker never prints a 0 for a balance the wallet has not read yet`() = runTest {
        // A newly imported account: the wallet's saved row is a placeholder of 0 until the first sync.
        coEvery { assets.getWhitelistAssets() } returns listOf(Asset(usdt, false, 0, createAssetBalance(BigDecimal.ZERO), true))
        val viewModel = bridgeViewModel(assetId = null)
        advanceUntilIdle()
        assertEquals("no figure, not a false 0", "", viewModel.state.value.assets.single().balance)

        // The balance is read; the picker shows it the next time it opens.
        coEvery { assets.getWhitelistAssets() } returns listOf(Asset(usdt, false, 0, createAssetBalance(BigDecimal.TEN), true))
        viewModel.onOpenPicker()
        advanceUntilIdle()
        assertTrue(viewModel.state.value.assets.single().balance.contains("10"))
    }
}
