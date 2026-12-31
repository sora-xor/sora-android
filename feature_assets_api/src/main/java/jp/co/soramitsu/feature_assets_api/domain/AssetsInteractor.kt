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

package jp.co.soramitsu.feature_assets_api.domain

import java.math.BigDecimal
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common_wallet.data.XorAssetBalance
import kotlinx.coroutines.flow.Flow

interface AssetsInteractor {

    suspend fun calcTransactionFee(
        to: String,
        token: Token,
        amount: BigDecimal,
        expectedWalletId: String,
    ): BigDecimal?

    suspend fun isNotEnoughXorLeftAfterTransaction(
        networkFeeInXor: BigDecimal,
        xorChange: BigDecimal? = null,
    ): Boolean

    suspend fun getAccountName(): String

    suspend fun getAssetOrThrow(assetId: String): Asset

    suspend fun getCurSoraAccount(): SoraAccount

    suspend fun getPublicKeyHex(withPrefix: Boolean = false): String

    suspend fun getWhitelistAssets(): List<Asset>

    /** Settings keeps the same account for its initial read and subsequent edits. */
    suspend fun getWhitelistAssets(account: SoraAccount): List<Asset>

    /**
     * The selected account's XOR balance. A balance that is shown is read with every part
     * ([forDisplay]); a caller that only checks what can be spent (a fee) passes false and keeps
     * the tolerance for the parts it does not use (the referral bond, the reserved balance).
     */
    suspend fun getXorBalance(precision: Int, forDisplay: Boolean = true): XorAssetBalance

    fun flowCurSoraAccount(): Flow<SoraAccount>

    suspend fun isWhitelistedToken(tokenId: String): Boolean

    suspend fun getTokensList(): List<Token>

    suspend fun observeTransfer(
        to: String,
        token: Token,
        amount: BigDecimal,
        fee: BigDecimal,
        expectedWalletId: String,
        /** True only after the user confirmed sending the same transfer again while one waits. */
        confirmedDuplicate: Boolean = false,
    ): TransactionOutcome

    fun subscribeAssetOfCurAccount(tokenId: String): Flow<Asset?>

    /**
     * Observes one asset for an explicitly bound account. Presentation that combines an address
     * with a balance must use this overload so an account switch cannot transiently pair the old
     * address with the newly selected account's asset stream.
     */
    fun subscribeAssetOfAccount(soraAccount: SoraAccount, tokenId: String): Flow<Asset?>

    fun subscribeAssetsActiveOfCurAccount(): Flow<List<Asset>>

    fun subscribeAssetsFavoriteOfAccount(soraAccount: SoraAccount): Flow<List<Asset>>

    fun subscribeAssetsVisibleOfCurAccount(): Flow<List<Asset>>

    fun subscribeAssetsOfAccount(account: SoraAccount, includeHidden: Boolean): Flow<List<Asset>>

    fun subscribeAssetsNotListedOfAccount(account: SoraAccount): Flow<List<Asset>>

    /** See [jp.co.soramitsu.feature_assets_api.data.AssetsRepository.subscribeAssetsNotListed]. */
    fun subscribeAssetsNotListedOfCurAccount(): Flow<List<Asset>>

    suspend fun toggleVisibilityOfToken(tokenId: String, visibility: Boolean)

    suspend fun toggleVisibilityOfToken(tokenId: String, visibility: Boolean, account: SoraAccount)

    suspend fun tokenFavoriteOff(assetIds: List<String>)

    suspend fun tokenFavoriteOff(assetIds: List<String>, account: SoraAccount)

    suspend fun tokenFavoriteOn(assetIds: List<String>)

    suspend fun tokenFavoriteOn(assetIds: List<String>, account: SoraAccount)

    suspend fun transfer(to: String, token: Token, amount: BigDecimal): Result<String>

    suspend fun updateAssetPositions(assetPositions: Map<String, Int>)

    suspend fun updateAssetPositions(assetPositions: Map<String, Int>, account: SoraAccount)

    suspend fun updateWhitelistBalances()

    /**
     * [updateWhitelistBalances] for [address], as long as it is still the selected wallet. A
     * wallet that was left or removed meanwhile is not read, nor are its rows made again, and
     * the answer is false: whatever was to follow the read for that wallet is not done either.
     */
    suspend fun updateWhitelistBalances(address: String): Boolean

    /**
     * Waits for the token list walk and reads [address]'s balances once more when the walk
     * changed the list after [updateWhitelistBalances] read them, as long as it is still the
     * selected wallet. False when it is not (before the walk or after it): nothing was read.
     */
    suspend fun updateWhitelistBalancesAfterTokenListWalk(address: String): Boolean

    suspend fun updateBalanceVisibleAssets()

    /** Refresh only if [account] is still selected. */
    suspend fun updateBalanceVisibleAssets(account: SoraAccount)

    suspend fun fetchBalance(
        address: String,
        ids: List<String>,
        precision: Int = OptionsProvider.defaultScale,
    ): List<BigDecimal>
}
