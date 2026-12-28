package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.math.BigDecimal
import java.util.Optional
import javax.inject.Inject
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.viewmodel.BaseViewModel
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_blockexplorer_api.stats.HeldNow
import jp.co.soramitsu.feature_blockexplorer_api.stats.HeldToken
import jp.co.soramitsu.feature_blockexplorer_api.stats.MarketCharts
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedChart
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.SwapInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.LivePortfolioSource
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PinnedTilt
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioDebugHooks
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioPreferences
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioSlotState
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.PortfolioSource
import jp.co.soramitsu.feature_wallet_impl.data.portfolio.SavedPicture
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.FanSlice
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.FreshnessKind
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioCalculator
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFreshness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioGroup
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHolding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHoldingPicker
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioLens
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioReadiness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioRings
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSlots
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSnapshot
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioTotals
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.WalletFreshness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.WalletSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Why the total is a dash. */
enum class NoTotal { PRICE, TESTNET, READING, FAILED }

/** Everything the dashboard draws, computed from one [PortfolioSnapshot]. */
data class PortfolioModel(
    val snapshot: PortfolioSnapshot,
    val sample: Boolean,
    val nowMillis: Long,
    val scope: PortfolioScope,
    val walletIds: List<String>,
    val totals: PortfolioTotals,
    val freshness: WalletFreshness?,
    /** One group per token held in scope, largest counted value first. */
    val groups: List<PortfolioGroup>,
    val fan: List<FanSlice>,
    /** The fan laid out by network: what the hero draws. */
    val rings: PortfolioRings,
    /** The networks' shares of the counted value, largest first. */
    val networkFan: List<FanSlice>,
    /** Slot per network: its shade on the inner ring. */
    val networkSlots: Map<String, Int>,
    /** Slot per token for the active scope. */
    val slots: Map<String, Int>,
    /** Slot per wallet id: a wallet's colour everywhere. */
    val walletSlots: Map<String, Int>,
    val wallets: List<WalletSummary>,
    val allTotals: PortfolioTotals,
    val allFreshness: WalletFreshness?,
    /** The token (or Other) or the network picked on the rings or in their legend, if any. */
    val highlighted: String?,
    /** The list's rows opened to their holdings. */
    val expanded: Set<String>,
    val swapDisclaimerPending: Boolean,
) {
    val selectedWallet get() = snapshot.selectedWallet
    val allWalletsAvailable: Boolean get() = snapshot.wallets.size >= 2

    /** Set while the total is valued with old prices: the time of the "Prices as of" note. */
    val pricesAsOf: Long?
        get() = snapshot.pricesReadAtMillis?.takeIf {
            totals.known && PortfolioFreshness.pricesAreOld(it, nowMillis)
        }

    /**
     * Every wallet in scope was read and really holds nothing: "Your wallet is ready". A wallet
     * that has not been read yet, or a network that could not be reached, is not empty.
     */
    val empty: Boolean
        get() = !holdsAnything &&
            walletIds.all { id -> snapshot.sync[id]?.let { !it.unread && it.unreachable.isEmpty() } ?: true }

    /** Something is held in scope, hidden or not. */
    val holdsAnything: Boolean
        get() = walletIds.any { snapshot.holdingsForWallet(it).isNotEmpty() }

    /**
     * Why there is no total to show: never a zero. A wallet that could not be read says so first,
     * since its balance is unknown; while it is still being read the list says that instead.
     */
    val noTotal: NoTotal?
        get() {
            val failed = freshness?.kind == FreshnessKind.OFFLINE || freshness?.unreachable?.isNotEmpty() == true
            return when {
                totals.known -> null
                failed && (totals.unread > 0 || !holdsAnything) -> NoTotal.FAILED
                totals.unpriced > 0 -> NoTotal.PRICE
                totals.testnet > 0 -> NoTotal.TESTNET
                totals.unread > 0 -> NoTotal.READING
                // Everything held is hidden, which the caption says; or the empty state shows.
                else -> null
            }
        }

    /** A clock tick can age a wallet or its prices while its balances and chart stay the same. */
    internal fun atTime(now: Long): PortfolioModel {
        if (now == nowMillis) return this
        val updated = wallets.map { summary ->
            val freshness = PortfolioFreshness.of(snapshot.sync[summary.wallet.id], snapshot.connected, now, snapshot.nodeUp)
            if (freshness == summary.freshness) summary else summary.copy(freshness = freshness)
        }
        if (updated == wallets) return copy(nowMillis = now)
        val worst = PortfolioCalculator.worstFreshness(updated.mapNotNull { it.freshness })
        return copy(
            nowMillis = now,
            wallets = updated,
            allFreshness = worst,
            freshness = if (scope == PortfolioScope.ALL) worst else updated.firstOrNull { it.wallet.selected }?.freshness,
        )
    }

    fun holding(key: String): PortfolioHolding? = snapshot.holding(key)

    fun wallet(id: String) = snapshot.wallet(id)
}

