package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

/** Visible, actionable holdings in the dashboard scope, in source order until a ranking is needed. */
internal class PortfolioHoldingPicker private constructor(
    private val snapshot: PortfolioSnapshot,
    private val walletIds: List<String>,
    private val usable: (PortfolioHolding) -> Boolean,
) {
    private fun eligible(rows: Sequence<PortfolioHolding>): Sequence<PortfolioHolding> =
        rows.filter { !it.hidden && usable(it) }

    private fun scoped(): Sequence<PortfolioHolding> {
        if (walletIds.isEmpty()) return emptySequence()
        if (walletIds.size == 1) return eligible(snapshot.holdingsForWallet(walletIds.first()).asSequence())
        val ids = walletIds.toHashSet()
        return eligible(snapshot.holdings.asSequence().filter { it.walletId in ids })
    }

    fun preferred(): PortfolioHolding? {
        val selected = snapshot.selectedWallet?.id
        if (selected != null && selected in walletIds) {
            val best = eligible(snapshot.holdingsForWallet(selected).asSequence()).minWithOrNull(PortfolioCalculator.holdingOrder)
            if (best != null || walletIds.size == 1) return best
        }
        return scoped().minWithOrNull(PortfolioCalculator.holdingOrder)
    }

    fun ranked(): List<PortfolioHolding> = scoped().toMutableList().apply { sortWith(PortfolioCalculator.holdingOrder) }

    fun hasMultiple(): Boolean = scoped().drop(1).any()

    companion object {
        fun move(snapshot: PortfolioSnapshot, walletIds: List<String>) =
            PortfolioHoldingPicker(snapshot, walletIds) { PortfolioReadiness.moveBlock(snapshot, it) == null }

        fun swap(snapshot: PortfolioSnapshot, walletIds: List<String>) =
            PortfolioHoldingPicker(snapshot, walletIds) { PortfolioReadiness.swapBlock(it) == null }
    }
}
