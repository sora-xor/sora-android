package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioLens
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioRings
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSlots
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.RingPiece
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.TokenLocations
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.TiltState
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.layerOffset
import jp.co.soramitsu.ui_core.lit.CloudSheetRenderer
import jp.co.soramitsu.ui_core.lit.HeaderMargins
import jp.co.soramitsu.ui_core.lit.HeaderScene
import jp.co.soramitsu.ui_core.lit.PearlChartFrame
import jp.co.soramitsu.ui_core.lit.PearlChartGeometry
import jp.co.soramitsu.ui_core.lit.PearlChartPerformance
import jp.co.soramitsu.ui_core.lit.PearlChartPiece
import jp.co.soramitsu.ui_core.lit.PearlChartRenderer
import jp.co.soramitsu.ui_core.lit.PearlRipple
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Geometry of the sky in dp: the stack of shell discs with the mark on it, centred under the scope chip. The discs' own
 * sizes are [PearlChartGeometry]. On Android the sky starts below the status bar, so its top row sits where the home's
 * usual top bar does ([TOP_ROW] down), and the outer ring stands clear of the chip in it.
 */
internal object SkyGeometry {
    val TOP_ROW: Dp = 24.dp
    val HEIGHT: Dp = 280.dp
    val CENTER_Y: Dp = 166.dp

    /** [HEIGHT] on a token's page. No card lies over the rings there: the token's name begins [SKIRT] below. */
    val TOKEN_HEIGHT: Dp = 264.dp

    /** How far beyond the outer ring's pieces a tap still picks one. */
    const val TAP_SLOP = 10f

    /** The coin laid on a piece of the outer ring, and the least length of ring it needs. */
    val COIN: Dp = 18.dp
    val COIN_RIM: Dp = 1.4.dp
    const val COIN_ROOM = 27f
    const val DIMMED_COIN = 0.34f

    /** The token's coin on the mark: it covers it. */
    val TOKEN_COIN: Dp = 64.dp

    /**
     * The rings fill everything above the card. They go on this far below [HEIGHT], behind the card and beside it, and
     * sink into the page on the way, from the card's top edge down.
     */
    val SKIRT: Dp = 36.dp

    /** The page has scrolled this far, in dp, when the rings under the status bar begin to make way for the card. */
    const val TOP_LEAVES = 120f
    const val TOP_LEFT = 200f

    /** The discs spread, then the chart is laid, beginning before they quite lie. */
    const val RISE_MS = 900
    const val LAYING_MS = 1100
    const val LAYING_WAIT_MS = 495
    const val INTRO_MS = LAYING_WAIT_MS + LAYING_MS

    /** Scrolling: the stack lags by this share, so the card slides over it. */
    const val SCROLL_LAG = 0.24f

    /** Pulled past the top by this many dp, the stack has swollen by [SWELL]. */
    const val SWELL_PULL = 140f
    const val SWELL = 0.14f

    /** A wave of a new total, against one of a tap, and the least time between two of them. */
    const val TOTAL_WAVE = 0.8f
    const val TOTAL_WAVE_MS = 20_000L

    /** A coin hops this much as a wave passes under it, for this long. */
    const val HOP = 0.16f
    const val HOP_SECONDS = 0.34f

    /** How far the stack moves at full deflection, x then y (y is 0.65 × x). Its own leaning does the rest. */
    const val STACK = 4f
    const val Y_RATIO = 0.65f
}

/** Key of the Other pieces and chip. */
internal const val OTHER_KEY = PortfolioRings.OTHER

/** The two rings of the chart: the middle line and half width of their pieces in dp, and the disc they lie on. */
internal enum class ChartRing(val middle: Float, val half: Float, val disc: Int) {
    GROUPS(PearlChartGeometry.GROUP_MIDDLE, PearlChartGeometry.GROUP_HALF, 2),
    NETWORKS(PearlChartGeometry.NETWORK_MIDDLE, PearlChartGeometry.NETWORK_HALF, 1),
}

/**
 * The stack of discs on screen at one deflection. A place on a ring is a turn: 0 at the top, clockwise, 1 all round.
 * [center] is the mark's centre, which the stack leans about, and [unit] a dp in pixels.
 */
internal class RingPose(val center: Offset, private val tiltX: Float, private val tiltY: Float, private val unit: Float) {

    fun isOnMark(p: Offset): Boolean = (p - center).let { hypot(it.x, it.y) } <= PearlChartGeometry.COLLAR_RADIUS * unit

    /** The centre of disc [index], counted from the collar: the lower it lies, the further the lean carries it. */
    fun disc(index: Int): Offset {
        val reach = PearlChartGeometry.LEAN * PearlChartGeometry.STEP * index * unit
        return Offset(center.x - tiltX * reach, center.y - tiltY * reach)
    }

    /** The point of a ring at [turn], on its pieces' middle line unless another [radius] (in dp) is given. */
    fun point(turn: Double, ring: ChartRing, radius: Float = ring.middle): Offset {
        val middle = disc(ring.disc)
        val angle = turn * 2 * PI
        return Offset(
            middle.x + radius * unit * sin(angle).toFloat(),
            middle.y - radius * unit * cos(angle).toFloat(),
        )
    }

    /**
     * The ring under a point and the turn it is at. The inner ring reaches from the collar to the edge of its disc, the
     * outer one from there to [slop] dp beyond its pieces; the mark and its collar take nothing.
     */
    fun place(p: Offset, slop: Float): Pair<ChartRing, Double>? {
        fun distance(ring: ChartRing) = (p - disc(ring.disc)).let { hypot(it.x, it.y) } / unit
        fun turn(ring: ChartRing): Double {
            val off = p - disc(ring.disc)
            val turn = atan2(off.x.toDouble(), -off.y.toDouble()) / (2 * PI)
            return if (turn < 0) turn + 1 else turn
        }
        val inner = distance(ChartRing.NETWORKS)
        if (inner <= PearlChartGeometry.NETWORK_DISC) {
            return (ChartRing.NETWORKS to turn(ChartRing.NETWORKS)).takeIf { inner > PearlChartGeometry.COLLAR_RADIUS }
        }
        val edge = PearlChartGeometry.GROUP_MIDDLE + PearlChartGeometry.GROUP_HALF + slop
        return (ChartRing.GROUPS to turn(ChartRing.GROUPS)).takeIf { distance(ChartRing.GROUPS) <= edge }
    }

