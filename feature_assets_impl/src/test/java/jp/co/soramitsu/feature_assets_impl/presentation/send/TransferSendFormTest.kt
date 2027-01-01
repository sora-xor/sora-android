@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.feature_assets_impl.presentation.send

import android.graphics.drawable.PictureDrawable
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModelStore
import io.mockk.*
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.AccountAvatarGenerator
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.QrException
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.domain.QrCodeInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_assets_impl.presentation.screens.send.*
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.test_data.TestAssets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

/**
 * The Send form opened without a recipient: whom it accepts, what it says meanwhile, the networks on
 * top of it, and that nothing of it loosens what a transfer is checked against. No signer, no transport.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TransferSendFormTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val liveData = InstantTaskExecutorRule()
    private val own = "cn-own"
    private val friend = "cn-friend"
    private val savings = "cn-savings"
    private val tairaAddress = "test-friend"
    private val assets = MutableStateFlow(listOf(TestAssets.xorAsset(BigDecimal.TEN), TestAssets.valAsset(BigDecimal.TEN)))
    private val xor get() = assets.value[0].token.id
    private val valToken get() = assets.value[1].token.id
    private val account = MutableStateFlow(SoraAccount(own, "Wallet"))
    private val interactor = mockk<AssetsInteractor>()
    private val resources = mockk<ResourceManager> { every { getString(any()) } answers { "resource-${firstArg<Int>()}" } }
    private val clipboard = mockk<BasicClipboardManager>(relaxed = true)
    private val qr = mockk<QrCodeInteractor>()
    private val avatar = mockk<AccountAvatarGenerator> { every { createAvatar(any(), any()) } returns mockk<PictureDrawable>() }
    private val others = FakeOthers()
    private val store = ViewModelStore()

    /** The other networks' sends as the wallet home lends them: what it was asked, and what it shows. */
    private class FakeOthers : OtherNetworkSends {
        override val networks = MutableStateFlow<List<WalletNetworkChoice>>(emptyList())
        override val current = MutableStateFlow<OtherNetworkSend?>(null)
        val events = mutableListOf<String>()
        var opens = true
        override fun choices() = networks.value
        override fun open(network: WalletNetworkId, recipient: String?, amount: BigDecimal?): Boolean {
            events += "open:${network.wireId}:$recipient:${amount?.toPlainString()}"
            if (opens) current.value = OtherNetworkSend(network, OtherNetworkSend.Step.FORM, amount, false)
            return opens
        }
        override fun back() { events += "back" }
        override fun close() { events += "close"; current.value = null }
        override fun leave() { events += "leave" }
        override fun beginScan(): Boolean { events += "begin-scan"; return true }
        override fun finishScan(value: String?, cameraPermissionDenied: Boolean) { events += "finish-scan:$value:$cameraPermissionDenied" }
        @Composable override fun Page(scrollState: ScrollState, networks: SendNetworks?, onNetwork: (WalletNetworkId) -> Unit,
            onSwitchNetwork: (WalletNetworkId, String) -> Unit, onScan: () -> Unit) = Unit
    }
    private var loadRecipients: suspend (String) -> List<SendRecipientRow> = { walletId ->
        listOf(SendRecipientRow(savings, "Savings"), SendRecipientRow(friend), SendRecipientRow(walletId, "Me"))
    }
    private val book = object : SendRecipientBook {
        override suspend fun suggestions(network: WalletNetworkId, walletId: String, sentTo: List<String>) =
            loadRecipients(walletId)
        override fun isAddress(network: WalletNetworkId, text: String) =
            text.startsWith(if (network == WalletNetworkId.SORA2) "cn-" else "test-")
    }

    private fun choices(sora2: String? = "10", taira: String? = "25000") = WalletNetworkChoices.make(
        WalletNetworkAction.SEND, mapOf(WalletNetworkId.SORA2 to own, WalletNetworkId.TAIRA to "test-own"),
        listOfNotNull(sora2?.let { WalletNetworkId.SORA2 to it }, taira?.let { WalletNetworkId.TAIRA to it }).toMap(), { true },
    )

    @Before fun setup() {
        mockkObject(WalletDiagnostics); every { WalletDiagnostics.recordException(any()) } just Runs
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets
        every { interactor.subscribeAssetsNotListedOfCurAccount() } returns flowOf(emptyList())
        every { interactor.flowCurSoraAccount() } returns account
        coEvery { interactor.getCurSoraAccount() } answers { account.value }
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } returns BigDecimal("0.07")
        coEvery { interactor.isNotEnoughXorLeftAfterTransaction(any(), any()) } returns false
    }
    @After fun cleanup() { store.clear(); unmockkObject(WalletDiagnostics) }

    private fun vm(recipient: String = "", amount: String? = null, anyNetwork: Boolean = false, asset: String = xor) = TransferAmountViewModel(
        interactor, mockk<WalletRouter>(relaxed = true), mockk<AssetsRouter>(relaxed = true), NumbersFormatter(), clipboard, resources, avatar,
        book, qr, others, mockk(relaxed = true), recipient, asset, amount, anyNetwork,
    ).also { store.put("vm${store.keys().size}", it) }
    private val TransferAmountViewModel.actions get() = recipientActions
    private val TransferAmountViewModel.state get() = sendState.value

    // ── Who ───────────────────────────────────────────────────────────────────────────────────

    @Test fun theFormOpensAtOnceWithTheOtherWalletsAndRecentsAndNeverTheWalletItself() = runTest {
        val vm = vm(); advanceUntilIdle()
        assertEquals(listOf(savings, friend), vm.recipient.value.rows.map { it.address })
        assertEquals("Savings", vm.recipient.value.rows.first().name)
        assertEquals(SendButton.EnterRecipient, vm.state.button)
        assertTrue(vm.state.input!!.enabled)
        assertNull(vm.networks.value)
    }
    @Test fun aRecipientTheCallerChoseIsThereFromTheStart() = runTest {
        val vm = vm(recipient = friend, amount = "2"); advanceUntilIdle()
        assertEquals(friend, vm.recipient.value.chosen?.address)
        assertEquals(friend, vm.state.address)
        assertEquals(SendButton.Review(true), vm.state.button)
    }

    @Test fun refreshingTheSameWalletWhileRecentsLoadDoesNotLoseSuggestions() = runTest {
        val read = CompletableDeferred<List<SendRecipientRow>>()
        loadRecipients = { read.await() }
        val vm = vm()
        runCurrent()
        account.value = account.value.copy(accountName = "Renamed")
        runCurrent()
        read.complete(listOf(SendRecipientRow(friend)))
        advanceUntilIdle()
        assertEquals(friend, vm.recipient.value.rows.singleOrNull()?.address)
    }

    @Test fun slowRecentsCannotHoldTheNextWalletOrRestoreThePreviousSuggestions() = runTest {
        val read = CompletableDeferred<List<SendRecipientRow>>()
        loadRecipients = { wallet ->
            if (wallet == own) withContext(NonCancellable) { read.await() }
            else listOf(SendRecipientRow(own, "Wallet"))
        }
        val vm = vm()
        runCurrent()
        account.value = SoraAccount(savings, "Savings")
        runCurrent()
        val before = vm.recipient.value.rows.map { it.address }
        read.complete(listOf(SendRecipientRow(friend)))
        advanceUntilIdle()
        assertEquals(listOf(own), before)
        assertEquals(listOf(own), vm.recipient.value.rows.map { it.address })
    }
    @Test fun theWalletItselfIsRefusedEvenWhenItsAddressWasNotKnownYet() = runTest {
        every { interactor.flowCurSoraAccount() } returns kotlinx.coroutines.flow.flow { kotlinx.coroutines.delay(1_000); emit(account.value) }
        val vm = vm(); runCurrent()
        vm.actions.onPaste(own); runCurrent()
        assertEquals(own, vm.state.address)
        advanceUntilIdle()
        assertEquals("", vm.state.address)
        assertEquals(SendRecipientNotice.OwnAddress, vm.recipient.value.notice)
        assertEquals(SendButton.EnterRecipient, vm.state.button)
    }
    @Test fun anAddressOfAnotherNetworkChoosesNobodyAndSwitchesNothing() = runTest {
        others.networks.value = choices()
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        vm.actions.onPaste(tairaAddress); advanceUntilIdle()
        assertEquals(SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, tairaAddress), vm.recipient.value.notice)
        assertEquals("", vm.state.address)
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
        assertTrue(others.events.isEmpty())
    }
    @Test fun copyingWithNobodyChosenCopiesNothing() = runTest {
        val vm = vm(); advanceUntilIdle(); vm.copyAddress()
        verify(exactly = 0) { clipboard.addToClipboard(any(), any()) }; assertNull(vm.copiedToast.value)
    }

    // ── The fee: an estimate is shown, only the exact fee is checked against ──────────────────

    @Test fun theFeeIsKnownBeforeAnyoneIsChosenAndChecksNothing() = runTest {
        val vm = vm(); advanceUntilIdle()
        assertEquals("0.07 XOR", vm.state.fee)
        coVerify(exactly = 1) { interactor.calcTransactionFee(own, any(), any(), own) }
        vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        assertFalse(vm.state.reviewEnabled)
        assertEquals(SendButton.EnterRecipient, vm.state.button)
        // The estimate is not read again for every amount.
        coVerify(exactly = 1) { interactor.calcTransactionFee(any(), any(), any(), any()) }
        vm.onConfirmClick(); advanceUntilIdle()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }
    }
    @Test fun choosingSomeoneReadsTheExactFeeOfThatTransferAndOpensReview() = runTest {
        val vm = vm(); advanceUntilIdle()
        vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        coEvery { interactor.calcTransactionFee(friend, any(), any(), any()) } returns BigDecimal("0.09")
        vm.actions.onPaste(friend); advanceUntilIdle()
        assertEquals("0.09 XOR", vm.state.fee)
        assertTrue(vm.state.reviewEnabled)
        assertEquals(SendButton.Review(true), vm.state.button)
        coVerify(exactly = 1) { interactor.calcTransactionFee(friend, any(), BigDecimal("2"), own) }
    }
    @Test fun takingTheRecipientBackClosesReviewAndForgetsTheExactFee() = runTest {
        val vm = vm(recipient = friend, amount = "2"); advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        vm.actions.onClear(); advanceUntilIdle()
        assertFalse(vm.state.reviewEnabled)
        vm.onConfirmClick(); advanceUntilIdle()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }
    }
    @Test fun aFeeReadForOneRecipientNeverSendsToAnother() = runTest {
        val vm = vm(recipient = friend, amount = "2"); advanceUntilIdle()
        val slow = CompletableDeferred<BigDecimal?>()
        coEvery { interactor.calcTransactionFee(savings, any(), any(), any()) } coAnswers { slow.await() }
        vm.actions.onClear(); vm.actions.onPaste(savings); runCurrent()
        assertFalse(vm.state.reviewEnabled)
        assertEquals(SendButton.Checking, vm.state.button)
        vm.onConfirmClick(); runCurrent()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }
        slow.complete(BigDecimal("0.07")); advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) } returns TransactionOutcome.Confirmed("hash", "block")
        vm.onConfirmClick(); advanceUntilIdle()
        coVerify(exactly = 1) { interactor.observeTransfer(savings, any(), BigDecimal("2"), BigDecimal("0.07"), own, false) }
    }
    @Test fun anEstimateThatFailsIsALineInTheFormAndNoDialog() = runTest {
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } returns null
        val vm = vm(); advanceUntilIdle()
        assertEquals(NetworkFeeUnavailable.OTHER, vm.state.feeUnavailable)
        assertNull(vm.errorFromResourceLiveData.value)
        // With someone chosen the same failure is of a transfer the person is making: it says so as before.
        vm.actions.onPaste(friend); vm.amountChanged(BigDecimal.ONE); advanceUntilIdle()
        assertNotNull(vm.errorFromResourceLiveData.value)
        assertEquals(SendButton.FeeUnavailable, vm.state.button)
    }
    @Test fun recipientChosenDuringInitialEstimateGetsTheExactFee() = runTest {
        val pending = CompletableDeferred<BigDecimal?>()
        coEvery { interactor.calcTransactionFee(own, any(), any(), own) } coAnswers { pending.await() }
        val vm = vm(amount = "1")
        runCurrent()
        vm.actions.onPaste(friend)
        advanceUntilIdle()
        pending.complete(BigDecimal("9"))
        advanceUntilIdle()
        assertEquals("0.07 XOR", vm.state.fee)
        assertEquals(SendButton.Review(true), vm.state.button)
    }

    @Test fun editDuringInitialFeeReadDoesNotLeaveTheFormCheckingForever() = runTest {
        val pending = CompletableDeferred<BigDecimal?>()
        coEvery { interactor.calcTransactionFee(friend, any(), BigDecimal.ONE, own) } coAnswers { pending.await() }
        val vm = vm(recipient = friend, amount = "1")
        runCurrent()
        vm.amountChanged(BigDecimal("2"))
        advanceUntilIdle()
        pending.complete(BigDecimal("9"))
        advanceUntilIdle()
        assertEquals(SendButton.Review(true), vm.state.button)
        assertEquals("2.07 XOR", vm.state.total)
        coVerify { interactor.calcTransactionFee(friend, any(), BigDecimal("2"), own) }
    }

    @Test fun aFailedInitialAccountLookupCanBeRetriedWithoutEditing() = runTest {
        every { interactor.flowCurSoraAccount() } returns emptyFlow()
        coEvery { interactor.getCurSoraAccount() } throws IllegalStateException("temporarily unavailable")
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertEquals(SendButton.FeeUnavailable, vm.state.button)
        coEvery { interactor.getCurSoraAccount() } returns account.value
        vm.onRetryFee()
        advanceUntilIdle()
        assertEquals(SendButton.Review(true), vm.state.button)
    }

    @Test fun lateInitialAccountLookupCannotReplaceTheSelectedWallet() = runTest {
        val pending = CompletableDeferred<SoraAccount>()
        val selected = CompletableDeferred<SoraAccount>()
        every { interactor.flowCurSoraAccount() } returns flow { emit(selected.await()) }
        coEvery { interactor.getCurSoraAccount() } coAnswers { pending.await() }
        val vm = vm(recipient = friend, amount = "1")
        runCurrent()
        selected.complete(SoraAccount(savings, "Savings"))
        runCurrent()
        pending.complete(account.value)
        advanceUntilIdle()
        coVerify(exactly = 0) { interactor.calcTransactionFee(any(), any(), any(), own) }
        coVerify { interactor.calcTransactionFee(friend, any(), BigDecimal.ONE, savings) }
        assertEquals(SendButton.Review(true), vm.state.button)
    }

    @Test fun aWalletChangeCannotLeaveTheReviewShowingThePreviousWalletFee() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        account.value = SoraAccount(savings, "Savings")
        advanceUntilIdle()
        assertFalse(vm.state.reviewEnabled)
        assertEquals("", vm.state.fee)
        assertEquals(NetworkFeeUnavailable.OTHER, vm.state.feeUnavailable)
        assertFalse(vm.state.feeLoading)
        vm.onRetryFee()
        advanceUntilIdle()
        coVerify { interactor.calcTransactionFee(friend, any(), BigDecimal.ONE, savings) }
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun aQueuedAmountEditCannotAcceptTheNextWalletFeeWithoutRetry() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        vm.amountChanged(BigDecimal("2"))
        runCurrent()
        account.value = SoraAccount(savings, "Savings")
        advanceUntilIdle()
        assertEquals(NetworkFeeUnavailable.OTHER, vm.state.feeUnavailable)
        assertFalse(vm.state.reviewEnabled)
        coVerify(exactly = 0) { interactor.calcTransactionFee(friend, any(), any(), savings) }
        vm.onRetryFee()
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        coVerify(exactly = 1) { interactor.calcTransactionFee(friend, any(), BigDecimal("2"), savings) }
    }

    @Test fun aQueuedAmountEditCannotReplaceTheImmediateQuoteForANewToken() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        var calls = 0
        coEvery { interactor.calcTransactionFee(friend, match { it.id == valToken }, any(), own) } coAnswers {
            if (++calls != 1) error("Unexpected second quote")
            BigDecimal("0.04")
        }
        vm.amountChanged(BigDecimal("2"))
        runCurrent()
        vm.onTokenChange(valToken)
        runCurrent()
        assertTrue(vm.onReviewClick())
        vm.setCurDestination(SendRoutes.confirm)
        advanceUntilIdle()
        assertEquals("0.04 XOR", vm.state.fee)
        assertTrue(vm.state.reviewEnabled)
        assertEquals(1, calls)
    }

    @Test fun repeatedAndLateFeeRetriesCannotSupersedeTheSuccessfulRetry() = runTest {
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } throws IllegalStateException("offline")
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertNotNull(vm.state.feeUnavailable)
        val fee = CompletableDeferred<BigDecimal>()
        var retries = 0
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } coAnswers {
            retries++
            fee.await()
        }
        vm.onRetryFee()
        vm.onRetryFee()
        runCurrent()
        fee.complete(BigDecimal("0.05"))
        advanceUntilIdle()
        vm.onRetryFee()
        advanceUntilIdle()
        assertEquals(1, retries)
        assertEquals("0.05 XOR", vm.state.fee)
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun anInterruptedFeeReadOffersRetryAndKeepsWatchingBalances() = runTest {
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } throws
            kotlinx.coroutines.CancellationException("read cancelled")
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertEquals(SendButton.FeeUnavailable, vm.state.button)
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } returns BigDecimal("0.05")
        vm.onRetryFee()
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        assets.value = listOf(TestAssets.xorAsset(BigDecimal("0.1")))
        advanceUntilIdle()
        assertEquals(SendButton.NotEnough("XOR"), vm.state.button)
    }

    @Test fun maxUsesAFreshEstimateWhenTheAssetListComesBack() = runTest {
        val original = assets.value
        val vm = vm()
        advanceUntilIdle()
        assets.value = emptyList()
        advanceUntilIdle()
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } returns BigDecimal("0.11")
        assets.value = original
        advanceUntilIdle()
        assertEquals("0.11 XOR", vm.state.fee)
        vm.optionSelected(100)
        advanceUntilIdle()
        assertEquals(BigDecimal("9.89"), vm.state.input!!.amount)
    }

    @Test fun anUnavailableFeeBalanceCannotLeaveAnEditedAmountCheckingForever() = runTest {
        val original = assets.value
        val vm = vm(recipient = friend, asset = valToken, amount = "1")
        advanceUntilIdle()
        assets.value = listOf(original.last())
        advanceUntilIdle()
        vm.amountChanged(BigDecimal("2"))
        advanceUntilIdle()
        assertEquals(SendButton.BalanceUnavailable, vm.state.button)
        assertFalse(vm.state.feeLoading)
        assertFalse(vm.state.reviewEnabled)
        assets.value = original
        advanceUntilIdle()
        assertEquals(SendButton.Review(true), vm.state.button)
    }

    @Test fun switchingTokensCannotDisplayTheOldFeeWhileReadingTheNewOne() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        val pending = CompletableDeferred<BigDecimal?>()
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } coAnswers { pending.await() }
        vm.onTokenChange(valToken)
        runCurrent()
        assertEquals("", vm.state.fee)
        assertEquals("", vm.state.feeFiat)
        pending.complete(BigDecimal("0.11"))
        advanceUntilIdle()
        assertEquals("0.11 XOR", vm.state.fee)
    }

    @Test fun aFailedAssetStreamCannotKeepAnOldBalanceReviewable() = runTest {
        val failed = CompletableDeferred<Unit>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns flow {
            emit(assets.value)
            failed.await()
            throw IllegalStateException("balance source unavailable")
        }
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        failed.complete(Unit)
        advanceUntilIdle()
        assertEquals(SendButton.BalanceUnavailable, vm.state.button)
        vm.onConfirmClick()
        advanceUntilIdle()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun checkAgainRestartsBothBalanceStreamsAndPreservesTheReviewDraft() = runTest {
        val failed = CompletableDeferred<Unit>()
        every { interactor.subscribeAssetsNotListedOfCurAccount() } returns flow {
            emit(listOf(TestAssets.pswapAsset(BigDecimal.TEN)))
            failed.await()
            throw IllegalStateException("unlisted assets unavailable")
        }
        val vm = vm(recipient = friend, amount = "1", asset = TestAssets.pswapAsset().token.id)
        advanceUntilIdle()
        vm.amountChanged(BigDecimal("2.25"))
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        failed.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.state.balanceLoadFailed)
        assertFalse(vm.state.reviewEnabled)
        val recovered = MutableStateFlow(listOf(TestAssets.pswapAsset(BigDecimal.TEN)))
        every { interactor.subscribeAssetsNotListedOfCurAccount() } returns recovered
        vm.onRetryBalances()
        advanceUntilIdle()
        assertFalse(vm.state.balanceLoadFailed)
        assertTrue(vm.state.reviewEnabled)
        assertTrue(vm.state.input!!.readOnly)
        assertEquals(BigDecimal("2.25"), vm.state.input!!.amount)
        assertEquals(1, assets.subscriptionCount.value)
        assertEquals(1, recovered.subscriptionCount.value)
        recovered.value = listOf(TestAssets.pswapAsset(BigDecimal.ONE))
        advanceUntilIdle()
        assertFalse(vm.state.reviewEnabled)
        assertTrue(vm.state.input!!.error)
        store.clear()
        runCurrent()
        assertEquals(0, assets.subscriptionCount.value)
        assertEquals(0, recovered.subscriptionCount.value)
    }

    @Test fun repeatedCheckAgainStartsOneCollectorAndOnlyAfterAFailure() = runTest {
        every { interactor.subscribeAssetsActiveOfCurAccount() } throws IllegalStateException("source unavailable")
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertTrue(vm.state.balanceLoadFailed)
        val pending = MutableSharedFlow<List<Asset>>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns pending
        vm.onRetryBalances()
        vm.onRetryBalances()
        runCurrent()
        assertEquals(SendButton.Checking, vm.state.button)
        assertFalse(vm.state.balanceLoadFailed)
        assertEquals(1, pending.subscriptionCount.value)
        pending.emit(assets.value)
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        vm.onRetryBalances()
        advanceUntilIdle()
        verify(exactly = 2) { interactor.subscribeAssetsActiveOfCurAccount() }
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun switchingWalletDuringRetryRejectsBalancesFromTheOldCollector() = runTest {
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns flow { throw IllegalStateException("offline") }
        val vm = vm(recipient = friend, amount = "2")
        advanceUntilIdle()
        val old = MutableSharedFlow<List<Asset>>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns old
        vm.onRetryBalances()
        runCurrent()
        assertEquals(1, old.subscriptionCount.value)
        val fresh = MutableSharedFlow<List<Asset>>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns fresh
        account.value = SoraAccount(savings, "Savings")
        runCurrent()
        assertEquals(0, old.subscriptionCount.value)
        assertEquals(1, fresh.subscriptionCount.value)
        old.emit(assets.value)
        vm.onRetryFee()
        advanceUntilIdle()
        assertNull(vm.state.input)
        assertFalse(vm.state.reviewEnabled)
        fresh.emit(listOf(TestAssets.xorAsset(BigDecimal.ONE)))
        advanceUntilIdle()
        vm.onRetryFee()
        advanceUntilIdle()
        assertEquals(SendButton.NotEnough("XOR"), vm.state.button)
        fresh.emit(assets.value)
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        coVerify { interactor.calcTransactionFee(friend, any(), BigDecimal("2"), savings) }
        coVerify(exactly = 0) { interactor.calcTransactionFee(friend, any(), any(), own) }
    }

    @Test fun aNewWalletCannotReviewWhileItsBalancesAreLoading() = runTest {
        val vm = vm(recipient = friend, amount = "2")
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        val fresh = MutableSharedFlow<List<Asset>>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns fresh
        account.value = SoraAccount(savings, "Savings")
        runCurrent()
        vm.onRetryFee()
        advanceUntilIdle()
        assertNull(vm.state.input)
        assertFalse(vm.state.reviewEnabled)
        assertEquals(SendButton.Checking, vm.state.button)
        assertEquals(0, assets.subscriptionCount.value)
        fresh.emit(listOf(TestAssets.xorAsset(BigDecimal("20"))))
        advanceUntilIdle()
        fresh.emit(assets.value)
        advanceUntilIdle()
        assertFalse(vm.state.reviewEnabled)
        assertEquals(NetworkFeeUnavailable.OTHER, vm.state.feeUnavailable)
        coVerify(exactly = 0) { interactor.calcTransactionFee(friend, any(), any(), savings) }
    }

    @Test fun reviewWaitsForBothBalancesAndRecoversTheExactDraftWithoutResubscribing() = runTest {
        val original = assets.value
        val vm = vm(recipient = friend, asset = valToken, amount = "2.123456789123")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        for (remaining in original) {
            assets.value = listOf(remaining)
            advanceUntilIdle()
            assertFalse(vm.state.balanceLoadFailed)
            assertFalse(vm.state.reviewEnabled)
            assertEquals(SendButton.BalanceUnavailable, vm.state.button)
            assertEquals("", vm.state.fee)
            vm.onConfirmClick()
            advanceUntilIdle()
            coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }

            assets.value = original
            advanceUntilIdle()
            assertTrue(vm.state.reviewEnabled)
            assertTrue(vm.state.input!!.readOnly)
            assertEquals("2.123456789123 VAL", vm.state.amountText)
            assertEquals("0.07 XOR", vm.state.fee)
            assertEquals(1, assets.subscriptionCount.value)
        }
    }

    @Test fun aRestoredConfirmationKeepsItsAmountReadOnlyUntilBack() = runTest {
        val original = assets.value
        val vm = vm(recipient = friend, amount = "1.25")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        assets.value = emptyList()
        advanceUntilIdle()
        assets.value = original
        advanceUntilIdle()
        assertTrue(vm.state.input!!.readOnly)
        assertTrue(vm.state.reviewEnabled)
        assertEquals("1.25 XOR", vm.state.amountText)
        vm.setCurDestination(SendRoutes.start)
        assertFalse(vm.state.input!!.readOnly)
    }

    @Test fun aTokenRefreshThatRejectsTheAmountAlsoDisablesConfirmation() = runTest {
        val vm = vm(recipient = friend, amount = "1.234", asset = valToken)
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        val asset = assets.value.last()
        assets.value = listOf(assets.value.first(), asset.copy(token = asset.token.copy(precision = 2)))
        advanceUntilIdle()
        assertTrue(vm.state.input!!.error)
        assertFalse(vm.state.reviewEnabled)
        assertNull(vm.state.input!!.amount)
    }

    @Test fun aDuplicateConfirmationCannotSubmitANewerDraft() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), false) } throws
            DuplicateWaitingTransactionException("older", 1L)
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), true) } returns
            TransactionOutcome.Confirmed("new", "block")
        vm.onConfirmClick()
        advanceUntilIdle()
        val previousQuestion = checkNotNull(vm.confirmDialogLiveData.value)
        vm.amountChanged(BigDecimal("2"))
        advanceUntilIdle()
        assertTrue(vm.state.reviewEnabled)
        previousQuestion.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), true) }
    }

    @Test fun aDuplicateQuestionExpiresWhenLeavingReviewEvenIfTheDraftIsUnchanged() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), false) } throws
            DuplicateWaitingTransactionException("older", 1L)
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), true) } returns
            TransactionOutcome.Confirmed("new", "block")
        vm.onConfirmClick()
        advanceUntilIdle()
        val previousQuestion = checkNotNull(vm.confirmDialogLiveData.value)
        vm.setCurDestination(SendRoutes.start)
        vm.setCurDestination(SendRoutes.confirm)
        previousQuestion.onConfirm()
        advanceUntilIdle()
        coVerify(exactly = 0) { interactor.observeTransfer(any(), any(), any(), any(), any(), true) }
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun aChangedFeeReturnsToReviewWhileTheReplacementIsLoading() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        val fee = CompletableDeferred<BigDecimal>()
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) } throws
            IllegalStateException("SORA2_TRANSFER_FEE_CHANGED")
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } coAnswers { fee.await() }
        vm.onConfirmClick()
        runCurrent()
        val pending = vm.state
        vm.onConfirmClick()
        fee.complete(BigDecimal("0.02"))
        advanceUntilIdle()
        assertNull(pending.status)
        assertFalse(pending.inProgress)
        assertTrue(pending.feeLoading)
        assertFalse(pending.reviewEnabled)
        assertEquals("", pending.fee)
        assertEquals("0.02 XOR", vm.state.fee)
        assertTrue(vm.state.reviewEnabled)
        coVerify(exactly = 1) { interactor.observeTransfer(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun aLateFeeChangeCannotAuthorizeTheNewWalletOrShowItThePreviousFailure() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        val previous = CompletableDeferred<Unit>()
        coEvery { interactor.observeTransfer(any(), any(), any(), any(), own, false) } coAnswers {
            previous.await()
            error("SORA2_TRANSFER_FEE_CHANGED")
        }
        vm.onConfirmClick()
        runCurrent()
        account.value = SoraAccount(savings, "Savings")
        runCurrent()
        previous.complete(Unit)
        advanceUntilIdle()
        assertEquals(NetworkFeeUnavailable.OTHER, vm.state.feeUnavailable)
        assertNull(vm.state.status)
        assertNull(vm.alertDialogLiveData.value)
        assertFalse(vm.state.reviewEnabled)
        coVerify(exactly = 0) { interactor.calcTransactionFee(friend, any(), any(), savings) }
    }

    @Test fun maxUsesTheEstimatedFeeForTheReminderAndSelectingARecipientRechecksTheExactFee() = runTest {
        val estimate = BigDecimal("0.07")
        val exactFee = BigDecimal("0.02")
        coEvery { interactor.calcTransactionFee(friend, any(), any(), own) } returns exactFee
        coEvery { interactor.isNotEnoughXorLeftAfterTransaction(any(), any()) } answers {
            val fee = firstArg<BigDecimal>()
            val sent = secondArg<BigDecimal?>() ?: BigDecimal.ZERO
            BigDecimal.TEN - sent - fee <= fee
        }
        val vm = vm()
        advanceUntilIdle()
        vm.optionSelected(100)
        advanceUntilIdle()
        val amount = vm.state.input!!.amount!!
        assertTrue(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        assertFalse(vm.state.reviewEnabled)
        coVerify { interactor.isNotEnoughXorLeftAfterTransaction(estimate, amount) }

        vm.actions.onPaste(friend)
        advanceUntilIdle()
        assertFalse(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        assertTrue(vm.state.reviewEnabled)
        coVerify { interactor.isNotEnoughXorLeftAfterTransaction(exactFee, amount) }
    }

    @Test fun reminderTracksTheCurrentTokenAndLiveBalanceAndClearsWithTheAmount() = runTest {
        coEvery { interactor.isNotEnoughXorLeftAfterTransaction(any(), any()) } answers {
            secondArg<BigDecimal?>() != null || assets.value.first().balance.transferable <= BigDecimal("0.14")
        }
        val vm = vm(recipient = friend, amount = "9.90")
        advanceUntilIdle()
        assertTrue(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        vm.onTokenChange(valToken)
        assertFalse(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        advanceUntilIdle()
        coVerify { interactor.isNotEnoughXorLeftAfterTransaction(BigDecimal("0.07"), null) }
        assertFalse(vm.state.shouldTransactionReminderInsufficientWarningBeShown)

        assets.value = listOf(TestAssets.xorAsset(BigDecimal("0.10")), assets.value.last())
        advanceUntilIdle()
        assertTrue(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        vm.amountChanged(BigDecimal.ZERO)
        advanceUntilIdle()
        assertFalse(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
    }

    @Test fun aLateXorReminderCannotReplaceTheCurrentTokensResult() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { interactor.isNotEnoughXorLeftAfterTransaction(any(), BigDecimal.ONE) } coAnswers {
            withContext(NonCancellable) { release.await() }
            true
        }
        val vm = vm(recipient = friend, amount = "1")
        runCurrent()
        coVerify { interactor.isNotEnoughXorLeftAfterTransaction(BigDecimal("0.07"), BigDecimal.ONE) }
        vm.onTokenChange(valToken)
        runCurrent()
        release.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.shouldTransactionReminderInsufficientWarningBeShown)
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun aHundredPercentKeepsTheEstimatedFeeOut() = runTest {
        val vm = vm(); advanceUntilIdle(); vm.optionSelected(100); advanceUntilIdle()
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("9.93")))
        assertEquals(SendButton.EnterRecipient, vm.state.button)
    }

    // ── How much ──────────────────────────────────────────────────────────────────────────────

    @Test fun moreThanThereIsIsSaidBeforeTheFeeIsKnown() = runTest {
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } returns null
        val vm = vm(recipient = friend); advanceUntilIdle()
        vm.amountChanged(BigDecimal("10.5")); advanceUntilIdle()
        assertTrue(vm.state.input!!.error)
        assertEquals(SendButton.NotEnough("XOR"), vm.state.button)
    }
    @Test fun theButtonNamesTheTokenThereIsTooLittleOf() = runTest {
        val vm = vm(recipient = friend, amount = "10.5", asset = valToken); advanceUntilIdle()
        assertEquals(SendButton.NotEnough("VAL"), vm.state.button)
        vm.amountChanged(BigDecimal.ONE); advanceUntilIdle()
        assertEquals(SendButton.Review(true), vm.state.button)
        // Enough VAL, but no XOR for its fee: that is the one named.
        assets.value = listOf(TestAssets.xorAsset(BigDecimal("0.01")), TestAssets.valAsset(BigDecimal.TEN)); advanceUntilIdle()
        assertEquals(SendButton.NotEnough("XOR"), vm.state.button)
        assertEquals("resource-${R.string.error_transaction_fee_title}", vm.state.input!!.errorHint)
    }
    @Test fun theButtonWaitsForTheBalancesAndSaysWhenATokenHasNone() = runTest {
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns kotlinx.coroutines.flow.flow { kotlinx.coroutines.delay(1_000); emit(assets.value) }
        val vm = vm(recipient = friend); runCurrent()
        assertEquals(SendButton.Checking, vm.state.button)
        advanceUntilIdle()
        assertEquals(SendButton.EnterAmount, vm.state.button)
        vm.onTokenChange("missing"); advanceUntilIdle()
        assertEquals(SendButton.BalanceUnavailable, vm.state.button)
    }
    @Test fun assetRefreshCannotRestoreAnEditedOrClearedPaymentAmount() = runTest {
        val original = assets.value
        val vm = vm(recipient = friend, amount = "8")
        advanceUntilIdle()
        for (edit in listOf(BigDecimal("1.25"), BigDecimal.ZERO)) {
            vm.amountChanged(edit)
            advanceUntilIdle()
            assets.value = emptyList()
            advanceUntilIdle()
            assertFalse(vm.state.reviewEnabled)
            assets.value = original
            advanceUntilIdle()
            assertEquals(edit, vm.state.input!!.amount ?: BigDecimal.ZERO)
            assertEquals(edit.signum() > 0, vm.state.reviewEnabled)
        }
    }

    @Test fun staleReviewTapCannotOpenConfirmationWhileTheNewFeeIsPending() = runTest {
        val vm = vm(recipient = friend, amount = "1")
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
        vm.amountChanged(BigDecimal("2"))
        assertFalse(vm.onReviewClick())
        advanceUntilIdle()
        assertTrue(vm.onReviewClick())
    }

    @Test fun theReviewSaysExactlyWhatIsSentAndWhatItCostsAltogether() = runTest {
        val vm = vm(recipient = friend, amount = "1.000000000000000001"); advanceUntilIdle()
        assertEquals("1.000000000000000001 XOR", vm.state.amountText)
        assertEquals("1.070000000000000001 XOR", vm.state.total)
        vm.onTokenChange(valToken); advanceUntilIdle()
        assertEquals("1.000000000000000001 VAL", vm.state.amountText)
        assertNull("the fee is paid in another token", vm.state.total)
    }
    @Test fun aTotalIsNeverShownWithAFeeThatIsNoLongerTheOne() = runTest {
        val vm = vm(recipient = friend, amount = "1"); advanceUntilIdle()
        assertEquals("1.07 XOR", vm.state.total)
        coEvery { interactor.calcTransactionFee(any(), any(), any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        assertNull(vm.state.total)
        assertEquals("2 XOR", vm.state.amountText)
    }

    // ── A scanned or pasted payment request ───────────────────────────────────────────────────

    @Test fun aPaymentRequestSetsTheRecipientTheTokenAndItsAmount() = runTest {
        coEvery { qr.processQrResult("substrate:request") } returns Triple(friend, valToken, "3.5")
        val vm = vm(); advanceUntilIdle()
        assertTrue(vm.beginScan())
        vm.finishScan("substrate:request", false); advanceUntilIdle()
        assertEquals(friend, vm.state.address)
        assertEquals(valToken, vm.state.input!!.token.id)
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("3.5")))
        assertEquals(SendButton.Review(true), vm.state.button)
    }
    @Test fun delayedPaymentRequestCannotReplaceAManuallyChosenRecipientOrAmount() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            Triple(friend, valToken, "3.5")
        }
        val vm = vm(amount = "2")
        advanceUntilIdle()
        vm.finishScan("substrate:request", false)
        runCurrent()
        vm.actions.onClear()
        vm.actions.onPick(savings)
        advanceUntilIdle()
        pending.complete(Unit)
        advanceUntilIdle()

        assertEquals(savings, vm.state.address)
        assertEquals(savings, vm.recipient.value.chosen?.address)
        assertEquals(xor, vm.state.input!!.token.id)
        assertEquals(BigDecimal("2"), vm.state.input!!.amount)
        assertTrue(vm.state.reviewEnabled)
        coVerify(exactly = 0) { interactor.calcTransactionFee(friend, any(), any(), any()) }
    }

    @Test fun paymentRequestCannotReplaceAnAmountEditedWhileTheRecipientIsLoading() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            Triple(friend, xor, "3.5")
        }
        val vm = vm()
        advanceUntilIdle()
        vm.actions.onPaste("substrate:request")
        runCurrent()
        vm.amountChanged(BigDecimal("1.25"))
        pending.complete(Unit)
        advanceUntilIdle()
        assertEquals(friend, vm.state.address)
        assertEquals(BigDecimal("1.25"), vm.state.input!!.amount)
        assertTrue(vm.state.reviewEnabled)
    }

    @Test fun dismissingTheKeyboardDuringALookupCannotOverwriteANewerAmount() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            Triple(friend, xor, "3.5")
        }
        val vm = vm()
        advanceUntilIdle()
        vm.actions.onEdit("substrate:request")
        runCurrent()
        vm.amountChanged(BigDecimal("1.25"))
        vm.actions.onLeave()
        runCurrent()
        pending.complete(Unit)
        advanceUntilIdle()
        assertEquals(friend, vm.state.address)
        assertEquals(BigDecimal("1.25"), vm.state.input!!.amount)
        coVerify(exactly = 1) { qr.processQrResult("substrate:request") }
    }

    @Test fun delayedPaymentRequestCannotChangeTheTokenOfANewerEdit() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            Triple(friend, valToken, "3.5")
        }
        val vm = vm()
        advanceUntilIdle()
        vm.actions.onPaste("substrate:request")
        runCurrent()
        vm.amountChanged(BigDecimal("1.25"))
        pending.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.state.address)
        assertEquals(xor, vm.state.input!!.token.id)
        assertEquals(BigDecimal("1.25"), vm.state.input!!.amount)
        assertFalse(vm.state.reviewEnabled)
    }

    @Test fun failedPaymentRequestCannotPutAnErrorBackOnAClearedField() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            throw QrException.decodeError()
        }
        val vm = vm()
        advanceUntilIdle()
        vm.actions.onPaste("substrate:request")
        runCurrent()
        vm.actions.onClear()
        pending.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.recipient.value.notice)
        assertNull(vm.recipient.value.chosen)
        assertFalse(vm.state.reviewEnabled)
    }

    @Test fun aPaymentRequestReadForThePreviousWalletCannotPopulateTheNewWallet() = runTest {
        val pending = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("substrate:request") } coAnswers {
            pending.await()
            Triple(savings, valToken, "3")
        }
        val vm = vm()
        advanceUntilIdle()
        vm.actions.onPaste("substrate:request")
        runCurrent()
        account.value = SoraAccount(savings, "Savings")
        runCurrent()
        pending.complete(Unit)
        advanceUntilIdle()
        assertEquals("", vm.state.address)
        assertEquals(xor, vm.state.input!!.token.id)
        assertFalse(vm.state.reviewEnabled)
    }

    @Test fun aPaymentRequestWithoutAnAmountKeepsWhatWasEntered() = runTest {
        coEvery { qr.processQrResult("substrate:request") } returns Triple(friend, xor, null)
        val vm = vm(); advanceUntilIdle(); vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        vm.actions.onPaste("substrate:request"); advanceUntilIdle()
        assertEquals(friend, vm.state.address)
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("2")))
    }
    @Test fun aRequestThatCannotBePaidSaysWhyUnderTheField() = runTest {
        val vm = vm(); advanceUntilIdle()
        for ((error, notice) in listOf(
            QrException.sendingToMyselfError() to SendRecipientNotice.OwnAddress,
            QrException.userNotFoundError() to SendRecipientNotice.NotAnAddress,
            QrException.decodeError() to SendRecipientNotice.UnreadableRequest,
        )) {
            coEvery { qr.processQrResult(any()) } throws error
            vm.actions.onPaste("substrate:request"); advanceUntilIdle()
            assertEquals(notice, vm.recipient.value.notice)
            assertEquals("", vm.state.address)
        }
    }
    @Test fun aRefusedCameraKeepsTheFormAndPointsAtPasting() = runTest {
        val vm = vm(); advanceUntilIdle(); vm.amountChanged(BigDecimal("2"))
        vm.finishScan(null, cameraPermissionDenied = true); advanceUntilIdle()
        assertEquals(SendRecipientNotice.CameraUnavailable, vm.recipient.value.notice)
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("2")))
        vm.actions.onPaste(friend)
        assertFalse("somebody is chosen already", vm.beginScan())
    }

    // ── Networks ──────────────────────────────────────────────────────────────────────────────

    @Test fun onlyTheHomesSendHasPillsButEveryFormKnowsTheWalletsNetworks() = runTest {
        others.networks.value = choices(sora2 = "0")
        val fixed = vm(anyNetwork = false); advanceUntilIdle()
        assertNull(fixed.networks.value)
        assertEquals(WalletNetworkId.SORA2, fixed.network.value)
        assertEquals(SendReviewNetwork("SORA2", false), fixed.reviewNetwork.value)
        fixed.actions.onPaste(tairaAddress)
        fixed.actions.onSwitchNetwork(WalletNetworkId.TAIRA, tairaAddress); advanceUntilIdle()
        assertTrue("the caller fixed the network", others.events.isEmpty())
        val home = vm(anyNetwork = true); advanceUntilIdle()
        assertEquals(listOf(WalletNetworkId.SORA2, WalletNetworkId.TAIRA), home.networks.value!!.pills.map { it.id })
    }
    @Test fun aWalletWithOneNetworkHasNoPillsAndNoNetworkRow() = runTest {
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        assertNull(vm.networks.value)
        assertNull(vm.reviewNetwork.value)
    }
    @Test fun theFormStartsOnTheMainNetworkUnlessOnlyAnotherHasXor() = runTest {
        others.networks.value = choices(sora2 = "10")
        assertEquals(WalletNetworkId.SORA2, vm(anyNetwork = true).also { advanceUntilIdle() }.network.value)
        others.networks.value = choices(sora2 = null)
        assertEquals(WalletNetworkId.SORA2, vm(anyNetwork = true).also { advanceUntilIdle() }.network.value)
        others.networks.value = choices(sora2 = "0")
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        assertEquals(WalletNetworkId.TAIRA, vm.network.value)
        assertEquals(WalletNetworkId.TAIRA, vm.networks.value!!.selected)
        assertEquals(listOf("open:taira:null:null"), others.events)
    }
    @Test fun aNetworkThatCannotBeOpenedLeavesTheFormWhereItIs() = runTest {
        others.networks.value = choices(sora2 = "0"); others.opens = false
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
        vm.onNetwork(WalletNetworkId.TAIRA); advanceUntilIdle()
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
    }
    @Test fun aPillSwapsTheFormKeepsTheAmountAndClearsTheRecipientBothWays() = runTest {
        others.networks.value = choices()
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        vm.actions.onPaste(friend); vm.amountChanged(BigDecimal("2.5")); advanceUntilIdle()
        vm.onNetwork(WalletNetworkId.TAIRA); advanceUntilIdle()
        assertEquals(WalletNetworkId.TAIRA, vm.network.value)
        assertEquals(listOf("open:taira:null:2.5"), others.events)
        assertEquals("", vm.state.address)
        others.current.value = others.current.value!!.copy(amount = BigDecimal("7"))
        advanceUntilIdle()
        vm.onNetwork(WalletNetworkId.SORA2); advanceUntilIdle()
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
        assertEquals("close", others.events.last())
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("7")))
        assertEquals("", vm.state.address)
        assertNull("leaving for SORA2 is not the end of Send", vm.navigationPop.value)
    }
    @Test fun switchingBackStartsOnTheTokenTheFormOpenedWith() = runTest {
        others.networks.value = choices()
        val vm = vm(anyNetwork = true); advanceUntilIdle(); vm.onTokenChange(valToken); advanceUntilIdle()
        vm.onNetwork(WalletNetworkId.TAIRA); advanceUntilIdle(); vm.onNetwork(WalletNetworkId.SORA2); advanceUntilIdle()
        assertEquals(xor, vm.state.input!!.token.id)
        assertNull("no amount stays no amount, not a 0", vm.state.input!!.amount)
    }
    @Test fun theOfferedSwitchTakesTheAddressAndTheAmountAlong() = runTest {
        others.networks.value = choices()
        val vm = vm(anyNetwork = true); advanceUntilIdle(); vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        vm.actions.onPaste(tairaAddress); advanceUntilIdle()
        vm.actions.onSwitchNetwork(WalletNetworkId.TAIRA, tairaAddress); advanceUntilIdle()
        assertEquals(listOf("open:taira:$tairaAddress:2"), others.events)
        // And back: SORA2's form reads the text it is handed, a payment request included.
        coEvery { qr.processQrResult("substrate:request") } returns Triple(friend, valToken, "3")
        vm.onNetwork(WalletNetworkId.SORA2, "substrate:request"); advanceUntilIdle()
        assertEquals(friend, vm.state.address)
        assertEquals(valToken, vm.state.input!!.token.id)
    }
    @Test fun noPillIsTakenDuringAReviewOrASend() = runTest {
        others.networks.value = choices()
        val vm = vm(recipient = friend, amount = "1", anyNetwork = true); advanceUntilIdle()
        vm.setCurDestination(SendRoutes.confirm)
        vm.onNetwork(WalletNetworkId.TAIRA); advanceUntilIdle()
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
        vm.setCurDestination(SendRoutes.start)
        vm.onNetwork(WalletNetworkId.TAIRA); advanceUntilIdle()
        val form = others.current.value!!
        for (blocked in listOf(form.copy(busy = true), form.copy(step = OtherNetworkSend.Step.REVIEW), form.copy(step = OtherNetworkSend.Step.RESULT))) {
            others.current.value = blocked; advanceUntilIdle()
            vm.onNetwork(WalletNetworkId.SORA2); advanceUntilIdle()
            assertEquals(WalletNetworkId.TAIRA, vm.network.value)
        }
        assertFalse("close" in others.events)
    }
    @Test fun backAndTheToolbarFollowTheOtherNetworksSend() = runTest {
        others.networks.value = choices(sora2 = "0")
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        fun title() = vm.toolbarState.value!!.basic.title
        assertEquals(R.string.common_send, title())
        val form = others.current.value!!
        others.current.value = form.copy(step = OtherNetworkSend.Step.REVIEW); advanceUntilIdle()
        assertEquals(R.string.confirm_sending, title())
        others.current.value = form.copy(step = OtherNetworkSend.Step.RESULT); advanceUntilIdle()
        assertFalse(vm.toolbarState.value!!.basic.visibility)
        vm.onBackPressed(); vm.onNavIcon()
        assertEquals(listOf("back", "back"), others.events.takeLast(2))
        assertNull(vm.navigationPop.value)
        // Its send is closed (done, or its wallet changed): there is nothing left to show here.
        others.current.value = null; advanceUntilIdle()
        assertNotNull(vm.navigationPop.value)
        val before = others.events.size
        vm.onBackPressed()
        assertEquals("back is the screen's own again", before, others.events.size)
    }
    @Test fun leavingTheScreenLeavesTheOtherNetworksSendToTheHome() = runTest {
        others.networks.value = choices(sora2 = "0")
        vm(anyNetwork = true); advanceUntilIdle(); store.clear()
        assertEquals("leave", others.events.last())
        others.events.clear(); others.networks.value = choices()
        vm(anyNetwork = true); advanceUntilIdle(); store.clear()
        assertTrue("SORA2's form has nothing to leave behind", others.events.isEmpty())
    }
    @Test fun theScannerServesTheFormInFront() = runTest {
        others.networks.value = choices(sora2 = "0")
        val vm = vm(anyNetwork = true); advanceUntilIdle()
        assertTrue(vm.beginScan()); vm.finishScan("scanned", false)
        assertEquals(listOf("begin-scan", "finish-scan:scanned:false"), others.events.takeLast(2))
        assertNull(vm.recipient.value.chosen)
    }
    @Test fun networksThatShowUpLaterBecomePillsWithoutTouchingWhatWasEntered() = runTest {
        val vm = vm(anyNetwork = true); advanceUntilIdle(); vm.actions.onPaste(friend); vm.amountChanged(BigDecimal("2")); advanceUntilIdle()
        others.networks.value = choices(sora2 = "0"); advanceUntilIdle()
        assertEquals(2, vm.networks.value!!.pills.size)
        assertEquals(WalletNetworkId.SORA2, vm.network.value)
        assertEquals(friend, vm.state.address)
        assertEquals(0, vm.state.input!!.amount!!.compareTo(BigDecimal("2")))
    }
}
