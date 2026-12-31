@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.portfolio

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.*
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.theOnlyRoute
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.presentation.compose.neon.safemode.AccountReadOnlyTags
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common_wallet.presentation.compose.states.CardsState
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedChart
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PinnedTilt
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.*
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.*
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal

/** Real navigation destinations, UI actions and effects, with inert view-model boundaries. */
@RunWith(AndroidJUnit4::class)
class PortfolioHostFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val now = 1_800_000_000_000L
    private val xor = PortfolioToken(AssetHolder.XOR_ASSET_ID, "XOR", "SORA", null, 18, 2.0, 0.05)
    private val valToken = PortfolioToken(PortfolioSlots.VAL_ID, "VAL", "Validator", null, 18, 1.0, -0.03)
    private val unpriced = PortfolioToken("unpriced", "UNKNOWN", "Unpriced token", null, 18, null, null)
    private val precise = BigDecimal("12.34567890123456789")
    private val source = PortfolioHolding("main", WalletNetworkId.SORA2, xor, BigDecimal("20"), precise, false, "main-sora2")
    private val secondary = PortfolioHolding("savings", WalletNetworkId.MINAMOTO, xor, BigDecimal("30"), BigDecimal("25"), false, "savings-minamoto")
    private val testnet = PortfolioHolding("main", WalletNetworkId.TAIRA, xor, BigDecimal("1000"), BigDecimal("1000"), false, "main-taira", false)

    private fun model(
        scope: PortfolioScope = PortfolioScope.ALL,
        holdings: List<PortfolioHolding> = listOf(source, secondary, testnet,
            source.copy(token = valToken, total = BigDecimal("4")),
            source.copy(token = unpriced), source.copy(token = valToken.copy(id = "hidden", symbol = "HIDDEN"), hidden = true)),
        expanded: Boolean = true,
        selectedId: String = "main",
    ): PortfolioModel {
        val wallets = listOf(PortfolioWallet("main", "Main wallet", selectedId == "main"),
            PortfolioWallet("savings", "Savings wallet", selectedId == "savings"))
        val snapshot = PortfolioSnapshot(wallets, holdings,
            wallets.associate { it.id to WalletSync(now, live = it.selected) }, true,
            wallets.associate { wallet -> wallet.id to WalletNetworkId.entries.associateWith { "${wallet.id}-${it.wireId}" } }, "$")
        val ids = PortfolioCalculator.scopeWalletIds(snapshot, scope)
        val groups = PortfolioCalculator.groups(snapshot, ids, PortfolioLens.TOKENS)
        val fan = PortfolioCalculator.fan(groups)
        val networkFan = PortfolioCalculator.fan(PortfolioCalculator.groups(snapshot, ids, PortfolioLens.NETWORKS))
        return PortfolioModel(snapshot, false, now, scope, ids,
            PortfolioCalculator.scopeTotals(snapshot, ids), PortfolioCalculator.worstFreshness(snapshot, ids, now), groups,
            fan, PortfolioRings.of(groups, fan, networkFan), networkFan,
            PortfolioSlots.assign(null, networkFan.mapNotNull { it.key }, PortfolioSlots.seed(PortfolioLens.NETWORKS)), groups.mapIndexed { index, group -> group.key to index }.toMap(),
            mapOf("main" to 0, "savings" to 1), PortfolioCalculator.walletSummaries(snapshot, now),
            PortfolioCalculator.scopeTotals(snapshot, wallets.map { it.id }), PortfolioCalculator.worstFreshness(snapshot, wallets.map { it.id }, now),
            null, if (expanded) groups.map { it.key }.toSet() else emptySet(), false)
    }

    private val current = MutableStateFlow<PortfolioModel?>(model(scope = PortfolioScope.SELECTED))
    private val sheets = MutableStateFlow<PortfolioSheet?>(null)
    private val busy = MutableStateFlow(false)
    private val effects = Channel<PortfolioEffect>(Channel.UNLIMITED)
    private val sora = MutableStateFlow<Sora2PortfolioBalance?>(Sora2PortfolioBalance("main", "20"))
    private val balances = MutableStateFlow(listOf(balance()))
    private val send = MutableStateFlow(NexusSendUiState())
    private val readOnly = mutableStateOf(false)
    private var choices = emptyList<WalletNetworkChoice>()
    private lateinit var nav: NavHostController
    // The home and token routes both collect a market chart, even when no prices are available.
    private val noMarket = object : RangedChart<TokenMarket> {
        override val stats = flowOf<RangedStats<TokenMarket>?>(null)
        override fun choose(range: StatsRange) = Unit
    }
    private val portfolio = mockk<PortfolioViewModel>(relaxed = true) {
        every { chart } returns MutableStateFlow<RangedStats<StatsSeries>?>(null)
        every { tokenChart(any()) } returns noMarket
        every { model } returns current
        every { sheet } returns sheets
        every { this@mockk.busy } returns this@PortfolioHostFlowTest.busy
        every { pinnedTilt } returns MutableStateFlow<PinnedTilt?>(null)
        every { this@mockk.effects } returns this@PortfolioHostFlowTest.effects.receiveAsFlow()
        every { openSheet(any()) } answers { sheets.value = firstArg() }
        every { closeSheet() } answers { sheets.value = null }
    }
    private val claim = MutableStateFlow(false)
    private val hub = mockk<CardsHubViewModel>(relaxed = true) {
        every { claimPending } returns claim
        every { nexusPortfolio } returns balances
        every { sora2Portfolio } returns sora
        every { nexusSend } returns send
        every { isCurrentSora2Wallet(any()) } answers { firstArg<String>() == sora.value?.address }
        every { networkChoices(any()) } answers { choices }
        every { isCurrentNexusBalance(any()) } answers {
            val row = firstArg<NexusPortfolioBalance>()
            row.walletId == sora.value?.address && row in balances.value
        }
    }
    private fun balance(wallet: String = "main", network: WalletNetworkId = WalletNetworkId.MINAMOTO,
                        address: String = "main-minamoto", available: Boolean = true) = NexusPortfolioBalance(
        wallet, network, network.wireId, network == WalletNetworkId.TAIRA, address, "30", "xor#sora",
        "https://explorer.example.test", available, emptyList(), emptyList(), null, null,
    )
    private fun choose(vararg ids: WalletNetworkId) {
        choices = WalletNetworkChoices.make(WalletNetworkAction.SEND,
            ids.associateWith { if (it == WalletNetworkId.SORA2) "main-sora2" else "main-${it.wireId}" },
            emptyMap(), { true }, directory = WalletNetworkDirectory { true })
    }
    private fun show(startToken: String? = null, cards: CardsState = CardsState("main", curAccount = "main")) {
        compose.setContent {
            val soraValue by sora.collectAsState()
            val nexus by balances.collectAsState()
            SoraAppTheme {
                CompositionLocalProvider(LocalSelectedAccountReadOnly provides readOnly.value) {
                    nav = rememberNavController()
                    NavHost(nav, startDestination = theOnlyRoute) {
                        composable(theOnlyRoute) {
                            PortfolioHomeHost(rememberScrollState(), nav, portfolio, hub,
                                cards, soraValue, nexus)
                        }
                        composable(PortfolioRoutes.TOKEN, PortfolioRoutes.tokenArguments) { entry ->
                            PortfolioWhereItLivesHost(entry.arguments?.getString(PortfolioRoutes.TOKEN_ARG).orEmpty(),
                                nav, portfolio, hub, entry.arguments?.getString(PortfolioRoutes.HOLDING_ARG))
                        }
                        // The network pages themselves are NexusXorPagesTest's; here only which one opens.
                        for (route in listOf(NexusRoutes.ASSET, NexusRoutes.RECEIVE)) {
                            composable(route) { entry ->
                                androidx.compose.material.Text("$route:${entry.arguments?.getString(NexusRoutes.NETWORK_ARG)}")
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        if (startToken != null) compose.runOnIdle { nav.navigate(PortfolioRoutes.token(startToken)) }
        compose.waitForIdle()
    }
    private fun click(id: Int) = compose.onAllNodesWithText(compose.activity.getString(id)).onFirst().performScrollTo().performClick()
    private fun emit(effect: PortfolioEffect) {
        compose.runOnIdle { assertTrue(effects.trySend(effect).isSuccess) }
        compose.waitForIdle()
    }
    private fun request(wallet: String = "main", network: WalletNetworkId = WalletNetworkId.MINAMOTO,
                        address: String = "main-minamoto", recipient: String? = "destination", amount: String? = "1.25") =
        PortfolioEffect.OpenNexusSend(wallet, network, address, recipient, amount)

    @Test fun beforeTheFirstModelNothingSpinsAndTheCardsAreStillThere() {
        current.value = null
        show(cards = CardsState("main", curAccount = "Main wallet", cards = listOf(jp.co.soramitsu.common_wallet.presentation.compose.states.ReferralState)))
        compose.onNodeWithText(compose.activity.getString(R.string.referral_start_inviting)).performScrollTo().assertExists()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo))
            .assertCountEquals(0)
    }
    // A claim known on this phone is an entry on the home, there while it is pending; nothing
    // about it opens by itself (update rule of 2026-11-09).
    @Test fun aKnownClaimIsAnEntryOnTheHomeThatOpensOnlyWhenTapped() {
        show()
        val entry = jp.co.soramitsu.feature_wallet_impl.presentation.claim.ClaimEntryTags.ENTRY
        compose.onAllNodes(androidx.compose.ui.test.hasTestTag(entry)).assertCountEquals(0)
        // The check after the PIN finds one while the home is open: the entry appears.
        claim.value = true
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasTestTag(entry)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.common_claim)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.portfolio_claim_body)).assertIsDisplayed()
        compose.runOnIdle { verify(exactly = 0) { hub.onClaimClick() } }
        compose.onNode(androidx.compose.ui.test.hasTestTag(entry)).performClick()
        compose.runOnIdle { verify(exactly = 1) { hub.onClaimClick() } }
        // The claim is done: the entry is gone and the home stays.
        claim.value = false
        compose.waitForIdle()
        compose.onAllNodes(androidx.compose.ui.test.hasTestTag(entry)).assertCountEquals(0)
        compose.onNodeWithText(compose.activity.getString(R.string.common_send)).assertExists()
    }
    @Test fun hubCardsListPoolsBeforeBannersAndRouteTheirTaps() {
        val pool = jp.co.soramitsu.common_wallet.presentation.compose.states.PoolsListItemState(
            "", "", "XOR", "VAL", "2 XOR - 5 VAL", "$14.00", "+1%", "xor" to "val", emptyList())
        val cards = listOf(
            jp.co.soramitsu.common_wallet.presentation.compose.states.ReferralState,
            jp.co.soramitsu.common_wallet.presentation.compose.states.BackupWalletState,
            jp.co.soramitsu.common_wallet.presentation.compose.states.TitledAmountCardState(
                "$14.00", jp.co.soramitsu.common.domain.CardHubType.POOLS.userName,
                jp.co.soramitsu.common_wallet.presentation.compose.states.FavoritePoolsCardState(
                    jp.co.soramitsu.common_wallet.presentation.compose.states.PoolsListState(listOf(pool))),
                onCollapseClick = {}, loading = false),
        )
        show(cards = CardsState("main", curAccount = "main", cards = cards))
        compose.onNodeWithText("2\u00A0XOR - 5\u00A0VAL").performScrollTo().performClick()
        click(R.string.referral_start_inviting); click(R.string.backup_now); click(R.string.edit_view)
        compose.runOnIdle {
            verify(exactly = 1) { hub.onPoolClick("xor" to "val"); hub.onStartReferral(); hub.onBackupBannerClick(); hub.onEditViewClick() }
        }
    }
    // Send asks nothing first: its form has the networks on top, whatever the wallet has.
    @Test fun sendOpensItsFormAtOnceWhateverNetworksTheWalletHas() {
        show()
        for (networks in listOf(arrayOf(WalletNetworkId.SORA2), arrayOf(WalletNetworkId.SORA2, WalletNetworkId.TAIRA), arrayOf(WalletNetworkId.MINAMOTO))) {
            choose(*networks); click(R.string.common_send)
            for (network in networks) compose.onNodeWithTag("NetworkChoice${network.wireId}").assertDoesNotExist()
        }
        compose.runOnIdle { verify(exactly = 3) { portfolio.onQuickSend() }; verify(exactly = 0) { hub.openNexusSend(any()) } }
    }
    @Test fun noNetworkChoicesUsesDashboardReceive() {
        show(); click(R.string.common_receive)
        compose.runOnIdle { verify(exactly = 1) { portfolio.onQuickReceive() } }
    }
    @Test fun selectedQuickActionsWaitForTheDisplayedWalletBeforeUsingTheSora2Fallback() {
        sora.value = Sora2PortfolioBalance("savings", "0")
        show()
        click(R.string.common_send)
        click(R.string.common_receive)
        compose.runOnIdle {
            verify(exactly = 0) { hub.networkChoices(any()) }
            verify(exactly = 0) { portfolio.onQuickSend(); portfolio.onQuickReceive() }
            sora.value = Sora2PortfolioBalance("main", "20")
        }
        click(R.string.common_send)
        click(R.string.common_receive)
        compose.runOnIdle { verify(exactly = 1) { portfolio.onQuickSend(); portfolio.onQuickReceive() } }
    }
    @Test fun selectedQuickActionsCannotOpenWhileAnotherWalletIsBeingSelected() {
        busy.value = true
        show()
        click(R.string.common_send)
        click(R.string.common_receive)
        compose.runOnIdle {
            verify(exactly = 0) { hub.networkChoices(any()) }
            verify(exactly = 0) { portfolio.onQuickSend(); portfolio.onQuickReceive() }
        }
    }
    @Test fun singleNexusReceiveOpensThatNetworksReceivePage() {
        choose(WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.onNodeWithText("${NexusRoutes.RECEIVE}:minamoto").assertIsDisplayed()
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) } }
    }
    @Test fun multiNetworkPickerSoraChoiceReturnsToDashboard() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.onNodeWithTag("NetworkChoicesora2").performClick()
        compose.runOnIdle { verify(exactly = 1) { portfolio.openSora2Action(WalletAction.RECEIVE) } }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
    }
    @Test fun multiNetworkPickerNexusChoiceSelectsExactNetwork() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.onNodeWithTag("NetworkChoiceminamoto").performClick()
        compose.onNodeWithText("${NexusRoutes.RECEIVE}:minamoto").assertIsDisplayed()
    }
    @Test fun allWalletScopeKeepsWalletChoiceBeforeNetworkChoice() {
        current.value = model(scope = PortfolioScope.ALL); choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO)
        show(); click(R.string.common_send); click(R.string.common_receive)
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
        compose.runOnIdle { verify { portfolio.onQuickSend(); portfolio.onQuickReceive() }; verify(exactly = 0) { hub.networkChoices(any()) } }
    }
    @Test fun staleNetworkChoiceCannotReceiveForAChangedWallet() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.runOnIdle { sora.value = Sora2PortfolioBalance("savings", "0"); balances.value = listOf(balance("savings", address = "savings-minamoto")) }
        compose.waitForIdle()
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
        compose.runOnIdle { assertEquals(theOnlyRoute, nav.currentDestination?.route) }
    }
    @Test fun removedNetworkChoiceCannotStartReceive() {
        choose(WalletNetworkId.MINAMOTO); balances.value = emptyList(); show(); click(R.string.common_receive)
        compose.runOnIdle { assertEquals(theOnlyRoute, nav.currentDestination?.route) }
    }
    @Test fun changingSelectedScopeUpdatesRememberedQuickAction() {
        choose(WalletNetworkId.MINAMOTO); show()
        compose.runOnIdle { current.value = model(scope = PortfolioScope.ALL) }
        click(R.string.common_receive)
        compose.runOnIdle { verify(exactly = 1) { portfolio.onQuickReceive() }; assertEquals(theOnlyRoute, nav.currentDestination?.route) }
    }
    @Test fun selectedAccountReadOnlyNoticeOpensRepair() {
        readOnly.value = true; show()
        compose.onNodeWithTag(AccountReadOnlyTags.REPAIR).performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { hub.onBackupBannerClick() } }
    }
    @Test fun repairingSelectedAccountRemovesNoticeFromSameHost() {
        readOnly.value = true; show(); compose.onNodeWithTag(AccountReadOnlyTags.NOTICE).assertExists()
        compose.runOnIdle { readOnly.value = false }; compose.onNodeWithTag(AccountReadOnlyTags.NOTICE).assertDoesNotExist()
    }
    @Test fun locationEffectNavigatesAndBackReturnsToHome() {
        show(); emit(PortfolioEffect.OpenWhereItLives(xor.id))
        compose.runOnIdle { assertEquals(xor.id, nav.currentBackStackEntry?.arguments?.getString(PortfolioRoutes.TOKEN_ARG)) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_back)).performClick()
        compose.runOnIdle { assertEquals(theOnlyRoute, nav.currentDestination?.route) }
    }
    @Test fun repeatedLocationEffectDoesNotDuplicateDestination() {
        show(); emit(PortfolioEffect.OpenWhereItLives(xor.id)); emit(PortfolioEffect.OpenWhereItLives(xor.id))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_back)).performClick()
        compose.runOnIdle { assertEquals(theOnlyRoute, nav.currentDestination?.route) }
    }
    /** The rows of every network the wallet has in this class's model. */
    private fun everyNetworkRow() = listOf(balance(), balance(network = WalletNetworkId.TAIRA, address = "main-taira"))
    @Test fun afterPickingAWalletSendOpensItsFormOnceTheHomeShowsThatWallet() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show()
        emit(PortfolioEffect.ContinueAction(WalletAction.SEND, "savings"))
        compose.runOnIdle { verify(exactly = 0) { portfolio.openSora2Action(any()) }; sora.value = Sora2PortfolioBalance("savings", "0") }
        compose.waitForIdle()
        compose.runOnIdle { verify(exactly = 1) { portfolio.openSora2Action(WalletAction.SEND) }; verify(exactly = 0) { hub.openNexusSend(any()) } }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
    }
    @Test fun afterPickingAWalletWithOnlySora2ItsOwnFlowOpens() {
        choose(WalletNetworkId.SORA2); balances.value = everyNetworkRow(); show()
        emit(PortfolioEffect.ContinueAction(WalletAction.RECEIVE, "main"))
        compose.runOnIdle { verify(exactly = 1) { portfolio.openSora2Action(WalletAction.RECEIVE) } }
    }
    @Test fun afterPickingAWalletTheChoiceWaitsForAllItsNetworks() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); balances.value = listOf(balance()); show()
        emit(PortfolioEffect.ContinueAction(WalletAction.RECEIVE, "main"))
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
        compose.runOnIdle {
            verify(exactly = 0) { portfolio.openSora2Action(any()) }
            balances.value = everyNetworkRow()
        }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertExists()
        // The choice can still be visible for a frame after the active account changes.
        every { hub.isCurrentSora2Wallet("main") } returns false
        compose.onNodeWithTag("NetworkChoicesora2").performClick()
        compose.runOnIdle { verify(exactly = 0) { portfolio.openSora2Action(any()) } }
    }
    @Test fun aTimedOutWalletChoiceCannotOpenSendForAnotherAccount() {
        choose(WalletNetworkId.SORA2)
        sora.value = Sora2PortfolioBalance("savings", "0")
        balances.value = emptyList()
        show()
        emit(PortfolioEffect.ContinueAction(WalletAction.SEND, "main"))
        // The next event is handled once the pending wallet choice has finished.
        emit(PortfolioEffect.OpenWhereItLives(xor.id))
        compose.mainClock.advanceTimeBy(16_000L)
        val back = compose.activity.getString(R.string.common_back)
        compose.waitUntil(timeoutMillis = 35_000L) {
            compose.onAllNodesWithContentDescription(back).fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle {
            verify(exactly = 0) { portfolio.openSora2Action(any()) }
            verify(exactly = 0) { hub.networkChoices(any()) }
        }
    }
    @Test fun aWalletThatChangedBeforeNetworkChoiceCannotOpenReceive() {
        choose(WalletNetworkId.SORA2)
        balances.value = everyNetworkRow()
        every { hub.isCurrentSora2Wallet("main") } returns false
        show()
        emit(PortfolioEffect.ContinueAction(WalletAction.RECEIVE, "main"))
        emit(PortfolioEffect.OpenWhereItLives(xor.id))
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_back)).assertExists()
        compose.runOnIdle { verify(exactly = 0) { portfolio.openSora2Action(any()) } }
    }
    @Test fun aNetworkPageEffectOpensItOnceTheHomeShowsThatWallet() {
        balances.value = emptyList(); show()
        emit(PortfolioEffect.OpenNexusPage("main", WalletNetworkId.MINAMOTO, "main-minamoto"))
        compose.runOnIdle { assertEquals(theOnlyRoute, nav.currentDestination?.route); balances.value = listOf(balance()) }
        compose.onNodeWithText("${NexusRoutes.ASSET}:minamoto").assertIsDisplayed()
    }
    @Test fun sendEffectFillsExactRecipientAndAmountAfterOpeningCurrentBalance() {
        show(); emit(request())
        compose.runOnIdle { verifyOrder { hub.openNexusSend(balances.value.single()); hub.setNexusRecipient("destination"); hub.setNexusAmount("1.25") } }
    }
    @Test fun sendEffectWithoutPrefillLeavesDraftValuesToHub() {
        show(); emit(request(recipient = null, amount = null))
        compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(any()) }; verify(exactly = 0) { hub.setNexusRecipient(any()); hub.setNexusAmount(any()) } }
    }
    @Test fun sendEffectWaitsForSelectedWalletBalance() {
        balances.value = emptyList(); show(); emit(request())
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) }; balances.value = listOf(balance()) }
        compose.waitForIdle(); compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(balance()) } }
    }
    @Test fun sendEffectRejectsOtherNetworkUntilMatchingRowAppears() {
        balances.value = listOf(balance(network = WalletNetworkId.TAIRA)); show(); emit(request())
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) }; balances.value = listOf(balance()) }
        compose.waitForIdle(); compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(balance()) } }
    }
    @Test fun sendEffectRejectsMismatchedAddressUntilMatchingRowAppears() {
        balances.value = listOf(balance(address = "old-address")); show(); emit(request())
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) }; balances.value = listOf(balance()) }
        compose.waitForIdle(); compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(balance()) } }
    }
    @Test fun sendEffectWaitsForNetworkToBecomeSendable() {
        balances.value = listOf(balance(available = false)); show(); emit(request())
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) }; balances.value = listOf(balance()) }
        compose.waitForIdle(); compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(balance()) } }
    }
    @Test fun sendEffectWaitsForWalletSelectionEvenWhenRowAlreadyExists() {
        sora.value = Sora2PortfolioBalance("savings", "0"); show(); emit(request())
        compose.runOnIdle { verify(exactly = 0) { hub.openNexusSend(any()) }; sora.value = Sora2PortfolioBalance("main", "20") }
        compose.waitForIdle(); compose.runOnIdle { verify(exactly = 1) { hub.openNexusSend(balance()) } }
    }
    @Test fun offscreenHomeDoesNotConsumeSecondLocationEffect() {
        show(); emit(PortfolioEffect.OpenWhereItLives(xor.id)); emit(PortfolioEffect.OpenWhereItLives(valToken.id))
        compose.runOnIdle { assertEquals(valToken.id, nav.currentBackStackEntry?.arguments?.getString(PortfolioRoutes.TOKEN_ARG)) }
    }
    @Test fun aTappedHoldingOpensThePageOnThatHolding() {
        current.value = model(holdings = listOf(source, secondary))
        show()
        // The savings holding is the larger, so the page would open on it if the tap were lost.
        compose.onAllNodesWithText("Main wallet").onFirst().performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(xor.id, nav.currentBackStackEntry?.arguments?.getString(PortfolioRoutes.TOKEN_ARG))
            assertEquals(source.key, nav.currentBackStackEntry?.arguments?.getString(PortfolioRoutes.HOLDING_ARG))
        }
        click(R.string.portfolio_asset_details)
        compose.runOnIdle { verify(exactly = 1) { portfolio.openAssetDetails(source.key) } }
    }
    @Test fun whereItLivesAssetRowOpensExactHolding() {
        show(xor.id)
        compose.onNode(hasText("SORA2") and hasText("Main wallet") and hasClickAction()).performScrollTo().performClick()
        click(R.string.portfolio_asset_details)
        compose.runOnIdle { verify(exactly = 1) { portfolio.openAssetDetails(source.key) } }
    }
    @Test fun whereItLivesHoldingActionsReachTheViewModel() {
        show(xor.id)
        click(R.string.common_send); click(R.string.portfolio_move); click(R.string.portfolio_swap_on_polkaswap)
        compose.runOnIdle {
            verify(exactly = 1) { portfolio.send(source.key) }
            verify { portfolio.openSheet(PortfolioSheet.Move(source.key)); portfolio.openSheet(PortfolioSheet.Swap(source.key)) }
        }
    }
    @Test fun aRowWithSeveralHoldingsOpensUnderItself() {
        current.value = model(scope = PortfolioScope.ALL); show()
        compose.onNodeWithText("SORA").performScrollTo().performClick()
        compose.runOnIdle { verify(exactly = 1) { portfolio.toggleRow(xor.id) } }
    }
    @Test fun walletSheetCallsSelectedWalletAndManageActions() {
        sheets.value = PortfolioSheet.Wallets; show()
        compose.onNodeWithText("Savings wallet").performClick()
        click(R.string.portfolio_manage_wallets); click(R.string.portfolio_manage_assets)
        compose.runOnIdle { verify { portfolio.selectWallet("savings"); portfolio.manageWallets(); portfolio.manageAssets() } }
    }
    @Test fun syncSheetRefreshesAllWallets() {
        sheets.value = PortfolioSheet.Sync; show(); click(R.string.portfolio_refresh_all)
        compose.runOnIdle { verify(exactly = 1) { portfolio.refreshAll() } }
    }
    @Test fun countingSheetOpensAssetManagement() {
        sheets.value = PortfolioSheet.HowWeCount; show(); click(R.string.portfolio_manage_hidden)
        compose.runOnIdle { verify(exactly = 1) { portfolio.manageAssets() } }
    }
    @Test fun reopenedPickerUsesReplacementWalletChoices() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.runOnIdle {
            sora.value = Sora2PortfolioBalance("savings", "0")
            current.value = model(scope = PortfolioScope.SELECTED, selectedId = "savings")
            balances.value = listOf(balance("savings", address = "savings-minamoto"))
            choices = WalletNetworkChoices.make(WalletNetworkAction.RECEIVE,
                mapOf(WalletNetworkId.SORA2 to "savings-sora2", WalletNetworkId.MINAMOTO to "savings-minamoto"),
                emptyMap(), { true }, directory = WalletNetworkDirectory { true })
        }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
        click(R.string.common_receive)
        compose.onNodeWithTag("NetworkChoiceminamoto").performClick()
        compose.onNodeWithText("${NexusRoutes.RECEIVE}:minamoto").assertIsDisplayed()
    }
    @Test fun returningToOriginalWalletDoesNotResurrectClosedPicker() {
        choose(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO); show(); click(R.string.common_receive)
        compose.runOnIdle { sora.value = Sora2PortfolioBalance("savings", "0") }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
        compose.runOnIdle { sora.value = Sora2PortfolioBalance("main", "20") }
        compose.onNodeWithTag("NetworkChoiceminamoto").assertDoesNotExist()
    }

}
