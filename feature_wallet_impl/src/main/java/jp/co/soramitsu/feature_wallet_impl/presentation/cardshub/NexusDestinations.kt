package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworks
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientActions
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import kotlinx.coroutines.delay

/** Torii closes a connection nobody uses for about a minute. */
private const val NEXUS_KEEP_WARM_MILLIS = 20_000L

/**
 * The XOR pages of SORA Nexus and Taira in the Wallet tab: the asset page, Receive, a transfer's
 * page and Send. Like the SORA2 screens they cover the home, with the toolbar and back of those
 * screens ([CardsHubViewModel] sets the toolbar) and without the bottom bar ([CardsHubFragment]).
 */
internal fun NavGraphBuilder.nexusPages(
    hub: CardsHubViewModel,
    navController: NavHostController,
    scrollState: ScrollState,
    onScanRecipient: () -> Unit,
) {
    val network = navArgument(NexusRoutes.NETWORK_ARG) { type = NavType.StringType }
    composable(route = NexusRoutes.ASSET, arguments = listOf(network)) { entry ->
        NexusAssetDestination(hub, entry, navController, scrollState)
    }
    composable(route = NexusRoutes.RECEIVE, arguments = listOf(network)) { entry ->
        NexusReceiveDestination(hub, entry, navController, scrollState)
    }
    composable(
        route = NexusRoutes.TRANSFER,
        arguments = listOf(network, navArgument(NexusRoutes.TRANSFER_ARG) { type = NavType.StringType }),
    ) { entry ->
        NexusTransferDestination(hub, entry, navController, scrollState)
    }
    composable(route = NexusRoutes.SEND) { entry ->
        NexusSendDestination(hub, entry, navController, scrollState, onScanRecipient)
    }
}

/** Opens a network's XOR page from the home. */
internal fun NavHostController.openNexusAsset(balance: NexusPortfolioBalance) =
    navigate(NexusRoutes.asset(balance.networkId)) { launchSingleTop = true }

/** Opens a network's Receive from the home or its XOR page. */
internal fun NavHostController.openNexusReceive(balance: NexusPortfolioBalance) =
    navigate(NexusRoutes.receive(balance.networkId)) { launchSingleTop = true }

/**
 * Send is open in the view model (from the home's Send, a network's XOR page or the Portfolio
 * view): the page in front pushes the Send page. The Send page closes itself when Send closes.
 */
@Composable
internal fun FollowNexusSend(hub: CardsHubViewModel, entry: NavBackStackEntry, navController: NavHostController) {
    val send by hub.nexusSend.collectAsStateWithLifecycle()
    LaunchedEffect(send.visible, send.onSendScreen) {
        // A send of the Send screen is shown there, with the home's pages under it.
        if (send.visible && !send.onSendScreen && navController.currentBackStackEntry?.id == entry.id) {
            navController.navigate(NexusRoutes.SEND) { launchSingleTop = true }
        }
    }
}

/** Leaves the page once what it shows is gone: another wallet, a network turned off. */
@Composable
private fun CloseWhenGone(gone: Boolean, entry: NavBackStackEntry, navController: NavHostController) {
    LaunchedEffect(gone) {
        if (gone) navController.closeIfInFront(entry)
    }
}

private fun NavHostController.closeIfInFront(entry: NavBackStackEntry) {
    if (currentBackStackEntry?.id == entry.id) popBackStack()
}

/** Every page starts at its top, as each SORA2 screen does. */
@Composable
private fun StartAtTop(scrollState: ScrollState) {
    LaunchedEffect(Unit) { scrollState.scrollTo(0) }
}

private fun NavBackStackEntry.network(): WalletNetworkId? =
    arguments?.getString(NexusRoutes.NETWORK_ARG)?.let(WalletNetworkId::fromWireId)

/**
 * The selected wallet's row of the page's network, while it is the one the page was opened
 * for. When the wallet changes, the other wallet's row for the same network never takes its
 * place: the page has nothing to show and closes.
 */
