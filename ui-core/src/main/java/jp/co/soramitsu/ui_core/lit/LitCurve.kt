package jp.co.soramitsu.ui_core.lit

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/** One reading of a line: when, in seconds, and how much. */
@Immutable
data class LitChartPoint(val at: Long, val value: Double)

/**
 * A line ready to be drawn. It passes through every point and never beyond one: between two readings it stays between
 * their values, so the chart shows no high or low that was not read. Where nothing was read for a while it goes
 * straight across, and is drawn dashed.
 *
 * It is kept as [SAMPLES] heights at even steps of time, 0 at the line's lowest and 1 at its highest, so that any two
 * lines can be turned into one another whatever their points are.
 */
@Stable
class LitCurve private constructor(
    val points: List<LitChartPoint>,
    val low: Double,
    val high: Double,
    internal val heights: FloatArray,
    /** Whether the step from one sample to the next crosses a stretch in which nothing was read. */
    internal val holes: BooleanArray,
) {
    private val from = points.first().at
    private val span = (points.last().at - from).toDouble()

    /** Where along the chart a point stands, 0 to 1. */
    fun placeOf(index: Int): Float = ((points[index].at - from) / span).toFloat()

    /** The point nearest to a place along the chart. */
    fun nearestTo(place: Float): Int {
        val at = from + (place.coerceIn(0f, 1f) * span)
        val found = points.binarySearch { it.at.toDouble().compareTo(at) }
        if (found >= 0) return found
        val after = -found - 1
        return when {
            after == 0 -> 0
            after == points.size -> points.lastIndex
            at - points[after - 1].at <= points[after].at - at -> after - 1
            else -> after
        }
    }

    companion object {
        /** More than a week of hours, so that a price's hourly moves survive. */
        const val SAMPLES = 192

        /** With fewer points there is no line worth drawing. */
        const val MIN_POINTS = 3

        /** A line whose whole move is under this share of its value lies nearly still, instead of filling the chart. */
        private const val STILL = 0.004

        /**
         * The line through [points], oldest first, or null when there is none to draw. [holeSeconds] is the longest step
         * that still counts as read without a break.
         */
        fun of(points: List<LitChartPoint>, holeSeconds: Long): LitCurve? {
            if (points.size < MIN_POINTS) return null
            if (points.any { !it.value.isFinite() } || points.zipWithNext().any { (a, b) -> b.at <= a.at }) return null
            val low = points.minOf(LitChartPoint::value)
            val high = points.maxOf(LitChartPoint::value)
            val least = max(abs(low), abs(high)) * STILL
            // A still line lies in the middle of its small band.
            val floor = if (high - low >= least) low else (low + high - least) / 2
            val band = max(high - low, least)
            val slopes = slopes(points, holeSeconds)
            val holes = BooleanArray(SAMPLES - 1)
            val heights = FloatArray(SAMPLES)
            val from = points.first().at.toDouble()
            val step = (points.last().at - from) / (SAMPLES - 1)
            var piece = 0
            for (index in 0 until SAMPLES) {
                val at = if (index == SAMPLES - 1) points.last().at.toDouble() else from + step * index
                while (piece < points.size - 2 && at > points[piece + 1].at) piece++
                val value = valueAt(points, slopes, piece, at, holeSeconds)
                heights[index] = if (band > 0) ((value - floor) / band).toFloat() else 0.5f
            }
            var middle = 0
            for (index in holes.indices) {
                val at = from + step * (index + 0.5)
                while (middle < points.size - 2 && at > points[middle + 1].at) middle++
                holes[index] = points[middle + 1].at - points[middle].at > holeSeconds
            }
            return LitCurve(points, low, high, heights, holes)
        }

        /**
         * The slope at each point (Steffen, 1990): none is steeper than twice the flatter side, and none leans at a high
         * or a low, which keeps the line between its points. A hole is an end to the pieces on both sides of it.
         */
        private fun slopes(points: List<LitChartPoint>, holeSeconds: Long): DoubleArray {
            fun run(i: Int) = (points[i + 1].at - points[i].at).toDouble()
            fun rise(i: Int) = (points[i + 1].value - points[i].value) / run(i)
            fun whole(i: Int) = i in 0 until points.size - 1 && run(i) <= holeSeconds
            return DoubleArray(points.size) { i ->
                when {
                    whole(i - 1) && whole(i) -> {
                        val before = rise(i - 1)
                        val after = rise(i)
                        val even = (before * run(i) + after * run(i - 1)) / (run(i - 1) + run(i))
                        (sign(before) + sign(after)) * min(min(abs(before), abs(after)), abs(even) / 2)
                    }
                    whole(i - 1) -> rise(i - 1)
                    whole(i) -> rise(i)
                    else -> 0.0
                }
            }
        }

        private fun valueAt(points: List<LitChartPoint>, slopes: DoubleArray, piece: Int, at: Double, holeSeconds: Long): Double {
            val a = points[piece]
            val b = points[piece + 1]
            val run = (b.at - a.at).toDouble()
            val t = ((at - a.at) / run).coerceIn(0.0, 1.0)
            if (run > holeSeconds) return a.value + (b.value - a.value) * t
            val t2 = t * t
            val t3 = t2 * t
            return a.value * (2 * t3 - 3 * t2 + 1) + slopes[piece] * run * (t3 - 2 * t2 + t) +
                b.value * (3 * t2 - 2 * t3) + slopes[piece + 1] * run * (t3 - t2)
        }

        /** [from] on its way to [to]: 0 is the one, 1 the other. */
        internal fun between(from: FloatArray, to: FloatArray, share: Float): FloatArray = when {
            share <= 0f -> from
            share >= 1f -> to
            else -> FloatArray(SAMPLES) { from[it] + (to[it] - from[it]) * share }
        }

        /** The height at a place along the line, between its samples. */
        internal fun heightAt(heights: FloatArray, place: Float): Float {
            val at = place.coerceIn(0f, 1f) * (SAMPLES - 1)
            val index = at.toInt().coerceAtMost(SAMPLES - 2)
            return heights[index] + (heights[index + 1] - heights[index]) * (at - index)
        }
    }
}

/** How a row of bars grows from its base: one after another, each [GROW_MILLIS] long. */
internal object LitBarGrowth {
    const val STEP_MILLIS = 12
    const val GROW_MILLIS = 420

    fun totalMillis(count: Int): Int = GROW_MILLIS + STEP_MILLIS * max(count - 1, 0)

    /** How far bar [index] has grown [elapsed] ms after the first one set out. */
    fun share(index: Int, elapsed: Float): Float {
        val t = ((elapsed - index * STEP_MILLIS) / GROW_MILLIS).coerceIn(0f, 1f)
        val left = 1f - t
        return 1f - left * left * left
    }
}

/** Where across [width] this stands, 0 to 1. */
internal fun Float.toPlace(width: Float): Float = if (width <= 0f) 0f else (this / width).coerceIn(0f, 1f)

/** Heights in whole pixels, so that neighbouring bars of one value end on one line. */
internal fun barPixels(value: Double, most: Double, room: Float): Float =
    if (value <= 0 || most <= 0) 0f else (value / most * room).toFloat().roundToInt().toFloat().coerceAtLeast(1f)
