package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import jp.co.soramitsu.common.nexus.WalletNetworkId

/**
 * One piece of a ring of the hero's chart. [key] is what a tap on it selects: the token (or [PortfolioRings.OTHER]) on
 * the outer ring, the network's wire id on the inner one. [network] is where it lies. [start] and [sweep] are turns of
 * the ring, clockwise from the top: 0 to 1.
 */
data class RingPiece(
    val key: String,
    val network: WalletNetworkId,
    val start: Double,
    val sweep: Double,
) {
    val end: Double get() = start + sweep
    val middle: Double get() = start + sweep / 2
}

/** What lies on one network, in the order it is laid: the key of each piece and its counted value. */
data class RingStretch(val network: WalletNetworkId, val entries: List<Pair<String, Double>>)

/**
 * The hero's two rings. The inner one is the networks; the outer one is what lies on each of them, laid along that
 * network's own stretch, so a glance outwards says what is where. Together the pieces of a ring always close it.
 */
data class PortfolioRings(val groups: List<RingPiece>, val networks: List<RingPiece>) {
    val isEmpty: Boolean get() = groups.isEmpty()

    /** What the ring is made of, whatever each part is worth: the chart is laid anew when this changes. */
    val layout: String get() = groups.joinToString(",") { "${it.network.wireId}|${it.key}" }

    fun isNetwork(key: String): Boolean = networks.any { it.key == key }

    /**
     * Whether [piece] keeps its colour while [key] is highlighted: the pieces of that token and the networks it is on,
     * or that network and everything on it.
     */
    fun isLit(piece: RingPiece, key: String?): Boolean = when {
        key == null || piece.key == key -> true
        isNetwork(key) -> piece.network.wireId == key
        else -> isNetwork(piece.key) && groups.any { it.key == key && it.network == piece.network }
    }

    /** The piece of [ring] at a [turn] of it. */
    fun pieceAt(ring: List<RingPiece>, turn: Double): RingPiece? =
        ring.firstOrNull { turn >= it.start && turn < it.end } ?: ring.lastOrNull()

    companion object {
        /** The key of the pieces that are no one token's. */
        const val OTHER = "__other__"

        /** A piece narrower than this would be lost in the gap beside it and is left out. */
        const val NARROWEST = 0.006

        /** The most pieces the chart draws on each ring. */
        const val GROUP_LIMIT = 12
        const val NETWORK_LIMIT = 4

        val EMPTY = PortfolioRings(emptyList(), emptyList())

        /**
         * Lays the stretches round the ring in the order given. What is too narrow to see is left out and the rest
         * closes the ring; past the limit the smallest pieces go, whichever network they are on.
         */
        fun lay(stretches: List<RingStretch>): PortfolioRings {
            val shown = stretches.take(NETWORK_LIMIT)
            val values = shown.flatMap { stretch -> stretch.entries.map { it.second.takeIf(Double::isFinite)?.coerceAtLeast(0.0) ?: 0.0 } }
            // Normalized before they are summed: finite values can overflow their total.
            val largest = values.maxOrNull() ?: 0.0
            if (largest <= 0.0) return EMPTY
            val shares = values.map { it / largest }
            val total = shares.sum()
            val laid = shares.indices.sortedWith(compareByDescending<Int> { shares[it] }.thenBy { it })
                .take(GROUP_LIMIT)
                .filterIndexed { rank, index -> rank == 0 || shares[index] >= total * NARROWEST }
                .toSet()
            val whole = laid.sumOf { shares[it] }
            val groups = mutableListOf<RingPiece>()
            val networks = mutableListOf<RingPiece>()
            var index = 0
            var at = 0.0
            shown.forEach { stretch ->
                val from = at
                stretch.entries.forEach { (key, _) ->
                    if (index in laid) {
                        val sweep = shares[index] / whole
                        groups += RingPiece(key, stretch.network, at, sweep)
                        at += sweep
                    }
                    index++
                }
                if (at > from) networks += RingPiece(stretch.network.wireId, stretch.network, from, at - from)
            }
            return PortfolioRings(groups, networks)
        }

        /**
         * The rings of a scope: the [fan]'s slices of the token [groups], laid along the networks they are on, largest
         * network first. Only counted value is laid, as in the total.
         */
        fun of(groups: List<PortfolioGroup>, fan: List<FanSlice>, networkFan: List<FanSlice>): PortfolioRings {
            val named = fan.mapNotNullTo(mutableSetOf()) { it.key }
            val stretches = networkFan.mapNotNull { slice ->
                val network = WalletNetworkId.entries.firstOrNull { it.wireId == slice.key } ?: return@mapNotNull null
                fun valueOf(members: List<PortfolioGroup>): Double = members.sumOf { group ->
                    group.holdings.filter { it.network == network }.sumOf { PortfolioCalculator.countedFiat(it) ?: 0.0 }
                }
                val entries = fan.map { part ->
                    val key = part.key
                    if (key == null) {
                        OTHER to valueOf(groups.filter { it.key !in named })
                    } else {
                        key to valueOf(groups.filter { it.key == key })
                    }
                }
                RingStretch(network, entries.filter { it.second > 0.0 })
            }
            return lay(stretches)
        }
    }
}
