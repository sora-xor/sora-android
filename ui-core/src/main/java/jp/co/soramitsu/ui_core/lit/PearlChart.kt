package jp.co.soramitsu.ui_core.lit

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay

/**
 * The stack of discs the chart is drawn on, in dp. One set of numbers for the shader, the plain drawing and the hit
 * test.
 */
object PearlChartGeometry {
    const val MARK_RADIUS = 31f
    const val COLLAR_RADIUS = 38f
    const val NETWORK_DISC = 60f
    const val GROUP_DISC = 90f
    const val BASE_RADIUS = 101f

    /**
     * Round the base plain rings go on to the edges of the header: ring k ends k * ([RING_WIDTH] + [RING_WIDENING] * k)
     * beyond the base, each a little wider than the one before.
     */
    const val RING_WIDTH = 25f
    const val RING_WIDENING = 1f

    /** The most discs the shader looks through. */
    const val DISC_LIMIT = 24

    /** The pieces' middle line and half width on each ring. */
    const val GROUP_MIDDLE = 75f
    const val GROUP_HALF = 11.5f
    const val NETWORK_MIDDLE = 49f
    const val NETWORK_HALF = 8f

    /** How far apart two neighbours lie. */
    const val GAP = 2.2f

    /** How far a disc stands above the one it lies on. */
    const val STEP = 3.4f

    /** How far a ring's disc lies under the top of the stack, which the mark stands on. */
    const val GROUP_DEPTH = 2 * STEP
    const val NETWORK_DEPTH = STEP

    /** How far the stack leans at full deflection, per dp of height, and how far the lamp moves. */
    const val LEAN = 0.75f
    const val LAMP = 0.5f

    /**
     * The radius of disc [index], counted from the collar (0) outwards: the inner ring's, the outer ring's, the base,
     * and the rings round it.
     */
    fun radius(index: Int): Float = when (index) {
        0 -> COLLAR_RADIUS
        1 -> NETWORK_DISC
        2 -> GROUP_DISC
        else -> BASE_RADIUS + (index - 3) * (RING_WIDTH + RING_WIDENING * (index - 3))
    }

    /** The first disc that covers everything up to [reach] dp from the mark, however the stack leans. */
    fun widestDisc(reach: Float): Int =
        (3 until DISC_LIMIT).firstOrNull { radius(it) >= reach + it * STEP * LEAN * SQRT_2 + 4f } ?: (DISC_LIMIT - 1)

    /** The first disc that covers all of an area of [width] by [height] dp round a mark at ([x], [y]) in it. */
    fun widestDisc(x: Float, y: Float, width: Float, height: Float): Int =
        widestDisc(hypot(max(x, width - x), max(y, height - y)))

    /** How much of a ring outside the base is there: its shell is thin, and the page shows through. */
    fun body(index: Int): Float = if (index < 4) 1f else max(0.86f - 0.03f * (index - 4), 0.70f)

    private const val SQRT_2 = 1.4142135f

    /**
     * How far disc [index] has come out from under the mark when the whole has risen by [rise]: 0 to 1 and a little
     * over. The outer ones leave first, as a ripple does. The same curve as the shader's.
     */
    fun spread(index: Int, rise: Float): Float {
        val start = 0.05f * max(5 - index, 0)
        val end = min(0.76f + 0.04f * index, 1f)
        val x = ((rise - start) / (end - start)).coerceIn(0f, 1f) - 1f
        return 1f + 2.2f * x * x * x + 1.2f * x * x
    }
}

/**
 * A wave that runs out once through the shell, from the mark to the header's farthest corner, [reach] dp away. Seconds
 * count from when it set out; both apps run the same curves.
 */
object PearlRipple {
    const val SECONDS = 1.5f

    /** The most waves on their way at once. */
    const val LIMIT = 2

    private const val START = 10f
    private const val BEYOND = 40f
    private const val PACE = 1.45f
    private const val SLOWING = 0.45f