    companion object {
        /** The pose of a stack whose mark rests at [rest]: the parallax moves it as one, the tilt leans it. */
        fun at(rest: Offset, tiltX: Float, tiltY: Float, unit: Float): RingPose {
            val shift = layerOffset(
                tiltX.toDouble(),
                tiltY.toDouble(),
                SkyGeometry.STACK.toDouble(),
                (SkyGeometry.STACK * SkyGeometry.Y_RATIO).toDouble(),
                1.0,
            )
            val center = Offset(rest.x + shift.dx.toFloat() * unit, rest.y + shift.dy.toFloat() * unit)
            return RingPose(center, tiltX, tiltY, unit)
        }
    }
}

/** The piece under a tap, or nothing: the mark, its collar and the sky round the rings are no pieces. */
internal fun ringPieceAt(rings: PortfolioRings, pose: RingPose, tap: Offset): RingPiece? {
    if (rings.isEmpty) return null
    val (ring, turn) = pose.place(tap, SkyGeometry.TAP_SLOP) ?: return null
    return rings.pieceAt(if (ring == ChartRing.GROUPS) rings.groups else rings.networks, turn)
}

/** Whether a piece of the outer ring is long enough for its coin. */
internal fun hasRoomForCoin(piece: RingPiece): Boolean =
    piece.sweep * 2 * PI * PearlChartGeometry.GROUP_MIDDLE >= SkyGeometry.COIN_ROOM

/** A network's name if its piece has room for it, its last word if only that fits ("SORA Nexus", "Nexus"). */
internal fun fittingName(name: String, piece: RingPiece, ring: ChartRing = ChartRing.NETWORKS, width: (String) -> Float): String? {
    val room = piece.sweep * 2 * PI * ring.middle - NAME_MARGIN
    return listOf(name, name.substringAfterLast(' ')).firstOrNull { width(it) <= room }
}

/** What the rings' pieces look like: their colours by key, and the tokens whose coins lie on them. */
@Immutable
internal data class RingLook(
    private val groupColors: Map<String, Color>,
    private val networkColors: Map<String, Color>,
    val tokens: Map<String, PortfolioToken>,
) {
    fun color(ring: ChartRing, piece: RingPiece): Color =
        (if (ring == ChartRing.GROUPS) groupColors else networkColors)[piece.key] ?: Color.Gray

    companion object {
        val NONE = RingLook(emptyMap(), emptyMap(), emptyMap())
    }
}

internal fun PortfolioModel.ringLook(dark: Boolean): RingLook = RingLook(
    groupColors = fan.associate { (it.key ?: OTHER_KEY) to colorOfGroup(it.key, dark) },
    networkColors = networkSlots.keys.associateWith { colorOfNetwork(it, dark) },
    tokens = groups.mapNotNull { group -> group.holdings.firstOrNull()?.let { group.key to it.token } }.toMap(),
)

/** The look of one token's ring. A network keeps its shade here whichever tokens the home counts on it. */
internal fun TokenLocations.ringLook(dark: Boolean): RingLook =
    RingLook(places.associate { (network, _) -> network.wireId to placeColor(network, dark) }, emptyMap(), emptyMap())

internal fun placeColor(network: WalletNetworkId, dark: Boolean): Color =
    PortfolioPalette.network(PortfolioSlots.seed(PortfolioLens.NETWORKS)[network.wireId] ?: TESTNET_SHADE, dark)

private const val TESTNET_SHADE = 2

/**
 * The hero's entrance: the discs spread from under the mark the first time the home is seen, and the chart is laid on
 * them, clockwise from the top; a chart of other pieces (first data, another wallet) is laid anew. Coming back to a
 * home that was seen plays nothing.
 */
@Stable
internal class SkyIntro(seen: String?) {
    val rise = Animatable(if (seen == null) 0f else 1f)
    val laid = Animatable(if (seen == null) 0f else 1f)

    /** How far the grains over the rings have come to their places. */
    val gathered = Animatable(if (seen == null) 0f else 1f)

    /** The layout of the chart that was laid last; null until the home has been seen. */
    var layout by mutableStateOf(seen)
        private set

    suspend fun play(next: String, animate: Boolean) {
        val before = layout
        layout = next
        if (!animate) {
            rise.snapTo(1f)
            laid.snapTo(1f)
            gathered.snapTo(1f)
            return
        }
        coroutineScope {
            val rising = rise.value < 1f
            if (rising) launch { rise.animateTo(1f, tween(SkyGeometry.RISE_MS, easing = LinearEasing)) }
            if (gathered.value < 1f) {
                // They set out once the first discs lie.
                val wait = if (gathered.value == 0f) SkyGeometry.RISE_MS * 3 / 10 else 0
                val left = ((1f - gathered.value) * CloudSheetRenderer.GATHERING_MS).roundToInt()
                launch { gathered.animateTo(1f, tween(left, delayMillis = wait, easing = LinearEasing)) }
            }
            if (next != before) {
                laid.snapTo(0f)
                val wait = if (rising) SkyGeometry.LAYING_WAIT_MS else 0
                laid.animateTo(1f, tween(SkyGeometry.LAYING_MS, delayMillis = wait, easing = SMOOTH))
            } else {
                laid.animateTo(1f, tween(SkyGeometry.LAYING_MS, easing = SMOOTH))
            }
        }
    }

    companion object {
        val Saver: Saver<SkyIntro, String> = Saver(save = { it.layout }, restore = { SkyIntro(it) })
        private val SMOOTH = Easing { t -> t * t * (3f - 2f * t) }
    }
}

@Composable
internal fun rememberSkyIntro(): SkyIntro = rememberSaveable(saver = SkyIntro.Saver) { SkyIntro(null) }

