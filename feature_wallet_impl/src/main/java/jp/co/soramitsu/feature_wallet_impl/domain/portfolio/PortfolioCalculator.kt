package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import java.math.BigDecimal
import java.util.Collections
import java.util.EnumSet
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.WalletNetworkId

/**
 * Counted value of a set of holdings (portfolio-view SPEC §6). Only visible, priced, mainnet
 * holdings are counted; the others are named by kind so the caption can say what is left out.
 *
 * [priced] is how many holdings the value counts and [unread] how many wallets could not be read
 * yet. A sum over nothing is not a value: while [known] is false the total is shown as unknown,
 * never as zero.
 */
data class PortfolioTotals(
    val fiat: Double,
    val change: Double,
    val changeKnown: Boolean,
    val hidden: Int,
    val unpriced: Int,
    val testnet: Int,
    val priced: Int = 0,
    val unread: Int = 0,
) {
    /** At least one holding has a value and the aggregate is representable. */
    val known: Boolean
        get() = priced > 0 && fiat.isFinite()

    /** 24 h change as a fraction of the value 24 h ago; null when no counted holding has a change. */
    val changeFraction: Double?
        get() {
            if (!known || !changeKnown || !change.isFinite()) return null
            val previous = fiat - change
            if (!previous.isFinite() || previous <= 0.0) return null
            return (change / previous).takeIf { it.isFinite() }
        }

    val excluded: Int
        get() = hidden + unpriced + testnet + unread

    operator fun plus(other: PortfolioTotals): PortfolioTotals = PortfolioTotals(
        fiat = fiat + other.fiat,
        change = change + other.change,
        changeKnown = changeKnown || other.changeKnown,
        hidden = hidden + other.hidden,
        unpriced = unpriced + other.unpriced,
        testnet = testnet + other.testnet,
        priced = priced + other.priced,
        unread = unread + other.unread,
    )

    companion object {
        val ZERO = PortfolioTotals(0.0, 0.0, false, 0, 0, 0)
    }
}

/** One row of the active lens: a token, a network or a wallet, with the holdings it groups. */
data class PortfolioGroup(
    val key: String,
    val lens: PortfolioLens,
    /** Visible holdings (hidden ones are never listed), largest counted value first. */
    val holdings: List<PortfolioHolding>,
    val countedFiat: Double,
    /** [countedFiat] over the scope's counted total; 0 when nothing is counted. */
    val share: Double,
    /** Tokens lens: the visible mainnet amount, or the testnet amount for a testnet-only token. */
    val amount: BigDecimal,
    val testnetOnly: Boolean,
    val walletIds: List<String>,
    val networks: List<WalletNetworkId>,
    /** First visible mainnet token in source order, or the first testnet token for a testnet-only group. */
    private val locationToken: PortfolioToken? = null,
) {
    fun tokenLocations(): TokenLocations? = locationToken?.let {
        TokenLocations(it, holdings, if (testnetOnly) BigDecimal.ZERO else amount, countedFiat, share, networks)
    }
}

/** A share of the 100-ray allocation fan. [key] is null for Other. */
data class FanSlice(
    val key: String?,
    val countedFiat: Double,
    val rays: Int,
)

/** A wallet with its own total, as the Wallets sheet and the Wallets lens show it. */
data class WalletSummary(
    val wallet: PortfolioWallet,
    val totals: PortfolioTotals,
    val freshness: WalletFreshness?,
    val networks: List<WalletNetworkId>,
)

/** Everything "Where it lives" shows for one token in the current scope. */
data class TokenLocations(
    val token: PortfolioToken,
    /** Visible holdings, largest counted value first, testnet last. */
    val holdings: List<PortfolioHolding>,
    val countedAmount: BigDecimal,
    val countedFiat: Double,
    val share: Double,
    val networks: List<WalletNetworkId>,
) {
    /**
     * The networks that hold it with the amount on each, the largest first. Test money is no part of what is held: it
     * has its row in the list, and is here only where there is nothing else.
     */
    val places: List<Pair<WalletNetworkId, BigDecimal>> by lazy {
        val real = holdings.filterNot { it.network.isTestnet }
        real.ifEmpty { holdings }
            .groupBy { it.network }
            .map { (network, held) -> network to held.sumOf { it.total } }
            .sortedWith(compareByDescending<Pair<WalletNetworkId, BigDecimal>> { it.second }.thenBy { networks.indexOf(it.first) })
    }

    val rings: PortfolioRings by lazy { PortfolioRings.ofPlaces(places.map { it.first to it.second.toDouble() }) }
}