    /** How far from the mark's centre the crest is, in dp. It slows down on its way. */
    fun distance(seconds: Float, reach: Float): Float {
        val t = seconds / SECONDS
        return START + (reach + BEYOND) * t * (PACE - SLOWING * t)
    }

    fun strength(seconds: Float): Float {
        val t = seconds / SECONDS
        return min(t / 0.05f, 1f) * (1f - ((t - 0.5f) / 0.5f).coerceIn(0f, 1f))
    }

    /** When the crest passes [distance] dp from the mark's centre. */
    fun secondsTo(distance: Float, reach: Float): Float {
        val way = ((distance - START) / (reach + BEYOND)).coerceIn(0f, 1f)
        return SECONDS * (PACE - sqrt(PACE * PACE - 4f * SLOWING * way)) / (2f * SLOWING)
    }

    /** The mark is pressed as the wave leaves it, and swings back: its size, 1 at rest. */
    fun mark(seconds: Float, strength: Float): Float =
        if (seconds < 0f || seconds >= MARK_SECONDS) 1f else 1f - 0.13f * strength * exp(-6.5f * seconds) * sin(15f * seconds)

    private const val MARK_SECONDS = 0.9f
}

/**
 * One piece of shell on a ring. Angles in radians from the top, clockwise. [strength] 1 keeps its dye; 0 is plain
 * shell, as the others are while one is chosen. [lift] 1 stands up from the ring: the chosen one.
 */
class PearlChartPiece(
    val start: Float,
    val sweep: Float,
    val color: Color,
    val strength: Float = 1f,
    val lift: Float = 0f,
)

/**
 * True while the phone cannot keep up with the chart's own motion: frames came late for over a second. The sheen and
 * the tilt, the only things that ask for frames on their own, then rest; the scene still draws for everything that
 * means something (new pieces, a selection, a finished read). A busy moment passes, so they try again after a rest
 * that doubles each time it is needed.
 */
object PearlChartPerformance {
    var isSlow by mutableStateOf(false)
        private set
    private var restMillis = 30_000L

    fun markSlow() {
        isSlow = true
    }

    /** Called while [isSlow], from whatever is on screen to try again later. */
    suspend fun restThenRetry() {
        delay(restMillis)
        restMillis = (restMillis * 2L).coerceAtMost(600_000L)
        isSlow = false
    }
}

/** Everything the chart's shader reads for one frame. Lengths are in dp. */
class PearlChartFrame(
    /** The mark's centre in the scope that is drawn into; the rings fill all of that scope. */
    val center: Offset,
    val tiltX: Float,
    val tiltY: Float,
    val groups: List<PearlChartPiece>,
    val networks: List<PearlChartPiece>,
    /** How far the discs have spread from under the mark, and how much of the chart has been laid: 0 to 1. */
    val rise: Float,
    val laid: Float,
    /** Where the sheen is on its lap, in radians, and how bright. */
    val sheenAngle: Float,
    val sheenPower: Float,
    /** Seconds into the pulses that run out while balances are read; negative when there is none. */
    val pulseClock: Float,
    /** The flare when a read finishes: 1 at its height, dying away to 0. */
    val bloom: Float,
    val dark: Boolean,
    /** How much larger than life the scene is drawn. [center] is in dp of the drawn size. */
    val zoom: Float = 1f,
    /** For each wave that runs out how far it has come, in dp, and its strength; zeros when there is none. */
    val ripples: FloatArray = NO_RIPPLES,
    /** The size of the mark, which a wave that leaves it presses: 1 at rest. */
    val mark: Float = 1f,
) {
    companion object {
        val NO_RIPPLES = FloatArray(PearlRipple.LIMIT * 2)
    }
}

/**
 * The chart traced per pixel, on Android 13 and later. [isAvailable] is false below that or if the shader does not
 * build on this device; the caller keeps its plain drawing then.
 */
class PearlChartRenderer {
    private val state: Any? = shared()

    val isAvailable: Boolean get() = state != null