/** A piece on its ring with how much of its dye it keeps and how far it stands up, both easing. */
private class PieceState(val piece: RingPiece, val strength: State<Float>, val lift: State<Float>) {
    fun drawn(color: Color) = PearlChartPiece(
        start = (piece.start * 2 * PI).toFloat(),
        sweep = (piece.sweep * 2 * PI).toFloat(),
        color = color,
        strength = strength.value,
        lift = lift.value,
    )
}

@Composable
private fun pieceStates(ring: List<RingPiece>, rings: PortfolioRings, highlighted: String?): List<PieceState> =
    ring.map { piece ->
        key(piece.network, piece.key) {
            PieceState(
                piece,
                animateFloatAsState(if (rings.isLit(piece, highlighted)) 1f else 0f, tween(HIGHLIGHT_MS), label = "pieceDye"),
                animateFloatAsState(if (piece.key == highlighted) 1f else 0f, tween(HIGHLIGHT_MS), label = "pieceLift"),
            )
        }
    }

private const val HIGHLIGHT_MS = 220

/**
 * The hero of the home and of a token's page: the SORA mark, or the token's [coin], on a stack of mother of pearl,
 * drawn per pixel in [PearlChartRenderer], whose rings go on to every edge of the header, under the status bar too
 * ([HeaderMargins]). Two of its discs are the chart: pieces of dyed shell let into the outer one for what is held, into
 * the inner one for the networks it is held on, each laid along its network; a token's page has the outer one alone,
 * divided among the networks that hold it. A sheen goes round them while the home is on screen, and a pulse runs out
 * through them while balances are read. A wave runs out through the shell when another [total] is shown, and when the
 * mark is tapped. Where the shader cannot be had, a plain drawing shows the same scene.
 * [overlay] (scope chip and buttons) never moves. Decorative for accessibility; the legend chips are the real buttons.
 */
@Composable
internal fun PortfolioSky(
    rings: PortfolioRings,
    look: RingLook,
    highlighted: String?,
    tilt: TiltState,
    onPieceTap: (String) -> Unit,
    modifier: Modifier = Modifier,
    heroVisible: Boolean = true,
    covered: Boolean = false,
    reading: Boolean = false,
    scrollDp: () -> Float = { 0f },
    pullDp: () -> Float = { 0f },
    capture: GraphicsLayer? = null,
    intro: SkyIntro = rememberSkyIntro(),
    total: String? = null,
    ripples: SkyRipples = remember { SkyRipples() },
    coin: PortfolioToken? = null,
    height: Dp = SkyGeometry.HEIGHT,
    overlay: @Composable BoxScope.() -> Unit,
) {
    val dark = isDarkTheme
    val fx = LocalFx.current
    val chart = remember { PearlChartRenderer() }
    val sheet = remember { CloudSheetRenderer() }
    val animate = !fx.reduceMotion
    val layout = rings.layout
    LaunchedEffect(intro, layout, animate) { intro.play(layout, animate) }
    val rise = { if (animate) intro.rise.value else 1f }
    // A chart that is about to be laid is not there for the one frame before its laying begins.
    val laid = { if (!animate) 1f else if (intro.layout != layout) 0f else intro.laid.value }
    val running = chart.isAvailable && heroVisible && !covered && fx.litMotion && !PearlChartPerformance.isSlow
    val motion = rememberRingMotion(running, pulsing = running && reading && animate)
    val bloom = rememberBloom(reading, enabled = chart.isAvailable && animate)
    RunRipples(ripples, enabled = running && animate, total)
    LaunchedEffect(PearlChartPerformance.isSlow) {
        if (PearlChartPerformance.isSlow) PearlChartPerformance.restThenRetry()
    }
    val groups = pieceStates(rings.groups, rings, highlighted)
    val networks = pieceStates(rings.networks, rings, highlighted)
    val haptics = LocalHapticFeedback.current
    // Where the sky stands in the window with the page at its top. The scroll itself is read as the margins are
    // drawn: they are drawn before this page is laid out again, and would trail it by a frame.
    var resting by remember { mutableStateOf<Rect?>(null) }
    val screen = LocalDensity.current
    // From the mark to the sky's farthest corner, the same for the rings beside it.
    val reach = {
        val low = height + SkyGeometry.SKIRT - SkyGeometry.CENTER_Y
        with(screen) { hypot((resting?.width ?: 0f).toDp().value / 2f, maxOf(low, SkyGeometry.CENTER_Y).value) }
    }
    val currentRings by rememberUpdatedState(rings)
    val currentTap by rememberUpdatedState(onPieceTap)
    val currentScroll by rememberUpdatedState(scrollDp)
    val currentPull by rememberUpdatedState(pullDp)
    val mark = remember { soraGlyphPath() }
    // The stack round a mark that rests at `rest`, in pixels, over all of the scope it is drawn into.
    val stack: DrawScope.(Offset, Float) -> Unit = { rest, zoom ->
        val unit = density * zoom
        val pose = RingPose.at(rest, tilt.x, tilt.y, unit)
        val groupPieces = groups.map { it.drawn(look.color(ChartRing.GROUPS, it.piece)) }
        val networkPieces = networks.map { it.drawn(look.color(ChartRing.NETWORKS, it.piece)) }
        val frame = PearlChartFrame(
            center = pose.center / density,
            tiltX = tilt.x,
            tiltY = tilt.y,
            groups = groupPieces,
            networks = networkPieces,
            rise = rise(),
            laid = laid(),
            sheenAngle = motion.angle,
            sheenPower = motion.power,
            pulseClock = motion.clock,
            bloom = bloom.value,
            dark = dark,
            zoom = zoom,
            ripples = ripples.uniform(reach()),
            mark = ripples.mark,
        )
        if (chart.isAvailable) {
            chart.draw(this, frame)
        } else {
            drawPlainStack(
                pose = pose,
                groups = groupPieces,
                networks = networkPieces,
                rise = rise(),
                laid = laid(),
                // The silk turns a little with the tilt, as the shell's does.
                turn = (tilt.x - 0.6f * tilt.y) * 52f,
                dark = dark,
                mark = mark,
            )
        }
        // The grains lie over the plain rings, and stand back under the status bar.
        sheet.draw(this, frame, motion.seconds, if (animate) intro.gathered.value else 1f, SkyGeometry.CENTER_Y.value)
    }
    val currentStack by rememberUpdatedState(stack)
    val currentVisible by rememberUpdatedState(heroVisible)
    // The rings under the status bar, beside a cutout and beside the page's column: the same stack, seen from there.
    val view = LocalView.current
    val margins = remember(screen, view, height) {
        HeaderScene(
            view = view,
            bounds = {
                resting?.takeIf { currentVisible }?.let { with(screen) { it.translate(0f, -currentScroll().dp.toPx()) } }
            },
            topShare = {
                1f - ((currentScroll() - SkyGeometry.TOP_LEAVES) / (SkyGeometry.TOP_LEFT - SkyGeometry.TOP_LEAVES)).coerceIn(0f, 1f)
            },
            draw = { corner ->
                val lag = (currentScroll() * SkyGeometry.SCROLL_LAG).dp.toPx()
                val middle = (resting?.width ?: 0f) / 2f
                currentStack(corner + Offset(middle, SkyGeometry.CENTER_Y.toPx() + lag), skySwell(currentPull()))
                drawSinking(corner.y, height)
            },
        )
    }
    DisposableEffect(margins) {
        HeaderMargins.show(margins)
        onDispose { HeaderMargins.hide(margins) }
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .onGloballyPositioned {
                val corner = it.positionInWindow()
                resting = with(screen) {
                    Rect(
                        Offset(corner.x, (corner.y + currentScroll().dp.toPx()).roundToInt().toFloat()),
                        Size(it.size.width.toFloat(), (height + SkyGeometry.SKIRT).toPx()),
                    )
                }
            }
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .height(height + SkyGeometry.SKIRT)
                // The scene is also kept as a picture of its own, for the glass it passes behind.
                .then(
                    if (capture != null) {
                        Modifier.drawWithContent {
                            capture.record { this@drawWithContent.drawContent() }
                            drawLayer(capture)
                        }
                    } else {
                        Modifier
                    },
                )
                // The rings end where the sky does, however far the scene in it has moved.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawSinking(0f, height)
                }
                // Scrolling moves the finished picture: the scene is drawn again only when it changes itself.
                .graphicsLayer {
                    translationY = (scrollDp() * SkyGeometry.SCROLL_LAG).dp.toPx()
                    val swell = skySwell(pullDp())
                    scaleX = swell
                    scaleY = swell
                    transformOrigin = TransformOrigin(0.5f, SkyGeometry.CENTER_Y / (height + SkyGeometry.SKIRT))
                }
                .clearAndSetSemantics { }
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            ) {
                if (heroVisible) stack(Offset(size.width / 2f, SkyGeometry.CENTER_Y.toPx()), 1f)
            }
            RingCoins(groups, look, tilt, laid) { ripples.hop(reach()) }
            // The names stand on the networks' ring, or on the only one there is.
            if (networks.isNotEmpty()) RingNames(ChartRing.NETWORKS, networks, tilt, laid) else RingNames(ChartRing.GROUPS, groups, tilt, laid)
            if (coin != null) TokenCoin(coin, tilt) { ripples.mark }
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { position ->
                        // The rings are where they are drawn: lower than their rest, once the page has scrolled.
                        val lag = (currentScroll() * SkyGeometry.SCROLL_LAG).dp.toPx()
                        val rest = Offset(size.width / 2f, SkyGeometry.CENTER_Y.toPx() + lag)
                        val pose = RingPose.at(rest, tilt.x, tilt.y, density)
                        if (pose.isOnMark(position)) {
                            if (ripples.start(1f)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else {
                            ringPieceAt(currentRings, pose, position)?.let { currentTap(it.key) }
                        }
                    }
                }
        )
        overlay()
    }
}

