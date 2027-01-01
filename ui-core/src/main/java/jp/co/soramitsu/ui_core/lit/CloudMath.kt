package jp.co.soramitsu.ui_core.lit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Clouds of grains in space: beads of mother of pearl, some of them dyed. Every grain has a height, so the cloud shows its
 * depth as soon as the phone turns. iOS works the same formulas out on the graphics chip (`CloudShader.swift`,
 * `CloudGeometry.swift`): change both. Lengths are in dp: x to the right, y down, z towards the eye.
 */

private const val TWO_PI = (2 * PI).toFloat()

internal fun sat(x: Float): Float = if (x < 0f) 0f else if (x > 1f) 1f else x

/** 0 at [a], 1 at [b], and smooth between; [b] may lie below [a]. */
internal fun smooth(a: Float, b: Float, x: Float): Float {
    val t = sat((x - a) / (b - a))
    return t * t * (3f - 2f * t)
}

/** The same numbers every time: a cloud has the same grains on every launch, and on both apps. */
internal class CloudDice(private var state: Long) {
    /** 0 until 1. */
    fun next(): Float {
        state = state xor (state shl 13)
        state = state xor (state ushr 7)
        state = state xor (state shl 17)
        return (state ushr 40).toFloat() / (1 shl 24)
    }
}

/** The sheet of grains that lies over the plain rings round the Wallet's chart. */
internal class CloudSheet private constructor(val count: Int) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    val z = FloatArray(count)
    val radius = FloatArray(count)
    val seed = FloatArray(count)

    /** From the mark's centre, and the turn round it from the top, clockwise, 0 to 1. */
    val reach = FloatArray(count)
    val turn = FloatArray(count)

    /** The piece of the outer ring a grain wears the dye of, or -1. */
    val piece = IntArray(count)

    /** The three waves' phases, as sines and cosines: a frame then needs none of its own per grain. */
    private val waves = FloatArray(count * 6)

    /** How high the sheet swells at every grain, 0 in a trough and 1 on a crest, [seconds] on the waves' clock. */
    fun swell(seconds: Float, into: FloatArray) {
        val s1 = sin(0.9f * seconds)
        val c1 = cos(0.9f * seconds)
        val s2 = sin(0.45f * seconds)
        val c2 = cos(0.45f * seconds)
        val s3 = sin(0.6f * seconds)
        val c3 = cos(0.6f * seconds)
        var at = 0
        for (i in 0 until count) {
            val v = 0.5f * (waves[at] * c1 - waves[at + 1] * s1) +
                0.32f * (waves[at + 2] * c2 + waves[at + 3] * s2) +
                0.28f * (waves[at + 4] * c3 - waves[at + 5] * s3)
            at += 6
            val high = sat(0.5f + 0.5f * v)
            into[i] = high * high
        }
    }

    companion object {
        /** The first row, clear of the chart, and how far the grains lie apart. */
        const val INNER = 106f
        const val PITCH = 7.6f

        /** How high the sheet swells and how long its waves are. */
        const val HEIGHT = 36f
        const val LENGTH = 30f
        const val EYE = 520f

        /** The waves' clock comes round without a jump. */
        const val CLOCK = (2 * PI / 0.15).toFloat()

        /**
         * Rows round the mark, as far as they can be seen between [left], [top], [right] and [bottom] (from the mark). A
         * grain wears the dye of the piece it lies behind; the farther out, the fewer do, until the sheet is plain pearl.
         * [starts] and [sweeps] are the pieces', in radians from the top, clockwise.
         */
        fun of(left: Float, top: Float, right: Float, bottom: Float, starts: FloatArray, sweeps: FloatArray): CloudSheet {
            val corner = maxOf(hypot(left, top), hypot(right, top), hypot(left, bottom), hypot(right, bottom))
            if (corner <= INNER || right <= left || bottom <= top) return CloudSheet(0)
            // Counted first, so the arrays are made once.
            var count = 0
            rows(corner) { _, x, y, _, _, _, _, _ -> if (x > left && x < right && y > top && y < bottom) count++ }
            val sheet = CloudSheet(count)
            var i = 0
            rows(corner) { r, x, y, angle, seed, draw, rise, size ->
                if (x > left && x < right && y > top && y < bottom) {
                    val turn = fraction(angle / TWO_PI + 0.25f)
                    val dyed = 1.05f * exp((INNER - 2f - r) / 74f)
                    var piece = -1
                    if (draw < dyed) {
                        for (k in starts.indices) {
                            if (fraction(turn - starts[k] / TWO_PI) * TWO_PI < sweeps[k]) {
                                piece = k
                                break
                            }
                        }
                    }
                    sheet.x[i] = x
                    sheet.y[i] = y
                    sheet.z[i] = 5f + 3f * rise
                    sheet.radius[i] = (if (piece < 0) 0.95f else 1.15f) * (0.75f + 0.5f * size)
                    sheet.seed[i] = seed
                    sheet.reach[i] = r
                    sheet.turn[i] = turn
                    sheet.piece[i] = piece
                    val a = r / LENGTH
                    val b = 3f * angle + r / (1.9f * LENGTH)
                    val c = (0.8f * x - 0.6f * y) / (1.4f * LENGTH)
                    sheet.waves[i * 6] = sin(a)
                    sheet.waves[i * 6 + 1] = cos(a)
                    sheet.waves[i * 6 + 2] = sin(b)
                    sheet.waves[i * 6 + 3] = cos(b)
                    sheet.waves[i * 6 + 4] = sin(c)
                    sheet.waves[i * 6 + 5] = cos(c)
                    i++
                }
            }
            return sheet
        }

        private inline fun rows(
            corner: Float,
            grain: (r: Float, x: Float, y: Float, angle: Float, seed: Float, draw: Float, rise: Float, size: Float) -> Unit,
        ) {
            val dice = CloudDice(-0x61c8864680b583ebL)
            var row = 0
            var r = INNER
            while (r < corner) {
                val along = (TWO_PI * r / PITCH).toInt()
                for (index in 0 until along) {
                    val seed = dice.next()
                    val shift = dice.next()
                    val draw = dice.next()
                    val rise = dice.next()
                    val size = dice.next()
                    val place = index + if (row % 2 == 0) 0f else 0.5f
                    val angle = place / along * TWO_PI + (shift - 0.5f) * 0.25f * PITCH / r
                    grain(r, r * cos(angle), r * sin(angle), angle, seed, draw, rise, size)
                }
                r += PITCH * 0.88f
                row++
            }
        }

        private fun fraction(x: Float): Float = x - floor(x)

        /** When a grain sets out on its way here, 0 to 1. */
        fun delay(reach: Float): Float = min((reach - INNER) / 260f, 1f)

        /** A wave that runs out through the shell, at this distance from the mark. As the rings' own. */
        fun crest(reach: Float, ripples: FloatArray): Float {
            var sum = 0f
            for (k in 0 until ripples.size / 2) {
                val strength = ripples[2 * k + 1]
                if (strength <= 0f) continue
                val a = (ripples[2 * k] - reach) / 34f
                if (abs(a) < 3f) sum += strength * exp(-a * a)
            }
            return sum
        }

        /** The pulse that runs out through the discs while balances are read. */
        fun pulse(reach: Float, clock: Float): Float {
            if (clock < 0f) return 0f
            val index = 3f + 0.5f * (sqrt(625f + 4f * max(reach - 101f, 0f)) - 25f)
            if (index > 11f) return 0f
            val x = fraction(clock / 1.9f) * 14f - 2.5f - index
            return if (abs(x) > 2.5f) 0f else exp(-0.9f * x * x) * smooth(0f, 0.2f, clock) * smooth(11f, 7f, index)
        }
    }
}

