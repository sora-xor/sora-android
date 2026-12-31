package jp.co.soramitsu.ui_core.lit

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The lamp's place at rest; it moves with the phone. */
private const val LAMP_X = -0.44f
private const val LAMP_Y = -0.58f
private const val LAMP_Z = 0.70f

private fun glance(tiltX: Float, tiltY: Float, x: Float, y: Float): Float =
    0.55f * (0.8f * (tiltX * PearlChartGeometry.LAMP * 2f + 0.006f * x) + 0.6f * (tiltY * PearlChartGeometry.LAMP * 2f + 0.006f * y))

/** The sheet of grains over the Wallet's rings, drawn after [PearlChartRenderer] into the same scope from the same frame. */
class CloudSheetRenderer {
    private var sheet: CloudSheet? = null
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f
    private var starts = FloatArray(0)
    private var sweeps = FloatArray(0)
    private var sprites: CloudSprites? = null
    private var spritesDark = false
    private var swells = FloatArray(0)
    private val shadows = CloudBatch()
    private val balls = CloudBatch()

    /**
     * [seconds]: the waves' clock. [come]: how far the grains have come, 0 to 1. Above [quiet] dp from the mark's centre,
     * upwards, they stand back: something is written over them.
     */
    fun draw(scope: DrawScope, frame: PearlChartFrame, seconds: Float, come: Float, quiet: Float) {
        if (!cloudsAreDrawn || come <= 0f) return
        val unit = scope.density * frame.zoom
        val cx = frame.center.x / frame.zoom
        val cy = frame.center.y / frame.zoom
        val sheet = lay(-cx, -cy, scope.size.width / unit - cx, scope.size.height / unit - cy, frame) ?: return
        val sprites = sprites(frame)
        val count = sheet.count
        if (swells.size < count) swells = FloatArray(count)
        sheet.swell(seconds, swells)

        val pieces = frame.groups
        val choice = 1f - (pieces.minOfOrNull { it.strength } ?: 1f)
        val lampX = frame.tiltX * PearlChartGeometry.LAMP
        val lampY = frame.tiltY * PearlChartGeometry.LAMP
        val slideX = frame.tiltX * PearlChartGeometry.LEAN
        val slideY = frame.tiltY * PearlChartGeometry.LEAN
        // Towards the light, per dp of height.
        val throwX = -(LAMP_X + lampX) / LAMP_Z * 0.62f
        val throwY = -(LAMP_Y + lampY) / LAMP_Z * 0.62f
        val laid = frame.laid * 1.08f
        val width = scope.size.width
        val height = scope.size.height
        val wide = width / unit + ROAMING
        val tall = height / unit + ROAMING
        shadows.begin(count)
        balls.begin(count)
        for (i in 0 until count) {
            val reach = sheet.reach[i]
            val here = sat((come - 0.5f * CloudSheet.delay(reach)) / 0.5f)
            if (here <= 0f) continue
            // Once it lies in its place a grain is never drawn far from it.
            if (here == 1f && (cx + sheet.x[i] < -ROAMING || cx + sheet.x[i] > wide || cy + sheet.y[i] < -ROAMING || cy + sheet.y[i] > tall)) continue
            val piece = sheet.piece[i]
            val strength = if (piece < 0) 0f else pieces[piece].strength
            // All that belongs to a chosen network stands up, as the chosen token does.
            val lift = if (piece < 0) 0f else max(pieces[piece].lift, choice * strength)
            val seed = sheet.seed[i]
            val ripple = CloudSheet.crest(reach, frame.ripples)
            val pulse = CloudSheet.pulse(reach, frame.pulseClock)
            val wave = swells[i]
            val high = sat(wave + 0.8f * ripple + 0.5f * pulse)
            var x = sheet.x[i]
            var y = sheet.y[i]
            if (here < 1f) {
                val out = 1f - (1f - here).pow(3)
                val angle = (out - 1f) * (0.7f + 0.5f * seed)
                val way = 70f / reach + (1f - 70f / reach) * out
                val turned = (x * cos(angle) - y * sin(angle)) * way
                y = (x * sin(angle) + y * cos(angle)) * way
                x = turned
            }
            if (ripple > 0f) {
                val far = max(hypot(x, y), 1f)
                x += x / far * 9f * ripple
                y += y / far * 9f * ripple
            }
            val z = sheet.z[i] + CloudSheet.HEIGHT * wave + 34f * ripple * (0.5f + seed) + 12f * pulse + 16f * lift
            // The dye runs out along the sheet as its piece of the ring is laid, clockwise from the top. A grain takes it
            // or leaves it at once, each at a moment of its own.
            val dye = if (piece < 0) 0f else (1f - choice * (1f - strength)) * smooth(sheet.turn[i], sheet.turn[i] + 0.08f, laid)
            val row = if (dye > 0.1f + 0.8f * seed) piece + 1 else 0
            val near = CloudSheet.EYE / max(CloudSheet.EYE - z, 40f)
            val size = sheet.radius[i] * (0.70f + 0.95f * high)
            val radius = size * near * (1f + 0.35f * lift) * smooth(0f, 0.25f, here)
            val atX = (cx + x * near + slideX * z) * unit
            val atY = (cy + y * near + slideY * z) * unit
            val hush = 0.35f + 0.65f * smooth(-18f, 14f, atY / unit - cy + quiet)
            val back = 1f - choice * (1f - (0.25f + 0.75f * strength))

            val blur = 0.8f + 0.085f * z
            val soft = size + blur
            val shadowX = (cx + x + throwX * z) * unit
            val shadowY = (cy + y + throwY * z) * unit
            val dim = 0.72f * sat(1.7f * size * size / (soft * soft)) * smooth(0.2f, 0.9f, here) * (1f - choice * (1f - strength)) * hush
            if (dim > 0.01f && shadowX > -20f && shadowX < width + 20f && shadowY > -20f && shadowY < height + 20f) {
                shadows.put(
                    shadowX, shadowY, soft * unit, sprites.shadowRow,
                    ((blur / soft - 0.2f) / 0.8f * (CloudSprites.PHASES - 1) + 0.5f).toInt().coerceIn(0, CloudSprites.PHASES - 1),
                    shade(if (row == 0) null else pieces[piece].color, dim, frame.dark),
                )
            }
            if (atX > -20f && atX < width + 20f && atY > -20f && atY < height + 20f) {
                val shown = smooth(0f, 0.3f, here) * back * hush * (0.78f + 0.22f * high)
                balls.ball(atX, atY, radius * unit, row, seed + glance(frame.tiltX, frame.tiltY, x, y), shown)
            }
        }
        scope.drawIntoCanvas {
            shadows.draw(it.nativeCanvas, sprites)
            balls.draw(it.nativeCanvas, sprites)
        }
    }

