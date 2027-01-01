package jp.co.soramitsu.feature_blockexplorer_impl.data

import javax.inject.Inject
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletRemovalListener
import jp.co.soramitsu.feature_blockexplorer_api.data.PiValidatedHistoryCache
import jp.co.soramitsu.feature_blockexplorer_api.data.PolkaswapIndexerClient
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionDetailsStore
import kotlinx.coroutines.CancellationException

/**
 * Deletes the transaction details and the saved history of removed accounts. All three are
 * descriptions the network can give again, and none of them ever stops a removal: a removal with
 * an unfinished transaction is refused before it begins, and what cannot be deleted now is
 * deleted with the next removal or by its age.
 */
class ActivityRemovalListener @Inject constructor(
    private val submissionDetails: Sora2SubmissionDetailsStore,
    private val validatedHistory: PiValidatedHistoryCache,
    private val indexer: PolkaswapIndexerClient,
) : WalletRemovalListener {
    override suspend fun walletsRemoved(remainingWalletIds: Set<String>) {
        bestEffort { submissionDetails.retainWallets(remainingWalletIds) }
        bestEffort { validatedHistory.retainAccounts(remainingWalletIds) }
        bestEffort { indexer.retainAccounts(remainingWalletIds) }
    }

    private suspend fun bestEffort(delete: suspend () -> Unit) {
        try {
            delete()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }
}
