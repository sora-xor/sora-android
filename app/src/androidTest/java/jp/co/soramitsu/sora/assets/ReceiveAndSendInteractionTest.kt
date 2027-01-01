@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.assets

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.WalletRecoveryCapabilityGate
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.util.QrCodeGenerator
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.*
import jp.co.soramitsu.common_wallet.presentation.compose.receive.*
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendConfirmScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendReviewNetwork
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusModel
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusStep
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.math.BigDecimal

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalFoundationApi::class)
class ReceiveAndSendInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val events = mutableListOf<String>()
    private val readOnly = mutableStateOf(false)
    private val address = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm"
    private val qr = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    private val avatar by lazy { BitmapDrawable(compose.activity.resources, qr) }
    private fun amount() = AssetAmountInputState(Token("xor", "SORA", "XOR", 18, true, null, 1.0, 0.0, "$"),
        "12 XOR", BigDecimal("1.234567890123456789"), "$1.23", true)
    private fun receive() = ReceiveTokenByQrScreenState(ScreenStatus.READY_TO_RENDER, qr, "Receiving wallet", avatar, address)
    private fun request() = RequestTokenScreenState(ScreenStatus.READY_TO_RENDER, "Receiving wallet", avatar, address, amount())
    private fun confirm() = RequestTokenConfirmScreenState(ScreenStatus.READY_TO_RENDER, qr, "Receiving wallet", avatar, address, amount().copy(readOnly = true))
    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
    private fun show(content: @Composable () -> Unit) = compose.setContent {
        SoraAppTheme { CompositionLocalProvider(LocalSelectedAccountReadOnly provides readOnly.value) { content() } }
    }
    private fun showReceive(state: State<ReceiveTokenByQrScreenState>) = show {
        ReceiveTokenByQrScreen(rememberScrollState(), state.value, { events += "copy"; true }, { events += "share" }, { events += "scan" }, { events += "retry" })
    }
    private fun showRequest(state: State<RequestTokenScreenState>) = show {
        RequestTokenScreen(0, rememberPagerState { 2 }, rememberScrollState(), state.value,
            { events += "copy"; true }, { events += "amount:$it" }, { events += "token" }, { events += "create" }, { events += "retry" })
    }
    private fun showConfirm(state: State<RequestTokenConfirmScreenState>) = show {
        RequestTokenConfirmScreen(rememberScrollState(), state.value, { events += "copy"; true }, { events += "share" }, { events += "retry" })
    }
    private fun showSend(enabled: State<Boolean> = mutableStateOf(true), busy: State<Boolean> = mutableStateOf(false)) = show {
        SendConfirmScreen(
            address = address, icon = avatar, onAddressClick = { events += "copy" }, inputState = review.value,
            amount = "1.234567890123456789 XOR", onConfirmClick = { events += "confirm" }, inProgress = busy.value,
            feeAmount = "0.007 XOR", feeFiat = "$0.01", total = total.value, reviewEnabled = enabled.value,
            name = name.value, network = network.value,
        )
    }
    private val review by lazy { mutableStateOf(amount().copy(readOnly = true)) }
    private val total = mutableStateOf<String?>("1.241567890123456789 XOR")
    private val name = mutableStateOf<String?>(null)
    private val network = mutableStateOf<SendReviewNetwork?>(null)
    /** The address stands in groups of four; it is spoken and copied whole. */
    private fun recipient() = compose.onNodeWithContentDescription(address)
    private fun confirmButton() = compose.onNodeWithText(compose.activity.getString(R.string.send_amount, "1.234567890123456789 XOR"))
    @Before fun setup() { WalletRecoveryCapabilityGate.enterNormal() }
    @After fun cleanup() { WalletRecoveryCapabilityGate.enterNormal(); qr.recycle() }

    private fun scanButton() = compose.onNodeWithContentDescription(compose.activity.getString(R.string.commom_scan_qr))

    @Test fun receiveEncoderRoundTripsPaymentWalletAndCapacityFixtures() {
        val generator = QrCodeGenerator(android.graphics.Color.BLACK)
        val key = address.toAccountId().toHexString(true)
        val wallet = "substrate:$address:$key:Savings:${AssetHolder.XOR_ASSET_ID}"
        for (payload in listOf(
            address, wallet, wallet.replace("Savings", "Wallet 13"), wallet.replace("Savings", "🪙"),
            "$wallet:12.5", "$wallet:0.000000000000000001",
            // UTF-8 byte mode at the M boundary, past M and at maximum L capacity.
            "a".repeat(2330), "a".repeat(2331), "a".repeat(2952),
        )) {
            val bitmap = generator.generateQrBitmap(payload)
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
                val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true))
                assertTrue("The complete QR must round-trip", decoded.text == payload)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test fun receiveActionsStayPutAcrossLoadingQrFailureCopyAndRetry() {
        val state = mutableStateOf(receive().copy(screenStatus = ScreenStatus.LOADING, untransformedQrBitmap = null))
        showReceive(state)
        val share = node(R.string.common_share)
        val scan = scanButton()
        val shareBounds = share.assertIsDisplayed().assertIsNotEnabled().getUnclippedBoundsInRoot()
        val scanBounds = scan.assertIsDisplayed().assertIsEnabled().getUnclippedBoundsInRoot()
        fun assertActionsStable() {
            assertEquals(shareBounds, share.assertIsDisplayed().getUnclippedBoundsInRoot())
            assertEquals(scanBounds, scan.assertIsDisplayed().getUnclippedBoundsInRoot())
        }
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(screenStatus = ScreenStatus.ERROR) }
        share.assertIsNotEnabled()
        node(R.string.receive_copy_address).performScrollTo().performClick()
        node(R.string.receive_address_copied).assertIsDisplayed()
        assertActionsStable()
        node(R.string.common_try_again).performScrollTo().performClick()
        compose.runOnIdle { state.value = receive() }
        assertActionsStable()
        share.assertIsEnabled().performClick()
        scan.performClick()
        compose.runOnIdle { assertEquals(listOf("copy", "retry", "share", "scan"), events) }
    }

    @Test fun rejectedCopyNeverShowsSuccessOrKeepsAnEarlierCheck() {
        var permit = false
        show {
            ReceiveTokenByQrScreen(
                rememberScrollState(), receive(), { shown -> assertEquals(address, shown); permit }, {}, {}, {},
            )
        }
        node(R.string.receive_copy_address).performScrollTo().performClick()
        node(R.string.receive_address_copied).assertDoesNotExist()
        compose.runOnIdle { permit = true }
        node(R.string.receive_copy_address).performClick()
        node(R.string.receive_address_copied).assertIsDisplayed()
        compose.runOnIdle { permit = false }
        node(R.string.receive_address_copied).performClick()
        node(R.string.receive_address_copied).assertDoesNotExist()
        node(R.string.receive_copy_address).assertIsDisplayed()
    }

    @Test fun copiedFeedbackResetsOnAddressChangeAndAfterTimeout() {
        val state = mutableStateOf(receive())
        showReceive(state)
        node(R.string.receive_copy_address).performScrollTo().performClick()
        node(R.string.receive_address_copied).assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(untransformedUserAddress = "second-address") }
        node(R.string.receive_address_copied).assertDoesNotExist()
        compose.onNodeWithText("second-address").performScrollTo().performClick()
        node(R.string.receive_address_copied).assertIsDisplayed()
        compose.mainClock.advanceTimeBy(2_100)
        node(R.string.receive_address_copied).assertDoesNotExist()
        node(R.string.receive_copy_address).assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("copy", "copy"), events) }
    }

    @Test fun compactReceiveShowsBalancedCompleteAddressesAboveTheActionsAtLargeText() {
        val state = mutableStateOf(receive())
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(320.dp).height(520.dp)) {
                    ReceiveTokenByQrScreen(rememberScrollState(), state.value, { events += "copy"; true }, {}, {}, {})
                }
            }
        }
        val share = node(R.string.common_share).assertIsDisplayed().getUnclippedBoundsInRoot()
        for (value in listOf(address, address.repeat(2))) {
            compose.runOnIdle { state.value = state.value.copy(untransformedUserAddress = value) }
            val text = compose.onNodeWithText(value, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse(layout.hasVisualOverflow)
            assertEquals(value.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            assertTrue("No orphan tail", value.length - layout.getLineStart(layout.lineCount - 1) >= 10)
            val label = compose.onNodeWithText(compose.activity.getString(R.string.receive_copy_address), useUnmergedTree = true)
            label.performScrollTo().assertIsDisplayed()
            assertTrue(text.getUnclippedBoundsInRoot().bottom <= share.top)
            assertTrue(label.getUnclippedBoundsInRoot().bottom <= share.top)
            node(R.string.receive_copy_address).performClick()
        }
        compose.runOnIdle { assertEquals(listOf("copy", "copy"), events) }
    }

    @Test fun receiveShowsTheExactAccountAndRoutesCopyShareAndScanner() {
        showReceive(mutableStateOf(receive()))
        compose.onNodeWithText("Receiving wallet").performScrollTo().performClick()
        compose.onNodeWithText(address).assertExists()
        node(R.string.common_share).assertIsDisplayed().performClick()
        scanButton().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("copy", "share", "scan"), events) }
    }
    @Test fun receiveDoesNotRepeatTheAddressAsTheWalletName() {
        showReceive(mutableStateOf(receive().copy(untransformedUserName = address)))
        compose.onAllNodesWithText(address, useUnmergedTree = true).assertCountEquals(1)
        node(R.string.account_address).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("copy"), events) }
    }
    @Test fun receiveLoadingHidesOldIdentityAndDisablesSharing() {
        val state = mutableStateOf(receive()); showReceive(state)
        compose.runOnIdle { state.value = state.value.copy(screenStatus = ScreenStatus.LOADING) }
        compose.onNodeWithText(address).assertDoesNotExist()
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
        scanButton().assertIsDisplayed().assertIsEnabled()
    }
    @Test fun receiveErrorCanRetryWithoutSharingStaleQr() {
        showReceive(mutableStateOf(receive().copy(screenStatus = ScreenStatus.ERROR)))
        compose.onAllNodesWithText(compose.activity.getString(R.string.common_try_again))[0].performClick()
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { assertEquals(listOf("retry"), events) }
    }
    @Test fun receiveCannotShareWithoutAnActualQrBitmap() {
        showReceive(mutableStateOf(receive().copy(untransformedQrBitmap = null)))
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun receiveCannotShareAnEmptyAddress() {
        showReceive(mutableStateOf(receive().copy(untransformedUserAddress = " ")))
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun changedRecipientReplacesOldNameAndAddress() {
        val state = mutableStateOf(receive()); showReceive(state)
        compose.runOnIdle { state.value = state.value.copy(untransformedUserName = "Another wallet", untransformedUserAddress = "another-address") }
        compose.onNodeWithText(address).assertDoesNotExist()
        compose.onNodeWithText("Receiving wallet").assertDoesNotExist()
        compose.onNodeWithText("another-address").performScrollTo().assertIsDisplayed()
    }
    @Test fun requestWithNoTokenOffersSelectionBeforeFocusingAnAmount() {
        showRequest(mutableStateOf(request().copy(assetAmountInputState = null)))
        node(R.string.choose_token).performClick()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.runOnIdle { assertEquals(listOf("token"), events) }
    }
    @Test fun requestActionStaysVisibleAsTheFormScrollsAboveTheKeyboard() {
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(320.dp).height(260.dp)) {
                    RequestTokenScreen(
                        0, rememberPagerState { 2 }, rememberScrollState(), request(),
                        { events += "copy"; true }, {}, {}, { events += "create" }, {},
                    )
                }
            }
        }
        val create = node(R.string.common_create_qr_request)
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("XOR", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.asset_balance_value, "12 XOR")).assertDoesNotExist()
        val position = create.assertIsDisplayed().getUnclippedBoundsInRoot()
        compose.onNodeWithText(address).performScrollTo().performClick()
        assertEquals(position, create.assertIsDisplayed().getUnclippedBoundsInRoot())
        create.performClick()
        compose.runOnIdle { assertEquals(listOf("copy", "create"), events) }
    }
    @Test fun requestForwardsExactDecimalAndTokenSelectionBeforeCreation() {
        showRequest(mutableStateOf(request()))
        compose.onNode(hasSetTextAction()).performTextReplacement("2.000000000000000001")
        compose.onNodeWithText("XOR", useUnmergedTree = true).performClick()
        node(R.string.common_create_qr_request).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(events.contains("amount:2.000000000000000001")); assertTrue(events.contains("token")); assertEquals("create", events.last()) }
    }
    @Test fun incompatibleRequestPrecisionExplainsWhyCreationIsDisabled() {
        val hint = compose.activity.getString(R.string.hashi_bridge_error_decimals, 2)
        val invalid = amount().copy(
            token = amount().token.copy(precision = 2), amount = BigDecimal("1.23456789"), amountFiat = "",
            error = true, errorHint = hint,
        )
        val state = mutableStateOf(request().copy(assetAmountInputState = invalid))
        showRequest(state)
        compose.onNodeWithText(hint).performScrollTo().assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        field.assertTextContains("1.23456789")
        field.performTextReplacement("1.2345678")
        compose.runOnIdle { assertTrue(events.contains("amount:1.2345678")) }
        node(R.string.common_create_qr_request).assertIsNotEnabled()
        compose.runOnIdle { state.value = request() }
        node(R.string.common_create_qr_request).assertIsEnabled()
        compose.onNodeWithText(hint).assertDoesNotExist()
    }

    @Test fun requestReadinessDisablesCreateAndOffersRetryOnError() {
        val state = mutableStateOf(request()); showRequest(state)
        compose.runOnIdle { state.value = state.value.copy(screenStatus = ScreenStatus.ERROR) }
        node(R.string.common_create_qr_request).assertIsDisplayed().assertIsNotEnabled()
        node(R.string.common_try_again).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("retry"), events) }
    }
    @Test fun requestWithoutAnAccountCannotCreateQr() {
        showRequest(mutableStateOf(request().copy(untransformedUserAddress = null, untransformedAvatarDrawable = null)))
        node(R.string.common_create_qr_request).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun requestCannotCreateForAnEmptyAddress() {
        showRequest(mutableStateOf(request().copy(untransformedUserAddress = " ")))
        node(R.string.common_create_qr_request).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun requestConfirmationShowsExactAmountAndRequiresExplicitShare() {
        showConfirm(mutableStateOf(confirm()))
        compose.onNodeWithText("1.234567890123456789").assertExists()
        compose.onNodeWithText(address).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("copy"), events) }
        node(R.string.common_share).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("copy", "share"), events) }
    }
    @Test fun longRequestAmountAndTickerRemainLegibleOnANarrowPhone() {
        val exact = "1.234567890123456789"
        val token = amount().token.copy(symbol = "XSTUSD")
        val state = confirm().copy(assetAmountInputState = amount().copy(token = token, readOnly = true))
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(280.dp)) {
                    RequestTokenConfirmScreen(rememberScrollState(), state, { false }, { events += "share" }, {})
                }
            }
        }
        val figure = compose.onNodeWithText(exact).assertIsDisplayed()
        val ticker = compose.onNodeWithText(token.symbol).assertIsDisplayed()
        assertTrue(figure.getUnclippedBoundsInRoot().bottom <= ticker.getUnclippedBoundsInRoot().top)
        val layouts = mutableListOf<TextLayoutResult>()
        figure.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse(layout.hasVisualOverflow)
        assertTrue(layout.lineCount <= 2)
        assertEquals(exact.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        node(R.string.common_share).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("share"), events) }
    }
    @Test fun requestConfirmationCannotShareMissingQr() {
        showConfirm(mutableStateOf(confirm().copy(untransformedQrBitmap = null)))
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun requestConfirmationCannotShareAnEmptyAddress() {
        showConfirm(mutableStateOf(confirm().copy(untransformedUserAddress = "")))
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
    }
    @Test fun requestConfirmationLoadingAndErrorKeepShareUnavailable() {
        val state = mutableStateOf(confirm().copy(screenStatus = ScreenStatus.LOADING)); showConfirm(state)
        node(R.string.common_share).assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(screenStatus = ScreenStatus.ERROR) }
        node(R.string.common_share).assertIsNotEnabled()
        compose.onAllNodesWithText(compose.activity.getString(R.string.common_try_again))[0].performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("retry"), events) }
    }
    @Test fun receiveRequestTabsRouteOnlyTheVisibleAction() {
        show {
            QrCodeMainScreen(rememberScrollState(), receive(), request(), { events += "receive-copy"; true }, { events += "scan" }, { events += "receive-share" }, {},
                { events += "request-copy"; true }, {}, {}, { events += "create" }, {})
        }
        node(R.string.common_share).assertIsDisplayed().performClick()
        node(R.string.common_request).performClick()
        node(R.string.common_create_qr_request).assertIsDisplayed().performClick()
        node(R.string.common_receive).performClick()
        scanButton().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("receive-share", "create", "scan"), events) }
    }
    @Test fun sendConfirmationShowsRecipientAmountFeeAndTotalBeforeSubmit() {
        showSend()
        recipient().performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1.234567890123456789 XOR").assertExists()
        compose.onNodeWithText("$1.23").assertExists()
        compose.onNodeWithText("0.007 XOR").assertExists()
        compose.onNodeWithText("$0.01").assertExists()
        compose.onNodeWithText("1.241567890123456789 XOR").assertExists()
        compose.runOnIdle { assertTrue(events.isEmpty()) }
        confirmButton().performClick()
        compose.runOnIdle { assertEquals(listOf("confirm"), events) }
    }
    @Test fun longReviewAndButtonAmountsStayWholeOnNarrowPhonesWithLargeText() {
        val exact = "12345.678901234567890123 XOR"
        val fee = "0.000000000123456789 XOR"
        val due = "12345.678901234691346912 XOR"
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(320.dp)) {
                    SendConfirmScreen(
                        address = address, icon = avatar, onAddressClick = {}, inputState = review.value,
                        amount = exact, onConfirmClick = {}, inProgress = false, feeAmount = fee,
                        feeFiat = "", total = due, reviewEnabled = true,
                    )
                }
            }
        }
        for (text in listOf(exact, compose.activity.getString(R.string.send_amount, exact), fee, due)) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertFalse(layout.hasVisualOverflow)
            assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            for (line in 0 until layout.lineCount) assertFalse(layout.isLineEllipsized(line))
        }
        for ((id, value) in listOf(R.string.network_fee to fee, R.string.send_total to due)) {
            compose.onNodeWithText(value).performScrollTo()
            val label = compose.onNodeWithText(compose.activity.getString(id), useUnmergedTree = true)
            val figure = compose.onNodeWithText(value, useUnmergedTree = true)
            assertTrue(label.getUnclippedBoundsInRoot().bottom <= figure.getUnclippedBoundsInRoot().top)
            figure.assertWidthIsAtLeast(190.dp)
        }
        compose.onNodeWithText(fee).performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
        node(R.string.polkaswap_network_fee_info).assertIsDisplayed()
        node(R.string.common_ok).performClick()
    }

    @Test fun shortReceiptShowsTheWarningFirstAndKeepsEveryDigitAndBothActions() {
        val exact = "12345.678901234567890123 XOR"
        val uncertain = compose.activity.getString(R.string.wallet_submission_uncertain)
        val model = SendStatusModel(
            amount = exact, symbol = "XOR", tokenId = "xor", tokenIcon = null,
            recipient = address, recipientShort = "cnVko…Re8qm", step = SendStatusStep.UNKNOWN,
            message = uncertain, startedAtMillis = 0,
        )
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.width(320.dp).height(560.dp)) {
                    SendStatusScreen(model, { events += "done" }, { events += "details" }, { events += "close" })
                }
            }
        }
        node(R.string.wallet_transaction_status_unknown).assertIsDisplayed()
        val warning = compose.onNodeWithText(uncertain).assertIsDisplayed()
        val figure = compose.onNodeWithText(exact)
        assertTrue(warning.getUnclippedBoundsInRoot().bottom <= figure.getUnclippedBoundsInRoot().top)
        val layouts = mutableListOf<TextLayoutResult>()
        figure.performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse(layout.hasVisualOverflow)
        assertEquals(exact.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        node(R.string.send_status_details).assertIsDisplayed().performClick()
        node(R.string.common_done).assertDoesNotExist()
        node(R.string.common_close).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("details", "done"), events) }
    }

    @Test fun sendConfirmationWithoutOneTotalShowsNone() {
        showSend(); compose.runOnIdle { total.value = null }
        node(R.string.send_total).assertDoesNotExist()
    }
    @Test fun sendConfirmationNamesTheNetworkOnlyWhenThereIsMoreThanOneAndTheTestnetAsThat() {
        showSend()
        node(R.string.portfolio_network).assertDoesNotExist()
        compose.runOnIdle { network.value = SendReviewNetwork("SORA2", testnet = false) }
        compose.onNodeWithText("SORA2").assertExists()
        compose.runOnIdle { network.value = SendReviewNetwork("Taira", testnet = true) }
        compose.onNodeWithText("Taira · ${compose.activity.getString(R.string.network_tag_testnet)}").assertExists()
    }
    @Test fun sendConfirmationNamesOneOfThePhonesOwnWallets() {
        showSend()
        compose.onNodeWithText("Savings").assertDoesNotExist()
        compose.runOnIdle { name.value = "Savings" }
        compose.onNodeWithText("Savings").assertExists()
    }
    @Test fun sendConfirmationSaysWhyTheAmountNoLongerFits() {
        val enabled = mutableStateOf(true); showSend(enabled)
        compose.runOnIdle { review.value = review.value.copy(error = true, errorHint = "Not enough funds"); enabled.value = false }
        compose.onNodeWithText("Not enough funds").performScrollTo().assertIsDisplayed()
        confirmButton().assertIsNotEnabled()
    }
    @Test fun sendConfirmationReactsToRevokedReviewReadiness() {
        val enabled = mutableStateOf(true); showSend(enabled)
        compose.runOnIdle { enabled.value = false }
        confirmButton().assertIsNotEnabled()
    }
    @Test fun sendConfirmationHasNoButtonWhileItsTransferIsSent() {
        val busy = mutableStateOf(false); showSend(busy = busy)
        compose.runOnIdle { busy.value = true }
        confirmButton().assertDoesNotExist()
    }
    @Test fun sendConfirmationCannotSignAfterSwitchingToReadOnly() {
        showSend(); compose.runOnIdle { readOnly.value = true }
        confirmButton().assertIsNotEnabled()
    }
    @Test fun sendConfirmationCannotSignDuringRecoveryMode() {
        showSend(); compose.runOnIdle { WalletRecoveryCapabilityGate.enterBlocked(); WalletRecoveryCapabilityGate.enterLegacyReadOnly() }
        confirmButton().assertIsNotEnabled()
    }
    @Test fun sendConfirmationRecipientIsCopiedByATap() {
        name.value = address
        showSend()
        node(R.string.common_recipient).assertExists()
        compose.onNodeWithText(address, useUnmergedTree = true).assertDoesNotExist()
        recipient().performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("copy"), events) }
    }
}
