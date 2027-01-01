package jp.co.soramitsu.feature_blockexplorer_api.data

import io.mockk.*
import jp.co.soramitsu.common.domain.AppStateProvider
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.AssetDao
import jp.co.soramitsu.core_db.model.*
import jp.co.soramitsu.feature_blockexplorer_api.data.models.SoraCurrency
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*

/** Real valuation and fiat-refresh decisions with mocked indexer and database boundaries. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BlockExplorerPresentationDataTest {
    private val client = mockk<PolkaswapIndexerClient>()
    private val dao = mockk<AssetDao>()
    private val db = mockk<AppDatabase> { every { assetDao() } returns dao }
    private val app = mockk<AppStateProvider> { every { isForeground } returns true }
    private val config = mockk<SoraConfigManager>()
    private var currency = SoraCurrency("USD", "Dollar", "$")
    private var tokens = listOf(token("xor"), token("val"))
    private var localPrices = listOf(price("xor", 2.0), price("val", 3.0))
    private var response = listOf(info("xor"), info("val"))
    private val writes = mutableListOf<List<FiatTokenPriceLocal>>()
    private val kept = mutableListOf<List<String>>()
    private val manager = BlockExplorerManager(client, db, app, config)
    private fun price(id: String, value: Double) = FiatTokenPriceLocal(id, currency.code, value, 100, 1.0, 20, 0.5, 10, 0.1)
    private fun info(id: String, supply: String? = "1000000", change: Double? = 12.5, usd: String? = "4.5") = IndexerAssetInfo(id, usd, supply, change)
    private fun token(id: String) = TokenLocal(id, id, id.uppercase(), 6, true, "", true)
    @Before fun setup() {
        mockkObject(WalletDiagnostics); every { WalletDiagnostics.recordException(any()) } just Runs
        coEvery { config.getSelectedCurrency() } answers { currency }
        coEvery { dao.getFiatTokenPriceLocal(any()) } answers { localPrices }
        coEvery { dao.getTokensByList(any(), any()) } answers {
            val ids = firstArg<List<String>>().toSet()
            val code = secondArg<String>()
            val prices = localPrices.filter { it.currencyId == code }.associateBy { it.tokenIdFiat }
            tokens.filter { it.id in ids }.map { TokenWithFiatLocal(it, prices[it.id]) }
        }
        coEvery { dao.insertFiatPrice(any()) } coAnswers { writes += firstArg<List<FiatTokenPriceLocal>>() }
        coEvery { dao.deleteFiatPricesExcept(any(), any()) } coAnswers { kept += secondArg<List<String>>() }
        coEvery { client.getAssetQuotes(any()) } answers {
            val ids = firstArg<List<String>>()
            AssetQuotes(response.filter { it.id in ids }, hasCachedPage = false)
        }
        coEvery { client.getFiatQuotes() } answers { AssetQuotes(response, hasCachedPage = false) }
        coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-val", "0.125"))
    }
    @After fun cleanup() = unmockkObject(WalletDiagnostics)
    @Test fun liquidityUsesTokenPrecisionAndLocalFiatPrice() = runTest {
        assertEquals(listOf("xor" to 2.0), manager.getTokensLiquidity(listOf("xor")))
        assertEquals(0.125, writes.single().single().fiatChange!!, 0.0)
        assertEquals(2.0, writes.single().single().fiatPrice, 0.0)
    }
    @Test fun aSecondTokenRequestDoesNotReuseFirstTokensResult() = runTest {
        manager.getTokensLiquidity(listOf("xor")); assertEquals(listOf("val" to 3.0), manager.getTokensLiquidity(listOf("val")))
    }
    @Test fun currencyChangeUsesItsOwnLocalValuation() = runTest {
        manager.getTokensLiquidity(listOf("xor")); currency = SoraCurrency("JPY", "Yen", "¥"); localPrices = listOf(price("xor", 300.0))
        assertEquals(listOf("xor" to 300.0), manager.getTokensLiquidity(listOf("xor")))
    }
    @Test fun failedLiquidityReadCanBeRetried() = runTest {
        coEvery { client.getAssetQuotes(any()) } throws IllegalStateException("offline")
        assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
        coEvery { client.getAssetQuotes(any()) } returns AssetQuotes(listOf(info("xor")), hasCachedPage = false)
        assertEquals(listOf("xor" to 2.0), manager.getTokensLiquidity(listOf("xor")))
    }
    @Test fun cachedLiquidityCanBeShownWithoutOverwritingTheDayChange() = runTest {
        coEvery { client.getAssetQuotes(any()) } returns AssetQuotes(response, hasCachedPage = true)
        assertEquals(listOf("xor" to 2.0, "val" to 3.0), manager.getTokensLiquidity(listOf("xor", "val")))
        assertTrue(writes.isEmpty())
    }
    @Test fun liquidityOnlyRewritesChangesThatDifferFromTheStoredQuote() = runTest {
        response = listOf(info("xor", change = 10.0), info("val", change = null))
        assertEquals(listOf("xor" to 2.0, "val" to 3.0), manager.getTokensLiquidity(listOf("xor", "val")))
        val updated = writes.single().single()
        assertEquals("val", updated.tokenIdFiat)
        assertNull(updated.fiatChange)
        localPrices = listOf(localPrices.first(), updated)
        manager.getTokensLiquidity(listOf("xor", "val"))
        assertEquals(1, writes.size)
    }
    @Test fun refreshedLocalPriceIsUsedForNextLiquidityRead() = runTest {
        manager.getTokensLiquidity(listOf("xor")); localPrices = listOf(price("xor", 7.0))
        assertEquals(listOf("xor" to 7.0), manager.getTokensLiquidity(listOf("xor")))
    }
    @Test fun missingPriceOmitsValuationWithoutInventingZero() = runTest {
        localPrices = emptyList(); assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
    }
    @Test fun missingPrecisionOmitsValuation() = runTest {
        tokens = emptyList()
        assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
        assertTrue(writes.isEmpty())
    }
    @Test fun liquidityBatchesDistinctPricedIdsAndUsesEachTokensPrecisionInResponseOrder() = runTest {
        tokens = listOf(token("xor"), token("val").copy(precision = 3), token("bad"))
        localPrices += price("bad", Double.POSITIVE_INFINITY)
        response = listOf(info("val"), info("xor"))
        val ids = listOf("xor", "bad", "unknown", "val", "xor")
        assertEquals(listOf("val" to 3000.0, "xor" to 2.0), manager.getTokensLiquidity(ids))
        coVerify(exactly = 1) { client.getAssetQuotes(listOf("xor", "val")) }
        coVerify(exactly = 1) { dao.getTokensByList(listOf("xor", "val"), "USD") }
        coVerify(exactly = 0) { dao.getPrecisionOfToken(any()) }
    }
    @Test fun liquidityDoesNotRestoreReplacedOrRemovedPricesAfterIndexerRead() = runTest {
        coEvery { client.getAssetQuotes(any()) } answers {
            localPrices = listOf(price("xor", 7.0))
            AssetQuotes(response, hasCachedPage = false)
        }
        assertEquals(listOf("xor" to 7.0), manager.getTokensLiquidity(listOf("xor", "val")))
        assertEquals(7.0, writes.single().single().fiatPrice, 0.0)
    }
    @Test fun cancelledLiquidityReadDoesNotWriteDayChanges() = runTest {
        coEvery { dao.getTokensByList(any(), any()) } coAnswers {
            currentCoroutineContext().cancel()
            listOf(TokenWithFiatLocal(token("xor"), localPrices.first()))
        }
        val read = launch { manager.getTokensLiquidity(listOf("xor")) }
        read.join()
        assertTrue(read.isCancelled)
        assertTrue(writes.isEmpty())
    }
    @Test fun malformedSupplyIsNotValued() = runTest {
        response = listOf(info("xor", "1.5")); assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
    }
    @Test fun absentSupplyIsNotValued() = runTest {
        response = listOf(info("xor", null)); assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
    }
    @Test fun negativeSupplyCannotProduceNegativeLiquidity() = runTest {
        response = listOf(info("xor", "-1000000")); assertTrue(manager.getTokensLiquidity(listOf("xor")).isEmpty())
    }
    @Test fun nonFinitePriceDoesNotDiscardOtherValidAssets() = runTest {
        localPrices = listOf(price("xor", Double.NaN), price("val", 3.0))
        assertEquals(listOf("val" to 3.0), manager.getTokensLiquidity(listOf("xor", "val")))
    }
    @Test fun unavailableChangeDoesNotBecomeKnownZero() = runTest {
        response = listOf(info("xor", change = null)); manager.getTokensLiquidity(listOf("xor")); assertNull(writes.single().single().fiatChange)
    }
    @Test fun liquidityCancellationIsNeverCachedAsEmpty() = runTest {
        coEvery { client.getAssetQuotes(any()) } throws CancellationException("fixture")
        try { manager.getTokensLiquidity(listOf("xor")); fail("cancellation expected") } catch (_: CancellationException) { }
        assertTrue(writes.isEmpty())
    }
    @Test fun apyConvertsFractionToPercent() = runTest {
        manager.updatePoolsSbApy(); assertEquals(12.5, manager.getTempApy("xor-val")!!, 0.0); assertNull(manager.getTempApy("missing"))
    }
    @Test fun replacementApySnapshotRemovesOldPool() = runTest {
        manager.updatePoolsSbApy(); coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-pswap", "0.2"))
        manager.updatePoolsSbApy(); assertNull(manager.getTempApy("xor-val")); assertEquals(20.0, manager.getTempApy("xor-pswap")!!, 0.0)
    }
    @Test fun apyReadFailurePreservesLastSnapshot() = runTest {
        manager.updatePoolsSbApy(); coEvery { client.getPoolApys() } throws IllegalStateException("offline")
        manager.updatePoolsSbApy(); assertEquals(12.5, manager.getTempApy("xor-val")!!, 0.0)
    }
    @Test fun apyRefreshPublishesOnlyAfterEveryRowHasBeenRead() = runTest {
        manager.updatePoolsSbApy()
        val duringRefresh = mutableListOf<Double?>()
        coEvery { client.getPoolApys() } answers {
            object : AbstractList<IndexerPoolApy>() {
                override val size = 2
                override fun get(index: Int): IndexerPoolApy {
                    if (index == 0) return IndexerPoolApy("xor-val", "0.2")
                    duringRefresh += manager.getTempApy("xor-val")
                    throw IllegalStateException("interrupted response")
                }
            }
        }
        manager.updatePoolsSbApy()
        assertEquals(listOf(12.5), duringRefresh)
        assertEquals(12.5, manager.getTempApy("xor-val")!!, 0.0)
    }
    @Test fun duplicatePoolWinsOnlyOnItsFirstAppearanceEvenWhenUnavailable() = runTest {
        coEvery { client.getPoolApys() } returns listOf(
            IndexerPoolApy("xor-val", null), IndexerPoolApy("xor-val", "0.3"),
            IndexerPoolApy("xor-pswap", "0.125"), IndexerPoolApy("xor-pswap", "0.1"),
        )
        manager.updatePoolsSbApy()
        assertNull(manager.getTempApy("xor-val"))
        assertEquals(12.5, manager.getTempApy("xor-pswap")!!, 0.0)
    }
    @Test fun unavailableApyIsNotANumber() = runTest {
        coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-val", "NaN")); manager.updatePoolsSbApy(); assertNull(manager.getTempApy("xor-val"))
    }
    @Test fun infiniteApyIsNotDisplayed() = runTest {
        coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-val", "Infinity")); manager.updatePoolsSbApy(); assertNull(manager.getTempApy("xor-val"))
    }
    @Test fun finiteApyThatOverflowsWhenConvertedToPercentIsUnavailable() = runTest {
        coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-val", "1" + "0".repeat(308)))
        manager.updatePoolsSbApy()
        assertNull(manager.getTempApy("xor-val"))
    }
    @Test fun largeFiniteApyStillReturnsItsExactFinitePercent() = runTest {
        coEvery { client.getPoolApys() } returns listOf(IndexerPoolApy("xor-val", "1" + "0".repeat(306)))
        manager.updatePoolsSbApy()
        assertEquals(1e308, manager.getTempApy("xor-val")!!, 0.0)
    }
    @Test fun backgroundAppDoesNotRefreshPrices() = runTest {
        every { app.isForeground } returns false; manager.updateFiat(); coVerify(exactly = 0) { client.getFiatQuotes() }; assertTrue(writes.isEmpty())
    }
    @Test fun offlineRefreshDoesNotRetimestampOrPrunePricesAndTheNextLiveAnswerStillApplies() = runTest {
        val cached = AssetQuotes(listOf(info("xor", usd = "1")), hasCachedPage = true)
        coEvery { client.getFiatQuotes() } returnsMany listOf(cached, cached, AssetQuotes(response, hasCachedPage = false))
        repeat(2) { manager.updateFiat() }
        coVerify(exactly = 0) { dao.getTokensByList(any(), any()) }
        assertTrue(writes.isEmpty())
        assertTrue(kept.isEmpty())
        manager.updateFiat()
        assertEquals(listOf(4.5, 4.5), writes.single().map { it.fiatPrice })
        assertEquals(listOf("xor", "val"), kept.single())
    }
    @Test fun priceRefreshPreservesHistoryAndInitializesMissingRows() = runTest {
        localPrices = listOf(price("xor", 2.0))
        manager.updateFiat(); val rows = writes.single(); assertEquals(2, rows.size)
        assertEquals(1.0, rows[0].fiatPricePrevH, 0.0); assertEquals(0.5, rows[0].fiatPricePrevD, 0.0)
        assertEquals(4.5, rows[0].fiatPrice, 0.0); assertEquals(0.0, rows[1].fiatPricePrevH, 0.0)
        assertEquals("USD", rows[1].currencyId); assertTrue(rows[0].fiatPriceTime > 100)
    }
    @Test fun sparseRefreshReadsOnlyPositiveQuotesAndKeepsUnreadablePrices() = runTest {
        tokens = List(957) { token("asset$it") }
        val priced = tokens.takeLast(18).map { it.id }
        response = priced.map { info(it) } + listOf(info("asset0", usd = "0"), info("asset1", usd = "bad"))
        manager.updateFiat()
        coVerify(exactly = 1) { dao.getTokensByList(priced, "USD") }
        coVerify(exactly = 0) { dao.getTokensWithFiatOfCurrency(any()) }
        assertEquals(priced, writes.single().map { it.tokenIdFiat })
        assertEquals(priced + "asset1", kept.single())
    }
    @Test fun pricesBeyondSqliteBindLimitAreReadInBatchesBeforeOneWrite() = runTest {
        tokens = List(957) { token("asset$it") }
        val ids = tokens.map { it.id }
        response = ids.map { info(it) }
        manager.updateFiat()
        coVerify(exactly = 1) { dao.getTokensByList(ids.take(900), "USD") }
        coVerify(exactly = 1) { dao.getTokensByList(ids.drop(900), "USD") }
        assertEquals(ids, writes.single().map { it.tokenIdFiat })
        assertTrue(kept.isEmpty())
    }
    @Test fun cancelledBatchCannotWritePricesOrDeleteOldOnes() = runTest {
        coEvery { dao.getTokensByList(any(), any()) } coAnswers {
            currentCoroutineContext().cancel()
            listOf(TokenWithFiatLocal(token("xor"), localPrices.first()))
        }
        val refresh = launch { manager.updateFiat() }
        refresh.join()
        assertTrue(refresh.isCancelled)
        assertTrue(writes.isEmpty())
        assertTrue(kept.isEmpty())
    }
    @Test fun priceRefreshTakesTheDayChangeOfTheSameAnswer() = runTest {
        response = listOf(info("xor", change = -4.5), info("val", change = null)); manager.updateFiat()
        assertEquals(listOf(-0.045, null), writes.single().map { it.fiatChange })
    }
    @Test fun priceOfZeroMeansThereIsNoPrice() = runTest {
        response = listOf(info("xor", usd = "0"), info("val")); manager.updateFiat()
        assertEquals(listOf("val"), writes.single().map { it.tokenIdFiat }); assertEquals(listOf("val"), kept.single())
    }
    @Test fun tokensWithoutAPriceLoseTheirOldOne() = runTest {
        // An unreadable price is not a missing one: the last good price stands.
        response = listOf(info("xor"), info("val", usd = "not a number"), info("old", usd = null), info("unknown")); manager.updateFiat()
        assertEquals(listOf("xor", "val", "unknown"), kept.single())
    }
    @Test fun anEmptyOrForeignAnswerDeletesNothing() = runTest {
        response = emptyList(); manager.updateFiat(); response = listOf(info("unknown")); manager.updateFiat(); assertTrue(kept.isEmpty())
    }
    @Test fun malformedOrUnknownFiatRowsDoNotOverwriteValidPrices() = runTest {
        response = listOf(info("xor", usd = "not a number"), info("missing")); manager.updateFiat(); assertTrue(writes.flatten().isEmpty())
    }
    @Test fun infiniteFiatPriceIsRejected() = runTest {
        response = listOf(info("xor", usd = "Infinity")); manager.updateFiat(); assertTrue(writes.flatten().isEmpty())
    }
    @Test fun negativeFiatPriceIsRejected() = runTest {
        response = listOf(info("xor", usd = "-4.5")); manager.updateFiat(); assertTrue(writes.flatten().isEmpty())
    }
    @Test fun usdPricesAreNeverStoredAsSelectedForeignCurrency() = runTest {
        currency = SoraCurrency("JPY", "Yen", "¥"); manager.updateFiat()
        assertTrue(writes.flatten().all { it.currencyId == "USD" })
        coVerify(exactly = 1) { dao.getTokensByList(any(), "USD") }
    }
    @Test fun fiatCancellationPropagatesWithoutWrites() = runTest {
        coEvery { client.getFiatQuotes() } throws CancellationException("fixture")
        try { manager.updateFiat(); fail("cancellation expected") } catch (_: CancellationException) { }
        assertTrue(writes.isEmpty())
    }
    @Test fun fiatTransportFailureDoesNotClearStoredRows() = runTest {
        coEvery { client.getFiatQuotes() } throws IllegalStateException("offline"); manager.updateFiat(); assertTrue(writes.isEmpty())
    }
}