/** How much larger the stack is while the page is pulled down past its top by [pullDp]. */
private fun skySwell(pullDp: Float): Float = 1f + min(pullDp, SkyGeometry.SWELL_PULL) / SkyGeometry.SWELL_PULL * SkyGeometry.SWELL

/**
 * Takes the rings out from the card's top edge down, so that they sink into the page beside the card. [top] is the
 * sky's top in this scope, in pixels, and [height] the sky's.
 */
private fun DrawScope.drawSinking(top: Float, height: Dp) {
    val from = top + (height - HERO_CARD_OVERLAP).toPx()
    val to = top + (height + SkyGeometry.SKIRT).toPx()
    if (from >= size.height) return
    drawRect(
        Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = from, endY = to),
        topLeft = Offset(0f, from),
        size = Size(size.width, size.height - from),
        blendMode = BlendMode.DstIn,
    )
}

/** A coin of the token on each piece of the outer ring that has room for it, set down as the laying reaches it. */
@Composable
private fun BoxScope.RingCoins(
    groups: List<PieceState>,
    look: RingLook,
    tilt: TiltState,
    laid: () -> Float,
    hop: () -> Float,
) {
    groups.forEach { state ->
        val piece = state.piece
        val token = look.tokens[piece.key]
        if (token != null && hasRoomForCoin(piece)) {
            key(piece.network, piece.key) {
                RingCoin(
                    token,
                    look.color(ChartRing.GROUPS, piece),
                    Modifier
                        .align(Alignment.TopCenter)
                        .graphicsLayer {
                            val pose = RingPose.at(Offset(0f, SkyGeometry.CENTER_Y.toPx()), tilt.x, tilt.y, density)
                            val at = pose.point(piece.middle, ChartRing.GROUPS)
                            translationX = at.x
                            translationY = at.y - SkyGeometry.COIN.toPx() / 2f
                            val shown = ((laid() - piece.middle.toFloat() * 0.92f) / 0.08f).coerceIn(0f, 1f)
                            scaleX = (0.4f + 0.6f * shown) * hop()
                            scaleY = scaleX
                            alpha = shown * (SkyGeometry.DIMMED_COIN + (1f - SkyGeometry.DIMMED_COIN) * state.strength.value)
                        },
                )
            }
        }
    }
}

