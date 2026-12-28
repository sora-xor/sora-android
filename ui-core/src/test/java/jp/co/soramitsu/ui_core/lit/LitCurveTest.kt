package jp.co.soramitsu.ui_core.lit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LitCurveTest {
    private fun curve(vararg values: Double, hole: Long = 25) =
        LitCurve.of(values.mapIndexed { index, value -> LitChartPoint(index * 10L, value) }, hole)

    private fun LitCurve.at(place: Float) = LitCurve.heightAt(heights, place)

    @Test
    fun `it passes through every point and reaches its low and its high`() {
        val line = curve(4.0, 9.0, 1.0, 1.0, 6.0)!!
        assertEquals(1.0, line.low, 0.0)
        assertEquals(9.0, line.high, 0.0)
        line.points.forEachIndexed { index, point ->
            assertEquals(((point.value - 1) / 8).toFloat(), line.at(line.placeOf(index)), 0.02f)
        }
        assertEquals(LitCurve.SAMPLES, line.heights.size)
    }

    @Test
    fun `between two points it never leaves their values`() {
        val values = doubleArrayOf(1.0, 1.0, 8.0, 7.9, 0.5, 30.0, 30.0, 2.0, 2.1, 2.2)
        val line = curve(*values)!!
        val band = (line.high - line.low).toFloat()
        for (index in 0 until values.size - 1) {
            val a = ((values[index] - line.low) / band).toFloat()
            val b = ((values[index + 1] - line.low) / band).toFloat()
            val from = line.placeOf(index)
            val to = line.placeOf(index + 1)
            line.heights.forEachIndexed { sample, height ->
                val place = sample / (LitCurve.SAMPLES - 1f)
                if (place in from..to) assertTrue("$index: $height", height in minOf(a, b) - 1e-4f..maxOf(a, b) + 1e-4f)
            }
        }
    }

    @Test
    fun `a stretch without readings is straight and marked`() {
        val points = listOf(0L, 10, 20, 80, 90, 100).mapIndexed { index, at -> LitChartPoint(at, if (index < 3) 1.0 else 3.0) }
        val line = LitCurve.of(points, 25)!!
        assertEquals(0.5f, line.at(0.5f), 0.01f)
        assertEquals(0.25f, line.at(0.35f), 0.01f)
        assertFalse(line.holes.first())
        assertFalse(line.holes.last())
        assertTrue(line.holes[LitCurve.SAMPLES / 2])
        assertEquals(0.6f, line.holes.count { it } / (LitCurve.SAMPLES - 1f), 0.02f)
        assertTrue(LitCurve.of(points, 60)!!.holes.none { it })
    }

    @Test
    fun `a price that barely moves is not drawn as mountains`() {
        val still = curve(1.0, 1.0005, 0.9995, 1.0)!!
        assertTrue(still.heights.all { it in 0.35f..0.65f })
        assertTrue(curve(5.0, 5.0, 5.0)!!.heights.all { it == 0.5f })
        assertTrue(curve(0.0, 0.0, 0.0)!!.heights.all { it == 0.5f })
    }

    @Test
    fun `too few, unordered or unreadable points are no line`() {
        assertNull(curve(1.0, 2.0))
        assertNull(curve(1.0, Double.NaN, 2.0))
        assertNull(LitCurve.of(listOf(5L, 5, 9).map { LitChartPoint(it, 1.0) }, 10))
        assertNull(LitCurve.of(listOf(5L, 4, 9).map { LitChartPoint(it, 1.0) }, 10))
        assertNotNull(curve(1.0, 2.0, 3.0))
    }

    @Test
    fun `the nearest point is found at both ends and between`() {
        val line = LitCurve.of(listOf(0L, 10, 40, 100).map { LitChartPoint(it, it.toDouble()) }, 1_000)!!
        val found = listOf(-1f, 0f, 0.04f, 0.06f, 0.24f, 0.26f, 0.69f, 0.71f, 1f, 2f).map(line::nearestTo)
        assertEquals(listOf(0, 0, 0, 1, 1, 2, 2, 3, 3, 3), found)
        assertEquals(listOf(0f, 0.1f, 0.4f, 1f), line.points.indices.map(line::placeOf))
    }

    @Test
    fun `one line turns into another without a jump`() {
        val a = curve(1.0, 2.0, 3.0)!!.heights
        val b = curve(3.0, 1.0, 2.0)!!.heights
        assertArrayEquals(a, LitCurve.between(a, b, 0f), 0f)
        assertArrayEquals(b, LitCurve.between(a, b, 1f), 0f)
        val half = LitCurve.between(a, b, 0.5f)
        half.forEachIndexed { index, height -> assertEquals((a[index] + b[index]) / 2, height, 1e-6f) }
    }

    @Test
    fun `bars set out one after another and all arrive`() {
        assertEquals(0f, LitBarGrowth.share(1, 12f), 0f)
        assertTrue(LitBarGrowth.share(0, 12f) > 0f)
        assertTrue(LitBarGrowth.share(3, 200f) > LitBarGrowth.share(4, 200f))
        val end = LitBarGrowth.totalMillis(30).toFloat()
        (0 until 30).forEach { assertEquals(1f, LitBarGrowth.share(it, end), 0f) }
        assertEquals(LitBarGrowth.GROW_MILLIS, LitBarGrowth.totalMillis(0))
    }

    @Test
    fun `a bar with something in it is always seen`() {
        assertEquals(0f, barPixels(0.0, 10.0, 100f), 0f)
        assertEquals(1f, barPixels(0.0001, 10.0, 100f), 0f)
        assertEquals(100f, barPixels(10.0, 10.0, 100f), 0f)
        assertEquals(0f, barPixels(1.0, 0.0, 100f), 0f)
    }
}
