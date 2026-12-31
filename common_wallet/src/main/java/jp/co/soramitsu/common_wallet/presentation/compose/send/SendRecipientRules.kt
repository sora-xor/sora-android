package jp.co.soramitsu.common_wallet.presentation.compose.send

import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.WalletNetworkId

/** What a text in the Send form's recipient field is, for the network the form sends on. */
sealed interface SendRecipientCheck {
    data object Empty : SendRecipientCheck

    /** A full address of the form's network, as it takes it now: the recipient at once, with nothing more to tap. */
    data class Recipient(val address: String) : SendRecipientCheck

    /** The address this very send would come from. */
    data object OwnAddress : SendRecipientCheck

    /**
     * An address of another of the wallet's networks. [text] is what was entered, for that
     * network's form to read once the person switches to it.
     */
    data class OtherNetwork(val network: WalletNetworkId, val text: String) : SendRecipientCheck

    /** A SORA2 payment request (its QR code's text): it names the recipient, a token and maybe an amount. */
    data class PaymentRequest(val text: String) : SendRecipientCheck

    data object NotAnAddress : SendRecipientCheck
}

/**
 * The one judge of a recipient on every network. It only says what a text is; the exact address
 * checks of a review ([isAddress] here is the same check) are made again when it is prepared.
 *
 * @param ownAddress the selected wallet's address on [network]: never a recipient.
 * @param others the wallet's other networks, whose addresses are named instead of "not valid".
 */
class SendRecipientRules(
    val network: WalletNetworkId,
    val ownAddress: String?,
    val others: List<WalletNetworkId> = emptyList(),
    private val isAddress: (WalletNetworkId, String) -> Boolean,
) {
    fun check(entered: String): SendRecipientCheck {
        // A Taira address saved or printed before 2026-12-11 names an account by a text the network no longer
        // takes. The same account's current address stands in for it, and is what the form and review show.
        val text = IrohaAddressCodec.current(entered.trim())
        return when {
            text.isEmpty() -> SendRecipientCheck.Empty
            text == ownAddress -> SendRecipientCheck.OwnAddress
            isAddress(network, text) -> SendRecipientCheck.Recipient(text)
            network == WalletNetworkId.SORA2 && text.startsWith(REQUEST_PREFIX) ->
                SendRecipientCheck.PaymentRequest(text)
            else -> others.firstOrNull { it != network && isAddress(it, addressFor(it, text)) }
                ?.let { SendRecipientCheck.OtherNetwork(it, text) }
                ?: SendRecipientCheck.NotAnAddress
        }
    }

    /** The people a wallet can be offered on this network: never itself, never another network's. */
    fun offers(row: SendRecipientRow): Boolean =
        row.address != ownAddress && isAddress(network, row.address)

    /** SORA2's own QR code is a payment request, so its address is read out of it. */
    private fun addressFor(other: WalletNetworkId, text: String): String =
        if (other == WalletNetworkId.SORA2 && text.startsWith(REQUEST_PREFIX)) {
            text.removePrefix(REQUEST_PREFIX).substringBefore(REQUEST_DELIMITER)
        } else {
            text
        }

    private companion object {
        const val REQUEST_DELIMITER = ":"
        val REQUEST_PREFIX = OptionsProvider.substrate + REQUEST_DELIMITER
    }
}
