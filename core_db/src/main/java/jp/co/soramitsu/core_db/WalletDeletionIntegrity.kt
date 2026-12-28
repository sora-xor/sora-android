package jp.co.soramitsu.core_db

import jp.co.soramitsu.common.data.WalletJournalDigest
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import jp.co.soramitsu.core_db.model.WalletDeletionOperationLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal

/**
 * Length-prefixed canonical hashes used to reject stale or corrupted wallet-deletion requests.
 * Inputs contain public wallet metadata only.
 */
object WalletDeletionIntegrity {
    private val HASH = Regex("^[0-9a-f]{64}$")
    private const val MAX_WALLET_ID_LENGTH = 256

    fun snapshotHash(
        accounts: List<SoraAccountLocal>,
        identities: List<WalletIdentityLocal>,
        networkAccounts: List<NetworkAccountLocal>,
        selectedWalletId: String,
        scope: String,
        targetWalletIds: Set<String>,
    ): String {
        // Upgrade placeholders without valid addresses stay in the database, outside the journal.
        val wallets = accounts.filter { isWalletId(it.substrateAddress) }.sortedBy { it.substrateAddress }
        val owners = identities.filter { isWalletId(it.walletId) }.sortedBy { it.walletId }
        val networks = networkAccounts.filter { isWalletId(it.walletId) }
            .sortedWith(compareBy(NetworkAccountLocal::walletId, NetworkAccountLocal::networkId))

        check((1 until wallets.size).none { wallets[it - 1].substrateAddress == wallets[it].substrateAddress }) {
            "WALLET_DELETION_ACCOUNT_DUPLICATE"
        }
        check(owners.size == wallets.size && owners.indices.all { owners[it].walletId == wallets[it].substrateAddress }) {
            "WALLET_DELETION_IDENTITY_SET_MISMATCH"
        }
        // Both lists already have to be ordered for the digest. Walk each wallet ID at most once.
        var walletIndex = 0
        for (network in networks) {
            while (walletIndex < wallets.size && wallets[walletIndex].substrateAddress < network.walletId) walletIndex++
            check(wallets.getOrNull(walletIndex)?.substrateAddress == network.walletId) {
                "WALLET_DELETION_NETWORK_OWNER_MISMATCH"
            }
        }
        check((1 until networks.size).none {
            val previous = networks[it - 1]
            val current = networks[it]
            previous.walletId == current.walletId && previous.networkId == current.networkId
        }) { "WALLET_DELETION_NETWORK_DUPLICATE" }
        check(selectedWalletId.isEmpty() || wallets.any { it.substrateAddress == selectedWalletId }) {
            "WALLET_DELETION_SELECTION_MISMATCH"
        }

        return WalletJournalDigest.hash {
            field("wallet-deletion-snapshot-v1")
            field(scope)
            field(selectedWalletId)
            field(targetWalletIds.size.toString())
            targetWalletIds.sorted().forEach { target ->
                field("target")
                field(target)
            }
            wallets.forEach { account ->
                field("account")
                field(account.substrateAddress)
                field(account.accountName)
            }
            owners.forEach { identity ->
                field("identity")
                field(identity.walletId)
                field(identity.displayName)
                field(identity.secretSource)
                field(identity.migrationState)
                field(identity.derivationVersion.toString())
            }
            networks.forEach { account ->
                field("network")
                field(account.walletId)
                field(account.networkId)
                field(account.publicKey)
                field(account.address)
                field(account.derivationPath)
                field(account.derivationVersion.toString())
                field(if (account.enabled) "1" else "0")
            }
        }
    }

    fun requestDigest(
        operation: WalletDeletionOperationLocal,
        targetWalletIds: Set<String>,
    ): String = WalletJournalDigest.hash {
        field("wallet-deletion-request-v1")
        field(operation.operationId)
        field(operation.activeSlot.toString())
        field(operation.formatVersion.toString())
        field(operation.scope)
        field(operation.expectedWalletCount.toString())
        field(operation.targetCount.toString())
        field(operation.selectedBefore)
        field(operation.selectedAfter)
        field(operation.beforeSnapshotHash)
        field(operation.afterSnapshotHash)
        field(operation.beforePreferencesHash)
        field(operation.afterPreferencesHash)
        field(if (operation.removeLegacyUnsuffixed) "1" else "0")
        field(operation.requestedAt.toString())
        targetWalletIds.sorted().forEach { target ->
            field("target")
            field(target)
        }
    }

    fun isSha256(value: String): Boolean = HASH.matches(value)

    private fun isWalletId(walletId: String): Boolean =
        walletId.isNotBlank() && walletId.length <= MAX_WALLET_ID_LENGTH
}