/** A ball of grains, divided among its parts: each covers as much of the ball as its share. */
object CloudGlobeMath {
    const val EYE = 460f

    /** What stands on the ball stands this far above it. */
    const val ABOVE = 6f

    /** A holding too small to see still has a few grains. */
    private const val LEAST = 0.012f

    /** A direction, one long, by its angle round the upright axis (0 right, 90 to the eye) and its height, down. */
    fun direction(degrees: Float, down: Float): FloatArray {
        val level = sqrt(1f - down * down)
        val angle = degrees * PI.toFloat() / 180f
        return floatArrayOf(level * cos(angle), down, level * sin(angle))
    }

    /** Places spread evenly over a ball one wide: x, y, z of each in turn. */
    internal fun places(count: Int): FloatArray {
        val places = FloatArray(count * 3)
        for (i in 0 until count) {
            val y = 1f - 2f * (i + 0.5f) / count
            val level = sqrt(max(1f - y * y, 0f))
            val angle = (i * 2.39996323).toFloat()
            places[3 * i] = level * cos(angle)
            places[3 * i + 1] = y
            places[3 * i + 2] = level * sin(angle)
        }
        return places
    }

    /** Which part each place belongs to; [seam] is told of the places that lie on the border between two. */
    internal fun owners(places: FloatArray, shares: FloatArray, directions: List<FloatArray>, seam: BooleanArray? = null): IntArray {
        val count = places.size / 3
        val owners = IntArray(count)
        if (directions.size < 2) return owners
        val whole = shares.sumOf { max(it, 0f).toDouble() }.toFloat()
        val wanted = FloatArray(directions.size) { if (whole > 0f) max(max(shares[it], 0f) / whole, LEAST) else 1f / directions.size }
        val sum = wanted.sum()
        for (k in wanted.indices) wanted[k] /= sum
        val weights = FloatArray(directions.size)
        fun assign(mark: BooleanArray?) {
            for (i in 0 until count) {
                var best = 0
                var top = Float.NEGATIVE_INFINITY
                var next = Float.NEGATIVE_INFINITY
                for (k in directions.indices) {
                    val d = directions[k]
                    val value = places[3 * i] * d[0] + places[3 * i + 1] * d[1] + places[3 * i + 2] * d[2] + weights[k]
                    if (value > top) {
                        next = top
                        top = value
                        best = k
                    } else if (value > next) {
                        next = value
                    }
                }
                owners[i] = best
                if (mark != null) mark[i] = top - next < 0.05f
            }
        }
        // Each part's reach is let out or taken in until it covers its share.
        val covered = IntArray(directions.size)
        for (step in 0 until 60) {
            assign(null)
            covered.fill(0)
            for (owner in owners) covered[owner]++
            for (k in weights.indices) weights[k] += (wanted[k] - covered[k].toFloat() / count) * if (step < 30) 1.2f else 0.5f
        }
        assign(seam)
        return owners
    }

