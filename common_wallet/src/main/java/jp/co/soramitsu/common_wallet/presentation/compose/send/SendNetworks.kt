package jp.co.soramitsu.common_wallet.presentation.compose.send

import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.nexus.WalletNetworkTag

/** The pills on top of the Send form: where the wallet can send, and where the form sends now. */
data class SendNetworks(val pills: List<SendNetworkPill>, val selected: WalletNetworkId)

data class SendNetworkPill(
    val id: WalletNetworkId,
    val name: String,
    val testnet: Boolean,
)

object SendNetworkRules {
    /**
     * The networks the pills offer, main network first. A network that has not launched has
     * nothing to send; one whose balance is being read, or could not be, keeps its pill and says
     * so in its form. With one network there is nothing to choose, so nothing is offered.
     */
    fun offered(choices: List<WalletNetworkChoice>): List<WalletNetworkChoice> =
        choices.filter { it.network.isLive }.takeIf { it.size > 1 }.orEmpty()

    /**
     * Where the form starts: the main network, unless its XOR is known to be none and another
     * network the wallet can send on now has some.
     */
    fun start(choices: List<WalletNetworkChoice>): WalletNetworkId {
        val offered = offered(choices)
        val main = offered.firstOrNull() ?: return WalletNetworkId.SORA2
        if (main.balance?.toBigDecimalOrNull()?.signum() != 0) return main.id
        return offered.drop(1).firstOrNull { it.isAvailable && it.hasXor() }?.id ?: main.id
    }

    fun pills(choices: List<WalletNetworkChoice>, selected: WalletNetworkId): SendNetworks? =
        offered(choices).takeIf { it.isNotEmpty() }?.let { offered ->
            SendNetworks(
                pills = offered.map { SendNetworkPill(it.id, it.network.name, it.tag == WalletNetworkTag.TESTNET) },
                selected = selected,
            )
        }

    private fun WalletNetworkChoice.hasXor() = (balance?.toBigDecimalOrNull()?.signum() ?: 0) > 0
}
