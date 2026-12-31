@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.portfolio

import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.math.BigDecimal
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.neon.NeonBackground
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxPolicy
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxTier
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_blockexplorer_api.stats.NetworkStats
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExplorePage
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExplorePageState
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.*
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.*
import jp.co.soramitsu.feature_wallet_impl.presentation.portfolio.motion.TiltState
import jp.co.soramitsu.sora.testutil.captureDrawnBitmap
import jp.co.soramitsu.ui_core.lit.CloudGlobe
import jp.co.soramitsu.ui_core.lit.CloudGlobeMath
import jp.co.soramitsu.ui_core.lit.CloudGlobeState
import jp.co.soramitsu.ui_core.lit.CloudPart
import jp.co.soramitsu.ui_core.lit.LitChartPoint
import jp.co.soramitsu.ui_core.lit.LitCurve
import jp.co.soramitsu.ui_core.lit.LitLineChart
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The clouds of grains on a test clock, and pictures of them for review with `-e cloudCapture true`. */
@RunWith(AndroidJUnit4::class)
class CloudMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val moving = FxPolicy(FxTier.FULL, reduceMotion = false, highContrast = false)
    private val still = FxPolicy(FxTier.REDUCED, reduceMotion = true, highContrast = false)
    private val red = Color(0xFFDA2530)
    private val violet = Color(0xFF5B45D6)
    private val directions = listOf(CloudGlobeMath.direction(149f, 0.06f), CloudGlobeMath.direction(31f, 0.02f))
    private val parts = listOf(CloudPart(0.7f, directions[0], red), CloudPart(0.3f, directions[1], violet))

    @Before fun onlyWhereCloudsAreDrawn() = assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)

    private fun show(fx: FxPolicy, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { SoraAppTheme { CompositionLocalProvider(LocalFx provides fx) { content() } } }
    }

    private fun picture(): Bitmap = compose.onRoot().captureDrawnBitmap()

    private fun globe(state: CloudGlobeState, motion: Boolean) = show(if (motion) moving else still) {
        Box(Modifier.fillMaxSize().background(Color.White)) {
            CloudGlobe(state, parts, 84.dp, 2_100, { Offset(120f, 120f) }, Modifier.size(240.dp).testTag("globe"), motion = motion, alive = motion)
        }
    }

    /** How many pixels are of a red, and of a violet, grain. */
    private fun Bitmap.dyes(): Pair<Int, Int> {
        var reds = 0
        var violets = 0
        val side = (240 * compose.density.density).toInt()
        for (y in 0 until side step 2) for (x in 0 until side step 2) {
            val p = getPixel(x, y)
            val r = p shr 16 and 0xff
            val g = p shr 8 and 0xff
            val b = p and 0xff
            if (r > 120 && r - b > 70 && r - g > 70) reds++
            if (b > 120 && b - r > 50 && b - g > 50) violets++
        }
        return reds to violets
    }

    @Test fun theGlobeShowsBothNetworksInTheirShares() {
        globe(CloudGlobeState(), motion = false)
        compose.mainClock.advanceTimeBy(100)
        val (reds, violets) = picture().dyes()
        assertTrue("red $reds, violet $violets", reds > 500 && violets > 200 && reds > violets)
    }

    @Test fun withoutMotionTheGlobeStandsStill() {
        globe(CloudGlobeState(drift = 0.5f).also { it.gather() }, motion = false)
        compose.mainClock.advanceTimeBy(200)
        val before = picture()
        assertTrue("it is whole at once", before.dyes().first > 500)
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(before.sameAs(picture()))
    }

    @Test fun withMotionTheGrainsGatherAndTheGlobeTurns() {
        globe(CloudGlobeState(drift = 0.5f).also { it.gather() }, motion = true)
        compose.mainClock.advanceTimeBy(100)
        val scattered = picture()
        compose.mainClock.advanceTimeBy(2_000)
        val whole = picture()
        assertTrue(whole.dyes().first > scattered.dyes().first + 200)
        compose.mainClock.advanceTimeBy(1_000)
        assertFalse(whole.sameAs(picture()))
    }

    private val now = 1_800_000_000_000L
    private val xor = PortfolioToken("0x0200000000000000000000000000000000000000000000000000000000000000", "XOR", "SORA", null, 18, 2.0, 0.05)
    private fun holding(network: WalletNetworkId, amount: String) =
        PortfolioHolding("main", network, xor, BigDecimal(amount), BigDecimal(amount), false, "main-${network.wireId}", network != WalletNetworkId.TAIRA)

    private val model: PortfolioModel by lazy {
        val wallets = listOf(PortfolioWallet("main", "Main wallet", true))
        val snapshot = PortfolioSnapshot(
            wallets, listOf(holding(WalletNetworkId.SORA2, "1234.5"), holding(WalletNetworkId.MINAMOTO, "420"), holding(WalletNetworkId.TAIRA, "80")),
            mapOf("main" to WalletSync(now, live = true)), true,
            mapOf("main" to WalletNetworkId.entries.associateWith { "main-${it.wireId}" }), "$",
        )
        val ids = PortfolioCalculator.scopeWalletIds(snapshot, PortfolioScope.ALL)
        val groups = PortfolioCalculator.groups(snapshot, ids, PortfolioLens.TOKENS)
        val fan = PortfolioCalculator.fan(groups)
        val networkFan = PortfolioCalculator.fan(PortfolioCalculator.groups(snapshot, ids, PortfolioLens.NETWORKS))
        PortfolioModel(
            snapshot, false, now, PortfolioScope.ALL, ids, PortfolioCalculator.scopeTotals(snapshot, ids),
            PortfolioCalculator.worstFreshness(snapshot, ids, now), groups, fan, PortfolioRings.of(groups, fan, networkFan), networkFan,
            PortfolioSlots.assign(null, networkFan.mapNotNull { it.key }, PortfolioSlots.seed(PortfolioLens.NETWORKS)),
            groups.mapIndexed { index, group -> group.key to index }.toMap(), mapOf("main" to 0),
            PortfolioCalculator.walletSummaries(snapshot, now), PortfolioCalculator.scopeTotals(snapshot, listOf("main")),
            PortfolioCalculator.worstFreshness(snapshot, listOf("main"), now), null, emptySet(), false,
        )
    }

    private object NoActions : WhereItLivesActions {
        override fun onBack() = Unit
        override fun onSwapSheet(holdingKey: String) = Unit
        override fun onMoveSheet(holdingKey: String) = Unit
        override fun onSend(holdingKey: String) = Unit
        override fun onReceiveOnSora2(walletId: String) = Unit
        override fun onAssetDetails(holdingKey: String) = Unit
        override fun onOpenPolkaswap(tokenId: String, holdingKey: String?) = Unit
    }

    // Pictures for review.

    private var highlighted by mutableStateOf<String?>(null)

    private fun shoot(name: String, after: Long) {
        compose.mainClock.advanceTimeBy(after)
        val bitmap = picture()
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "cloud-capture").apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun onRequest() = assumeTrue(InstrumentationRegistry.getArguments().getString("cloudCapture") == "true")

    @Test fun captureHome() {
        onRequest()
        val rings = PortfolioRings.lay(
            listOf(
                RingStretch(WalletNetworkId.SORA2, listOf("xor" to 38.0, "val" to 24.0, "pswap" to 18.0)),
                RingStretch(WalletNetworkId.MINAMOTO, listOf("nexus" to 20.0)),
            ),
        )
        val look = RingLook(
            groupColors = mapOf("xor" to red, "val" to Color(0xFF2F9E7A), "pswap" to Color(0xFF3B7DD8), "nexus" to violet),
            networkColors = rings.networks.associate { it.key to if (it.key == rings.networks.first().key) red else violet },
            tokens = listOf("xor", "val", "pswap", "nexus").associateWith { PortfolioToken(it, it.uppercase(), it, null, 18, 1.0, null) },
        )
        show(moving) {
            Box(Modifier.fillMaxSize()) {
                NeonBackground()
                PortfolioSky(rings, look, highlighted, TiltState(), onPieceTap = {}, intro = rememberSkyIntro()) {}
            }
        }
        shoot("home-coming", 900)
        shoot("home-rest", 5_000)
        highlighted = "xor"
        shoot("home-picked", 1_500)
    }

    @Test fun captureToken() {
        onRequest()
        show(moving) {
            Box(Modifier.fillMaxSize()) {
                NeonBackground()
                WhereItLivesScreen(model, xor.id, PortfolioFormat(NumbersFormatter(), "$"), TiltState(), rememberScrollState(), NoActions)
            }
        }
        shoot("token-coming", 600)
        shoot("token-rest", 4_000)
    }

    @Test fun captureExploreAndChart() {
        onRequest()
        val network = NetworkStats(BigDecimal("4210000"), BigDecimal("183000"), 742, emptyList(), now)
        val points = List(60) { LitChartPoint(it * 3_600L, 10 + 0.09 * it + 3 * kotlin.math.sin(it / 7.0)) }
        show(moving) {
            Box(Modifier.fillMaxSize()) {
                NeonBackground()
                Column {
                    Box(Modifier.padding(16.dp)) { LitLineChart(LitCurve.of(points, 7_200L)!!, "line", motion = true, height = 150.dp) }
                    ExplorePage(ExplorePageState(network = network, isLoading = false), true, rememberScrollState(), {}, {}, {}, {})
                }
            }
        }
        shoot("explore-coming", 500)
        shoot("explore-rest", 4_000)
    }
}
