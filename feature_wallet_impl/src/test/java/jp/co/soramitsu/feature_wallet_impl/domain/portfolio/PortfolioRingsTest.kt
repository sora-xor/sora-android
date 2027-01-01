package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.nexus.WalletNetworkId.MINAMOTO
import jp.co.soramitsu.common.nexus.WalletNetworkId.SORA2
import jp.co.soramitsu.common.nexus.WalletNetworkId.TAIRA
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.MAIN
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.SAVINGS
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.holding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.kxor
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.token
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.valToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.xor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hero's rings: the same value as the total, each token laid along the network it is on. */
class PortfolioRingsTest {

    private fun rings(holdings: List<PortfolioHolding>): PortfolioRings {
        val snapshot = PortfolioFixtures.snapshot(holdings, wallets = listOf(MAIN))
        val groups = PortfolioCalculator.groups(snapshot, listOf(MAIN), PortfolioLens.TOKENS)
        val networks = PortfolioCalculator.groups(snapshot, listOf(MAIN), PortfolioLens.NETWORKS)
        return PortfolioRings.of(groups, PortfolioCalculator.fan(groups), PortfolioCalculator.fan(networks))
    }

    /** On SORA2 $400 of XOR and $100 of VAL, on SORA Nexus $300 of XOR. */
    private val twoNetworks = listOf(
        holding(MAIN, xor, "100000"),
        holding(MAIN, valToken, "1000"),
        holding(MAIN, xor, "75000", network = MINAMOTO),
    )

    private fun stretch(network: WalletNetworkId, vararg values: Double) =
        RingStretch(network, values.mapIndexed { index, value -> "${network.wireId}-$index" to value })

    private fun assertCloses(ring: List<RingPiece>) {
        assertEquals(0.0, ring.first().start, 1e-9)
        assertEquals(1.0, ring.last().end, 1e-9)
        ring.zipWithNext { piece, next -> assertEquals(piece.end, next.start, 1e-9) }
    }

    @Test
    fun `the outer ring lays each token along the network it is on`() {
        val rings = rings(twoNetworks)
        assertEquals(listOf(SORA2, MINAMOTO), rings.networks.map { it.network })
        assertEquals(listOf(xor.id, valToken.id, xor.id), rings.groups.map { it.key })
        assertEquals(listOf(SORA2, SORA2, MINAMOTO), rings.groups.map { it.network })
        listOf(0.5, 0.125, 0.375).zip(rings.groups).forEach { (sweep, piece) -> assertEquals(sweep, piece.sweep, 1e-9) }
        // A network spans exactly what lies on it, and the two rings close together.
        assertEquals(0.625, rings.networks[0].sweep, 1e-9)
        assertEquals(0.625, rings.networks[1].start, 1e-9)
        assertCloses(rings.groups)
        assertCloses(rings.networks)
    }

    @Test
    fun `only counted value is laid`() {
        val rings = rings(
            listOf(
                holding(MAIN, xor, "100"),
                holding(MAIN, valToken, "1000", hidden = true),
                holding(MAIN, kxor, "5"),
                holding(MAIN, xor, "1000000", network = TAIRA),
            ),
        )
        assertEquals(listOf(xor.id), rings.groups.map { it.key })
        assertEquals(listOf(SORA2.wireId), rings.networks.map { it.key })
        assertTrue(rings(listOf(holding(MAIN, xor, "5", network = TAIRA), holding(MAIN, kxor, "5"))).isEmpty)
        assertTrue(rings(emptyList()).isEmpty)
    }

    @Test
    fun `what is past the fan's five tokens is laid as Other`() {
        val many = (1..8).map { holding(MAIN, token("t$it", "T$it", 1.0), "${it * 10}") }
        val rings = rings(many)
        assertEquals(listOf("t8", "t7", "t6", "t5", "t4", PortfolioRings.OTHER), rings.groups.map { it.key })
        assertEquals((10 + 20 + 30) / 360.0, rings.groups.last().sweep, 1e-9)
    }

