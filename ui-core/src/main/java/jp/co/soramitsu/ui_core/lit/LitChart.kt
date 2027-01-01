package jp.co.soramitsu.ui_core.lit

import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** The end of a [LitLineChart] stands this far inside its right edge, so that the bead on it is whole. */
val LitChartEndInset = 20.dp

private val LINE_WIDTH = 2.4.dp
private val ROOM_ABOVE = 12.dp
private val ROOM_BELOW = 14.dp
private const val DRAW_IN_MILLIS = 900
private const val BREATH_MILLIS = 3_400f

/** Twenty pictures a second are enough for a breath this slow. */
private const val BREATH_FRAME_MILLIS = 50L
private val DrawIn = CubicBezierEasing(0.42f, 0f, 0.2f, 1f)

/** Settles in 0.45 s and never swings past. */
private fun morphing() = spring<Float>(dampingRatio = 1f, stiffness = 180f)

/**
 * A price or a value over time, in SORA red whichever way it went. The line draws itself in from the left with a bead
 * of light at its tip, turns into the next one when [curve] changes, and is never blank in between. A finger drawn
 * across it reads one point after another ([onScrub] gets the point's index in [curve], and null when it lets go); a
 * finger drawn up or down still scrolls the page.
 *
 * [description] is all that a screen reader hears of it. [motion] off shows every line at once; [alive] lets the last
 * point breathe while the chart is on screen. [waiting] pales the line: another one was asked for.
 */
