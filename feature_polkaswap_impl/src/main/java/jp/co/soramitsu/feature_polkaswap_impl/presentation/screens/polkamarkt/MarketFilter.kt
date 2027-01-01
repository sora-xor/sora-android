package jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.polkamarkt

import jp.co.soramitsu.feature_blockexplorer_api.data.PolkamarktMarket
import jp.co.soramitsu.feature_polkaswap_impl.data.repository.PolkamarktWebContract

internal fun marketTitle(title: String?, marketId: Long?): String =
    title?.takeIf(String::isNotBlank) ?: "Market ${marketId ?: "—"}"

/** Only inputs that can change the visible catalog belong in the Compose key. */
internal data class MarketFilter(
    private val query: String,
    private val status: String,
    private val category: String,
    private val owner: String?,
) {
    constructor(state: PolkamarktScreenState) : this(
        query = state.search.trim(),
        status = state.statusFilter,
        category = state.categoryFilter,
        owner = state.accountAddress.takeIf { state.mineOnly },
    )

    fun applyTo(markets: List<PolkamarktMarket>): List<PolkamarktMarket> {
        if (owner != null && owner.isBlank()) return emptyList()
        val allCategories = category == "all"
        if (owner == null && status == "all" && allCategories && query.isEmpty()) return markets

        // Many rows share one wire status. Normalize and test each distinct value once per scan.
        val statuses = if (status == "all") null else HashMap<String?, Boolean>()
        fun matchesStatus(value: String?): Boolean = statuses?.getOrPut(value) {
            PolkamarktWebContract.matchesStatusFilter(value, status)
        } ?: true

        return markets.filter { market ->
            // Reject ineligible rows before scanning their descriptions. Only ownership requires exact case.
            (owner == null || PolkamarktWebContract.matchesOwnerFilter(market.creator, owner, mineOnly = true)) &&
                (allCategories || market.category.equals(category, ignoreCase = true)) &&
                matchesStatus(market.status) &&
                (query.isEmpty() || marketTitle(market.title, market.marketId).matchesQuery() ||
                    market.description.matchesQuery() || market.category.matchesQuery() ||
                    market.status.matchesQuery() || market.creator.matchesQuery())
        }
    }

    private fun String?.matchesQuery(): Boolean =
        this != null && query.length <= length && contains(query, ignoreCase = true)
}
