package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import jp.co.soramitsu.common.data.PortfolioChartStorage
import jp.co.soramitsu.common.nexus.WalletNetworkId

/**
 * Stable chart slots (portfolio-view SPEC §3.1): colour follows the entity, not its rank. An entity
 * keeps its slot while it stays in the top five; a newcomer takes the lowest free slot; everything
 * else is Other. One map per scope and lens, persisted as `portfolio.slots.v1`.
 */
object PortfolioSlots {
    const val SLOT_COUNT = 5

    const val VAL_ID = PortfolioChartStorage.VAL_ID
    const val PSWAP_ID = PortfolioChartStorage.PSWAP_ID
    const val ETH_ID = PortfolioChartStorage.ETH_ID
    const val XSTUSD_ID = PortfolioChartStorage.XSTUSD_ID

    private val networkSeed: Map<String, Int> = listOf(
        WalletNetworkId.SORA2.wireId,
        WalletNetworkId.MINAMOTO.wireId,
    ).withIndex().associate { it.value to it.index }

    fun seed(lens: PortfolioLens): Map<String, Int> = when (lens) {
        PortfolioLens.TOKENS -> PortfolioChartStorage.tokenSeed
        PortfolioLens.NETWORKS -> networkSeed
        PortfolioLens.WALLETS -> emptyMap()
    }

    /** The persisted map's key for one scope and lens; a single-wallet scope is keyed by its wallet. */
    fun mapKey(scope: PortfolioScope, selectedWalletId: String?, lens: PortfolioLens): String =
        when (scope) {
            PortfolioScope.ALL -> "all"
            PortfolioScope.SELECTED -> "wallet:${selectedWalletId.orEmpty()}"
        } + "|" + lens.key

    /**
     * Assigns slots to the top [SLOT_COUNT] of [ranked] (largest first). [previous] is the stored
     * map for this scope and lens, or null on first use, when [seed] applies.
     */
    fun assign(
        previous: Map<String, Int>?,
        ranked: List<String>,
        seed: Map<String, Int>,
    ): Map<String, Int> {
        val start = previous ?: seed
        val top = ArrayList<String>(minOf(SLOT_COUNT, ranked.size))
        for (key in ranked) {
            if (key in top) continue
            top.add(key)
            if (top.size == SLOT_COUNT) break
        }
        val result = LinkedHashMap<String, Int>()
        var free = (1 shl SLOT_COUNT) - 1
        for (key in top) {
            val slot = start[key] ?: continue
            if (slot !in 0 until SLOT_COUNT) continue
            val bit = 1 shl slot
            if (free and bit == 0) continue
            result[key] = slot
            free = free and bit.inv()
        }
        for (key in top) {
            if (key in result) continue
            val slot = free.countTrailingZeroBits()
            result[key] = slot
            free = free and (1 shl slot).inv()
        }
        return result
    }
}
