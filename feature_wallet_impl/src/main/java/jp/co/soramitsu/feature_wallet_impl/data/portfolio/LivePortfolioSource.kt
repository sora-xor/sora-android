package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import java.io.IOException
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioRepository
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFreshness
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioHolding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSnapshot
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioWallet
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.WalletSync
import jp.co.soramitsu.sora.substrate.substrate.ConnectionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the first frame shows: the last saved picture, and the person's scope. */
data class SavedPicture(val snapshot: PortfolioSnapshot, val scope: PortfolioScope?)

/** Canonical exponents preserve negative scales and omit zero padding for dust in this private cache. */
private fun BigDecimal.savedAmountText(): String {
    val scale = scale()
    // BigDecimal uses scientific notation below adjusted exponent -6. Keep ordinary balances
    // on the plain writer so formatting a fresh snapshot doesn't also cache strings on them.
    return if (scale < 0 || (scale >= 7 && scale - precision() >= 6)) toString() else toPlainString()
}

/** Project only the current roster, preserving the order of each wallet's rows within each network list. */
internal fun PortfolioSnapshot.toSavedPortfolio(): SavedPortfolio {
    val savedWallets = wallets.associateBy(PortfolioWallet::id) { wallet ->
        val walletSync = sync[wallet.id]
        val rows = holdingsForWallet(wallet.id)
        val sora2 = ArrayList<SavedBalance>(rows.size)
        val networks = mutableListOf<SavedNetworkBalance>()
        for (holding in rows) {
            val total = holding.total.savedAmountText()
            if (holding.network == WalletNetworkId.SORA2) {
                // BigDecimal equality includes scale, so 2.0 and 2.00 keep different text.
                val transferable = if (holding.transferable == holding.total) total else holding.transferable.savedAmountText()
                sora2.add(SavedBalance(holding.token, total, transferable, holding.hidden))
            } else {
                networks.add(SavedNetworkBalance(holding.network.wireId, holding.address, total))
            }
        }
        SavedWallet(
            name = wallet.name, read = walletSync?.unread != true, readAtMillis = walletSync?.refreshedAtMillis,
            sora2 = sora2, networks = networks,
        )
    }
    return SavedPortfolio(
        fiatSymbol = fiatSymbol,
        xor = holdings.firstOrNull { it.token.id == AssetHolder.XOR_ASSET_ID }?.token,
        wallets = savedWallets,
        pricesReadAtMillis = pricesReadAtMillis,
    )
}

/** Every dashboard and background prune observes the same ordered account-list changes. */
@Singleton
class PortfolioAccountRosters @Inject constructor(
    private val users: UserRepository,
    private val cache: PortfolioAccountCache,
) {
    data class Roster(
        val accounts: List<SoraAccount>,
        val generation: Long,
        val walletEpochs: Map<String, Long>,
        internal val deletionRevision: Long,
    )

    internal val deletionRevision: Long get() = cache.deletions.value
    internal fun isCurrent(roster: Roster) = roster.deletionRevision == deletionRevision
    internal fun isCurrentWallet(id: String, epoch: Long) = cache.isCurrentWallet(id, epoch)

    private val current = MutableStateFlow<Roster?>(null)
    private val reader = Mutex()

    // One active subscriber reads Room and prunes the store. If it leaves, the next subscriber
    // takes over. When all subscribers leave, both the Room collection and replay stop.
    fun observe(): Flow<Roster> = channelFlow {
        val subscription = launch(start = CoroutineStart.UNDISPATCHED) {
            current.filterNotNull().collect { if (isCurrent(it)) send(it) }
        }
        try {
            reader.withLock {
                try {
                    cache.deletions.collectLatest { revision ->
                        current.value = null
                        users.flowSoraAccountsList().distinctUntilChanged().collect { accounts ->
                            val ids = accounts.mapTo(HashSet()) { it.substrateAddress }
                            // Complete both local edits if the last collector stops during a roster change.
                            withContext(NonCancellable) {
                                cache.observeRoster(ids, revision) { generation, epochs ->
                                    current.value = Roster(accounts, generation, epochs, revision)
                                }
                            }
                        }
                    }
                } finally {
                    current.value = null
                }
            }
        } finally {
            subscription.cancel()
        }
    }
}

