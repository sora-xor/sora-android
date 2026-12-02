package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.feature_account_api.domain.interfaces.WalletRemovalListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Orders Room observations with explicit account deletions, including while the portfolio is closed. */
@Singleton
class PortfolioAccountCache @Inject constructor(
    private val store: PortfolioReadStore,
    private val preferences: PortfolioPreferences,
) : WalletRemovalListener {
    private val writer = Mutex()
    private val revision = MutableStateFlow(0L)
    internal val deletions = revision.asStateFlow()

    @Volatile
    private var walletEpochs = emptyMap<String, Long>()

    internal fun isCurrentWallet(id: String, epoch: Long): Boolean = walletEpochs[id] == epoch

    private suspend fun retainBalances(ids: Set<String>): Long {
        val generation = store.retain(ids)
        if (ids != walletEpochs.keys) {
            walletEpochs = ids.associateWith { walletEpochs[it] ?: generation }
        }
        return generation
    }

    internal suspend fun observeRoster(ids: Set<String>, expectedRevision: Long, publish: (Long, Map<String, Long>) -> Unit) =
        writer.withLock {
            // A query started before a deletion must obtain a fresh Room result.
            if (expectedRevision != revision.value) return@withLock
            val generation = retainBalances(ids)
            publish(generation, walletEpochs)
            preferences.retainWallets(ids, generation)
        }

    override suspend fun walletsRemoved(remainingWalletIds: Set<String>) = writer.withLock {
        retainBalances(remainingWalletIds)
        preferences.invalidateWriters(remainingWalletIds)
        revision.value = revision.value + 1
    }
}
