package jp.co.soramitsu.feature_account_impl.data.repository

import jp.co.soramitsu.common.data.WalletPreferenceIntegrity
import jp.co.soramitsu.core_db.WalletDeletionIntegrity
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import jp.co.soramitsu.core_db.model.WalletDeletionOperationLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal
import org.junit.Assert.assertEquals
import org.junit.Test

class WalletDeletionJournalCompatibilityTest {
    private val accounts = listOf(SoraAccountLocal("B", "Current"), SoraAccountLocal("A", "貯蓄"))
    private val identities = listOf(
        WalletIdentityLocal("A", "貯蓄", "watch", "ready", 1),
        WalletIdentityLocal("B", "Current", "fixture", "ready", 2),
    )
    private val networks = listOf(
        NetworkAccountLocal("B", "base", "pk-b", "addr-b", "//1", 2, true),
        NetworkAccountLocal("A", "base", "pk-a", "addr-a", "//0", 1, false),
    )

    @Test
    fun `v1 fingerprints match the journal across preference database and request validation`() {
        val preferences = WalletPreferenceIntegrity.hash(
            mapOf("prefs_seedA" to "synthetic 🍃", "cur_account_address" to "B"),
            mapOf("wallet.watchOnly.B" to true),
        )
        assertEquals("972bd418ecca68c63d342d662d1289924521d3f7609fb02ba9a3c268dbf55225", preferences)
        val snapshot = WalletDeletionIntegrity.snapshotHash(
            accounts + SoraAccountLocal(" ", "upgrade placeholder"), identities, networks, "B", "SINGLE", setOf("A"),
        )
        assertEquals("d07b8218279ae66370f4e53b0f62766f6d446858f64922ccab2e5946b7ad46d0", snapshot)
        val request = WalletDeletionOperationLocal(
            operationId = "op-1", activeSlot = 1, formatVersion = 1, scope = "SINGLE", phase = "CONFIRMED",
            expectedWalletCount = 2, targetCount = 1, selectedBefore = "B", selectedAfter = "B",
            beforeSnapshotHash = snapshot, afterSnapshotHash = "a".repeat(64),
            beforePreferencesHash = preferences, afterPreferencesHash = "b".repeat(64), requestDigest = "",
            removeLegacyUnsuffixed = false, requestedAt = 42L, updatedAt = 50L, failureCode = null,
        )
        assertEquals("51118f2dc90ae806651da0d2d265c08efc61a6ad79804d13781bb38e889927ca",
            WalletDeletionIntegrity.requestDigest(request, setOf("A")))
    }

    @Test
    fun `validation detects ownership and duplicate errors in unordered rows`() {
        fun reason(
            wallets: List<SoraAccountLocal> = accounts,
            owners: List<WalletIdentityLocal> = identities,
            rows: List<NetworkAccountLocal> = networks,
            selected: String = "A",
        ) = runCatching { WalletDeletionIntegrity.snapshotHash(wallets, owners, rows, selected, "SINGLE", setOf("A")) }
            .exceptionOrNull()?.message
        assertEquals("WALLET_DELETION_ACCOUNT_DUPLICATE", reason(wallets = accounts + accounts.last()))
        assertEquals("WALLET_DELETION_IDENTITY_SET_MISMATCH", reason(owners = listOf(identities.last(), identities.last())))
        for (absent in listOf("0", "AA", "C")) {
            assertEquals("WALLET_DELETION_NETWORK_OWNER_MISMATCH", reason(rows = networks + networks.first().copy(walletId = absent)))
        }
        assertEquals("WALLET_DELETION_NETWORK_DUPLICATE", reason(rows = networks + networks.first()))
        assertEquals("WALLET_DELETION_SELECTION_MISMATCH", reason(selected = "C"))
    }
}
