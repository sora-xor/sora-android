package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import java.math.BigDecimal
import java.util.Collections
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.nexus.WalletNetworkTag
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Lenses over the portfolio list and the hero fan (portfolio-view SPEC §4). */
enum class PortfolioLens(val key: String) {
    TOKENS("tokens"),
    NETWORKS("networks"),
    WALLETS("wallets");

    companion object {
        fun fromKey(key: String?): PortfolioLens? = entries.firstOrNull { it.key == key }
    }
}

/** Scope of the dashboard: every wallet together, or the selected wallet alone. */
enum class PortfolioScope(val key: String) {
    ALL("all"),
    SELECTED("selected");

    companion object {
        fun fromKey(key: String?): PortfolioScope? = entries.firstOrNull { it.key == key }
    }
}

/** A SORA account (wallet) of this app. [id] is its SORA2 address. */
data class PortfolioWallet(
    val id: String,
    val name: String,
    val selected: Boolean,
)

/**
 * A token as the app prices it. [price] is in the app's selected fiat currency and is null when
 * the app has no price for it; [change24h] is a fraction (0.034 is +3.4 %).
 */
@Serializable
data class PortfolioToken(
    val id: String,
    val symbol: String,
    val name: String,
    val iconUri: String? = null,
    val precision: Int,
    val price: Double? = null,
    @SerialName("change") val change24h: Double? = null,
)

/**
 * One token on one network in one wallet. [total] is the asset's total balance as the app defines
 * it; [transferable] is the part the wallet can send now. [hidden] is the user's own visibility
 * choice for this wallet. [address] is the wallet's account on [network].
 */
data class PortfolioHolding(
    val walletId: String,
    val network: WalletNetworkId,
    val token: PortfolioToken,
    val total: BigDecimal,
    val transferable: BigDecimal,
    val hidden: Boolean,
    val address: String,
    val sendAvailable: Boolean = true,
) {
    // The same immutable balance is compared and summed several times in one dashboard update.
    // Keep its numeric contribution here; exclusion still distinguishes unknown from priced zero.
    internal val fiatContribution: Double
    internal val priced: Boolean

    init {
        val value = if (network.isTestnet || hidden) null else PortfolioCalculator.fiatValue(token, total)
        priced = value != null
        fiatContribution = value ?: 0.0
    }

    val key: String
        get() = "$walletId|${network.wireId}|${token.id}"

    /** Compare the serialized key in place, including any separators inside either identifier. */
    internal fun matchesKey(key: String): Boolean {
        val networkId = network.wireId
        if (key.length.toLong() != walletId.length.toLong() + networkId.length + token.id.length + 2) return false
        val networkStart = walletId.length + 1
        return key[walletId.length] == '|' && key[networkStart + networkId.length] == '|' &&
            key.startsWith(walletId) && key.startsWith(networkId, networkStart) && key.endsWith(token.id)
    }

    /** Reserved, frozen or bonded: whatever the app counts in the total but cannot send now. */
    val locked: BigDecimal
        get() = (total - transferable).max(BigDecimal.ZERO)
}

/** Why a holding is not part of the total. */
enum class Exclusion { HIDDEN, UNPRICED, TESTNET }

/** Sync state of a wallet, from best to worst. READING: nothing is known about it yet. */
enum class FreshnessKind(val severity: Int) {
    LIVE(0),
    SAVED(1),
    READING(2),
    PARTIAL(3),
    OFFLINE(4),
}

/** [updatedAtMillis] is the last successful sync of the wallet; [unreachable] names failed networks. */
data class WalletFreshness(
    val kind: FreshnessKind,
    val updatedAtMillis: Long?,
    val unreachable: Set<WalletNetworkId> = emptySet(),
)

/**
 * What the source knows about a wallet's sync. [live] is true for the selected wallet, which the
 * app keeps current with a live subscription; other wallets are read on demand and age. [unread]
 * says that no balance of this wallet has been read on this device yet, so having no holdings
 * means nothing: its total is unknown, not zero.
 */
data class WalletSync(
    val refreshedAtMillis: Long?,
    val unreachable: Set<WalletNetworkId> = emptySet(),
    val live: Boolean = false,
    val unread: Boolean = false,
)

