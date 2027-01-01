package jp.co.soramitsu.feature_ecosystem_impl.presentation.explore

import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.iconUri
import jp.co.soramitsu.common.domain.isMatchFilter
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.components.LoadingRows
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.theme.tokens.NeonType
import jp.co.soramitsu.common.util.StringPair
import jp.co.soramitsu.common.util.WalletDisplayFormat
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.NO_FIGURE
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.curve
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.stats.PriceSeries
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsPoint
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemToken
import jp.co.soramitsu.ui_core.lit.LitLayout
import jp.co.soramitsu.ui_core.lit.LitLineChart
import jp.co.soramitsu.ui_core.lit.LitRangeControl
import jp.co.soramitsu.ui_core.theme.customTypography

/** Selection uses asset IDs, even when two entries have the same ticker. Null is still loading or unavailable. */
data class TokenComparison(
    val tokens: List<EcoSystemToken>? = null,
    val pricesKnown: Boolean = false,
    val pools: List<BasicPoolData>? = null,
    val ids: List<String> = emptyList(),
    val range: StatsRange = StatsRange.MONTH,
    val series: Map<String, PriceSeries>? = null,
    val day: Map<String, PriceSeries>? = null,
) {
    fun poolsFor(id: String) = pools?.filter { it.baseToken.id == id || it.targetToken.id == id }
        ?.sortedByDescending { if (pricesKnown) it.tvl else null }
}

/** A common ticker is not an identity. Some SORA asset IDs also share their first and last bytes. */
internal fun comparisonIdHints(tokens: List<EcoSystemToken>): Map<String, String> = buildMap {
    tokens.groupBy { it.token.symbol.lowercase() }.values.filter { it.size > 1 }.forEach { sameSymbol ->
        val byHint = sameSymbol.map { it.token.id }.groupBy { id ->
            if (id.length > 15) id.take(10) + "…" + id.takeLast(4) else id
        }
        byHint.forEach { (hint, ids) -> ids.forEach { id -> put(id, if (ids.size == 1) hint else id) } }
    }
}