/** Sheets of the dashboard (portfolio-view SPEC §3.2, §3.3, §7). */
sealed interface PortfolioSheet {
    data object Wallets : PortfolioSheet
    data object HowWeCount : PortfolioSheet
    data object Sync : PortfolioSheet
    data class Move(val holdingKey: String?) : PortfolioSheet
    data class Swap(val holdingKey: String?) : PortfolioSheet
    data class PickWallet(val action: WalletAction) : PortfolioSheet
}

/** Quick actions that ask for a wallet first in All wallets. */
enum class WalletAction { SEND, RECEIVE }

/** One-off events for the host fragment. */
sealed interface PortfolioEffect {
    data class OpenWhereItLives(val tokenId: String) : PortfolioEffect

    /** Hands off to the app's existing Nexus send for the selected wallet's [network] account. */
    data class OpenNexusSend(
        val walletId: String,
        val network: WalletNetworkId,
        val address: String,
        val recipient: String?,
        val amount: String?,
    ) : PortfolioEffect

    /** Opens a network's XOR page for the wallet the dashboard just selected. */
    data class OpenNexusPage(
        val walletId: String,
        val network: WalletNetworkId,
        val address: String,
    ) : PortfolioEffect

    /** Send or Receive after the wallet was picked: which network, if the wallet has a choice. */
    data class ContinueAction(val action: WalletAction, val walletId: String) : PortfolioEffect

    data class Message(@param:StringRes val text: Int, val argument: String? = null) : PortfolioEffect
}

/**
 * The Portfolio view on the Wallet tab (portfolio-view SPEC). It reads every wallet's balances
 * read-only and only hands off: Move and Swap open the app's existing Send, Nexus send and
 * Polkaswap screens with the parameters filled in. It never builds or signs a transaction.
 */
/** What of a group is counted, at one price. */
private val PortfolioGroup.price: Double?
    get() = holdings.firstNotNullOfOrNull { holding ->
        holding.token.price?.takeIf { it > 0 && PortfolioCalculator.exclusion(holding) == null }
    }

