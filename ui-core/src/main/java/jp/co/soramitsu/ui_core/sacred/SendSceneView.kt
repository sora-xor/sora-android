package jp.co.soramitsu.ui_core.sacred

import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.min
import jp.co.soramitsu.ui_core.lit.LitLightRig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the send status scene's shader reads each frame, named as its uniforms are. */
internal class SendSceneUniforms(
    val view: FloatArray,
    val lamp: FloatArray,
    val rings: List<FloatArray>,
    val flash: FloatArray,
    val token: FloatArray,
    val tint: FloatArray,
) {
    companion object {
        private val BEAD = floatArrayOf(0.95f, 0.16f, 0.16f)
        private val OCHRE = floatArrayOf(0.541f, 0.353f, 0.047f)

        /** @param pixels the side of the square the scene is drawn in; [tiltX], [tiltY] how the phone is held, -1..1. */
        fun of(
            frame: SendScene.Frame,
            pixels: Float,
            seconds: Float,
            tiltX: Float,
            tiltY: Float,
        ): SendSceneUniforms {
            val arcs = frame.arcs
            fun light(channel: Int) = BEAD[channel] + (OCHRE[channel] - BEAD[channel]) * frame.checking
            return SendSceneUniforms(
                // Last, how wide the token is seen: its shadow narrows while it turns over.
                view = floatArrayOf(pixels, pixels, seconds, abs(cos(frame.flip))),
                lamp = floatArrayOf(tiltX * 0.5f, tiltY * 0.5f, tiltX * 0.9f, tiltY * 0.9f),
                rings = arcs.map { floatArrayOf(it.head, it.span, it.bead, it.taper) },
                flash = floatArrayOf(arcs[0].flash, arcs[1].flash, arcs[2].flash, frame.checking),
                token = floatArrayOf(frame.lift, frame.ripple, frame.spread, pixels / SendScene.SIDE_TO_RADIUS),
                tint = floatArrayOf(light(0), light(1), light(2), frame.drained),
            )
        }
    }
}

/** Draws a frame of the send status scene with its shader (the generated [SEND_SHADER]). */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class SendSceneTracer {
    /** Throws a [RuntimeException] on a device that will not build the shader. */
    private val shader = RuntimeShader(SEND_SHADER)
    private val brush = ShaderBrush(shader)

    fun draw(scope: DrawScope, uniforms: SendSceneUniforms) {
        shader.setFloatUniform("view", uniforms.view)
        shader.setFloatUniform("lamp", uniforms.lamp)
        shader.setFloatUniform("ring0", uniforms.rings[0])
        shader.setFloatUniform("ring1", uniforms.rings[1])
        shader.setFloatUniform("ring2", uniforms.rings[2])
        shader.setFloatUniform("flash", uniforms.flash)
        shader.setFloatUniform("token", uniforms.token)
        shader.setFloatUniform("tint", uniforms.tint)
        scope.drawRect(brush)
    }
}

/** One built shader for the process: its uniforms are set just before each draw, and a draw keeps its own copy. */
internal object SendSceneShader {
    private val lock = Any()
    private var tried = false
    private var built: Any? = null

    /** The built shader if there is one by now; never builds it. */
    val ready: Any? get() = synchronized(lock) { built }

    /** Builds the shader, once for the process; null where the device will not. Call it off the main thread. */
    fun build(): Any? = synchronized(lock) {
        if (!tried) {
            tried = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                built = try {
                    SendSceneTracer()
                } catch (broken: RuntimeException) {
                    Log.w("SoraSend", "The send scene's shader did not build", broken)
                    null
                }
            }
        }
        built
    }
}

/**
 * Where the scene stands and the time it is drawn at. The scene is told its steps and the frame clock's time; what is
 * drawn is worked out from both and from nothing else.
 */
@Stable
internal class SendSceneState(step: SendScene.Step, checking: Boolean, private val clock: () -> Double) {
    private val opened: Double = clock()
    var scene by mutableStateOf(
        SendScene(if (step == SendScene.Step.SIGNING) opened else opened - LONG_AGO).let {
            // A screen made again in the middle of a send does not play what has already been seen.
            val when_ = if (step > SendScene.Step.RECEIVED) opened - LONG_AGO else opened
            val stepped = it.advance(step, when_)
            if (checking) stepped.beginChecking(when_) else stepped
        }
    )
        private set
    private var now by mutableDoubleStateOf(opened)

    fun show(step: SendScene.Step, checking: Boolean) {
        var next = scene
        if (checking) next = next.beginChecking(clock())
        next = next.advance(step, clock())
        if (next !== scene) scene = next
    }

