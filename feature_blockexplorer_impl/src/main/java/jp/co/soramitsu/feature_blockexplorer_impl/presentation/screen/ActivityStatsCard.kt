package jp.co.soramitsu.feature_blockexplorer_impl.presentation.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.common.util.WalletDisplayFormat
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figure
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.Figures
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.StatsTags
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityFilter
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityKind
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityStats
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.LitBar
import jp.co.soramitsu.ui_core.lit.LitBarPart
import jp.co.soramitsu.ui_core.lit.LitBars
import jp.co.soramitsu.ui_core.lit.LitDot
import jp.co.soramitsu.ui_core.lit.LocalLitPalette
import jp.co.soramitsu.ui_core.theme.customTypography

/** One kind of transaction: its name, its dye (the shell's own, told apart by colour-blind eyes too) and its count. */
private class Kind(val label: Int, val day: Color, val night: Color, val type: ActivityKind)

private val KINDS = listOf(
    Kind(R.string.common_sent, Color(0xFFDA2530), Color(0xFFDB3A42), ActivityKind.SENT),
    Kind(R.string.common_received, Color(0xFF109A90), Color(0xFF12958A), ActivityKind.RECEIVED),
    Kind(R.string.polkaswap_swapped, Color(0xFF2C52B4), Color(0xFF86A8FF), ActivityKind.SWAPPED),
    Kind(R.string.portfolio_other, Color(0xFF8A847A), Color(0xFF6A645C), ActivityKind.OTHER),
)

