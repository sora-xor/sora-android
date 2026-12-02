package jp.co.soramitsu.feature_assets_impl.presentation

import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientActions

/** A Send form whose recipient does nothing: for tests about everything else on it. */
internal object NoRecipientActions : SendRecipientActions {
    override fun onEdit(text: String) = Unit
    override fun onPaste(text: String) = Unit
    override fun onScan() = Unit
    override fun onLeave() = Unit
    override fun onPick(address: String) = Unit
    override fun onClear() = Unit
    override fun onCopy(address: String) = Unit
    override fun onSwitchNetwork(network: WalletNetworkId, text: String) = Unit
}