    /** [p] turned by [yaw] about the upright axis and [pitch] about the level one. */
    fun turned(x: Float, y: Float, z: Float, yaw: Float, pitch: Float, into: FloatArray) {
        val ax = x * cos(yaw) + z * sin(yaw)
        val az = z * cos(yaw) - x * sin(yaw)
        into[0] = ax
        into[1] = y * cos(pitch) - az * sin(pitch)
        into[2] = az * cos(pitch) + y * sin(pitch)
    }

    /**
     * Where [direction] on a ball of [radius] is drawn, from the ball's centre: x, y, how much larger than at its middle,
     * and how near it is, from -1 at the back to 1 in front.
     */
    fun place(direction: FloatArray, radius: Float, yaw: Float, pitch: Float): FloatArray {
        val out = FloatArray(4)
        val far = radius + ABOVE
        turned(direction[0] * far, direction[1] * far, direction[2] * far, yaw, pitch, out)
        out[3] = out[2] / far
        out[2] = near(out[2])
        out[0] *= out[2]
        out[1] *= out[2]
        return out
    }

    /** How much larger than at the ball's middle a thing [z] towards the eye is drawn. */
    fun near(z: Float): Float = EYE / max(EYE - z, 40f)
}

/** The grains of a globe. */
internal class CloudBall(val count: Int, val radius: Float, shares: FloatArray, directions: List<FloatArray>) {
    val places = CloudGlobeMath.places(count)
    val seam = BooleanArray(count)
    val part = CloudGlobeMath.owners(places, shares, directions, seam)
    val seed = FloatArray(count)
    val start = FloatArray(count)
    val size = FloatArray(count)

    init {
        val dice = CloudDice(-0x2e4ab5cd2e6d12fdL)
        // The fewer they are, the larger, so the ball is covered as well; but never as large as marbles.
        val even = min(radius * 0.7f / sqrt(count.toFloat()), LARGEST)
        for (i in 0 until count) {
            seed[i] = dice.next()
            val rise = dice.next()
            start[i] = dice.next()
            size[i] = if (seam[i]) even * 0.6f else even
            val out = radius + if (seam[i]) 0f else 1.5f * rise
            places[3 * i] *= out
            places[3 * i + 1] *= out
            places[3 * i + 2] *= out
        }
    }

    private companion object {
        const val LARGEST = 2.1f
    }
}

/** The strings of grains that hang from a chart's line. */
internal class CloudCurtain(val width: Float, val height: Float) {
    private val strings = max((width / ACROSS).toInt(), 2)
    private val rows = (height / DOWN).toInt()
    val count = (strings + 1) * rows

    /** Where along the line, 0 to 1; how far down its string; how near the eye. */
    val along = FloatArray(count)
    val down = FloatArray(count)
    val near = FloatArray(count)
    val radius = FloatArray(count)
    val seed = FloatArray(count)
    val dyed = BooleanArray(count)

    init {
        val dice = CloudDice(-0x5f89e29b87429bd1L)
        var i = 0
        for (string in 0..strings) {
            for (row in 0 until rows) {
                val own = dice.next()
                val size = dice.next()
                val plain = dice.next()
                // Every other string hangs half a grain lower, as in a net.
                val drop = (row + if (string % 2 == 0) 0.9f else 1.4f) * DOWN
                along[i] = string.toFloat() / strings
                down[i] = drop
                near[i] = 3f + 5f * own
                radius[i] = 0.95f + 0.45f * size
                seed[i] = own
                // The lower, the more of them are plain pearl.
                dyed[i] = plain < 0.92f - 0.55f * drop / height
                i++
            }
        }
    }

    companion object {
        const val ACROSS = 6.4f
        const val DOWN = 6.2f

        /** Seconds until the last grain has come to rest. */
        const val DROPPING = 2.4f

        /** How far down its string a grain has dropped, [since] seconds after the line got to it: 1 in its place. */
        fun fall(since: Float): Float = if (since <= 0f) 0f else 1f - exp(-7f * since) * cos(9f * since)

        /** The turn a grain waits for: the line has to get there, and the lower ones come later. */
        fun wait(along: Float, deep: Float, seed: Float, drawing: Float): Float =
            drawing * (1f - (1f - along).pow(1f / 3f)) + 0.35f * deep + 0.10f * seed
    }
}