@Composable
private fun rememberPageBalance(
    hub: CardsHubViewModel,
    entry: NavBackStackEntry,
    followsKey: Boolean = false,
): NexusPortfolioBalance? {
    val balances by hub.nexusPortfolio.collectAsStateWithLifecycle()
    val sora2 by hub.sora2Portfolio.collectAsStateWithLifecycle()
    val network = entry.network()
    val rows = balances.filter { it.walletId == sora2?.address && it.networkId == network }
    // Asset and Receive follow a signing key change within one wallet. A transaction
    // detail stays bound to its original address even when another key is selected.
    fun identity(row: NexusPortfolioBalance) = if (followsKey) row.walletId else pageIdentity(row)
    val opened: String = rememberSaveable {
        rows.singleOrNull()?.takeIf(hub::isCurrentNexusBalance)?.let(::identity).orEmpty()
    }
    return rows.firstOrNull { opened.isNotEmpty() && identity(it) == opened }
        ?.takeIf(hub::isCurrentNexusBalance)
}

private fun pageIdentity(balance: NexusPortfolioBalance) = "${balance.walletId}\n${balance.address}"

@Composable
private fun NexusAssetDestination(
    hub: CardsHubViewModel,
    entry: NavBackStackEntry,
    navController: NavHostController,
    scrollState: ScrollState,
) {
    val balance = rememberPageBalance(hub, entry, followsKey = true)
    CloseWhenGone(balance == null, entry, navController)
    FollowNexusSend(hub, entry, navController)
    StartAtTop(scrollState)
    val sora2 by hub.sora2Portfolio.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current
    balance ?: return
    NexusAssetScreen(
        balance = balance,
        xorIcon = sora2?.xorIcon,
        xorName = sora2?.xorName,
        scrollState = scrollState,
        onRefresh = hub::refreshNexusPortfolio,
        onSend = { hub.openNexusSend(balance) },
        onReceive = { navController.openNexusReceive(balance) },
        onLoadMore = { hub.loadMoreNexusHistory(balance) },
        onTransferClick = { transfer ->
            navController.navigate(NexusRoutes.transfer(balance.networkId, transfer)) { launchSingleTop = true }
        },
        onAddressClick = { hub.copyNexusAddress(balance) },
        onOpenExplorer = { if (hub.isCurrentNexusBalance(balance)) uriHandler.openUri(balance.explorerBaseUrl) },
        onRecovery = hub::onBackupBannerClick,
        keySettings = { NexusKeyPicker(balance, hub::previewNexusKey, hub::selectNexusKey, hub::tairaSigningPolicy) },
    )
}

@Composable
private fun NexusReceiveDestination(
    hub: CardsHubViewModel,
    entry: NavBackStackEntry,
    navController: NavHostController,
    scrollState: ScrollState,
) {
    val balance = rememberPageBalance(hub, entry, followsKey = true)
    CloseWhenGone(balance == null, entry, navController)
    StartAtTop(scrollState)
    val receive by hub.nexusReceive.collectAsStateWithLifecycle()
    balance ?: return
    LaunchedEffect(balance.walletId, balance.networkId, balance.address) { hub.loadNexusReceive(balance) }
    Column {
        NexusKeyPicker(balance, hub::previewNexusKey, hub::selectNexusKey, hub::tairaSigningPolicy)
        NexusReceiveScreen(
            balance = balance,
            // Never another address's QR code while this one's is made.
            state = receive.takeIf { it.isFor(balance) }?.screen ?: NexusReceiveUiState().screen,
            scrollState = scrollState,
            onCopy = { address: String ->
                address == balance.address && hub.copyNexusAddress(balance, announce = balance.keyAlgorithm.isPostQuantum)
            },
            onShare = { hub.shareNexusAddress(balance) },
            onRetry = {
                if (balance.keyAccessError != null) hub.refreshNexusPortfolio() else hub.loadNexusReceive(balance)
            },
        )
    }
}