/**
 * A token's coin: its icon in a white rim, standing a hair above the shell. A token without one wears its first letters
 * on its piece's own colour.
 */
@Composable
private fun RingCoin(token: PortfolioToken, color: Color, modifier: Modifier) {
    Box(
        modifier
            .size(SkyGeometry.COIN)
            .drawBehind {
                val c = center + Offset(0.5.dp.toPx(), 1.2.dp.toPx())
                val reach = size.minDimension / 2f + 2.4.dp.toPx()
                drawCircle(
                    Brush.radialGradient(
                        0.6f to PortfolioPalette.shellShade.copy(alpha = 0.36f),
                        1f to PortfolioPalette.shellShade.copy(alpha = 0f),
                        center = c,
                        radius = reach,
                    ),
                    radius = reach,
                    center = c,
                )
            }
            .background(Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val face = Modifier.size(SkyGeometry.COIN - SkyGeometry.COIN_RIM * 2)
        if (token.id == AssetHolder.XOR_ASSET_ID) {
            TokenBadge(token.id, token.symbol, token.iconUri, SkyGeometry.COIN - SkyGeometry.COIN_RIM * 2)
        } else {
            CoinLetters(token.symbol.take(COIN_LETTERS), color, face)
            if (!token.iconUri.isNullOrBlank() && token.iconUri != DEFAULT_ICON_URI) {
                // Over the letters, which show until it is there and where it cannot be had.
                AsyncImage(model = token.iconUri, contentDescription = null, modifier = face.clip(CircleShape))
            }
        }
    }
}

@Composable
private fun CoinLetters(letters: String, color: Color, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.customTypography.textXSBold
    Canvas(modifier) {
        drawCircle(color)
        val size = COIN_LETTER_SIZE.dp.toSp()
        val text = measurer.measure(
            letters,
            style.copy(fontSize = size, lineHeight = size, letterSpacing = 0.sp),
            softWrap = false,
            maxLines = 1,
        )
        // Set by its cap height, so the letters stand in the coin's middle whatever the font's line is.
        val capMiddle = text.firstBaseline - COIN_LETTER_SIZE.dp.toPx() * CAP_HEIGHT / 2f
        drawText(text, Color.White, Offset(center.x - text.size.width / 2f, center.y - capMiddle))
    }
}

private const val COIN_LETTERS = 3
private const val COIN_LETTER_SIZE = 6f

/** The token's coin in the middle of the stack. It gives under a tap as the mark does. */
@Composable
private fun BoxScope.TokenCoin(token: PortfolioToken, tilt: TiltState, size: () -> Float) {
    TokenOrb(
        token,
        SkyGeometry.TOKEN_COIN,
        Modifier
            .align(Alignment.TopCenter)
            .graphicsLayer {
                val at = RingPose.at(Offset(0f, SkyGeometry.CENTER_Y.toPx()), tilt.x, tilt.y, density).center
                translationX = at.x
                translationY = at.y - SkyGeometry.TOKEN_COIN.toPx() / 2f
                scaleX = size()
                scaleY = scaleX
            },
    )
}

/** Each network's name set along its piece of [ring]; under the mark the letters turn over. */
@Composable
private fun BoxScope.RingNames(ring: ChartRing, networks: List<PieceState>, tilt: TiltState, laid: () -> Float) {
    if (networks.isEmpty()) return
    val size = if (ring == ChartRing.NETWORKS) NAME_SIZE else OUTER_NAME_SIZE
    val resolver = LocalFontFamilyResolver.current
    val style = MaterialTheme.customTypography.textXSBold
    val typeface = remember(resolver, style) {
        resolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Bold).value as? Typeface
    }
    val paint = remember(typeface, size) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            textAlign = Paint.Align.CENTER
            letterSpacing = NAME_TRACKING / size
        }
    }
    val quiet = MaterialTheme.neon.textTertiary
    val side = (ring.middle + ring.half).dp * 2
    Canvas(
        Modifier
            .align(Alignment.TopCenter)
            .size(side)
            .graphicsLayer {
                val rest = Offset(0f, SkyGeometry.CENTER_Y.toPx())
                val at = RingPose.at(rest, tilt.x, tilt.y, density).disc(ring.disc)
                translationX = at.x
                translationY = at.y - side.toPx() / 2f
                alpha = ((laid() - 0.8f) / 0.2f).coerceIn(0f, 1f)
            }
    ) {
        paint.textSize = size * density
        networks.forEach { state ->
            val name = fittingName(networkName(state.piece.network), state.piece, ring) { paint.measureText(it) / density }
            if (name != null) drawName(name, state.piece.middle * 360.0, state.strength.value, ring, paint, quiet)
        }
    }
}

private fun DrawScope.drawName(name: String, middleDeg: Double, strength: Float, ring: ChartRing, paint: Paint, quiet: Color) {
    val turnsOver = cos(middleDeg * PI / 180) < -0.2
    val radius = ring.middle.dp.toPx()
    // Half the ring, centred on the middle of the piece: the text is set from the middle of the path.
    val from = (middleDeg - 90.0 + if (turnsOver) 90.0 else -90.0).toFloat()
    val path = android.graphics.Path().apply {
        addArc(
            center.x - radius, center.y - radius, center.x + radius, center.y + radius,
            from, if (turnsOver) -180f else 180f,
        )
    }
    // White on dyed shell, quiet ink on the plain shell of a piece that is not the chosen one.
    paint.color = lerp(quiet, Color.White, strength).toArgb()
    paint.setShadowLayer(1.6f * density, 0f, 0.6f * density, Color.Black.copy(alpha = 0.55f * strength).toArgb())
    drawContext.canvas.nativeCanvas.drawTextOnPath(name, path, 0f, paint.textSize * CAP_HEIGHT / 2f, paint)
}

