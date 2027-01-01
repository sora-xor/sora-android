package jp.co.soramitsu.feature_account_api.domain.interfaces

/**
 * Receives the complete surviving roster while the deletion journal holds the wallet mutation lock.
 * Implementations must support replay and must avoid reacquiring that lock.
 */
fun interface WalletRemovalListener {
    suspend fun walletsRemoved(remainingWalletIds: Set<String>)
}
