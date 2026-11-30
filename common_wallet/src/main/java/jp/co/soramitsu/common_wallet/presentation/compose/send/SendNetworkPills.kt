package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.lit.litPad
import jp.co.soramitsu.ui_core.lit.litWell
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * Which network the form sends on, with the app's own segments: a track let into the page and the
 * chosen network raised out of it. The testnet says so on its pill.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SendNetworkPills(
    networks: SendNetworks,
    enabled: Boolean,
    onNetwork: (WalletNetworkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val n = MaterialTheme.neon
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .selectableGroup()
            .litWell(radius = 16.dp, depth = 2.dp)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        networks.pills.forEach { pill ->
            val active = pill.id == networks.selected
            FlowRow(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = 48.dp)
                    .testTagAsId("SendNetwork${pill.id.wireId}")
                    .then(
                        if (active) {
                            Modifier.litPad(radius = 12.dp, elevation = 6.dp).border(2.dp, n.cyan, RoundedCornerShape(12.dp))
                        } else {
                            Modifier
                        }
                    )
                    .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { onNetwork(pill.id) }
                    .padding(horizontal = Dimens.x1, vertical = Dimens.x1),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = pill.name,
                    style = MaterialTheme.customTypography.textSBold,
                    color = if (active) n.textPrimary else n.textSecondary,
                    maxLines = 1,
                )
                if (pill.testnet) {
                    Text(
                        text = stringResource(R.string.network_tag_testnet),
                        style = MaterialTheme.customTypography.textXSBold,
                        color = n.redText,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