/** Every wallet's holdings as one consistent picture; the input to [PortfolioCalculator]. */
data class PortfolioSnapshot(
    val wallets: List<PortfolioWallet>,
    val holdings: List<PortfolioHolding>,
    val sync: Map<String, WalletSync>,
    /** False once the node has been away for longer than a reconnect takes. */
    val connected: Boolean,
    /** Each wallet's own account per network, used to pick Move destinations. */
    val addresses: Map<String, Map<WalletNetworkId, String>>,
    /** The app's selected fiat currency sign, for formatting. */
    val fiatSymbol: String,
    /** The last saved picture, shown until the live sources have answered. Nothing acts on it. */
    val saved: Boolean = false,
    /** When the newest of the prices was read, if known. */
    val pricesReadAtMillis: Long? = null,
    /** The node answers now. False while the app connects or reconnects: what shows then was read earlier. */
    val nodeUp: Boolean = true,
    /** Present when the ordered account roster supplied this live snapshot. */
    val accountGeneration: Long? = null,
) {
    // The dashboard and its background save read the same snapshot. Partition it once,
    // retaining the original order within each wallet for sums and persisted rows.
    private val holdingsByWallet = lazy { holdings.groupBy { it.walletId } }

    internal fun holdingsForWallet(id: String): List<PortfolioHolding> = holdingsByWallet.value[id].orEmpty()

    internal fun indexedHoldingsForWallet(id: String): List<PortfolioHolding>? =
        if (holdingsByWallet.isInitialized()) holdingsForWallet(id) else null

    internal fun holding(key: String): PortfolioHolding? {
        if (holdingsByWallet.isInitialized() && holdingsByWallet.value.size > 1) {
            val first = holdings.first()
            if (first.matchesKey(key)) return first
            val walletEnd = key.indexOf('|')
            if (walletEnd < 0) return null
            val networkEnd = key.indexOf('|', walletEnd + 1)
            if (networkEnd < 0) return null
            if (key.indexOf('|', networkEnd + 1) < 0) {
                return holdingsForWallet(key.substring(0, walletEnd)).firstOrNull { it.matchesKey(key) }
            }
        }
        // A cold snapshot needs no new index. An ambiguous key must keep the first match across wallets.
        return holdings.firstOrNull { it.matchesKey(key) }
    }

    // Only Move needs this index. Keep roster order, and ignore addresses outside the roster.
    private val receiversByNetwork by lazy {
        PORTFOLIO_NETWORKS.associateWith { network ->
            wallets.filter { !addresses[it.id]?.get(network).isNullOrBlank() }
        }
    }

    internal fun receivingWallets(network: WalletNetworkId): List<PortfolioWallet> = receiversByNetwork.getValue(network)

    val selectedWallet: PortfolioWallet?
        get() = wallets.firstOrNull { it.selected }

    fun wallet(id: String): PortfolioWallet? = wallets.firstOrNull { it.id == id }

    @Volatile private var walletsById: Map<String, PortfolioWallet>? = null

    /** A large expanded list amortizes indexing its roster. Small lists keep their direct lookup. */
    internal fun walletForRow(id: String, rowCount: Int): PortfolioWallet? {
        if (wallets.size < MIN_INDEXED_WALLETS || rowCount < wallets.size) return wallet(id)
        val first = wallets.first()
        if (first.id == id) return first
        // Publish only a complete index. Concurrent first readers see equivalent immutable maps.
        val index = walletsById ?: buildMap(wallets.size) {
            for (wallet in wallets) putIfAbsent(wallet.id, wallet)
        }.also { walletsById = it }
        return index[id]
    }

    companion object {
        private const val MIN_INDEXED_WALLETS = 16
        val EMPTY = PortfolioSnapshot(emptyList(), emptyList(), emptyMap(), true, emptyMap(), "$")
    }
}

/** The wallet's main network, as the directory picks it: listed first and tagged "Main". */
val PORTFOLIO_MAIN_NETWORK: WalletNetworkId = WalletNetworkDirectory.current.mainNetwork(WalletNetworkId.entries.toSet())

/**
 * Networks in display order, from the wallet's one network directory: the main network first,
 * then the other mainnets, then testnets. Taira is the Nexus testnet; it is shown but never counted.
 */
val PORTFOLIO_NETWORKS: List<WalletNetworkId> = Collections.unmodifiableList(
    WalletNetworkDirectory.current.ordered(WalletNetworkId.entries, PORTFOLIO_MAIN_NETWORK)
)

// Testnet membership is fixed for each network, independent of runtime connectivity.
private val testnetByOrdinal = BooleanArray(WalletNetworkId.entries.size) { index ->
    WalletNetworkDirectory.current.info(WalletNetworkId.entries[index]).isTestnet
}

val WalletNetworkId.isTestnet: Boolean
    get() = testnetByOrdinal[ordinal]

/**
 * The directory's tag on a portfolio network row: Main or Testnet. The portfolio only has
 * balances on networks this build reads, so "Coming soon" (an address and nothing else) never
 * labels a row here.
 */
val WalletNetworkId.portfolioTag: WalletNetworkTag?
    get() = WalletNetworkDirectory.current.tag(this, PORTFOLIO_MAIN_NETWORK)
        ?.takeUnless { it == WalletNetworkTag.COMING_SOON }
