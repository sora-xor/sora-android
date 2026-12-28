package jp.co.soramitsu.sora.liquidity

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Scaffold
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.graphics.HardwareRendererCompat
import io.mockk.*
import java.io.File
import java.math.BigDecimal
import java.util.Locale
import jp.co.soramitsu.androidfoundation.fragment.SingleLiveEvent
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.*
import jp.co.soramitsu.common.presentation.compose.components.Toolbar
import jp.co.soramitsu.common.presentation.compose.components.initSmallTitle2
import jp.co.soramitsu.common.presentation.compose.components.transactionCanvas
import jp.co.soramitsu.common.presentation.compose.states.ButtonState
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.util.DebounceClickHandler
import jp.co.soramitsu.common.util.PACKAGE_ID
import jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap.*
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.*
import jp.co.soramitsu.sora.testutil.NativeDisplayCapture
import jp.co.soramitsu.ui_core.component.toolbar.SoramitsuToolbarType
import jp.co.soramitsu.ui_core.theme.customColors
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SwapNavigationContractTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    private val vm = mockk<SwapViewModel>(relaxed = true)
    private lateinit var nav: NavHostController
    private val disclaimer = SingleLiveEvent<Unit>()
    private fun input(symbol: String, amount: String): AssetAmountInputState {
        val id = AssetHolder.getIds().firstOrNull { AssetHolder.getSymbol(it) == symbol } ?: symbol
        val token = Token(id, symbol, symbol, 18, true, null, 1.0, 0.0, "$")
        return AssetAmountInputState(token, "100 $symbol", BigDecimal(amount), "$2.50", true)
    }
    private val state = MutableStateFlow(SwapMainState(input("XOR", "2.5"), input("VAL", "5"), 0.5, Market.XYK, Market.XYK to listOf(Market.XYK, Market.SMART),
        defaultSwapDetailsState().copy(
            transactionFee = "0.01 XOR", minmaxValue = "4.95 VAL", route = "XOR → VAL",
            priceFromToTitle = "XOR / VAL", priceFromTo = "2",
            priceToFromTitle = "VAL / XOR", priceToFrom = "0.5",
        ),
        ButtonState("Review swap", true), ButtonState("Confirm swap", true), AnnotatedString("Review the exact swap"), null))
    private val captureRequested get() = InstrumentationRegistry.getArguments().getString("swapCapture") == "true"
    private var restoreDrawing = false
    @After fun restoreRenderer() {
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(false) }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Before fun setup() {
        // Keep the compositor active across the transition from the editable quote to review.
        restoreDrawing = captureRequested && !HardwareRendererCompat.isDrawingEnabled()
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(true) }
        every { vm.swapMainState } returns state
        every { vm.swapClicked() } returns true
        every { vm.navigationDisclaimerEvent } returns disclaimer
        val fragment = spyk(SwapFragment()) { every { getViewLifecycleOwner() } returns compose.activity }
        fragment.debounceClickHandler = DebounceClickHandler()
        SwapFragment::class.java.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }.set(fragment, lazyOf(vm))
        compose.setContent { SoraAppTheme { nav = rememberNavController(); val scroll = rememberScrollState()
            Box(Modifier.fillMaxSize()) {
                Scaffold(
                    modifier = Modifier.systemBarsPadding(),
                    backgroundColor = MaterialTheme.transactionCanvas,
                    topBar = {
                        val toolbar = initSmallTitle2(R.drawable.ic_polkaswap_full_title).copy(type = SoramitsuToolbarType.ImageCentered())
                        Toolbar(toolbar, scroll, Color.Transparent, MaterialTheme.customColors.fgPrimary, onNavClick = {})
                    },
                ) { padding ->
                    NavHost(nav, startDestination = SwapRoutes.start, modifier = Modifier.padding(padding)) {
                        with(fragment) { content(scroll, nav) }
                    }
                }
            }
        } }
    }
    @Test fun selectedTokensAndAmountsUseTheWidthOfBothLabeledFields() {
        val context = compose.activity
        val pay = input("CERES", "0.12").copy(balance = "0.468", amountFiat = "")
        val receive = input("XOR", "0.25").copy(balance = "0.899", amountFiat = "")
        compose.runOnIdle {
            state.value = state.value.copy(
                tokenFromState = pay,
                tokenToState = receive,
                swapButtonState = ButtonState(context.getString(R.string.review), true),
                details = defaultSwapDetailsState(),
            )
        }
        val fields = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
        assertEquals(2, fields.size)
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        listOf(R.string.swap_pay_label to pay, R.string.swap_receive_label to receive).forEachIndexed { index, (label, amount) ->
            val caption = compose.onNodeWithText(context.getString(label)).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val number = fields[index].boundsInRoot
            compose.onNodeWithText(amount.token.symbol).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.asset_balance_value, amount.balance)).assertIsDisplayed()
            assertTrue("Amount must remain inside the screen", number.right <= width)
            val token = compose.onNodeWithTag("$PACKAGE_ID:id/SelectToken${amount.token.symbol}", useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertTrue("The labelled field must span the phone", token.right - caption.left > width * 0.75f)
            assertTrue("The amount needs space of its own", number.width > width * 0.28f)
            assertTrue("The selector should follow the amount or wrap below", number.right <= token.left || number.bottom <= token.top)
        }
        captureIfRequested("fixture-swap-pair")
    }

    private fun captureIfRequested(name: String) {
        if (captureRequested) {
            compose.waitForIdle()
            val file = File(compose.activity.getExternalFilesDir(null), "$name.png")
            val bitmap = NativeDisplayCapture.capture()
            try {
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun reviewingTheQuoteDoesNotConfirmItUntilTheSecondExplicitAction() {
        captureIfRequested("fixture-swap-quote")
        val receive = compose.activity.getString(R.string.swap_receive_label)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(receive, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse(layouts.single().hasVisualOverflow)
        if (receive == "Receive") assertEquals(1, layouts.single().lineCount)
        compose.onNodeWithText("Review swap").performClick()
        compose.onNodeWithText("2.5 XOR").assertIsDisplayed()
        compose.onNodeWithText("≈ 5 VAL").assertIsDisplayed()
        compose.onNodeWithText("4.95 VAL").assertIsDisplayed()
        compose.onNodeWithText("0.01 XOR").assertIsDisplayed()
        captureIfRequested("fixture-swap-review")
        assertCollapsedRates()
        val details = compose.activity.getString(R.string.send_status_details)
        compose.onNodeWithText(details).performScrollTo().performClick()
        assertExpandedRates()
        compose.onNodeWithText(details).performScrollTo().performClick()
        assertCollapsedRates()
        compose.onNodeWithText(compose.activity.getString(R.string.polkaswap_minimum_received)).performScrollTo().performClick()
        compose.onNodeWithText("Review the exact swap").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.common_ok)).performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.swapClicked() }; verify(exactly = 0) { vm.onConfirmClicked(any()) }
        compose.onNodeWithText("Confirm swap").performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.onConfirmClicked(state.value) }
        compose.runOnIdle { assertEquals(SwapRoutes.confirm, nav.currentDestination!!.route) }
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun exactLimitsOpenTheirExplanationAndALongDisabledReasonStaysWhole() {
        val limit = "4.950000000000000001 VAL"
        val explanation = compose.activity.getString(R.string.polkaswap_output_estimated, limit)
        val spanish = Configuration(compose.activity.resources.configuration).apply { setLocale(Locale.forLanguageTag("es")) }
        val reason = compose.activity.createConfigurationContext(spanish).getString(R.string.safe_mode_read_only_send_off)
        compose.runOnIdle {
            state.value = state.value.copy(
                details = state.value.details.copy(minmaxValue = limit),
                confirmText = AnnotatedString(explanation),
            )
        }
        compose.onNodeWithText(limit).performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Review swap").performClick()
        compose.onNodeWithText(limit).performScrollTo().assertHasClickAction().performClick()
        compose.onNodeWithText(explanation).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.common_ok)).performClick()
        compose.runOnIdle { state.value = state.value.copy(confirmButtonState = ButtonState(reason, false)) }
        compose.onNodeWithText(reason).assertIsDisplayed().assertIsNotEnabled()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(reason, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertFalse(layout.hasVisualOverflow)
        assertEquals(reason.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        compose.waitForIdle()
        verify(exactly = 0) { vm.onConfirmClicked(any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun reviewTapThatLostItsQuoteStaysInTheEditor() {
        every { vm.swapClicked() } returns false
        compose.onNodeWithText("Review swap").performClick()
        compose.runOnIdle { assertEquals(SwapRoutes.start, nav.currentDestination!!.route) }
        compose.onNodeWithText("Confirm swap").assertDoesNotExist()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun reviewCanRetryAfterLosingTheWalletBalances() {
        compose.onNodeWithText("Review swap").performClick()
        compose.onNodeWithText("4.95 VAL").assertExists()
        compose.runOnIdle { state.value = state.value.copy(assetCatalogUnavailable = true) }
        compose.onNodeWithText("4.95 VAL").assertDoesNotExist()
        compose.onNodeWithText("Confirm swap").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.asset_catalog_retry)).performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.retryAssets() }
        compose.runOnIdle { state.value = state.value.copy(assetCatalogUnavailable = false) }
        compose.onNodeWithText("2.5 XOR").assertIsDisplayed()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun anUnavailableQuoteCannotShowThePreviousLimitInReview() {
        compose.onNodeWithText("Review swap").performClick()
        compose.onNodeWithText("4.95 VAL").assertExists()
        val unavailable = compose.activity.getString(R.string.tx_outcome_quote_unavailable)
        compose.runOnIdle {
            state.value = state.value.copy(
                tokenToState = state.value.tokenToState!!.copy(amount = null, amountFiat = ""),
                details = defaultSwapDetailsState(),
                confirmButtonState = ButtonState(unavailable, false),
            )
        }
        for (old in listOf("4.95 VAL", "0.01 XOR", "≈ 5 VAL", "Review the exact swap")) {
            compose.onNodeWithText(old).assertDoesNotExist()
        }
        compose.onNodeWithText("2.5 XOR").assertExists()
        compose.onNodeWithText(unavailable).assertIsNotEnabled()
        captureIfRequested("fixture-swap-unavailable")
        compose.waitForIdle()
        verify(exactly = 0) { vm.onConfirmClicked(any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun quoteDetailsRevealTheRouteWithoutChangingTheQuoteOrOpeningReview() {
        val label = compose.activity.getString(R.string.send_status_details)
        compose.onNodeWithText("4.95 VAL").assertExists()
        compose.onNodeWithText("0.01 XOR").assertExists()
        assertCollapsedRates()
        compose.onNodeWithText(label).performScrollTo().performClick()
        assertExpandedRates()
        captureIfRequested("fixture-swap-expanded")
        compose.onNodeWithText(label).performScrollTo().performClick()
        assertCollapsedRates()
        compose.waitForIdle()
        verify(exactly = 0) { vm.swapClicked(); vm.onConfirmClicked(any()) }
    }

    private fun assertCollapsedRates() {
        for (item in listOf("XOR / VAL", "VAL / XOR", "XOR → VAL")) {
            compose.onNodeWithText(item).assertDoesNotExist()
        }
    }

    private fun assertExpandedRates() {
        for (item in listOf("XOR / VAL", "VAL / XOR", "XOR → VAL")) {
            compose.onNodeWithText(item).performScrollTo().assertIsDisplayed()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun maxUsesTheExistingPercentageHandlerForThePayToken() {
        compose.onNodeWithTag("$PACKAGE_ID:id/TransactionMax", useUnmergedTree = true).performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.fromInputPercentClicked(100) }
        verify(exactly = 0) { vm.swapClicked(); vm.onConfirmClicked(any()) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun slippageSelectionReturnsToTheQuoteWithTheEnteredValue() {
        compose.onNodeWithText("0.5%").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.polkaswap_slippage_info)).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.common_done), ignoreCase = true).performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.onSlippageClick(); vm.slippageChanged(0.5) }
        compose.onNodeWithText("Review swap").assertExists()
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun marketSelectionReturnsTheExactChosenMarketToTheViewModel() {
        compose.onNodeWithText(compose.activity.getString(Market.XYK.titleResource)).performClick()
        compose.onNodeWithText(compose.activity.getString(Market.SMART.titleResource)).performClick()
        compose.waitForIdle()
        verify(exactly = 1) { vm.onMarketClick(); vm.onMarketSelected(Market.SMART) }
        compose.onNodeWithText("Review swap").assertExists()
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)
    @Test fun nullMarketOptionsDoNotInventASelection() {
        compose.runOnIdle { state.value = state.value.copy(selectMarketState = null); nav.navigate(SwapRoutes.markets) }
        compose.onNodeWithText(compose.activity.getString(Market.SMART.titleResource)).assertDoesNotExist()
        compose.waitForIdle()
        verify(exactly = 0) { vm.onMarketSelected(any()) }
        compose.runOnIdle { nav.popBackStack() }
        compose.onNodeWithText("Review swap").assertExists()
    }
}
