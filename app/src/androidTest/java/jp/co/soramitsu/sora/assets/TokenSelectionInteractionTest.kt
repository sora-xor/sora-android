package jp.co.soramitsu.sora.assets

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.*
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** The real token picker binds allowed IDs, live rows and selection callbacks. */
@RunWith(AndroidJUnit4::class)
class TokenSelectionInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun row(id: String) = AssetItemCardState("", "token-$id", "Asset $id", id.uppercase(), "10 ${id.uppercase()}", "$10", "")
    private val screenState = MutableStateFlow(SelectSearchAssetState(listOf(row("xor"), row("val"))))
    private val query = mutableStateOf(emptySearchTokenFilter)
    private val vm = mockk<SelectSearchTokenViewModel>(relaxed = true) { every { state } returns screenState }
    private val selected = mutableListOf<String>()
    private fun show() { compose.setContent { SoraAppTheme { Box(Modifier.size(320.dp, 480.dp)) {
        SelectSearchTokenScreen(rememberScrollState(), query.value, vm) { selected += it }
    } } } }
    private fun emptyMessage() = compose.onNodeWithText(compose.activity.getString(R.string.search_empty_state))
    @Test fun selectingARowReturnsItsIdentifierOnlyAfterTap() {
        show(); compose.runOnIdle { assertTrue(selected.isEmpty()) }; compose.onNodeWithText("Asset val").performClick()
        compose.runOnIdle { assertEquals(listOf("token-val"), selected) }
    }
    @Test fun filterChangesForwardBothQueryAndAllowedIdentifiers() {
        show(); val filter = SearchTokenFilter("VA", listOf("token-val")); compose.runOnIdle { query.value = filter }
        compose.runOnIdle { verify(exactly = 1) { vm.onFilterChange(filter) } }
    }
    @Test fun replacingAssetsRemovesOldRowsAndSelectsCurrentIdentity() {
        show(); compose.runOnIdle { screenState.value = SelectSearchAssetState(listOf(row("dai"))) }
        compose.onNodeWithText("Asset val").assertDoesNotExist(); compose.onNodeWithText("Asset dai").performClick()
        compose.runOnIdle { assertEquals(listOf("token-dai"), selected) }
    }
    @Test fun emptySearchHasNoStaleSelectableAsset() {
        val filter = SearchTokenFilter("missing", emptyList())
        query.value = filter
        show()
        // The rows on hand answer the search before this one.
        compose.onNodeWithText("Asset xor").assertDoesNotExist()
        emptyMessage().assertDoesNotExist()
        compose.runOnIdle { screenState.value = SelectSearchAssetState(emptyList(), appliedFilter = filter) }
        emptyMessage().assertIsDisplayed(); compose.onNodeWithText("Asset xor").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
    }
    @Test fun newMatchesReplaceTheEmptySearchExplanation() {
        val filter = SearchTokenFilter("val", emptyList())
        query.value = filter
        screenState.value = SelectSearchAssetState(emptyList(), appliedFilter = filter); show()
        emptyMessage().assertIsDisplayed()
        compose.runOnIdle { screenState.value = SelectSearchAssetState(listOf(row("val")), appliedFilter = filter) }
        emptyMessage().assertDoesNotExist(); compose.onNodeWithText("Asset val").assertIsDisplayed()
    }
    @Test fun lastMatchingAssetCanBeScrolledIntoViewAndSelected() {
        screenState.value = SelectSearchAssetState((1..20).map { row("asset$it") }); show()
        compose.onNodeWithText("Asset asset20").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("token-asset20"), selected) }
    }

    private fun showPicker(fontScale: Float = 1f) {
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    Box(Modifier.size(320.dp, 480.dp)) {
                        TransactionTokenPicker(query.value, "token-xor", vm) { selected += it }
                    }
                }
            }
        }
    }

    @Test fun selectionIsByIdAndDuplicateSymbolsShowTheirFullIdentifiers() {
        val first = row("xor")
        val second = first.copy(tokenId = "token-other")
        screenState.value = SelectSearchAssetState(listOf(first, second), ambiguousSymbols = setOf("XOR"))
        showPicker()
        compose.onNodeWithText(first.tokenId).assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText(second.tokenId).assertIsNotSelected().performClick()
        compose.runOnIdle { assertEquals(listOf(second.tokenId), selected) }
    }

    @Test fun startsNewSearchAtFirstMatchWithoutExposingThePreviousRows() {
        val rows = (1..28).map { row("asset$it") }
        screenState.value = SelectSearchAssetState(rows)
        showPicker()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).performScrollToIndex(22)
        compose.onNodeWithText("Asset asset23").assertIsDisplayed()
        val filter = SearchTokenFilter("asset", rows.take(20).map { it.tokenId })
        compose.runOnIdle { query.value = filter }
        compose.onNodeWithText("Asset asset23").assertDoesNotExist()
        compose.onAllNodes(hasClickAction()).assertCountEquals(0)
        compose.runOnIdle { screenState.value = SelectSearchAssetState(rows.take(20), appliedFilter = filter) }
        compose.onNodeWithText("Asset asset1").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("token-asset1"), selected) }
    }

    @Test fun unavailableCatalogueOffersRetryAndHidesStaleChoices() {
        screenState.value = SelectSearchAssetState(listOf(row("xor")), failed = true)
        showPicker()
        compose.onNodeWithText("Asset xor").assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.wallet_assets_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.common_try_again)).assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle {
            verify(exactly = 1) { vm.retry() }
            screenState.value = SelectSearchAssetState(listOf(row("val")))
        }
        compose.onNodeWithText("Asset val").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("token-val"), selected) }
    }

    @Test fun largeTypeStacksTheExactBalanceBelowTheNameWithoutCuttingDigits() {
        val amount = "123456.789012345678901234"
        screenState.value = SelectSearchAssetState(listOf(row("xor").copy(assetAmount = "$amount XOR")))
        showPicker(2f)
        val name = compose.onNodeWithText("Asset xor", useUnmergedTree = true)
        val figure = compose.onNodeWithText(amount, useUnmergedTree = true).assertIsDisplayed()
        assertTrue(name.getUnclippedBoundsInRoot().bottom <= figure.getUnclippedBoundsInRoot().top)
        val results = mutableListOf<TextLayoutResult>()
        figure.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertFalse(layout.hasVisualOverflow)
        assertEquals(amount.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }
}