    @Test
    fun `Other includes only the smaller holdings on each network`() {
        val top = (1..5).map { holding(MAIN, token("t$it", "T$it", 1.0), "10") }
        val small = token("a", "A", 1.0)
        val rings = rings(top + listOf(
            holding(MAIN, small, "2"),
            holding(MAIN, small, "3", network = MINAMOTO),
            holding(MAIN, token("b", "B", 1.0), "1", network = MINAMOTO),
        ))
        val other = rings.groups.filter { it.key == PortfolioRings.OTHER }
        assertEquals(listOf(SORA2, MINAMOTO), other.map { it.network })
        assertEquals(2.0 / 56, other.first().sweep, 1e-9)
        assertEquals(4.0 / 56, other.last().sweep, 1e-9)
    }

    @Test
    fun `drawing both networks visits each holding only once`() {
        val snapshot = PortfolioFixtures.snapshot(twoNetworks, wallets = listOf(MAIN))
        val (groups, networks) = PortfolioCalculator.dashboardGroups(snapshot, listOf(MAIN))
        val fan = PortfolioCalculator.fan(groups)
        var reads = 0
        val counted = groups.map { group ->
            group.copy(holdings = object : AbstractList<PortfolioHolding>() {
                override val size: Int get() = group.holdings.size
                override fun get(index: Int): PortfolioHolding {
                    reads++
                    return group.holdings[index]
                }
            })
        }
        assertEquals(rings(twoNetworks), PortfolioRings.of(counted, fan, networks))
        assertEquals(twoNetworks.size, reads)
    }

    @Test
    fun `Other sums each token group before combining it with a much larger token`() {
        val small = token("small", "SMALL", 1.0)
        val holdings = listOf(
            holding(MAIN, token("top", "TOP", 1.0), "12000000000000000"),
            holding(MAIN, token("large", "LARGE", 1.0), "10000000000000000"),
            holding(MAIN, small, "1"),
            holding(SAVINGS, small, "1"),
        )
        val wallets = listOf(MAIN, SAVINGS)
        val (groups, networks) = PortfolioCalculator.dashboardGroups(PortfolioFixtures.snapshot(holdings, wallets), wallets)
        val fan = PortfolioCalculator.fan(groups, maxSlots = 1)
        val expected = PortfolioRings.lay(
            listOf(RingStretch(SORA2, listOf("top" to 1.2e16, PortfolioRings.OTHER to (1.0e16 + 2.0)))),
        )
        assertEquals(expected, PortfolioRings.of(groups, fan, networks))
    }

    @Test
    fun `an overflowing token cannot make a smaller holding appear to own the whole ring`() {
        val huge = token("huge", "HUGE", Double.MAX_VALUE)
        val holdings = listOf(
            holding(MAIN, huge, "1"),
            holding(SAVINGS, huge, "1"),
            holding(MAIN, valToken, "10", network = MINAMOTO),
        )
        val wallets = listOf(MAIN, SAVINGS)
        val snapshot = PortfolioFixtures.snapshot(holdings, wallets)
        val tokens = PortfolioCalculator.groups(snapshot, wallets, PortfolioLens.TOKENS)
        val networks = PortfolioCalculator.groups(snapshot, wallets, PortfolioLens.NETWORKS)
        assertTrue(PortfolioRings.of(tokens, PortfolioCalculator.fan(tokens), PortfolioCalculator.fan(networks)).isEmpty)
    }

    @Test
    fun `pieces too narrow to see are left out and the rest closes the ring`() {
        val rings = PortfolioRings.lay(listOf(stretch(SORA2, 900.0, 97.0, 0.5, 0.0), stretch(MINAMOTO, 2.5)))
        assertEquals(listOf("sora2-0", "sora2-1").map { it.replace("sora2", SORA2.wireId) }, rings.groups.map { it.key })
        assertEquals(listOf(SORA2), rings.networks.map { it.network })
        assertCloses(rings.groups)
        assertCloses(rings.networks)
    }

    @Test
    fun `nothing of value lays nothing, and the least value is a whole ring`() {
        assertTrue(PortfolioRings.lay(emptyList()).isEmpty)
        assertTrue(PortfolioRings.lay(listOf(stretch(SORA2, 0.0, -3.0, Double.NaN, Double.POSITIVE_INFINITY))).isEmpty)
        assertEquals(listOf(1.0), PortfolioRings.lay(listOf(stretch(SORA2, 1e-12))).groups.map { it.sweep })
        // Values whose sum is past what a number holds are still shares of a ring.
        val huge = PortfolioRings.lay(listOf(stretch(SORA2, Double.MAX_VALUE, Double.MAX_VALUE)))
        assertEquals(listOf(0.5, 0.5), huge.groups.map { it.sweep })
    }

