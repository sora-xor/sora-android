package jp.co.soramitsu.feature_wallet_impl.domain

import javax.inject.Inject
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRow
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import kotlinx.coroutines.CancellationException

class SendRecipientBookImpl @Inject constructor(
    private val userRepository: UserRepository,
    private val database: AppDatabase,
    private val transactionHistoryRepository: TransactionHistoryRepository,
    private val runtimeManager: RuntimeManager,
) : SendRecipientBook {

    override suspend fun suggestions(
        network: WalletNetworkId,
        walletId: String,
        sentTo: List<String>,
    ): List<SendRecipientRow> {
        // walletId is a SORA2 address even when the form uses the wallet's Nexus address.
        val addresses = if (network == WalletNetworkId.SORA2) {
            emptyMap()
        } else {
            orNone { database.walletIdentityDao().getAllNetworkAccounts() }
                .filter { it.networkId == network.wireId && it.enabled }
                .associate { it.walletId to it.address }
        }
        fun addressOf(id: String) = if (network == WalletNetworkId.SORA2) id else addresses[id]
        val self = addressOf(walletId)
        val own = orNone { userRepository.soraAccountsList() }.mapNotNull { account ->
            addressOf(account.substrateAddress)?.let { SendRecipientRow(it, account.nameOrNull()) }
        }
        val sent = if (network == WalletNetworkId.SORA2) {
            orNone { transactionHistoryRepository.getContacts(walletId, "").toList() }
        } else {
            sentTo
        }
        return (own + sent.map { SendRecipientRow(it) })
            .filter { it.address != self && isAddress(network, it.address) }
            .distinctBy { it.address }
    }

    /** A wallet without a name is its address, like everyone else in the list. */
    private fun SoraAccount.nameOrNull() = accountName.takeIf { it.isNotBlank() }

    /** Suggestions are a convenience: the form works without the part that could not be read. */
    private suspend fun <T> orNone(read: suspend () -> List<T>): List<T> = try {
        read()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        WalletDiagnostics.recordException(error)
        emptyList()
    }

    override fun isAddress(network: WalletNetworkId, text: String): Boolean =
        if (network == WalletNetworkId.SORA2) {
            runtimeManager.isAddressOk(text)
        } else {
            NexusNetworks.find(network)?.let { known ->
                // History can name accounts no wallet key can own. A transfer never goes to one.
                runCatching { IrohaAddressCodec.parseAccount(text, known) }.getOrNull()?.algorithm != null
            } ?: false
        }
}
