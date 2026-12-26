package jp.co.soramitsu.feature_wallet_api.domain.interfaces

import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRow

/** Who the Send form offers as a recipient, and which texts are addresses. Read-only. */
interface SendRecipientBook {

    /**
     * This phone's other wallets on [network], with their names, then the addresses wallet
     * [walletId] has sent to on it, newest first. Never the wallet itself, and never somebody
     * who only sent to it: a look-alike address that sends dust must not become one tap away.
     *
     * @param sentTo where the wallet sent on SORA Nexus or Taira, from that network's own history;
     * SORA2's is read here.
     */
    suspend fun suggestions(
        network: WalletNetworkId,
        walletId: String,
        sentTo: List<String> = emptyList(),
    ): List<SendRecipientRow>

    /** [text] is a full address of [network], as its transfers take it. */
    fun isAddress(network: WalletNetworkId, text: String): Boolean
}