    private fun shade(color: Color?, alpha: Float, dark: Boolean): Int {
        val a = (sat(alpha) * 255f).toInt() shl 24
        if (dark) return a
        val part = if (color == null) 0f else 0.6f
        fun mix(plain: Float, dyed: Float) = ((plain + (dyed * 0.45f - plain) * part) * 255f).toInt()
        return a or (mix(0.36f, color?.red ?: 0f) shl 16) or (mix(0.29f, color?.green ?: 0f) shl 8) or mix(0.28f, color?.blue ?: 0f)
    }

    /** The grains for an area from the mark, laid out anew only when the pieces change or more of the page is seen. */
    private fun lay(fromX: Float, fromY: Float, toX: Float, toY: Float, frame: PearlChartFrame): CloudSheet? {
        val pieces = frame.groups
        val known = sheet
        var same = known != null && starts.size == pieces.size
        if (same) {
            for (k in pieces.indices) if (starts[k] != pieces[k].start || sweeps[k] != pieces[k].sweep) same = false
        }
        // On the widest screens the sheet ends before the page does.
        val fits = known != null && max(fromX, -FARTHEST) >= left && max(fromY, -FARTHEST) >= top &&
            min(toX, FARTHEST) <= right && min(toY, FARTHEST) <= bottom
        if (same && fits) return known
        if (!fits) {
            // The header's edges are drawn apart from the header: the sheet is laid for all that was asked for.
            left = max(min(left, fromX - MARGIN), -FARTHEST)
            top = max(min(top, fromY - MARGIN), -FARTHEST)
            right = min(max(right, toX + MARGIN), FARTHEST)
            bottom = min(max(bottom, toY + MARGIN), FARTHEST)
        }
        starts = FloatArray(pieces.size) { pieces[it].start }
        sweeps = FloatArray(pieces.size) { pieces[it].sweep }
        return CloudSheet.of(left, top, right, bottom, starts, sweeps).also { sheet = it }
    }

