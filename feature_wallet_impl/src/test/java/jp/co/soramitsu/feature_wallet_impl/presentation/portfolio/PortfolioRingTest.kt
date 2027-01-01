package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import androidx.compose.ui.geometry.Offset
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioRings
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.RingStretch
import jp.co.soramitsu.ui_core.lit.PearlChartGeometry
import jp.co.soramitsu.ui_core.lit.PearlChartRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hero's rings are the chart: every stretch of a ring leads back to its own piece. */
class PortfolioRingTest {

    private val sora2 = WalletNetworkId.SORA2
    private val nexus = WalletNetworkId.MINAMOTO

    /** SORA2 40 + 35, SORA Nexus 22 + 3: the first token is on both. */
    private val rings = PortfolioRings.lay(
        listOf(
            RingStretch(sora2, listOf("first" to 40.0, "second" to 35.0)),
            RingStretch(nexus, listOf("first" to 22.0, "third" to 3.0)),
        ),
    )
    private val rest = Offset(540f, 498f)
    private val unit = 3f
    private val tilts = listOf(0f to 0f, 1f to -1f, -0.6f to 0.8f)

    private fun pose(x: Float = 0f, y: Float = 0f) = RingPose.at(rest, x, y, unit)

    private fun tap(pose: RingPose, p: Offset, rings: PortfolioRings = this.rings) = ringPieceAt(rings, pose, p)?.key

    @Test
    fun `the rings take taps exactly where their pieces lie, at rest and tilted`() {
        tilts.forEach { (x, y) ->
            val pose = pose(x, y)
            for (percent in 0 until 100) {
                val turn = (percent + 0.5) / 100
                val token = if (percent < 40) "first" else if (percent < 75) "second" else if (percent < 97) "first" else "third"
                val network = if (percent < 75) sora2.wireId else nexus.wireId
                assertEquals("$percent at ($x, $y)", token, tap(pose, pose.point(turn, ChartRing.GROUPS)))
                assertEquals("$percent at ($x, $y)", network, tap(pose, pose.point(turn, ChartRing.NETWORKS)))
            }
        }
    }

    @Test
    fun `the mark and the sky round the rings take no taps`() {
        val pose = pose(0.5f, -0.3f)
        val edge = PearlChartGeometry.GROUP_MIDDLE + PearlChartGeometry.GROUP_HALF + SkyGeometry.TAP_SLOP
        assertNull(tap(pose, pose.center))
        assertNull(tap(pose, pose.point(0.1, ChartRing.NETWORKS, PearlChartGeometry.COLLAR_RADIUS - 1)))
        assertNull(tap(pose, pose.point(0.3, ChartRing.GROUPS, edge + 1)))
        assertNotNull(tap(pose, pose.point(0.3, ChartRing.GROUPS, edge - 1)))
        assertNull(tap(pose, pose.point(0.3, ChartRing.GROUPS), PortfolioRings.EMPTY))
        assertNull(tap(pose, pose.point(0.3, ChartRing.NETWORKS), PortfolioRings.EMPTY))
    }

    @Test
    fun `every point from the collar to the outer ring belongs to one of the rings`() {
        val pose = pose()
        var radius = PearlChartGeometry.COLLAR_RADIUS + 0.5f
        while (radius < PearlChartGeometry.GROUP_DISC) {
            assertNotNull("$radius", tap(pose, pose.point(0.2, ChartRing.NETWORKS, radius)))
            radius += 0.5f
        }
    }

    @Test
    fun `a point put on a ring at a turn is found there, whatever the lean`() {
        tilts.forEach { (x, y) ->
            val pose = pose(x, y)
            ChartRing.entries.forEach { ring ->
                var turn = 0.02
                while (turn < 1) {
                    val place = pose.place(pose.point(turn, ring), SkyGeometry.TAP_SLOP)
                    assertEquals(ring, place?.first)
                    assertEquals(turn, place?.second ?: -1.0, 1e-4)
                    turn += 0.07
                }
            }
        }
    }

    @Test
    fun `the lower a disc lies the further the lean carries it, and the mark moves with the whole stack`() {
        assertEquals(rest, pose().center)
        val leaning = pose(1f, -1f)
        val shift = leaning.center - rest
        assertEquals(SkyGeometry.STACK * unit, kotlin.math.abs(shift.x), 1e-3f)
        assertEquals(leaning.center, leaning.disc(0))
        (1 until PearlChartGeometry.DISC_LIMIT).forEach { index ->
            assertTrue(leaning.disc(index).x < leaning.disc(index - 1).x)
            assertTrue(leaning.disc(index).y > leaning.disc(index - 1).y)
        }
    }

    @Test
    fun `coins lie on the pieces that have room for them`() {
        assertEquals(listOf(true, true, true, false), rings.groups.map(::hasRoomForCoin))
    }