/** Pure portfolio arithmetic. Nothing here reads storage, keys or the network. */
object PortfolioCalculator {

    private val singleNetworks = WalletNetworkId.entries.map { listOf(it) }

    /** Why [holding] is not counted, or null when it is. */
    fun exclusion(holding: PortfolioHolding): Exclusion? = when {
        holding.network.isTestnet -> Exclusion.TESTNET
        holding.hidden -> Exclusion.HIDDEN
        !holding.priced -> Exclusion.UNPRICED
        else -> null
    }

    /** Amount × the asset's own price, for a counted holding only. A group never lends a price. */
    fun countedFiat(holding: PortfolioHolding): Double? =
        if (holding.priced) holding.fiatContribution else null

    /**
     * [amount] of a counted holding's token × its own price: the value a row prices for exactly the amount it shows
     * (what can be sent, say, rather than all that is held).
     */
    fun countedFiat(holding: PortfolioHolding, amount: BigDecimal): Double? =
        if (holding.priced) fiatValue(holding.token, amount) else null

    internal fun fiatValue(token: PortfolioToken, amount: BigDecimal): Double? {
        val price = token.price ?: return null
        if (!price.isFinite() || price < 0.0) return null
        return (amount.toDouble() * price).takeIf { it.isFinite() }
    }

    /** Fiat change over 24 h of a counted holding, from its token's own price change. */
    fun countedChange(holding: PortfolioHolding): Double? {
        val fiat = countedFiat(holding) ?: return null
        return countedChange(fiat, holding.token.change24h)
    }

    private fun countedChange(fiat: Double, change: Double?): Double? {
        if (change == null || !change.isFinite() || 1 + change <= 0.0) return null
        return (fiat - fiat / (1 + change)).takeIf { it.isFinite() }
    }

    /** Totals of one wallet's holdings, with that wallet's own hidden choices. */
    fun totals(holdings: List<PortfolioHolding>): PortfolioTotals {
        var fiat = 0.0
        var change = 0.0
        var changeKnown = false
        var hidden = 0
        var unpriced = 0
        var testnet = 0
        var priced = 0
        holdings.forEach { holding ->
            when (exclusion(holding)) {
                Exclusion.HIDDEN -> hidden++
                Exclusion.UNPRICED -> unpriced++
                Exclusion.TESTNET -> testnet++
                null -> {
                    priced++
                    val value = holding.fiatContribution
                    fiat += value
                    countedChange(value, holding.token.change24h)?.let {
                        change += it
                        changeKnown = true
                    }
                }
            }
        }
        return PortfolioTotals(fiat, change, changeKnown, hidden, unpriced, testnet, priced)
    }

    /** One wallet's totals; a wallet that could not be read yet is named, so it never reads as zero. */
    fun walletTotals(snapshot: PortfolioSnapshot, walletId: String): PortfolioTotals =
        totals(snapshot.holdingsForWallet(walletId))
            .copy(unread = if (snapshot.sync[walletId]?.unread == true) 1 else 0)

    /** All wallets total = Σ each wallet's own total; the exclusions are summed too. */
    fun scopeTotals(snapshot: PortfolioSnapshot, walletIds: Collection<String>): PortfolioTotals =
        walletIds.distinct()
            .map { id -> walletTotals(snapshot, id) }
            .fold(PortfolioTotals.ZERO, PortfolioTotals::plus)

    /** All wallets appears only with two or more wallets and is their default. */
    fun effectiveScope(requested: PortfolioScope?, walletCount: Int): PortfolioScope =
        if (walletCount >= 2) requested ?: PortfolioScope.ALL else PortfolioScope.SELECTED

    fun scopeWalletIds(snapshot: PortfolioSnapshot, scope: PortfolioScope): List<String> = when (scope) {
        PortfolioScope.ALL -> snapshot.wallets.map { it.id }
        PortfolioScope.SELECTED -> listOfNotNull(snapshot.selectedWallet?.id)
    }

    /** Visible holdings in scope: hidden holdings are counted out and never listed. */
    fun visibleHoldings(snapshot: PortfolioSnapshot, walletIds: Collection<String>): List<PortfolioHolding> {
        val ids = walletIds.toSet()
        return snapshot.holdings.filter { it.walletId in ids && !it.hidden }
    }

