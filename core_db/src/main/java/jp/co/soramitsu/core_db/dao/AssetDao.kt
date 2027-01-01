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

package jp.co.soramitsu.core_db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.MapColumn
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.core_db.model.AssetAmountsLocal
import jp.co.soramitsu.core_db.model.AssetLocal
import jp.co.soramitsu.core_db.model.AssetTokenWithFiatLocal
import jp.co.soramitsu.core_db.model.FiatTokenPriceLocal
import jp.co.soramitsu.core_db.model.TokenBalanceMetadata
import jp.co.soramitsu.core_db.model.TokenLocal
import jp.co.soramitsu.core_db.model.TokenWithFiatLocal
import kotlinx.coroutines.flow.Flow

@Dao
interface AssetDao {

    companion object {

        private const val joinFiatCurrency = """
            select * from fiatTokenPrices where fiatTokenPrices.currencyId=:isoCode
        """

        private const val joinFiatToken = """
            select * from tokens left join ($joinFiatCurrency) fiats on tokens.id = fiats.tokenIdFiat
        """

        private const val QUERY_ASSET_TOKEN_FAVORITE = """
            select * from assets inner join ($joinFiatToken) tokensfiats on assets.tokenId=tokensfiats.id 
            where assets.accountAddress=:address and tokensfiats.whitelistName=:whitelist 
            and (assets.displayAsset = 1 or tokensfiats.isHidable = 0) order by assets.position
        """

        private const val QUERY_ASSET_TOKEN_VISIBLE = """
            select * from assets inner join ($joinFiatToken) tokensfiats on assets.tokenId=tokensfiats.id 
            where assets.accountAddress=:address and tokensfiats.whitelistName=:whitelist 
            and (assets.visibility=1 or tokensfiats.isHidable = 0) order by assets.position
        """

        private const val QUERY_ASSET_TOKEN_ACTIVE = """
            select * from assets inner join ($joinFiatToken) tokensfiats on assets.tokenId=tokensfiats.id 
            where assets.accountAddress=:address and tokensfiats.whitelistName=:whitelist 
            and ((assets.visibility=1 or assets.displayAsset=1 or tokensfiats.isHidable = 0) or (tokensfiats.id in (select tokenIdTarget from allpools)) or (tokensfiats.id in (select tokenId from poolBaseTokens))) order by assets.position
        """
    }

    @Query("DELETE FROM assets")
    suspend fun clearTable()

    /** Every whitelisted asset row this account has, whatever its visibility or favourite state. */
    @Query(
        """
        select * from assets inner join ($joinFiatToken) tokensfiats on assets.tokenId=tokensfiats.id 
        where assets.accountAddress=:address and tokensfiats.whitelistName=:whitelist order by assets.position
    """
    )
    fun subscribeAssetsOfWhitelist(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): Flow<List<AssetTokenWithFiatLocal>>

    @Query(QUERY_ASSET_TOKEN_FAVORITE)
    fun subscribeAssetsFavorite(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): Flow<List<AssetTokenWithFiatLocal>>

    @Query(QUERY_ASSET_TOKEN_FAVORITE)
    suspend fun getAssetsFavorite(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): List<AssetTokenWithFiatLocal>

    @Query(QUERY_ASSET_TOKEN_VISIBLE)
    suspend fun getAssetsVisible(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): List<AssetTokenWithFiatLocal>

    @Query(QUERY_ASSET_TOKEN_ACTIVE)
    suspend fun getAssetsActive(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): List<AssetTokenWithFiatLocal>

    @Query(QUERY_ASSET_TOKEN_VISIBLE)
    fun subscribeAssetsVisible(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): Flow<List<AssetTokenWithFiatLocal>>

    @Query(QUERY_ASSET_TOKEN_ACTIVE)
    fun subscribeAssetsActive(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): Flow<List<AssetTokenWithFiatLocal>>

    @Query(
        """
        select * from assets inner join ($joinFiatToken) tokensfiats on assets.tokenId=tokensfiats.id 
        where assets.accountAddress=:address and tokensfiats.id=:tokenId order by assets.position
    """
    )
    fun subscribeAsset(
        address: String,
        tokenId: String,
        isoCode: String,
    ): Flow<AssetTokenWithFiatLocal?>

    @Query("select precision from tokens where tokens.id = :tokenId")
    suspend fun getPrecisionOfToken(tokenId: String): Int?

    @Query("select whitelistName from tokens where tokens.id = :tokenId")
    suspend fun getWhitelistOfToken(tokenId: String): String?

    @Query(
        """
        select * from ($joinFiatToken) tokensfiats left join assets on assets.tokenId=tokensfiats.id and assets.accountAddress=:address 
        where tokensfiats.whitelistName=:whitelist order by assets.position
    """
    )
    suspend fun getAssetsWhitelist(
        address: String,
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME
    ): List<AssetTokenWithFiatLocal>

    @Query(
        """
        select exists(
            select 1 from assets inner join tokens on assets.tokenId = tokens.id
            where assets.accountAddress = :address and tokens.whitelistName = :whitelist
        )
        """
    )
    suspend fun hasWhitelistedAssets(
        address: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME,
    ): Boolean