    fun draw(scope: DrawScope, frame: PearlChartFrame) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (state as? Compiled)?.draw(scope, frame)
        }
    }

    companion object {
        /** The most pieces each ring can carry. */
        const val GROUP_LIMIT = 12
        const val NETWORK_LIMIT = 4

        private val lock = Any()
        private var tried = false
        private var compiled: Any? = null

        /** Builds the shader ahead of the first chart. Call it off the main thread. */
        fun preload() {
            shared()
        }

        /** One compiled shader for the process: uniforms are set just before each draw, and a draw keeps its own copy. */
        private fun shared(): Any? = synchronized(lock) {
            if (!tried) {
                tried = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    compiled = try {
                        Compiled()
                    } catch (_: RuntimeException) {
                        null
                    }
                }
            }
            compiled
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Compiled {
        private val shader = RuntimeShader(PEARL_CHART_SHADER)
        private val brush = ShaderBrush(shader)
        private val groups = Ring(GROUP_LIMIT)
        private val networks = Ring(NETWORK_LIMIT)

        private class Ring(val limit: Int) {
            val arcs = FloatArray(limit * 4)
            val inks = FloatArray(limit * 4)

            /** How many of [pieces] the shader is given. */
            fun fill(pieces: List<PearlChartPiece>): Float {
                arcs.fill(0f)
                inks.fill(0f)
                val count = pieces.size.coerceAtMost(limit)
                for (index in 0 until count) {
                    val piece = pieces[index]
                    arcs[index * 4] = piece.start - (PI / 2).toFloat()
                    arcs[index * 4 + 1] = piece.sweep
                    arcs[index * 4 + 2] = piece.strength
                    arcs[index * 4 + 3] = piece.lift
                    inks[index * 4] = piece.color.red
                    inks[index * 4 + 1] = piece.color.green
                    inks[index * 4 + 2] = piece.color.blue
                    inks[index * 4 + 3] = 1f
                }
                return count.toFloat()
            }
        }

        fun draw(scope: DrawScope, frame: PearlChartFrame) {
            val density = scope.density * frame.zoom
            val width = scope.size.width / density
            val height = scope.size.height / density
            val x = frame.center.x / frame.zoom
            val y = frame.center.y / frame.zoom
            val widest = PearlChartGeometry.widestDisc(x, y, width, height)
            shader.setFloatUniform("view", width, height, density, widest.toFloat())
            shader.setFloatUniform("center", x, y, PearlChartGeometry.MARK_RADIUS * frame.mark, if (frame.dark) 1f else 0f)
            shader.setFloatUniform(
                "pose",
                frame.tiltX * PearlChartGeometry.LEAN,
                frame.tiltY * PearlChartGeometry.LEAN,
                frame.tiltX * PearlChartGeometry.LAMP,
                frame.tiltY * PearlChartGeometry.LAMP,
            )
            shader.setFloatUniform("state", frame.rise, frame.laid, frame.bloom, frame.pulseClock)
            shader.setFloatUniform(
                "info", groups.fill(frame.groups), networks.fill(frame.networks), frame.sheenAngle, frame.sheenPower,
            )
            shader.setFloatUniform(
                "bands",
                PearlChartGeometry.GROUP_MIDDLE,
                PearlChartGeometry.GROUP_HALF,
                PearlChartGeometry.NETWORK_MIDDLE,
                PearlChartGeometry.NETWORK_HALF,
            )
            shader.setFloatUniform(
                "discs",
                PearlChartGeometry.COLLAR_RADIUS,
                PearlChartGeometry.NETWORK_DISC,
                PearlChartGeometry.GROUP_DISC,
                PearlChartGeometry.BASE_RADIUS,
            )
            shader.setFloatUniform("ripples", frame.ripples)
            shader.setFloatUniform("groupArcs", groups.arcs)
            shader.setFloatUniform("groupInks", groups.inks)
            shader.setFloatUniform("networkArcs", networks.arcs)
            shader.setFloatUniform("networkInks", networks.inks)
            scope.drawRect(brush)
        }
    }
}