    /** Groups for [lens], largest counted value first. Their counted values add up to the scope total. */
    fun groups(
        snapshot: PortfolioSnapshot,
        walletIds: List<String>,
        lens: PortfolioLens,
    ): List<PortfolioGroup> = groups(snapshot, walletIds, lens) {}

    /** Collect the network chart in the token pass. Only its totals and the first row for ties matter. */
    internal fun dashboardGroups(
        snapshot: PortfolioSnapshot,
        walletIds: List<String>,
    ): Pair<List<PortfolioGroup>, List<FanSlice>> {
        val totals = DoubleArray(WalletNetworkId.entries.size)
        val leaders = arrayOfNulls<PortfolioHolding>(totals.size)
        val tokens = groups(snapshot, walletIds, PortfolioLens.TOKENS) { holding ->
            if (holding.fiatContribution == 0.0) return@groups
            val i = holding.network.ordinal
            totals[i] += holding.fiatContribution
            val leader = leaders[i]
            if (leader == null || holdingOrder.compare(holding, leader) < 0) leaders[i] = holding
        }
        // Discarding just the overflowing network would award its share to smaller networks.
        if (totals.any { !it.isFinite() }) return tokens to emptyList()
        val networks = leaders.filterNotNull().filter { totals[it.network.ordinal] > 0.0 }
        if (networks.isEmpty()) return tokens to emptyList()
        if (networks.size > PortfolioSlots.SLOT_COUNT) {
            // Preserve Other if the directory ever grows past the number of slots.
            return tokens to fan(groups(snapshot, walletIds, PortfolioLens.NETWORKS))
        }
        // As in the full network lens, equal totals follow the leading token, then the network id.
        val ranked = networks.sortedWith(
            compareByDescending<PortfolioHolding> { totals[it.network.ordinal] }
                .thenBy { AssetHolder.position(it.token.id) }
                .thenBy { it.token.symbol }
                .thenBy { it.network.wireId }
        )
        val weights = ranked.map { totals[it.network.ordinal] }
        val rays = FanAllocation.largestRemainder(weights)
        return tokens to ranked.mapIndexed { i, holding -> FanSlice(holding.network.wireId, weights[i], rays[i]) }
    }

    private inline fun groups(
        snapshot: PortfolioSnapshot,
        walletIds: List<String>,
        lens: PortfolioLens,
        onVisible: (PortfolioHolding) -> Unit,
    ): List<PortfolioGroup> {
        if (walletIds.isEmpty()) return emptyList()
        val walletOrder = GroupWalletOrder(walletIds)
        val grouped = linkedMapOf<String, MutableList<PortfolioHolding>>()
        // Even an empty wallet has a row in the wallets lens.
        if (lens == PortfolioLens.WALLETS) {
            for (id in walletIds) grouped.getOrPut(id) { ArrayList() }
        }
        var total = 0.0
        forEachVisibleHolding(snapshot, walletIds, walletOrder) { holding ->
            // Sum in source order, including when the groups interleave.
            total += holding.fiatContribution
            onVisible(holding)
            val key = when (lens) {
                PortfolioLens.TOKENS -> holding.token.id
                PortfolioLens.NETWORKS -> holding.network.wireId
                PortfolioLens.WALLETS -> holding.walletId
            }
            grouped.getOrPut(key) { ArrayList() }.add(holding)
        }
        val result = grouped.mapTo(ArrayList(grouped.size)) { (key, holdings) ->
            makeGroup(key, lens, holdings, total, walletOrder)
        }
        result.sortWith(
            compareByDescending<PortfolioGroup> { it.countedFiat }
                .thenBy { it.testnetOnly }
                .thenBy { if (lens == PortfolioLens.WALLETS) walletOrder.ranks.getValue(it.key) else 0 }
                // Without prices: the app's own order of the known tokens (XOR first), then by name.
                .thenBy { group -> AssetHolder.position(group.holdings.firstOrNull()?.token?.id.orEmpty()) }
                .thenBy { group -> group.holdings.firstOrNull()?.token?.symbol ?: group.key }
                .thenBy { it.key }
        )
        return result
    }

    private inline fun forEachVisibleHolding(
        snapshot: PortfolioSnapshot,
        walletIds: List<String>,
        order: GroupWalletOrder,
        action: (PortfolioHolding) -> Unit,
    ) {
        val partition = walletIds.singleOrNull()?.let(snapshot::indexedHoldingsForWallet)
        if (partition == null) {
            for (holding in snapshot.holdings) {
                if (holding.hidden || holding.walletId !in order.ranks) continue
                action(holding)
            }
        } else {
            for (holding in partition) {
                if (!holding.hidden) action(holding)
            }
        }
    }

