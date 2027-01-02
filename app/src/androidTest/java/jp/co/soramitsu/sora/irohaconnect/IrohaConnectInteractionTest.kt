package jp.co.soramitsu.sora.irohaconnect

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.irohaconnect.*
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IrohaConnectInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val actions = mutableListOf<String>()
    private fun review() = IrohaConnectPairingReview("Test app", "https://example.test", "Taira Testnet", "taira",
        IrohaConnectPermissions(listOf("sign_raw", "sign_transaction"), emptyList(), listOf("test.scope")), "abcd1234ef567890", Long.MAX_VALUE)
    private fun signing(readable: String? = "Approve this exact message", kind: IrohaConnectSigningKind = IrohaConnectSigningKind.RAW) =
        IrohaConnectSigningReview("request-1", kind, "test.scope", 26, "deadbeef", Long.MAX_VALUE, readable)
    private fun state(phase: IrohaConnectUiPhase) = IrohaConnectUiState(phase, "Main wallet", "canonical-address", "Taira Testnet", appName = "Test app")
    private fun show(current: androidx.compose.runtime.State<IrohaConnectUiState>) = compose.setContent { SoraAppTheme {
        IrohaConnectScreen(current.value, { actions += "pair" }, { actions += "decline" }, { actions += "sign" }, { actions += "reject" }, { actions += "close" })
    } }
    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
    /** "Connect" and "Sign" count only once the request has been in front for a moment. */
    private fun approve(tag: String) {
        compose.waitUntil(60_000) {
            // The moment passes on the clock of the test.
            compose.mainClock.advanceTimeBy(1_100)
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    @Test fun pairingExplainsAccountAndScopeBeforeExplicitApproval() {
        show(mutableStateOf(state(IrohaConnectUiPhase.PAIRING).copy(pairing = review())))
        for (text in listOf("https://example.test", "Taira Testnet", "Main wallet\ncanonical-address", "test.scope")) compose.onNodeWithText(text).assertExists()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        approve("approve_pairing")
        node(R.string.wallet_connect_action_decline).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("pair", "decline"), actions) }
    }
    @Test fun sessionFingerprintIsOptionalAndCanBeHiddenAgain() {
        show(mutableStateOf(state(IrohaConnectUiPhase.PAIRING).copy(pairing = review())))
        compose.onNodeWithText("abcd 1234 ef56 7890").assertDoesNotExist()
        node(R.string.wallet_connect_session_details).performScrollTo().performClick()
        compose.onNodeWithText("abcd 1234 ef56 7890").assertExists()
        node(R.string.wallet_connect_hide_session).performScrollTo().performClick()
        compose.onNodeWithText("abcd 1234 ef56 7890").assertDoesNotExist()
    }
    @Test fun missingWebsiteIsExplicitAndAbsentScopeIsNotInvented() {
        show(mutableStateOf(state(IrohaConnectUiPhase.PAIRING).copy(pairing = review().copy(appUrl = null, permissions = null))))
        node(R.string.wallet_connect_missing_website).assertExists()
        node(R.string.wallet_connect_scopes).assertDoesNotExist()
        node(R.string.wallet_connect_view_address).assertExists()
    }
    @Test fun readableSigningShowsExactMessageAndRequiresExplicitAction() {
        show(mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(signing = signing())))
        compose.onNodeWithText("Approve this exact message").assertExists()
        compose.onNodeWithText("test.scope").assertExists()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        approve("approve_signing")
        compose.onNodeWithTag("reject_signing").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("sign", "reject"), actions) }
    }
    @Test fun readablePurchaseCanBeApprovedOnlyFromItsReview() {
        val message = "Market test-market\nTransfer to vault 7 XOR\nMaximum fees 0.025 XOR"
        show(mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(
            signing = signing(message, IrohaConnectSigningKind.TRANSACTION).copy(domainTag = null),
        )))
        node(R.string.wallet_connect_trade_title).assertExists()
        compose.onNodeWithText(message).assertExists()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        approve("approve_signing")
        compose.runOnIdle { assertEquals(listOf("sign"), actions) }
    }
    @Test fun bridgeTransferShowsWhatIsSentAndSaysWhenItIsAboveTheFirstLimit() {
        val recipient = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed"
        val transfer = IrohaConnectBridgeTransfer("12.375", "KUSD", "TON Testnet", recipient, "0.25", 3, false, Long.MAX_VALUE, 7)
        val request = signing(null, IrohaConnectSigningKind.TRANSACTION).copy(domainTag = null, bridgeTransfer = transfer)
        val current = mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(signing = request))
        show(current)
        node(R.string.wallet_connect_bridge_title).assertExists()
        for (text in listOf("12.375 KUSD", "TON Testnet", recipient, "0.25 XOR")) compose.onNodeWithText(text).assertExists()
        for (label in listOf(R.string.portfolio_amount, R.string.wallet_connect_bridge_destination, R.string.wallet_connect_bridge_recipient,
            R.string.wallet_connect_bridge_fee)) node(label).assertExists()
        node(R.string.wallet_connect_bridge_limit).assertDoesNotExist()
        node(R.string.wallet_connect_unsupported_transaction).assertDoesNotExist()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        approve("approve_signing")
        compose.onNodeWithTag("reject_signing").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(listOf("sign", "reject"), actions)
            current.value = current.value.copy(signing = request.copy(bridgeTransfer = transfer.copy(amount = "1000.5", isAboveFirstLimit = true)))
        }
        compose.onNodeWithText(compose.activity.getString(R.string.wallet_connect_bridge_limit_value, "KUSD")).assertExists()
        // The same request stays enabled when its text changes.
        compose.onNodeWithTag("approve_signing").performScrollTo().assertIsEnabled()
    }
    @Test fun connectAndSignCountOnlyOnceTheRequestHasBeenInFrontForAMoment() {
        compose.waitUntil(60_000) { compose.activity.hasWindowFocus() }
        compose.mainClock.autoAdvance = false
        val current = mutableStateOf(state(IrohaConnectUiPhase.PAIRING).copy(pairing = review()))
        show(current)
        fun checkWait(tag: String) {
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithTag(tag).assertIsNotEnabled().performClick()
            assertTrue(actions.isEmpty())
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag(tag).assertIsEnabled()
        }
        checkWait("approve_pairing")
        current.value = state(IrohaConnectUiPhase.SIGNING).copy(signing = signing())
        checkWait("approve_signing")
        // The next request starts its own time.
        current.value = current.value.copy(signing = signing().copy(requestToken = "request-2"))
        checkWait("approve_signing")
        // Declining never waits.
        current.value = current.value.copy(signing = signing().copy(requestToken = "request-3"))
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("approve_signing").assertIsNotEnabled()
        compose.onNodeWithTag("reject_signing").assertIsEnabled()
    }
    @Test fun aSecondLinkIsMentionedBelowTheRequestAndChangesNothingElse() {
        val current = mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(signing = signing()))
        show(current)
        fun bounds() = listOf("approve_signing", "reject_signing").map { compose.onNodeWithTag(it).getUnclippedBoundsInRoot() }
        val before = bounds()
        val notice = compose.activity.getString(R.string.wallet_connect_busy)
        compose.onNodeWithTag("connect_notice").assertDoesNotExist()
        compose.runOnIdle { current.value = current.value.copy(notice = notice) }
        compose.waitForIdle()
        assertEquals(before, bounds())
        compose.onNodeWithText("Approve this exact message").assertExists()
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        approve("approve_signing")
        compose.runOnIdle { assertEquals(listOf("sign"), actions) }
    }
    @Test fun pairingNamesBridgeTransfersOnlyWhereTheNetworkHasTheBridge() {
        val request = review().copy(permissions = IrohaConnectPermissions(listOf("sign_transaction"), emptyList(), null))
        val current = mutableStateOf(state(IrohaConnectUiPhase.PAIRING).copy(pairing = request))
        show(current)
        val orders = compose.activity.getString(R.string.wallet_connect_view_address) + "\n" +
            compose.activity.getString(R.string.wallet_connect_request_transactions)
        compose.onNodeWithText(orders).assertExists()
        compose.runOnIdle { current.value = current.value.copy(pairing = request.copy(hasBridge = true)) }
        compose.onNodeWithText(orders + "\n" + compose.activity.getString(R.string.wallet_connect_request_bridge)).assertExists()
    }
    @Test fun opaqueTransactionHasNoSigningActionButCanBeRejected() {
        show(mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(signing = signing(null, IrohaConnectSigningKind.TRANSACTION))))
        node(R.string.wallet_connect_unsupported_transaction).assertExists()
        compose.onNodeWithTag("approve_signing").assertDoesNotExist()
        compose.onNodeWithTag("reject_signing").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("reject"), actions) }
    }
    @Test fun opaqueMessageHasNoSigningActionAndTechnicalDetailsResetForANewRequest() {
        val current = mutableStateOf(state(IrohaConnectUiPhase.SIGNING).copy(signing = signing(null)))
        show(current)
        node(R.string.wallet_connect_unsupported_message).assertExists()
        compose.onNodeWithTag("approve_signing").assertDoesNotExist()
        node(R.string.wallet_connect_technical).performScrollTo().performClick()
        compose.onNodeWithText("deadbeef").assertExists()
        node(R.string.wallet_connect_hide_technical).performScrollTo().performClick()
        compose.onNodeWithText("deadbeef").assertDoesNotExist()
        node(R.string.wallet_connect_technical).performScrollTo().performClick()
        compose.runOnIdle { current.value = current.value.copy(signing = signing(null).copy(requestToken = "request-2")) }
        compose.onNodeWithText("deadbeef").assertDoesNotExist()
    }
    @Test fun terminalStatesShowTheirReasonAndOnlyOfferDone() {
        val current = mutableStateOf(state(IrohaConnectUiPhase.ERROR).copy(error = "The wallet changed"))
        show(current)
        compose.onNodeWithText("The wallet changed").assertExists()
        node(R.string.wallet_connect_stopped).assertExists()
        compose.onNodeWithTag("terminal_action").performClick()
        compose.runOnIdle { current.value = state(IrohaConnectUiPhase.CLOSED).copy(message = "Application finished") }
        compose.onNodeWithText("Application finished").assertExists()
        node(R.string.wallet_connect_closed).assertExists()
        compose.onNodeWithTag("terminal_action").performClick()
        compose.runOnIdle { assertEquals(listOf("close", "close"), actions) }
    }
    @Test fun connectionAndAuthorizationStatesNeverOfferAutomaticSigning() {
        val current = mutableStateOf(state(IrohaConnectUiPhase.LOADING))
        show(current)
        for (phase in listOf(IrohaConnectUiPhase.LOADING, IrohaConnectUiPhase.CONNECTING, IrohaConnectUiPhase.WAITING_FOR_APP, IrohaConnectUiPhase.AUTHORIZING, IrohaConnectUiPhase.CONNECTED)) {
            compose.runOnIdle { current.value = state(phase) }
            compose.onNodeWithTag("approve_pairing").assertDoesNotExist()
            compose.onNodeWithTag("approve_signing").assertDoesNotExist()
            compose.onNodeWithTag("close_session").performScrollTo().performClick()
        }
        compose.runOnIdle { assertEquals(List(5) { "close" }, actions) }
    }
}