    private fun sprites(frame: PearlChartFrame): CloudSprites {
        val inks = IntArray(frame.groups.size) { frame.groups[it].color.toArgb() }
        sprites?.takeIf { spritesDark == frame.dark && it.isFor(inks) }?.let { return it }
        spritesDark = frame.dark
        return CloudSprites(inks, frame.dark).also { sprites = it }
    }

    companion object {
        /** Seconds after which the waves' clock comes round, without a jump. */
        const val CLOCK = CloudSheet.CLOCK

        /** Milliseconds until every grain lies in its place. */
        const val GATHERING_MS = 1_900

        /** Room round what is seen, so the mark can move with the tilt without the grains being laid out anew. */
        private const val MARGIN = 40f
        private const val FARTHEST = 1_000f
        private const val ROAMING = 80f
    }
}

/** A part of a globe: how much of it, where, and its dye. [direction] as [CloudGlobeMath.direction] gives it. */
@Immutable
class CloudPart(val share: Float, val direction: FloatArray, val color: Color) {
    override fun equals(other: Any?): Boolean =
        other is CloudPart && share == other.share && color == other.color && direction.contentEquals(other.direction)

    override fun hashCode(): Int = (share.hashCode() * 31 + color.hashCode()) * 31 + direction.contentHashCode()
}

/** Where a globe has turned to. [drift]: how fast it goes round by itself, in radians a second. */
@Stable
class CloudGlobeState(private val drift: Float = 0f) {
    private var turned by mutableFloatStateOf(0f)
    internal var come by mutableFloatStateOf(1f)
        private set
    private var gathering = false

    /** Goes up each time something begins to move, to wake the frame loop. */
    internal var stirred by mutableIntStateOf(0)
        private set
    internal val isSettling: Boolean get() = gathering

    /** The turn about the upright axis while the phone leans by [tiltX]. */
    fun yaw(tiltX: Float): Float = turned - tiltX * 0.30f

    fun pitch(tiltY: Float): Float = REST_PITCH + tiltY * 0.16f

    /** The grains come in from far out and close into the ball. */
    fun gather() {
        come = 0f
        gathering = true
        stirred++
    }

    internal fun step(dt: Float, alive: Boolean) {
        if (alive) turned += drift * dt
        if (gathering) {
            come = min(come + dt / GATHERING, 1f)
            if (come == 1f) gathering = false
        }
    }

    /** At rest and whole: nothing may move. */
    internal fun settle() {
        come = 1f
        gathering = false
    }

    /** Where [direction] is drawn now: see [CloudGlobeMath.place]. */
    fun place(direction: FloatArray, radius: Float, tiltX: Float, tiltY: Float): FloatArray =
        CloudGlobeMath.place(direction, radius, yaw(tiltX), pitch(tiltY))

    companion object {
        /** How far the globe leans towards the eye while the phone is held straight. */
        const val REST_PITCH = -0.18f

        internal const val GATHERING = 1.5f
    }
}