@Composable
fun LitLineChart(
    curve: LitCurve,
    description: String,
    motion: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 92.dp,
    alive: Boolean = false,
    waiting: Boolean = false,
    onScrub: (Int?) -> Unit = {},
) {
    val palette = LocalLitPalette.current
    val haptics = LocalHapticFeedback.current
    var shown by remember { mutableStateOf(curve) }
    var before by remember { mutableStateOf(curve.heights) }
    val drawn = remember { Animatable(if (motion) 0f else 1f) }
    val morph = remember { Animatable(1f) }
    var scrub by remember { mutableIntStateOf(NOWHERE) }
    var onScreen by remember { mutableStateOf(false) }
    val breath = remember { mutableFloatStateOf(0f) }
    val curtain = remember { CurtainRenderer() }
    // Seconds since the line began to be drawn, until the last grain hangs still.
    val dropped = remember { Animatable(if (motion) 0f else CurtainRenderer.HANGING) }
    val held = remember { Animatable(0f) }
    var finger by remember { mutableFloatStateOf(0f) }
    val current by rememberUpdatedState(curve)
    val report by rememberUpdatedState(onScrub)
    val strength by animateFloatAsState(if (waiting) 0.45f else 1f, tween(180), label = "chartWaiting")

    LaunchedEffect(motion) {
        if (motion) drawn.animateTo(1f, tween(DRAW_IN_MILLIS, easing = DrawIn)) else drawn.snapTo(1f)
    }
    LaunchedEffect(motion) {
        if (motion) {
            val left = ((CurtainRenderer.HANGING - dropped.value) * 1_000).roundToInt()
            dropped.animateTo(CurtainRenderer.HANGING, tween(left, easing = LinearEasing))
        } else {
            dropped.snapTo(CurtainRenderer.HANGING)
        }
    }
    LaunchedEffect(scrub != NOWHERE) {
        val target = if (scrub != NOWHERE) 1f else 0f
        if (motion) held.animateTo(target, tween(180)) else held.snapTo(target)
    }
    LaunchedEffect(curve) {
        if (shown === curve) return@LaunchedEffect
        if (scrub != NOWHERE) {
            scrub = NOWHERE
            report(null)
        }
        before = LitCurve.between(before, shown.heights, morph.value)
        morph.snapTo(if (motion) 0f else 1f)
        shown = curve
        if (motion) morph.animateTo(1f, morphing())
    }
    val breathing = alive && motion && onScreen && scrub == NOWHERE
    LaunchedEffect(breathing) {
        breath.floatValue = 0f
        if (!breathing) return@LaunchedEffect
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) {
            delay(BREATH_FRAME_MILLIS)
            withInfiniteAnimationFrameMillis { now ->
                breath.floatValue = (1f - cos((now - start) / BREATH_MILLIS * 2 * PI).toFloat()) / 2f
            }
        }
    }
    val heights = { LitCurve.between(before, shown.heights, morph.value) }

    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .onGloballyPositioned { onScreen = !it.boundsInWindow().isEmpty }
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Image
            }
            .readAcross(
                read = { x ->
                    val index = current.nearestTo(x.toPlace(size.width - LitChartEndInset.toPx()))
                    if (index != scrub) {
                        scrub = index
                        finger = shown.placeOf(index.coerceAtMost(shown.points.lastIndex))
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        report(index)
                    }
                },
                end = {
                    if (scrub != NOWHERE) {
                        scrub = NOWHERE
                        report(null)
                    }
                },
            ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = strength }
                .drawWithCache {
                    val plot = Plot(size, LitChartEndInset.toPx(), ROOM_ABOVE.toPx(), ROOM_BELOW.toPx())
                    val fill = fillBrush(palette, plot, size.height, 30.dp.toPx())
                    val line = Stroke(LINE_WIDTH.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    val dash = 4.dp.toPx()
                    val dashed = Stroke(
                        LINE_WIDTH.toPx() * 0.8f,
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash * 0.5f, dash * 1.6f)),
                    )
                    onDrawBehind {
                        val now = heights()
                        val paths = plot.paths(now, shown.holes, drawn.value)
                        drawPath(paths.area, fill, alpha = drawn.value)
                        val at = scrub
                        if (at == NOWHERE) {
                            drawLine(paths, line, dashed, palette)
                        } else {
                            val x = plot.x(shown.placeOf(at.coerceAtMost(shown.points.lastIndex)))
                            clipRect(right = x) { drawLine(paths, line, dashed, palette) }
                            clipRect(left = x) { drawLine(paths, line, dashed, palette, alpha = 0.28f) }
                        }
                    }
                },
        )
        // Strings of grains hang from the line down to the foot of the chart.
        if (cloudsAreDrawn) {
            Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = strength }) {
                val plot = Plot(size, LitChartEndInset.toPx(), ROOM_ABOVE.toPx(), ROOM_BELOW.toPx())
                val now = heights()
                curtain.draw(this, plot.end, palette.red, palette.dark, dropped.value, DRAW_IN_MILLIS / 1_000f, finger, held.value) {
                    plot.y(LitCurve.heightAt(now, it))
                }
            }
        }
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = strength }) {
            val plot = Plot(size, LitChartEndInset.toPx(), ROOM_ABOVE.toPx(), ROOM_BELOW.toPx())
            val now = heights()
            val at = scrub
            if (at != NOWHERE) {
                val place = shown.placeOf(at.coerceAtMost(shown.points.lastIndex))
                val point = Offset(plot.x(place), plot.y(LitCurve.heightAt(now, place)))
                drawLine(palette.inkTertiary.copy(alpha = 0.4f), Offset(point.x, 0f), Offset(point.x, size.height), 1.dp.toPx())
                drawBead(point, palette, swell = 1.15f)
            } else {
                val place = drawn.value
                val point = Offset(plot.x(place), plot.y(LitCurve.heightAt(now, place)))
                if (place < 1f) {
                    val reach = 13.dp.toPx()
                    drawCircle(
                        Brush.radialGradient(
                            0f to Color.White, 0.35f to Color.White.copy(alpha = 0.85f), 1f to Color.White.copy(alpha = 0f),
                            center = point, radius = reach,
                        ),
                        reach, point,
                    )
                } else if (breathing) {
                    val breathe = breath.floatValue
                    drawCircle(palette.red.copy(alpha = 0.20f * (1f - 0.55f * breathe)), (5.5f + 4f * breathe).dp.toPx(), point)
                }
                drawBead(point, palette, swell = 1f)
            }
        }
    }
}

private const val NOWHERE = -1

/** A finger drawn sideways [read]s one place after another until it lets go; one drawn up or down scrolls the page. */
private fun Modifier.readAcross(read: PointerInputScope.(Float) -> Unit, end: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
            ?: return@awaitEachGesture
        try {
            this@pointerInput.read(start.position.x)
            horizontalDrag(start.id) {
                this@pointerInput.read(it.position.x)
                it.consume()
            }
        } finally {
            end()
        }
    }
}