/**
 * Every wallet's real holdings.
 *
 * A cold launch shows what was read last ([PortfolioReadStore]) at once, for every wallet and
 * network, before any flow below has answered; nothing here waits for the network to emit. Then:
 * - SORA2: the selected wallet comes from the app's own rows, which its live subscription keeps
 *   current. Other wallets are read from the chain, read-only, by address
 *   ([AssetsRepository.fetchBalance], [AssetsRepository.getXORBalance]); nothing is written to the
 *   app's rows for them, and their rows may not even exist. Each wallet's read arrives on its own.
 * - SORA Nexus and Taira: [NexusPortfolioRepository], which already applies this build's network
 *   visibility (Nexus availability, Taira visibility), one independent flow per wallet.
 *
 * Never touches keys, seeds, signing or account storage.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LivePortfolioSource @Inject constructor(
    private val userRepository: UserRepository,
    private val assetsRepository: AssetsRepository,
    private val nexusPortfolioRepository: NexusPortfolioRepository,
    private val connectionManager: ConnectionManager,
    private val readStore: PortfolioReadStore,
    private val rosters: PortfolioAccountRosters,
) : PortfolioSource {

    internal var clock: () -> Long = System::currentTimeMillis

    /** Mapping every wallet's token rows is not the main thread's work. */
    internal var workContext: CoroutineContext = Dispatchers.Default

    private data class ReadBalance(
        val token: PortfolioToken,
        val total: BigDecimal,
        val transferable: BigDecimal,
        val hidden: Boolean = false,
    )

    /**
     * A wallet's SORA2 balances as read (from the chain, or saved). [balances] holds what it has;
     * null means the app's own rows are newer than any read (it was selected until [atMillis]).
     */
    private data class WalletRead(val atMillis: Long?, val balances: Map<String, ReadBalance>?)

    /** The app's rows for one wallet. Null while they are loading, or when they cannot be read. */
    private data class WalletRows(
        val assets: List<Asset>?,
        val failed: Boolean = false,
        // Initial zero rows can precede an import's balance subscription. Once the subscription
        // has held funds, a later zero is authoritative too: those funds were spent.
        val confirmed: Boolean = false,
        val remembered: Boolean = false,
    )

    private data class WalletRaw(
        val account: SoraAccount,
        val rows: WalletRows,
        /** Null until the wallet's Nexus flow has answered once. */
        val nexus: List<NexusPortfolioBalance>?,
        val emittedAtMillis: Long,
    )

    /** [up]: the node answers now. [offline]: it has been gone for longer than a reconnect takes. */
    private data class NodeState(val up: Boolean, val offline: Boolean)

    /** The app's priced tokens by id, and when the newest of those prices was read. */
    private data class PricedTokens(val tokens: Map<String, PortfolioToken>, val readAtMillis: Long?)

    private val reads = MutableStateFlow<Map<String, WalletRead>>(emptyMap())
    private val savedNetworks = MutableStateFlow<Map<String, List<SavedNetworkBalance>>>(emptyMap())
    private val rememberedRows = MutableStateFlow<Map<String, WalletRows>>(emptyMap())
    private val failedReads = MutableStateFlow<Set<String>>(emptySet())
    private val lastReadsState = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val readPermits = Semaphore(MAX_PARALLEL_READS)
    private val cacheLock = Any()
    private val restoreLock = Mutex()
    private var generation = Long.MIN_VALUE
    private var walletEpochs = emptyMap<String, Long>()
    // A read may finish after a newer refresh or after the selected wallet's live rows win.
    // These counters are protected by cacheLock along with the wallet lifetimes.
    private var readRevision = 0L
    private val networkRefresh = MutableStateFlow(0L)
    private val latestRead = mutableMapOf<String, Long>()
    private var lastSelectedId: String? = null
    private var savedFiatSymbol: String? = null
    private var savedXor: PortfolioToken? = null
    private var savedPricesReadAt: Long? = null
    private var tokenFiatSymbol: String? = null
    private var restored = false

    override val isSample: Boolean = false

    override val lastReads: StateFlow<Map<String, Long>> = lastReadsState.asStateFlow()

    /** Apply the same account lifetimes to every per-wallet fallback, including reads still in flight. */
    private fun retainRoster(roster: PortfolioAccountRosters.Roster): Boolean = synchronized(cacheLock) {
        if (roster.generation < generation || !rosters.isCurrent(roster)) return@synchronized false
        if (roster.walletEpochs !== walletEpochs) {
            fun retained(id: String) = walletEpochs[id]?.let { it == roster.walletEpochs[id] } == true
            reads.value = reads.value.filterKeys(::retained)
            savedNetworks.value = savedNetworks.value.filterKeys(::retained)
            rememberedRows.value = rememberedRows.value.filterKeys(::retained)
            failedReads.value = failedReads.value.filterTo(mutableSetOf(), ::retained)
            lastReadsState.value = lastReadsState.value.filterKeys(::retained)
            latestRead.keys.retainAll { retained(it) }
            lastSelectedId = lastSelectedId?.takeIf(::retained)
            walletEpochs = roster.walletEpochs
        }
        generation = roster.generation
        true
    }

    private inline fun ifCurrentWallet(id: String, epoch: Long, update: () -> Unit) {
        synchronized(cacheLock) { if (walletEpochs[id] == epoch && rosters.isCurrentWallet(id, epoch)) update() }
    }

    override fun observe(): Flow<PortfolioSnapshot> = rosters.observe()
        .flatMapLatest { roster ->
            if (!retainRoster(roster)) return@flatMapLatest emptyFlow()
            restoreSavedReads(roster)
            val (accounts, generation, epochs) = roster
            val snapshots = if (accounts.isEmpty()) {
                flowOf(PortfolioSnapshot.EMPTY)
            } else {
                combine(
                    combine(accounts.map { observeWallet(it, epochs.getValue(it.substrateAddress)) }) { it.toList() },
                    combine(selectedWalletId(generation), reads, ::Pair),
                    combine(savedNetworks, failedReads, ::Pair),
                    observeTokens(),
                    observeNode(),
                ) { raws, (selectedId, freshReads), (saved, failed), tokens, node ->
                    build(accounts, selectedId, raws, freshReads, saved, failed, tokens, node, generation)
                }
            }
            snapshots.transformLatest { snapshot ->
                if (!rosters.isCurrent(roster)) return@transformLatest
                emit(snapshot)
                if (snapshot.wallets.isNotEmpty()) {
                    delay(SAVE_DELAY_MS)
                    saveReads(snapshot, generation)
                }
            }
        }.flowOn(workContext)

    /**
     * Each wallet is observed by its own address, whichever is selected: a switch restarts no read,
     * and every wallet keeps its numbers and its networks' addresses through it.
     */
    private fun selectedWalletId(generation: Long): Flow<String> =
        userRepository.flowCurSoraAccount()
            .map { it.substrateAddress }
            .distinctUntilChanged()
            .onEach { onSelectionChanged(it, generation) }

    /**
     * The picture as it was last saved, for the very first frame: read from disk right now, so it
     * is there before anything else has answered. It offers no Send and no Move target, because
     * nothing has been confirmed yet.
     *
     * Null without a saved picture, and when the selected wallet is not in it: whatever removed
     * the wallets it shows (Forget all, then a new wallet), they must not flash on the new home.
     */
    fun savedPicture(): SavedPicture? {
        val revision = rosters.deletionRevision
        val selectedId = userRepository.curSoraAccountIfLoaded()?.substrateAddress ?: return null
        val saved = readStore.loadNow() ?: return null
        if (selectedId !in saved.wallets) return null
        val currentPrices = !PortfolioFreshness.pricesAreOld(saved.pricesReadAtMillis, clock())
        val tokenOf = saved.tokenDecoder(currentPrices)
        val xorToken = saved.xor?.let(tokenOf) ?: FALLBACK_XOR
        val picture = SavedPicture(
            snapshot = PortfolioSnapshot(
                wallets = saved.wallets.map { (id, wallet) ->
                    PortfolioWallet(id, wallet.name, id == selectedId)
                },
                holdings = buildList {
                    for ((id, wallet) in saved.wallets) {
                        val balances = wallet.decodeBalances { row, total, transferable ->
                            if (total.signum() <= 0) null
                            else sora2Holding(id, tokenOf(row.token), total, transferable, row.hidden)
                        }
                        balances.values.filterNotNullTo(this)
                        addNexusHoldings(id, null, wallet.networks, xorToken)
                    }
                },
                sync = saved.wallets.mapValues { (_, wallet) ->
                    WalletSync(wallet.readAtMillis, unread = !wallet.read)
                },
                connected = true,
                addresses = saved.wallets.mapValues { (id, _) -> mapOf(WalletNetworkId.SORA2 to id) },
                fiatSymbol = saved.fiatSymbol ?: OptionsProvider.fiatSymbol,
                saved = true,
                pricesReadAtMillis = saved.pricesReadAtMillis,
                // Nothing has answered yet: these are saved numbers, whatever their age.
                nodeUp = false,
            ),
            scope = PortfolioScope.fromKey(saved.scope),
        )
        return picture.takeIf {
            userRepository.curSoraAccountIfLoaded()?.substrateAddress == selectedId && rosters.deletionRevision == revision
        }
    }

    /** Stores the person's scope with the saved picture, so the first frame has the right one. */
    suspend fun rememberScope(scope: PortfolioScope?) = readStore.saveScope(scope?.key)

    /**
     * The saved reads come first and stay until something newer replaces them. A read taken since
     * this source started is never replaced by what was saved before it.
     */
    private suspend fun restoreSavedReads(roster: PortfolioAccountRosters.Roster) = restoreLock.withLock {
        if (restored) return@withLock
        val saved = try {
            readStore.load()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        synchronized(cacheLock) {
            if (generation != roster.generation || !rosters.isCurrent(roster)) return@withLock
            if (saved != null) {
                val tokenOf = saved.tokenDecoder(currentPrices = true)
                savedFiatSymbol = saved.fiatSymbol
                savedXor = saved.xor?.let(tokenOf)
                savedPricesReadAt = saved.pricesReadAtMillis
                val known = saved.wallets.filter { (id, wallet) -> wallet.read && id in walletEpochs }
                reads.value = known.mapValues { (_, wallet) ->
                    val balances = wallet.decodeBalances { row, total, transferable ->
                        ReadBalance(tokenOf(row.token), total, transferable, row.hidden)
                    }
                    WalletRead(wallet.readAtMillis, balances)
                } + reads.value
                savedNetworks.value = known.mapValues { it.value.networks } + savedNetworks.value
            }
            restored = true
        }
    }

    private fun SavedPortfolio.tokenDecoder(currentPrices: Boolean): (SavedToken) -> PortfolioToken {
        fun decode(token: SavedToken) = token.withChangeIf(currentPrices)
        if (wallets.size < 2) return ::decode
        // Legacy wallets may have different metadata for the same id. Share only exact matches.
        val tokens = HashMap<String, Pair<SavedToken, PortfolioToken>>()
        return { token ->
            val cached = tokens[token.id]
            if (cached != null && cached.first == token) cached.second
            else decode(token).also { tokens[token.id] = token to it }
        }
    }

    /** An old price says nothing about the last 24 hours. */
    private fun PortfolioToken.withChangeIf(current: Boolean) = if (current || change24h == null) this else copy(change24h = null)

    /** Any 18 decimal digits fit in a signed long. Keep the original scale, including trailing zeros. */
    private fun String.savedDecimal(): BigDecimal? {
        if (length > 19) return toBigDecimalOrNull()
        var unscaled = 0L
        var digits = 0
        var point = -1
        for (index in indices) {
            val char = this[index]
            if (char == '.' && point < 0) {
                point = index
                continue
            }
            val digit = char - '0'
            if (digit !in 0..9 || digits == 18) return toBigDecimalOrNull()
            unscaled = 10L * unscaled + digit
            digits++
        }
        if (digits == 0) return null
        val scale = if (point < 0) 0 else length - point - 1
        return BigDecimal.valueOf(unscaled, scale)
    }

    private inline fun <T> SavedWallet.decodeBalances(
        transform: (SavedBalance, BigDecimal, BigDecimal) -> T,
    ): Map<String, T> = buildMap(sora2.size) {
        // Keep the first valid position and the last valid value, including a zero that clears it.
        for (row in sora2) {
            val total = row.total.savedDecimal() ?: continue
            val transferable = if (row.transferable == row.total) total else row.transferable.savedDecimal() ?: total
            put(row.token.id, transform(row, total, transferable))
        }
    }

    private suspend fun saveReads(snapshot: PortfolioSnapshot, generation: Long) {
        val saved = snapshot.toSavedPortfolio()
        try {
            readStore.save(saved, generation)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A display cache: the next launch simply reads everything again.
        }
    }

    /**
     * A wallet that was selected until now keeps its rows, which are newer than any earlier read,
     * so the switch time becomes its last sync. The newly selected wallet keeps its last read until
     * its rows hold something.
     */
    private fun onSelectionChanged(selectedId: String, observedGeneration: Long) = synchronized(cacheLock) {
        if (generation != observedGeneration || selectedId !in walletEpochs) return@synchronized
        val previous = lastSelectedId
        lastSelectedId = selectedId
        if (previous == null || previous == selectedId) return@synchronized
        // Initial zero rows can precede the first balance subscription. A selection change
        // alone cannot turn an unknown balance into a fresh zero or erase a successful read.
        if (rememberedRows.value[previous]?.confirmed != true) return@synchronized
        latestRead[previous] = ++readRevision
        val now = clock()
        reads.update { current -> current + (previous to WalletRead(now, null)) }
    }

    private fun observeWallet(account: SoraAccount, epoch: Long): Flow<WalletRaw> {
        val id = account.substrateAddress
        // Every whitelisted row, whatever its visibility: all the wallet holds. A row flow can wait
        // for the app's remote configuration, so it never holds the first picture back.
        // A screen subscription or wallet-list change restarts this flow. Preserve a confirmed
        // zero across that restart, without calling the remembered first frame live.
        var lastRows = rememberedRows.value[id]?.copy(remembered = true) ?: WalletRows(null)
        val rows: Flow<WalletRows> = assetsRepository.subscribeAssetsOfWhitelist(id)
            .scan(lastRows) { previous, assets ->
                WalletRows(assets, confirmed = previous.confirmed || assets.any { it.balance.total.signum() > 0 })
            }
            .onEach {
                lastRows = it
                if (it.confirmed && !it.remembered) {
                    ifCurrentWallet(id, epoch) { rememberedRows.value = rememberedRows.value + (id to it) }
                }
            }
            .catch { error ->
                if (error is CancellationException) throw error
                // A database observation failure cannot bring back a balance from before a spend.
                emit(lastRows.copy(failed = true))
            }
        // Balances only: the Portfolio view shows no history, so it never asks Torii for one.
        var lastNetworks: List<NexusPortfolioBalance>? = null
        val nexus: Flow<List<NexusPortfolioBalance>?> =
            nexusPortfolioRepository.observeWallet(id, history = false)
                .onEach { rows ->
                    lastNetworks = rows
                    ifCurrentWallet(id, epoch) { rememberNetworks(id, rows) }
                }
                .map<List<NexusPortfolioBalance>, List<NexusPortfolioBalance>?> { it }
                .retryWhen { error, _ ->
                    if (error is CancellationException) throw error
                    // An empty list means a network was removed. An interrupted observation
                    // keeps its last addresses so only their own saved balances can be shown.
                    val attempt = networkRefresh.value
                    emit(lastNetworks?.map { it.copy(xorQuantity = null, sendAvailable = false) })
                    withTimeoutOrNull(PortfolioFreshness.REFRESH_INTERVAL_MS) {
                        networkRefresh.first { it != attempt }
                    }
                    true
                }
                .onStart { emit(null) }
        return combine(rows, nexus) { r, n -> WalletRaw(account, r, n, clock()) }
    }

    /** A later failed read keeps the latest successful amount, including a confirmed zero. */
    private fun rememberNetworks(walletId: String, rows: List<NexusPortfolioBalance>) {
        savedNetworks.update { saved ->
            val previous = saved[walletId].orEmpty().associateBy { it.network }
            val latest = rows.mapNotNull { row ->
                if (!row.networkLive) return@mapNotNull null
                val quantity = row.xorQuantity?.toBigDecimalOrNull()?.takeIf { it.signum() >= 0 }
                if (quantity != null) {
                    SavedNetworkBalance(row.networkId.wireId, row.address, quantity.savedAmountText())
                } else {
                    previous[row.networkId.wireId]?.takeIf { it.address == row.address }
                }
            }
            saved + (walletId to latest)
        }
    }

    /** The whitelist's tokens as the app prices them now; empty until they have loaded. */
    private fun observeTokens(): Flow<PricedTokens> = combine(
        assetsRepository.subscribeTokensList()
            .map { tokens ->
                tokens.firstNotNullOfOrNull { it.fiatSymbol }?.let { tokenFiatSymbol = it }
                tokens.associate { it.id to portfolioToken(it) }
            }
            .onStart { emit(emptyMap()) }
            .catch { error ->
                if (error is CancellationException) throw error
                emit(emptyMap())
            },
        assetsRepository.subscribeNewestPriceMillis()
            // New prices come every 20 s, and their time only matters once they stop coming.
            .distinctUntilChanged { old, new ->
                old != null && new != null && new >= old && new - old < PRICE_TIME_STEP_MS
            }
            .onStart { emit(null) }
            .catch { error ->
                if (error is CancellationException) throw error
                emit(null)
            },
        ::PricedTokens,
    )

    /**
     * A socket that is still connecting (every cold launch) is not "offline": saved values show
     * their age meanwhile, and OFFLINE only appears when the node stays away.
     */
    private fun observeNode(): Flow<NodeState> =
        connectionManager.connectionState
            .onStart { emit(connectionManager.isConnected) }
            .distinctUntilChanged()
            .transformLatest { up ->
                if (up) {
                    emit(NodeState(up = true, offline = false))
                } else {
                    emit(NodeState(up = false, offline = false))
                    delay(OFFLINE_AFTER_MS)
                    emit(NodeState(up = false, offline = true))
                }
            }

    private fun build(
        accounts: List<SoraAccount>,
        selectedId: String,
        raws: List<WalletRaw>,
        freshReads: Map<String, WalletRead>,
        saved: Map<String, List<SavedNetworkBalance>>,
        failed: Set<String>,
        pricedTokens: PricedTokens,
        node: NodeState,
        generation: Long,
    ): PortfolioSnapshot {
        val tokens = pricedTokens.tokens
        val currentPrices = !PortfolioFreshness.pricesAreOld(pricedTokens.readAtMillis, clock())
        // One token, one price, in every wallet and on every network.
        val priced = { token: PortfolioToken -> (tokens[token.id] ?: token).withChangeIf(currentPrices) }
        val xorToken = (
            tokens[AssetHolder.XOR_ASSET_ID]
                ?: raws.asSequence()
                    .flatMap { it.rows.assets.orEmpty().asSequence() }
                    .firstOrNull { it.token.id == AssetHolder.XOR_ASSET_ID }
                    ?.token?.let(::portfolioToken)
                ?: freshReads.values.asSequence()
                    .mapNotNull { it.balances?.get(AssetHolder.XOR_ASSET_ID)?.token }
                    .firstOrNull()
                ?: savedXor
                ?: FALLBACK_XOR
            ).withChangeIf(currentPrices)
        val holdings = mutableListOf<PortfolioHolding>()
        val sync = mutableMapOf<String, WalletSync>()
        val addresses = mutableMapOf<String, Map<WalletNetworkId, String>>()
        raws.forEach { raw ->
            val id = raw.account.substrateAddress
            val read = freshReads[id]
            val rows = raw.rows.assets
            val start = holdings.size
            holdings += sora2Holdings(id, id == selectedId, rows, read, priced, raw.rows.confirmed)
            holdings.addNexusHoldings(id, raw.nexus, saved[id].orEmpty(), xorToken)
            val sora2Known = read != null || raw.rows.confirmed
            val unread = !sora2Known ||
                (holdings.size == start && raw.nexus == null && id !in saved)
            val unreachable = buildSet {
                if (raw.rows.failed || (!sora2Known && id in failed)) add(WalletNetworkId.SORA2)
                raw.nexus.orEmpty().filter { it.networkLive && it.xorQuantity == null }.forEach { add(it.networkId) }
            }
            val live = id == selectedId && raw.rows.confirmed && !raw.rows.remembered && !raw.rows.failed && node.up
            sync[id] = WalletSync(
                refreshedAtMillis = if (live) maxOf(raw.emittedAtMillis, read?.atMillis ?: 0L) else read?.atMillis,
                unreachable = unreachable,
                live = live,
                unread = unread,
            )
            addresses[id] = mapOf(WalletNetworkId.SORA2 to id) + raw.nexus.orEmpty().associate { it.networkId to it.address }
        }
        return PortfolioSnapshot(
            wallets = accounts.map {
                PortfolioWallet(it.substrateAddress, it.accountTitle(), it.substrateAddress == selectedId)
            },
            holdings = holdings,
            sync = sync,
            connected = !node.offline,
            addresses = addresses,
            fiatSymbol = tokenFiatSymbol ?: savedFiatSymbol ?: OptionsProvider.fiatSymbol,
            pricesReadAtMillis = pricedTokens.readAtMillis ?: savedPricesReadAt,
            nodeUp = node.up,
            accountGeneration = generation,
        )
    }

    /**
     * Which SORA2 balances a wallet shows. The selected wallet shows its rows once they hold
     * something; until then (its rows have not caught up after an import, or are still loading)
     * its last read. Any other wallet shows its last read when it has one.
     */
    private fun sora2Holdings(
        id: String,
        selected: Boolean,
        rows: List<Asset>?,
        read: WalletRead?,
        priced: (PortfolioToken) -> PortfolioToken,
        rowsConfirmed: Boolean = false,
    ): List<PortfolioHolding> {
        val balances = read?.balances
        val rowsHold = rows.orEmpty().any { it.balance.total.signum() > 0 }
        val useRead = balances != null && when {
            rows == null -> true
            selected -> !rowsConfirmed && !rowsHold && balances.isNotEmpty()
            else -> true
        }
        if (useRead) {
            val rowById = rows.orEmpty().associateBy { it.token.id }
            return checkNotNull(balances).values.mapNotNull { balance ->
                if (balance.total.signum() <= 0) return@mapNotNull null
                val hidden = rowById[balance.token.id]?.let(::hiddenByUser) ?: balance.hidden
                sora2Holding(id, priced(balance.token), balance.total, balance.transferable, hidden)
            }
        }
        return rows.orEmpty().mapNotNull { asset ->
            if (asset.balance.total.signum() <= 0) return@mapNotNull null
            sora2Holding(id, priced(portfolioToken(asset.token)), asset.balance.total, asset.balance.transferable, hiddenByUser(asset))
        }
    }

    private fun sora2Holding(
        id: String, token: PortfolioToken, total: BigDecimal, transferable: BigDecimal, hidden: Boolean,
    ) = PortfolioHolding(
        walletId = id,
        network = WalletNetworkId.SORA2,
        token = token,
        total = total,
        transferable = transferable.min(total).max(BigDecimal.ZERO),
        hidden = hidden,
        address = id,
    )

    /**
     * The known tokens start visible, so one turned off is the user's choice. Any other whitelisted
     * token starts off and stays off until someone turns it on, so "off" says nothing about it:
     * a token the wallet really holds is listed.
     */
    private fun hiddenByUser(asset: Asset): Boolean =
        !asset.visibility && asset.token.isHidable && AssetHolder.isKnownAsset(asset.token.id)

    /**
     * A network's answer wins. While it has not answered, or when its read failed, the last saved
     * balance stays, without Send (the network has not confirmed anything yet). A network that
     * answered and no longer lists the wallet (Taira turned off) shows nothing.
     */
    private fun MutableList<PortfolioHolding>.addNexusHoldings(
        id: String,
        rows: List<NexusPortfolioBalance>?,
        saved: List<SavedNetworkBalance>,
        xorToken: PortfolioToken,
    ) {
        for (balance in rows.orEmpty()) {
            if (!balance.networkLive) continue
            val quantity = balance.xorQuantity?.toBigDecimalOrNull() ?: continue
            if (quantity.signum() <= 0) continue
            add(
                PortfolioHolding(
                    walletId = id,
                    network = balance.networkId,
                    token = xorToken,
                    total = quantity,
                    transferable = quantity,
                    hidden = false,
                    address = balance.address,
                    sendAvailable = balance.sendAvailable,
                ),
            )
        }
        if (saved.isEmpty()) return
        val answered = rows?.associateBy { it.networkId }
        for (entry in saved) {
            val network = WalletNetworkId.fromWireId(entry.network) ?: continue
            if (answered != null) {
                val answer = answered[network] ?: continue
                if (!answer.networkLive || answer.xorQuantity != null || answer.address != entry.address) continue
            }
            val quantity = entry.quantity.toBigDecimalOrNull() ?: continue
            if (quantity.signum() <= 0) continue
            add(
                PortfolioHolding(
                    walletId = id,
                    network = network,
                    token = xorToken,
                    total = quantity,
                    transferable = quantity,
                    hidden = false,
                    address = entry.address,
                    sendAvailable = false,
                ),
            )
        }
    }

    /**
     * Reads up to [MAX_PARALLEL_READS] wallets concurrently and publishes each result as it arrives.
     * The first successful catalog load supplies token IDs and precisions for this refresh.
     */
    override suspend fun refresh(walletIds: Collection<String>) {
        val request = synchronized(cacheLock) { ++readRevision }
        // Nexus balances are re-read for every observer; the repository keeps its own safety checks.
        nexusPortfolioRepository.refresh()
        networkRefresh.update { it + 1 }
        withContext(workContext) {
            // A manual read can outlive the screen that started it. Keep observing account removals
            // until the last reply, even when there is no other portfolio collector.
            val changes = rosters.observe().onEach { retainRoster(it) }.conflate().produceIn(this)
            try {
                val roster = changes.receive()
                val requested = synchronized(cacheLock) {
                    walletIds.distinct().filter { id ->
                        val epoch = roster.walletEpochs[id]
                        if (epoch == null || walletEpochs[id] != epoch || (latestRead[id] ?: 0L) > request) {
                            false
                        } else {
                            latestRead[id] = request
                            true
                        }
                    }
                }
                val tokens = RefreshTokens(assetsRepository)
                val next = AtomicInteger()
                List(minOf(MAX_PARALLEL_READS, requested.size)) {
                    async {
                        while (true) {
                            val id = requested.getOrNull(next.getAndIncrement()) ?: break
                            val epoch = roster.walletEpochs[id] ?: continue
                            readPermits.withPermit { readWallet(id, epoch, request, tokens) }
                        }
                    }
                }.awaitAll()
            } finally {
                changes.cancel()
            }
        }
    }

    /**
     * Reads one wallet's SORA2 balances from the chain, read-only. A read that does not answer
     * within [READ_TIMEOUT_MS] (no node, a stalled socket) counts as failed: the wallet keeps its
     * last values and shows their age.
     */
    private suspend fun readWallet(id: String, epoch: Long, request: Long, tokens: RefreshTokens) {
        fun current() = synchronized(cacheLock) {
            latestRead[id] == request && rosters.isCurrentWallet(id, epoch)
        }
        if (!current()) return
        val read = try {
            withTimeoutOrNull(READ_TIMEOUT_MS) {
                val catalog = tokens.get()
                // Loading the whitelist can suspend across a deletion and reimport of this address.
                if (current()) readBalances(id, catalog) else null
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val now = clock()
        ifCurrentWallet(id, epoch) {
            if (latestRead[id] != request) return@ifCurrentWallet
            if (read != null) {
                reads.value = reads.value + (id to WalletRead(now, read))
                failedReads.value = failedReads.value - id
            } else {
                failedReads.value = failedReads.value + id
            }
            lastReadsState.value = lastReadsState.value + (id to now)
        }
    }

    private data class BalanceCatalog(val xor: PortfolioToken, val others: List<Token>, val ids: List<String>)

    /** One successful whitelist read per refresh. A failed or cancelled load leaves the next wallet free to retry. */
    private class RefreshTokens(private val assets: AssetsRepository) {
        private val mutex = Mutex()
        private var catalog: BalanceCatalog? = null

        suspend fun get(): BalanceCatalog = mutex.withLock {
            catalog ?: run {
                val tokens = assets.subscribeTokensList().first().ifEmpty { assets.tokensList() }
                // No whitelist means the non-XOR balances have not been checked.
                check(tokens.isNotEmpty()) { "PORTFOLIO_TOKEN_CATALOG_UNAVAILABLE" }
                val others = tokens.filter { it.id != AssetHolder.XOR_ASSET_ID }
                val xor = tokens.firstOrNull { it.id == AssetHolder.XOR_ASSET_ID }?.let(::portfolioToken) ?: FALLBACK_XOR
                BalanceCatalog(xor, others, others.map { it.id }).also { catalog = it }
            }
        }
    }

    private suspend fun readBalances(id: String, catalog: BalanceCatalog): Map<String, ReadBalance> = coroutineScope {
        // XOR and the other tokens are separate reads: both are asked for at once.
        val xorRead = async { assetsRepository.getXORBalance(id, catalog.xor.precision) }
        val raw = if (catalog.ids.isEmpty()) emptyList() else assetsRepository.fetchBalance(id, catalog.ids)
        check(raw.size == catalog.others.size) { "PORTFOLIO_BALANCE_READ_MISMATCH" }
        val balances = linkedMapOf<String, ReadBalance>()
        raw.forEachIndexed { index, value ->
            if (value.signum() > 0) {
                val token = catalog.others[index]
                val amount = mapBalance(value, token.precision)
                balances[token.id] = ReadBalance(portfolioToken(token), amount, amount)
            }
        }
        val balance = xorRead.await()
        if (balance.totalBalance.signum() > 0) {
            balances[AssetHolder.XOR_ASSET_ID] = ReadBalance(
                catalog.xor,
                balance.totalBalance,
                balance.transferable,
            )
        }
        balances
    }

    /**
     * Keeps the saved balances to the wallets this app has. Never returns: it follows the account
     * list for as long as the caller lives, whether or not the view is on screen.
     */
    suspend fun pruneRemovedWallets() {
        rosters.observe().onEach { retainRoster(it) }.retryWhen { error, _ ->
            if (error !is IOException) return@retryWhen false
            delay(PortfolioFreshness.REFRESH_INTERVAL_MS)
            true
        }.collect {}
    }

    override suspend fun select(walletId: String) {
        val account = userRepository.soraAccountsList().firstOrNull { it.substrateAddress == walletId }
            ?: throw IllegalStateException("PORTFOLIO_WALLET_NOT_FOUND")
        userRepository.setCurSoraAccount(account)
    }

    companion object {
        /** How long one wallet's read may take before it counts as failed. */
        internal const val READ_TIMEOUT_MS = 20_000L

        /** Well under [PortfolioFreshness.PRICES_OLD_AFTER_MS], so prices that keep coming are never old. */
        internal const val PRICE_TIME_STEP_MS = 5 * 60_000L

        /** Wallets read at the same moment; the rest follow as soon as one finishes. */
        internal const val MAX_PARALLEL_READS = 4

        /** How long the picture must hold still before it is saved. */
        internal const val SAVE_DELAY_MS = 2_000L

        /** How long the node may be away before the view says it is offline. */
        internal const val OFFLINE_AFTER_MS = 15_000L

        private val FALLBACK_XOR = PortfolioToken(
            id = AssetHolder.XOR_ASSET_ID,
            symbol = "XOR",
            name = "XOR",
            iconUri = DEFAULT_ICON_URI,
            precision = OptionsProvider.defaultScale,
            price = null,
            change24h = null,
        )

        internal fun portfolioToken(token: Token): PortfolioToken = PortfolioToken(
            id = token.id,
            symbol = token.symbol,
            name = token.name,
            iconUri = token.iconUri(),
            precision = token.precision,
            price = token.fiatPrice,
            change24h = token.fiatPriceChange,
        )
    }
}