/**
 * A ball of grains that turns. [middle] is the ball's centre in dp. [alive] lets it move by itself; [motion] off draws it
 * still. [tilt] is where the eye has gone, -1 to 1 to the right and down: what is near goes the other way. It is read while
 * drawing.
 */
@Composable
fun CloudGlobe(
    state: CloudGlobeState,
    parts: List<CloudPart>,
    radius: Dp,
    grains: Int,
    middle: () -> Offset,
    modifier: Modifier = Modifier,
    motion: Boolean = true,
    alive: Boolean = true,
    dark: Boolean = false,
    tilt: () -> Offset = { Offset(-LitLightRig.x, -LitLightRig.y) },
) {
    val renderer = remember { GlobeRenderer() }
    val moves by rememberUpdatedState(alive && motion)
    LaunchedEffect(motion) { if (!motion) state.settle() }
    LaunchedEffect(state, state.stirred, moves) {
        var last = 0L
        var stepped = 0L
        fun step(now: Long) {
            if (last == 0L) stepped = now
            last = now
            // What goes on by itself is drawn thirty times a second.
            if (state.isSettling || now - stepped >= SLOW_STEP_NANOS) {
                state.step(((now - stepped) / 1_000_000_000f).coerceIn(0f, 0.1f), moves)
                stepped = now
            }
        }
        while (moves || state.isSettling) {
            if (state.isSettling) withFrameNanos(::step) else withInfiniteAnimationFrameNanos(::step)
        }
    }
    Canvas(modifier) {
        renderer.draw(this, state, parts, radius.value, grains, middle(), dark, tilt())
    }
}

private const val SLOW_STEP_NANOS = 31_000_000L

private class GlobeRenderer {
    private var ball: CloudBall? = null
    private var laidParts: List<CloudPart>? = null
    private var sprites: CloudSprites? = null
    private var inks = IntArray(0)
    private var wasDark = false
    private val back = CloudBatch()
    private val front = CloudBatch()

    fun draw(
        scope: DrawScope, state: CloudGlobeState, parts: List<CloudPart>, radius: Float, grains: Int, middle: Offset,
        dark: Boolean, tilt: Offset,
    ) {
        if (!cloudsAreDrawn || parts.isEmpty() || grains <= 0) return
        val known = ball
        val ball = if (known != null && laidParts == parts && known.count == grains && known.radius == radius) known else {
            laidParts = parts
            CloudBall(grains, radius, FloatArray(parts.size) { parts[it].share }, parts.map { it.direction }).also { this.ball = it }
        }
        val wanted = IntArray(parts.size) { parts[it].color.toArgb() }
        val sprites = sprites?.takeIf { wasDark == dark && inks.contentEquals(wanted) } ?: CloudSprites(wanted, dark).also {
            this.sprites = it
            inks = wanted
            wasDark = dark
        }
        val unit = scope.density
        val yaw = state.yaw(tilt.x)
        val pitch = state.pitch(tilt.y)
        val cosYaw = cos(yaw)
        val sinYaw = sin(yaw)
        val cosPitch = cos(pitch)
        val sinPitch = sin(pitch)
        val come = state.come
        back.begin(ball.count)
        front.begin(ball.count)
        for (i in 0 until ball.count) {
            val seed = ball.seed[i]
            val here = sat((come - 0.55f * ball.start[i]) / 0.45f)
            if (here <= 0f) continue
            var scale = 1f
            var x = ball.places[3 * i]
            val y0 = ball.places[3 * i + 1]
            var z = ball.places[3 * i + 2]
            if (here < 1f) {
                // From far out it swings in round the upright axis.
                val out = 1f - (1f - here).pow(3)
                scale += (0.8f + 1.4f * seed) * (1f - out)
                val angle = (1f - out) * (1.4f + 1.2f * seed)
                val turned = x * cos(angle) - z * sin(angle)
                z = x * sin(angle) + z * cos(angle)
                x = turned
            }
            x *= scale
            z *= scale
            val y = y0 * scale
            val ax = x * cosYaw + z * sinYaw
            val az = z * cosYaw - x * sinYaw
            val qy = y * cosPitch - az * sinPitch
            val qz = az * cosPitch + y * sinPitch
            val near = CloudGlobeMath.near(qz)
            val atX = ax * near
            val atY = qy * near
            val shown = (0.16f + 0.84f * sat(0.5f + 0.5f * qz / radius)) * smooth(0f, 0.3f, here)
            (if (qz > 0f) front else back).ball(
                (middle.x + atX) * unit, (middle.y + atY) * unit, ball.size[i] * near * smooth(0f, 0.25f, here) * unit,
                if (ball.seam[i]) 0 else ball.part[i] + 1, seed + glance(tilt.x, tilt.y, ax, qy), shown,
            )
        }
        scope.drawIntoCanvas {
            back.draw(it.nativeCanvas, sprites)
            front.draw(it.nativeCanvas, sprites)
        }
    }

}

