package jp.co.soramitsu.sora.assets

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.util.PACKAGE_ID
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** The Send form as it is tapped and typed into, the same on every network. Nothing is sent. */
@RunWith(AndroidJUnit4::class)
class SendFormInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val events = mutableListOf<String>()
    private val addressA = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm"
    private val addressB = "cnTQ1kbv7PBNNQrEb1tZpmK7hZnwvhmLVfshNbRf2YkbbTZqK"
    private val recipient = mutableStateOf(SendRecipientState(rows = listOf(SendRecipientItem(addressA, "Savings"), SendRecipientItem(addressB))))
    private val amount = mutableStateOf(AssetAmountInputState(Token(AssetHolder.XOR_ASSET_ID, "SORA", "XOR", 18, true, null, 1.0, 0.0, "$"),
        "12 XOR", null, "", true))
    private val button = mutableStateOf<SendButton>(SendButton.EnterRecipient)
    private val networks = mutableStateOf<SendNetworks?>(null)
    private val enabled = mutableStateOf(true)
    private val fee = mutableStateOf("")
    private val actions = object : SendRecipientActions {
        override fun onEdit(text: String) { events += "edit:$text" }
        override fun onPaste(text: String) { events += "paste:$text" }
        override fun onScan() { events += "scan" }
        override fun onLeave() { events += "leave" }
        override fun onPick(address: String) { events += "pick:$address" }
        override fun onClear() { events += "clear" }
        override fun onCopy(address: String) { events += "copy:$address" }
        override fun onSwitchNetwork(network: WalletNetworkId, text: String) { events += "switch:${network.wireId}:$text" }
    }
    private fun tag(name: String) = compose.onNodeWithTag("$PACKAGE_ID:id/$name", useUnmergedTree = true)
    private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)
    private fun seen(): List<String> { var seen = emptyList<String>(); compose.runOnIdle { seen = events.toList() }; return seen }

    @Before fun show() {
        WalletRecoveryCapabilityGate.enterNormal()
        compose.setContent {
            SoraAppTheme {
                SendScreen(
                    recipient = recipient.value, recipientActions = actions, inputState = amount.value,
                    onAmountChange = { events += "amount:${it.toPlainString()}" }, onSelectToken = { events += "token" }, onFocusChange = {},
                    button = button.value, onReviewClick = { events += "review" }, feeAmount = fee.value, feeFiat = "",
                    networks = networks.value, onNetwork = { events += "network:${it.wireId}" }, enabled = enabled.value,
                )
            }
        }
    }
    @After fun cleanup() { WalletRecoveryCapabilityGate.enterNormal() }

    @Test fun theRowsUnderTheFieldPassTheExactAddressThatWasTapped() {
        compose.onNodeWithText("Savings").assertIsDisplayed()
        tag("SendRecipientRow1").performClick()
        assertEquals(listOf("pick:$addressB"), seen())
        tag("SendRecipientRow2").assertDoesNotExist()
    }
    @Test fun typingIsForwardedAsItIsWithoutLineEnds() {
        tag("SendRecipientInput").performTextReplacement("Ali\nce")
        assertTrue("edit:Alice" in seen())
    }
    @Test fun pasteForwardsTheClipboardAndNothingWhenItIsEmpty() {
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        compose.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("address", addressA)) }
        tag("SendPaste").performClick()
        assertEquals(listOf("paste:$addressA"), seen())
        compose.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("address", " ")) }
        tag("SendPaste").performClick()
        assertEquals(1, seen().size)
    }
    @Test fun scanAndClearStandWhereTheyAreNeeded() {
        tag("SendScan").performClick()
        compose.runOnIdle { recipient.value = SendRecipientState(text = "cn") }
        tag("SendPaste").assertDoesNotExist()
        tag("SendFieldClear").performClick()
        assertEquals(listOf("scan", "clear"), seen())
    }
    @Test fun aPastedOrScannedTextIsWhatTheFieldShows() {
        compose.runOnIdle { recipient.value = SendRecipientState(text = "not an address", notice = SendRecipientNotice.NotAnAddress) }
        compose.onNodeWithText("not an address").assertExists()
        compose.onNodeWithText(text(R.string.send_address_invalid)).assertIsDisplayed()
        compose.runOnIdle { recipient.value = SendRecipientState() }
        compose.onNodeWithText("not an address").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.send_address_invalid)).assertDoesNotExist()
    }
    @Test fun theOwnAddressARequestAndTheCameraAreExplainedUnderTheField() {
        for ((notice, words) in listOf(
            SendRecipientNotice.OwnAddress to R.string.invoice_scan_error_match,
            SendRecipientNotice.UnreadableRequest to R.string.invoice_scan_error_no_info,
            SendRecipientNotice.CameraUnavailable to R.string.wallet_scan_unavailable,
        )) {
            compose.runOnIdle { recipient.value = SendRecipientState(text = addressA, notice = notice) }
            compose.onNodeWithText(text(words)).assertIsDisplayed()
        }
    }
    @Test fun theOtherNetworksAddressOffersTheSwitchOnlyWhereTheFormCanSwitch() {
        compose.runOnIdle { recipient.value = SendRecipientState(text = "test-address", notice = SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, "test-address")) }
        compose.onNodeWithText(text(R.string.send_other_network, "Taira")).assertIsDisplayed()
        tag("SendSwitchNetwork").assertDoesNotExist()
        compose.runOnIdle { networks.value = pills() }
        compose.onNodeWithText(text(R.string.portfolio_send_on, "Taira")).performClick()
        assertEquals(listOf("switch:taira:test-address"), seen())
    }
    @Test fun aChosenRecipientIsItsNameAndBothEndsOfItsAddressAndCanBeTakenBack() {
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA, "Savings")) }
        compose.onNodeWithText("Savings").assertIsDisplayed()
        compose.onNodeWithText(shortAddress(addressA)).assertIsDisplayed()
        compose.onNodeWithContentDescription(addressA).assertExists()
        tag("SendRecipientInput").assertDoesNotExist()
        tag("SendRecipientClear").performClick()
        assertTrue("clear" in seen())
    }
    @Test fun holdingTheRecipientCopiesTheWholeAddressAndATapDoesNothing() {
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA)) }
        tag("AccountWithIcon").performTouchInput { click(centerLeft) }
        tag("AccountWithIcon").performTouchInput { longClick(centerLeft) }
        assertEquals(listOf("copy:$addressA"), seen().filter { it != "leave" })
    }
    @Test fun choosingSomeoneMovesOnToTheAmountUnlessThereAlreadyIsOne() {
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA)); button.value = SendButton.EnterAmount }
        compose.onNode(hasSetTextAction()).assertIsFocused()
    }
    @Test fun anAmountThatIsThereKeepsTheKeyboardAway() {
        compose.runOnIdle {
            amount.value = amount.value.copy(amount = BigDecimal("2"))
            recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA))
        }
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
    }
    @Test fun leavingTheFieldIsSaidOnce() {
        tag("SendRecipientInput").performClick()
        tag("SendRecipientInput").performImeAction()
        assertEquals(listOf("leave"), seen())
    }
    @Test fun theButtonPutsTheCursorWhereSomethingIsMissing() {
        tag("ReviewButton").assertIsEnabled().performClick()
        tag("SendRecipientInput").assertIsFocused()
        compose.runOnIdle { button.value = SendButton.EnterAmount }
        tag("ReviewButton").assertIsEnabled().performClick()
        compose.onAllNodes(hasSetTextAction())[1].assertIsFocused()
        assertFalse("review" in seen())
    }
    @Test fun theButtonSaysWhatItMeansAndOpensTheReviewOnlyWhenItMay() {
        for ((shown, words) in listOf(
            SendButton.Checking to text(R.string.send_checking),
            SendButton.NotEnough("VAL") to text(R.string.send_not_enough, "VAL"),
            SendButton.BalanceUnavailable to text(R.string.balance_unavailable),
            SendButton.FeeUnavailable to text(R.string.network_fee_unavailable_short),
            SendButton.Review(false) to text(R.string.review),
        )) {
            compose.runOnIdle { button.value = shown }
            compose.onNodeWithText(words).assertExists()
            tag("ReviewButton").assertIsNotEnabled().performClick()
        }
        assertTrue(seen().isEmpty())
        tag("SendChecking").assertDoesNotExist()
        compose.runOnIdle { button.value = SendButton.Review(true) }
        tag("ReviewButton").assertIsEnabled().performClick()
        assertEquals(listOf("review"), seen())
        compose.runOnIdle { button.value = SendButton.Checking }
        tag("SendChecking").assertExists()
    }
    private fun pills() = SendNetworks(listOf(SendNetworkPill(WalletNetworkId.SORA2, "SORA2", false), SendNetworkPill(WalletNetworkId.TAIRA, "Taira", true)), WalletNetworkId.SORA2)
    @Test fun thePillsChooseTheNetworkAndTheTestnetSaysSo() {
        tag("SendNetworksora2").assertDoesNotExist()
        compose.runOnIdle { networks.value = pills() }
        compose.onNodeWithText(text(R.string.network_tag_testnet)).assertIsDisplayed()
        tag("SendNetworksora2").assertIsSelected()
        tag("SendNetworktaira").assertIsNotSelected().performClick()
        assertEquals(listOf("network:taira"), seen())
    }
    @Test fun aLockedFormTakesNothing() {
        compose.runOnIdle { networks.value = pills(); enabled.value = false; button.value = SendButton.Checking; amount.value = amount.value.copy(enabled = false) }
        tag("SendNetworktaira").assertIsNotEnabled()
        tag("SendRecipientRow0").performClick(); tag("SendPaste").performClick(); tag("SendScan").performClick()
        tag("SendRecipientInput").assertIsNotEnabled()
        assertTrue(seen().isEmpty())
    }
    @Test fun theFeeLineIsThereOnceTheFeeIsKnown() {
        compose.onNodeWithText(text(R.string.network_fee), substring = true).assertDoesNotExist()
        compose.runOnIdle { fee.value = "0.007 XOR" }
        compose.onNodeWithText("0.007 XOR").assertExists()
    }
    @Test fun theAmountIsForwardedExactly() {
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("0.00000001")
        compose.waitUntil(5_000) { events.any { it == "amount:0.00000001" } }
    }
}
