package jp.co.soramitsu.sora.assets

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    private val feeFiat = mutableStateOf("")
    private val availableHeight = mutableStateOf(Dp.Unspecified)
    private val narrow = mutableStateOf(false)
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
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (narrow.value) Density(density.density, fontScale = 2f) else density) {
                SoraAppTheme {
                    SendScreen(
                        modifier = (if (narrow.value) Modifier.width(280.dp) else Modifier)
                            .heightIn(max = availableHeight.value),
                        recipient = recipient.value, recipientActions = actions, inputState = amount.value,
                        onAmountChange = { events += "amount:${it.toPlainString()}" }, onSelectToken = { events += "token" }, onFocusChange = {},
                        button = button.value, onReviewClick = { events += "review" }, feeAmount = fee.value, feeFiat = feeFiat.value,
                        networks = networks.value, onNetwork = { events += "network:${it.wireId}" }, enabled = enabled.value,
                        onMaxClick = { events += "max" },
                    )
                }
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
    @Test fun recentRecipientsExpandAndTypingImmediatelyShowsAllMatches() {
        val rows = recipient.value.rows + SendRecipientItem("third")
        compose.runOnIdle { recipient.value = SendRecipientState(rows = rows) }
        tag("SendRecipientRow2").assertDoesNotExist()
        compose.onNodeWithText(text(R.string.show_more)).performClick()
        tag("SendRecipientRow2").performClick()
        assertEquals(listOf("pick:third"), seen())
        compose.runOnIdle { recipient.value = SendRecipientState(text = "t", rows = rows) }
        compose.onNodeWithText(text(R.string.show_more)).assertDoesNotExist()
        tag("SendRecipientRow2").assertExists()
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
    @Test fun largeTextKeepsPasteAndScanBelowTheEditorWhenSpaceRunsOut() {
        compose.runOnIdle { narrow.value = true }
        val input = tag("SendRecipientInput").assertWidthIsAtLeast(180.dp)
        for (name in listOf("SendPaste", "SendScan")) {
            val button = tag(name).assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            assertTrue(input.getUnclippedBoundsInRoot().bottom <= button.getUnclippedBoundsInRoot().top)
        }
        tag("SendScan").performClick()
        input.performClick().performTextInput("cn")
        input.assertIsFocused()
        tag("SendFieldClear").assertIsDisplayed()
        assertTrue("scan" in seen() && "edit:cn" in seen())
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
    @Test fun theRecipientCanBeInspectedWithoutCopyingOrChangingTheDraft() {
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA)) }
        val chosen = tag("AccountWithIcon")
        chosen.assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(addressA).assertIsDisplayed()
        compose.onNodeWithText(shortAddress(addressA)).assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        assertTrue(seen().isEmpty())
        tag("SendRecipientCopy").assertHeightIsAtLeast(48.dp).performClick()
        chosen.performClick()
        tag("SendRecipientCopy").assertDoesNotExist()
        compose.onNodeWithText(shortAddress(addressA)).assertIsDisplayed()
        chosen.performTouchInput { longClick(centerLeft) }
        assertEquals(listOf("copy:$addressA", "copy:$addressA"), seen())
    }

    @Test fun anExpandedRecipientNeverExposesTheLastWalletAfterAChange() {
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA)) }
        tag("AccountWithIcon").performClick()
        tag("SendRecipientCopy").assertIsDisplayed()
        compose.runOnIdle { recipient.value = SendRecipientState(chosen = SendRecipientItem(addressB)) }
        tag("SendRecipientCopy").assertDoesNotExist()
        compose.onNodeWithText(addressA).assertDoesNotExist()
        tag("AccountWithIcon").performClick()
        tag("SendRecipientCopy").performClick()
        tag("SendRecipientClear").performClick()
        assertEquals(listOf("copy:$addressB", "clear"), seen())
    }

    @Test fun indistinguishableRecentAbbreviationsRevealBothAddressesEvenBeforeShowMore() {
        val other = addressA.replaceRange(10, 14, "bbbb")
        assertEquals(shortAddress(addressA), shortAddress(other))
        compose.runOnIdle {
            recipient.value = SendRecipientState(rows = recipient.value.rows + SendRecipientItem(other, "Savings"))
        }
        compose.onNodeWithText(addressA).assertIsDisplayed()
        compose.onNodeWithText(shortAddress(addressA)).assertDoesNotExist()
        compose.onNodeWithText(shortAddress(addressB)).assertExists()
        compose.onNodeWithText(text(R.string.show_more)).performScrollTo().performClick()
        compose.onNodeWithText(other).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf("pick:$other"), seen())
    }

    @Test fun expandedNameAndFullAddressWrapOnANarrowScreenAtDoubleTextSize() {
        val name = "Emergency savings"
        compose.runOnIdle {
            narrow.value = true
            amount.value = amount.value.copy(amount = BigDecimal("2"))
            recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA, name))
        }
        tag("AccountWithIcon").performClick()
        for (value in listOf(name, addressA)) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(value, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse(layout.hasVisualOverflow)
            assertEquals(value.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        }
        tag("SendRecipientCopy").performScrollTo().performClick()
        assertEquals(listOf("copy:$addressA"), seen())
    }

    @Test fun theAlternateNetworkOfferIsDisabledWithTheRestOfTheForm() {
        compose.runOnIdle {
            networks.value = pills()
            enabled.value = false
            recipient.value = SendRecipientState(text = "test-address", notice =
                SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, "test-address"))
        }
        tag("SendSwitchNetwork").assertIsNotEnabled().performClick()
        assertTrue(seen().isEmpty())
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
    @Test fun maxIsOfferedOnlyWhenTheTransferFeeIsKnownAndTheFormIsEditable() {
        tag("TransactionMax").assertDoesNotExist()
        compose.runOnIdle { fee.value = "0.007 XOR" }
        tag("TransactionMax").performScrollTo().performClick()
        assertEquals(listOf("max"), seen())
        compose.runOnIdle { enabled.value = false }
        tag("TransactionMax").assertDoesNotExist()
    }

    @Test fun theFeeLineIsThereOnceTheFeeIsKnown() {
        compose.onNodeWithText(text(R.string.network_fee), substring = true).assertDoesNotExist()
        compose.runOnIdle { fee.value = "0.007 XOR" }
        compose.onNodeWithText("0.007 XOR").assertExists()
    }
    private fun readyWithFee() = compose.runOnIdle {
        narrow.value = true
        availableHeight.value = 560.dp
        networks.value = pills()
        recipient.value = SendRecipientState(chosen = SendRecipientItem(addressA, "Savings"))
        amount.value = amount.value.copy(amount = BigDecimal("2"))
        fee.value = "0.0007 XOR"
        feeFiat.value = "<$0.01"
        button.value = SendButton.Review(true)
    }

    @Test fun aScrollableDraftKeepsOneExactFeeAndItsExplanationAboveReview() {
        readyWithFee()
        val price = compose.onNodeWithText("<$0.01")
        val initial = price.assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(initial.bottom <= tag("ReviewButton").getUnclippedBoundsInRoot().top)
        val token = compose.onNodeWithText("0.0007 XOR", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val fiat = compose.onNodeWithText("<$0.01", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Short fee and price fit on one line", token.bottom > fiat.top && fiat.bottom > token.top)
        tag("AccountWithIcon").performClick()
        compose.onNodeWithText(addressA).assertIsDisplayed()
        tag("TransactionMax").performScrollTo()
        assertEquals(initial, price.assertIsDisplayed().getUnclippedBoundsInRoot())

        val exact = "0.000700000000000001 XOR"
        compose.runOnIdle { fee.value = exact }
        compose.onNodeWithText("0.0007 XOR").assertDoesNotExist()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(exact, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        compose.onNodeWithText(exact).assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText(text(R.string.polkaswap_network_fee_info)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_ok)).performClick()
        tag("ReviewButton").assertIsDisplayed().performClick()
        assertEquals(listOf("review"), seen())
    }

    @Test fun aKeyboardSizedViewportLeavesRoomForTheAmountAndScrollsTheFee() {
        readyWithFee()
        compose.runOnIdle { availableHeight.value = 240.dp }
        compose.onNode(hasSetTextAction()).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0.0007 XOR").performScrollTo().assertIsDisplayed()
        tag("ReviewButton").assertIsDisplayed()
        compose.runOnIdle { availableHeight.value = 560.dp }
        tag("AccountWithIcon").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0.0007 XOR").assertIsDisplayed()
        compose.runOnIdle { fee.value = "" }
        compose.onNodeWithText("0.0007 XOR").assertDoesNotExist()
        compose.onNodeWithText("<$0.01").assertDoesNotExist()
    }

    @Test fun theAmountIsForwardedExactly() {
        compose.onAllNodes(hasSetTextAction())[1].performTextReplacement("0.00000001")
        compose.waitUntil(5_000) { events.any { it == "amount:0.00000001" } }
    }
}