/** The tokens in the total, with the amounts and prices it is made of. Null while there is no total. */
internal fun PortfolioModel.heldNow(): HeldNow? {
    if (!totals.known || totals.fiat <= 0.0) return null
    val held = groups.mapNotNull { group ->
        val price = group.price ?: return@mapNotNull null
        (group.countedFiat / price).takeIf { it > 0.0 && it.isFinite() }?.let { HeldToken(group.key, it, price, null) }
    }
    return HeldNow("${scope.key}:${walletIds.joinToString()}", held, totals.fiat)
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PortfolioViewModel @Inject constructor(
    private val liveSource: LivePortfolioSource,
    private val preferences: PortfolioPreferences,
    debugHooks: Optional<PortfolioDebugHooks>,
    private val walletRouter: WalletRouter,
    private val assetsRouter: AssetsRouter,
    private val polkaswapRouter: PolkaswapRouter,
    private val mainRouter: MainRouter,
    swapInteractor: SwapInteractor,
    private val marketCharts: MarketCharts,
) : BaseViewModel() {

    private val hooks: PortfolioDebugHooks? = debugHooks.orElse(null)

    private val source: StateFlow<PortfolioSource> = (hooks?.sampleSource ?: MutableStateFlow(null))
        .map { it ?: liveSource }
        .stateIn(viewModelScope, SharingStarted.Eagerly, hooks?.sampleSource?.value ?: liveSource)

    /** Debug builds only: a deflection pinned for screenshots. Always null in production. */
    val pinnedTilt: StateFlow<PinnedTilt?> = hooks?.pinnedTilt ?: MutableStateFlow(null)

    /** The last saved picture: there for the very first frame, before anything has answered. */
    private val savedPicture: SavedPicture? = if (hooks?.sampleSource?.value == null) liveSource.savedPicture() else null

    private data class SourceSnapshot(val source: PortfolioSource, val snapshot: PortfolioSnapshot)

    private val snapshot = source
        .flatMapLatest { provider -> provider.observe().map { SourceSnapshot(provider, it) } }
        // Each wallet's reads already fall back on their own; this is the account list itself.
        // It is recorded and read again a little later; the saved picture stays meanwhile.
        .retryWhen { error, attempt ->
            if (error is CancellationException) return@retryWhen false
            onBackgroundError(error)
            delay(minOf(RETRY_MAX_MS, RETRY_BASE_MS shl attempt.coerceAtMost(4L).toInt()))
            true
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            savedPicture?.let { SourceSnapshot(liveSource, it.snapshot) },
        )

    /** The stored scope; the outer null means it has not been read yet. */
    private val scopeRequest = MutableStateFlow(savedPicture?.let { Optional.ofNullable(it.scope) })
    private val scopeWrites = Mutex()
    private var scopeChosen = false
    private var allWalletsRevision = 0L
    private val slotMaps = preferences.observeSlots()
        .retryWhen { error, _ ->
            if (error !is IOException) return@retryWhen false
            onBackgroundError(error)
            delay(RETRY_MAX_MS)
            true
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private data class Interaction(val highlight: String? = null, val expanded: Set<String> = emptySet())
    private val interaction = MutableStateFlow(Interaction())
    private val visible = MutableStateFlow(false)
    private val clock = MutableStateFlow(System.currentTimeMillis())
    private val disclaimerPending: StateFlow<Boolean> = swapInteractor.getPolkaswapDisclaimerVisibility()
        .catch { emit(true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    private val _sheet = MutableStateFlow<PortfolioSheet?>(null)
    val sheet: StateFlow<PortfolioSheet?> = _sheet.asStateFlow()

    private val _effects = Channel<PortfolioEffect>(Channel.BUFFERED)
    val effects: Flow<PortfolioEffect> = _effects.receiveAsFlow()

    /** The wallet re-read in flight, if any; one at a time. */
    private var refreshJob: Job? = null

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private data class Colored(
        val model: PortfolioModel,
        val storedSlots: PortfolioSlotState?,
        val slotUpdates: Map<String, Map<String, Int>>,
    )

    // Price and sort only when the source, holdings, or requested scope changes.
    private val valuation = combine(snapshot, source, scopeRequest) { picture, active, request ->
        if (picture == null || picture.source !== active || request == null) null
        else valuePortfolio(picture.snapshot, active.isSample, request.orElse(null), clock.value)
    }

    private fun dashboard(): Flow<PortfolioModel?> = flow {
        // Only this collection uses these references. Drop them when the dashboard unsubscribes.
        // Ticks advance freshness from its last value. A tap reuses the same wallet summaries.
        var previousValue: PortfolioModel? = null
        var previousSlots: PortfolioSlotState? = null
        var dated: PortfolioModel? = null
        val updates = combine(valuation, slotMaps, clock, interaction, disclaimerPending) { value, slots, now, selection, disclaimer ->
            if (value !== previousValue || slots !== previousSlots) {
                previousValue = value
                previousSlots = slots
                val colors = value?.let { assignColors(it, slots) }
                dated = colors?.model
                val stored = colors?.storedSlots
                if (stored != null && colors.slotUpdates.isNotEmpty()) {
                    viewModelScope.launch { persistColors(colors, stored) }
                }
            }
            val current = dated?.atTime(now)
            dated = current
            current?.copy(
                highlighted = selection.highlight?.takeIf { key ->
                    current.fan.any { (it.key ?: OTHER_KEY) == key } || current.rings.isNetwork(key)
                },
                expanded = selection.expanded,
                swapDisclaimerPending = disclaimer,
            )
        }
        emitAll(updates)
    }

    val model: StateFlow<PortfolioModel?> = dashboard().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        savedPicture?.let { picture ->
            assignColors(valuePortfolio(picture.snapshot, false, picture.scope, clock.value), null).model
        },
    )

    private val valueChart = marketCharts.portfolio(model.map { it?.heldNow() }.distinctUntilChanged())

    /** What the tokens in the total were worth over time. Null: there is nothing to draw. */
    val chart: StateFlow<RangedStats<StatsSeries>?> = valueChart.stats
        .catch {
            onBackgroundError(it)
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    fun onRangeChosen(range: StatsRange) = valueChart.choose(range)

    /** The market of the token "Where it lives" shows, at the price that page counts with. */
    fun tokenChart(tokenId: String): RangedChart<TokenMarket> = marketCharts.token(
        tokenId,
        model.map { shown -> shown?.groups?.firstOrNull { it.key == tokenId && !it.testnetOnly }?.price }.distinctUntilChanged(),
    )

    init {
        viewModelScope.launch {
            val stored = preferences.scope()
            scopeWrites.withLock {
                if (!scopeChosen) {
                    scopeRequest.value = Optional.ofNullable(stored)
                    liveSource.rememberScope(stored)
                }
            }
        }
        viewModelScope.launch {
            // While the dashboard is visible: tick the freshness ages and re-read wallets that are
            // due (each wallet at most once a minute), starting as soon as there is a picture to
            // refresh. Nothing runs while it is hidden.
            visible.collectLatest { shown ->
                if (!shown) {
                    refreshJob?.cancel()
                    return@collectLatest
                }
                snapshot.first { it != null && it.source === source.value && !it.snapshot.saved }
                while (true) {
                    clock.value = System.currentTimeMillis()
                    // A read that hangs never holds the clock back: the ages keep counting.
                    if (refreshJob?.isActive != true) refreshJob = launch { refreshDue(force = false) }
                    delay(TICK_MS)
                }
            }
        }
        viewModelScope.launch {
            // For as long as the home exists, also behind other screens: a wallet that is removed
            // takes its saved balances with it at once.
            try {
                liveSource.pruneRemovedWallets()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onBackgroundError(error)
            }
        }
    }

    private fun valuePortfolio(
        snapshot: PortfolioSnapshot,
        sample: Boolean,
        requestedScope: PortfolioScope?,
        now: Long,
    ): PortfolioModel {
        val scope = PortfolioCalculator.effectiveScope(requestedScope, snapshot.wallets.size)
        val walletIds = PortfolioCalculator.scopeWalletIds(snapshot, scope)
        // Summaries partition the snapshot once. A single-wallet list can then visit only its own rows.
        val wallets = PortfolioCalculator.walletSummaries(snapshot, now)
        val groups = PortfolioCalculator.groups(snapshot, walletIds, PortfolioLens.TOKENS)
        val totalsByWallet = wallets.associate { it.wallet.id to it.totals }
        val allTotals = totalsByWallet.values.fold(PortfolioTotals.ZERO, PortfolioTotals::plus)
        val allFreshness = PortfolioCalculator.worstFreshness(wallets.mapNotNull { it.freshness })
        val fan = PortfolioCalculator.fan(groups)
        val networkGroups = PortfolioCalculator.groups(snapshot, walletIds, PortfolioLens.NETWORKS)
        val networkFan = PortfolioCalculator.fan(networkGroups)
        return PortfolioModel(
            snapshot = snapshot,
            sample = sample,
            nowMillis = now,
            scope = scope,
            walletIds = walletIds,
            totals = if (scope == PortfolioScope.ALL) allTotals else totalsByWallet[snapshot.selectedWallet?.id] ?: PortfolioTotals.ZERO,
            freshness = if (scope == PortfolioScope.ALL) allFreshness else wallets.firstOrNull { it.wallet.selected }?.freshness,
            groups = groups,
            fan = fan,
            networkFan = networkFan,
            rings = PortfolioRings.of(groups, fan, networkFan),
            networkSlots = emptyMap(),
            slots = emptyMap(),
            walletSlots = emptyMap(),
            wallets = wallets,
            allTotals = allTotals,
            allFreshness = allFreshness,
            highlighted = null,
            expanded = emptySet(),
            swapDisclaimerPending = true,
        )
    }

    private fun assignColors(model: PortfolioModel, stored: PortfolioSlotState?): Colored {
        val maps = stored?.maps.orEmpty()
        val walletKey = PortfolioSlots.mapKey(PortfolioScope.ALL, null, PortfolioLens.WALLETS)
        val walletRanking = PortfolioCalculator.walletSlotRanking(model.wallets)
        val walletSlots = PortfolioSlots.assign(maps[walletKey], walletRanking, PortfolioSlots.seed(PortfolioLens.WALLETS))
        val key = PortfolioSlots.mapKey(model.scope, model.selectedWallet?.id, PortfolioLens.TOKENS)
        val tokenSeed = PortfolioSlots.seed(PortfolioLens.TOKENS)
        val ranked = model.fan.mapNotNull { it.key }
        val slots = PortfolioSlots.assign(maps[key], ranked, tokenSeed)
        val networkKey = PortfolioSlots.mapKey(model.scope, model.selectedWallet?.id, PortfolioLens.NETWORKS)
        val networkSeed = PortfolioSlots.seed(PortfolioLens.NETWORKS)
        val networkSlots = PortfolioSlots.assign(maps[networkKey], model.networkFan.mapNotNull { it.key }, networkSeed)
        val updates = buildMap {
            if (networkSlots.isNotEmpty() && networkSlots != (maps[networkKey] ?: networkSeed)) put(networkKey, networkSlots)
            if (model.wallets.isNotEmpty() && walletSlots != maps[walletKey]) put(walletKey, walletSlots)
            // An absent v1 token map already assigns the full seed on every reader.
            if (slots.isNotEmpty() && slots != (maps[key] ?: tokenSeed)) put(key, slots)
        }
        val writable = stored?.takeIf {
            !model.sample && !model.snapshot.saved && it.generation != null && it.generation == model.snapshot.accountGeneration
        }
        return Colored(model.copy(slots = slots, walletSlots = walletSlots, networkSlots = networkSlots), writable, updates)
    }

    private suspend fun persistColors(result: Colored, stored: PortfolioSlotState) {
        while (true) {
            try {
                preferences.updateSlots(stored, result.slotUpdates)
                return
            } catch (error: IOException) {
                onBackgroundError(error)
                delay(RETRY_MAX_MS)
            }
            val shown = model.value ?: return
            if (shown.snapshot !== result.model.snapshot || shown.scope != result.model.scope || slotMaps.value != stored) return
        }
    }

    /** The host calls this from onStart / onStop: reads and ticks run only while visible. */
    fun setVisible(shown: Boolean) {
        visible.value = shown
    }

    private suspend fun refreshDue(force: Boolean) {
        val current = source.value
        val snap = snapshot.value?.takeIf { it.source === current }?.snapshot ?: return
        val scope = PortfolioCalculator.effectiveScope(scopeRequest.value?.orElse(null), snap.wallets.size)
        val wanted = if (scope == PortfolioScope.ALL || _sheet.value == PortfolioSheet.Wallets) {
            // The selected wallet first: only a few wallets are read at once.
            val selectedId = snap.selectedWallet?.id
            snap.wallets.map { it.id }.sortedBy { it != selectedId }
        } else {
            listOfNotNull(snap.selectedWallet?.id)
        }
        val now = System.currentTimeMillis()
        val due = wanted.filter { force || PortfolioFreshness.isDue(current.lastReads.value[it], now) }
        if (due.isNotEmpty()) {
            try {
                current.refresh(due)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // Each wallet keeps its last read and shows its age.
            }
        }
    }

    // ── Scope and legend ──────────────────────────────────────────────────────────────────────

    fun openSheet(sheet: PortfolioSheet) {
        _sheet.value = sheet
    }

    fun closeSheet() {
        _sheet.value = null
    }

    fun selectAllWallets() {
        allWalletsRevision++
        chooseScope(PortfolioScope.ALL)
        interaction.update { it.copy(highlight = null) }
        closeSheet()
    }

    /** Picking one wallet shows it alone; a wallet that is not selected is switched to first. */
    fun selectWallet(walletId: String) {
        val revision = allWalletsRevision
        viewModelScope.launch {
            // A completed account switch must respect an All wallets tap made while it was pending.
            if (!ensureSelected(walletId) || revision != allWalletsRevision) return@launch
            interaction.update { it.copy(highlight = null) }
            closeSheet()
            // With one wallet there is nothing to choose: a second wallet still opens All wallets.
            if ((snapshot.value?.snapshot?.wallets?.size ?: 0) < 2) return@launch
            chooseScope(PortfolioScope.SELECTED)
        }
    }

    /** Publish the choice immediately. Finish the two storage writes in the same order. */
    private fun chooseScope(scope: PortfolioScope) {
        scopeChosen = true
        scopeRequest.value = Optional.of(scope)
        viewModelScope.launch {
            scopeWrites.withLock {
                if (scopeRequest.value?.orElse(null) != scope) return@withLock
                preferences.setScope(scope)
                liveSource.rememberScope(scope)
            }
        }
    }

    /**
     * The first tap picks a token, Other or a network on the rings or in their legend; a second one opens a token's
     * "Where it lives" and lets go of anything else.
     */
    fun onLegendTap(key: String) {
        if (interaction.value.highlight != key) {
            interaction.update { it.copy(highlight = key) }
            return
        }
        interaction.update { it.copy(highlight = null) }
        val isToken = key != OTHER_KEY && WalletNetworkId.entries.none { it.wireId == key }
        if (isToken) _effects.trySend(PortfolioEffect.OpenWhereItLives(key))
    }

    fun toggleRow(key: String) {
        interaction.update { it.copy(expanded = if (key in it.expanded) it.expanded - key else it.expanded + key) }
    }

    fun refreshAll() {
        clock.value = System.currentTimeMillis()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { refreshDue(force = true) }
    }

    fun manageWallets() {
        closeSheet()
        mainRouter.showAccountList()
    }

    fun manageAssets() {
        closeSheet()
        assetsRouter.showFullAssetsSettings()
    }

    // ── Quick actions ─────────────────────────────────────────────────────────────────────────

    fun onQuickSend() {
        val current = model.value ?: return
        if (current.scope == PortfolioScope.ALL) {
            openSheet(PortfolioSheet.PickWallet(WalletAction.SEND))
        } else {
            assetsRouter.showSend(AssetHolder.XOR_ASSET_ID, anyNetwork = true)
        }
    }

    fun onQuickReceive() {
        val current = model.value ?: return
        if (current.scope == PortfolioScope.ALL) {
            openSheet(PortfolioSheet.PickWallet(WalletAction.RECEIVE))
        } else {
            walletRouter.openQrCodeFlow()
        }
    }

    fun onPickWallet(action: WalletAction, walletId: String) {
        viewModelScope.launch {
            if (!ensureSelected(walletId)) return@launch
            closeSheet()
            _effects.send(PortfolioEffect.ContinueAction(action, walletId))
        }
    }

    /** Send (which has the networks on top), or SORA2's own Receive, for the selected wallet. */
    fun openSora2Action(action: WalletAction) {
        when (action) {
            WalletAction.SEND -> assetsRouter.showSend(AssetHolder.XOR_ASSET_ID, anyNetwork = true)
            WalletAction.RECEIVE -> walletRouter.openQrCodeFlow()
        }
    }

    /** The bridge between SORA and Ethereum, with XOR chosen; every other token it takes is one tap away. */
    fun onQuickBridge() = walletRouter.openHashiBridge(AssetHolder.XOR_ASSET_ID)

    /** Swap from the quick action starts with the largest swap-ready holding, if any. */
    fun onQuickSwap() {
        val current = model.value ?: return
        val first = PortfolioHoldingPicker.swap(current.snapshot, current.walletIds).preferred()
        openSheet(PortfolioSheet.Swap(first?.key))
    }

    // ── Hand-offs (never a transaction here) ─────────────────────────────────────────────────

    fun openSwap(holdingKey: String, targetTokenId: String) {
        viewModelScope.launch {
            val holding = model.value?.holding(holdingKey) ?: return@launch
            if (holding.hidden || PortfolioReadiness.swapBlock(holding) != null) return@launch
            val (_, confirmed) = selectedHolding(holding) ?: return@launch
            if (PortfolioReadiness.swapBlock(confirmed) != null) return@launch
            closeSheet()
            polkaswapRouter.showSwap(tokenFromId = confirmed.token.id, tokenToId = targetTokenId)
        }
    }

    /**
     * The Polkaswap card's call to action: the Swap sheet for the token's SORA2 holding, or, when
     * the scope holds none on SORA2, the swap screen with the token as the one to get.
     */
    fun openPolkaswapFor(tokenId: String, sora2HoldingKey: String?) {
        if (sora2HoldingKey != null) {
            openSheet(PortfolioSheet.Swap(sora2HoldingKey))
        } else {
            polkaswapRouter.showSwap(tokenToId = tokenId)
        }
    }

    /** "Review in Send": the app's Send flow with the destination wallet and the asset filled in. */
    fun reviewMove(holdingKey: String, destinationWalletId: String, amount: BigDecimal?) {
        viewModelScope.launch {
            val current = model.value ?: return@launch
            val holding = current.holding(holdingKey) ?: return@launch
            val recipient = PortfolioReadiness.moveRecipient(current.snapshot, holding, destinationWalletId, amount) ?: return@launch
            if (current.sample) {
                // Sample wallets have sample addresses: never hand those to a real Send flow.
                _effects.send(PortfolioEffect.Message(R.string.portfolio_sample_handoff_off))
                return@launch
            }
            val (latest, confirmed) = selectedHolding(holding) ?: return@launch
            if (PortfolioReadiness.moveRecipient(latest, confirmed, destinationWalletId, amount) != recipient) return@launch
            closeSheet()
            val amountText = amount?.stripTrailingZeros()?.toPlainString()
            when (confirmed.network) {
                WalletNetworkId.SORA2 -> walletRouter.showValTransferAmount(recipient, confirmed.token.id, amountText)
                WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA -> _effects.send(
                    PortfolioEffect.OpenNexusSend(confirmed.walletId, confirmed.network, confirmed.address, recipient, amountText)
                )
            }
        }
    }

    /** The wallet switch can suspend while balances, visibility, and addresses change. */
    private suspend fun selectedHolding(holding: PortfolioHolding): Pair<PortfolioSnapshot, PortfolioHolding>? {
        if (holding.hidden) return null
        val provider = source.value
        if (!ensureSelected(holding.walletId)) return null
        val current = snapshot.value ?: return null
        val latest = current.snapshot
        if (provider !== source.value || current.source !== provider) return null
        if (latest.saved || latest.selectedWallet?.id != holding.walletId) return null
        val confirmed = latest.holdingsForWallet(holding.walletId).firstOrNull {
            it.network == holding.network && it.token.id == holding.token.id
        } ?: return null
        if (confirmed.hidden || confirmed.address != holding.address) return null
        return latest to confirmed
    }

    /** Send within the holding's own network, through the app's existing Send or Nexus send. */
    fun send(holdingKey: String) {
        viewModelScope.launch {
            val current = model.value ?: return@launch
            val holding = current.holding(holdingKey) ?: return@launch
            if (holding.hidden || !holding.sendAvailable) return@launch
            if (current.sample && holding.network != WalletNetworkId.SORA2) {
                _effects.send(PortfolioEffect.Message(R.string.portfolio_sample_handoff_off))
                return@launch
            }
            val (_, confirmed) = selectedHolding(holding) ?: return@launch
            if (!confirmed.sendAvailable) return@launch
            when (confirmed.network) {
                WalletNetworkId.SORA2 -> assetsRouter.showSend(confirmed.token.id, anyNetwork = false)
                WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA -> _effects.send(
                    PortfolioEffect.OpenNexusSend(confirmed.walletId, confirmed.network, confirmed.address, null, null)
                )
            }
        }
    }

    /** "Receive on SORA2": the app's receive screen for the holding's wallet. */
    fun receiveOnSora2(walletId: String) {
        viewModelScope.launch {
            if (!ensureSelected(walletId)) return@launch
            closeSheet()
            walletRouter.openQrCodeFlow()
        }
    }

    /** The holding's full page: SORA2's asset page, or that network's XOR page. */
    fun openAssetDetails(holdingKey: String) {
        viewModelScope.launch {
            val current = model.value ?: return@launch
            if (current.sample) return@launch
            val holding = current.holding(holdingKey) ?: return@launch
            val (_, confirmed) = selectedHolding(holding) ?: return@launch
            when (confirmed.network) {
                WalletNetworkId.SORA2 -> assetsRouter.showAssetDetails(confirmed.token.id)
                WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA -> _effects.send(
                    PortfolioEffect.OpenNexusPage(confirmed.walletId, confirmed.network, confirmed.address)
                )
            }
        }
    }

    /**
     * Acting on a holding of a wallet that is not selected switches to it first, with the app's
     * existing account switch. Returns false (and says why) when the switch did not happen.
     */
    private suspend fun ensureSelected(walletId: String): Boolean {
        // The saved picture only shows: acting needs what the app says is selected now.
        val provider = source.value
        if (model.value?.sample != provider.isSample || _busy.value) return false
        val current = awaitLiveSnapshot(provider) ?: return false
        if (_busy.value) return false
        if (current.selectedWallet?.id == walletId) return true
        if (current.wallet(walletId) == null) return false
        _busy.value = true
        return try {
            provider.select(walletId)
            awaitLiveSnapshot(provider, walletId) != null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _effects.send(PortfolioEffect.Message(R.string.portfolio_switch_failed))
            false
        } finally {
            _busy.value = false
        }
    }

    private suspend fun awaitLiveSnapshot(provider: PortfolioSource, selectedId: String? = null): PortfolioSnapshot? {
        fun SourceSnapshot?.matches() = this != null && source === provider && !snapshot.saved &&
            (selectedId == null || snapshot.selectedWallet?.id == selectedId)

        if (source.value !== provider) return null
        if (!snapshot.value.matches()) {
            withTimeoutOrNull(SWITCH_TIMEOUT_MS) { snapshot.first { it.matches() } } ?: return null
        }
        // A different picture can arrive between the matching emission and resumption on Main.
        return snapshot.value?.takeIf { it.matches() && source.value === provider }?.snapshot
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
        private const val TICK_MS = 5_000L
        private const val SWITCH_TIMEOUT_MS = 5_000L
        private const val RETRY_BASE_MS = 2_000L
        private const val RETRY_MAX_MS = 30_000L
    }
}
