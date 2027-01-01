@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.portfolio

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.graphics.HardwareRendererCompat
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.common.presentation.compose.components.PercentContainer
import jp.co.soramitsu.common.presentation.compose.components.Toolbar
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.compose.components.transactionCanvas
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.util.PACKAGE_ID
import jp.co.soramitsu.common.util.QrCodeDecoder
import jp.co.soramitsu.common.util.QrCodeGenerator
import jp.co.soramitsu.common_wallet.presentation.compose.receive.ReceiveTokenByQrScreenState
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.SelectSearchAssetState
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.SelectSearchTokenViewModel
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.TransactionTokenPicker
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.emptySearchTokenFilter
import jp.co.soramitsu.feature_assets_impl.domain.QrCodeInteractorImpl
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.QrCodeMainScreen
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.RequestTokenConfirmScreen
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.RequestTokenConfirmScreenState
import jp.co.soramitsu.feature_assets_impl.presentation.components.compose.receiverequest.RequestTokenScreenState
import jp.co.soramitsu.feature_wallet_impl.data.nexus.*
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.*
import jp.co.soramitsu.sora.testutil.NativeDisplayCapture
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith

/**
 * Screenshots of the Send and Receive flows, run on request only (`-e sendCapture true`): each step in the frame
 * SoraBaseFragment draws, with made-up addresses. Sizes, text scale and language are the device's.
 */
