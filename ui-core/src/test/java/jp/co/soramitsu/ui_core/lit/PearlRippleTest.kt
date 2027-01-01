package jp.co.soramitsu.ui_core.lit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PearlRippleTest {
    private val reach = 254f
    private val steps = List(151) { it * PearlRipple.SECONDS / 150f }

    @Test
    fun `the crest only moves outwards and has left the header when it is spent`() {
        val crest = steps.map { PearlRipple.distance(it, reach) }
        assertTrue(crest.zipWithNext().all { (near, far) -> far > near })
        assertEquals(10f, crest.first(), 0.001f)
        assertTrue(crest.last() > reach + 40f)
    }

    @Test
    fun `it is known when the crest passes a place`() {
        listOf(10f, 75f, 150f, 290f).forEach { place ->
            assertEquals(place, PearlRipple.distance(PearlRipple.secondsTo(place, reach), reach), 0.05f)
        }
    }

    @Test
    fun `a wave comes from nothing and ends in nothing`() {
        assertEquals(0f, PearlRipple.strength(0f), 0f)
        assertEquals(1f, PearlRipple.strength(0.3f), 0f)
        assertEquals(0f, PearlRipple.strength(PearlRipple.SECONDS), 0.0001f)
        assertTrue(steps.all { PearlRipple.strength(it) in 0f..1f })
    }

    @Test
    fun `the mark is pressed and comes back to its own size`() {
        assertEquals(1f, PearlRipple.mark(-1f, 1f), 0f)
        assertEquals(1f, PearlRipple.mark(0f, 1f), 0f)
        assertTrue(PearlRipple.mark(0.08f, 1f) < 0.95f)
        assertEquals(1f, PearlRipple.mark(0.899f, 1f), 0.001f)
        assertEquals(1f, PearlRipple.mark(1.2f, 1f), 0f)
    }
}