@Composable
internal fun CompareTokens(
    state: TokenComparison,
    onSelect: (String) -> Unit,
    onRange: (StatsRange) -> Unit,
    onPool: (StringPair) -> Unit,
    onClose: () -> Unit,
) {
    val n = MaterialTheme.neon
    val format = rememberStatsFormat()
    val hints = remember(state.tokens) { comparisonIdHints(state.tokens.orEmpty()) }
    val chosen = state.ids.mapNotNull { id -> state.tokens?.firstOrNull { it.token.id == id } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setGravity(Gravity.BOTTOM)
            window?.setDimAmount(.20f)
        }
        Surface(
            modifier = Modifier.imePadding().widthIn(max = LitLayout.ContentMaxWidth).fillMaxWidth().testTag("ExploreComparison"),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = n.glassSolid,
            contentColor = n.textPrimary,
        ) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Spacer(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 5.dp)
                    .background(n.textTertiary.copy(alpha = .5f), CircleShape))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.explore_compare_tokens),
                        style = MaterialTheme.customTypography.headline1,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onClose) {
                        Icon(
                            painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.common_close),
                            modifier = Modifier.size(40.dp).background(n.surfaceVariant, CircleShape), tint = n.textPrimary,
                        )
                    }
                }
                if (state.tokens == null) {
                    LoadingRows(stringResource(R.string.common_loading))
                } else if (chosen.size < 2) {
                    var query by remember(chosen.size) { mutableStateOf("") }
                    val choices = remember(state.tokens, query, state.ids) {
                        state.tokens.filter { it.token.id !in state.ids && it.token.isMatchFilter(query.trim()) }
                    }
                    Text(stringResource(R.string.explore_pick_two), style = MaterialTheme.customTypography.textS, color = n.textSecondary)
                    chosen.firstOrNull()?.let { SelectedToken(it, hints[it.token.id], onSelect, Modifier.fillMaxWidth()) }
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(stringResource(R.string.search_token_placeholder)) },
                    )
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        if (choices.isEmpty()) item { Text(stringResource(R.string.common_nothing_found)) }
                        items(choices, key = { it.token.id }) { item ->
                            val token = item.token
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 54.dp)
                                    .clickable(role = Role.Button) { onSelect(token.id) },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TokenBadge(token.id, token.symbol, token.iconUri(), 32.dp, besideSymbol = true)
                                Column(Modifier.weight(1f)) {
                                    Text(token.symbol, style = MaterialTheme.customTypography.textMBold)
                                    hints[token.id]?.let { Text(it, style = NeonType.amountS, color = n.textSecondary) }
                                    Text(token.name, style = MaterialTheme.customTypography.textS, color = n.textSecondary)
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                chosen.forEach { SelectedToken(it, hints[it.token.id], onSelect, Modifier.weight(1f)) }
                            }
                        }
                        item {
                            LitRangeControl(
                                labels = StatsRange.entries.map(format::label),
                                spoken = StatsRange.entries.map(format::spoken),
                                selected = state.range.ordinal,
                                motion = !LocalFx.current.reduceMotion,
                                textStyle = NeonType.amountS,
                                onSelect = { onRange(StatsRange.entries[it]) },
                            )
                        }
                        item {
                            if (state.series == null) LoadingRows(stringResource(R.string.common_loading))
                            else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                chosen.forEach { item ->
                                    key(item.token.id, state.range) {
                                        ComparisonColumn(item, state, hints, onPool, Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedToken(item: EcoSystemToken, hint: String?, onSelect: (String) -> Unit, modifier: Modifier) {
    val n = MaterialTheme.neon
    val token = item.token
    Column(
        modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.common_edit)) { onSelect(token.id) },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp))
                .background(n.info.copy(alpha = if (n.isDark) .20f else .23f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            TokenBadge(token.id, token.symbol, token.iconUri(), 24.dp, besideSymbol = true)
            Text(token.symbol, style = MaterialTheme.customTypography.textMBold, color = n.link,
                modifier = Modifier.weight(1f, fill = false))
            Icon(painterResource(R.drawable.ic_chevron_down_rounded_16), contentDescription = null, tint = n.link)
        }
        Text(token.name, style = MaterialTheme.customTypography.textS, color = n.textSecondary)
        hint?.let { Text(it, style = MaterialTheme.customTypography.textXS, color = n.textSecondary) }
    }
}

@Composable
private fun ComparisonColumn(
    item: EcoSystemToken,
    state: TokenComparison,
    hints: Map<String, String>,
    onPool: (StringPair) -> Unit,
    modifier: Modifier,
) {
    fun label(id: String, symbol: String) = hints[id]?.let { "$symbol $it" } ?: symbol
    val n = MaterialTheme.neon
    val format = rememberStatsFormat()
    val id = item.token.id
    val history = state.series?.get(id)?.line
    val curve = remember(history) { history?.takeIf { it.isDrawable }?.curve() }
    val pools = remember(state.pools, state.pricesKnown, id) { state.poolsFor(id) }
    var moment by remember(history) { mutableStateOf<StatsPoint?>(null) }
    val currency = item.token.fiatSymbol ?: OptionsProvider.fiatSymbol
    val indexPrice = moment?.value ?: history?.points?.lastOrNull()?.value
    val price = indexPrice?.let { WalletDisplayFormat.price(it, "$") }
        ?: item.token.fiatPrice?.takeIf { state.pricesKnown }?.let { WalletDisplayFormat.price(it, currency) }
    val labelStyle = MaterialTheme.customTypography.textXSBold
    Column(modifier, verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(price ?: NO_FIGURE, style = MaterialTheme.customTypography.textM)
        if (curve != null && history != null) {
            LitLineChart(
                curve = curve,
                description = label(id, item.token.symbol) + " · " + format.spoken(state.range),
                motion = !LocalFx.current.reduceMotion,
                height = 72.dp,
                onScrub = { index -> moment = index?.let(history.points::getOrNull) },
            )
        } else Text(NO_FIGURE, modifier = Modifier.heightIn(min = 72.dp))
        Text(
            moment?.let { format.moment(it.at, state.range) }
                ?: history?.change?.takeIf { curve != null }?.let(WalletDisplayFormat::percent) ?: NO_FIGURE,
            color = n.textSecondary, style = MaterialTheme.customTypography.textS,
        )
        Text(stringResource(R.string.stats_volume_day), style = labelStyle, color = n.textSecondary)
        Text(state.day?.get(id)?.volumeUsd?.let { WalletDisplayFormat.compactFiat(it, "$") } ?: NO_FIGURE, style = NeonType.amountS)
        Text(stringResource(R.string.stats_liquidity), style = labelStyle, color = n.textSecondary)
        Text(item.liquidityFiat?.let { WalletDisplayFormat.compactFiat(it, currency) } ?: NO_FIGURE, style = NeonType.amountS)
        Text(stringResource(R.string.common_pools), style = labelStyle, color = n.textSecondary)
        if (pools.isNullOrEmpty()) Text(if (pools == null) NO_FIGURE else WalletDisplayFormat.integer(0), style = NeonType.amountS)
        pools?.take(3)?.forEach { pool ->
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                    onPool(pool.baseToken.id to pool.targetToken.id)
                },
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    label(pool.baseToken.id, pool.baseToken.symbol) + " / " + label(pool.targetToken.id, pool.targetToken.symbol),
                    style = MaterialTheme.customTypography.textM,
                    color = n.link,
                )
                if (state.pricesKnown) pool.tvl?.toDouble()?.takeIf { it.isFinite() }?.let {
                    Text(WalletDisplayFormat.poolValue(it, pool.fiatSymbol ?: currency), style = NeonType.amountS, color = n.link)
                }
            }
        }
    }
}
