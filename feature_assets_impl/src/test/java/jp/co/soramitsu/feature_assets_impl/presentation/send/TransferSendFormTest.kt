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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
    private val book = object : SendRecipientBook {
        override suspend fun suggestions(network: WalletNetworkId, walletId: String, sentTo: List<String>) =
            listOf(SendRecipientRow(savings, "Savings"), SendRecipientRow(friend), SendRecipientRow(walletId, "Me"))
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
