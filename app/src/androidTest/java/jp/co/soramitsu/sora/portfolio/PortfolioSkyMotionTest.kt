@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.portfolio

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.TiltState
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.rememberSkyIntro
import jp.co.soramitsu.ui_core.lit.PearlChartRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hero sky on a test clock. Where lit motion runs, the sheen laps the rings for as long as the sky is on
 * screen. Without it (a phone under the full tier, power saving), once the chart has laid itself the frame
 * only changes with the tilt.
 */
@RunWith(AndroidJUnit4::class)
class PortfolioSkyMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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
    private var intro: SkyIntro? = null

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
                    ) {}
                }
            }
        }
    }

    private fun settle() = compose.mainClock.advanceTimeBy(SkyGeometry.INTRO_MS + 500L)

    private fun frame(): Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()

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
