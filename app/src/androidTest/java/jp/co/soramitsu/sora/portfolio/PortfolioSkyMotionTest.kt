@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.portfolio

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.graphics.HardwareRendererCompat
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxPolicy
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxTier
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioRings
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.RingStretch
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.PortfolioSky
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.RingLook
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.SkyGeometry
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.SkyIntro
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.SkyRipples
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.TiltState
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.rememberSkyIntro
import jp.co.soramitsu.sora.testutil.captureDrawnBitmap
import jp.co.soramitsu.ui_core.lit.HeaderMarginsCanvas
import jp.co.soramitsu.ui_core.lit.PearlChartRenderer
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Far from every colour of the shell. */
private val PAGE = Color(0xFF1B3A8F)

/**
 * The hero sky on a test clock. Where lit motion runs, the sheen laps the rings for as long as the sky is on
 * screen. Without it (a phone under the full tier, power saving), once the chart has laid itself the frame
 * only changes with the tilt.
 */
@RunWith(AndroidJUnit4::class)
class PortfolioSkyMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var restoreDrawing = false

    @Before fun enableDrawing() {
        // On automated test devices the renderer can be off. Keep it on across the intro and both frames.
        restoreDrawing = !HardwareRendererCompat.isDrawingEnabled()
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(true) }
    }

    @After fun restoreRenderer() {
        if (restoreDrawing) compose.runOnUiThread { HardwareRendererCompat.setDrawingEnabled(false) }
    }

    // XOR on both networks, VAL on one; VAL is highlighted.
    private val rings = PortfolioRings.lay(
        listOf(
            RingStretch(WalletNetworkId.SORA2, listOf("xor" to 50.0, "val" to 30.0)),
            RingStretch(WalletNetworkId.MINAMOTO, listOf("xor" to 20.0)),
        ),
    )
    private val look = RingLook(
        groupColors = mapOf("xor" to Color(0xFFDA2530), "val" to Color(0xFF109A90)),
        networkColors = rings.networks.associate { it.key to Color(0xFF6C8B9B) },
        tokens = listOf("xor", "val").associateWith { PortfolioToken(it, it.uppercase(), it, null, 18, 1.0, null) },
    )
    private val motion = FxPolicy(FxTier.FULL, reduceMotion = false, highContrast = false)
    private val still = FxPolicy(FxTier.REDUCED, reduceMotion = false, highContrast = false)
    private val tilt = TiltState()
    private var shown by mutableStateOf(rings)
    private var reading by mutableStateOf(false)
    private var visible by mutableStateOf(true)
    private var screens by mutableStateOf<Rect?>(null)
    private var intro: SkyIntro? = null
    private var total by mutableStateOf<String?>(null)
    private val ripples = SkyRipples()

    private fun sky(fx: FxPolicy) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalFx provides fx) {
                    PortfolioSky(
                        rings = shown,
                        look = look,
                        highlighted = "val",
                        tilt = tilt,
                        onPieceTap = {},
                        reading = reading,
                        intro = rememberSkyIntro().also { intro = it },
                        total = total,
                        ripples = ripples,
                    ) {}
                }
            }
        }
    }

    private fun settle() = compose.mainClock.advanceTimeBy(SkyGeometry.INTRO_MS + 500L)

    private fun frame(): Bitmap = compose.onRoot().captureDrawnBitmap()

    private fun needsTheTracedChart() = assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)

    /** Runs [test] as on a phone that cannot have the shader: a failed compilation is cached for the process. */
    private fun withoutTheShader(test: () -> Unit) {
        val renderer = PearlChartRenderer::class.java
        val lock = renderer.getDeclaredField("lock").apply { isAccessible = true }.get(null)!!
        val tried = renderer.getDeclaredField("tried").apply { isAccessible = true }
        val compiled = renderer.getDeclaredField("compiled").apply { isAccessible = true }
        val previous = synchronized(lock) {
            val saved = tried.getBoolean(null) to compiled.get(null)
            tried.setBoolean(null, true)
            compiled.set(null, null)
            saved
        }
        try {
            test()
        } finally {
            synchronized(lock) {
                compiled.set(null, previous.second)
                tried.setBoolean(null, previous.first)
            }
        }
    }

    /** The sky in a window with a bar of 40 dp above it and 50 dp free on both sides, scrolled by [scroll] dp. */
    private fun skyWithMargins(scroll: Float) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalFx provides still) {
                    Box(Modifier.fillMaxSize().background(PAGE)) {
                        HeaderMarginsCanvas(Modifier.fillMaxSize(), screens = { screens })
                        Box(Modifier.fillMaxSize().padding(start = 50.dp, end = 50.dp, top = 40.dp).onGloballyPositioned { screens = it.boundsInRoot() }.clipToBounds()) {
                            PortfolioSky(
                                rings = shown, look = look, highlighted = null, tilt = tilt, onPieceTap = {},
                                modifier = Modifier.offset { IntOffset(0, -(scroll * density).roundToInt()) },
                                heroVisible = visible, scrollDp = { scroll }, intro = rememberSkyIntro(),
                            ) {}
                        }
                    }
                }
            }
        }
        settle()
    }

    private fun Bitmap.differsFromPage(x: Int, y: Int): Boolean {
        val here = getPixel(x, y)
        val page = PAGE.toArgb()
        return listOf(16, 8, 0).sumOf { abs((here shr it and 0xff) - (page shr it and 0xff)) } > 24
    }

    /** How much the colours on one side of a line differ from those just across it, of 255, on average. */
    private fun Bitmap.step(points: List<Pair<Pair<Int, Int>, Pair<Int, Int>>>): Double = points.map { (one, other) ->
        val a = getPixel(one.first, one.second)
        val b = getPixel(other.first, other.second)
        listOf(16, 8, 0).sumOf { abs((a shr it and 0xff) - (b shr it and 0xff)) } / 3.0
    }.average()

    private fun ringsFillTheHeader() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalFx provides still) {
                    Box(Modifier.fillMaxSize().background(PAGE)) {
                        PortfolioSky(
                            rings = PortfolioRings.EMPTY, look = RingLook.NONE, highlighted = null, tilt = tilt,
                            onPieceTap = {}, intro = rememberSkyIntro(),
                        ) {}
                    }
                }
            }
        }
        settle()
        val picture = frame()
        val unit = compose.density.density
        // Rings are there from the top down to the card's edge, at both sides and in the corners.
        val card = ((SkyGeometry.HEIGHT.value - 12) * unit).toInt()
        val bare = listOf(1, picture.width / 4, picture.width / 2, picture.width - 2).flatMap { x -> listOf(1, card / 2, card).map { x to it } }
            .filterNot { (x, y) -> picture.differsFromPage(x, y) }
        assertEquals("No ring at", emptyList<Pair<Int, Int>>(), bare)
        // They have sunk into the page at the skirt's end.
        val end = ((SkyGeometry.HEIGHT + SkyGeometry.SKIRT).value * unit).toInt() + 2
        assertTrue((1 until picture.width step 9).none { picture.differsFromPage(it, end) })
    }

    @Test fun theRingsFillTheHeaderToEveryEdge() {
        needsTheTracedChart()
        ringsFillTheHeader()
    }

    @Test fun thePlainRingsFillTheHeaderToEveryEdgeToo() = withoutTheShader { ringsFillTheHeader() }

    private fun ringsGoOnInTheMargins(scroll: Float) {
        skyWithMargins(scroll)
        val picture = frame()
        val unit = compose.density.density
        val top = (40 * unit).roundToInt()
        val left = (50 * unit).roundToInt()
        val right = picture.width - left
        val low = top + ((SkyGeometry.HEIGHT.value - scroll - 20) * unit).toInt()
        assertTrue((1 until picture.width step 11).all { picture.differsFromPage(it, 1) })
        assertTrue((1 until low step 11).all { picture.differsFromPage(1, it) && picture.differsFromPage(picture.width - 2, it) })
        // No line where the header ends and its margins begin: no more of a step there than a pixel further on.
        val rows = top + 4 until low
        val columns = left + 4 until right - 4
        listOf(
            columns.map { (it to top - 1) to (it to top) } to columns.map { (it to top + 2) to (it to top + 3) },
            rows.map { (left - 1 to it) to (left to it) } to rows.map { (left + 2 to it) to (left + 3 to it) },
            rows.map { (right - 1 to it) to (right to it) } to rows.map { (right + 2 to it) to (right + 3 to it) },
        ).forEachIndexed { edge, (seam, inside) ->
            assertTrue(
                "Edge $edge: ${picture.step(seam)}, inside ${picture.step(inside)}",
                picture.step(seam) < picture.step(inside) * 1.5 + 1.0,
            )
        }
    }

    @Test fun theRingsGoOnUnderTheBarAndBesideTheColumn() {
        needsTheTracedChart()
        ringsGoOnInTheMargins(0f)
    }

    @Test fun theRingsInTheMarginsFollowTheScroll() {
        needsTheTracedChart()
        ringsGoOnInTheMargins(64f)
    }

    @Test fun thePlainRingsGoOnInTheMarginsToo() = withoutTheShader { ringsGoOnInTheMargins(0f) }

    @Test fun theMarginsAreBareOnceTheHeaderIsOutOfSight() {
        visible = false
        skyWithMargins(0f)
        val picture = frame()
        assertTrue((1 until picture.width step 11).none { picture.differsFromPage(it, 1) })
    }

    @Test fun theBarIsClearBeforeTheCardReachesIt() {
        skyWithMargins(SkyGeometry.TOP_LEFT)
        val picture = frame()
        assertTrue((1 until picture.width step 11).none { picture.differsFromPage(it, 1) })
    }

    @Test fun theShaderBuildsOnThisPhone() {
        needsTheTracedChart()
        PearlChartRenderer.preload()
        assertTrue(PearlChartRenderer().isAvailable)
    }

    @Test fun withoutLitMotionTheSkyHoldsStillAfterItsChartIsLaid() {
        sky(still)
        settle()
        val before = frame()
        compose.mainClock.advanceTimeBy(5_000L)
        assertTrue(before.sameAs(frame()))
    }

    @Test fun withLitMotionTheSheenKeepsLapping() {
        // The sheen belongs to the traced chart, which needs Android 13.
        needsTheTracedChart()
        sky(motion)
        settle()
        val before = frame()
        compose.mainClock.advanceTimeBy(1_500L)
        assertFalse(before.sameAs(frame()))
    }

    @Test fun theDiscsSpreadAndThenTheChartIsLaid() {
        sky(still)
        val seen = listOf(50L, 400L, 500L, 500L).map {
            compose.mainClock.advanceTimeBy(it)
            frame()
        }
        seen.zipWithNext { earlier, later -> assertFalse(earlier.sameAs(later)) }
        settle()
        assertEquals(1f, intro!!.rise.value)
        assertEquals(1f, intro!!.laid.value)
    }

    @Test fun aNewSetOfPiecesIsLaidAnewAndNewPricesAreNot() {
        sky(still)
        settle()
        val dearer = PortfolioRings.lay(
            listOf(
                RingStretch(WalletNetworkId.SORA2, listOf("xor" to 40.0, "val" to 45.0)),
                RingStretch(WalletNetworkId.MINAMOTO, listOf("xor" to 15.0)),
            ),
        )
        compose.runOnIdle { shown = dearer }
        compose.mainClock.advanceTimeBy(64L)
        assertEquals(1f, intro!!.laid.value)
        compose.runOnIdle {
            shown = PortfolioRings.lay(listOf(RingStretch(WalletNetworkId.SORA2, listOf("val" to 1.0))))
        }
        compose.mainClock.advanceTimeBy(64L)
        assertTrue(intro!!.laid.value < 0.5f)
        assertEquals(1f, intro!!.rise.value)
        settle()
        assertEquals(1f, intro!!.laid.value)
    }

    private fun tapTheMark() = compose.onRoot().performTouchInput {
        click(Offset(width / 2f, SkyGeometry.CENTER_Y.toPx()))
    }

    @Test fun aTapOnTheMarkSendsAWaveOutOnce() {
        needsTheTracedChart()
        sky(motion)
        settle()
        tapTheMark()
        compose.mainClock.advanceTimeBy(300L)
        assertTrue(ripples.isAlive)
        assertTrue(ripples.uniform(200f).any { it > 0f })
        compose.mainClock.advanceTimeBy(1_600L)
        assertFalse(ripples.isAlive)
        assertEquals(1f, ripples.mark)
        assertEquals(1f, ripples.hop(200f))
    }

    @Test fun aNewTotalSendsAWaveTheFirstOneDoesNot() {
        needsTheTracedChart()
        sky(motion)
        settle()
        compose.runOnIdle { total = "$10" }
        compose.mainClock.advanceTimeBy(100L)
        assertFalse(ripples.isAlive)
        compose.runOnIdle { total = "$12" }
        compose.mainClock.advanceTimeBy(100L)
        assertTrue(ripples.isAlive)
        compose.mainClock.advanceTimeBy(2_000L)
        // Another one right after it is not worth a second wave.
        compose.runOnIdle { total = "$13" }
        compose.mainClock.advanceTimeBy(100L)
        assertFalse(ripples.isAlive)
    }

    @Test fun withoutLitMotionNoWaveRuns() {
        sky(still)
        settle()
        val before = frame()
        tapTheMark()
        compose.runOnIdle { total = "$10" }
        compose.mainClock.advanceTimeBy(100L)
        compose.runOnIdle { total = "$12" }
        compose.mainClock.advanceTimeBy(300L)
        assertFalse(ripples.isAlive)
        assertTrue(before.sameAs(frame()))
    }

    @Test fun aPulseRunsOutWhileBalancesAreRead() {
        needsTheTracedChart()
        reading = true
        sky(motion)
        settle()
        val before = frame()
        compose.mainClock.advanceTimeBy(700L)
        assertFalse(before.sameAs(frame()))
        compose.runOnIdle { reading = false }
        compose.mainClock.advanceTimeBy(4_000L)
        assertFalse(before.sameAs(frame()))
    }

    @Test fun theTiltMovesTheStack() {
        sky(motion)
        settle()
        val before = frame()
        compose.runOnIdle {
            tilt.x = 0.8f
            tilt.y = -0.5f
        }
        compose.mainClock.advanceTimeBy(100L)
        assertFalse(before.sameAs(frame()))
    }

    @Test fun aPhoneWithoutTheShaderStillDrawsTheChartAndRespondsToTilt() = withoutTheShader {
        sky(motion)
        settle()
        val initial = frame()
        compose.mainClock.advanceTimeBy(1_500L)
        assertTrue("The plain drawing has no sheen", initial.sameAs(frame()))
        compose.runOnIdle { tilt.x = 0.8f }
        compose.mainClock.advanceTimeBy(100L)
        assertFalse("The plain stack must lean with the tilt", initial.sameAs(frame()))
    }

    @Test fun reduceMotionDrawsTheChartAtOnce() {
        sky(motion.copy(reduceMotion = true))
        compose.mainClock.advanceTimeBy(100L)
        val before = frame()
        settle()
        assertTrue(before.sameAs(frame()))
    }
}