/** The room a line has: it starts at the left edge itself and ends [inset] short of the right one. */
private class Plot(private val size: Size, inset: Float, private val above: Float, below: Float) {
    val end = (size.width - inset).coerceAtLeast(1f)
    val top = above
    val bottom = (size.height - below).coerceAtLeast(above + 1f)

    fun x(place: Float) = end * place
    fun y(height: Float) = bottom - (bottom - top) * height

    class Paths(val solid: Path, val holes: Path?, val area: Path)

    /** The line as far as [share] of the way, the stretches it knows nothing about, and the area under it. */
    fun paths(heights: FloatArray, holes: BooleanArray, share: Float): Paths {
        val solid = Path()
        var dashed: Path? = null
        val area = Path()
        val last = (heights.size - 1) * share.coerceIn(0f, 1f)
        area.moveTo(0f, size.height)
        area.lineTo(0f, y(heights[0]))
        solid.moveTo(0f, y(heights[0]))
        var inHole = false
        var index = 1
        while (index - 1 < last) {
            val part = minOf(last - (index - 1), 1f)
            val fromX = x((index - 1f) / (heights.size - 1))
            val fromY = y(heights[index - 1])
            val toX = x((index - 1 + part) / (heights.size - 1))
            val toY = y(heights[index - 1] + (heights[index] - heights[index - 1]) * part)
            if (holes[index - 1]) {
                val path = dashed ?: Path().also { dashed = it }
                if (!inHole) path.moveTo(fromX, fromY)
                path.lineTo(toX, toY)
            } else {
                if (inHole) solid.moveTo(fromX, fromY)
                solid.lineTo(toX, toY)
            }
            inHole = holes[index - 1]
            area.lineTo(toX, toY)
            index++
        }
        area.lineTo(x(share), size.height)
        area.close()
        return Paths(solid, dashed, area)
    }
}

/** The red of the line, thinning out downwards and towards the last point, where the area would otherwise end in a wall. */
private fun fillBrush(palette: LitPalette, plot: Plot, height: Float, fade: Float): Brush {
    // The grains carry the area; the red behind them only ties them together.
    val strong = palette.red.copy(alpha = (if (palette.dark) 0.26f else 0.17f) * if (cloudsAreDrawn) 0.45f else 1f)
    val none = palette.red.copy(alpha = 0f)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        // Two gradients cannot be laid over one another there.
        return Brush.verticalGradient(listOf(strong, none), startY = plot.top, endY = height)
    }
    return ShaderBrush(
        ComposeShader(
            LinearGradient(0f, plot.top, 0f, height, strong.toArgb(), none.toArgb(), Shader.TileMode.CLAMP),
            LinearGradient(plot.end - fade, 0f, plot.end, 0f, Color.Black.toArgb(), Color.Transparent.toArgb(), Shader.TileMode.CLAMP),
            PorterDuff.Mode.DST_IN,
        ),
    )
}

private fun DrawScope.drawLine(paths: Plot.Paths, line: Stroke, dashed: Stroke, palette: LitPalette, alpha: Float = 1f) {
    // The thread lies on the sheet: the window's light throws its shade a little down.
    translate(top = 2.dp.toPx()) { drawPath(paths.solid, palette.redDeep, alpha = 0.13f * alpha, style = line) }
    paths.holes?.let { drawPath(it, palette.red, alpha = 0.6f * alpha, style = dashed) }
    drawPath(paths.solid, palette.red, alpha = alpha, style = line)
}

/** A white bead with a red heart, standing on the line. */
private fun DrawScope.drawBead(at: Offset, palette: LitPalette, swell: Float) {
    val radius = 5.2.dp.toPx() * swell
    val shade = at + Offset(0.6.dp.toPx(), 1.3.dp.toPx())
    drawCircle(
        Brush.radialGradient(0.5f to Color(0x47301A16), 1f to Color(0x00301A16), center = shade, radius = radius * 1.6f),
        radius * 1.6f, shade,
    )
    drawCircle(if (palette.dark) palette.inlay else Color.White, radius, at)
    drawCircle(palette.red, radius * 0.56f, at)
}

