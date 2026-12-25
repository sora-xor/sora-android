package jp.co.soramitsu.common_wallet.presentation.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.presentation.compose.components.transactionSurface
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customTypography

/** The selection and optional testnet caption remain visible when labels wrap. */
@Composable
fun TransferTabs(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    caption: @Composable (Int) -> String? = { null },
    tag: (Int) -> String? = { null },
) {
    val colors = MaterialTheme.neon
    Row(
        modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .selectableGroup()
            .background(colors.surfaceVariant, RoundedCornerShape(Dimens.x2))
            .padding(Dimens.x1_2),
        horizontalArrangement = Arrangement.spacedBy(Dimens.x1_2),
    ) {
        labels.forEachIndexed { index, label ->
            val active = selected == index
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(Dimens.x1_5))
                    .then(if (active) Modifier.background(MaterialTheme.transactionSurface) else Modifier)
                    .then(tag(index)?.let { Modifier.testTagAsId(it) } ?: Modifier)
                    .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { onSelect(index) }
                    .padding(horizontal = Dimens.x1, vertical = Dimens.x1_2),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.customTypography.textSBold,
                    color = if (active) colors.redText else colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                caption(index)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.customTypography.textXSBold,
                        color = colors.redText,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
