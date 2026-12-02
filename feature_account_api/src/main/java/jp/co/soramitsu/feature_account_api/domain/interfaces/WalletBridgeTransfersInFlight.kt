package jp.co.soramitsu.feature_account_api.domain.interfaces

/**
 * The HASHI bridge keeps its transfers in its own files, outside the wallet's transaction
 * journal. An account must not be removed while one of its bridge transfers has a signed
 * transaction on its way (a SORA transfer whose result is unknown, an Ethereum transaction that
 * is not settled): like an unresolved transaction in the journal, it blocks the removal.
 */
fun interface WalletBridgeTransfersInFlight {
    /** How many bridge transfers of [walletIds] are in flight. Throws when that cannot be read. */
    suspend fun count(walletIds: Set<String>): Int
}
