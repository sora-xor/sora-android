package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import java.math.BigDecimal
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.base.theOnlyRoute
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkChoices
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.neon.safemode.AccountReadOnlyNotice
import jp.co.soramitsu.common.presentation.compose.neon.safemode.LocalSelectedAccountReadOnly
import jp.co.soramitsu.common.util.OnFirstFrameDrawn
import jp.co.soramitsu.common.util.UnlockJourneyTrace
import jp.co.soramitsu.common_wallet.presentation.compose.states.CardsState
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.presentation.claim.ClaimEntry
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioEffect
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioHomeActions
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioHubScreen
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioRoutes
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioSheet
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioSheetActions
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioViewModel
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioWhereItLivesRoute
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.WalletAction
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.WhereItLivesActions
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The Wallet tab's home with the Portfolio view on (portfolio-view SPEC §2). The dashboard
 * ([PortfolioViewModel]) only reads balances and picks parameters; everything that acts goes
 * through the home's own view model and routers, as with the Portfolio view off.
 */
@Composable
internal fun PortfolioHomeHost(
    scrollState: ScrollState,
    navController: NavHostController,
    portfolio: PortfolioViewModel,
    hub: CardsHubViewModel,
    state: CardsState,
    sora2Portfolio: Sora2PortfolioBalance?,
    nexusPortfolio: List<NexusPortfolioBalance>,
) {
    val model by portfolio.model.collectAsStateWithLifecycle()
    val sheet by portfolio.sheet.collectAsStateWithLifecycle()
    val busy by portfolio.busy.collectAsStateWithLifecycle()
    val pinned by portfolio.pinnedTilt.collectAsStateWithLifecycle()
    val chart by portfolio.chart.collectAsStateWithLifecycle()
    val inFront = navController.isCurrent(theOnlyRoute)
    if (model != null) OnFirstFrameDrawn(UnlockJourneyTrace::homeDrawn)
    // Receive asks which network only when the wallet has a real choice, as on the classic home.
    // All wallets first asks which wallet, then the same question for that wallet. Send asks
    // nothing: its form has the networks on top.
    val latestModel by rememberUpdatedState(model)
    val homeWalletId = sora2Portfolio?.address
    var networkPick by remember(homeWalletId) { mutableStateOf(false) }
    val openReceive: (WalletNetworkChoice) -> Unit = remember(portfolio, hub, navController, homeWalletId) {
        open@{ choice ->
            if (portfolio.busy.value || homeWalletId == null || !hub.isCurrentSora2Wallet(homeWalletId)) return@open
            if (choice.id == WalletNetworkId.SORA2) {
                portfolio.openSora2Action(WalletAction.RECEIVE)
            } else {
                hub.nexusPortfolio.value.firstOrNull {
                    it.networkId == choice.id && it.address == choice.address && hub.isCurrentNexusBalance(it)
                }?.let(navController::openNexusReceive)
            }
        }
    }
    val chooseReceive: () -> Boolean = remember(hub, openReceive, sora2Portfolio?.address) {
        {
            val choices = hub.networkChoices(WalletNetworkAction.RECEIVE)
            val only = WalletNetworkChoices.onlyChoice(choices)
            when {
                choices.isEmpty() || only?.id == WalletNetworkId.SORA2 -> false
                only != null -> {
                    openReceive(only)
                    true
                }
                else -> {
                    networkPick = true
                    true
                }
            }
        }
    }
    val startNetworkAction: (WalletNetworkAction) -> Unit = remember(portfolio, hub, chooseReceive, homeWalletId) {
        start@{ action ->
            val current = latestModel ?: return@start
            val latest = portfolio.model.value ?: return@start
            if (portfolio.busy.value || current.scope != latest.scope) return@start
            if (current.scope == PortfolioScope.SELECTED) {
                val walletId = current.selectedWallet?.id ?: return@start
                if (current.snapshot.saved || walletId != latest.selectedWallet?.id) return@start
                if (walletId != homeWalletId || !hub.isCurrentSora2Wallet(walletId)) return@start
                if (action == WalletNetworkAction.RECEIVE && chooseReceive()) return@start
            }
            if (action == WalletNetworkAction.SEND) portfolio.onQuickSend() else portfolio.onQuickReceive()
        }
    }
    PortfolioEffects(portfolio, hub, navController, sora2Portfolio?.address, chooseReceive)
    if (inFront && networkPick) {
        NetworkPickerSheet(
            choices = hub.networkChoices(WalletNetworkAction.RECEIVE),
            onPick = { choice ->
                networkPick = false
                openReceive(choice)
            },
            onClose = { networkPick = false },
            xorIcon = sora2Portfolio?.xorIcon,
        )
    }
    val homeActions = remember(portfolio, hub, navController, startNetworkAction) {
        HomeActions(portfolio, hub, navController, startNetworkAction)
    }
    val sheetActions = remember(portfolio) { SheetActions(portfolio) }
    val accountReadOnly = LocalSelectedAccountReadOnly.current
    val claimPending by hub.claimPending.collectAsStateWithLifecycle()
    // The read-only "Learn more" sheet is the banner's, not the home's: it covers the hero all the same.
    var learnMore by remember { mutableStateOf(false) }
    PortfolioHubScreen(
        scrollState = scrollState,
        model = model,
        sheet = sheet.takeIf { inFront },
        busy = busy,
        pinned = pinned,
        homeActions = homeActions,
        sheetActions = sheetActions,
        coveredByHost = inFront && (networkPick || learnMore),
        chart = chart,
        notices = {
            ReadOnlyHomeBanner(learnMore = learnMore, onLearnMore = { learnMore = it })
            if (accountReadOnly) {
                AccountReadOnlyNotice(
                    modifier = Modifier.padding(bottom = 16.dp),
                    onRepair = hub::onBackupBannerClick,
                )
            }
            // A claim known on this phone stays here as an entry; nothing opens on its own.
            if (claimPending) {
                ClaimEntry(onClick = hub::onClaimClick, modifier = Modifier.padding(bottom = 16.dp))
            }
        },
        secondaryCards = {
            PortfolioSecondaryCards(
                state = state,
                sora2Portfolio = sora2Portfolio,
                nexusPortfolio = nexusPortfolio,
                onPoolClick = hub::onPoolClick,
                onOpenFullCardClick = hub::onOpenFullCard,
                onReferralClick = hub::onStartReferral,
                onReferralClose = hub::onRemoveReferralCard,
                onBackupBannerClick = hub::onBackupBannerClick,
                onEdit = hub::onEditViewClick,
                onNexusOpen = navController::openNexusAsset,
                isNexusBalanceCurrent = hub::isCurrentNexusBalance,
                selectedWalletName = model?.takeIf { it.scope == PortfolioScope.ALL }?.selectedWallet?.name,
            )
        },
    )
}

