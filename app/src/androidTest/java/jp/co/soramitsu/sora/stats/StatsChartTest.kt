@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.stats

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import java.time.LocalDate
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxPolicy
import jp.co.soramitsu.common.presentation.compose.theme.neon.FxTier
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.*
import jp.co.soramitsu.feature_blockexplorer_api.stats.*
import jp.co.soramitsu.feature_blockexplorer_impl.presentation.screen.ActivityStatsCard
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExplorePage
import jp.co.soramitsu.feature_ecosystem_impl.presentation.explore.ExplorePageState
import jp.co.soramitsu.sora.testutil.captureDrawnBitmap
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The charts as a finger and a screen reader meet them. Nothing here reads the network. */
@RunWith(AndroidJUnit4::class)
class StatsChartTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val still = FxPolicy(FxTier.REDUCED, reduceMotion = true, highContrast = false)
    private val moving = FxPolicy(FxTier.REDUCED, reduceMotion = false, highContrast = false)
    private val day = 86_400L
    private val start = 1_795_000_000L / day * day
    private val line = StatsSeries(List(31) { StatsPoint(start + it * day, 100.0 + it) }, 5 * day / 2)
    private var chosen by mutableStateOf(StatsRange.MONTH)
    private val scrubbed = mutableListOf<StatsPoint?>()
    private val picked = mutableListOf<StatsRange>()
    private val scroll = ScrollState(0)

    private fun text(id: Int) = compose.activity.getString(id)

    private fun show(fx: FxPolicy = still, scrollable: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalFx provides fx) {
                    if (scrollable) {
                        Column(Modifier.fillMaxSize().background(Color.White).verticalScroll(scroll)) {
                            content()
                            Spacer(Modifier.height(1500.dp))
                        }
                    } else {
                        // Explore owns its own vertical scroll and needs a bounded viewport.
                        content()
                    }
                }
            }
        }
    }

    private fun showLine(fx: FxPolicy = still, series: StatsSeries? = line, shown: StatsRange = StatsRange.MONTH) = show(fx) {
        val format = rememberStatsFormat("$")
        StatsChart(series, chosen, shown, "XOR", format, format::fiat, { picked += it }, { scrubbed += it })
    }

    private fun chart() = compose.onNodeWithTag(StatsTags.CHART)
    private fun SemanticsNodeInteraction.picture(): Bitmap = captureDrawnBitmap()

    @Test fun aScreenReaderHearsTheChangeAndTheEnds() {
        showLine()
        val said = chart().fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        assertEquals("XOR, 30 days: +30 %. Lowest $100, Highest $130", said.replace('\u00A0', ' ').replace('\u202F', ' '))
    }

    @Test fun aFingerReadsTheLineAndLettingGoGivesTheTotalBack() {
        showLine()
        chart().performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveBy(Offset(width * 0.1f, 0f))
            moveBy(Offset(width * 0.3f, 4f))
        }
        compose.runOnIdle {
            assertTrue(scrubbed.size >= 2)
            val values = scrubbed.map { it!!.value }
            assertEquals(values.sorted(), values)
            assertEquals(0, scroll.value)
        }
        chart().performTouchInput { up() }
        compose.runOnIdle { assertNull(scrubbed.last()) }
    }

    @Test fun aFingerDrawnUpScrollsThePageAndReadsNothing() {
        showLine()
        chart().performTouchInput { swipe(Offset(centerX, height * 0.9f), Offset(centerX + 5f, -300f), 200) }
        compose.runOnIdle {
            assertTrue(scroll.value > 0)
            assertTrue(scrubbed.none { it != null })
        }
    }

    @Test fun theChartKeepsItsPlaceWhileItIsRead() {
        var series by mutableStateOf<StatsSeries?>(null)
        show { val f = rememberStatsFormat("$"); StatsChart(series, chosen, StatsRange.MONTH, "XOR", f, f::fiat, {}, {}) }
        chart().assertDoesNotExist()
        val before = compose.onNodeWithTag(StatsTags.RANGES).getUnclippedBoundsInRoot()
        compose.runOnIdle { series = line }
        chart().assertIsDisplayed()
        assertEquals(before, compose.onNodeWithTag(StatsTags.RANGES).getUnclippedBoundsInRoot())
    }

    @Test fun theRangesAreOneChoiceOfFour() {
        showLine()
        val ranges = compose.onNodeWithTag(StatsTags.RANGES).onChildren().filter(hasClickAction())
        ranges.assertCountEquals(4)
        ranges.filter(isSelected()).assertCountEquals(1)
        ranges[2].assertIsSelected()
        ranges[3].performClick()
        compose.runOnIdle {
            assertEquals(listOf(StatsRange.YEAR), picked)
            chosen = StatsRange.YEAR
        }
        compose.onNodeWithTag(StatsTags.RANGES).onChildren().filter(hasClickAction())[3].assertIsSelected()
    }

    @Test fun underReduceMotionTheWholeLineIsThereAtOnce() {
        compose.mainClock.autoAdvance = false
        showLine(still)
        compose.mainClock.advanceTimeByFrame()
        val first = chart().picture()
        compose.mainClock.advanceTimeBy(3_000)
        assertTrue(first.sameAs(chart().picture()))
    }

    @Test fun withMotionTheLineIsDrawnInAndThenRests() {
        compose.mainClock.autoAdvance = false
        showLine(moving)
        compose.mainClock.advanceTimeBy(200)
        val early = chart().picture()
        compose.mainClock.advanceTimeBy(4_000)
        val drawn = chart().picture()
        assertFalse(early.sameAs(drawn))
        // Below the full tier nothing goes on moving.
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue(drawn.sameAs(chart().picture()))
    }

    private val network = NetworkStats(
        liquidityUsd = BigDecimal("1234567"), volumeDayUsd = null, transactionsDay = 1_234,
        days = List(30) { NetworkDay(start + it * day, if (it == 3) null else 1_000.0 * (it + 1), running = it == 29) },
        readAtMillis = 0,
    )

    @Test fun theNetworkCardSaysADashForWhatIsNotKnownAndReadsItsDays() {
        show(scrollable = false) { ExplorePage(ExplorePageState(network = network, isLoading = false), false, rememberScrollState(), {}, {}, {}, {}) }
        compose.onNodeWithText("$1.23M", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onAllNodesWithText("—", useUnmergedTree = true).assertCountEquals(1)
        compose.onAllNodesWithText("$0", useUnmergedTree = true).assertCountEquals(0)
        val bars = compose.onNode(hasContentDescription(text(R.string.stats_volume), substring = true) and hasAnyAncestor(hasTestTag(StatsTags.NETWORK)))
        bars.performTouchInput {
            down(Offset(width * 0.5f, centerY))
            moveBy(Offset(width * 0.2f, 0f))
        }
        compose.onNodeWithText(text(R.string.stats_volume_day), useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodesWithText("—", useUnmergedTree = true).assertCountEquals(0)
        bars.performTouchInput { up() }
        compose.onNodeWithText(text(R.string.stats_volume_day), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun withoutNetworkFiguresThereIsNoCard() {
        show(scrollable = false) { ExplorePage(ExplorePageState(isLoading = false), false, rememberScrollState(), {}, {}, {}, {}) }
        compose.onNodeWithTag(StatsTags.NETWORK).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.stats_network_title)).assertDoesNotExist()
    }

    @Test fun aRowsLineLeavesItsFiguresTheRoom() {
        val token = AssetItemCardState("", "xor", "SORA", "XOR", "", "$0.0000021", "+3%")
        val lines = mapOf("xor" to line.curve()!!)
        var scale by mutableStateOf(1f)
        var known by mutableStateOf(true)
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalFx provides still, LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    ExplorePage(ExplorePageState(listOf("1" to token), pricesKnown = known, isLoading = false, lines = lines), false, rememberScrollState(), {}, {}, {}, {})
                }
            }
        }
        val spark = { compose.onAllNodesWithTag(StatsTags.SPARKLINE, useUnmergedTree = true) }
        spark().assertCountEquals(1)
        compose.onNodeWithText("$0.0000021", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle { scale = LARGE_TEXT }
        spark().assertCountEquals(0)
        compose.runOnIdle { scale = 1f; known = false }
        spark().assertCountEquals(0)
    }

    private fun activity(days: Int, fees: BigDecimal?) = ActivityStats(
        firstDay = LocalDate.of(2026, 12, 26).minusDays(days.toLong()),
        days = List(days) { ActivityDay(sent = it % 3, received = it % 2) },
        feesXor = fees,
    )

    @Test fun tappingADayAndKindIntersectsThemAndResetReturnsAll() {
        val date = LocalDate.of(2026, 12, 21)
        val stats = ActivityStats(
            firstDay = date,
            days = listOf(ActivityDay(), ActivityDay(sent = 1), ActivityDay(received = 1)),
            feesXor = BigDecimal.ONE,
            records = listOf(
                CountedActivity("sent", date.plusDays(1), ActivityKind.SENT, BigDecimal.ONE),
                CountedActivity("received", date.plusDays(2), ActivityKind.RECEIVED, BigDecimal.ZERO),
            ),
        )
        var filter by mutableStateOf(ActivityFilter())
        show { ActivityStatsCard(stats, filter = filter, onFilter = { filter = it }) }
        val bars = compose.onNodeWithTag("ActivityDays", useUnmergedTree = true)
        bars.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertFalse(filter.active) }
        bars.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(date.plusDays(1), filter.day) }
        compose.onNodeWithText(text(R.string.common_sent)).performClick()
        compose.runOnIdle { assertEquals(ActivityFilter(date.plusDays(1), ActivityKind.SENT), filter) }
        compose.onNodeWithContentDescription(text(R.string.wallet_market_reset)).performScrollTo().performClick()
        compose.runOnIdle { assertFalse(filter.active) }
    }

    @Test fun theActivityCardSaysWhichDaysItCounts() {
        var stats by mutableStateOf(activity(30, BigDecimal("0.0123")))
        show { ActivityStatsCard(stats) }
        compose.onNodeWithText(text(R.string.stats_last_30_days)).assertIsDisplayed()
        compose.onNodeWithText("0.0123", substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.common_sent), useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.polkaswap_swapped), useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { stats = activity(6, null) }
        compose.onNodeWithText(text(R.string.stats_last_30_days)).assertDoesNotExist()
        compose.onNodeWithText(" – ${text(R.string.common_today)}", substring = true).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.stats_network_fees), useUnmergedTree = true).assertDoesNotExist()
    }
}
