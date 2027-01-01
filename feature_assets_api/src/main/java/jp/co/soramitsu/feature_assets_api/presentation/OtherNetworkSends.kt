package jp.co.soramitsu.feature_assets_api.presentation

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import java.math.BigDecimal
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworks
import kotlinx.coroutines.flow.Flow

/**
 * Send on the networks other than SORA2, for the Send screen: with its pill on one of them the
 * screen shows that network's form, review and result in its own place. The send itself stays
 * where it has always been (the wallet home's view model), with every check it makes there.
 */
interface OtherNetworkSends {

    /** Where the selected wallet can send, main network first, as it becomes known. */
    val networks: Flow<List<WalletNetworkChoice>>

    /** The send the Send screen shows; null when there is none any more. */
    val current: Flow<OtherNetworkSend?>

    /** [networks] as they are now. */
    fun choices(): List<WalletNetworkChoice>

    /**
     * Opens [network]'s form for the Send screen, with what was already entered. [recipient] is
     * read as if it had been pasted there. False when that network cannot be opened now.
     */
    fun open(network: WalletNetworkId, recipient: String? = null, amount: BigDecimal? = null): Boolean

    /** The review goes back to its form; the form and the result close. */
    fun back()

    /** Closes the form. A transfer that is on its way is never closed. */
    fun close()

    /** The Send screen is gone; what it showed goes on without it. */
    fun leave()

    fun beginScan(): Boolean

    fun finishScan(value: String?, cameraPermissionDenied: Boolean)

    /** The form, the review or the result, whichever the send is at. */
    @Composable
    fun Page(
        scrollState: ScrollState,
        networks: SendNetworks?,
        onNetwork: (WalletNetworkId) -> Unit,
        onSwitchNetwork: (network: WalletNetworkId, recipient: String) -> Unit,
        onScan: () -> Unit,
    )
}

/** A send of another network, as far as the Send screen has to know it. */
data class OtherNetworkSend(
    val network: WalletNetworkId,
    val step: Step,
    /** The amount entered, as its form has it. */
    val amount: BigDecimal?,
    /** The exact fee is read, or the transfer is sent. */
    val busy: Boolean,
) {
    enum class Step { FORM, REVIEW, RESULT }
}