    fun tick(nanos: Long) {
        now = nanos / NANOS
    }

    val isMoving: Boolean get() = scene.isMoving(clock())

    /** Seconds since the scene opened: the grain runs on it. */
    val seconds: Float get() = max(0.0, now - opened).toFloat()

    fun frame(moves: Boolean): SendScene.Frame = if (moves) scene.frame(now) else scene.still()

    companion object {
        const val NANOS = 1_000_000_000.0

        /** The frame clock's own clock. */
        fun uptime(): Double = System.nanoTime() / NANOS
        private const val LONG_AGO = 60.0
    }
}

/**
 * The send status scene ([SendScene]): drawn per pixel and moving where [motion] allows it and the device can, and in
 * plain paint and still where not. A step shows in the frame it is told. Nothing in it is for a screen reader.
 *
 * @param motion the device's motion policy: the full effect tier, no power saving, animations not removed
 * @param token what is being sent, round, at the diameter it is given
 */
@Composable
fun SendSceneView(
    step: SendScene.Step,
    checking: Boolean,
    motion: Boolean,
    modifier: Modifier = Modifier,
    token: @Composable (diameter: Dp) -> Unit,
) {
    val context = LocalContext.current
    val inspecting = LocalInspectionMode.current
    val allowed = motion && !inspecting && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !remember(context) { LitLightRig.isHot(context) }
    val tracer by produceState(initialValue = SendSceneShader.ready.takeIf { allowed }, allowed) {
        value = if (allowed) withContext(Dispatchers.Default) { SendSceneShader.build() } else null
    }
    // Until the shader is there, and where it never is, the plain picture stands still.
    val moves = tracer != null
    val state = remember { SendSceneState(step, checking, SendSceneState::uptime) }
    SideEffect { state.show(step, checking) }
    LaunchedEffect(step, checking, moves) {
        while (moves && state.isMoving) {
            // Until it comes to an end there is no last frame: what waits for the screen to be still does not wait for it.
            if (state.scene.step < SendScene.Step.UNKNOWN) withInfiniteAnimationFrameNanos(state::tick)
            else withFrameNanos(state::tick)
        }
        // One more, so that what rests is where it comes to rest.
        if (moves) withFrameNanos(state::tick)
    }
    BoxWithConstraints(
        modifier = modifier.aspectRatio(1f).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val side = min(maxWidth, maxHeight)
        val radius = side / SendScene.SIDE_TO_RADIUS
        if (moves) {
            SendSceneTraced(state, side, tracer)
        } else {
            val still = remember { SendSceneStill() }
            Canvas(Modifier.fillMaxSize()) { with(still) { draw(state.frame(moves = false)) } }
        }
        SendSceneToken(state, radius, moves, token)
    }
}

/**
 * Draws the scene once where nobody sees it, so the GPU has built it before the first frame that counts. Put it on the
 * screen before the one that shows the scene.
 */
@Composable
fun SendSceneWarmUp(motion: Boolean) {
    if (!motion || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val tracer by produceState(initialValue = SendSceneShader.ready) {
        value = withContext(Dispatchers.Default) { SendSceneShader.build() }
    }
    val built = tracer as? SendSceneTracer ?: return
    val one = with(LocalDensity.current) { 1f.toDp() }
    Spacer(
        Modifier
            .requiredSize(one)
            .graphicsLayer { alpha = 0.01f }
            .clearAndSetSemantics { }
            .drawBehind {
                val frame = SendScene(0.0).frame(1.0)
                built.draw(this, SendSceneUniforms.of(frame, SCENE_SIDE_DP, 0f, 0f, 0f))
            }
    )
}

private const val SCENE_SIDE_DP = 331f

/** At most this many pixels to the dp are traced, as on the iPhone; the system stretches them to the view. */
private const val TRACED_PIXELS_PER_DP = 2f

@Composable
internal fun SendSceneTraced(state: SendSceneState, side: Dp, tracer: Any?) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val built = tracer as? SendSceneTracer ?: return
    val density = LocalDensity.current.density
    val scale = min(1f, TRACED_PIXELS_PER_DP / density)
    Spacer(
        Modifier
            .requiredSize(side * scale)
            .graphicsLayer {
                scaleX = 1f / scale
                scaleY = 1f / scale
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawBehind {
                val frame = state.frame(moves = true)
                built.draw(this, SendSceneUniforms.of(frame, size.width, state.seconds, LitLightRig.x, LitLightRig.y))
            }
    )
}

/** The token over the stack, and the red glass it turns over to. Both follow the scene without composing anything. */
@Composable
internal fun SendSceneToken(
    state: SendSceneState,
    radius: Dp,
    moves: Boolean,
    token: @Composable (diameter: Dp) -> Unit,
) {
    Box(
        modifier = Modifier
            .size(radius * 2)
            .graphicsLayer {
                val lift = state.frame(moves).lift
                translationY = -size.height / 2f * 0.10f * lift
                scaleX = 1f + 0.07f * lift
                scaleY = 1f + 0.07f * lift
                clip = false
            },
        contentAlignment = Alignment.Center,
    ) {
        // The camera stands eleven radii above the page.
        val camera = 11f * radius.value / 72f
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val turn = state.frame(moves).flip
                    rotationY = degrees(turn)
                    cameraDistance = camera
                    // A face past edge-on is the other side's.
                    alpha = if (turn > HALF_TURN) 0f else 1f
                },
            contentAlignment = Alignment.Center,
        ) { token(radius * 2) }
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val turn = state.frame(moves).flip
                    rotationY = degrees(turn) - 180f
                    cameraDistance = camera
                    alpha = if (turn > HALF_TURN) 1f else 0f
                }
                .drawBehind { redGlass(state.frame(moves).tick) }
        )
    }
}

