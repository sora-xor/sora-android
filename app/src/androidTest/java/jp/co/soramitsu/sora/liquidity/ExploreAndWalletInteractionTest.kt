@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package jp.co.soramitsu.sora.liquidity

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common_wallet.presentation.compose.*
import jp.co.soramitsu.common_wallet.presentation.compose.components.PoolsList
import jp.co.soramitsu.common_wallet.presentation.compose.states.*
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.*
import jp.co.soramitsu.feature_ecosystem_impl.presentation.claimdemeter.ClaimDemeterScreen
import jp.co.soramitsu.feature_ecosystem_impl.presentation.claimdemeter.model.ClaimScreenState
import jp.co.soramitsu.feature_wallet_impl.presentation.editcardshub.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExploreAndWalletInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val events = mutableListOf<String>()
    private val readOnly = mutableStateOf(false)
    private fun show(content: @Composable () -> Unit) = compose.setContent {
        SoraAppTheme { CompositionLocalProvider(LocalSelectedAccountReadOnly provides readOnly.value) { content() } }
    }
    private fun node(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
    private fun pool(target: String) = BasicPoolListItemState("xor" to target, "1", "", "", "XOR/${target.uppercase()}", "$100 TVL", "12%")
    private fun asset(id: String) = AssetItemCardState("", id, "Token ${id.uppercase()}", id.uppercase(), "1 $id", "$2", "+3%")
    private fun page(tokens: List<Pair<String, AssetItemCardState>> = emptyList(), pools: List<BasicPoolListItemState> = emptyList(), pricesKnown: Boolean = true) =
        ExplorePageState(tokens, pools, pricesKnown, isLoading = false)
    private fun showExplore(state: State<ExplorePageState>, marketsVisible: State<Boolean> = mutableStateOf(false)) = show {
        ExplorePage(
            state.value, marketsVisible.value, rememberScrollState(), { events += "markets" }, { events += "asset:$it" },
            { events += "pool:${it.first}:${it.second}" }, { events += "create" },
        )
    }
    @Test fun poolRowsRouteTheirOwnPairAndKeepDisplayedYield() {
        showExplore(mutableStateOf(page(pools = listOf(pool("val"), pool("eth")))))
        compose.onNodeWithText("XOR/ETH").performScrollTo().performClick()
        compose.onNodeWithText("XOR/VAL").performScrollTo().performClick()
        compose.onAllNodesWithText("12% " + compose.activity.getString(R.string.polkaswap_apy)).assertCountEquals(2)
        compose.runOnIdle { assertEquals(listOf("pool:xor:eth", "pool:xor:val"), events) }
    }
    @Test fun aPoolWithoutARateHasNoYieldPill() {
        showExplore(mutableStateOf(page(pools = listOf(pool("val").copy(text3 = "")))))
        compose.onNodeWithText("XOR/VAL").assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.polkaswap_apy), substring = true).assertDoesNotExist()
    }
    @Test fun loadingAndEmptyStatesDoNotLeaveStaleRows() {
        val state = mutableStateOf(page(listOf("1" to asset("xor")), listOf(pool("val")))); showExplore(state)
        compose.runOnIdle { state.value = state.value.copy(isLoading = true) }
        compose.onNodeWithText("Token XOR").assertDoesNotExist(); compose.onNodeWithText("XOR/VAL").assertDoesNotExist()
        compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.common_loading)).assertCountEquals(2)
        compose.runOnIdle { state.value = page() }
        compose.onAllNodesWithText(compose.activity.getString(R.string.common_nothing_available)).assertCountEquals(2)
        compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.common_loading)).assertCountEquals(0)
    }
    @Test fun poolsStillBeingReadForTheFirstTimeAreNotSaidToBeMissing() {
        val state = mutableStateOf(page(pricesKnown = false).copy(poolsPending = true)); showExplore(state)
        fun loading(cards: Int) = compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.common_loading)).assertCountEquals(cards)
        loading(2); node(R.string.common_nothing_available).assertDoesNotExist(); node(R.string.tx_outcome_quote_unavailable).assertDoesNotExist()
        compose.runOnIdle { state.value = page(listOf("1" to asset("xor"))).copy(poolsPending = true) }
        loading(1); compose.onNodeWithText("Token XOR").assertIsDisplayed(); node(R.string.common_nothing_available).assertDoesNotExist()
        compose.runOnIdle { state.value = page(pricesKnown = false) }
        loading(0); compose.onAllNodesWithText(compose.activity.getString(R.string.common_nothing_available)).assertCountEquals(2)
    }
    @Test fun creatingAPoolHasAVisibleNamedAction() {
        showExplore(mutableStateOf(page()))
        node(R.string.explore_create_pool).performScrollTo().assertIsDisplayed().assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(listOf("create"), events) }
    }
    @Test fun assetRowsKeepTheirTokenIdentityAfterReordering() {
        val state = mutableStateOf(page(listOf("1" to asset("xor"), "2" to asset("val")))); showExplore(state)
        compose.onNodeWithText("Token VAL").performClick()
        compose.runOnIdle { state.value = page(listOf("1" to asset("val"), "2" to asset("xor"))) }
        compose.onNodeWithText("Token XOR").performClick()
        compose.runOnIdle { assertEquals(listOf("asset:val", "asset:xor"), events) }
    }
    @Test fun aMissingPriceIsSaidOnlyOnceLoadingIsOver() {
        val state = mutableStateOf(ExplorePageState()); showExplore(state)
        node(R.string.tx_outcome_quote_unavailable).assertDoesNotExist()
        compose.runOnIdle { state.value = page(listOf("" to asset("xor")), pricesKnown = false) }
        node(R.string.tx_outcome_quote_unavailable).assertIsDisplayed()
        compose.runOnIdle { state.value = page(listOf("1" to asset("xor"))) }
        node(R.string.tx_outcome_quote_unavailable).assertDoesNotExist()
    }
    @Test fun predictionMarketsIsALabelledRowOnlyWhileItIsAvailable() {
        val visible = mutableStateOf(true); showExplore(mutableStateOf(page()), visible)
        node(R.string.polkamarkt_title).assertExists()
        node(R.string.wallet_market_market_title).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("markets"), events); visible.value = false }
        node(R.string.wallet_market_market_title).assertDoesNotExist()
    }
    @Test fun compactPoolListPreservesAmountsFiatRewardsAndPairRouting() {
        val first = PoolsListItemState("", "", "XOR", "VAL", "2 XOR - 4 VAL", "$12", "+3%", "xor" to "val", listOf("", ""))
        val state = mutableStateOf(PoolsListState(listOf(first, first.copy(poolToken2Symbol = "ETH", poolAmounts = "3 XOR - 6 ETH", fiat = "$24", tokenIds = "xor" to "eth"))))
        show { Column { PoolsList(state.value) { events += "${it.first}:${it.second}" } } }
        compose.onNodeWithText("$12").assertExists(); compose.onNodeWithText("$24").assertExists()
        // Each pooled amount is kept whole on the row (no-break spaces inside it).
        compose.onNodeWithText("3\u00A0XOR - 6\u00A0ETH").performClick()
        compose.runOnIdle { assertEquals(listOf("xor:eth"), events); state.value = PoolsListState(emptyList()) }
        compose.onNodeWithText("2\u00A0XOR - 4\u00A0VAL").assertDoesNotExist()
    }
    private fun claim() = ClaimScreenState(Triple("xor", "val", "pswap"), "", "2.000000000000000001 PSWAP", "$4.00", "0.007 XOR", true, false, false)
    private fun showClaim(state: State<ClaimScreenState>) = show {
        Column(Modifier.verticalScroll(rememberScrollState())) { ClaimDemeterScreen(state.value) { events += "claim" } }
    }
    @Test fun claimShowsExactRewardAndFeeAndWaitsForExplicitConfirmation() {
        showClaim(mutableStateOf(claim()))
        compose.onNodeWithText("2.000000000000000001 PSWAP").assertExists()
        compose.onNodeWithText("$4.00").assertExists(); compose.onNodeWithText("0.007 XOR").assertExists()
        compose.runOnIdle { assertTrue(events.isEmpty()) }
        node(R.string.common_claim).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("claim"), events) }
    }
    @Test fun claimHonorsChangedReadinessAndReadOnlyAccount() {
        val state = mutableStateOf(claim().copy(isButtonActive = false)); showClaim(state)
        node(R.string.common_claim).performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { state.value = claim(); readOnly.value = true }
        node(R.string.common_claim).assertIsNotEnabled()
    }
    @Test fun claimLoadingRemovesThePreviousConfirmationAction() {
        val state = mutableStateOf(claim()); showClaim(state)
        compose.runOnIdle { state.value = state.value.copy(isLoading = true) }
        node(R.string.common_claim).assertDoesNotExist()
        compose.onNodeWithText("2.000000000000000001 PSWAP").assertDoesNotExist()
    }
    @Test fun editWalletCardsRoutesTheIndexWithinTheCorrectSection() {
        val state = EditCardsHubScreenState(
            listOf(HubCardState("assets", HubCardVisibility.VISIBLE_AND_ENABLED, R.string.common_currencies), HubCardState("pools", HubCardVisibility.VISIBLE_AND_ENABLED, R.string.discovery_polkaswap_pools)),
            listOf(HubCardState("farms", HubCardVisibility.NOT_VISIBLE_ENABLED, R.string.explore_demeter_title)))
        show { EditCardsHubScreen(state, rememberScrollState(), { events += "enabled:$it" }, { events += "disabled:$it" }) }
        node(R.string.discovery_polkaswap_pools).performScrollTo().performClick()
        node(R.string.explore_demeter_title).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("enabled:1", "disabled:0"), events) }
    }
    @Test fun fixedWalletCardsCannotBeToggled() {
        val state = EditCardsHubScreenState(
            listOf(HubCardState("assets", HubCardVisibility.VISIBLE_AND_DISABLED, R.string.common_currencies)),
            listOf(HubCardState("farms", HubCardVisibility.NOT_VISIBLE_DISABLED, R.string.explore_demeter_title)))
        show { EditCardsHubScreen(state, rememberScrollState(), { events += "enabled:$it" }, { events += "disabled:$it" }) }
        node(R.string.common_currencies).performScrollTo().assertIsNotEnabled()
        node(R.string.explore_demeter_title).performScrollTo().assertIsNotEnabled()
    }
    @Test fun emptyWalletCardSectionsDisappearAfterAnUpdate() {
        val state = mutableStateOf(EditCardsHubScreenState(listOf(HubCardState("assets", HubCardVisibility.VISIBLE_AND_ENABLED, R.string.common_currencies)), emptyList()))
        show { EditCardsHubScreen(state.value, rememberScrollState(), {}, {}) }
        compose.onNodeWithText(compose.activity.getString(R.string.common_disabled).uppercase()).assertDoesNotExist()
        compose.runOnIdle { state.value = EditCardsHubScreenState(emptyList(), emptyList()) }
        node(R.string.common_currencies).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.common_enabled).uppercase()).assertDoesNotExist()
    }
}