@Composable
private fun NexusTransferDestination(
    hub: CardsHubViewModel,
    entry: NavBackStackEntry,
    navController: NavHostController,
    scrollState: ScrollState,
) {
    val balance = rememberPageBalance(hub, entry)
    val transfer = entry.arguments?.getString(NexusRoutes.TRANSFER_ARG).orEmpty()
    val details = balance?.let { nexusTransferDetails(it, transfer) }
    CloseWhenGone(details == null, entry, navController)
    StartAtTop(scrollState)
    val uriHandler = LocalUriHandler.current
    if (balance == null || details == null) return
    NexusTransferScreen(
        balance = balance,
        details = details,
        scrollState = scrollState,
        dateTime = hub::nexusDateTime,
        onCopy = hub::copyNexusValue,
        onOpenExplorer = { uriHandler.openUri(balance.explorerBaseUrl) },
        onClose = { navController.closeIfInFront(entry) },
    )
}

@Composable
private fun NexusSendDestination(
    hub: CardsHubViewModel,
    entry: NavBackStackEntry,
    navController: NavHostController,
    scrollState: ScrollState,
    onScanRecipient: () -> Unit,
) {
    val send by hub.nexusSend.collectAsStateWithLifecycle()
    CloseWhenGone(!send.visible || send.network == null, entry, navController)
    // Back from the review returns to the form, as on SORA2; nothing is left while it works.
    BackHandler(enabled = send.visible) { hub.nexusSendBack() }
    NexusSendPage(
        hub = hub,
        scrollState = scrollState,
        onScanRecipient = onScanRecipient,
        // As the old Send did: Send closes first, then the wallet's options open.
        onRecovery = {
            hub.closeNexusSend()
            hub.onBackupBannerClick()
        },
    )
}

/**
 * The send [hub] has open, at whichever step it is: the same on the home's own page (the network
 * is the caller's) and on the Send screen (with its pills, [networks]).
 */
@Composable
internal fun NexusSendPage(
    hub: CardsHubViewModel,
    scrollState: ScrollState,
    onScanRecipient: () -> Unit,
    onRecovery: () -> Unit,
    networks: SendNetworks? = null,
    onNetwork: (WalletNetworkId) -> Unit = {},
    onSwitchNetwork: (WalletNetworkId, String) -> Unit = { _, _ -> },
) {
    val send by hub.nexusSend.collectAsStateWithLifecycle()
    val recipient by hub.nexusRecipient.state.collectAsStateWithLifecycle()
    val sora2 by hub.sora2Portfolio.collectAsStateWithLifecycle()
    val step = send.step()
    LaunchedEffect(step) { scrollState.scrollTo(0) }
    val drafting = send.visible && send.stage == null
    LaunchedEffect(drafting) {
        while (drafting) {
            delay(NEXUS_KEEP_WARM_MILLIS)
            hub.warmNexusSend()
        }
    }
    val uriHandler = LocalUriHandler.current
    val latestScan by rememberUpdatedState(onScanRecipient)
    val latestSwitch by rememberUpdatedState(onSwitchNetwork)
    val recipientActions = remember(hub) {
        object : SendRecipientActions {
            override fun onEdit(text: String) = hub.nexusRecipient.edit(text)
            override fun onPaste(text: String) = hub.nexusRecipient.paste(text)
            override fun onScan() = latestScan()
            override fun onLeave() = hub.nexusRecipient.leave()
            override fun onPick(address: String) = hub.nexusRecipient.pick(address)
            override fun onClear() = hub.nexusRecipient.clear()
            override fun onCopy(address: String) = hub.copyNexusValue(address)
            override fun onSwitchNetwork(network: WalletNetworkId, text: String) = latestSwitch(network, text)
        }
    }
    NexusSendScreen(
        state = send,
        recipient = recipient,
        recipientActions = recipientActions,
        xorIcon = sora2?.xorIcon,
        xorName = sora2?.xorName,
        scrollState = scrollState,
        dateTime = hub::nexusDateTime,
        onAmount = hub::setNexusAmount,
        onReview = hub::prepareNexusSend,
        onConfirm = hub::confirmNexusSend,
        onRetryChecks = hub::retryNexusSendChecks,
        onClose = hub::closeNexusSend,
        onCopy = hub::copyNexusValue,
        onOpenExplorer = { url -> uriHandler.openUri(url) },
        onRecovery = onRecovery,
        networks = networks,
        onNetwork = onNetwork,
        onDetails = hub::showNexusSendDetails,
    )
}
