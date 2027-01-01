package jp.co.soramitsu.feature_polkaswap_impl.presentation.components.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.compose.components.DetailsItem
import jp.co.soramitsu.common.presentation.compose.components.DetailsItemNetworkFee
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.feature_polkaswap_impl.presentation.states.SwapDetailsState
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customTypography

/** The action stays above the percentage bar and keyboard. In a scrolling host the host owns scrolling. */
@Composable
internal fun SwapPage(action: @Composable () -> Unit, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = Dimens.x2)) {
        val bounded = constraints.hasBoundedHeight
        Column(Modifier.fillMaxSize()) {
            val page = if (bounded) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier
            Column(page.fillMaxWidth().padding(vertical = Dimens.x1)) {
                content()
            }
            Column(Modifier.fillMaxWidth().padding(top = Dimens.x1, bottom = Dimens.x2)) {
                action()
            }
        }
    }
}

/** The limit and fee stay visible at both steps. Extra price and routing details are optional. */
@Composable
internal fun SwapQuote(details: SwapDetailsState, limitExplanation: String = "") {
    Column(Modifier.fillMaxWidth().padding(horizontal = Dimens.x1)) {
        if (details.minmaxValue.isNotBlank()) {
            DetailsItem(
                transaction = true,
                text = stringResource(details.minmaxTitle),
                hint = limitExplanation.ifBlank { stringResource(details.minmaxHint) },
                value1 = details.minmaxValue,
                value2 = details.minmaxValueFiat.let { estimate ->
                    if (estimate.isBlank() || estimate.startsWith("<")) estimate else "~$estimate"
                },
            )
        }
        if (details.transactionFee.isNotBlank()) {
            DetailsItemNetworkFee(fee = details.transactionFee, feeFiat = details.transactionFeeFiat, transaction = true)
        }
        if (details.minmaxValue.isNotBlank()) {
            DetailsItem(
                modifier = Modifier.testTagAsId("SwapPriceImpact"),
                transaction = true,
                text = stringResource(R.string.swap_price_impact),
                hint = stringResource(R.string.swap_price_impact_hint),
                value1 = details.priceImpact ?: "—",
            )
        }
        if (details.priceFromToTitle.isNotBlank() || details.priceToFromTitle.isNotBlank() || details.route.isNotBlank()) {
            var expanded by rememberSaveable { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth()
                    .testTagAsId("SwapQuoteDetails")
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .semantics {
                        if (expanded) {
                            collapse {
                                expanded = false
                                true
                            }
                        } else {
                            expand {
                                expanded = true
                                true
                            }
                        }
                    }
                    .heightIn(min = 48.dp)
                    .padding(start = Dimens.x1_2),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.send_status_details),
                    modifier = Modifier.padding(end = 6.dp),
                    color = MaterialTheme.neon.textSecondary,
                    style = MaterialTheme.customTypography.textM,
                )
                Icon(
                    painterResource(R.drawable.ic_chevron_down_rounded_16),
                    contentDescription = null,
                    tint = MaterialTheme.neon.textSecondary,
                    modifier = Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
                )
            }
            val still = LocalFx.current.reduceMotion
            AnimatedVisibility(
                visible = expanded,
                enter = if (still) EnterTransition.None else expandVertically() + fadeIn(),
                exit = if (still) ExitTransition.None else shrinkVertically() + fadeOut(),
            ) {
                Column {
                    if (details.priceFromToTitle.isNotBlank()) {
                        DetailsItem(
                            transaction = true,
                            modifier = Modifier.heightIn(min = 40.dp),
                            text = details.priceFromToTitle,
                            value1 = details.priceFromTo,
                        )
                    }
                    if (details.priceToFromTitle.isNotBlank()) {
                        DetailsItem(
                            transaction = true,
                            modifier = Modifier.heightIn(min = 40.dp),
                            text = details.priceToFromTitle,
                            value1 = details.priceToFrom,
                        )
                    }
                    if (details.route.isNotBlank()) {
                        DetailsItem(
                            transaction = true,
                            modifier = Modifier.heightIn(min = 40.dp),
                            text = stringResource(R.string.route),
                            value1 = details.route.replace("->", " → "),
                        )
                    }
                }
            }
        }
    }
}
