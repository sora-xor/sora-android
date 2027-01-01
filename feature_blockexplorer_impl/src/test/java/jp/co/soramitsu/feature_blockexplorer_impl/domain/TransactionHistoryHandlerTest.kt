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

import io.mockk.coEvery
import io.mockk.mockk
import java.math.BigDecimal
import java.util.Calendar
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.androidfoundation.format.unsafeCast
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.androidfoundation.testing.test
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.date.DateTimeFormatter
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.resourses.LanguagesHolder
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_assets_api.data.AssetsRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.TransactionHistoryRepository
import jp.co.soramitsu.feature_blockexplorer_api.domain.HistoryState
import jp.co.soramitsu.feature_blockexplorer_api.domain.TransactionHistoryHandler
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.EventUiModel
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionBase
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionMappers
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionsInfo
import jp.co.soramitsu.feature_blockexplorer_impl.presentation.txhistory.TransactionMappersImpl
import jp.co.soramitsu.feature_blockexplorer_impl.testdata.TestTransactions
import jp.co.soramitsu.test_data.TestAccounts
import jp.co.soramitsu.test_data.TestTokens
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.junit.MockitoJUnitRunner
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class TransactionHistoryHandlerTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

//    @get:Rule
//    val mockkRule = MockKRule(this)

    @Mock
    private lateinit var assetsRepository: AssetsRepository

    @Mock
    private lateinit var transactionHistoryRepository: TransactionHistoryRepository

    @Mock
    private lateinit var resourceManager: ResourceManager

    @Mock
    private lateinit var userRepository: UserRepository

    @Mock
    private lateinit var language: LanguagesHolder

    @Mock
    private lateinit var coroutineManager: CoroutineManager

    @Mock
    private lateinit var dateTimeFormatter: DateTimeFormatter

    private val txMapper: TransactionMappers by lazy {
        TransactionMappersImpl(resourceManager, NumbersFormatter(), dateTimeFormatter)
    }

    private var mockedUri = DEFAULT_ICON_URI

    private val tokens = listOf(TestTokens.xorToken)
    private val txHash = TestTransactions.sendSuccessfulTx.base.txHash

    private val transactionsWithHeaders = listOf(
        EventUiModel.EventTimeSeparatorUiModel(title = "01 Feb 1970"),
        EventUiModel.EventTxUiModel.EventTransferOutUiModel(
            txHash,
            mockedUri,
            "cnRuoXdU9t5bv5EQAiXT2gQozAvrVawqZkT2AQS1Msr8T8ZZu",
            "11:58",
            1673918013,
            "10 VAL",
            "~0",
            TransactionStatus.COMMITTED,
        ),
        EventUiModel.EventTxUiModel.EventTransferOutUiModel(
            "txHash2",
            mockedUri,
            "cnRuoXdU9t5bv5EQAiXT2gQozAvrVawqZkT2AQS1Msr8T8ZZu",
            "13:38",
            1679918013,
            "1 VAL",
            "~0",
            TransactionStatus.REJECTED,
        )
    )

    private lateinit var transactionHistoryHandler: TransactionHistoryHandler

    @OptIn(ExperimentalStdlibApi::class)
    @Before
    fun setUp() = runTest {
//        mockkStatic(Uri::parse)
//        every { Uri.parse(any()) } returns mockedUri
//        mockkStatic(Token::iconUri)
//        every { TestTokens.xorToken.iconUri() } returns mockedUri
//        every { TestTokens.valToken.iconUri() } returns mockedUri

//        Mockito.mockStatic(Token::class.java).use { mocked ->
//            mocked.`when`<Any> { Token.iconUri() }.thenReturn(mockedUri)
//        }

        // whenever(language.getCurrentLocale()).thenReturn(Locale.ENGLISH)
        whenever(dateTimeFormatter.formatTimeWithoutSeconds(any())).thenReturn("01 Feb 1970")
        whenever(
            dateTimeFormatter.dateToDayWithoutCurrentYear(
                any(),
                any(),
                any()
            )
        ).thenReturn("01 Feb 1970")
        whenever(resourceManager.getString(any())).thenReturn("")
        whenever(transactionHistoryRepository.state).thenReturn(flowOf(true))
        whenever(coroutineManager.applicationScope).thenReturn(this)
        whenever(coroutineManager.io).thenReturn(this.coroutineContext[CoroutineDispatcher]!!)
        // whenever(transactionHistoryRepository.onSoraAccountChange()).thenReturn(Unit)
        assetsRepository.stub {
            onBlocking { tokensList() } doReturn tokens
        }
        whenever(userRepository.flowCurSoraAccount()).thenReturn(
            flow {
                emit(TestAccounts.soraAccount)
                emit(TestAccounts.soraAccount2)
            }
        )
        transactionHistoryRepository.stub {
            onBlocking {
                getTransaction(
                    txHash,
                    tokens,
                    TestAccounts.soraAccount
                )
            } doReturn TestTransactions.sendSuccessfulTx
        }
        userRepository.stub {
            onBlocking { getCurSoraAccount() } doReturn TestAccounts.soraAccount
        }
        transactionHistoryRepository.stub {
            onBlocking {
                getTransactionHistory(
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                    anyOrNull(),
                )
            } doReturn TransactionsInfo(
                listOf(TestTransactions.sendSuccessfulTx),
                true
            )
        }
        transactionHistoryRepository.stub {
            onBlocking {
                getLastTransactions(
                    TestAccounts.soraAccount,
                    listOf(TestTokens.xorToken),
                    1,
                    null
                )
            } doReturn listOf(TestTransactions.sendFailedTx)
        }
        transactionHistoryHandler = TransactionHistoryHandlerImpl(
            assetsRepository,
            txMapper,
            transactionHistoryRepository,
            resourceManager,
            userRepository,
            dateTimeFormatter,
            coroutineManager,
        )
    }

    @Test
    fun `cache plus new tx`() = runTest {
        val curTime = transactionHistoryHandler.getCachedEvents(1).getOrNull(0)
            ?.safeCast<EventUiModel.EventTxUiModel>()?.timestamp!!
        assertEquals(1679918013, curTime)
        transactionHistoryHandler.historyState.test(this) {
            transactionHistoryHandler.refreshHistoryEvents()
            var flowValue = this.awaitValue(0)
            assertTrue(flowValue is HistoryState.Loading)
            flowValue = this.awaitValue(1)
            assertTrue(flowValue is HistoryState.History)
            assertEquals(2, flowValue.unsafeCast<HistoryState.History>().events.size)
            this.finishAssertion()
        }
    }

    @Test
    fun `init successful`() = runTest {
        advanceUntilIdle()
        verify(transactionHistoryRepository).onSoraAccountChange()
    }

    @Test
    fun `flowLocalTransactions() called`() = runTest {
        transactionHistoryHandler.flowLocalTransactions().collectLatest {
            assertTrue(it)
        }
    }

    @Test
    fun `onMoreHistoryEventsRequested() called`() = runTest {
        advanceUntilIdle()
        val state = HistoryState.History(
            true,
            transactionsWithHeaders.subList(0, 2)
        )

        transactionHistoryHandler.historyState.test(
            this
        ) {
            transactionHistoryHandler.refreshHistoryEvents()
            advanceUntilIdle()
            var flowValue = this.awaitValue(0)
            assertEquals(flowValue, HistoryState.Loading)
            transactionHistoryHandler.onMoreHistoryEventsRequested()
            advanceUntilIdle()
            flowValue = this.awaitValue(1).unsafeCast<HistoryState.History>()
            assertEquals(flowValue.endReached, state.endReached)
            assertEquals(flowValue.pullToRefresh, state.pullToRefresh)
            assertEquals(flowValue.hasErrorLoadingNew, state.hasErrorLoadingNew)
            assertEquals(flowValue.events.size, state.events.size)
            assertEquals(
                flowValue.events[0].unsafeCast<EventUiModel.EventTimeSeparatorUiModel>().title,
                state.events[0].unsafeCast<EventUiModel.EventTimeSeparatorUiModel>().title,
            )
            assertEquals(
                flowValue.events[1].unsafeCast<EventUiModel.EventTxUiModel.EventTransferOutUiModel>().txHash,
                state.events[1].unsafeCast<EventUiModel.EventTxUiModel.EventTransferOutUiModel>().txHash,
            )
            this.finishAssertion()
        }
    }

    @Test
    fun `loading history separates matching day numbers across months and years`() = runTest {
        advanceUntilIdle()
        val timestamps = listOf(2026 to 10, 2026 to 9, 2025 to 9).map { (year, month) ->
            Calendar.getInstance().apply {
                clear()
                set(year, month - 1, 24, 12, 0, 0)
            }.timeInMillis
        }
        val transfers = timestamps.mapIndexed { index, timestamp ->
            Transaction.Transfer(
                TransactionBase(
                    txHash = "history-date-$index",
                    blockHash = "blockHash",
                    fee = BigDecimal.ONE,
                    status = TransactionStatus.COMMITTED,
                    timestamp = timestamp,
                ),
                BigDecimal.TEN,
                "cnRuoXdU9t5bv5EQAiXT2gQozAvrVawqZkT2AQS1Msr8T8ZZu",
                TransactionTransferType.OUTGOING,
                TestTokens.valToken,
            )
        }
        transactionHistoryRepository.stub {
            onBlocking { getTransactionHistory(anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull()) }
                .thenReturn(
                    TransactionsInfo(transfers.take(1), false),
                    TransactionsInfo(transfers.drop(1), true),
                )
        }
        transactionHistoryHandler.refreshHistoryEvents()
        transactionHistoryHandler.onMoreHistoryEventsRequested()
        advanceUntilIdle()

        val events = (transactionHistoryHandler.historyState.value as HistoryState.History).events
        assertEquals(6, events.size)
        for (index in transfers.indices) {
            assertTrue(events[index * 2] is EventUiModel.EventTimeSeparatorUiModel)
            assertEquals(
                transfers[index].base.txHash,
                (events[index * 2 + 1] as EventUiModel.EventTxUiModel).txHash,
            )
        }
    }

    @Test
    fun `a long history formats each day header once and reads its labels once per list`() = runTest {
        val noon = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.JANUARY, 10, 12, 0, 0)
        }.timeInMillis
        val transfers = List(256) { index ->
            transfer(index + 1, timestamp = noon - (index / 128) * 86_400_000L - index)
        }
        stubHistoryPage(1L, TransactionsInfo(transfers, true))
        transactionHistoryHandler.refreshHistoryEvents()

        val events = (transactionHistoryHandler.historyState.value as HistoryState.History).events
        assertEquals(listOf(0, 129), events.indices.filter { events[it] is EventUiModel.EventTimeSeparatorUiModel })
        assertEquals(transfers.map { it.base.txHash }, listedTxHashes())
        verify(dateTimeFormatter, times(2)).dateToDayWithoutCurrentYear(any(), any(), any())
        verify(resourceManager, times(2)).getString(any())
    }

    @Test
    fun `getCachedEvents() called`() = runTest {
        val result = transactionHistoryHandler.getCachedEvents(1)
        val a =
            transactionsWithHeaders[2].unsafeCast<EventUiModel.EventTxUiModel.EventTransferOutUiModel>()
        val b = result[0].unsafeCast<EventUiModel.EventTxUiModel.EventTransferOutUiModel>()

        assertEquals(a.txHash, b.txHash)
        assertEquals(a.timestamp, b.timestamp)
        assertEquals(a.status, b.status)
    }

    @Test
    fun `cached events from a wallet deselected during the read are discarded`() = runTest {
        whenever(userRepository.getCurSoraAccount()).thenReturn(TestAccounts.soraAccount, TestAccounts.soraAccount2)

        assertTrue(transactionHistoryHandler.getCachedEvents(1).isEmpty())
        verify(transactionHistoryRepository).getLastTransactions(TestAccounts.soraAccount, tokens, 1, null)
    }

    @Test
    fun `getTransaction() called`() = runTest {
        assertEquals(
            TestTransactions.sendSuccessfulTx,
            transactionHistoryHandler.getTransaction(txHash)
        )
    }

    @Test
    fun `account refresh waits for active history read and replaces its results`() = runTest {
        val releaseFirstRead = CompletableDeferred<Unit>()
        val queriedAccounts = mutableListOf<SoraAccount>()
        val repository = mockk<TransactionHistoryRepository>(relaxed = true)
        coEvery { repository.getTransactionHistory(any(), any(), any(), any()) } coAnswers {
            val account = thirdArg<SoraAccount>()
            queriedAccounts += account
            if (queriedAccounts.size == 1) releaseFirstRead.await()
            TransactionsInfo(
                listOf(if (account == TestAccounts.soraAccount) TestTransactions.sendSuccessfulTx
                    else TestTransactions.sendFailedTx),
                endReached = true,
            )
        }
        whenever(userRepository.getCurSoraAccount())
            .thenReturn(TestAccounts.soraAccount, TestAccounts.soraAccount2)
        val handler = TransactionHistoryHandlerImpl(
            assetsRepository, txMapper, repository, resourceManager, userRepository,
            dateTimeFormatter, coroutineManager,
        )

        val activeRefresh = launch { handler.refreshHistoryEvents() }
        runCurrent()
        val selectedAccountRefresh = launch { handler.refreshHistoryEvents() }
        runCurrent()
        try {
            assertEquals(listOf(TestAccounts.soraAccount), queriedAccounts)
            assertFalse(selectedAccountRefresh.isCompleted)
        } finally {
            releaseFirstRead.complete(Unit)
        }
        activeRefresh.join()
        selectedAccountRefresh.join()

        assertEquals(listOf(TestAccounts.soraAccount, TestAccounts.soraAccount2), queriedAccounts)
        val finalHistory = handler.historyState.value as HistoryState.History
        val events = finalHistory.events.filterIsInstance<EventUiModel.EventTxUiModel>()
        assertEquals(listOf(TestTransactions.sendFailedTx.base.txHash), events.map { it.txHash })
        assertFalse(finalHistory.pullToRefresh)
    }

    private fun transfer(
        n: Int,
        status: TransactionStatus = TransactionStatus.COMMITTED,
        timestamp: Long = 2_679_918_013L - n,
        hash: String = "0x" + n.toString(16).padStart(64, '0'),
    ) = Transaction.Transfer(
        TransactionBase(
            hash,
            "blockHash",
            BigDecimal.ONE,
            status,
            timestamp,
        ),
        BigDecimal.TEN,
        "cnRuoXdU9t5bv5EQAiXT2gQozAvrVawqZkT2AQS1Msr8T8ZZu",
        TransactionTransferType.OUTGOING,
        TestTokens.valToken,
    )

    private fun stubHistoryPage(page: Long, info: TransactionsInfo) {
        transactionHistoryRepository.stub {
            onBlocking {
                getTransactionHistory(eq(page), anyOrNull(), anyOrNull(), anyOrNull())
            } doReturn info
        }
    }

    private fun listedTxHashes(): List<String> =
        transactionHistoryHandler.historyState.value
            .unsafeCast<HistoryState.History>()
            .events
            .filterIsInstance<EventUiModel.EventTxUiModel>()
            .map { it.txHash }

    @Test
    fun `load more skips rows that shifted into the next page after a new row was indexed`() = runTest {
        advanceUntilIdle()
        // Page 1 was read before the indexer added a new row for this account.
        stubHistoryPage(1L, TransactionsInfo(listOf(transfer(1), transfer(2), transfer(3)), false))
        transactionHistoryHandler.refreshHistoryEvents()
        advanceUntilIdle()
        assertEquals(
            listOf(transfer(1), transfer(2), transfer(3)).map { it.base.txHash },
            listedTxHashes(),
        )

        // The indexer has since indexed a new row, so the re-read page 2 starts with the last
        // row of the old page 1.
        stubHistoryPage(2L, TransactionsInfo(listOf(transfer(3), transfer(4)), true))
        transactionHistoryHandler.onMoreHistoryEventsRequested()
        advanceUntilIdle()

        val hashes = listedTxHashes()
        assertEquals(listOf(transfer(1), transfer(2), transfer(3), transfer(4)).map { it.base.txHash }, hashes)
        assertEquals(hashes.size, hashes.toSet().size)
        assertTrue(transactionHistoryHandler.historyState.value.unsafeCast<HistoryState.History>().endReached)
    }

    @Test
    fun `load more treats differently cased hashes as the same transaction`() = runTest {
        advanceUntilIdle()
        val upper = Transaction.Transfer(
            TransactionBase(
                transfer(10).base.txHash.uppercase().replace("0X", "0x"),
                "blockHash",
                BigDecimal.ONE,
                TransactionStatus.COMMITTED,
                transfer(10).base.timestamp,
            ),
            BigDecimal.TEN,
            "cnRuoXdU9t5bv5EQAiXT2gQozAvrVawqZkT2AQS1Msr8T8ZZu",
            TransactionTransferType.OUTGOING,
            TestTokens.valToken,
        )
        stubHistoryPage(1L, TransactionsInfo(listOf(transfer(1), transfer(10)), false))
        stubHistoryPage(2L, TransactionsInfo(listOf(upper, transfer(4)), true))
        transactionHistoryHandler.refreshHistoryEvents()
        advanceUntilIdle()
        transactionHistoryHandler.onMoreHistoryEventsRequested()
        advanceUntilIdle()

        assertEquals(
            listOf(transfer(1), transfer(10), transfer(4)).map { it.base.txHash },
            listedTxHashes().map(String::lowercase),
        )
    }

    @Test
    fun `a bare hash and its prefixed form update one row across pages`() = runTest {
        val hash = "ab".repeat(32)
        val handler = historyHandlerFor { page ->
            val transfer = if (page == 1L) transfer(1, TransactionStatus.PENDING, hash = hash.uppercase())
                else transfer(1, hash = "0x$hash")
            TransactionsInfo(listOf(transfer), page == 2L)
        }
        handler.refreshHistoryEvents()
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf("0x$hash"), handler.hashes())
        val events = (handler.historyState.value as HistoryState.History).events
        assertEquals(TransactionStatus.COMMITTED, events.filterIsInstance<EventUiModel.EventTxUiModel>().single().status)
    }

    @Test
    fun `synthetic event identifiers remain case sensitive`() = runTest {
        val first = "0x" + "ab".repeat(32) + "-mint"
        val second = first.uppercase()
        val handler = historyHandlerFor {
            TransactionsInfo(listOf(transfer(1, hash = first), transfer(2, hash = second)), true)
        }
        handler.refreshHistoryEvents()
        assertEquals(listOf(first, second), handler.hashes())
    }

    @Test
    fun `a page with no new rows reads the next page instead of stalling`() = runTest {
        advanceUntilIdle()
        stubHistoryPage(1L, TransactionsInfo(listOf(transfer(1), transfer(2)), false))
        stubHistoryPage(2L, TransactionsInfo(listOf(transfer(2)), false))
        stubHistoryPage(3L, TransactionsInfo(listOf(transfer(5)), true))
        transactionHistoryHandler.refreshHistoryEvents()
        advanceUntilIdle()
        transactionHistoryHandler.onMoreHistoryEventsRequested()
        advanceUntilIdle()

        assertEquals(
            listOf(transfer(1), transfer(2), transfer(5)).map { it.base.txHash },
            listedTxHashes(),
        )
    }

    @Test
    fun `pages with no new rows are skipped only a bounded number of times`() = runTest {
        advanceUntilIdle()
        stubHistoryPage(1L, TransactionsInfo(listOf(transfer(1)), false))
        stubHistoryPage(2L, TransactionsInfo(listOf(transfer(1)), false))
        stubHistoryPage(3L, TransactionsInfo(listOf(transfer(1)), false))
        stubHistoryPage(4L, TransactionsInfo(listOf(transfer(1)), false))
        transactionHistoryHandler.refreshHistoryEvents()
        advanceUntilIdle()
        transactionHistoryHandler.onMoreHistoryEventsRequested()
        advanceUntilIdle()

        verify(transactionHistoryRepository).getTransactionHistory(
            eq(4L),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
        )
        verify(transactionHistoryRepository, never()).getTransactionHistory(
            eq(5L),
            anyOrNull(),
            anyOrNull(),
            anyOrNull(),
        )
        val state = transactionHistoryHandler.historyState.value.unsafeCast<HistoryState.History>()
        assertEquals(listOf(transfer(1).base.txHash), listedTxHashes())
        assertTrue(!state.endReached)
    }

    private fun historyHandlerFor(load: suspend (Long) -> TransactionsInfo): TransactionHistoryHandler {
        val repository = mockk<TransactionHistoryRepository>(relaxed = true)
        coEvery { repository.getTransactionHistory(any(), any(), any(), any()) } coAnswers {
            load(firstArg())
        }
        return TransactionHistoryHandlerImpl(
            assetsRepository, txMapper, repository, resourceManager, userRepository,
            dateTimeFormatter, coroutineManager,
        )
    }

    private fun TransactionHistoryHandler.hashes(): List<String> =
        (historyState.value as HistoryState.History).events
            .filterIsInstance<EventUiModel.EventTxUiModel>().map { it.txHash }

    @Test
    fun `the last 30 days are counted from the account's own loaded pages`() = runTest {
        val now = System.currentTimeMillis()
        val old = transfer(3, timestamp = now - 40L * 86_400_000)
        val handler = historyHandlerFor { page ->
            when (page) {
                1L -> TransactionsInfo(listOf(transfer(1, timestamp = now), transfer(2, timestamp = now - 5L * 86_400_000)), false)
                // The list shifted by one: row 2 comes again and is still one transaction.
                else -> TransactionsInfo(listOf(transfer(2, timestamp = now - 5L * 86_400_000), old), false)
            }
        }
        fun lastDays() = (handler.historyState.value as HistoryState.History).lastDays
        handler.refreshHistoryEvents()
        // Row 2's day may go on in the next page, so only the days after it are sure.
        assertEquals(1, lastDays()!!.sum.sent)
        assertFalse(lastDays()!!.isComplete)
        handler.onMoreHistoryEventsRequested()
        assertEquals(2, lastDays()!!.sum.sent)
        assertTrue(lastDays()!!.isComplete)
        handler.refreshHistoryEvents(TestTokens.valToken.id)
        assertEquals(null, lastDays())
    }

    @Test
    fun `rows of this phone alone are not counted as the account's history`() = runTest {
        val handler = historyHandlerFor {
            TransactionsInfo(listOf(transfer(1, timestamp = System.currentTimeMillis())), true, "offline")
        }
        handler.refreshHistoryEvents()
        val state = handler.historyState.value as HistoryState.History
        assertTrue(state.hasErrorLoadingNew)
        assertEquals(null, state.lastDays)
    }

    @Test
    fun `an empty token filtered first page cannot hide a match on page two`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (page == 1L) TransactionsInfo(emptyList(), false)
            else TransactionsInfo(listOf(transfer(2)), true)
        }
        handler.refreshHistoryEvents(TestTokens.valToken.id)
        assertEquals(listOf(1L, 2L), pages)
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `an empty batch keeps pagination available without reading unbounded history`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (page < 4L) TransactionsInfo(emptyList(), false)
            else TransactionsInfo(listOf(transfer(4)), true)
        }
        handler.refreshHistoryEvents(TestTokens.valToken.id)
        assertEquals(listOf(1L, 2L, 3L), pages)
        val partial = handler.historyState.value as HistoryState.History
        assertTrue(partial.events.isEmpty())
        assertFalse(partial.endReached)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(transfer(4).base.txHash), handler.hashes())
    }

    @Test
    fun `pagination starts at the first page when the wallet changes`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            TransactionsInfo(listOf(transfer(pages.size)), false)
        }
        handler.refreshHistoryEvents()
        whenever(userRepository.getCurSoraAccount()).thenReturn(TestAccounts.soraAccount2)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 1L), pages)
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `exhausting one wallet does not prevent reading another`() = runTest {
        var calls = 0
        val handler = historyHandlerFor { TransactionsInfo(listOf(transfer(++calls)), true) }
        handler.refreshHistoryEvents()
        whenever(userRepository.getCurSoraAccount()).thenReturn(TestAccounts.soraAccount2)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `an account change hides previous rows while refreshing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val handler = historyHandlerFor {
            if (++calls == 2) gate.await()
            TransactionsInfo(listOf(transfer(calls)), true)
        }
        handler.refreshHistoryEvents()
        whenever(userRepository.getCurSoraAccount()).thenReturn(TestAccounts.soraAccount2)
        val refresh = launch { handler.refreshHistoryEvents() }
        runCurrent()
        try {
            assertEquals(HistoryState.Loading, handler.historyState.value)
        } finally {
            gate.complete(Unit)
            refresh.join()
        }
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `a different token filter hides previous rows until its own page arrives`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val handler = historyHandlerFor {
            if (++calls == 2) gate.await()
            TransactionsInfo(listOf(transfer(calls)), true)
        }
        handler.refreshHistoryEvents()
        val refresh = launch { handler.refreshHistoryEvents(TestTokens.valToken.id) }
        runCurrent()
        try {
            assertEquals(HistoryState.Loading, handler.historyState.value)
        } finally {
            gate.complete(Unit)
            refresh.join()
        }
    }

    @Test
    fun `a page finishing after a wallet switch never publishes the previous account`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val handler = historyHandlerFor { page ->
            if (page == 2L) gate.await()
            TransactionsInfo(listOf(transfer(page.toInt())), page == 2L)
        }
        handler.refreshHistoryEvents()
        val load = launch { handler.onMoreHistoryEventsRequested() }
        runCurrent()
        whenever(userRepository.getCurSoraAccount()).thenReturn(TestAccounts.soraAccount2)
        gate.complete(Unit)
        load.join()
        assertEquals(HistoryState.Loading, handler.historyState.value)
    }

    @Test
    fun `thrown load more failure preserves rows and retries the failed page`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (pages.size == 2) error("offline")
            TransactionsInfo(listOf(transfer(page.toInt())), page == 2L)
        }
        handler.refreshHistoryEvents()
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(transfer(1).base.txHash), handler.hashes())
        assertTrue((handler.historyState.value as HistoryState.History).hasErrorLoadingNew)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 2L, 2L), pages)
        assertEquals(listOf(transfer(1), transfer(2)).map { it.base.txHash }, handler.hashes())
        assertFalse((handler.historyState.value as HistoryState.History).hasErrorLoadingNew)
    }

    @Test
    fun `error response cannot mark history exhausted or skip the retry page`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (pages.size == 2) TransactionsInfo(emptyList(), true, "offline")
            else TransactionsInfo(listOf(transfer(page.toInt())), page == 2L)
        }
        handler.refreshHistoryEvents()
        handler.onMoreHistoryEventsRequested()
        val failed = handler.historyState.value as HistoryState.History
        assertFalse(failed.endReached)
        assertTrue(failed.hasErrorLoadingNew)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 2L, 2L), pages)
        assertEquals(listOf(transfer(1), transfer(2)).map { it.base.txHash }, handler.hashes())
    }

    @Test
    fun `partial local rows on a failed first page survive retry without duplicates`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (pages.size == 1) TransactionsInfo(listOf(transfer(1)), true, "offline")
            else TransactionsInfo(listOf(transfer(1), transfer(2)), true)
        }
        handler.refreshHistoryEvents()
        assertEquals(listOf(transfer(1).base.txHash), handler.hashes())
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 1L), pages)
        assertEquals(listOf(transfer(1), transfer(2)).map { it.base.txHash }, handler.hashes())
    }

    @Test
    fun `retry resumes at failed page after automatically skipping duplicate pages`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            if (pages.size == 3) error("offline")
            TransactionsInfo(listOf(transfer(if (page < 3) 1 else 3)), page == 3L)
        }
        handler.refreshHistoryEvents()
        handler.onMoreHistoryEventsRequested()
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 2L, 3L, 3L), pages)
        assertEquals(listOf(transfer(1), transfer(3)).map { it.base.txHash }, handler.hashes())
    }

    @Test
    fun `load more before initial refresh starts with page one`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            TransactionsInfo(listOf(transfer(1)), true)
        }
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L), pages)
        assertEquals(listOf(transfer(1).base.txHash), handler.hashes())
    }

    @Test
    fun `load more cancellation propagates and leaves the same page available for retry`() = runTest {
        val pages = mutableListOf<Long>()
        val cancellation = CancellationException("screen closed")
        val handler = historyHandlerFor { page ->
            pages += page
            if (pages.size == 2) throw cancellation
            TransactionsInfo(listOf(transfer(page.toInt())), page == 2L)
        }
        handler.refreshHistoryEvents()
        val before = handler.historyState.value
        var caught: CancellationException? = null
        try { handler.onMoreHistoryEventsRequested() } catch (error: CancellationException) { caught = error }
        assertEquals(cancellation.message, caught?.message)
        assertEquals(before, handler.historyState.value)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 2L, 2L), pages)
    }

    @Test
    fun `cancelled refresh clears stale wallet rows and resets exhausted pagination`() = runTest {
        val pages = mutableListOf<Long>()
        val cancellation = CancellationException("wallet changed")
        val handler = historyHandlerFor { page ->
            pages += page
            when (pages.size) {
                1 -> TransactionsInfo(listOf(transfer(1)), true)
                2 -> throw cancellation
                else -> TransactionsInfo(listOf(transfer(2)), true)
            }
        }
        handler.refreshHistoryEvents()
        var caught: CancellationException? = null
        try { handler.refreshHistoryEvents("new-asset") } catch (error: CancellationException) { caught = error }
        assertEquals(cancellation.message, caught?.message)
        assertEquals(HistoryState.Loading, handler.historyState.value)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 1L, 1L), pages)
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `failed refresh can retry first page after the previous history reached its end`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            when (pages.size) {
                1 -> TransactionsInfo(listOf(transfer(1)), true)
                2 -> error("offline")
                else -> TransactionsInfo(listOf(transfer(2)), true)
            }
        }
        handler.refreshHistoryEvents()
        handler.refreshHistoryEvents("new-asset")
        assertEquals(HistoryState.Error, handler.historyState.value)
        handler.onMoreHistoryEventsRequested()
        assertEquals(listOf(1L, 1L, 1L), pages)
        assertEquals(listOf(transfer(2).base.txHash), handler.hashes())
    }

    @Test
    fun `successful end of history suppresses further page reads`() = runTest {
        val pages = mutableListOf<Long>()
        val handler = historyHandlerFor { page ->
            pages += page
            TransactionsInfo(listOf(transfer(1)), true)
        }
        handler.refreshHistoryEvents()
        repeat(3) { handler.onMoreHistoryEventsRequested() }
        assertEquals(listOf(1L), pages)
    }

    @Test
    fun `retry updates a local pending row to its indexed status without duplicating it`() = runTest {
        var calls = 0
        val handler = historyHandlerFor {
            if (calls++ == 0) TransactionsInfo(listOf(transfer(10, TransactionStatus.PENDING)), true, "offline")
            else TransactionsInfo(listOf(transfer(10, TransactionStatus.COMMITTED)), true)
        }
        handler.refreshHistoryEvents()
        val pending = handler.historyState.value as HistoryState.History
        assertEquals(TransactionStatus.PENDING, pending.events.filterIsInstance<EventUiModel.EventTxUiModel>().single().status)
        handler.onMoreHistoryEventsRequested()
        val confirmed = handler.historyState.value as HistoryState.History
        assertEquals(TransactionStatus.COMMITTED, confirmed.events.filterIsInstance<EventUiModel.EventTxUiModel>().single().status)
        assertEquals(listOf(transfer(10).base.txHash), handler.hashes())
        // Published state is a snapshot: later confirmation must not mutate the previous value.
        assertEquals(TransactionStatus.PENDING, pending.events.filterIsInstance<EventUiModel.EventTxUiModel>().single().status)
    }

    @Test
    fun `retry rebuilds day headers when the indexed timestamp replaces a local timestamp`() = runTest {
        val day = 86_400_000L
        val firstDay = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.JANUARY, 1, 12, 0, 0)
        }.timeInMillis
        var calls = 0
        val handler = historyHandlerFor {
            if (calls++ == 0) TransactionsInfo(
                listOf(transfer(1, TransactionStatus.PENDING, firstDay + day), transfer(2, timestamp = firstDay)),
                true, "offline",
            ) else TransactionsInfo(
                listOf(transfer(1, timestamp = firstDay + 1_000), transfer(2, timestamp = firstDay)), true,
            )
        }
        handler.refreshHistoryEvents()
        val pending = handler.historyState.value as HistoryState.History
        assertEquals(2, pending.events.filterIsInstance<EventUiModel.EventTimeSeparatorUiModel>().size)
        handler.onMoreHistoryEventsRequested()
        val confirmed = handler.historyState.value as HistoryState.History
        assertEquals(1, confirmed.events.filterIsInstance<EventUiModel.EventTimeSeparatorUiModel>().size)
        assertEquals(listOf(firstDay + 1_000, firstDay), confirmed.events.filterIsInstance<EventUiModel.EventTxUiModel>().map { it.timestamp })
        assertEquals(2, pending.events.filterIsInstance<EventUiModel.EventTimeSeparatorUiModel>().size)
    }
}
