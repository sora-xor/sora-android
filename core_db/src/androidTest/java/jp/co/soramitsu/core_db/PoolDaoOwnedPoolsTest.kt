package jp.co.soramitsu.core_db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import jp.co.soramitsu.core_db.model.BasicPoolLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import jp.co.soramitsu.core_db.model.UserPoolLocal
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** An account's row in a pool lives only as long as the pool's own row, which is why owned pools are kept. */
@RunWith(AndroidJUnit4::class)
class PoolDaoOwnedPoolsTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        AppDatabase::class.java,
    ).build()
    private val dao = db.poolDao()

    @After fun close() = db.close()

    private fun pool(base: String, target: String, reserve: Int = 1) =
        BasicPoolLocal(base, target, BigDecimal(reserve), BigDecimal.ONE, BigDecimal.ONE, "")

    private fun owned(base: String, target: String, address: String) =
        UserPoolLocal(base, target, address, BigDecimal.TEN, favorite = true, sortOrder = 3)

    private suspend fun pools(address: String) =
        dao.getPoolsList(address).map { it.userPoolLocal.userTokenIdBase to it.userPoolLocal.userTokenIdTarget }

    @Test fun ownedPoolsAreFoundOnceForAllTheAccountsAndSurviveARefresh() = runBlocking {
        listOf("first", "second").forEach { db.accountDao().insertSoraAccount(SoraAccountLocal(it, it)) }
        dao.insertBasicPools(listOf(pool("kusd", "a"), pool("vxor", "a"), pool("xor", "a"), pool("xor", "b")))
        dao.insertUserPools(listOf(owned("kusd", "a", "first"), owned("vxor", "a", "first"), owned("kusd", "a", "second")))

        assertEquals(
            setOf("kusd" to "a", "vxor" to "a"),
            dao.getOwnedBasicPools().also { assertEquals(2, it.size) }.map { it.tokenIdBase to it.tokenIdTarget }.toSet(),
        )

        // A refresh writes the pools anew, with other reserves, and deletes the ones nobody owns.
        dao.insertBasicPools(listOf(pool("kusd", "a", reserve = 9), pool("xor", "a", reserve = 9)))
        dao.deleteBasicPools(listOf(pool("xor", "b")))
        assertEquals(listOf("kusd" to "a", "vxor" to "a"), pools("first").sortedBy { it.first })
        assertEquals(listOf("kusd" to "a"), pools("second"))
        val kept = dao.getPoolsList("second").single()
        assertEquals(true to 3, kept.userPoolLocal.favorite to kept.userPoolLocal.sortOrder)
        assertEquals(0, BigDecimal(9).compareTo(kept.basicPoolLocal.reserveBase))
    }

    @Test fun deletingAPoolTakesTheAccountsRowWithIt() = runBlocking {
        db.accountDao().insertSoraAccount(SoraAccountLocal("first", "first"))
        dao.insertBasicPools(listOf(pool("kusd", "a")))
        dao.insertUserPools(listOf(owned("kusd", "a", "first")))
        dao.deleteBasicPools(listOf(pool("kusd", "a")))
        assertEquals(emptyList<Pair<String, String>>(), pools("first"))
    }
}
