@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.assets

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.*
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.util.PACKAGE_ID
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import jp.co.soramitsu.feature_assets_impl.presentation.screens.send.*
import jp.co.soramitsu.feature_assets_impl.presentation.states.SendState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Real send/review graph with inert transfer actions; no key, signer or network operation. */
@RunWith(AndroidJUnit4::class)
class TransferDestinationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val address = "public-recipient-fixture"
    private val state = MutableStateFlow(SendState(address, reviewEnabled = true, loaded = true, feeBalanceKnown = true, amountText = "1.25 XOR", total = "1.257 XOR",
        input = AssetAmountInputState(Token("xor", "XOR", "SORA", 18, true, null, 1.0, 0.0, "$"),
            "100 XOR", BigDecimal("1.25"), "$1.25", true), fee = "0.007 XOR", feeFiat = "$0.007", feeLoading = false))
    private val readOnly = mutableStateOf(false)
    private val recipient = MutableStateFlow(SendRecipientState(chosen = SendRecipientItem(address, null, ColorDrawable(Color.BLUE))))
    private val network = MutableStateFlow(WalletNetworkId.SORA2)
    private val networks = MutableStateFlow<SendNetworks?>(null)
    private val reviewNetwork = MutableStateFlow<SendReviewNetwork?>(null)
    private val actions = mockk<SendRecipientActions>(relaxed = true)
    private val vm = mockk<TransferAmountViewModel>(relaxed = true) {
        every { sendState } returns state
        every { onReviewClick() } returns true
        every { recipient } returns this@TransferDestinationFlowTest.recipient
        every { network } returns this@TransferDestinationFlowTest.network
        every { networks } returns this@TransferDestinationFlowTest.networks
        every { reviewNetwork } returns this@TransferDestinationFlowTest.reviewNetwork
        every { recipientActions } returns actions
    }
    /** Another network's page, as the wallet home lends it. */
    private val others = object : OtherNetworkSends {
        override val networks = flowOf(emptyList<WalletNetworkChoice>())
        override val current = flowOf<OtherNetworkSend?>(null)
        override fun choices() = emptyList<WalletNetworkChoice>()
        override fun open(network: WalletNetworkId, recipient: String?, amount: BigDecimal?) = false
        override fun back() = Unit
        override fun close() = Unit
        override fun leave() = Unit
        override fun beginScan() = false
        override fun finishScan(value: String?, cameraPermissionDenied: Boolean) = Unit
        @Composable override fun Page(scrollState: ScrollState, networks: SendNetworks?, onNetwork: (WalletNetworkId) -> Unit,
            onSwitchNetwork: (WalletNetworkId, String) -> Unit, onScan: () -> Unit) {
            androidx.compose.material.Text("other network, ${networks?.selected?.wireId}", androidx.compose.ui.Modifier.clickable { onNetwork(WalletNetworkId.SORA2) })
        }
    }
    private lateinit var nav: NavHostController
    @Before fun setup() { WalletRecoveryCapabilityGate.enterNormal() }
    @After fun cleanup() { WalletRecoveryCapabilityGate.enterNormal() }
    private fun show(route: String = SendRoutes.start) {
        val fragment = TransferAmountFragment()
        TransferAmountFragment::class.java.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }.set(fragment, lazyOf(vm))
        fragment.otherNetworks = others
        compose.setContent { SoraAppTheme { CompositionLocalProvider(LocalSelectedAccountReadOnly provides readOnly.value) {
            nav = rememberNavController(); val scroll = rememberScrollState()
            NavHost(nav, startDestination = route) { with(fragment) { content(scroll, nav) } }
        } } }
    }
    /** The review's button says what it sends. */
    private fun confirm() = compose.onNodeWithText(compose.activity.getString(R.string.send_amount, "1.25 XOR"))
    private fun reviewedRecipient() = compose.onNodeWithContentDescription(address)
    private fun button(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
    @Test fun reviewShowsConfirmationWithoutSubmitting() {
        show(); button(R.string.review).performClick()
        compose.runOnIdle { assertEquals(SendRoutes.confirm, nav.currentDestination?.route)
            verify(exactly = 1) { vm.onReviewClick() }; verify(exactly = 0) { vm.onConfirmClick() } }
    }
    @Test fun confirmInvokesOnlyExplicitSubmissionHandler() {
        show(SendRoutes.confirm); confirm().performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onConfirmClick() }; verify(exactly = 0) { vm.onReviewClick() } }
    }
    @Test fun sora2ConfirmShowsProcessingThenOffersTheCompletedReceiptActions() {
        val processing = SendStatusModel(
            amount = "1.25 XOR", symbol = "XOR", tokenId = "xor", tokenIcon = null,
            recipient = address, recipientShort = address, step = SendStatusStep.PROCESSING,
            startedAtMillis = 1_000L,
        )
        every { vm.onConfirmClick() } answers {
            state.value = state.value.copy(status = processing)
        }
        fun status(id: String) = compose.onNodeWithTag("$PACKAGE_ID:id/send.status.$id", useUnmergedTree = true)

        show()
        button(R.string.review).performClick()
        confirm().performClick()
        confirm().assertDoesNotExist()
        status("word").assertTextEquals(compose.activity.getString(R.string.send_status_sending))
        status("close").assertDoesNotExist()
        status("done").assertDoesNotExist()
        status("details").assertDoesNotExist()

        compose.runOnIdle {
            state.value = state.value.copy(status = processing.copy(step = SendStatusStep.SUCCEEDED, succeededAtMillis = 2_000L))
        }
        status("word").assertTextEquals(compose.activity.getString(R.string.common_sent))
        status("details").performClick()
        status("done").performClick()
        compose.runOnIdle {
            verify(exactly = 1) { vm.onConfirmClick() }
            verify(exactly = 1) { vm.openSendStatusDetails() }
            verify(exactly = 1) { vm.closeSendStatus() }
        }
    }
    @Test fun amountEntryPreservesExactDecimal() {
        show(); compose.onNode(hasSetTextAction()).performTextReplacement("0.00000001")
        compose.runOnIdle { verify(exactly = 1) { vm.amountChanged(match { it.compareTo(BigDecimal("0.00000001")) == 0 }) } }
    }
    @Test fun takingTheRecipientBackAsksTheViewModelAndLeavesNoPage() {
        show(); compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_remove)).performClick()
        compose.runOnIdle { verify(exactly = 1) { actions.onClear() }; verify(exactly = 0) { vm.onBackPressed() }
            assertEquals(SendRoutes.start, nav.currentDestination?.route) }
    }
    @Test fun recipientLongPressCopiesOnlyTheAddress() {
        show(); compose.onNodeWithTag("$PACKAGE_ID:id/AccountWithIcon", useUnmergedTree = true).performTouchInput { longClick(centerLeft) }
        compose.runOnIdle { verify(exactly = 1) { actions.onCopy(address) }; verify(exactly = 0) { vm.onBackPressed() } }
    }
    @Test fun confirmationAddressTapCopiesWithoutChangingRecipient() {
        show(SendRoutes.confirm); reviewedRecipient().performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.copyAddress() }; verify(exactly = 0) { vm.onBackPressed(); actions.onClear() } }
    }
    @Test fun withNobodyChosenTheButtonAsksForThemAndOpensNoReview() {
        recipient.value = SendRecipientState(); state.value = state.value.copy(address = "", reviewEnabled = false)
        show(); button(R.string.select_recipient).performClick()
        compose.runOnIdle { assertEquals(SendRoutes.start, nav.currentDestination?.route); verify(exactly = 0) { vm.onReviewClick() } }
    }
    @Test fun aPillShowsTheOtherNetworksPageInThisFormsPlace() {
        networks.value = SendNetworks(listOf(SendNetworkPill(WalletNetworkId.SORA2, "SORA2", false), SendNetworkPill(WalletNetworkId.TAIRA, "Taira", true)), WalletNetworkId.SORA2)
        show(); compose.onNodeWithText("Taira").performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onNetwork(WalletNetworkId.TAIRA, null) } }
        compose.runOnIdle { network.value = WalletNetworkId.TAIRA; networks.value = networks.value!!.copy(selected = WalletNetworkId.TAIRA) }
        button(R.string.review).assertDoesNotExist()
        compose.onNodeWithText("other network, taira").performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onNetwork(WalletNetworkId.SORA2, null) } }
    }
    @Test fun unavailableReviewCannotAdvance() {
        state.value = state.value.copy(reviewEnabled = false); show(); button(R.string.review).assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(SendRoutes.start, nav.currentDestination?.route); verify(exactly = 0) { vm.onReviewClick() } }
    }
    @Test fun readOnlyAccountTransitionDisablesReview() {
        show(); compose.runOnIdle { readOnly.value = true }; button(R.string.review).assertIsNotEnabled()
    }
    @Test fun readOnlyAccountTransitionDisablesConfirmation() {
        show(SendRoutes.confirm); compose.runOnIdle { readOnly.value = true }; confirm().assertIsNotEnabled()
    }
    @Test fun liveBalanceGapsReplaceConfirmationUntilTheMissingRowsReturn() {
        val ready = state.value
        show(SendRoutes.confirm)
        for (missing in listOf(ready.copy(input = null, amountText = ""), ready.copy(feeBalanceKnown = false))) {
            compose.runOnIdle { state.value = missing.copy(fee = "", feeFiat = "", total = null, reviewEnabled = false) }
            button(R.string.balance_unavailable).assertIsDisplayed()
            button(R.string.wallet_check_again).assertDoesNotExist()
            button(R.string.common_back).assertIsEnabled()
            confirm().assertDoesNotExist()
            compose.runOnIdle { state.value = ready }
            button(R.string.balance_unavailable).assertDoesNotExist()
            confirm().assertIsEnabled()
        }
        compose.runOnIdle { verify(exactly = 0) { vm.onConfirmClick() } }
    }
    @Test fun staleReadyConfirmationRespondsToBalanceChange() {
        show(SendRoutes.confirm); compose.runOnIdle { state.value = state.value.copy(reviewEnabled = false) }
        confirm().assertIsNotEnabled()
    }
    @Test fun liveRecipientChangeUpdatesConfirmation() {
        show(SendRoutes.confirm); compose.runOnIdle { state.value = state.value.copy(address = "replacement-recipient") }
        reviewedRecipient().assertDoesNotExist(); compose.onNodeWithContentDescription("replacement-recipient").assertExists()
    }
    @Test fun lockedBalanceExplanationUsesCurrentState() {
        show(); compose.runOnIdle { state.value = state.value.copy(lockedNote = "9 XOR is locked by staking") }
        compose.onNodeWithText("9 XOR is locked by staking").assertExists()
    }
    @Test fun confirmationShowsExactNetworkFee() {
        show(SendRoutes.confirm); compose.onNodeWithText("0.007 XOR").assertExists(); compose.onNodeWithText("$0.007").assertExists()
    }
    @Test fun confirmationShowsTheTotalAndTheNetworkWhereThereIsMoreThanOne() {
        show(SendRoutes.confirm); compose.onNodeWithText("1.257 XOR").assertExists()
        compose.onNodeWithText("SORA2").assertDoesNotExist()
        compose.runOnIdle { reviewNetwork.value = SendReviewNetwork("SORA2", false); state.value = state.value.copy(total = null) }
        compose.onNodeWithText("SORA2").assertExists(); compose.onNodeWithText("1.257 XOR").assertDoesNotExist()
    }
    @Test fun confirmationNamesOneOfThePhonesWallets() {
        show(SendRoutes.confirm); compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(address, "Savings")) }
        compose.onNodeWithText("Savings").assertExists()
    }
}
