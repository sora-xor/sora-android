package jp.co.soramitsu.ui_core.lit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The numbers here are the iPhone's (`LitMaterialsTests`, "Clouds"): both apps draw the same grains. */
class CloudMathTest {
    private val third = 2 * PI.toFloat() / 3
    private val sheet = CloudSheet.of(-208f, -152f, 208f, 152f, floatArrayOf(0f, 2 * third), floatArrayOf(2 * third, third))
    private val directions = listOf(
        CloudGlobeMath.direction(149f, 0.06f), CloudGlobeMath.direction(31f, 0.02f), CloudGlobeMath.direction(96f, 0.86f),
    )

    @Test
    fun `the dice fall the same way on both apps`() {
        val dice = CloudDice(-0x61c8864680b583ebL)
        assertArrayEquals(floatArrayOf(0.8597941f, 0.3943013f, 0.48058784f, 0.18894988f), FloatArray(4) { dice.next() }, 1e-6f)
    }

    @Test
    fun `the sheet has the same grains on both apps`() {
        assertEquals(1833, sheet.count)
        assertEquals(882, sheet.piece.count { it == -1 })
        assertEquals(632, sheet.piece.count { it == 0 })
        assertEquals(319, sheet.piece.count { it == 1 })
        assertEquals(68.907f, sheet.x[100], 0.001f)
        assertEquals(89.16508f, sheet.y[100], 0.001f)
        assertEquals(7.2388315f, sheet.z[100], 0.001f)
        assertEquals(1.1298122f, sheet.radius[100], 0.0001f)
        assertEquals(0.02572309f, CloudSheet.delay(sheet.reach[100]), 0.0001f)
    }

    @Test
    fun `the sheet leaves the chart clear and stays in its area`() {
        for (i in 0 until sheet.count) {
            assertTrue(hypot(sheet.x[i], sheet.y[i]) >= CloudSheet.INNER - 0.01f)
            assertTrue(abs(sheet.x[i]) < 208f && abs(sheet.y[i]) < 152f)
        }
        assertEquals(0, CloudSheet.of(-40f, -40f, 40f, 40f, FloatArray(0), FloatArray(0)).count)
    }

    @Test
    fun `the waves come round without a jump`() {
        val first = FloatArray(sheet.count)
        val last = FloatArray(sheet.count)
        sheet.swell(0f, first)
        sheet.swell(CloudSheet.CLOCK, last)
        assertArrayEquals(first, last, 0.001f)
        assertTrue(first.all { it in 0f..1f })
        assertTrue(first.max() - first.min() > 0.6f)
    }

    @Test
    fun `each part covers its share of the globe, as on the iPhone`() {
        val ball = CloudBall(2100, 84f, floatArrayOf(0.7f, 0.25f, 0.05f), directions)
        assertArrayEquals(intArrayOf(1470, 525, 105), IntArray(3) { part -> ball.part.count { it == part } })
        assertEquals(110, ball.seam.count { it })
        assertEquals(82.468346f, ball.places[3000], 0.002f)
        assertEquals(3.9826756f, ball.places[3001], 0.002f)
        assertEquals(-17.892658f, ball.places[3002], 0.002f)
        assertEquals(1.2831212f, ball.size[1000], 0.0001f)
    }

    @Test
    fun `a holding too small to see still has grains, and few grains are no marbles`() {
        val ball = CloudBall(1000, 84f, floatArrayOf(1f, 0f), directions.take(2))
        assertTrue(ball.part.count { it == 1 } in 6..20)
        assertEquals(2.1f, CloudBall(120, 56f, floatArrayOf(1f), directions.take(1)).size[7], 0f)
    }

    @Test
    fun `a place on the globe is drawn where the iPhone draws it`() {
        val place = CloudGlobeMath.place(directions[0], 84f, 0.3f, -0.18f)
        assertEquals(-69.7332f, place[0], 0.01f)
        assertEquals(20.1430f, place[1], 0.01f)
        assertEquals(1.1642965f, place[2], 0.0001f)
        assertTrue(place[3] in 0.7f..0.75f)
    }

    @Test
    fun `the curtain has the same strings on both apps`() {
        val curtain = CloudCurtain(300f, 90f)
        assertEquals(658, curtain.count)
        assertEquals(435, curtain.dyed.count { it })
        assertEquals(0.06521739f, curtain.along[50], 0.0001f)
        assertEquals(58.28f, curtain.down[50], 0.001f)
        assertEquals(1.1123466f, curtain.radius[50], 0.0001f)
    }

    @Test
    fun `a grain drops from the line and hangs still when the clock ends`() {
        assertEquals(0f, CloudCurtain.fall(0f), 0f)
        val last = CloudCurtain.wait(1f, 1f, 1f, 0.9f)
        assertEquals(1f, CloudCurtain.fall(CurtainRenderer.HANGING - last), 0.002f)
        assertTrue(CloudCurtain.wait(0.2f, 0f, 0f, 0.9f) < CloudCurtain.wait(0.8f, 0f, 0f, 0.9f))
    }

    @Test
    fun `what is near goes the other way than the eye`() {
        val globe = CloudGlobeState()
        val front = CloudGlobeMath.direction(90f, 0f)
        val rest = globe.place(front, 84f, 0f, 0f)
        assertTrue(globe.place(front, 84f, 1f, 0f)[0] < rest[0] - 15f)
        assertTrue(globe.place(front, 84f, 0f, 1f)[1] < rest[1] - 5f)
    }

    @Test
    fun `cards stand upright once they are well in`() {
        assertEquals(0f, LitDepth.lyingBack(LitDepth.ENTRANCE), 0f)
        assertEquals(0f, LitDepth.lyingBack(900f), 0f)
        assertEquals(LitDepth.LYING_BACK, LitDepth.lyingBack(-20f), 0f)
        assertTrue(LitDepth.lyingBack(40f) > LitDepth.lyingBack(80f))
    }
}
