package jp.co.soramitsu.feature_blockexplorer_api.presentation.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsPoint
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.ui_core.lit.LitChartPoint
import jp.co.soramitsu.ui_core.lit.LitCurve
import jp.co.soramitsu.ui_core.lit.LitLineChart
import jp.co.soramitsu.ui_core.lit.LitRangeControl
import jp.co.soramitsu.ui_core.theme.customTypography

object StatsTags {
    const val CHART = "StatsChart"
    const val RANGES = "StatsRanges"
    const val ACTIVITY = "ActivityLastDays"
    const val NETWORK = "ExploreNetwork"
    const val SPARKLINE = "Sparkline"
}

fun StatsSeries.curve(): LitCurve? = LitCurve.of(points.map { LitChartPoint(it.at, it.value) }, holeSeconds)

/**
 * A line over time, when it begins, and the control that picks how far back it looks. [line] is null while the first
 * read runs: its place is kept, so that nothing under a finger moves when it comes.
 *
 * [bleed]: how far the line goes on past this column on either side, to the edges of the sheet it lies on. [title]
 * says what the line is to a screen reader, [note] says it on the screen where that is not plain.
 */
@Composable
fun StatsChart(
    line: StatsSeries?,
    chosen: StatsRange,
    shown: StatsRange,
    title: String,
    format: StatsFormat,
    figure: (Double) -> String,
    onRange: (StatsRange) -> Unit,
    onScrub: (StatsPoint?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 92.dp,
    bleed: Dp = 18.dp,
    note: String? = null,
) {
    val fx = LocalFx.current
    val n = MaterialTheme.neon
    val motion = !fx.reduceMotion
    val curve = remember(line) { line?.curve() }
    val report by rememberUpdatedState(onScrub)
    // The total under the finger must not stay when the chart goes.
    DisposableEffect(Unit) { onDispose { report(null) } }
    Column(modifier.fillMaxWidth()) {
        if (line == null || curve == null) {
            Spacer(Modifier.height(height))
        } else {
            LitLineChart(
                curve = curve,
                description = spokenLine(title, line, shown, format, figure),
                motion = motion,
                modifier = Modifier.sideBleed(bleed).testTag(StatsTags.CHART),
                height = height,
                alive = fx.litMotion,
                waiting = chosen != shown,
                onScrub = { index -> onScrub(index?.let(line.points::getOrNull)) },
            )
        }
        Spacer(Modifier.height(2.dp))
        // Time runs from left to right in every language.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics { },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val style = MaterialTheme.customTypography.textXS
                Text(
                    text = line?.points?.firstOrNull()?.let { format.start(it.at, shown) }.orEmpty(),
                    style = style,
                    color = n.textTertiary,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
                Text(
                    text = note.orEmpty(),
                    style = style,
                    color = n.textTertiary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f).alignByBaseline(),
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        LitRangeControl(
            labels = StatsRange.entries.map(format::label),
            spoken = StatsRange.entries.map(format::spoken),
            selected = chosen.ordinal,
            motion = motion,
            textStyle = NeonType.amountS,
            onSelect = { onRange(StatsRange.entries[it]) },
            modifier = Modifier.testTag(StatsTags.RANGES),
        )
    }
}

/** "Total balance, 30 days: +12.4 %. Lowest $98.20, highest $131.00." */
@Composable
private fun spokenLine(title: String, line: StatsSeries, range: StatsRange, format: StatsFormat, figure: (Double) -> String): String {
    val values = line.points.map(StatsPoint::value)
    val change = line.change?.let { ": " + format.percent(it) }.orEmpty()
    return "$title, ${format.spoken(range)}$change. ${spokenSpan(figure(values.min()), figure(values.max()))}"
}

/** "Lowest $98.20, Highest $131.00" */
@Composable
fun spokenSpan(lowest: String, highest: String): String =
    "${stringResource(R.string.stats_lowest)} $lowest, ${stringResource(R.string.stats_highest)} $highest"

/** As wide as this column and [by] more on either side, without the column noticing. */
private fun Modifier.sideBleed(by: Dp): Modifier = layout { measurable, constraints ->
    val more = by.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth + 2 * more))
    layout(placeable.width - 2 * more, placeable.height) { placeable.place(-more, 0) }
}
