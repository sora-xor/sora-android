package jp.co.soramitsu.feature_blockexplorer_impl.presentation.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.DaysFoot
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figure
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figures
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.StatsTags
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityDay
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityStats
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.LitBar
import jp.co.soramitsu.ui_core.lit.LitBarPart
import jp.co.soramitsu.ui_core.lit.LitBars
import jp.co.soramitsu.ui_core.lit.LitDot
import jp.co.soramitsu.ui_core.lit.LocalLitPalette
import jp.co.soramitsu.ui_core.lit.litPlate
import jp.co.soramitsu.ui_core.theme.customTypography

/** One kind of transaction: its name, its dye (the shell's own, told apart by colour-blind eyes too) and its count. */
private class Kind(val label: Int, val day: Color, val night: Color, val count: (ActivityDay) -> Int)

private val KINDS = listOf(
    Kind(R.string.common_sent, Color(0xFFDA2530), Color(0xFFDB3A42), ActivityDay::sent),
    Kind(R.string.common_received, Color(0xFF109A90), Color(0xFF12958A), ActivityDay::received),
    Kind(R.string.polkaswap_swapped, Color(0xFFDF9A14), Color(0xFFC48511), ActivityDay::swapped),
    Kind(R.string.portfolio_other, Color(0xFF8A847A), Color(0xFF6A645C), ActivityDay::other),
)

/** What the account did on SORA2 lately: how many transactions, what they cost, and a bar of their kinds per day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityStatsCard(stats: ActivityStats, modifier: Modifier = Modifier) {
    val n = MaterialTheme.neon
    val format = rememberStatsFormat()
    val dark = LocalLitPalette.current.dark
    val today = stringResource(R.string.common_today)
    val first = format.day(stats.firstDay)
    val fees = stats.feesXor
    val kinds = KINDS.map { kind -> Triple(stringResource(kind.label), if (dark) kind.night else kind.day, kind) }
        .filter { (_, _, kind) -> kind.count(stats.sum) > 0 }
    Column(
        modifier
            .fillMaxWidth()
            .testTag(StatsTags.ACTIVITY)
            .litPlate(radius = Lit.SheetRadius)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text(
            // When the list does not reach back 30 days, the days it does know.
            text = if (stats.isComplete) stringResource(R.string.stats_last_30_days) else "$first – $today",
            style = MaterialTheme.customTypography.headline3,
            color = n.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        // The other networks' transfers in this list are not in these figures.
        Text("SORA2", style = MaterialTheme.customTypography.textXS, color = n.textTertiary)
        Spacer(Modifier.height(10.dp))
        val transactions: @Composable (Modifier) -> Unit = {
            Figure(stringResource(R.string.stats_transactions), format.count(stats.sum.total.toLong()), it)
        }
        if (fees == null) {
            Figures(transactions)
        } else {
            Figures(transactions, { Figure(stringResource(R.string.stats_network_fees), format.xor(fees), it) })
        }
        Spacer(Modifier.height(12.dp))
        val bars = remember(stats, dark) {
            stats.days.map { day ->
                LitBar(kinds.map { (_, color, kind) -> LitBarPart(kind.count(day).toDouble(), color) }.filter { it.value > 0 })
            }
        }
        LitBars(
            bars = bars,
            // The legend right below says the numbers.
            description = "$first – $today",
            motion = !LocalFx.current.reduceMotion,
            height = 56.dp,
        )
        Spacer(Modifier.height(4.dp))
        DaysFoot(first, today)
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            kinds.forEach { (label, color, kind) ->
                Row(
                    Modifier.semantics(mergeDescendants = true) { },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LitDot(color, diameter = 7.dp)
                    Text(label, style = MaterialTheme.customTypography.textXS, color = n.textSecondary)
                    Text(format.count(kind.count(stats.sum).toLong()), style = NeonType.amountS, color = n.textPrimary)
                }
            }
        }
    }
}