    @Test
    fun `a network wears its name in full, its last word, or nothing`() {
        // Six dp a letter: SORA2 needs 30, SORA Nexus 60, Nexus 30.
        val width = { text: String -> text.length * 6f }
        fun piece(of: Double, network: WalletNetworkId) = PortfolioRings.lay(
            listOf(
                RingStretch(network, listOf("a" to of)),
                RingStretch(if (network == sora2) nexus else sora2, listOf("a" to 1.0 - of)),
            ),
        ).networks.first()
        assertEquals("SORA Nexus", fittingName("SORA Nexus", piece(0.9, nexus), width = width))
        assertEquals("Nexus", fittingName("SORA Nexus", piece(0.2, nexus), width = width))
        assertEquals("SORA2", fittingName("SORA2", piece(0.2, sora2), width = width))
        assertNull(fittingName("SORA Nexus", piece(0.05, nexus), width = width))
        // The outer ring, a token's own, is longer: the same share of it has room for more of a name.
        assertNull(fittingName("SORA2", piece(0.1, sora2), ChartRing.NETWORKS, width))
        assertEquals("SORA2", fittingName("SORA2", piece(0.1, sora2), ChartRing.GROUPS, width))
    }

    @Test
    fun `the chart draws every piece the rings can hold`() {
        assertEquals(PortfolioRings.GROUP_LIMIT, PearlChartRenderer.GROUP_LIMIT)
        assertEquals(PortfolioRings.NETWORK_LIMIT, PearlChartRenderer.NETWORK_LIMIT)
    }

    @Test
    fun `the two rings and the mark never overlap`() = with(PearlChartGeometry) {
        val edges = listOf(
            MARK_RADIUS, COLLAR_RADIUS, NETWORK_MIDDLE - NETWORK_HALF, NETWORK_MIDDLE + NETWORK_HALF, NETWORK_DISC,
            GROUP_MIDDLE - GROUP_HALF, GROUP_MIDDLE + GROUP_HALF, GROUP_DISC, BASE_RADIUS,
        ) + (4 until DISC_LIMIT).map(::radius)
        assertEquals(edges.sorted().distinct(), edges)
    }

    @Test
    fun `every disc has its radius, and each ring round the base is a little wider than the last`() = with(PearlChartGeometry) {
        assertEquals(listOf(COLLAR_RADIUS, NETWORK_DISC, GROUP_DISC, BASE_RADIUS), (0..3).map(::radius))
        val widths = (4 until DISC_LIMIT).map { radius(it) - radius(it - 1) }
        assertEquals(26f, widths.first(), 1e-3f)
        widths.zipWithNext().forEach { (inner, outer) -> assertEquals(2 * RING_WIDENING, outer - inner, 1e-3f) }
    }

    @Test
    fun `the rings cover every corner of the header, however wide it is and however the stack leans`() {
        val bottom = SkyGeometry.HEIGHT.value + SkyGeometry.SKIRT.value
        listOf(320f, 360f, 411f, 640f, 915f, 1280f).forEach { width ->
            val mark = Offset(width / 2, SkyGeometry.CENTER_Y.value)
            val corners = listOf(Offset.Zero, Offset(width, 0f), Offset(0f, bottom), Offset(width, bottom))
            listOf(0f to 0f, 1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f).forEach { (x, y) ->
                val pose = RingPose.at(mark, x, y, 1f)
                val widest = PearlChartGeometry.widestDisc(pose.center.x, pose.center.y, width, bottom)
                val reach = corners.maxOf { (it - pose.disc(widest)).getDistance() }
                assertTrue("$width at ($x, $y)", PearlChartGeometry.radius(widest) > reach)
                assertTrue("$width at ($x, $y)", widest < PearlChartGeometry.DISC_LIMIT - 1)
            }
        }
    }

    @Test
    fun `a part of the picture beside the mark is covered too`() = with(PearlChartGeometry) {
        // The mark is 200 to the left of a strip 80 wide: the far edge is 280 away.
        assertTrue(radius(widestDisc(-200f, 100f, 80f, 150f)) > 280f)
        assertTrue(radius(widestDisc(280f, 100f, 80f, 150f)) > 280f)
    }

    @Test
    fun `the shell round the base is thin and never disappears`() = with(PearlChartGeometry) {
        assertTrue((0..3).all { body(it) == 1f })
        (4 until DISC_LIMIT).forEach { assertTrue(body(it) in 0.70f..0.86f) }
    }

    @Test
    fun `the discs come out from under the mark, the outer ones first, and all lie at the end`() = with(PearlChartGeometry) {
        (0 until DISC_LIMIT).forEach { index ->
            assertEquals(0f, spread(index, 0f), 1e-4f)
            assertEquals(1f, spread(index, 1f), 1e-4f)
        }
        assertTrue(spread(5, 0.2f) > spread(0, 0.2f))
    }
}
