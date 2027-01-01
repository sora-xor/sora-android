/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.core_db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.core_db.dao.AssetDao
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.core_db.model.AssetLocal
import jp.co.soramitsu.core_db.model.FiatTokenPriceLocal
import jp.co.soramitsu.core_db.model.SoraAccountLocal
import jp.co.soramitsu.core_db.model.TokenBalanceMetadata
import jp.co.soramitsu.core_db.model.TokenLocal
import jp.co.soramitsu.test_data.TestTokens
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.math.BigDecimal
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@ExperimentalCoroutinesApi
@RunWith(AndroidJUnit4::class)
class AssetDaoTests {

    private lateinit var db: AppDatabase
    private lateinit var dao: AssetDao

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Before
    fun createDb() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        dao = db.assetDao()
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun tokenMetadataIncludesOnlyRequestedRowsThatExist() = runTest {
        val xor = map(TestTokens.xorToken).copy(whitelistName = "Community")
        val other = map(TestTokens.valToken).copy(whitelistName = "", precision = 0)
        dao.insertTokenList(listOf(xor, other, map(TestTokens.pswapToken)))

        val rows = dao.getTokenBalanceMetadataByIds(listOf(other.id, "missing", xor.id, other.id))
        assertEquals(
            setOf(TokenBalanceMetadata(xor.id, xor.precision, "Community"), TokenBalanceMetadata(other.id, 0, "")),
            rows.toSet(),
        )
    }

    @Test
    fun testdap() = runTest {
        insertFiat()
        val list = dao.getAssetsWhitelist("address", "usd", whitelist)
        assertEquals(3, list.size)
    }

    /**
     * A token Polkaswap's blacklist hides is stored under the empty list name. The Send and
     * Receive pickers and the home read the active and visible lists, which leave it out even when
     * its row is visible; the full asset list finds it under the empty name.
     */
    @Test
    fun aBlacklistedTokenIsLeftOutOfTheActiveAndVisibleListsButFoundUnderTheEmptyName() = runTest {
        db.accountDao().insertSoraAccount(SoraAccountLocal("address", "Test account"))
        dao.insertTokenList(
            listOf(
                map(TestTokens.xorToken).copy(whitelistName = AssetHolder.DEFAULT_WHITE_LIST_NAME),
                map(TestTokens.valToken).copy(whitelistName = ""),
            )
        )
        dao.insertAssets(
            listOf(TestTokens.xorToken.id, TestTokens.valToken.id).mapIndexed { index, id ->
                AssetLocal(
                    tokenId = id, accountAddress = "address", displayAsset = true, position = index,
                    free = BigDecimal.ZERO, reserved = BigDecimal.ONE, miscFrozen = BigDecimal.ZERO,
                    feeFrozen = BigDecimal.ZERO, bonded = BigDecimal.ZERO, redeemable = BigDecimal.ZERO,
                    unbonding = BigDecimal.ZERO, visibility = true,
                )
            }
        )
        val xorOnly = listOf(TestTokens.xorToken.id)
        assertEquals(xorOnly, dao.getAssetsActive("address", "usd").map { it.token.id })
        assertEquals(xorOnly, dao.subscribeAssetsActive("address", "usd").first().map { it.token.id })
        assertEquals(xorOnly, dao.subscribeAssetsVisible("address", "usd").first().map { it.token.id })
        assertEquals(
            listOf(TestTokens.valToken.id),
            dao.subscribeAssetsOfWhitelist("address", "usd", "").first().map { it.token.id },
        )
    }

    /** A refresh writes amounts only; what the person arranged stays, and missing rows are added. */
    @Test
    fun savedBalancesKeepOrderFavouriteAndVisibility() = runTest {
        db.accountDao().insertSoraAccount(SoraAccountLocal("address", "Test account"))
        dao.insertTokenList(listOf(map(TestTokens.xorToken), map(TestTokens.valToken)))
        fun row(id: String, position: Int, amount: String, shown: Boolean) = AssetLocal(
            tokenId = id, accountAddress = "address", displayAsset = shown, position = position,
            free = BigDecimal(amount), reserved = BigDecimal(amount), miscFrozen = BigDecimal.ZERO,
            feeFrozen = BigDecimal.ZERO, bonded = BigDecimal.ZERO, redeemable = BigDecimal.ZERO,
            unbonding = BigDecimal(amount), visibility = shown,
        )
        val xor = TestTokens.xorToken.id
        val other = TestTokens.valToken.id
        dao.insertAssets(listOf(row(xor, 5, "1", shown = false)))

        dao.saveBalances(listOf(row(xor, 1, "2", shown = true), row(other, 2, "3", shown = true)))

        assertEquals(row(xor, 5, "2", shown = false), dao.getAssetWithToken("address", xor, "usd")?.assetLocal)
        assertEquals(row(other, 2, "3", shown = true), dao.getAssetWithToken("address", other, "usd")?.assetLocal)
        dao.insertMissingAssets(listOf(row(xor, 1, "9", shown = true)))
        assertEquals(row(xor, 5, "2", shown = false), dao.getAssetWithToken("address", xor, "usd")?.assetLocal)
    }

    private suspend fun insertFiat() {
//        dao.insertFiatLocal(
//            FiatCurrencyLocal(
//                isoCode = "usd",
//                currencyName = "dollar",
//                currencySign = "$",
//                selected = true,
//            )
//        )
        dao.insertTokenList(
            listOf(
                map(TestTokens.xorToken),
                map(TestTokens.valToken),
                map(TestTokens.pswapToken),
            )
        )
        dao.insertFiatPrice(
            listOf(
                FiatTokenPriceLocal(
                    tokenIdFiat = TestTokens.xorToken.id,
                    "usd",
                    fiatPrice = 1.0,
                    fiatPriceTime = 123L,
                    fiatPricePrevH = 1.2,
                    fiatPricePrevHTime = 122L,
                    fiatPricePrevD = 1.1,
                    fiatPricePrevDTime = 120L,
                    fiatChange = 0.12,
                ),
                FiatTokenPriceLocal(
                    tokenIdFiat = TestTokens.valToken.id,
                    "usd",
                    fiatPrice = 1.0,
                    fiatPriceTime = 123L,
                    fiatPricePrevH = 1.2,
                    fiatPricePrevHTime = 122L,
                    fiatPricePrevD = 1.1,
                    fiatPricePrevDTime = 120L,
                    fiatChange = 0.12,
                ),
                FiatTokenPriceLocal(
                    tokenIdFiat = TestTokens.pswapToken.id,
                    "usd",
                    fiatPrice = 1.0,
                    fiatPriceTime = 123L,
                    fiatPricePrevH = 1.2,
                    fiatPricePrevHTime = 122L,
                    fiatPricePrevD = 1.1,
                    fiatPricePrevDTime = 120L,
                    fiatChange = 0.12,
                ),
            )
        )
    }

    private val whitelist = "whitelist"

    private fun map(t: Token): TokenLocal {
        return TokenLocal(
            id = t.id,
            name = t.name,
            symbol = t.symbol,
            precision = t.precision,
            isMintable = false,
            whitelistName = whitelist,
            isHidable = t.isHidable,
        )
    }
}