@RunWith(AndroidJUnit4::class)
class SendFlowCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val savings = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm"
    private val friend = "cnTQ1kbv7PBNNQrEb1tZpmK7hZnwvhmLVfshNbRf2YkbbTZqK"
    private val taira = "testuﾛ1PﾖCｺk9iﾕｷ2AﾇｻﾀﾂBvﾉﾅKRｴjｷﾆWﾂiｻｾnﾈkLFｺpzﾗYQ5R19"
    private val tairaFriend = "testuﾛ1NhｶﾅPeerVWﾂiｻｾnﾈkLFｺpzﾗYQ5R19CｺBvﾉﾅKRｴjｷﾆWﾂi"
    private val arguments get() = InstrumentationRegistry.getArguments()
    private val directory by lazy {
        File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "send-capture").apply { mkdirs() }
    }
    private val networks = SendNetworks(listOf(SendNetworkPill(WalletNetworkId.SORA2, "SORA2", false),
        SendNetworkPill(WalletNetworkId.TAIRA, "Taira", true)), WalletNetworkId.SORA2)

    private var restoreDrawing = false
    @Before fun onlyOnRequest() {
        Assume.assumeTrue(arguments.getString("sendCapture") == "true")
        // ATD may disable rendering between activities. Enable it before composing the QR.
        restoreDrawing = !HardwareRendererCompat.isDrawingEnabled()
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(true) }
    }
    @After fun restoreRenderer() {
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(false) }
    }

    private fun avatar(seed: Int): Drawable = android.graphics.drawable.GradientDrawable().apply {
        shape = android.graphics.drawable.GradientDrawable.OVAL
        setColor(listOf(0xffc21c26.toInt(), 0xff8a8f98.toInt(), 0xff4a4e57.toInt())[seed % 3]); setSize(120, 120)
    }
    private fun item(address: String, name: String? = null, seed: Int = 0) = SendRecipientItem(address, name, avatar(seed))
    private val rows get() = listOf(item(savings, compose.activity.getString(R.string.portfolio_to).let { "Savings" }, 0), item(friend, null, 1),
        item("cnWzoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe9ab", null, 2))
    private val none = object : SendRecipientActions {
        override fun onEdit(text: String) = Unit
        override fun onPaste(text: String) = Unit
        override fun onScan() = Unit
        override fun onLeave() = Unit
        override fun onPick(address: String) = Unit
        override fun onClear() = Unit
        override fun onCopy(address: String) = Unit
        override fun onSwitchNetwork(network: WalletNetworkId, text: String) = Unit
    }

    @Composable private fun Page(toolbar: SoramitsuToolbarState, content: @Composable (ScrollState) -> Unit) {
        val scroll = rememberScrollState()
        Box(Modifier.fillMaxSize()) {
            Scaffold(backgroundColor = MaterialTheme.transactionCanvas, topBar = {
                Toolbar(toolbarState = toolbar, scrollState = scroll, backgroundColor = Color.Transparent, tintColor = MaterialTheme.customColors.fgPrimary, onNavClick = {}, onSearch = {})
            }) { padding -> Box(Modifier.padding(padding)) { content(scroll) } }
        }
    }
    private fun shoot(name: String, before: () -> Unit = {}, content: @Composable () -> Unit) {
        // As MainActivity: the keyboard takes its room from the page.
        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        compose.setContent { SoraAppTheme { content() } }
        compose.waitForIdle()
        before()
        Thread.sleep(2_000)
        // Compose draws what the keyboard changed only when it is asked to settle again.
        compose.waitForIdle()
        Thread.sleep(500)
        val bitmap = NativeDisplayCapture.capture()
        try { File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
    }
    private fun input(amount: String?, error: Int? = null) = AssetAmountInputState(
        Token(AssetHolder.XOR_ASSET_ID, "SORA", "XOR", 18, false, DEFAULT_ICON_URI, 0.0, 0.0, "$"),
        "120.5 ($0.02)", amount?.let(::BigDecimal), if (amount == null) "" else "$0.01", true,
        error = error != null, errorHint = error?.let(compose.activity::getString).orEmpty())
    private fun form(name: String, recipient: SendRecipientState, amount: String?, button: SendButton, pills: Boolean = true, fee: String = "0.0007 XOR",
        error: Int? = null, before: () -> Unit = {}) = shoot(name, before) {
        Page(initSmallTitle2(R.string.common_send)) { scroll ->
            val amountFocused = remember { mutableStateOf(false) }
            // MainActivity applies the bottom keyboard inset to its fragment host.
            PercentContainer(modifier = Modifier.fillMaxSize().imePadding(), onSelectPercent = {}, barVisible = amountFocused.value) {
                SendScreen(recipient, none, input(amount, error), {}, {}, { amountFocused.value = it }, button, {}, fee, "<$0.01", scrollState = scroll,
                    networks = networks.takeIf { pills }, onMaxClick = {})
            }
        }
    }

    @Test fun receiveWithAddress() {
        val key = savings.toAccountId().toHexString(true)
        val encoder = QrCodeInteractorImpl(mockk(), mockk(), mockk())
        val payload = runBlocking { encoder.createQrInput(savings, key, "Savings") }
        Assert.assertEquals("substrate:$savings:$key:Savings:${AssetHolder.XOR_ASSET_ID}", payload)
        val qr = QrCodeGenerator(android.graphics.Color.BLACK).generateQrBitmap(payload)
        val receive = ReceiveTokenByQrScreenState(ScreenStatus.READY_TO_RENDER, qr, "Savings", avatar(0), savings)
        val request = RequestTokenScreenState(ScreenStatus.READY_TO_RENDER, "Savings", avatar(0), savings, input("2"))
        shoot("receive-address") {
            Page(initSmallTitle2(R.string.receive_tokens)) { scroll ->
                QrCodeMainScreen(scroll, receive, request, { false }, {}, {}, {}, { false }, {}, {}, {}, {})
            }
        }
        // Decode the captured display after Compose has sized the QR, not the source bitmap.
        val screenshot = Uri.fromFile(File(directory, "receive-address.png"))
        Assert.assertEquals(payload, QrCodeDecoder(compose.activity.contentResolver).decodeQrFromUri(screenshot))
    }

    @Test fun requestConfirmationWithAmount() {
        val key = savings.toAccountId().toHexString(true)
        val encoder = QrCodeInteractorImpl(mockk(), mockk(), mockk())
        val payload = runBlocking { encoder.createQrInput(savings, key, "Savings", AssetHolder.XOR_ASSET_ID, "12.5") }
        Assert.assertEquals("substrate:$savings:$key:Savings:${AssetHolder.XOR_ASSET_ID}:12.5", payload)
        val qr = QrCodeGenerator(android.graphics.Color.BLACK).generateQrBitmap(payload)
        val confirmation = RequestTokenConfirmScreenState(
            ScreenStatus.READY_TO_RENDER, qr, "Savings", avatar(0), savings,
            input("12.5").copy(enabled = false, readOnly = true),
        )
        shoot("request-confirmation") {
            Page(initSmallTitle2(R.string.receive_request_title)) { scroll ->
                RequestTokenConfirmScreen(scroll, confirmation, { false }, {}, {})
            }
        }
        val screenshot = Uri.fromFile(File(directory, "request-confirmation.png"))
        Assert.assertEquals(payload, QrCodeDecoder(compose.activity.contentResolver).decodeQrFromUri(screenshot))
    }

    @Test fun receiveAfterCopy() {
        val key = savings.toAccountId().toHexString(true)
        val encoder = QrCodeInteractorImpl(mockk(), mockk(), mockk())
        val payload = runBlocking { encoder.createQrInput(savings, key, "Savings") }
        val qr = QrCodeGenerator(android.graphics.Color.BLACK).generateQrBitmap(payload)
        val receive = ReceiveTokenByQrScreenState(ScreenStatus.READY_TO_RENDER, qr, "Savings", avatar(0), savings)
        val request = RequestTokenScreenState(ScreenStatus.READY_TO_RENDER, "Savings", avatar(0), savings, input("2"))
        var copied = 0
        try {
            shoot("receive-copied", before = {
                compose.mainClock.autoAdvance = false
                compose.onNodeWithText(compose.activity.getString(R.string.receive_copy_address)).performClick()
                compose.mainClock.advanceTimeBy(200)
                compose.onNodeWithText(compose.activity.getString(R.string.receive_address_copied)).assertIsDisplayed()
                Assert.assertEquals(1, copied)
            }) {
                Page(initSmallTitle2(R.string.receive_tokens)) { scroll ->
                    QrCodeMainScreen(scroll, receive, request, { copied++; it == savings }, {}, {}, {}, { false }, {}, {}, {}, {})
                }
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun requestAboveKeyboard() {
        val request = RequestTokenScreenState(ScreenStatus.READY_TO_RENDER, "Savings", avatar(0), savings, input("12.5"))
        val receive = ReceiveTokenByQrScreenState(ScreenStatus.LOADING, null, null, null, null)
        shoot("request-keyboard", before = {
            compose.onNodeWithText(compose.activity.getString(R.string.common_request)).performClick()
            compose.waitUntil(30_000) {
                compose.onAllNodes(hasSetTextAction() and isFocused()).fetchSemanticsNodes().size == 1
            }
            compose.onNode(hasSetTextAction()).assertIsFocused()
            compose.waitUntil(45_000) {
                compose.runOnUiThread {
                    val view = compose.activity.window.decorView
                    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                    val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
                    insets != null && insets.isVisible(ime) && insets.getInsets(ime).bottom > 0
                }
            }
        }) {
            Page(initSmallTitle2(R.string.receive_tokens)) { scroll ->
                Box(Modifier.fillMaxSize().imePadding()) {
                    QrCodeMainScreen(scroll, receive, request, { false }, {}, {}, {}, { false }, {}, {}, {}, {})
                }
            }
        }
        val field = compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        val create = compose.onNodeWithText(compose.activity.getString(R.string.common_create_qr_request))
            .assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInWindow
        val keyboardTop = compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)!!
            view.height - insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom
        }
        Assert.assertTrue("Amount above Create", field.bottom <= create.top)
        Assert.assertTrue("Create above keyboard", create.bottom <= keyboardTop + 1)
    }

    @Test fun requestWithIncompatiblePrecision() {
        val hint = compose.activity.getString(R.string.hashi_bridge_error_decimals, 2)
        val input = input("1.234").let {
            it.copy(
                token = it.token.copy(id = "sample-usd", symbol = "USD", precision = 2),
                balance = "25 USD", error = true, errorHint = hint,
            )
        }
        val request = RequestTokenScreenState(ScreenStatus.READY_TO_RENDER, "Savings", avatar(0), savings, input)
        val receive = ReceiveTokenByQrScreenState(ScreenStatus.LOADING, null, null, null, null)
        shoot("request-precision", before = {
            compose.onNodeWithText(compose.activity.getString(R.string.common_request)).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(hint).assertExists()
            compose.onNode(hasSetTextAction()).assertTextContains("1.234")
            compose.onNodeWithText(compose.activity.getString(R.string.common_create_qr_request)).assertIsNotEnabled()
            compose.runOnUiThread {
                val view = compose.activity.window.decorView
                androidx.core.view.WindowCompat.getInsetsController(compose.activity.window, view)
                    .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
            }
        }) {
            Page(initSmallTitle2(R.string.receive_tokens)) { scroll ->
                QrCodeMainScreen(scroll, receive, request, { false }, {}, {}, {}, { false }, {}, {}, {}, {})
            }
        }
    }

    @Test fun s1Empty() = form("1-form-empty", SendRecipientState(rows = rows), null, SendButton.EnterRecipient)
    @Test fun s1bEmptyOneNetwork() = form("1b-form-empty-one-network", SendRecipientState(rows = rows), null, SendButton.EnterRecipient, pills = false, fee = "")
    @Test fun s2Typing() = form("2-form-typing", SendRecipientState(text = "cnT", rows = rows.drop(1).take(1)), null, SendButton.EnterRecipient,
        before = { compose.onNodeWithTag("$PACKAGE_ID:id/SendRecipientInput", useUnmergedTree = true).performClick() })
    @Test fun s3Invalid() = form("3-form-not-an-address", SendRecipientState(text = "0x52908400098527886E0F7030069857D2E4169EE7",
        notice = SendRecipientNotice.NotAnAddress), null, SendButton.EnterRecipient)
    @Test fun s3bOwn() = form("3b-form-own-address", SendRecipientState(text = friend, notice = SendRecipientNotice.OwnAddress), null, SendButton.EnterRecipient)
    @Test fun s4OtherNetwork() = form("4-form-taira-address", SendRecipientState(text = taira,
        notice = SendRecipientNotice.OtherNetwork(WalletNetworkId.TAIRA, taira)), "2", SendButton.EnterRecipient)
    @Test fun s5Chosen() = form("5-form-recipient-chosen", SendRecipientState(chosen = item(savings, "Savings")), null, SendButton.EnterAmount)
    @Test fun expandedRecipient() {
        form("recipient-expanded", SendRecipientState(chosen = item(savings, "Savings")), "2", SendButton.Review(true),
            before = {
                compose.onNodeWithTag("$PACKAGE_ID:id/AccountWithIcon", useUnmergedTree = true).performClick()
                compose.onNodeWithText(savings).assertIsDisplayed()
            })
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(savings, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val address = layouts.single()
        Assert.assertFalse(address.hasVisualOverflow)
        Assert.assertEquals(savings.length, address.getLineEnd(address.lineCount - 1, visibleEnd = true))
        val screen = compose.activity.resources.configuration
        if (screen.screenWidthDp == 320 && screen.fontScale == 2f) {
            Assert.assertTrue("The complete address fits in three lines", address.lineCount <= 3)
        }
    }

    @Test fun editingAmountWithFee() {
        form("editing-amount-with-fee", SendRecipientState(chosen = item(friend, null, 1)), "2", SendButton.Review(true),
            before = {
                compose.onNode(hasSetTextAction()).performScrollTo().performClick()
                compose.waitUntil(45_000) {
                    compose.runOnUiThread {
                        val view = compose.activity.window.decorView
                        val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
                        val ime = androidx.core.view.WindowInsetsCompat.Type.ime()
                        insets != null && insets.isVisible(ime) && insets.getInsets(ime).bottom > 0
                    }
                }
            })
        compose.onNode(hasSetTextAction()).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithTag("$PACKAGE_ID:id/ReviewButton", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun s6Ready() {
        form("6-form-ready", SendRecipientState(chosen = item(friend, null, 1)), "2", SendButton.Review(true))
        val label = compose.activity.getString(R.string.asset_to_send)
        for (text in listOf(label, shortAddress(friend))) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            Assert.assertFalse(layout.hasVisualOverflow)
            Assert.assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            for (line in 0 until layout.lineCount) Assert.assertFalse(layout.isLineEllipsized(line))
            if (text == "Amount") Assert.assertEquals(1, layout.lineCount)
        }
    }
    @Test fun s6bReading() = form("6b-form-reading-the-fee", SendRecipientState(chosen = item(friend, null, 1)), "2", SendButton.Checking)
    @Test fun s7NotEnough() = form("7-form-not-enough", SendRecipientState(chosen = item(friend, null, 1)), "500", SendButton.NotEnough("XOR"),
        error = R.string.amount_error_no_funds)
    @Test fun s8Review() = review("8-review-sora2", savings, "Savings", "2 XOR", "$0.01", "0.0007 XOR", "$0", "2.0007 XOR", SendReviewNetwork("SORA2", false))
    @Test fun s8bReviewLong() = review("8b-review-long-amount", friend, null, "12 345.678901234567890123 XOR", "$0.23", "0.0007 XOR", "$0",
        "12 345.679601234567890123 XOR", null)
    @Test fun s8cReviewInProgress() = review("8c-review-sending", savings, "Savings", "2 XOR", "$0.01", "0.0007 XOR", "$0", "2.0007 XOR", null, busy = true)
    private fun review(name: String, address: String, label: String?, amount: String, fiat: String, fee: String, feeFiat: String, total: String?,
        network: SendReviewNetwork?, busy: Boolean = false) = shoot(name) {
        Page(initSmallTitle2(R.string.confirm_sending)) { scroll ->
            SendConfirmScreen(address, avatar(0), {}, input("2").copy(readOnly = true, amountFiat = fiat), amount, {}, busy, fee, feeFiat, total, true,
                scrollState = scroll, name = label, network = network)
        }
    }

    // ── Taira: the same form and review ───────────────────────────────────────────────────────

    private fun balance() = NexusPortfolioBalance("sample", WalletNetworkId.TAIRA, "Taira Testnet", true, taira, "25000",
        TairaTestnetContract.XOR_ASSET_DEFINITION_ID, TairaTestnetContract.TORII_ROOT, true, emptyList(), emptyList(), null, null)
    private fun prepared(): NexusPreparedSend {
        val account = jp.co.soramitsu.core_db.model.NetworkAccountLocal("sample", "taira", "00", taira, "", 1, true)
        val request = NexusTransferSigningRequest(NexusNetworks.taira, account, tairaFriend, "xor", "12.5")
        val quote = NexusTransferFeeQuote("taira", taira, tairaFriend, "xor", "12.5", "0.01", "fixture", 123)
        return NexusPreparedSend(NexusSendRequest("sample", WalletNetworkId.TAIRA, tairaFriend, "12.5"),
            tairaFriend, "12.5", "xor", "0.01", "25000", "fixture", request, quote)
    }
    private fun taira(name: String, state: NexusSendUiState, recipient: SendRecipientState, title: Int = R.string.common_send) = shoot(name) {
        Page(initSmallTitle2(title)) { scroll ->
            NexusSendScreen(state, recipient, none, DEFAULT_ICON_URI, "SORA", scroll, { "" }, {}, {}, {}, {}, {}, {}, {}, {},
                networks.copy(selected = WalletNetworkId.TAIRA))
        }
    }
    @Test fun t1Checking() = taira("t1-taira-checking", NexusSendUiState(visible = true, network = balance().copy(xorQuantity = null, sendAvailable = false, sendChecking = true)),
        SendRecipientState(rows = listOf(item(tairaFriend, "Savings"))))
    @Test fun t2Failed() = taira("t2-taira-checks-failed", NexusSendUiState(visible = true,
        network = balance().copy(xorQuantity = null, sendAvailable = false, errorCode = "NEXUS_BALANCE_UNAVAILABLE")), SendRecipientState())
    @Test fun t3Ready() = taira("t3-taira-ready", NexusSendUiState(visible = true, network = balance(), recipient = tairaFriend, amount = "12.5"),
        SendRecipientState(chosen = item(tairaFriend, "Savings")))
    @Test fun t4Reading() = taira("t4-taira-reading-the-fee", NexusSendUiState(visible = true, network = balance(), recipient = tairaFriend, amount = "12.5", preparing = true),
        SendRecipientState(chosen = item(tairaFriend, null, 1)))
    @Test fun t5Review() = taira("t5-taira-review", NexusSendUiState(visible = true, network = balance(), recipient = tairaFriend, amount = "12.5", prepared = prepared()),
        SendRecipientState(chosen = item(tairaFriend, null, 1)), R.string.confirm_sending)

    @Test fun transferTokenPicker() {
        fun token(name: String, symbol: String, amount: String, fiat: String) = AssetItemCardState(
            "", if (symbol == "XOR") AssetHolder.XOR_ASSET_ID else symbol, name, symbol, "$amount $symbol", fiat, "",
        )
        val rows = listOf(
            token("SORA", "XOR", "125.75", "$23.45"),
            token("Validator", "VAL", "10", "$7.40"),
            token("Polkaswap", "PSWAP", "783.025", "$1.83"),
            token("Dai", "DAI", "125.000000000000000001", "$125.00"),
            token("Kensetsu Dollar", "KUSD", "15.5", "$15.50"),
        )
        val vm = mockk<SelectSearchTokenViewModel>(relaxed = true) {
            every { state } returns MutableStateFlow(SelectSearchAssetState(rows))
        }
        val title = initSmallTitle2(R.string.choose_token)
        shoot("transfer-picker") {
            Page(title.copy(basic = title.basic.copy(searchEnabled = true, searchPlaceholder = R.string.search_token_placeholder))) {
                TransactionTokenPicker(emptySearchTokenFilter, AssetHolder.XOR_ASSET_ID, vm) {}
            }
        }
        val large = compose.activity.resources.configuration.fontScale >= 1.5f
        val label = compose.activity.getString(if (large) R.string.common_currencies else R.string.choose_token)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        Assert.assertFalse(results.single().hasVisualOverflow)
    }
}
