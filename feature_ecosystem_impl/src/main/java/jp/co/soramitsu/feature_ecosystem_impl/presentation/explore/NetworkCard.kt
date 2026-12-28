package jp.co.soramitsu.feature_ecosystem_impl.presentation.explore

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.neon.ContentCard
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.DaysFoot
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figure
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figures
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.NO_FIGURE
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.StatsTags
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.spokenSpan
import jp.co.soramitsu.feature_blockexplorer_api.stats.NetworkStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.ui_core.lit.LitBar
import jp.co.soramitsu.ui_core.lit.LitBarPart
import jp.co.soramitsu.ui_core.lit.LitBars
import jp.co.soramitsu.ui_core.lit.LitDot
import jp.co.soramitsu.ui_core.lit.LocalLitPalette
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
            Figures(
                {
                    Figure(
                        stringResource(R.string.stats_liquidity),
                        stats.liquidityUsd?.toDouble()?.let(format::compact) ?: NO_FIGURE,
                        it.alpha(others),
                    )
                },
                {
                    Figure(
                        if (day == null) stringResource(R.string.stats_volume_day) else format.utcDay(day.startsAt),
                        volume?.let(format::compact) ?: NO_FIGURE,
                        it,
                        // The dot ties the bars to the figure they are of.
                        leading = if (stats.days.isEmpty()) null else ({ LitDot(red, diameter = 7.dp) }),
                    )
                },
                {
                    Figure(
                        stringResource(R.string.stats_transactions_day),
                        stats.transactionsDay?.let(format::count) ?: NO_FIGURE,
                        it.alpha(others),
                    )
                },
            )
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