    @Test
    fun `past the limit the smallest pieces go, whichever network they are on`() {
        val many = DoubleArray(9) { (it + 1) * 10.0 }
        val rings = PortfolioRings.lay(listOf(stretch(SORA2, *many), stretch(MINAMOTO, *many)))
        assertEquals(PortfolioRings.GROUP_LIMIT, rings.groups.size)
        val kept = (3..8).map { "${SORA2.wireId}-$it" } + (3..8).map { "${MINAMOTO.wireId}-$it" }
        assertEquals(kept, rings.groups.map { it.key })
        rings.networks.forEach { assertEquals(0.5, it.sweep, 1e-9) }
        assertCloses(rings.groups)
    }

    @Test
    fun `a highlighted network keeps what lies on it and a token keeps its networks`() {
        val rings = rings(twoNetworks)
        fun lit(key: String?) = rings.groups.map { rings.isLit(it, key) } to rings.networks.map { rings.isLit(it, key) }
        assertEquals(listOf(true, true, true) to listOf(true, true), lit(null))
        assertEquals(listOf(false, false, true) to listOf(false, true), lit(MINAMOTO.wireId))
        assertEquals(listOf(false, true, false) to listOf(true, false), lit(valToken.id))
        assertEquals(listOf(true, false, true) to listOf(true, true), lit(xor.id))
    }

    @Test
    fun `the layout changes with the pieces and not with what they are worth`() {
        val rings = rings(twoNetworks)
        val dearer = rings(twoNetworks.map { it.copy(token = it.token.copy(price = it.token.price!! * 1.5)) })
        assertEquals(rings.layout, dearer.layout)
        assertFalse(rings.layout == rings(twoNetworks.drop(1)).layout)
        assertEquals("", PortfolioRings.EMPTY.layout)
    }

    @Test
    fun `an invalid angle cannot select the final piece`() {
        val rings = rings(twoNetworks)
        for (turn in listOf(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull(rings.pieceAt(rings.groups, turn))
            assertNull(rings.pieceAt(rings.networks, turn))
        }
    }

    @Test
    fun `every turn of a ring leads to the piece that lies there`() {
        val rings = rings(twoNetworks)
        assertEquals(xor.id, rings.pieceAt(rings.groups, 0.0)?.key)
        assertEquals(valToken.id, rings.pieceAt(rings.groups, 0.5)?.key)
        assertEquals(MINAMOTO, rings.pieceAt(rings.groups, 0.625)?.network)
        assertEquals(MINAMOTO.wireId, rings.pieceAt(rings.networks, 0.9999999999)?.key)
        // A turn a rounding error past the last piece is still that piece.
        assertEquals(MINAMOTO.wireId, rings.pieceAt(rings.networks, 1.0)?.key)
    }

    private fun places(vararg holdings: PortfolioHolding): TokenLocations =
        PortfolioCalculator.tokenLocations(PortfolioFixtures.snapshot(holdings.toList()), listOf(MAIN, SAVINGS), xor.id)!!

    @Test
    fun `a token's ring is divided among the networks that hold it, all wallets together`() {
        val held = places(
            holding(MAIN, xor, "100", network = MINAMOTO), holding(MAIN, xor, "500"), holding(SAVINGS, xor, "400"),
            holding(MAIN, xor, "9000", network = TAIRA),
        )
        assertEquals(listOf(SORA2, MINAMOTO), held.places.map { it.first })
        assertEquals(listOf(900, 100), held.places.map { it.second.toInt() })
        assertEquals(listOf(SORA2.wireId, MINAMOTO.wireId), held.rings.groups.map { it.key })
        assertEquals(0.9, held.rings.groups.first().sweep, 1e-9)
        assertCloses(held.rings.groups)
        assertTrue("one ring says it", held.rings.networks.isEmpty())
    }

    @Test
    fun `test money is on a token's ring only where there is nothing else, and no price is needed`() {
        assertEquals(listOf(TAIRA), places(holding(MAIN, xor, "5", network = TAIRA)).places.map { it.first })
        val unpriced = PortfolioCalculator.tokenLocations(PortfolioFixtures.snapshot(listOf(holding(MAIN, kxor, "7"))), listOf(MAIN), kxor.id)!!
        assertEquals(1.0, unpriced.rings.groups.single().sweep, 0.0)
    }
}
