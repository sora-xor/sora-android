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

    /** The two wider discs under the stack, which sink into the page. */
    const val OUTER_DISC = GROUP_DISC * 1.42f
    const val OUTERMOST_DISC = GROUP_DISC * 1.86f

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

    /** Discs under the mark, counted from the collar (0) outwards. */
    const val DISCS = 6

    /**
     * How far disc [index] has come out from under the mark when the whole has risen by [rise]: 0 to 1 and a little
     * over. The outermost leaves first, as a ripple does. The same curve as the shader's.
     */
    fun spread(index: Int, rise: Float): Float {
        val start = 0.05f * (DISCS - 1 - index)
        val end = 0.76f + 0.04f * index
        val x = ((rise - start) / (end - start)).coerceIn(0f, 1f) - 1f
        return 1f + 2.2f * x * x * x + 1.2f * x * x
    }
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
    val bottomFade: Float,
    val dark: Boolean,
)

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
            val density = scope.density
            shader.setFloatUniform("view", scope.size.width / density, scope.size.height / density, density, frame.bottomFade)
            shader.setFloatUniform(
                "center", frame.center.x, frame.center.y, PearlChartGeometry.MARK_RADIUS, if (frame.dark) 1f else 0f,
            )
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
            shader.setFloatUniform("groupArcs", groups.arcs)
            shader.setFloatUniform("groupInks", groups.inks)
            shader.setFloatUniform("networkArcs", networks.arcs)
            shader.setFloatUniform("networkInks", networks.inks)
            scope.drawRect(brush)
        }
    }
}
