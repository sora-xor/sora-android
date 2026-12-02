@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.portfolio

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.common.presentation.compose.components.PercentContainer
import jp.co.soramitsu.common.presentation.compose.components.Toolbar
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.compose.neon.NeonBackground
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.util.PACKAGE_ID
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import jp.co.soramitsu.feature_wallet_impl.data.nexus.*
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.*
import jp.co.soramitsu.sora.testutil.NativeDisplayCapture
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarState
import jp.co.soramitsu.ui_core.theme.customColors
import org.junit.*
import org.junit.runner.RunWith

/**
 * Screenshots of the Send flow, run on request only (`-e sendCapture true`): each step in the frame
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

    @Before fun onlyOnRequest() { Assume.assumeTrue(arguments.getString("sendCapture") == "true") }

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
            NeonBackground()
            Scaffold(backgroundColor = Color.Transparent, topBar = {
                Toolbar(toolbarState = toolbar, scrollState = scroll, backgroundColor = Color.Transparent, tintColor = MaterialTheme.customColors.fgPrimary)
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
            PercentContainer(modifier = Modifier.fillMaxSize(), onSelectPercent = {}, barVisible = amount == null && recipient.chosen != null) {
                SendScreen(recipient, none, input(amount, error), {}, {}, {}, button, {}, fee, "$0", scrollState = scroll,
                    networks = networks.takeIf { pills })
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
    @Test fun s6Ready() = form("6-form-ready", SendRecipientState(chosen = item(friend, null, 1)), "2", SendButton.Review(true))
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
}
