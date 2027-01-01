package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dagger.hilt.android.scopes.ActivityRetainedScoped
import java.math.BigDecimal
import javax.inject.Inject
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkChoice
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendNetworks
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSend
import jp.co.soramitsu.feature_assets_api.presentation.OtherNetworkSends
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Lends the wallet home's sends ([CardsHubViewModel], which keeps every rule of them) to the Send
 * screen. The home is under that screen whenever the home opened it; without a home there is no
 * other network to send on, and the screen is SORA2's alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@ActivityRetainedScoped
class NexusSends @Inject constructor() : OtherNetworkSends {

    private val home = MutableStateFlow<CardsHubViewModel?>(null)

    fun attach(hub: CardsHubViewModel) {
        home.value = hub
    }

    fun detach(hub: CardsHubViewModel) {
        home.compareAndSet(hub, null)
    }

    override val networks: Flow<List<WalletNetworkChoice>> =
        home.flatMapLatest { it?.sendNetworks ?: flowOf(emptyList()) }

    override val current: Flow<OtherNetworkSend?> = home
        .flatMapLatest { it?.nexusSend ?: flowOf(NexusSendUiState()) }
        .map { it.forSendScreen() }
        .distinctUntilChanged()

    override fun choices(): List<WalletNetworkChoice> =
        home.value?.networkChoices(WalletNetworkAction.SEND).orEmpty()

    override fun open(network: WalletNetworkId, recipient: String?, amount: BigDecimal?): Boolean {
        val hub = home.value ?: return false
        val balance = hub.nexusRow(network) ?: return false
        hub.openNexusSend(balance, onSendScreen = true)
        if (hub.nexusSend.value.forSendScreen()?.network != network) return false
        amount?.forNexus(network)?.let(hub::setNexusAmount)
        recipient?.let(hub.nexusRecipient::paste)
        return true
    }

    override fun back() {
        home.value?.nexusSendBack()
    }

    override fun close() {
        home.value?.closeNexusSend()
    }

    override fun leave() {
        home.value?.leaveSendScreen()
    }

    override fun beginScan(): Boolean = home.value?.beginNexusRecipientScan() == true

    override fun finishScan(value: String?, cameraPermissionDenied: Boolean) {
        home.value?.finishNexusRecipientScan(value, cameraPermissionDenied)
    }

    @Composable
    override fun Page(
        scrollState: ScrollState,
        networks: SendNetworks?,
        onNetwork: (WalletNetworkId) -> Unit,
        onSwitchNetwork: (network: WalletNetworkId, recipient: String) -> Unit,
        onScan: () -> Unit,
    ) {
        val hub by home.collectAsState()
        hub?.let { current ->
            NexusSendPage(
                hub = current,
                scrollState = scrollState,
                onScanRecipient = onScan,
                // The form stays under the wallet's options: what was entered is there on return.
                onRecovery = current::onBackupBannerClick,
                networks = networks,
                onNetwork = onNetwork,
                onSwitchNetwork = onSwitchNetwork,
            )
        }
    }
}

/** What the Send screen has to know of this send; null when it is not shown there. */
internal fun NexusSendUiState.forSendScreen(): OtherNetworkSend? {
    val network = network?.networkId?.takeIf { visible && onSendScreen } ?: return null
    return OtherNetworkSend(
        network = network,
        step = when (step()) {
            NexusSendStep.FORM -> OtherNetworkSend.Step.FORM
            NexusSendStep.REVIEW -> OtherNetworkSend.Step.REVIEW
            NexusSendStep.STATUS, NexusSendStep.OUTCOME -> OtherNetworkSend.Step.RESULT
        },
        amount = amount.toBigDecimalOrNull(),
        busy = preparing || submitting,
    )
}

/**
 * An amount taken over from another network's form, as this one's draft holds it. One with more
 * decimals than this network has is not taken over: the form would show other digits than it sends.
 */
private fun BigDecimal.forNexus(network: WalletNetworkId): String? {
    if (signum() <= 0) return null
    val exact = stripTrailingZeros()
    return exact.toPlainString().takeIf { exact.scale() <= xorInputScale(network) }
}