/** Size on the inner and on the outer ring, tracking and the room kept at the ends of a name, in dp. Cap height in ems. */
private const val NAME_SIZE = 9.5f
private const val OUTER_NAME_SIZE = 10f
private const val NAME_TRACKING = 0.7f
private const val NAME_MARGIN = 10f
private const val CAP_HEIGHT = 0.72f

/**
 * The waves on their way out through the shell. A second one runs beside the first; a third takes the place of the
 * one that is further on.
 */
@Stable
internal class SkyRipples {
    private class Wave {
        /** Negative while there is none. */
        var seconds by mutableFloatStateOf(-1f)
        var strength = 0f
    }

    private val waves = List(PearlRipple.LIMIT) { Wave() }

    /** Set by the sky: waves run only while its motion does. */
    var enabled by mutableStateOf(false)

    val isAlive: Boolean get() = waves.any { it.seconds >= 0f }

    /** Sends a wave out, if waves may run. */
    fun start(strength: Float): Boolean {
        if (!enabled) return false
        val wave = waves.firstOrNull { it.seconds < 0f } ?: waves.maxBy { it.seconds }
        wave.strength = strength
        wave.seconds = 0f
        return true
    }

    fun step(dt: Float) = waves.forEach {
        if (it.seconds >= 0f) it.seconds = (it.seconds + dt).takeIf { now -> now < PearlRipple.SECONDS } ?: -1f
    }

    fun rest() = waves.forEach { it.seconds = -1f }

    /** What the shader reads: how far each wave has come and its strength. */
    fun uniform(reach: Float): FloatArray {
        if (!isAlive) return PearlChartFrame.NO_RIPPLES
        val values = FloatArray(PearlRipple.LIMIT * 2)
        waves.forEachIndexed { index, wave ->
            if (wave.seconds < 0f) return@forEachIndexed
            values[index * 2] = PearlRipple.distance(wave.seconds, reach)
            values[index * 2 + 1] = PearlRipple.strength(wave.seconds) * wave.strength
        }
        return values
    }

    val mark: Float get() = waves.fold(1f) { size, wave -> size * PearlRipple.mark(wave.seconds, wave.strength) }

    /** The size of a coin on the outer ring: it hops as a crest passes under it. */
    fun hop(reach: Float): Float {
        if (!isAlive) return 1f
        val passing = PearlRipple.secondsTo(PearlChartGeometry.GROUP_MIDDLE, reach)
        return 1f + waves.maxOf { wave ->
            val t = (wave.seconds - passing) / SkyGeometry.HOP_SECONDS
            if (wave.seconds < 0f || t !in 0f..1f) 0f else SkyGeometry.HOP * wave.strength * sin(PI.toFloat() * t)
        }
    }
}

/** Runs the waves frame by frame while there are any, and sends one out for a new [total], now and then. */
@Composable
private fun RunRipples(ripples: SkyRipples, enabled: Boolean, total: String?) {
    val shown = remember { arrayOf<String?>(null) }
    val sentAt = remember { longArrayOf(0L) }
    LaunchedEffect(ripples, enabled) {
        ripples.enabled = enabled
        if (!enabled) ripples.rest()
    }
    LaunchedEffect(total) {
        if (total == null) return@LaunchedEffect
        val before = shown[0]
        shown[0] = total
        val now = SystemClock.elapsedRealtime()
        if (before == null || before == total || (sentAt[0] != 0L && now - sentAt[0] < SkyGeometry.TOTAL_WAVE_MS)) return@LaunchedEffect
        if (ripples.start(SkyGeometry.TOTAL_WAVE)) sentAt[0] = now
    }
    // A wave's every step changes it; only its coming and going matter here.
    val alive by remember(ripples) { derivedStateOf { ripples.isAlive } }
    if (alive) {
        LaunchedEffect(ripples) {
            var last = 0L
            while (ripples.isAlive) {
                withFrameNanos { now ->
                    // Sixty steps a second, also on a faster screen.
                    if (last == 0L) {
                        last = now
                    } else if (now - last >= RIPPLE_STEP_NANOS) {
                        ripples.step(((now - last) / 1_000_000_000f).coerceAtMost(0.1f))
                        last = now
                    }
                }
            }
        }
    }
}

/** A sixtieth of a second, less what frame times are inexact by. */
private const val RIPPLE_STEP_NANOS = 15_000_000L

/** The sheen that laps the rings while the sky is on screen, and the pulses that run out while balances are read. */
@Stable
private class RingMotion {
    var angle by mutableFloatStateOf((PI / 2).toFloat())
    var power by mutableFloatStateOf(0f)
    var clock by mutableFloatStateOf(-1f)

    /** The clock of the waves in the grains over the rings. */
    var seconds by mutableFloatStateOf(0f)
        private set

    val isAlive: Boolean get() = power > 0.002f || clock >= 0f

    fun step(dt: Float, running: Boolean, pulsing: Boolean) {
        power += ((if (running) 1f else 0f) - power) * min(dt * 3.5f, 1f)
        angle = (angle + dt * 2f * PI.toFloat() / SHEEN_LAP) % (2f * PI.toFloat())
        if (running) seconds = (seconds + dt) % CloudSheetRenderer.CLOCK
        if (pulsing || clock >= 0f) {
            val before = clock.coerceAtLeast(0f)
            val now = before + dt
            // A pulse that has begun runs out to the last disc before it stops.
            val ended = !pulsing && (before / PULSE_PERIOD).toInt() != (now / PULSE_PERIOD).toInt()
            clock = if (ended) -1f else now
        }
    }

    fun rest() {
        power = 0f
        clock = -1f
    }
}

