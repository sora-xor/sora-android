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

package jp.co.soramitsu.feature_blockexplorer_api.data

import androidx.room.withTransaction
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.common.domain.AppStateProvider
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.model.FiatTokenPriceLocal
import jp.co.soramitsu.core_db.model.ReferralLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun String.toDoubleNan(): Double? = this.toDoubleOrNull()?.let {
    it.takeIf(Double::isFinite)
}

@Singleton
class BlockExplorerManager @Inject constructor(
    private val polkaswapIndexerClient: PolkaswapIndexerClient,
    private val db: AppDatabase,
    private val appStateProvider: AppStateProvider,
    private val soraConfigManager: SoraConfigManager,
) {

    private val tempApy = mutableListOf<IndexerPoolApy>()

    private val mutexFiat = Mutex()

    fun getTempApy(id: String) = tempApy.find { it.id == id }?.value?.toDoubleNan()
        ?.times(100)?.takeIf(Double::isFinite)

    suspend fun getTokensLiquidity(tokenIds: List<String>): List<Pair<String, Double>> =
        mutexFiat.withLock { getAssetsInfoInternal(tokenIds) }

    private suspend fun getAssetsInfoInternal(tokenIds: List<String>): List<Pair<String, Double>> {
        return runCatching {
            val selected = soraConfigManager.getSelectedCurrency()
            val tokens = db.assetDao().getFiatTokenPriceLocal(selected.code)
            val yesterdayHour = yesterday()
            val resultList = mutableListOf<Pair<String, Double>>()
            val fiats = mutableListOf<FiatTokenPriceLocal>()

            // A token without a price has no liquidity in money either, so only the others are
            // asked for: one request instead of one for every hundred tokens of the catalog.
            val priced = tokens.filter { it.fiatPrice > 0 }.mapTo(HashSet()) { it.tokenIdFiat }
            polkaswapIndexerClient.getAssetsInfo(tokenIds.filter(priced::contains)).forEach { assetInfo ->
                val dbValue = tokens.find { it.tokenIdFiat == assetInfo.id }
                val priceChangeDay = assetInfo.priceChangeDay

                if (dbValue != null) {
                    fiats += dbValue.copy(
                        fiatChange = priceChangeDay?.takeIf(Double::isFinite)?.div(100.0),
                        fiatPricePrevHTime = yesterdayHour,
                    )
                }

                val precision = db.assetDao().getPrecisionOfToken(
                    tokenId = dbValue?.tokenIdFiat ?: return@forEach
                ) ?: return@forEach

                val supply = assetInfo.liquidity?.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 }?.let {
                    mapBalance(it, precision)
                } ?: return@forEach
                val price = dbValue.fiatPrice.takeIf { it.isFinite() && it >= 0 } ?: return@forEach
                val liquidity = supply.times(BigDecimal.valueOf(price)).toDouble()
                    .takeIf(Double::isFinite) ?: return@forEach

                resultList += assetInfo.id to liquidity
            }

            db.assetDao().insertFiatPrice(fiats)
            resultList
        }.getOrElse {
            if (it is CancellationException) throw it
            WalletDiagnostics.recordException(it)
            emptyList()
        }
    }

    suspend fun updatePoolsSbApy() {
        updateSbApyInternal()
    }

    suspend fun updateFiat() {
        if (appStateProvider.isForeground) {
            runCatching {
                updateFiatPrices(
                    fiatData = polkaswapIndexerClient.getFiat().map {
                        val price = it.priceUSD?.toDoubleNan()
                        FiatInfo(
                            id = it.id,
                            priceUsd = price,
                            changeDayPercent = it.priceChangeDay,
                            unreadable = it.priceUSD != null && price == null,
                        )
                    }
                )
            }.onFailure {
                if (it is CancellationException) throw it
            }
        }
    }

    suspend fun updateReferrerRewards(address: String) {
        runCatching {
            val rewards = polkaswapIndexerClient.getReferralRewards(address).map {
                ReferralLocal(it.referral, it.amount)
            }

            db.withTransaction {
                db.referralsDao().clearTable()
                db.referralsDao().insertReferrals(rewards)
            }
        }.onFailure {
            if (it is CancellationException) throw it
            WalletDiagnostics.recordException(it)
        }
    }

    private suspend fun updateSbApyInternal() {
        runCatching {
            val response = polkaswapIndexerClient.getPoolApys()
            tempApy.clear()
            tempApy.addAll(response)
        }.onFailure {
            if (it is CancellationException) throw it
        }
    }

    private suspend fun updateFiatPrices(fiatData: List<FiatInfo>) = mutexFiat.withLock {
        // The indexer supplies USD prices; a selected display currency does not convert them.
        val currencyCode = "USD"
        val tokens = db.assetDao().getTokensWithFiatOfCurrency(currencyCode)

        val prices = fiatData.mapNotNull { apy ->
            val dbValue = tokens.find { it.token.id == apy.id }
            // The indexer's 0 means "no price", not "worth nothing".
            val fiatPrice = apy.priceUsd?.takeIf { it.isFinite() && it > 0 }
            val change = apy.changeDayPercent?.takeIf(Double::isFinite)?.div(100.0)
            if (dbValue != null && fiatPrice != null) {
                val dbPrice = dbValue.price
                if (dbPrice != null) {
                    FiatTokenPriceLocal(
                        dbPrice.tokenIdFiat,
                        currencyCode,
                        fiatPrice,
                        nowInSecond(),
                        dbPrice.fiatPricePrevH,
                        dbPrice.fiatPricePrevHTime,
                        dbPrice.fiatPricePrevD,
                        dbPrice.fiatPricePrevDTime,
                        change,
                    )
                } else {
                    FiatTokenPriceLocal(
                        tokenIdFiat = dbValue.token.id,
                        currencyCode,
                        fiatPrice,
                        nowInSecond(),
                        0.0,
                        0,
                        0.0,
                        0,
                        change,
                    )
                }
            } else {
                null
            }
        }
        db.assetDao().insertFiatPrice(prices)
        // The answer names every token that has a price. A price from an earlier answer would
        // otherwise stand among today's as if it were one of them.
        val priced = fiatData.filter { it.priceUsd != 0.0 && (it.priceUsd != null || it.unreadable) }
            .map(FiatInfo::id)
        if (prices.isNotEmpty() && priced.size <= MAX_KEPT_PRICES) {
            db.assetDao().deleteFiatPricesExcept(currencyCode, priced)
        }
    }

    private fun nowInSecond() =
        TimeUnit.SECONDS.convert(System.currentTimeMillis(), TimeUnit.MILLISECONDS)

    private fun yesterday() =
        TimeUnit.SECONDS.convert(System.currentTimeMillis(), TimeUnit.MILLISECONDS) - 24 * 60 * 60

    private class FiatInfo(
        val id: String,
        val priceUsd: Double?,
        /** Percent: 12.5 is up by an eighth. */
        val changeDayPercent: Double?,
        /** The indexer gave a price that this app cannot read, so the last good one stands. */
        val unreadable: Boolean,
    )

    private companion object {
        /** SQLite takes at most 999 values in one statement on the oldest phones. */
        const val MAX_KEPT_PRICES = 900
    }
}
