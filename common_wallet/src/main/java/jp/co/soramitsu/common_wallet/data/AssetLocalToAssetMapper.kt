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

package jp.co.soramitsu.common_wallet.data

import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.domain.WhitelistTokensManager
import jp.co.soramitsu.common_wallet.domain.BalanceWrapper
import jp.co.soramitsu.core_db.model.AssetLocal
import jp.co.soramitsu.core_db.model.AssetTokenWithFiatLocal
import jp.co.soramitsu.core_db.model.FiatTokenPriceLocal
import jp.co.soramitsu.core_db.model.TokenFiatLocal
import jp.co.soramitsu.core_db.model.TokenLocal
import jp.co.soramitsu.core_db.model.TokenWithFiatLocal
import jp.co.soramitsu.feature_blockexplorer_api.data.SoraConfigManager
import jp.co.soramitsu.feature_blockexplorer_api.data.models.SoraCurrency

@Singleton
class AssetLocalToAssetMapper @Inject constructor(
    private val whitelistTokensManager: WhitelistTokensManager,
    private val soraConfigManager: SoraConfigManager,
) {

    suspend fun map(token: TokenFiatLocal): Token =
        mapToken(token.token, token.fiat, soraConfigManager.getSelectedCurrency())

    @Throws(IllegalArgumentException::class)
    suspend fun mapNullable(asset: AssetTokenWithFiatLocal?): Asset? {
        if (asset == null) return null
        return map(asset)
    }

    @Throws(IllegalArgumentException::class)
    suspend fun map(asset: AssetTokenWithFiatLocal): Asset? =
        asset.assetLocal?.let { map(asset, soraConfigManager.getSelectedCurrency(), it) }

    fun map(
        asset: AssetTokenWithFiatLocal,
        currency: SoraCurrency,
        assetLocal: AssetLocal? = asset.assetLocal,
    ): Asset? {
        if (assetLocal == null || assetLocal.tokenId != asset.token.id) return null
        return Asset(
            token = mapToken(asset.token, asset.price, currency),
            balance = BalanceWrapper.mapLocalBalance(assetLocal),
            position = assetLocal.position,
            favorite = assetLocal.displayAsset,
            visibility = assetLocal.visibility,
        )
    }

    suspend fun map(tokenLocal: TokenWithFiatLocal): Token =
        map(tokenLocal, soraConfigManager.getSelectedCurrency())

    fun map(tokenLocal: TokenWithFiatLocal, currency: SoraCurrency): Token =
        mapToken(tokenLocal.token, tokenLocal.price, currency)

    private fun mapToken(token: TokenLocal, price: FiatTokenPriceLocal?, currency: SoraCurrency): Token {
        // A Room relation can join by token ID alone. Only label quotes in the requested currency.
        val quote = price?.takeIf {
            it.tokenIdFiat == token.id && it.currencyId == currency.code && it.fiatPrice.isFinite() && it.fiatPrice >= 0
        }
        return Token(
            id = token.id,
            name = AssetHolder.displayName(token.id, token.name),
            symbol = AssetHolder.displaySymbol(token.id, token.symbol),
            precision = token.precision,
            isHidable = token.isHidable,
            iconFile = whitelistTokensManager.getTokenIconUri(token.id),
            fiatPrice = quote?.fiatPrice,
            fiatPriceChange = quote?.fiatChange?.takeIf(Double::isFinite),
            fiatSymbol = currency.sign,
        )
    }
}
