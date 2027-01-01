package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.TransferTabs

@Composable
internal fun SendNetworkPills(
    networks: SendNetworks,
    enabled: Boolean,
    onNetwork: (WalletNetworkId) -> Unit,
    modifier: Modifier = Modifier,
) {
    TransferTabs(
        labels = networks.pills.map { it.name },
        selected = networks.pills.indexOfFirst { it.id == networks.selected },
        onSelect = { onNetwork(networks.pills[it].id) },
        caption = { if (networks.pills[it].testnet) stringResource(R.string.network_tag_testnet) else null },
        tag = { "SendNetwork${networks.pills[it].id.wireId}" },
        enabled = enabled,
        modifier = modifier,
    )
}