/**
 * Strings of grains that hang from a chart's line: they drop as the line is drawn, swing when the phone turns and part
 * under a finger.
 */
internal class CurtainRenderer {
    private var curtain: CloudCurtain? = null
    private var sprites: CloudSprites? = null
    private val batch = CloudBatch()

    /**
     * [lineY] gives the line's height, in pixels from the top, at a place along it from 0 to 1. [end]: where the line ends
     * across, in pixels. [since]: seconds since it began to be drawn, over [drawing] seconds. [finger]: the place under the
     * finger, held by [held].
     */
    fun draw(
        scope: DrawScope, end: Float, color: Color, dark: Boolean, since: Float, drawing: Float, finger: Float, held: Float,
        lineY: (Float) -> Float,
    ) {
        if (!cloudsAreDrawn || end <= 0f) return
        val unit = scope.density
        val width = end / unit
        val height = scope.size.height / unit
        val curtain = curtain?.takeIf { it.width == width && it.height == height } ?: CloudCurtain(width, height).also { curtain = it }
        val ink = intArrayOf(color.toArgb())
        val sprites = sprites?.takeIf { it.isFor(ink) } ?: CloudSprites(ink, dark).also { sprites = it }
        val tiltX = LitLightRig.x
        val tiltY = LitLightRig.y
        batch.begin(curtain.count)
        var string = -1f
        var line = 0f
        for (i in 0 until curtain.count) {
            val along = curtain.along[i]
            if (along != string) {
                string = along
                line = lineY(along) / unit
            }
            val deep = curtain.down[i] / max(height - line, 1f)
            if (deep >= 1f) continue
            // Each grain drops down its string once the line has got here, the lower ones later.
            val seed = curtain.seed[i]
            val gone = since - CloudCurtain.wait(along, deep, seed, drawing)
            if (gone <= 0f) continue
            val swing = 0.5f * (curtain.near[i] + 26f * deep)
            val off = (along - finger) * width
            val hold = if (held > 0f) held * exp(-off * off / 900f) else 0f
            val x = along * width + tiltX * swing + off * 0.35f * hold
            val y = line + curtain.down[i] * CloudCurtain.fall(gone) + tiltY * swing
            val beyond = if (held > 0f && along > finger + 0.004f) 1f - 0.7f * held else 1f
            batch.ball(
                x * unit, y * unit, curtain.radius[i] * (1f - 0.45f * deep) * (1f + 0.7f * hold) * unit,
                if (curtain.dyed[i]) 1 else 0, seed + glance(tiltX, tiltY, x, y), (1f - deep).pow(1.3f) * beyond * sat(gone * 5f),
            )
        }
        scope.drawIntoCanvas { batch.draw(it.nativeCanvas, sprites) }
    }

    companion object {
        /** Seconds from the line's start until every grain hangs still. */
        const val HANGING = CloudCurtain.DROPPING
    }
}
