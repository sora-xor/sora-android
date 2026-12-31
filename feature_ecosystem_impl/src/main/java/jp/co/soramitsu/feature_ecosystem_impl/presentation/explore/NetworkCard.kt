package jp.co.soramitsu.feature_ecosystem_impl.presentation.explore

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.neon.ContentCard
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.DaysFoot
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figure
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.LARGE_TEXT
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.NO_FIGURE
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.StatsTags
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.spokenSpan
import jp.co.soramitsu.feature_blockexplorer_api.stats.NetworkStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.ui_core.lit.CloudGlobe
import jp.co.soramitsu.ui_core.lit.CloudGlobeState
import jp.co.soramitsu.ui_core.lit.CloudPart
import jp.co.soramitsu.ui_core.lit.LitBar
import jp.co.soramitsu.ui_core.lit.LitBarPart
import jp.co.soramitsu.ui_core.lit.LitBars
import jp.co.soramitsu.ui_core.lit.LitDot
import jp.co.soramitsu.ui_core.lit.LocalLitPalette
import jp.co.soramitsu.ui_core.lit.PearlChartPerformance
import jp.co.soramitsu.ui_core.lit.cloudsAreDrawn
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * SORA as a whole: what its pools hold, what was traded and sent in 24 hours, and a bar for each of 30 days' trade. A
 * finger on the bars reads that day's trade in the place of the last 24 hours'.
 */
@Composable
internal fun NetworkCard(stats: NetworkStats, modifier: Modifier = Modifier) {
    val format = rememberStatsFormat()
    val red = LocalLitPalette.current.red
    val still = LocalFx.current.reduceMotion
    var touched by remember { mutableStateOf<Int?>(null) }
    val day = touched?.let(stats.days::getOrNull)
    val others by animateFloatAsState(if (day == null) 1f else 0.35f, label = "otherFigures")
    ContentCard(
        modifier = modifier.fillMaxWidth().testTag(StatsTags.NETWORK),
        innerPadding = PaddingValues(horizontal = Dimens.x3, vertical = Dimens.x2),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.stats_network_title),
                style = MaterialTheme.customTypography.headline2,
                color = MaterialTheme.customColors.fgPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))
            val volume = if (day == null) stats.volumeDayUsd?.toDouble() else day.volumeUsd
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Figure(
                        if (day == null) stringResource(R.string.stats_volume_day) else format.utcDay(day.startsAt),
                        volume?.let(format::compact) ?: NO_FIGURE,
                        // The dot ties the bars to the figure they are of.
                        leading = if (stats.days.isEmpty()) null else ({ LitDot(red, diameter = 7.dp) }),
                    )
                    Figure(
                        stringResource(R.string.stats_liquidity),
                        stats.liquidityUsd?.toDouble()?.let(format::compact) ?: NO_FIGURE,
                        Modifier.alpha(others),
                    )
                    Figure(
                        stringResource(R.string.stats_transactions_day),
                        stats.transactionsDay?.let(format::count) ?: NO_FIGURE,
                        Modifier.alpha(others),
                    )
                }
                val transactions = stats.transactionsDay ?: 0L
                if (cloudsAreDrawn && transactions > 0 && LocalDensity.current.fontScale < LARGE_TEXT) {
                    TransactionGlobe(transactions, red, still)
                }
            }
            if (stats.days.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                val bars = remember(stats.days, red) {
                    stats.days.map { LitBar(it.volumeUsd?.let { usd -> listOf(LitBarPart(usd, red)) }, running = it.running) }
                }
                val ended = stats.days.filterNot { it.running }.mapNotNull { it.volumeUsd }
                LitBars(
                    bars = bars,
                    description = "${stringResource(R.string.stats_volume)}, ${format.spoken(StatsRange.MONTH)}. " + spokenSpan(
                        ended.minOrNull()?.let(format::compact) ?: NO_FIGURE,
                        ended.maxOrNull()?.let(format::compact) ?: NO_FIGURE,
                    ),
                    motion = !still,
                    height = 56.dp,
                    onScrub = { touched = it },
                )
                Spacer(Modifier.height(4.dp))
                DaysFoot(format.utcDay(stats.days.first().startsAt), stringResource(R.string.common_today))
            }
        }
    }
}

/** A globe that turns slowly, with a grain for every transaction of the last day, as far as they can be told apart. */
@Composable
private fun TransactionGlobe(transactions: Long, color: Color, still: Boolean) {
    val fx = LocalFx.current
    val globe = remember { CloudGlobeState(drift = 0.22f).also { if (!still) it.gather() } }
    val parts = remember(color) { listOf(CloudPart(1f, FRONT, color)) }
    var seen by remember { mutableStateOf(false) }
    CloudGlobe(
        state = globe,
        parts = parts,
        radius = GLOBE_SIDE * 0.38f,
        grains = transactionGrains(transactions),
        middle = { Offset(GLOBE_SIDE.value / 2, GLOBE_SIDE.value / 2) },
        motion = !still,
        alive = seen && fx.litMotion && !PearlChartPerformance.isSlow,
        modifier = Modifier
            .size(GLOBE_SIDE)
            .onGloballyPositioned { seen = !it.boundsInWindow().isEmpty }
            .clearAndSetSemantics { },
    )
}

/** One grain each, never fewer than make a ball nor more than can be told apart. */
internal fun transactionGrains(transactions: Long): Int = transactions.coerceIn(120L, 1_500L).toInt()

private val GLOBE_SIDE = 148.dp
private val FRONT = floatArrayOf(0f, 0f, 1f)