@Composable
private fun rememberRingMotion(running: Boolean, pulsing: Boolean): RingMotion {
    val state = remember { RingMotion() }
    val pulsingNow by rememberUpdatedState(pulsing)
    LaunchedEffect(running) {
        var last = 0L
        var stepped = 0L
        var due = 0L
        var started = 0L
        var late = 0
        while (running || state.isAlive) {
            withFrameNanos { now ->
                if (started == 0L) started = now
                // Whatever else the first moments on screen are busy with is not the GPU's fault.
                if (running && last != 0L && now - started > SHEEN_SETTLE_NANOS) {
                    late = if (now - last > SHEEN_LATE_NANOS) late + 1 else (late - 1).coerceAtLeast(0)
                    if (late >= SHEEN_LATE_FRAMES) PearlChartPerformance.markSlow()
                }
                last = now
                // Thirty steps a second are plenty for the sheen alone, whatever the screen's own rate: the scene
                // is traced again only on a step, so a 120 Hz screen costs no more than a 60 Hz one. The next step
                // is due a thirtieth of a second after the last one was due, not after it was taken, so a screen
                // whose frames do not divide into thirtieths (48 Hz) still gets thirty on average.
                if (stepped == 0L) {
                    stepped = now
                    due = now + SHEEN_STEP_NANOS
                } else if (now >= due - SHEEN_SLACK_NANOS) {
                    val dt = ((now - stepped) / 1_000_000_000f).coerceAtMost(0.1f)
                    stepped = now
                    due = if (now - due > SHEEN_STEP_NANOS) now + SHEEN_STEP_NANOS else due + SHEEN_STEP_NANOS
                    state.step(dt, running, pulsing = running && pulsingNow)
                }
            }
        }
        state.rest()
    }
    return state
}

private const val SHEEN_LAP = 9f
private const val PULSE_PERIOD = 1.9f
private const val SHEEN_SETTLE_NANOS = 1_500_000_000L

/** A thirtieth of a second: every second frame at 60 Hz, every third at 90, every fourth at 120. */
private const val SHEEN_STEP_NANOS = 33_333_333L

/** A frame this close before a step is due takes it: frame times are not exact. */
private const val SHEEN_SLACK_NANOS = 1_500_000L

/** Under twenty frames a second for this many frames more than not: this phone's GPU cannot carry the sheen. */
private const val SHEEN_LATE_NANOS = 50_000_000L
private const val SHEEN_LATE_FRAMES = 24

/** Runs [action] each time a read ends. It outlives the effect that noticed, so a new read does not freeze it midway. */
@Composable
internal fun OnReadFinished(reading: Boolean, action: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    val currentAction by rememberUpdatedState(action)
    val was = remember { booleanArrayOf(reading) }
    LaunchedEffect(reading) {
        if (was[0] && !reading) scope.launch { currentAction() }
        was[0] = reading
    }
}

/** When a read finishes the scene flares once and dies away. */
@Composable
private fun rememberBloom(reading: Boolean, enabled: Boolean): State<Float> {
    val bloom = remember { Animatable(0f) }
    OnReadFinished(reading) {
        if (enabled) {
            bloom.snapTo(1f)
            bloom.animateTo(0f, tween(BLOOM_MS, easing = BLOOM_DECAY))
        }
    }
    return bloom.asState()
}

private const val BLOOM_MS = 1700
private val BLOOM_DECAY = Easing { t -> 1f - exp(-5.8f * t) }

/**
 * The same scene in plain paint, for a phone without the shader: white discs with a breath of the shell's colours,
 * pieces in their dyes under a fixed silk, and the mark. [turn] is how far the silk has turned with the tilt, in degrees.
 */
private fun DrawScope.drawPlainStack(
    pose: RingPose,
    groups: List<PearlChartPiece>,
    networks: List<PearlChartPiece>,
    rise: Float,
    laid: Float,
    turn: Float,
    dark: Boolean,
    mark: Path,
) {
    val widest = PearlChartGeometry.widestDisc(
        pose.center.x / density, pose.center.y / density, size.width / density, size.height / density,
    )
    // The rings fill the scope and no more: a disc may be far wider than the header.
    clipRect {
        for (index in widest downTo 0) {
            val spread = PearlChartGeometry.spread(index, rise)
            if (spread < 0.002f) continue
            val c = pose.disc(index)
            drawPlainDisc(c, PearlChartGeometry.radius(index).dp.toPx() * spread, index, turn, dark)
            when (index) {
                ChartRing.GROUPS.disc -> drawPlainPieces(c, ChartRing.GROUPS, groups, spread, laid, turn, dark)
                ChartRing.NETWORKS.disc -> drawPlainPieces(c, ChartRing.NETWORKS, networks, spread, laid, turn, dark)
            }
        }
    }
    drawPlainMark(pose.center, PearlChartGeometry.MARK_RADIUS.dp.toPx(), mark)
}

private fun DrawScope.drawPlainDisc(c: Offset, r: Float, index: Int, turn: Float, dark: Boolean) {
    val shell = if (dark) PortfolioPalette.shellNight else PortfolioPalette.shellDay
    val body = PearlChartGeometry.body(index)
    val fall = c + Offset(1.8.dp.toPx(), 3.dp.toPx())
    val reach = r + 5.dp.toPx()
    drawCircle(
        Brush.radialGradient(
            ((r - 5.dp.toPx()) / reach).coerceIn(0f, 0.98f) to
                PortfolioPalette.shellShade.copy(alpha = (if (dark) 0.55f else 0.22f) * body),
            1f to PortfolioPalette.shellShade.copy(alpha = 0f),
            center = fall,
            radius = reach,
        ),
        radius = reach,
        center = fall,
    )
    drawCircle(shell.copy(alpha = body), r, c)
    // A breath of the shell's colours, turned from disc to disc.
    rotate(turn * (1f + 0.2f * index) + 67f * index, c) {
        drawCircle(Brush.sweepGradient(if (dark) NIGHT_PEARL else DAY_PEARL, c), r, c)
    }
    // The rim catches the light on its near side.
    val edge = Color.White.copy(alpha = (if (dark) 0.22f else 0.95f) * body)
    val width = 1.1.dp.toPx()
    drawCircle(
        Brush.linearGradient(0f to edge, 0.6f to edge.copy(alpha = 0f), start = c - Offset(r, r), end = c + Offset(r, r)),
        radius = r - width / 2f,
        center = c,
        style = Stroke(width),
    )
}