/**
 * "Where it lives" for [tokenId], pushed inside the Wallet tab (portfolio-view SPEC §5). A Move
 * or Send on SORA Nexus or Taira opens the home's Send page ([FollowNexusSend]).
 */
@Composable
internal fun PortfolioWhereItLivesHost(
    tokenId: String,
    navController: NavHostController,
    portfolio: PortfolioViewModel,
    hub: CardsHubViewModel,
    holdingKey: String? = null,
) {
    PortfolioEffects(portfolio, hub, navController, homeWalletId = null, chooseReceive = { false })
    val model by portfolio.model.collectAsStateWithLifecycle()
    val sheet by portfolio.sheet.collectAsStateWithLifecycle()
    val busy by portfolio.busy.collectAsStateWithLifecycle()
    val pinned by portfolio.pinnedTilt.collectAsStateWithLifecycle()
    val chart = remember(portfolio, tokenId) { portfolio.tokenChart(tokenId) }
    val market by chart.stats.collectAsStateWithLifecycle(null)
    val inFront = navController.isCurrent(PortfolioRoutes.TOKEN)
    val actions = remember(portfolio, navController) { WhereActions(portfolio, navController) }
    val sheetActions = remember(portfolio) { SheetActions(portfolio) }
    PortfolioWhereItLivesRoute(
        model = model,
        tokenId = tokenId,
        sheet = sheet.takeIf { inFront },
        busy = busy,
        pinned = pinned,
        actions = actions,
        sheetActions = sheetActions,
        holdingKey = holdingKey,
        market = market,
        onRange = chart::choose,
    )
}

@Composable
private fun NavHostController.isCurrent(route: String): Boolean =
    currentBackStackEntryAsState().value?.destination?.route == route

