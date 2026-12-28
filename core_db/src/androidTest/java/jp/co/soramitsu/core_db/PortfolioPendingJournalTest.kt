package jp.co.soramitsu.core_db

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.PendingNetworkTransactionLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PortfolioPendingJournalTest {
    @Test
    fun boundedReadPreservesRecoveryEvidenceUntilOverflowAndReturnsToFullVisibility() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.walletIdentityDao()
            val sql = db.openHelper.writableDatabase
            val wallet = "fixture-wallet"
            val other = "other-wallet"
            for (id in listOf(wallet, other)) {
                sql.execSQL("insert into accounts(substrateAddress, accountName) values(?,?)", arrayOf(id, id))
                dao.insertWallet(WalletIdentityLocal(id, id, "MNEMONIC", "VERIFIED", 1))
            }
            suspend fun portfolio() = dao.observePortfolioPendingTransactions(wallet).first()
            assertTrue(portfolio().isEmpty())

            val limit = WalletIdentityDao.MAX_PORTFOLIO_PENDING_TRANSACTIONS
            val prefix = TairaTestnetContract.PENDING_JOURNAL_PREFIX
            val signed = PendingNetworkTransactionLocal(
                localId = prefix + "signed", walletId = wallet, networkId = "taira",
                chainId = TairaTestnetContract.CHAIN_ID, transactionHash = null,
                assetId = TairaTestnetContract.XOR_ASSET_DEFINITION_ID, amount = "1", recipient = "recipient",
                state = "SIGNED", submissionIsAmbiguous = false, createdAt = 1, updatedAt = 1,
            )
            val finalized = signed.copy(localId = prefix + "final", state = "FINALIZED")
            val stale = listOf(
                finalized.copy(localId = "old-deployment"),
                finalized.copy(localId = prefix + "unbound", chainId = null),
                finalized.copy(localId = prefix + "wrong-chain", chainId = "other-chain", state = "REJECTED"),
            )
            val active = List(limit - stale.size) { index ->
                val timestamp = 1L + index % 13
                signed.copy(
                    localId = prefix + "active-" + index,
                    transactionHash = (index + 1).toString(16).padStart(64, '0'),
                    createdAt = timestamp,
                    updatedAt = timestamp,
                )
            }
            db.withTransaction {
                dao.insertPendingTransactionInternal(finalized)
                dao.insertPendingTransactionInternal(finalized.copy(localId = prefix + "rejected", state = "REJECTED"))
                dao.insertPendingTransactionInternal(signed.copy(localId = prefix + "other", walletId = other))
                for (row in stale + active) dao.insertPendingTransactionInternal(row)
            }
            val atLimit = portfolio()
            assertEquals(limit, atLimit.size)
            assertEquals((stale + active).toSet(), atLimit.toSet())
            assertEquals(dao.observePendingTransactions(wallet).first(), atLimit)
            assertTrue(atLimit.zipWithNext().all { (a, b) -> a.createdAt >= b.createdAt })

            for (i in 1..7) {
                dao.insertPendingTransactionInternal(signed.copy(localId = "overflow-" + i))
                assertEquals(limit + 1, portfolio().size)
            }
            assertEquals(limit + 7, dao.observePendingTransactions(wallet).first().size)
            assertEquals(listOf(other), dao.observePortfolioPendingTransactions(other).first().map { it.walletId })
            sql.execSQL("delete from pendingNetworkTransactions where walletId = ? and localId like 'overflow-%'", arrayOf(wallet))
            assertEquals(atLimit, portfolio())
        } finally {
            db.close()
        }
    }
}
