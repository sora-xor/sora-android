@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.liquidity

import androidx.activity.ComponentActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.*
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.theOnlyRoute
import jp.co.soramitsu.common.presentation.compose.components.Toolbar
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common_wallet.presentation.compose.*
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_ecosystem_impl.presentation.EcoSystemTokensState
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.*
import jp.co.soramitsu.ui_core.component.toolbar.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Real Explore search destination; asset/pool/farm navigation stays behind mocked handlers. */
@RunWith(AndroidJUnit4::class)
class ExploreSearchDestinationFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val screenState = MutableStateFlow(ExploreScreenState(isSearching = true))
    private fun pool(target: String) = BasicPoolListItemState("xor" to target, "1", "", "", "XOR/${target.uppercase()}", "$100 TVL", "12%")
    private fun asset(id: String) = AssetItemCardState("", id, "Token ${id.uppercase()}", id.uppercase(), "1 $id", "$2", "+3%")
    private fun farm(reward: String) = BasicFarmListItemState(Triple("xor", "val", reward), "1", "", "", "", reward.uppercase(), "Farm ${reward.uppercase()}", "$100 TVL", "12% APR")
    private val pageState = MutableStateFlow(ExplorePageState(listOf("1" to asset("xor")), listOf(pool("val")), pricesKnown = true, isLoading = false))
    private val vm = mockk<ExploreViewModel>(relaxed = true) {
        every { state } returns this@ExploreSearchDestinationFlowTest.screenState
        every { page } returns pageState
        every { marketsVisible } returns MutableStateFlow(true)
        every { comparison } returns MutableStateFlow(null)
    }
    private fun show() {
        val fragment = ExploreFragment()
        ExploreFragment::class.java.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }.set(fragment, lazyOf(vm))
        compose.setContent { SoraAppTheme {
            val nav = rememberNavController(); val scroll = rememberScrollState()
            NavHost(nav, startDestination = theOnlyRoute) { with(fragment) { content(scroll, nav) } }
        } }
    }
    @Test fun emptySearchShowsNothingFoundWithoutActions() {
        show(); compose.onNodeWithText(compose.activity.getString(R.string.common_nothing_found)).assertIsDisplayed()
        compose.runOnIdle { verify(exactly = 0) { vm.onTokenClicked(any()); vm.onPoolClicked(any()); vm.onFarmClicked(any()) } }
    }
    @Test fun loadingSearchDoesNotClaimNothingFound() {
        screenState.value = screenState.value.copy(isLoading = true); show()
        compose.onNodeWithText(compose.activity.getString(R.string.common_nothing_found)).assertDoesNotExist()
    }
    @Test fun emptyLoadedSearchReplacesProgressWithEmptyResult() {
        screenState.value = screenState.value.copy(isLoading = true); show(); compose.runOnIdle { screenState.value = screenState.value.copy(isLoading = false) }
        compose.onNodeWithText(compose.activity.getString(R.string.common_nothing_found)).assertIsDisplayed()
    }
    @Test fun assetResultUsesExactAssetIdentifier() {
        screenState.value = screenState.value.copy(ecoSystemTokensState = EcoSystemTokensState(listOf("1" to asset("val")))); show()
        compose.onNodeWithText("Token VAL").performClick(); compose.runOnIdle { verify(exactly = 1) { vm.onTokenClicked("val") } }
    }
    @Test fun poolResultUsesExactOrderedPair() {
        screenState.value = screenState.value.copy(pools = listOf(pool("val"))); show()
        compose.onNodeWithText("XOR/VAL").performClick(); compose.runOnIdle { verify(exactly = 1) { vm.onPoolClicked("xor" to "val") } }
    }
    @Test fun farmResultIncludesRewardAssetInIdentity() {
        screenState.value = screenState.value.copy(farms = listOf(farm("pswap"))); show()
        compose.onNodeWithText("Farm PSWAP").performClick(); compose.runOnIdle { verify(exactly = 1) { vm.onFarmClicked(Triple("xor", "val", "pswap")) } }
    }
    @Test fun farmsWithTheSamePairRouteDifferentRewardTokens() {
        screenState.value = screenState.value.copy(farms = listOf(farm("pswap"), farm("deo"))); show()
        compose.onNodeWithText("Farm PSWAP").performClick(); compose.onNodeWithText("Farm DEO").performClick()
        compose.runOnIdle { verifyOrder { vm.onFarmClicked(Triple("xor", "val", "pswap")); vm.onFarmClicked(Triple("xor", "val", "deo")) } }
    }
    @Test fun loadingSearchRemovesOldRows() {
        screenState.value = screenState.value.copy(farms = listOf(farm("pswap"))); show()
        compose.runOnIdle { screenState.value = screenState.value.copy(isLoading = true) }
        compose.onNodeWithText("Farm PSWAP").assertDoesNotExist()
    }
    @Test fun closedSearchShowsThePageWithItsOwnActions() {
        screenState.value = ExploreScreenState(); show()
        compose.onNodeWithText(compose.activity.getString(R.string.wallet_market_market_title)).performClick()
        compose.onNodeWithText("Token XOR").performScrollTo().performClick()
        compose.onNodeWithText("XOR/VAL").performScrollTo().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.explore_create_pool)).performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onMarketsClicked(); vm.onTokenClicked("xor"); vm.onPoolClicked("xor" to "val"); vm.onPoolPlus() } }
        compose.runOnIdle { screenState.value = ExploreScreenState(isSearching = true) }
        compose.onNodeWithText("Token XOR").assertDoesNotExist()
    }
    private fun toolbar(open: Boolean) = SoramitsuToolbarState(BasicToolbarState(title = "Explore", navIcon = null, searchEnabled = true, searchOpen = open), SoramitsuToolbarType.Small())
    private fun showToolbar(open: Boolean, events: MutableList<String>) = compose.setContent { SoraAppTheme {
        Toolbar(toolbar(open), rememberScrollState(), Color.Transparent, Color.Black, onSearch = { events += "text:$it" }, onSearchOpenChange = { events += "open:$it" })
    } }
    @Test fun theToolbarTellsAnOpenedSearchFromAClearedAndAClosedOne() {
        val events = mutableListOf<String>(); showToolbar(false, events)
        fun tap(id: Int) = compose.onNodeWithContentDescription(compose.activity.getString(id)).performClick()
        tap(R.string.toolbar_search_open); compose.runOnIdle { assertEquals(listOf("open:true"), events) }
        tap(R.string.toolbar_search_clear); compose.runOnIdle { assertEquals(listOf("open:true", "text:"), events) }
        tap(R.string.toolbar_search_close); compose.runOnIdle { assertEquals(listOf("open:true", "text:", "open:false", "text:"), events) }
        compose.onNodeWithText("Explore").assertIsDisplayed()
    }
    @Test fun onlyAnOpaqueToolbarCastsAShadowOverAScrolledPage() {
        val scroll = mutableStateOf(ScrollState(0)); val background = mutableStateOf(Color.Transparent)
        compose.setContent { SoraAppTheme { Box(Modifier.testTag("bar").background(Color.White).padding(bottom = 16.dp)) { Toolbar(toolbar(false), scroll.value, background.value, Color.Black) } } }
        fun picture() = compose.onNodeWithTag("bar").captureToImage().asAndroidBitmap()
        fun changesWhenScrolled(color: Color): Boolean {
            compose.runOnIdle { background.value = color; scroll.value = ScrollState(0) }; val resting = picture()
            compose.runOnIdle { scroll.value = ScrollState(100) }; return !picture().sameAs(resting)
        }
        assertFalse(changesWhenScrolled(Color.Transparent)); assertTrue(changesWhenScrolled(Color.White))
    }
    @Test fun aSearchLeftOpenWithoutTextIsStillOpenWhenTheScreenComesBack() {
        val events = mutableListOf<String>(); showToolbar(true, events)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.toolbar_search_close)).assertIsDisplayed()
        compose.onNodeWithText("Explore").assertDoesNotExist(); compose.runOnIdle { assertTrue(events.isEmpty()) }
    }
    @Test fun resultReplacementRemovesPreviousAssetAction() {
        screenState.value = screenState.value.copy(ecoSystemTokensState = EcoSystemTokensState(listOf("1" to asset("val")))); show()
        compose.runOnIdle { screenState.value = screenState.value.copy(ecoSystemTokensState = EcoSystemTokensState(listOf("1" to asset("pswap")))) }
        compose.onNodeWithText("Token VAL").assertDoesNotExist(); compose.onNodeWithText("Token PSWAP").performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onTokenClicked("pswap") }; verify(exactly = 0) { vm.onTokenClicked("val") } }
    }
    @Test fun removingLastPoolProducesEmptyResult() {
        screenState.value = screenState.value.copy(pools = listOf(pool("val"))); show(); compose.runOnIdle { screenState.value = screenState.value.copy(pools = emptyList()) }
        compose.onNodeWithText("XOR/VAL").assertDoesNotExist(); compose.onNodeWithText(compose.activity.getString(R.string.common_nothing_found)).assertIsDisplayed()
    }
    @Test fun emptyAssetGroupDoesNotHideMatchingFarm() {
        screenState.value = screenState.value.copy(ecoSystemTokensState = EcoSystemTokensState(emptyList()), farms = listOf(farm("pswap"))); show()
        compose.onNodeWithText(compose.activity.getString(R.string.common_nothing_found)).assertDoesNotExist()
        compose.onNodeWithText("Farm PSWAP").performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onFarmClicked(Triple("xor", "val", "pswap")) } }
    }
    @Test fun mixedSearchKeepsEachDestinationHandlerSeparate() {
        screenState.value = screenState.value.copy(ecoSystemTokensState = EcoSystemTokensState(listOf("1" to asset("val"))), pools = listOf(pool("val")), farms = listOf(farm("pswap"))); show()
        compose.onNodeWithText("Token VAL").performScrollTo().performClick()
        compose.onNodeWithText("XOR/VAL").performScrollTo().performClick()
        compose.onNodeWithText("Farm PSWAP").performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { vm.onTokenClicked("val"); vm.onPoolClicked("xor" to "val"); vm.onFarmClicked(Triple("xor", "val", "pswap")) } }
    }
}