/**
 * The dashboard's one-off events, handled by the destination in front (a destination that is
 * not in front is below STARTED, so only one of them collects).
 */
@Composable
private fun PortfolioEffects(
    portfolio: PortfolioViewModel,
    hub: CardsHubViewModel,
    navController: NavHostController,
    homeWalletId: String?,
    chooseReceive: () -> Boolean,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestChooseReceive by rememberUpdatedState(chooseReceive)
    val latestWalletId by rememberUpdatedState(homeWalletId)
    LaunchedEffect(portfolio, hub, navController, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            portfolio.effects.collect { effect ->
                when (effect) {
                    is PortfolioEffect.OpenWhereItLives ->
                        navController.navigate(PortfolioRoutes.token(effect.tokenId)) { launchSingleTop = true }

                    is PortfolioEffect.OpenNexusSend -> openNexusSend(context, hub, effect)

                    is PortfolioEffect.OpenNexusPage -> openNexusPage(context, hub, navController, effect)

                    is PortfolioEffect.ContinueAction -> if (effect.action == WalletAction.SEND) {
                        // Only for the home to have switched to this wallet: the form starts on one of
                        // its networks, and takes the others as they show.
                        val ready = withTimeoutOrNull(NEXUS_SEND_WAIT_MS) {
                            hub.sora2Portfolio.first { it?.address == effect.walletId }
                        }
                        if (ready == null || portfolio.busy.value || !hub.isCurrentSora2Wallet(effect.walletId)) {
                            Toast.makeText(context, R.string.balance_unavailable, Toast.LENGTH_SHORT).show()
                            return@collect
                        }
                        portfolio.openSora2Action(effect.action)
                    } else {
                        // The home's view model follows the selected account on its own, and its
                        // network rows for this wallet show after a moment, not always together.
                        // A wallet with no other network has nothing to wait for.
                        val networks = portfolio.model.value?.snapshot?.addresses
                            ?.get(effect.walletId).orEmpty().keys - WalletNetworkId.SORA2
                        val ready = withTimeoutOrNull(NEXUS_SEND_WAIT_MS) {
                            combine(hub.nexusPortfolio, snapshotFlow { latestWalletId }) { rows, walletId ->
                                walletId == effect.walletId && networks.all { network ->
                                    rows.any { it.walletId == walletId && it.networkId == network }
                                }
                            }.first { it }
                        }
                        if (ready != true || portfolio.busy.value || !hub.isCurrentSora2Wallet(effect.walletId)) {
                            Toast.makeText(context, R.string.balance_unavailable, Toast.LENGTH_SHORT).show()
                            return@collect
                        }
                        if (!latestChooseReceive()) portfolio.openSora2Action(effect.action)
                    }

                    is PortfolioEffect.Message -> {
                        val text = effect.argument?.let {
                            resources.getString(effect.text, it)
                        } ?: resources.getString(effect.text)
                        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

/**
 * Opens the home's Nexus send for the wallet the dashboard just selected. The home's view model
 * follows the selected account on its own, so this waits (briefly) until it shows that wallet's
 * row, then fills in what the dashboard picked. The Nexus send checks and signs as always.
 */
private suspend fun openNexusSend(context: Context, hub: CardsHubViewModel, effect: PortfolioEffect.OpenNexusSend) {
    val balance = withTimeoutOrNull(NEXUS_SEND_WAIT_MS) {
        combine(hub.nexusPortfolio, hub.sora2Portfolio) { balances, _ ->
            balances.firstOrNull {
                it.walletId == effect.walletId &&
                    it.networkId == effect.network &&
                    it.address == effect.address &&
                    it.sendAvailable &&
                    hub.isCurrentNexusBalance(it)
            }
        }.filterNotNull().first()
    }
    if (balance == null) {
        Toast.makeText(context, R.string.portfolio_nexus_send_unavailable, Toast.LENGTH_SHORT).show()
        return
    }
    hub.openNexusSend(balance)
    effect.recipient?.let(hub::setNexusRecipient)
    effect.amount?.let(hub::setNexusAmount)
}

/** Opens a network's XOR page once the home's view model shows the selected wallet's row. */
private suspend fun openNexusPage(
    context: Context,
    hub: CardsHubViewModel,
    navController: NavHostController,
    effect: PortfolioEffect.OpenNexusPage,
) {
    val balance = withTimeoutOrNull(NEXUS_SEND_WAIT_MS) {
        combine(hub.nexusPortfolio, hub.sora2Portfolio) { balances, _ ->
            balances.firstOrNull {
                it.walletId == effect.walletId &&
                    it.networkId == effect.network &&
                    it.address == effect.address &&
                    hub.isCurrentNexusBalance(it)
            }
        }.filterNotNull().first()
    }
    if (balance == null) {
        Toast.makeText(context, R.string.balance_unavailable, Toast.LENGTH_SHORT).show()
        return
    }
    navController.openNexusAsset(balance)
}

/** How long a hand-off waits for a just-selected wallet's network rows. */
private const val NEXUS_SEND_WAIT_MS = 15_000L

private class HomeActions(
    private val portfolio: PortfolioViewModel,
    private val hub: CardsHubViewModel,
    private val navController: NavHostController,
    private val startNetworkAction: (WalletNetworkAction) -> Unit,
) : PortfolioHomeActions {
    override fun onScopeChip() = portfolio.openSheet(PortfolioSheet.Wallets)
    override fun onScan() = hub.openQrScanner()
    override fun onFreshness() = portfolio.openSheet(PortfolioSheet.Sync)
    override fun onCaption() = portfolio.openSheet(PortfolioSheet.HowWeCount)
    override fun onLegend(key: String) = portfolio.onLegendTap(key)
    override fun onSend() = startNetworkAction(WalletNetworkAction.SEND)
    override fun onReceive() = startNetworkAction(WalletNetworkAction.RECEIVE)
    override fun onBridge() = portfolio.onQuickBridge()
    override fun onSwap() = portfolio.onQuickSwap()
    override fun onRange(range: StatsRange) = portfolio.onRangeChosen(range)
    override fun onToggleRow(key: String) = portfolio.toggleRow(key)
    override fun onOpenToken(tokenId: String, holdingKey: String?) {
        navController.navigate(PortfolioRoutes.token(tokenId, holdingKey)) { launchSingleTop = true }
    }
    override fun onMoveHolding(holdingKey: String) = portfolio.openSheet(PortfolioSheet.Move(holdingKey))
    override fun onSwapHolding(holdingKey: String) = portfolio.openSheet(PortfolioSheet.Swap(holdingKey))
}

private class WhereActions(
    private val portfolio: PortfolioViewModel,
    private val navController: NavHostController,
) : WhereItLivesActions {
    override fun onBack() {
        navController.popBackStack()
    }
    override fun onSwapSheet(holdingKey: String) = portfolio.openSheet(PortfolioSheet.Swap(holdingKey))
    override fun onMoveSheet(holdingKey: String) = portfolio.openSheet(PortfolioSheet.Move(holdingKey))
    override fun onSend(holdingKey: String) = portfolio.send(holdingKey)
    override fun onReceiveOnSora2(walletId: String) = portfolio.receiveOnSora2(walletId)
    override fun onAssetDetails(holdingKey: String) = portfolio.openAssetDetails(holdingKey)
    override fun onOpenPolkaswap(tokenId: String, holdingKey: String?) = portfolio.openPolkaswapFor(tokenId, holdingKey)
}

private class SheetActions(private val portfolio: PortfolioViewModel) : PortfolioSheetActions {
    override fun onDismiss() = portfolio.closeSheet()
    override fun onSelectAll() = portfolio.selectAllWallets()
    override fun onSelectWallet(walletId: String) = portfolio.selectWallet(walletId)
    override fun onRefreshAll() = portfolio.refreshAll()
    override fun onManageWallets() = portfolio.manageWallets()
    override fun onManageAssets() = portfolio.manageAssets()
    override fun onPickWallet(action: WalletAction, walletId: String) = portfolio.onPickWallet(action, walletId)
    override fun onReviewMove(holdingKey: String, destinationWalletId: String, amount: BigDecimal?) =
        portfolio.reviewMove(holdingKey, destinationWalletId, amount)
    override fun onOpenSwap(holdingKey: String, targetTokenId: String) = portfolio.openSwap(holdingKey, targetTokenId)
    override fun onReceiveOnSora2(walletId: String) = portfolio.receiveOnSora2(walletId)
    override fun onShowSheet(sheet: PortfolioSheet) = portfolio.openSheet(sheet)
}
