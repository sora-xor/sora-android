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

package jp.co.soramitsu.feature_blockexplorer_impl.domain

import java.util.Date
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.date.DateTimeFormatter
import jp.co.soramitsu.common.util.DateTimeUtils
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.domain.HistoryState
import jp.co.soramitsu.feature_blockexplorer_api.domain.TransactionHistoryHandler
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionMappers
import jp.co.soramitsu.feature_blockexplorer_api.stats.ActivityStats
import jp.co.soramitsu.feature_blockexplorer_impl.data.canonicalTransactionHashOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class TransactionHistoryHandlerImpl @Inject constructor(
    private val assetsRepository: AssetsRepository,
    private val transactionMappers: TransactionMappers,
    private val transactionHistoryRepository: TransactionHistoryRepository,
    private val resourceManager: ResourceManager,
    private val userRepository: UserRepository,
    private val dateTimeFormatter: DateTimeFormatter,
    private val coroutineManager: CoroutineManager,
) : TransactionHistoryHandler {

    init {
        userRepository.flowCurSoraAccount()
            .drop(1)
            .catch { }
            .onEach {
                transactionHistoryRepository.onSoraAccountChange()
            }
            .launchIn(coroutineManager.applicationScope)
    }

    private val historyEvents = mutableListOf<EventUiModel.EventTxUiModel>()
    /** What [historyEvents] were made of, by the same identity. */
    private val historyTransactions = HashMap<String, Transaction>()
    // Last successfully loaded page. Failed reads must leave their page available for retry.
    private var historyPage: Long = 0
    private var historyEndReached: Boolean = false
    private var historyWalletId: String? = null
    private var tokenIdFilter: String? = null
    private val _historyState = MutableStateFlow<HistoryState>(HistoryState.Loading)

    private val mutex = Mutex()

    override val historyState = _historyState.asStateFlow()

    override fun flowLocalTransactions(): Flow<Boolean> {
        return transactionHistoryRepository.state
    }

    override suspend fun onMoreHistoryEventsRequested() {
        withContext(coroutineManager.io) {
            if (!mutex.tryLock()) return@withContext
            try {
                readHistory(tokenIdFilter, refresh = false)
            } finally {
                mutex.unlock()
            }
        }
    }

    override suspend fun getCachedEvents(count: Int, filterTokenId: String?): List<EventUiModel> {
        val curAccount = userRepository.getCurSoraAccount()
        val txs = transactionHistoryRepository.getLastTransactions(
            curAccount,
            assetsRepository.tokensList(),
            count,
            filterTokenId,
        )
        val mapped = txs.map {
            transactionMappers.mapTransaction(it, curAccount.substrateAddress)
        }
        return mapped
    }

    override suspend fun refreshHistoryEvents(tokenId: String?) {
        withContext(coroutineManager.io) {
            // Account changes must wait for the current read, not silently drop the refresh
            // and leave the previous wallet's cached history on screen.
            mutex.withLock {
                readHistory(tokenId, refresh = true)
            }
        }
    }

    override suspend fun getTransaction(txHash: String): Transaction? {
        return withContext(coroutineManager.io) {
            transactionHistoryRepository.getTransaction(
                txHash,
                assetsRepository.tokensList(),
                userRepository.getCurSoraAccount()
            )
        }
    }

    override suspend fun checkWaitingTransaction(txHash: String) {
        withContext(coroutineManager.io) {
            transactionHistoryRepository.checkWaitingTransaction(
                walletId = userRepository.getCurSoraAccount().substrateAddress,
                txHash = txHash,
            )
        }
    }

    private fun resetHistory() {
        historyPage = 0
        historyEndReached = false
        historyEvents.clear()
        historyTransactions.clear()
    }

    /** The rows, page number and end marker all belong to one wallet and token filter. */
    private suspend fun readHistory(tokenId: String?, refresh: Boolean) {
        try {
            val account = userRepository.getCurSoraAccount()
            val sameSelection = historyWalletId == account.substrateAddress && tokenIdFilter == tokenId
            if (refresh || !sameSelection) {
                val previous = _historyState.value as? HistoryState.History
                _historyState.value = if (sameSelection && previous != null) {
                    previous.copy(pullToRefresh = true)
                } else HistoryState.Loading
                historyWalletId = account.substrateAddress
                tokenIdFilter = tokenId
                resetHistory()
            } else if (historyEndReached) return

            val result = try {
                loadEvents(account)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                buildHistoryList(hasError = true)
            }

            // Selection can change during the indexer read, before the next refresh takes the lock.
            if (userRepository.getCurSoraAccount().substrateAddress == historyWalletId) {
                _historyState.value = result
            } else {
                resetHistory()
                _historyState.value = HistoryState.Loading
            }
        } catch (cancelled: CancellationException) {
            if (refresh) {
                resetHistory()
                _historyState.value = HistoryState.Loading
            }
            throw cancelled
        } catch (_: Throwable) {
            // Failed to establish which wallet owns these rows.
            resetHistory()
            _historyState.value = HistoryState.Error
        }
    }

    /**
     * Loads the page after [historyPage], updates matching rows, and appends new rows.
     *
     * The indexer adapter re-reads pages 1..N on every "load more". When a new row for the
     * account is indexed between two loads, every older row shifts down by one, so page N starts
     * with rows the previous page already returned. The local overlay on page 1 can also list a
     * transaction that later appears in an indexed page. Appending those again would show the same
     * transaction twice and give the Activity list two items with one key, which crashes Compose.
     *
     * If a page brings no new rows (all shifted duplicates, or none matching the token filter),
     * the next page is read automatically a bounded number of times, so the list never waits on
     * a load-more that the scroll position cannot trigger again.
     */
    private suspend fun loadEvents(curAccount: SoraAccount): HistoryState {
        val tokens = assetsRepository.tokensList()
        val listed = HashMap<String, Int>()
        historyEvents.forEachIndexed { index, event ->
            listed[event.historyIdentity()] = index
        }
        var pagesWithoutNewRows = 0
        while (true) {
            val page = historyPage + 1
            val transactionsInfo = transactionHistoryRepository.getTransactionHistory(
                page,
                tokens,
                curAccount,
                tokenIdFilter,
            )
            val mappedRows = transactionsInfo.transactions
                .map { transactionMappers.mapTransaction(it, curAccount.substrateAddress) }
            transactionsInfo.transactions.forEach {
                historyTransactions[canonicalTransactionHashOrNull(it.base.txHash) ?: it.base.txHash] = it
            }
            var newRowCount = 0
            mappedRows.forEach { row ->
                val identity = row.historyIdentity()
                val existingIndex = listed[identity]
                if (existingIndex == null) {
                    listed[identity] = historyEvents.size
                    historyEvents.add(row)
                    newRowCount++
                } else {
                    // A retried/overlapping page may confirm a previously pending local row.
                    historyEvents[existingIndex] = row
                }
            }
            val hasError = !transactionsInfo.errorMessage.isNullOrEmpty()
            // An offline response may contain local rows and endReached=true. Keep those rows,
            // but retry the indexed page before advancing or declaring history exhausted.
            historyEndReached = !hasError && transactionsInfo.endReached
            if (!hasError) historyPage = page
            if (
                newRowCount > 0 ||
                historyEndReached ||
                hasError ||
                pagesWithoutNewRows >= MAX_EXTRA_PAGES_WITHOUT_NEW_ROWS
            ) {
                return buildHistoryList(hasError)
            }
            pagesWithoutNewRows++
        }
    }

    private fun EventUiModel.EventTxUiModel.historyIdentity(): String =
        canonicalTransactionHashOrNull(txHash) ?: txHash

    private fun buildHistoryList(hasError: Boolean): HistoryState {
        return if (historyEvents.isEmpty() && (hasError || historyEndReached)) {
            if (hasError) {
                HistoryState.Error
            } else {
                HistoryState.NoData
            }
        } else {
            HistoryState.History(
                endReached = historyEndReached,
                events = insertHistoryTimeSeparators(historyEvents),
                hasErrorLoadingNew = hasError,
                pullToRefresh = false,
                // Rows of this phone alone, before any page was read, are not the account's history.
                lastDays = if (tokenIdFilter != null || historyPage == 0L) null else {
                    ActivityStats.of(historyTransactions.values, historyEndReached, System.currentTimeMillis())
                },
            )
        }
    }

    private fun insertHistoryTimeSeparators(rows: List<EventUiModel>): List<EventUiModel> {
        // Rebuild headers from current timestamps without retaining them in the transaction cache.
        val events = rows.toMutableList()
        var i = events.lastIndex
        while (i >= 0) {
            val before = events[i]
            val after = events.getOrNull(i - 1)
            if (before is EventUiModel.EventTxUiModel && after is EventUiModel.EventTxUiModel?) {
                val dateString = dateTimeFormatter.dateToDayWithoutCurrentYear(
                    Date(before.timestamp),
                    resourceManager.getString(R.string.common_today),
                    resourceManager.getString(R.string.common_yesterday)
                )

                if (after != null && !DateTimeUtils.isSameDay(
                        before.timestamp,
                        after.timestamp
                    )
                ) {
                    events.add(
                        i,
                        EventUiModel.EventTimeSeparatorUiModel(dateString)
                    )
                }
                if (i == 0) {
                    events.add(
                        0,
                        EventUiModel.EventTimeSeparatorUiModel(dateString)
                    )
                }
            }
            i--
        }
        return events.toList()
    }

    private companion object {
        const val MAX_EXTRA_PAGES_WITHOUT_NEW_ROWS = 2
    }
}
