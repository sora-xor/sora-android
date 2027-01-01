package jp.co.soramitsu.feature_wallet_impl.presentation.portfolio

import androidx.compose.foundation.layout.Column
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.feature_blockexplorer_api.presentation.stats.rememberStatsFormat
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsSeries
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioCalculator
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioGroup
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioToken
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlin.math.abs

internal data class TokenContribution(val token: PortfolioToken, val change: Double?)

/** Daily totals use the change from the same priced holdings as the total. Longer windows use chart prices. */
internal fun contributions(
    groups: List<PortfolioGroup>,
    range: StatsRange,
    line: StatsSeries?,
): List<TokenContribution> = groups.mapNotNull { group ->
    val counted = group.holdings.filter { PortfolioCalculator.exclusion(it) == null }
    val token = counted.firstOrNull()?.token ?: return@mapNotNull null
    val change = if (range == StatsRange.DAY) {
        counted.mapNotNull(PortfolioCalculator::countedChange).takeIf { it.isNotEmpty() }?.sum()
    } else {
        line?.contributions?.get(group.key)
    }
    TokenContribution(token, change)
}.sortedWith(compareByDescending<TokenContribution> { it.change?.let(::abs) }.thenBy { it.token.id })

@Composable
internal fun PriceChangeSheet(
    model: PortfolioModel,
    format: PortfolioFormat,
    amount: Double,
    range: StatsRange,
    line: StatsSeries?,
    onDismiss: () -> Unit,
    onToken: (String) -> Unit,
) {
    val stats = rememberStatsFormat(format.fiatSymbol)
    val rows = remember(model.groups, range, line) { contributions(model.groups, range, line) }
    PortfolioSheetScaffold(stringResource(R.string.portfolio_price_changes), onDismiss, compact = true) {
        Column {
            Text(
                stats.label(range) + " · " + format.signedFiat(amount),
                style = MaterialTheme.customTypography.textS,
                color = MaterialTheme.neon.textSecondary,
            )
            Text(
                stringResource(R.string.stats_value_note),
                style = MaterialTheme.customTypography.paragraphS,
                color = MaterialTheme.neon.textSecondary,
            )
        }
        if (rows.any { it.change == null }) {
            Text(
                stringResource(R.string.portfolio_missing_history),
                style = MaterialTheme.customTypography.textS,
                color = MaterialTheme.neon.textSecondary,
            )
        }
        rows.forEach { (token, change) ->
            SheetRow(
                modifier = Modifier.testTag("PortfolioContribution:${token.id}"),
                selected = false,
                onClick = { onToken(token.id) },
                leading = { TokenOrb(token, 40.dp) },
                title = token.symbol,
                subtitle = token.name,
                trailingTop = change?.let(format::signedFiat) ?: "—",
                role = Role.Button,
            )
        }
    }
}