private val DAY_PEARL = listOf(
    Color(0x00FFFFFF), Color(0x22F7C9D4), Color(0x14FFF6D8), Color(0x22C8EEE0), Color(0x00FFFFFF), Color(0x1ECFD9F6),
    Color(0x18F3CFE6), Color(0x14FFF3DA), Color(0x1CC9ECE6), Color(0x00FFFFFF),
)
private val NIGHT_PEARL = listOf(
    Color(0x00FFFFFF), Color(0x1EF0A8BC), Color(0x12FFE9B0), Color(0x1E9FE0C8), Color(0x00FFFFFF), Color(0x1EA8BCF0),
    Color(0x16E6A8D8), Color(0x12FFE6B4), Color(0x189FDCD0), Color(0x00FFFFFF),
)

private fun DrawScope.drawPlainPieces(
    c: Offset,
    ring: ChartRing,
    pieces: List<PearlChartPiece>,
    spread: Float,
    laid: Float,
    turn: Float,
    dark: Boolean,
) {
    val middle = ring.middle.dp.toPx() * spread
    val width = ring.half.dp.toPx() * 2f
    val topLeft = Offset(c.x - middle, c.y - middle)
    val box = Size(middle * 2f, middle * 2f)
    val shade = PortfolioPalette.shellShade
    if (pieces.isEmpty()) {
        // Nothing to chart: the place for the pieces is cut into the ring.
        drawCircle(shade.copy(alpha = if (dark) 0.35f else 0.05f), middle, c, style = Stroke(width))
        drawCircle(shade.copy(alpha = 0.10f), middle + width / 2f, c, style = Stroke(0.8.dp.toPx()))
        drawCircle(shade.copy(alpha = 0.10f), middle - width / 2f, c, style = Stroke(0.8.dp.toPx()))
        return
    }
    val end = laid * 2f * PI.toFloat()
    pieces.forEach { piece ->
        val full = piece.sweep > 2f * PI.toFloat() - 0.001f
        val gap = if (full) 0f else PearlChartGeometry.GAP / ring.middle
        val from = piece.start + gap / 2f
        val sweep = min(piece.sweep - gap, end - from)
        if (sweep <= 0f) return@forEach
        val band = width + 2.6.dp.toPx() * piece.lift
        fun arc(brush: Brush, drop: Offset, wide: Float) =
            drawArc(brush, deg(from) - 90f, deg(sweep), false, topLeft + drop, box, style = Stroke(wide, cap = StrokeCap.Butt))
        // The piece's own seat first: a thread of shadow on the side away from the light.
        val drop = Offset(0.5.dp.toPx(), 0.9.dp.toPx()) * (1f + 1.6f * piece.lift)
        arc(SolidColor(shade.copy(alpha = (0.30f + 0.1f * piece.lift) * piece.strength)), drop, band)
        arc(SolidColor(piece.color.copy(alpha = 0.16f + 0.84f * piece.strength)), Offset.Zero, band)
        // The silk: soft streaks of light that cross the band.
        rotate(turn, c) {
            drawArc(
                Brush.sweepGradient(SILK, c), deg(from) - 90f - turn, deg(sweep), false, topLeft, box,
                style = Stroke(band, cap = StrokeCap.Butt), alpha = 0.35f + 0.65f * piece.strength,
            )
        }
    }
}

private val SILK = listOf(0.02f, 0.26f, 0.06f, 0.34f, 0.10f, 0.04f, 0.28f, 0.02f, 0.18f, 0.36f, 0.08f, 0.22f, 0.02f)
    .map { Color.White.copy(alpha = it) }

private fun deg(radians: Float): Float = radians * 180f / PI.toFloat()

private fun DrawScope.drawPlainMark(c: Offset, r: Float, mark: Path) {
    val fall = c + Offset(2.dp.toPx(), 3.4.dp.toPx())
    val reach = r + 5.dp.toPx()
    drawCircle(
        Brush.radialGradient(
            (r - 4.dp.toPx()) / reach to PortfolioPalette.soraShade.copy(alpha = 0.40f),
            1f to PortfolioPalette.soraShade.copy(alpha = 0f),
            center = fall,
            radius = reach,
        ),
        radius = reach,
        center = fall,
    )
    drawCircle(PortfolioPalette.soraRed, r, c)
    // Cut glass: lit towards the lamp, its edge bright on the near side and deep on the far one.
    val near = c - Offset(r, r) * 0.7f
    val far = c + Offset(r, r) * 0.7f
    drawCircle(
        Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.20f),
            0.5f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.10f),
            start = near,
            end = far,
        ),
        r,
        c,
    )
    withTransform({
        translate(c.x - r, c.y - r)
        scale(2f * r / SORA_GLYPH_VIEWPORT, 2f * r / SORA_GLYPH_VIEWPORT, Offset.Zero)
    }) {
        drawPath(mark, Color.White)
    }
    drawCircle(
        Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.5f),
            0.5f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.28f),
            start = near,
            end = far,
        ),
        radius = r - 0.75.dp.toPx(),
        center = c,
        style = Stroke(1.5.dp.toPx()),
    )
}

/** The 天 mark of the SORA logo on a 22-unit disc (the XOR token icon's own outline). */
internal fun soraGlyphPath(): Path = PathParser().parsePathString(SORA_GLYPH).toPath()

internal const val SORA_GLYPH_VIEWPORT = 22f
private const val SORA_GLYPH =
    "M5.8,20.7c1.7,-2.6 3.5,-5.2 5.3,-7.8l5.2,7.8c0.3,-0.1 0.5,-0.3 0.8,-0.5s0.5,-0.3 0.7,-0.5" +
        "c-1.9,-2.9 -3.9,-5.8 -5.8,-8.7h5.8V9.2H12V7.3h5.8V5.5H4.3v1.8h5.8v1.9H4.3V11h5.8l-5.8,8.7" +
        "C4.5,19.9 4.7,20 5,20.2C5.3,20.4 5.5,20.6 5.8,20.7z"