    private fun makeGroup(
        key: String,
        lens: PortfolioLens,
        holdings: MutableList<PortfolioHolding>,
        scopeFiat: Double,
        walletOrder: GroupWalletOrder,
    ): PortfolioGroup {
        val firstMainnet = holdings.firstOrNull { !it.network.isTestnet }
        val testnetOnly = holdings.isNotEmpty() && firstMainnet == null
        val token = if (lens == PortfolioLens.TOKENS) (firstMainnet ?: holdings.first()).token else null
        val networks = EnumSet.noneOf(WalletNetworkId::class.java)
        var counted = 0.0
        var amount = BigDecimal.ZERO
        for (holding in holdings) {
            counted += holding.fiatContribution
            if (token != null && (testnetOnly || !holding.network.isTestnet)) amount += holding.total
            walletOrder.include(holding.walletId)
            networks.add(holding.network)
        }
        // These rows belong to this group. Sort after reading metadata and sums in source order.
        holdings.sortWith(holdingOrder)
        return PortfolioGroup(
            key = key,
            lens = lens,
            locationToken = token,
            holdings = holdings,
            countedFiat = counted,
            share = if (scopeFiat.isFinite() && scopeFiat > 0.0) counted / scopeFiat else 0.0,
            amount = amount,
            testnetOnly = testnetOnly,
            walletIds = walletOrder.takeMembers(),
            networks = when (networks.size) {
                0 -> emptyList()
                1 -> singleNetworks[holdings.first().network.ordinal]
                PORTFOLIO_NETWORKS.size -> PORTFOLIO_NETWORKS
                else -> PORTFOLIO_NETWORKS.filter { it in networks }
            },
        )
    }

    /** Scratch space for one grouping call. Only the distinct ranks touched by a group are sorted and reset. */
    private class GroupWalletOrder(private val ids: List<String>) {
        val ranks = HashMap<String, Int>().apply {
            ids.forEachIndexed { rank, id -> put(id, rank) }
        }
        private val seen = BooleanArray(ids.size)
        private val members = IntArray(ids.size)
        private var size = 0
        private var fullRoster: List<String>? = null
        private var singleWallets: Array<List<String>?>? = null

        fun include(id: String) {
            val rank = ranks.getValue(id)
            if (!seen[rank]) {
                seen[rank] = true
                members[size++] = rank
            }
        }

        fun takeMembers(): List<String> {
            if (size == 0) return emptyList()
            if (size == ids.size) {
                seen.fill(false)
                size = 0
                return fullRoster ?: Collections.unmodifiableList(ids.toList()).also { fullRoster = it }
            }
            if (size == 1) {
                val rank = members[0]
                seen[rank] = false
                size = 0
                val singles = singleWallets ?: arrayOfNulls<List<String>>(ids.size).also { singleWallets = it }
                return singles[rank] ?: listOf(ids[rank]).also { singles[rank] = it }
            }
            members.sort(0, size)
            val result = List(size) { index ->
                val rank = members[index]
                seen[rank] = false
                ids[rank]
            }
            size = 0
            return result
        }
    }

    internal val holdingOrder = Comparator<PortfolioHolding> { a, b -> b.fiatContribution.compareTo(a.fiatContribution) }
        .thenBy { it.network.isTestnet }
        .thenByDescending { it.total }
        .thenBy { PORTFOLIO_NETWORKS.indexOf(it.network) }
        .thenBy { it.walletId }

    /** Largest counted value first; then mainnet before testnet; then the larger amount. */
    fun sortHoldings(holdings: List<PortfolioHolding>): List<PortfolioHolding> = holdings.sortedWith(holdingOrder)

