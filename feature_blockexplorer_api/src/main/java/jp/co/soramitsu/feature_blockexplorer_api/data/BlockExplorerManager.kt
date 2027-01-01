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
import jp.co.soramitsu.core_db.model.TokenWithFiatLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

    // Pool screens can read while a refresh runs. Publish only a complete, read-only snapshot.
    @Volatile
    private var poolApyPercent: Map<String, Double?> = emptyMap()

    private val mutexFiat = Mutex()

    fun getTempApy(id: String): Double? = poolApyPercent[id]

    suspend fun getTokensLiquidity(tokenIds: List<String>): List<Pair<String, Double>> =
        mutexFiat.withLock { getAssetsInfoInternal(tokenIds) }

    private suspend fun getAssetsInfoInternal(tokenIds: List<String>): List<Pair<String, Double>> {
        if (tokenIds.isEmpty()) return emptyList()
        return runCatching {
            val selected = soraConfigManager.getSelectedCurrency()
            // The indexer requires distinct IDs. Only request tokens we can value.
            val priced = db.assetDao().getFiatTokenPriceLocal(selected.code)
                .mapNotNullTo(HashSet()) { row -> row.tokenIdFiat.takeIf { row.fiatPrice.isFinite() && row.fiatPrice > 0 } }
            val requested = tokenIds.filterTo(linkedSetOf(), priced::contains)
            if (requested.isEmpty()) return emptyList()
            val quotes = polkaswapIndexerClient.getAssetQuotes(requested.toList())
            if (quotes.items.isEmpty()) return emptyList()

            // Read price and precision together after the request. Reusing an earlier price
            // when writing the day change could restore a removed or superseded quote.
            val tokens = tokenRows(requested, selected.code)
            val yesterdayHour = yesterday()
            val resultList = mutableListOf<Pair<String, Double>>()
            val fiats = mutableListOf<FiatTokenPriceLocal>()

            quotes.items.forEach { assetInfo ->
                val row = tokens[assetInfo.id] ?: return@forEach
                val dbValue = row.price?.takeIf { it.fiatPrice.isFinite() && it.fiatPrice > 0 } ?: return@forEach
                // A cached market page can predate the stored quote. Leave the change intact.
                // Identical changes also need no write or invalidation of every balance query.
                val change = assetInfo.priceChangeDay?.takeIf(Double::isFinite)?.div(100.0)
                if (!quotes.hasCachedPage && change != dbValue.fiatChange) {
                    fiats += dbValue.copy(fiatChange = change, fiatPricePrevHTime = yesterdayHour)
                }

                val supply = assetInfo.liquidity?.toBigIntegerOrNull()?.takeIf { it.signum() >= 0 }?.let {
                    mapBalance(it, row.token.precision)
                } ?: return@forEach
                val liquidity = supply.times(BigDecimal.valueOf(dbValue.fiatPrice)).toDouble()
                    .takeIf(Double::isFinite) ?: return@forEach

                resultList += assetInfo.id to liquidity
            }

            currentCoroutineContext().ensureActive()
            if (fiats.isNotEmpty()) db.assetDao().insertFiatPrice(fiats)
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
                // Room already holds the last prices and the time we actually read them.
                // Replaying an offline answer must neither advance that time nor prune newer rows.
                val quotes = polkaswapIndexerClient.getFiatQuotes()
                if (quotes.hasCachedPage) return
                updateFiatPrices(
                    fiatData = quotes.items.map {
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
            val next = buildMap<String, Double?>(response.size) {
                for (pool in response) {
                    if (pool.id !in this) {
                        put(pool.id, pool.value?.toDoubleNan()?.times(100)?.takeIf(Double::isFinite))
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            poolApyPercent = next
        }.onFailure {
            if (it is CancellationException) throw it
        }
    }

    private suspend fun tokenRows(ids: Set<String>, currencyCode: String): Map<String, TokenWithFiatLocal> {
        val rows = HashMap<String, TokenWithFiatLocal>(ids.size)
        for (batch in ids.chunked(MAX_PRICES_PER_QUERY)) {
            currentCoroutineContext().ensureActive()
            for (row in db.assetDao().getTokensByList(batch, currencyCode)) {
                rows[row.token.id] = row
            }
        }
        return rows
    }

    private suspend fun updateFiatPrices(fiatData: List<FiatInfo>) = mutexFiat.withLock {
        // The indexer supplies USD prices; a selected display currency does not convert them.
        val currencyCode = "USD"
        // The indexer's 0 means "no price", not "worth nothing".
        val quotes = fiatData.filter { it.priceUsd != null && it.priceUsd > 0 }
        if (quotes.isEmpty()) return@withLock
        val tokens = tokenRows(quotes.mapTo(linkedSetOf(), FiatInfo::id), currencyCode)
        val now = nowInSecond()
        val prices = quotes.mapNotNull { quote ->
            val row = tokens[quote.id] ?: return@mapNotNull null
            val price = quote.priceUsd ?: return@mapNotNull null
            val change = quote.changeDayPercent?.takeIf(Double::isFinite)?.div(100.0)
            row.price?.copy(fiatPrice = price, fiatPriceTime = now, fiatChange = change)
                ?: FiatTokenPriceLocal(quote.id, currencyCode, price, now, 0.0, 0, 0.0, 0, change)
        }
        currentCoroutineContext().ensureActive()
        if (prices.isEmpty()) return@withLock
        db.assetDao().insertFiatPrice(prices)
        // The answer names every token that has a price. A price from an earlier answer would
        // otherwise stand among today's as if it were one of them.
        val priced = fiatData.filter { it.priceUsd != 0.0 && (it.priceUsd != null || it.unreadable) }
            .map(FiatInfo::id)
        if (priced.size <= MAX_PRICES_PER_QUERY) {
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
        const val MAX_PRICES_PER_QUERY = 900
    }
}