    @Query(
        """
        select * from ($joinFiatToken) tokensfiats left join assets on assets.tokenId=tokensfiats.id  and assets.accountAddress=:address
        where tokensfiats.id = :assetId order by assets.position
    """
    )
    suspend fun getAssetWithToken(
        address: String,
        assetId: String,
        isoCode: String,
    ): AssetTokenWithFiatLocal?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssets(assets: List<AssetLocal>)

    /** Adds the rows that are missing; a stored row stays as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissingAssets(assets: List<AssetLocal>)

    @Update(entity = AssetLocal::class)
    suspend fun updateAssetAmounts(amounts: List<AssetAmountsLocal>)

    /**
     * Saves balances that were read for [assets]. The network answers seconds after the rows were
     * read, so only the amounts of a stored row are written: an order, a favourite or a visibility
     * the person changed meanwhile stays.
     */
    @Transaction
    suspend fun saveBalances(assets: List<AssetLocal>) {
        insertMissingAssets(assets)
        updateAssetAmounts(assets.map(::AssetAmountsLocal))
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTokenList(tokens: List<TokenLocal>)

    @Update
    suspend fun updateTokenList(tokens: List<TokenLocal>)

    @Query("select * from tokens")
    suspend fun getTokenLocals(): List<TokenLocal>

    @Query("select * from tokens where id=:tokenId")
    suspend fun getTokenLocal(tokenId: String): TokenLocal

    @Query("select id, precision, whitelistName from tokens")
    suspend fun getTokenBalanceMetadata(): List<TokenBalanceMetadata>

    @Query("select id, precision, whitelistName from tokens where id in (:ids)")
    suspend fun getTokenBalanceMetadataByIds(ids: List<String>): List<TokenBalanceMetadata>

    @Query(
        """
        $joinFiatToken where tokens.id in (:ids)        
    """
    )
    suspend fun getTokensByList(ids: List<String>, isoCode: String): List<TokenWithFiatLocal>

    @Query(
        """
        $joinFiatToken where tokens.id=:tokenId
    """
    )
    suspend fun getToken(
        tokenId: String,
        isoCode: String,
    ): TokenWithFiatLocal

    @Query(
        """
        $joinFiatToken        
    """
    )
    suspend fun getTokensWithFiatOfCurrency(isoCode: String): List<TokenWithFiatLocal>

    @Query(
        """
        $joinFiatToken where tokens.whitelistName=:whitelist order by tokens.symbol
    """
    )
    suspend fun getTokensOfWhitelist(
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME,
    ): List<TokenWithFiatLocal>

    @Query(
        """
        $joinFiatToken where tokens.whitelistName=:whitelist order by tokens.symbol
    """
    )
    fun subscribeTokens(
        isoCode: String,
        whitelist: String = AssetHolder.DEFAULT_WHITE_LIST_NAME,
    ): Flow<List<TokenWithFiatLocal>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTokenListIgnore(tokens: List<TokenLocal>)

    @Query("UPDATE assets SET displayAsset = 0 WHERE tokenId in (:assetIds) and accountAddress = :address")
    suspend fun hideAssets(assetIds: List<String>, address: String)

    @Query("UPDATE assets SET displayAsset = 1 WHERE tokenId in (:assetIds) and accountAddress = :address")
    suspend fun displayAssets(assetIds: List<String>, address: String)

    @Query("SELECT tokenId, position FROM assets WHERE accountAddress = :address")
    suspend fun getAssetPositions(address: String): Map<@MapColumn(columnName = "tokenId") String, @MapColumn(columnName = "position") Int>

    @Query("UPDATE assets SET position = :position WHERE tokenId = :assetId and accountAddress = :address")
    fun updateAssetPosition(assetId: String, position: Int, address: String)

    @Query("update assets set visibility = :visibility where tokenId = :tokenId and accountAddress = :address")
    suspend fun toggleVisibilityOfToken(tokenId: String, visibility: Boolean, address: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFiatPrice(prices: List<FiatTokenPriceLocal>)

    @Query("select * from fiatTokenPrices where currencyId=:isoCode")
    suspend fun getFiatTokenPriceLocal(isoCode: String): List<FiatTokenPriceLocal>

    /** Tokens that no longer have a price must not keep an old one. At most 900 [priced] ids. */
    @Query("delete from fiatTokenPrices where currencyId=:isoCode and tokenIdFiat not in (:priced)")
    suspend fun deleteFiatPricesExcept(isoCode: String, priced: List<String>)

    /** When the newest price in this currency was read, in seconds; null when there is none. */
    @Query("select max(fiatPriceTime) from fiatTokenPrices where currencyId=:isoCode")
    fun subscribeNewestFiatPriceTime(isoCode: String): Flow<Long?>

    @Query("update fiatTokenPrices set fiatPrice=:fiat, fiatPriceTime=:time where tokenIdFiat=:tokenId and currencyId=:isoCode")
    suspend fun updateFiatValueOfToken(tokenId: String, isoCode: String, fiat: Double, time: Long)
}
