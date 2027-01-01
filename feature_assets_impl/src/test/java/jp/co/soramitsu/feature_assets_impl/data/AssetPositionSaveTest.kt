package jp.co.soramitsu.feature_assets_impl.data

import androidx.room.withTransaction
import io.mockk.coEvery
import io.mockk.coVerifySequence
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.AssetDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class AssetPositionSaveTest {
    private val account = SoraAccount("wallet", "Test")
    private val dao = mockk<AssetDao>(relaxUnitFun = true)
    private val db = mockk<AppDatabase>()
    private lateinit var repository: AssetsRepositoryImpl

    @Before
    fun setUp() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        coEvery { db.withTransaction(any<suspend () -> Unit>()) } coAnswers {
            secondArg<suspend () -> Unit>().invoke()
        }
        every { db.assetDao() } returns dao
        // Keep the startup catalog refresh out of these saves.
        val scope = CoroutineScope(Job()).also { it.cancel() }
        val manager = mockk<CoroutineManager>()
        every { manager.applicationScope } returns scope
        repository = AssetsRepositoryImpl(db, mockk(), mockk(), mockk(), mockk(), manager, mockk())
    }

    @After
    fun tearDown() = unmockkStatic("androidx.room.RoomDatabaseKt")

    @Test
    fun adjacentMoveOnlyWritesChangedRowsInSnapshotOrder() = runTest {
        coEvery { dao.getAssetPositions("wallet") } returns mapOf("a" to 0, "b" to 1, "c" to 2, "other" to 3)

        repository.updateAssetPositions(linkedMapOf("a" to 0, "c" to 1, "b" to 2, "missing" to 3), account)

        coVerifySequence {
            dao.getAssetPositions("wallet")
            dao.updateAssetPosition("c", 1, "wallet")
            dao.updateAssetPosition("b", 2, "wallet")
        }
    }

    @Test
    fun retryReadsStorageAgainAndSkipsAnAlreadyCommittedSnapshot() = runTest {
        val order = mapOf("a" to 0, "b" to 1)
        coEvery { dao.getAssetPositions("wallet") } returnsMany listOf(order, mapOf("a" to 0, "b" to 5), order)

        repeat(3) { repository.updateAssetPositions(order, account) }

        coVerifySequence {
            dao.getAssetPositions("wallet")
            dao.getAssetPositions("wallet")
            dao.updateAssetPosition("b", 1, "wallet")
            dao.getAssetPositions("wallet")
        }
    }

    @Test
    fun failedWritePropagatesAndTheFullOrderCanBeRetried() = runTest {
        val order = mapOf("b" to 0, "a" to 1)
        coEvery { dao.getAssetPositions("wallet") } returns mapOf("a" to 0, "b" to 1)
        val failure = IllegalStateException("save failed")
        every { dao.updateAssetPosition("a", 1, "wallet") } throws failure andThen Unit

        assertSame(failure, runCatching { repository.updateAssetPositions(order, account) }.exceptionOrNull())
        repository.updateAssetPositions(order, account)

        coVerifySequence {
            repeat(2) {
                dao.getAssetPositions("wallet")
                dao.updateAssetPosition("b", 0, "wallet")
                dao.updateAssetPosition("a", 1, "wallet")
            }
        }
    }
}
