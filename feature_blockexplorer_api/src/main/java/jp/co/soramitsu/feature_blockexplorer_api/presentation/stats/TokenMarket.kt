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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.feature_blockexplorer_api.stats.RangedStats
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsPoint
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.TokenMarket
import jp.co.soramitsu.ui_core.lit.LitSpan
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * A token's price over time and its day: the lowest and highest price with a bead where it stands, what was traded, and
 * what its pools hold. A figure that is not known is a dash. Without any history there is no chart and no control.
 */
@Composable
fun TokenMarketBlock(
    stats: RangedStats<TokenMarket>,
    title: String,
    format: StatsFormat,
    onRange: (StatsRange) -> Unit,
    onScrub: (StatsPoint?) -> Unit,
    modifier: Modifier = Modifier,
    bleed: Dp = 24.dp,
) {
    val market = stats.value
    Column(modifier.fillMaxWidth()) {
        if (market == null || market.line.isDrawable) {
            StatsChart(
                line = market?.line,
                chosen = stats.chosen,
                shown = stats.shown,
                title = title,
                format = format,
                figure = format::price,
                onRange = onRange,
                onScrub = onScrub,
                height = 132.dp,
                bleed = bleed,
            )
            Spacer(Modifier.height(16.dp))
        }
        val low = market?.lowDay
        val high = market?.highDay
        if (market != null && low != null && high != null && high > low) {
            DayRange(low, high, market.price, format)
            Spacer(Modifier.height(16.dp))
        }
        Figures(
            { Figure(stringResource(R.string.stats_volume_day), market?.volumeDayUsd?.let(format::compact) ?: NO_FIGURE, it) },
            { Figure(stringResource(R.string.stats_liquidity), market?.liquidityUsd?.let(format::compact) ?: NO_FIGURE, it) },
        )
    }
}

@Composable
private fun DayRange(low: Double, high: Double, price: Double, format: StatsFormat) {
    val n = MaterialTheme.neon
    val label = stringResource(R.string.stats_day_range)
    val lowest = format.price(low)
    val highest = format.price(high)
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$label: $lowest – $highest" },
    ) {
        Text(label, style = MaterialTheme.customTypography.textXS, color = n.textSecondary)
        Spacer(Modifier.height(4.dp))
        // From low to high, as the line above runs: left to right in every language.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            LitSpan(place = ((price - low) / (high - low)).toFloat(), motion = !LocalFx.current.reduceMotion)
            Spacer(Modifier.height(2.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(lowest, style = NeonType.amountS, color = n.textPrimary)
                Text(highest, style = NeonType.amountS, color = n.textPrimary)
            }
        }
    }
}