/** A short line in a row of a list: the way a price went, with nothing to read off it. It draws in [delayMillis] late. */
@Composable
fun LitSparkline(curve: LitCurve, motion: Boolean, modifier: Modifier = Modifier, delayMillis: Int = 0) {
    val palette = LocalLitPalette.current
    val drawn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) drawn.animateTo(1f, tween(620, delayMillis, DrawIn)) else drawn.snapTo(1f)
    }
    Box(
        modifier
            .clearAndSetSemantics { }
            .drawWithCache {
                val inset = 2.5.dp.toPx()
                val plot = Plot(size, inset, inset, inset)
                val paths = plot.paths(curve.heights, curve.holes, 1f)
                val line = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val dot = 1.2.dp.toPx()
                val dashed = Stroke(1.3.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dot, dot * 3)))
                val fill = Brush.verticalGradient(
                    listOf(palette.red.copy(alpha = 0.13f), palette.red.copy(alpha = 0f)), startY = plot.top, endY = size.height,
                )
                onDrawBehind {
                    clipRect(right = size.width * drawn.value) {
                        drawPath(paths.area, fill)
                        paths.holes?.let { drawPath(it, palette.red, alpha = 0.55f, style = dashed) }
                        drawPath(paths.solid, palette.red, style = line)
                    }
                }
            },
    )
}

/** One part of a bar, from its base up in the order given. */
@Immutable
data class LitBarPart(val value: Double, val color: Color)

/** One day of a row of bars. [running]: it has not ended, so it stands lighter. [parts] null: nothing is known of it. */
@Immutable
data class LitBar(val parts: List<LitBarPart>?, val running: Boolean = false) {
    val total: Double get() = parts?.sumOf(LitBarPart::value) ?: 0.0
}

/**
 * A row of days. The bars grow from their base, one after another. A known day with nothing in it keeps a tick. With
 * [onScrub] a finger drawn across them reads one day after another: it gets the day's index, and null at the end.
 */
@Composable
fun LitBars(
    bars: List<LitBar>,
    description: String,
    motion: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = 64.dp,
    selectedIndex: Int? = null,
    onScrub: ((Int?) -> Unit)? = null,
) {
    val palette = LocalLitPalette.current
    val haptics = LocalHapticFeedback.current
    var scrub by remember { mutableIntStateOf(NOWHERE) }
    val report by rememberUpdatedState(onScrub)
    val count by rememberUpdatedState(bars.size)
    val total = LitBarGrowth.totalMillis(bars.size)
    val elapsed = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(motion) {
        if (motion) elapsed.animateTo(1f, tween(total, easing = LinearEasing)) else elapsed.snapTo(1f)
    }
    val most = remember(bars) { bars.maxOfOrNull(LitBar::total) ?: 0.0 }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Image
            }
            .then(
                if (onScrub == null) Modifier else Modifier.readAcross(
                    read = { x ->
                        val index = (x / size.width * count).toInt().coerceIn(0, count - 1)
                        if (index != scrub) {
                            scrub = index
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            report?.invoke(index)
                        }
                    },
                    end = {
                        if (scrub != NOWHERE) {
                            scrub = NOWHERE
                            report?.invoke(null)
                        }
                    },
                ),
            ),
    ) {
        if (bars.isEmpty()) return@Canvas
        val slot = size.width / bars.size
        val width = (slot * 0.62f).coerceIn(1.5f * density, 14f * density)
        val tick = 1.5.dp.toPx()
        val corner = CornerRadius(minOf(width / 2f, 3.dp.toPx()))
        bars.forEachIndexed { index, bar ->
            val parts = bar.parts ?: return@forEachIndexed
            val left = slot * index + (slot - width) / 2f
            val full = barPixels(bar.total, most, size.height)
            val selected = if (scrub != NOWHERE) scrub else selectedIndex
            val strength = (if (bar.running) 0.45f else 1f) * (if (selected == null || selected == index) 1f else 0.35f)
            if (full <= 0f) {
                drawRect(palette.outline.copy(alpha = 0.35f), Offset(left, size.height - tick), Size(width, tick))
                return@forEachIndexed
            }
            val tall = maxOf(full, tick) * LitBarGrowth.share(index, elapsed.value * total)
            val shape = Path().apply {
                addRoundRect(RoundRect(left, size.height - tall, left + width, size.height, corner, corner, CornerRadius.Zero, CornerRadius.Zero))
            }
            clipPath(shape) {
                var base = size.height
                parts.forEachIndexed { order, part ->
                    val share = (part.value / bar.total).toFloat() * tall
                    val top = if (order == parts.lastIndex) size.height - tall else base - share
                    drawRect(part.color, Offset(left, top), Size(width, base - top), alpha = strength)
                    base = top
                }
                // Light from the left along the near edge.
                drawRect(Color.White.copy(alpha = 0.16f * strength), Offset(left, size.height - tall), Size(width * 0.34f, tall))
            }
        }
    }
}

