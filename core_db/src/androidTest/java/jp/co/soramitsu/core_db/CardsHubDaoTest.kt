package jp.co.soramitsu.core_db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.core_db.model.CardHubLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardsHubDaoTest {
    @Test fun localCardChangesOnlyAffectTheRequestedWalletAndCard() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.cardsHubDao()
            fun cards(address: String) = listOf(
                CardHubLocal("assets", address, true, 0, false),
                CardHubLocal("pools", address, true, 1, false),
            )
            for (address in listOf("first", "second")) {
                db.accountDao().insertSoraAccount(SoraAccountLocal(address, address))
                dao.insert(cards(address))
            }
            dao.updateCardVisibility("first", "pools", false)
            dao.updateCardCollapsed("second", "assets", true)
            dao.updateCardCollapsed("missing", "pools", true)
            val first = cards("first")
            val second = cards("second")
            assertEquals(listOf(first[0], first[1].copy(visibility = false)), dao.getCardsHub("first").first())
            assertEquals(listOf(second[0].copy(collapsed = true), second[1]), dao.getCardsHub("second").first())
        } finally {
            db.close()
        }
    }
}