    /**
     * The fan: at most [maxSlots] groups plus Other, largest first, one ray per percent of the
     * counted value with largest-remainder rounding so the rays always add up to 100.
     */
    fun fan(groups: List<PortfolioGroup>, maxSlots: Int = PortfolioSlots.SLOT_COUNT): List<FanSlice> {
        val ranked = rankedForFan(groups)
        val top = ArrayList<PortfolioGroup>(maxSlots.coerceIn(0, groups.size))
        var other = 0.0
        for (group in ranked) {
            val value = group.countedFiat
            if (!(value > 0.0)) continue
            if (top.size < maxSlots) top.add(group) else other += value
        }
        if (top.isEmpty() && other == 0.0) return emptyList()
        require(maxSlots >= 0)
        val weights = top.mapTo(ArrayList<Double>(top.size + 1)) { it.countedFiat }
        if (other > 0.0) {
            val largest = top.firstOrNull()?.countedFiat ?: ranked.first { it.countedFiat > 0.0 }.countedFiat
            if (other == Double.POSITIVE_INFINITY && largest.isFinite()) {
                // The tail can overflow before Hamilton rounding sees it. Scale all shares in the same units.
                for (i in weights.indices) weights[i] = weights[i] / largest
                weights.add(ranked.asSequence().filter { it.countedFiat > 0.0 }.drop(top.size).sumOf { it.countedFiat / largest })
            } else weights.add(other)
        }
        val rays = FanAllocation.largestRemainder(weights)
        return List(rays.size) { i ->
            if (i < top.size) FanSlice(top[i].key, top[i].countedFiat, rays[i]) else FanSlice(null, other, rays[i])
        }
    }

    private fun rankedForFan(groups: List<PortfolioGroup>): List<PortfolioGroup> {
        var previous = Double.POSITIVE_INFINITY
        for (group in groups) {
            val value = group.countedFiat
            if (!(value > 0.0)) continue
            if (value > previous) return groups.filter { it.countedFiat > 0.0 }.sortedByDescending { it.countedFiat }
            previous = value
        }
        return groups
    }

    /** Each wallet's own total and freshness, in account order. */
    fun walletSummaries(snapshot: PortfolioSnapshot, nowMillis: Long): List<WalletSummary> =
        snapshot.wallets.map { wallet ->
            val holdings = snapshot.holdingsForWallet(wallet.id)
            WalletSummary(
                wallet = wallet,
                totals = walletTotals(snapshot, wallet.id),
                freshness = PortfolioFreshness.of(snapshot.sync[wallet.id], snapshot.connected, nowMillis, snapshot.nodeUp),
                networks = PORTFOLIO_NETWORKS.filter { network ->
                    holdings.any { it.network == network && !it.hidden }
                },
            )
        }

    /** The chart needs only its five largest wallets. Ties follow the roster's last index for each id. */
    fun walletSlotRanking(wallets: List<WalletSummary>): List<String> {
        val order = compareByDescending<WalletSummary> { it.totals.fiat }
            .thenBy { it.networks.isNotEmpty() && it.networks.all { network -> network.isTestnet } }
        val top = ArrayList<WalletSummary>(PortfolioSlots.SLOT_COUNT)
        val seen = HashSet<String>()
        for (wallet in wallets.asReversed()) {
            if (!seen.add(wallet.wallet.id)) continue
            val pos = top.indexOfFirst { order.compare(wallet, it) <= 0 }
            if (pos >= 0) {
                if (top.size == PortfolioSlots.SLOT_COUNT) top.removeAt(top.lastIndex)
                top.add(pos, wallet)
            } else if (top.size < PortfolioSlots.SLOT_COUNT) {
                top.add(wallet)
            }
        }
        return top.map { it.wallet.id }
    }

    /**
     * The scope's freshness is its worst wallet's: offline, partial, reading, saved, then live.
     * Among equals the oldest sync wins, and every unreachable network is named.
     */
    fun worstFreshness(
        snapshot: PortfolioSnapshot,
        walletIds: Collection<String>,
        nowMillis: Long,
    ): WalletFreshness? {
        val states = walletIds.distinct().map {
            PortfolioFreshness.of(snapshot.sync[it], snapshot.connected, nowMillis, snapshot.nodeUp)
        }
        return worstFreshness(states)
    }

    internal fun worstFreshness(states: List<WalletFreshness>): WalletFreshness? {
        if (states.size <= 1) return states.firstOrNull()
        val worst = states.maxWithOrNull(
            compareBy<WalletFreshness> { it.kind.severity }
                .thenByDescending { it.updatedAtMillis ?: Long.MIN_VALUE }
        ) ?: return null
        return worst.copy(unreachable = states.flatMapTo(linkedSetOf()) { it.unreachable })
    }