/** What the account did on SORA2 lately: how many transactions, what they cost, and a bar of their kinds per day. */
@Composable
internal fun ActivityStatsCard(
    stats: ActivityStats,
    modifier: Modifier = Modifier,
    filter: ActivityFilter = ActivityFilter(),
    onFilter: ((ActivityFilter) -> Unit)? = null,
) {
    val n = MaterialTheme.neon
    val format = rememberStatsFormat()
    val dark = LocalLitPalette.current.dark
    val today = stringResource(R.string.common_today)
    val first = format.day(stats.firstDay)
    var preview by remember(stats) { mutableStateOf<Int?>(null) }
    val pinned = filter.day?.let { stats.firstDay.until(it, java.time.temporal.ChronoUnit.DAYS).toInt() }
    val index = preview ?: pinned
    val displayed = if (index == null) filter else filter.copy(day = stats.firstDay.plusDays(index.toLong()))
    val summary = index?.let { stats.days.getOrNull(it) } ?: stats.sum
    val selected = remember(stats, displayed) { if (displayed.active) stats.matching(displayed) else emptyList() }
    val fees = if (displayed.active) ActivityStats.fees(selected) else stats.feesXor
    val count = if (displayed.active) selected.size else stats.sum.total
    fun chooseDay(index: Int) {
        val date = stats.firstDay.plusDays(index.toLong())
        onFilter?.invoke(filter.copy(day = date.takeUnless { it == filter.day }))
    }
    val kinds = KINDS.map { kind -> Triple(stringResource(kind.label), if (dark) kind.night else kind.day, kind) }
        .filter { (_, _, kind) -> stats.sum.count(kind.type) > 0 }
    Column(
        modifier
            .fillMaxWidth()
            .testTag(StatsTags.ACTIVITY)
            .background(n.surface, RoundedCornerShape(Lit.SheetRadius))
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = displayed.day?.let(format::day)
                        ?: if (stats.isComplete) stringResource(R.string.stats_last_30_days) else "$first – $today",
                    style = MaterialTheme.customTypography.headline2,
                    color = n.textPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                // The other networks' transfers in this list are not in these figures.
                Text("SORA2", style = MaterialTheme.customTypography.textXS, color = n.textTertiary)
            }
            if (filter.active && onFilter != null) {
                IconButton(onClick = { onFilter(ActivityFilter()) }) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.wallet_market_reset),
                        modifier = Modifier.size(22.dp).background(n.link, CircleShape), tint = n.onAccent,
                    )
                }
            }
            if (onFilter != null) {
                Box {
                    var expanded by remember { mutableStateOf(false) }
                    IconButton(onClick = { expanded = true }) {
                        Icon(
                            painterResource(R.drawable.ic_calendar_24),
                            contentDescription = stringResource(R.string.stats_last_30_days),
                            modifier = Modifier.size(24.dp), tint = n.link,
                        )
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        stats.days.indices.reversed().forEach { day ->
                            DropdownMenuItem(
                                modifier = Modifier.semantics { this.selected = pinned == day },
                                onClick = {
                                    expanded = false
                                    chooseDay(day)
                                },
                            ) {
                                val date = format.day(stats.firstDay.plusDays(day.toLong()))
                                val total = WalletDisplayFormat.integer(stats.days[day].total)
                                Text("$date · $total", color = if (pinned == day) n.link else n.textPrimary)
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val transactions: @Composable (Modifier) -> Unit = {
            Figure(stringResource(R.string.stats_transactions), WalletDisplayFormat.integer(count), it)
        }
        if (fees == null) {
            Figures(transactions)
        } else {
            Figures(transactions, { Figure(stringResource(R.string.stats_network_fees), format.xor(fees), it) })
        }
        Spacer(Modifier.height(12.dp))
        val bars = remember(stats, dark, filter.kind, pinned) {
            stats.days.mapIndexed { dayIndex, day ->
                val parts = kinds.mapNotNull { (_, color, kind) ->
                    val value = day.count(kind.type)
                    if (value == 0) return@mapNotNull null
                    val muted = filter.kind != null && filter.kind != kind.type
                    LitBarPart(value.toDouble(), if (muted) color.copy(alpha = .25f) else color)
                }
                LitBar(parts, running = pinned == null && dayIndex == stats.days.lastIndex)
            }
        }
        val gestures = if (onFilter == null) Modifier else Modifier
            .semantics {
                customActions = stats.days.indices.map { day ->
                    CustomAccessibilityAction(format.day(stats.firstDay.plusDays(day.toLong()))) {
                        chooseDay(day)
                        true
                    }
                }
            }
            .pointerInput(stats, filter) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    val slot = (up.position.x / size.width * bars.size).toInt()
                    if (slot in bars.indices) chooseDay(slot)
                }
            }
        LitBars(
            bars = bars,
            modifier = gestures.testTag("ActivityDays"),
            selectedIndex = pinned,
            onScrub = if (onFilter == null) null else { day -> preview = day },
            // The legend right below says the numbers.
            description = "$first – $today",
            motion = !LocalFx.current.reduceMotion,
            height = 56.dp,
        )
        Spacer(Modifier.height(14.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.3f) 1 else 2
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                kinds.chunked(columns).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        pair.forEach { (label, color, kind) ->
                            val checked = filter.kind == kind.type
                            val target = if (onFilter == null) Modifier else Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (checked) n.surfaceVariant else Color.Transparent)
                                .toggleable(checked, role = Role.Checkbox) {
                                    onFilter(filter.copy(kind = if (it) kind.type else null))
                                }
                            Row(
                                Modifier.weight(1f).then(target).heightIn(min = 48.dp).padding(horizontal = 6.dp)
                                    .semantics(mergeDescendants = true) { },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                LitDot(color, diameter = 8.dp)
                                if (checked) Icon(
                                    painterResource(R.drawable.ic_checkmark_24),
                                    contentDescription = null, tint = n.textSecondary, modifier = Modifier.size(14.dp),
                                )
                                Text(label, style = MaterialTheme.customTypography.textS, color = n.textSecondary, modifier = Modifier.weight(1f))
                                Text(WalletDisplayFormat.integer(summary.count(kind.type)), style = NeonType.amountS, color = n.textPrimary)
                            }
                        }
                        if (pair.size < columns) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