/**
 * One choice of a few: a raised pad that glides in a well to the one chosen. [labels] are set in [textStyle], all of
 * them smaller where one would not fit, and never cut; every one of them is a target of 48 dp. [spoken] is what a
 * screen reader calls them.
 */
@Composable
fun LitRangeControl(
    labels: List<String>,
    selected: Int,
    motion: Boolean,
    textStyle: TextStyle,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    spoken: List<String> = labels,
) {
    val palette = LocalLitPalette.current
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val place by animateFloatAsState(
        targetValue = selected.toFloat(),
        animationSpec = if (motion) spring(dampingRatio = 0.78f, stiffness = 420f) else tween(0),
        label = "rangeThumb",
    )
    Layout(
        modifier = modifier.fillMaxWidth().selectableGroup(),
        content = {
            Box(Modifier.litWell(radius = Lit.ControlRadius, depth = 2.2.dp))
            Box(Modifier.litPad(radius = 9.dp, elevation = 6.dp))
            labels.forEachIndexed { index, label ->
                val chosen = index == selected
                Box(
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = spoken[index] }
                        .selectable(
                            selected = chosen,
                            interactionSource = null,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = {
                                if (!chosen) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelect(index)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    BoxWithConstraints(contentAlignment = Alignment.Center) {
                        val room = constraints.maxWidth - with(LocalDensity.current) { 12.dp.roundToPx() }
                        val scale = remember(labels, textStyle, room, measurer) {
                            val widest = labels.maxOf { measurer.measure(it, textStyle, maxLines = 1, softWrap = false).size.width }
                            (room / widest.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 1f)
                        }
                        BasicText(
                            text = label,
                            modifier = Modifier.clearAndSetSemantics { },
                            style = textStyle.copy(
                                color = if (chosen) palette.redText else palette.inkSecondary,
                                fontSize = textStyle.fontSize * scale,
                                textAlign = TextAlign.Center,
                            ),
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val slot = width / labels.size
        val cells = measurables.drop(2).map { it.measure(Constraints(minWidth = slot, maxWidth = slot, maxHeight = constraints.maxHeight)) }
        val height = cells.maxOf { it.height }
        val inset = 6.dp.roundToPx()
        val rim = 3.dp.roundToPx()
        val well = measurables[0].measure(Constraints.fixed(width, (height - 2 * inset).coerceAtLeast(0)))
        val thumb = measurables[1].measure(
            Constraints.fixed((slot - 2 * rim).coerceAtLeast(0), (height - 2 * (inset + rim)).coerceAtLeast(0)),
        )
        layout(width, height) {
            well.place(0, inset)
            thumb.placeRelative((place * slot).roundToInt() + rim, inset + rim)
            cells.forEachIndexed { index, cell -> cell.placeRelative(slot * index, (height - cell.height) / 2) }
        }
    }
}

/** Where a value stands between a low and a high: a small bead on a thread let into the sheet. [place] is 0 to 1. */
@Composable
fun LitSpan(place: Float, motion: Boolean, modifier: Modifier = Modifier) {
    val palette = LocalLitPalette.current
    val at by animateFloatAsState(place.coerceIn(0f, 1f), if (motion) morphing() else tween(0), label = "span")
    Box(modifier.fillMaxWidth().height(14.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(6.dp).litWell(radius = 3.dp, depth = 1.4.dp))
        Canvas(Modifier.fillMaxSize()) {
            val room = 6.dp.toPx()
            drawBead(Offset(room + (size.width - 2 * room) * at, size.height / 2f), palette, swell = 1f)
        }
    }
}