    /** "Where it lives" for one token, or null when the scope holds none of it. */
    fun tokenLocations(
        snapshot: PortfolioSnapshot,
        walletIds: List<String>,
        tokenId: String,
    ): TokenLocations? {
        val walletOrder = GroupWalletOrder(walletIds)
        val holdings = ArrayList<PortfolioHolding>()
        var total = 0.0
        forEachVisibleHolding(snapshot, walletIds, walletOrder) { holding ->
            total += holding.fiatContribution
            if (holding.token.id == tokenId) holdings.add(holding)
        }
        if (holdings.isEmpty()) return null
        return makeGroup(tokenId, PortfolioLens.TOKENS, holdings, total, walletOrder).tokenLocations()
    }
}

/** Largest-remainder (Hamilton) rounding of shares into whole rays. */
object FanAllocation {
    const val RAYS = 100

    fun largestRemainder(values: List<Double>, total: Int = RAYS): List<Int> {
        val positive = values.map { if (it.isFinite() && it > 0.0) it else 0.0 }
        val scale = positive.maxOrNull() ?: 0.0
        if (scale <= 0.0 || total <= 0) return positive.map { 0 }
        // Normalize before summing: individually finite holdings can overflow their total.
        val normalized = positive.map { it / scale }
        val sum = normalized.sum()
        val quotas = normalized.map { it / sum * total }
        val result = quotas.map { kotlin.math.floor(it).toInt() }.toMutableList()
        var remaining = total - result.sum()
        val order = quotas.indices.sortedWith(
            compareByDescending<Int> { quotas[it] - result[it] }
                .thenByDescending { positive[it] }
                .thenBy { it }
        )
        for (index in order) {
            if (remaining <= 0) break
            if (positive[index] <= 0.0) continue
            result[index] += 1
            remaining -= 1
        }
        return result
    }
}

/**
 * Honest sync states (portfolio-view SPEC §3.2 and §6). The selected wallet is kept current by the
 * app's live subscription; other wallets are read while the dashboard is visible, at most once a
 * minute, and show their age when a read is older than [LIVE_WINDOW_MS] or failed, and whenever the
 * node is not answering.
 */
object PortfolioFreshness {
    const val REFRESH_INTERVAL_MS = 60_000L
    const val LIVE_WINDOW_MS = 2 * REFRESH_INTERVAL_MS

    /** The app reads prices every 20 s while it is open; this long without one, the service is gone. */
    const val PRICES_OLD_AFTER_MS = 10 * REFRESH_INTERVAL_MS

    /** These prices are the last the service gave, not current ones. */
    fun pricesAreOld(readAtMillis: Long?, nowMillis: Long): Boolean =
        readAtMillis != null && nowMillis - readAtMillis > PRICES_OLD_AFTER_MS

    /**
     * A read that finishes just after the dashboard's clock ticked is stamped a moment "later" than
     * that tick. Up to this much is the same moment; beyond it the device clock went back.
     */
    const val CLOCK_SKEW_MS = 30_000L

    /**
     * [nodeUp] is whether the node answers now. While it does not (the app is connecting or reconnecting) nothing
     * is live, however recently it was read: the numbers are saved ones and show their age.
     */
    fun of(sync: WalletSync?, connected: Boolean, nowMillis: Long, nodeUp: Boolean = true): WalletFreshness {
        val updatedAt = sync?.refreshedAtMillis
        val unreachable = sync?.unreachable.orEmpty()
        val kind = when {
            !connected -> FreshnessKind.OFFLINE
            unreachable.isNotEmpty() -> FreshnessKind.PARTIAL
            sync?.unread == true -> FreshnessKind.READING
            !nodeUp -> FreshnessKind.SAVED
            sync?.live == true -> FreshnessKind.LIVE
            updatedAt != null && isRecent(updatedAt, nowMillis) -> FreshnessKind.LIVE
            else -> FreshnessKind.SAVED
        }
        return WalletFreshness(kind, updatedAt, unreachable)
    }

    private fun isRecent(updatedAt: Long, nowMillis: Long): Boolean =
        if (nowMillis >= updatedAt) {
            nowMillis - updatedAt in 0..LIVE_WINDOW_MS
        } else {
            updatedAt - nowMillis in 0..CLOCK_SKEW_MS
        }

    /** True when a wallet has not been read for [REFRESH_INTERVAL_MS]: the rate limit of re-reads. */
    fun isDue(lastReadMillis: Long?, nowMillis: Long): Boolean =
        lastReadMillis == null || nowMillis < lastReadMillis || nowMillis - lastReadMillis !in 0 until REFRESH_INTERVAL_MS
}