private const val HALF_TURN = (PI / 2).toFloat()

private fun degrees(radians: Float): Float = radians * 180f / PI.toFloat()

/** A disc of cut red glass with a white tick, [tick] of it drawn. */
private fun DrawScope.redGlass(tick: Float) {
    val side = size.minDimension
    val middle = Offset(side / 2f, side / 2f)
    val near = Offset(side * 0.2f, side * 0.1f)
    val far = Offset(side * 0.8f, side * 0.9f)
    // The bevel: lit on the lamp's side, dark on the other.
    drawCircle(
        Brush.linearGradient(0f to Color(0xFFF6696B), 0.45f to Color(0xFFD21F2A), 1f to Color(0xFF8E121B), start = near, end = far),
        side / 2f, middle,
    )
    // The flat face, with light pooled inside its far rim.
    val face = side * (0.5f - 0.055f)
    drawCircle(
        Brush.linearGradient(0f to Color(0xFFF23038), 0.55f to Color(0xFFDA2530), 1f to Color(0xFFB81A25), start = near, end = far),
        face, middle,
    )
    drawCircle(
        Brush.radialGradient(
            0f to Color(0x8CFF5A4E), 1f to Color(0x00FF5A4E),
            center = Offset(side * 0.70f, side * 0.78f), radius = side * 0.36f,
        ),
        face, middle,
    )
    // The cut's upper edge takes the lamp as a hard line.
    val edge = side * 0.445f
    drawArc(
        color = Color.White.copy(alpha = 0.55f),
        startAngle = 184f,
        sweepAngle = 101f,
        useCenter = false,
        topLeft = Offset(middle.x - edge, middle.y - edge),
        size = Size(edge * 2f, edge * 2f),
        style = Stroke(max(1f, side * 0.012f), cap = StrokeCap.Round),
    )
    if (tick <= 0f) return
    val points = SendTick.points(tick).map { Offset(it.x * side / 2f, it.y * side / 2f) }
    val path = Path().apply {
        moveTo(points.first().x, points.first().y)
        points.drop(1).forEach { lineTo(it.x, it.y) }
    }
    drawPath(path, Color(0xFFFFFAF2), style = Stroke(side * 0.095f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The tick's stroke, in units of the disc's radius from the disc's corner. */
internal object SendTick {
    private val corners = listOf(Offset(0.54f, 1.02f), Offset(0.87f, 1.36f), Offset(1.50f, 0.66f))

    /** The corners of the first [share] of it, the last one where the pen is. */
    fun points(share: Float): List<Offset> {
        val lengths = corners.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }
        var left = lengths.sum() * share.coerceIn(0f, 1f)
        val points = mutableListOf(corners.first())
        for ((index, length) in lengths.withIndex()) {
            val t = (left / length).coerceAtMost(1f)
            points += corners[index] + (corners[index + 1] - corners[index]) * t
            left -= length
            if (left <= 0f) break
        }
        return points
    }
}

/**
 * The scene at rest in plain paint: three discs of pearl with their channels full, empty or half drawn. What a phone
 * shows that does not play the traced scene. A half-drawn channel's tail runs out to a point, it does not fade: red
 * thinned over white would be pink.
 */
internal class SendSceneStill {
    private val tail = Path()

    fun DrawScope.draw(frame: SendScene.Frame) {
        val unit = size.minDimension / SendScene.SIDE_TO_RADIUS
        val middle = center
        val step = unit * SendScene.RING_STEP
        for (ring in SendScene.RING_COUNT - 1 downTo 0) {
            val radius = SendScene.ringRadius(ring) * unit
            shadow(middle + Offset(step * 0.63f, step * 0.83f), radius, step * 1.1f, 0.2f)
            drawCircle(
                Brush.linearGradient(
                    listOf(PEARL_LIT, PEARL, PEARL_SHADE),
                    start = middle - Offset(radius * 0.7f, radius * 0.7f),
                    end = middle + Offset(radius * 0.7f, radius * 0.7f),
                ),
                radius, middle,
            )
            drawCircle(RIM, radius, middle, style = Stroke(density * 0.75f))
            channel(frame.arcs[ring], frame, middle, radius - SendScene.CHANNEL_INSET * unit, SendScene.CHANNEL_WIDTH * unit)
        }
        // The token's own shadow: wider and softer the higher it hovers.
        val lift = frame.lift
        shadow(
            middle + Offset(unit * (0.05f + 0.22f * lift), unit * (0.07f + 0.34f * lift)),
            unit, unit * (0.09f + 0.30f * lift), 0.3f - 0.1f * lift,
        )
    }

    private fun DrawScope.channel(arc: SendScene.Arc, frame: SendScene.Frame, middle: Offset, radius: Float, width: Float) {
        drawCircle(BED, radius, middle, style = Stroke(width))
        drawCircle(BED_SHADE, radius + width / 2f, middle, style = Stroke(density * 0.5f))
        if (arc.span <= 0.001f) return
        val color = when {
            frame.drained > 0.5f -> lerp(RED, GREY, frame.drained)
            arc.bead > 0f && !arc.isClosed && frame.checking > 0.5f -> OCHRE
            else -> RED
        }
        if (arc.isClosed) {
            drawCircle(color, radius, middle, style = Stroke(width))
            return
        }
        tail.rewind()
        SendSceneTail.outline(arc, radius, width).forEachIndexed { index, point ->
            val at = middle + point
            if (index == 0) tail.moveTo(at.x, at.y) else tail.lineTo(at.x, at.y)
        }
        tail.close()
        drawPath(tail, color)
        drawCircle(color, width / 2f, middle + SendSceneTail.at(arc.head, radius))
    }

    /** The soft shadow of a disc of [radius]: full inside it, gone [blur] beyond its edge. */
    private fun DrawScope.shadow(at: Offset, radius: Float, blur: Float, strength: Float) {
        val reach = radius + blur
        drawCircle(
            Brush.radialGradient(
                0f to SHADOW.copy(alpha = strength),
                max(0f, radius - blur) / reach to SHADOW.copy(alpha = strength),
                1f to SHADOW.copy(alpha = 0f),
                center = at, radius = reach,
            ),
            reach, at,
        )
    }

    private companion object {
        val PEARL_LIT = Color(0xFFFBFAF8)
        val PEARL = Color(0xFFF1F0EE)
        val PEARL_SHADE = Color(0xFFE7E5E2)
        val RIM = Color(0xD9FFFFFF)
        val BED = Color(0xFFDFDCD7)
        val BED_SHADE = Color(0x33FFFFFF)
        val RED = Color(0xFFDA2530)
        val OCHRE = Color(0xFF8A5A0C)
        val GREY = Color(0xFFA39E9A)
        val SHADOW = Color(0xFF3A2F2B)
    }
}

/** The shape of an open channel's inlay: as wide as the channel at its head, and running out to a point. */
internal object SendSceneTail {
    private const val STEPS = 48

    /** A point of the ring of [radius], [turns] clockwise from its top. */
    fun at(turns: Float, radius: Float): Offset {
        val angle = turns * 2f * PI.toFloat()
        return Offset(sin(angle) * radius, -cos(angle) * radius)
    }

    /** Its outline round the disc's middle, from the point out along one bank to the head and back along the other. */
    fun outline(arc: SendScene.Arc, radius: Float, width: Float): List<Offset> {
        val outer = ArrayList<Offset>(STEPS + 1)
        val inner = ArrayList<Offset>(STEPS + 1)
        for (index in 0..STEPS) {
            val share = index / STEPS.toFloat()
            val turns = arc.head - arc.span * (1f - share)
            // The shader's taper: full at the head, nothing at the end.
            val taper = 1f + (share.pow(0.6f) - 1f) * arc.taper
            outer += at(turns, radius + width / 2f * taper)
            inner += at(turns, radius - width / 2f * taper)
        }
        return outer + inner.asReversed()
    }
}
