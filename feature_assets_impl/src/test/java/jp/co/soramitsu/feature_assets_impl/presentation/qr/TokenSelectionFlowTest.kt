package jp.co.soramitsu.feature_assets_impl.presentation.qr

import androidx.lifecycle.ViewModelStore
import io.mockk.*
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.selectsearchtoken.*
import jp.co.soramitsu.test_data.TestAssets
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import java.math.BigDecimal
import java.util.Locale

/** Token selection uses the current account snapshot and intersects query with allowed IDs. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TokenSelectionFlowTest {
    @get:Rule val main = MainCoroutineRule()
    private val interactor = mockk<AssetsInteractor>()
    private val store = ViewModelStore()
    private val xor = TestAssets.xorAsset(BigDecimal.TEN).let { it.copy(token = it.token.copy(id = "xor-id", name = "SORA", symbol = "XOR")) }
    private val valAsset = TestAssets.valAsset(BigDecimal("5")).let { it.copy(token = it.token.copy(id = "val-id", name = "Validator", symbol = "VAL")) }
    private val assets = MutableStateFlow(listOf(xor, valAsset))
    @Before fun setup() { every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets }
    @After fun cleanup() { store.clear() }
    private fun vm() = SelectSearchTokenViewModel(interactor, NumbersFormatter()).also { store.put("vm", it) }
    private fun ids(vm: SelectSearchTokenViewModel) = vm.state.value.list.map { it.tokenId }
    @Test fun firstSnapshotKeepsAssetOrderAndTransferableBalances() = runTest {
        val vm = vm(); runCurrent(); assertEquals(listOf("xor-id", "val-id"), ids(vm))
        assertEquals(listOf("10 XOR", "5 VAL"), vm.state.value.list.map { it.assetAmount })
    }
    @Test fun nameSearchIsCaseInsensitive() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("VALIDATOR", emptyList()))
        assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun symbolSearchIsCaseInsensitive() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("xOr", emptyList()))
        assertEquals(listOf("xor-id"), ids(vm))
    }
    @Test fun exactIdentifierCanBeSearched() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("VAL-ID", emptyList()))
        assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun allowedIdentifiersExcludeOtherAssets() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("", listOf("val-id")))
        assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun queryCannotReintroduceAnExcludedToken() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("XOR", listOf("val-id")))
        assertTrue(ids(vm).isEmpty())
    }
    @Test fun unknownAllowedIdentifiersDoNotFallBackToAllAssets() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("", listOf("unavailable")))
        assertTrue(ids(vm).isEmpty())
    }
    @Test fun repeatedAllowedIdentifiersDoNotDuplicateRows() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("", listOf("val-id", "val-id")))
        assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun querySetBeforeInitialSnapshotIsPreserved() = runTest {
        val vm = vm(); vm.onFilterChange(SearchTokenFilter("val", emptyList())); runCurrent()
        assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun accountSnapshotChangeRemovesPreviousWalletAssets() = runTest {
        val vm = vm(); runCurrent(); assets.value = listOf(valAsset); runCurrent(); assertEquals(listOf("val-id"), ids(vm))
    }
    @Test fun balanceUpdateKeepsTheCurrentFilterAndRefreshesAmount() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("val", emptyList()))
        assets.value = listOf(xor, valAsset.copy(balance = valAsset.balance.copy(transferable = BigDecimal("2")))); runCurrent()
        assertEquals(listOf("val-id"), ids(vm)); assertEquals("2 VAL", vm.state.value.list.single().assetAmount)
    }
    @Test fun blankQueryClearsTextSearchButPreservesAllowedIdentifiers() = runTest {
        val vm = vm(); runCurrent(); vm.onFilterChange(SearchTokenFilter("missing", listOf("xor-id")))
        vm.onFilterChange(SearchTokenFilter("  ", listOf("xor-id"))); assertEquals(listOf("xor-id"), ids(vm))
    }
    @Test fun clearingScreenStopsFurtherAccountUpdates() = runTest {
        val vm = vm(); runCurrent(); val previous = vm.state.value; store.clear(); assets.value = emptyList(); runCurrent()
        assertSame(previous, vm.state.value)
    }

    @Test fun pastedIdentifierKeepsBothPrecisionAndDuplicateTickerWarning() = runTest {
        val exact = BigDecimal("12.000000000000000001")
        val other = xor.copy(token = xor.token.copy(id = "other-id", symbol = "xor"))
        assets.value = listOf(xor.copy(balance = xor.balance.copy(transferable = exact)), other)
        val vm = vm()
        runCurrent()
        val query = SearchTokenFilter("  XOR-ID\n", emptyList())
        vm.onFilterChange(query)
        assertEquals(query, vm.state.value.appliedFilter)
        assertEquals(listOf("xor-id"), ids(vm))
        assertEquals("12.000000000000000001 XOR", vm.state.value.list.single().assetAmount)
        assertEquals(setOf("XOR"), vm.state.value.ambiguousSymbols)
        assets.value = listOf(xor)
        runCurrent()
        assertTrue(vm.state.value.ambiguousSymbols.isEmpty())
    }

    @Test fun editingAQueryReusesRowsUntilANewBalanceArrives() = runTest {
        val priced = xor.copy(token = xor.token.copy(fiatPrice = 2.0, fiatSymbol = "$"))
        assets.value = listOf(priced, valAsset)
        val vm = vm()
        runCurrent()
        val original = vm.state.value.list.first()
        assertEquals("$20", original.assetFiatAmount)
        for (text in listOf(" x ", "Xo", "XOR-ID", "", "sora")) {
            vm.onFilterChange(SearchTokenFilter(text, emptyList()))
            assertSame(original, vm.state.value.list.first())
            assertEquals(text, vm.state.value.appliedFilter.filter)
        }
        assets.value = listOf(priced.copy(balance = TestAssets.lockedBalance(BigDecimal.ONE, BigDecimal.TEN)))
        runCurrent()
        val replacement = vm.state.value.list.single()
        assertEquals("1 XOR", replacement.assetAmount)
        assertEquals("10 XOR", replacement.frozenAmount)
        assertEquals("$2", replacement.assetFiatAmount)
    }

    @Test fun anEditedAllowedListOnlyAppliesWhenResubmitted() = runTest {
        val allowed = mutableListOf("val-id")
        val filter = SearchTokenFilter("", allowed)
        val vm = vm()
        vm.onFilterChange(filter)
        runCurrent()
        allowed.clear()
        assets.value = listOf(valAsset, xor)
        runCurrent()
        assertEquals(listOf("val-id"), vm.state.value.appliedFilter.tokenIds)
        assertEquals(listOf("val-id"), ids(vm))
        vm.onFilterChange(filter.copy(restrictToTokenIds = true))
        assertTrue(ids(vm).isEmpty())
        vm.onFilterChange(filter)
        assertEquals(listOf("val-id", "xor-id"), ids(vm))
    }

    @Test fun aPendingFilterNeverPresentsRowsFromThePreviousSelection() = runTest {
        val vm = vm()
        runCurrent()
        val restricted = SearchTokenFilter("", listOf("val-id"), restrictToTokenIds = true)
        val initial = vm.state.value.forFilter(restricted)
        assertTrue(initial.loading)
        assertTrue(initial.list.isEmpty())
        vm.onFilterChange(restricted)
        val applied = vm.state.value.forFilter(restricted)
        assertFalse(applied.loading)
        assertEquals("val-id", applied.list.single().tokenId)

        for (pending in listOf(
            restricted.copy(tokenIds = emptyList()),
            restricted.copy(tokenIds = listOf("xor-id")),
            restricted.copy(filter = "missing"),
        )) {
            val displayed = applied.forFilter(pending)
            assertTrue(displayed.loading)
            assertTrue(displayed.list.isEmpty())
        }
    }

    @Test fun refreshPreservesOnlyUnchangedRowsAndFollowsTheNewOrdering() = runTest {
        val vm = vm()
        runCurrent()
        val initial = vm.state.value.list
        val repriced = xor.copy(token = xor.token.copy(name = "Renamed", fiatPrice = 5.0, fiatSymbol = "€"))
        assets.value = listOf(valAsset.copy(), repriced)
        runCurrent()
        assertEquals(listOf("val-id", "xor-id"), ids(vm))
        assertSame(initial.last(), vm.state.value.list.first())
        assertNotSame(initial.first(), vm.state.value.list.last())
        vm.onFilterChange(SearchTokenFilter("renamed", emptyList()))
        assertEquals("€50", vm.state.value.list.single().assetFiatAmount)
        vm.onFilterChange(SearchTokenFilter("SORA", emptyList()))
        assertTrue(ids(vm).isEmpty())
    }

    @Test fun aChangedRestrictionRecomputesDuplicateSymbolsBeforeTextSearch() = runTest {
        val other = xor.copy(token = xor.token.copy(id = "another", symbol = "xor"))
        assets.value = listOf(xor, other)
        val vm = vm()
        runCurrent()
        vm.onFilterChange(SearchTokenFilter("xor-id", listOf("xor-id")))
        assertEquals(listOf("xor-id"), ids(vm))
        assertTrue(vm.state.value.ambiguousSymbols.isEmpty())
        vm.onFilterChange(SearchTokenFilter("xor-id", listOf("another", "xor-id")))
        assertEquals(listOf("xor-id"), ids(vm))
        assertEquals(setOf("XOR"), vm.state.value.ambiguousSymbols)
    }

    @Test fun anUnrenderedMatchUsesTheSameBalanceSnapshotAndItsOwnPrecision() = runTest {
        val first = xor.copy(
            token = xor.token.copy(precision = 2, fiatPrice = 2.0, fiatSymbol = "$"),
            balance = xor.balance.copy(transferable = BigDecimal("3.14159"), total = BigDecimal("3.14159")),
        )
        assets.value = listOf(first, valAsset)
        val vm = vm()
        vm.onFilterChange(SearchTokenFilter("val", emptyList()))
        runCurrent()
        first.balance = valAsset.balance
        vm.onFilterChange(emptySearchTokenFilter)
        assertEquals("3.14 XOR", vm.state.value.list.first().assetAmount)
        assertEquals("$6.28", vm.state.value.list.first().assetFiatAmount)
        vm.onFilterChange(SearchTokenFilter("xor", emptyList()))
        assertEquals("3.14 XOR", vm.state.value.list.single().assetAmount)
    }

    @Test fun malformedAndConflictingRowsAreNeverSelectableAndRecoverOnTheNextSnapshot() = runTest {
        val conflict = xor.copy(balance = valAsset.balance)
        val invalid = listOf(-1, 256).map { xor.copy(token = xor.token.copy(id = "bad-$it", precision = it)) }
        assets.value = invalid + listOf(xor, valAsset, conflict, xor, xor.copy(token = xor.token.copy(id = " ")))
        val vm = vm()
        runCurrent()
        assertEquals(listOf("val-id"), ids(vm))
        vm.onFilterChange(SearchTokenFilter("xor", emptyList()))
        assertTrue(ids(vm).isEmpty())
        assets.value = listOf(xor, valAsset)
        runCurrent()
        assertEquals(listOf("xor-id"), ids(vm))
    }

    @Test fun localeChangesDiscardFormattedRows() = runTest {
        val original = Locale.getDefault()
        val display = Locale.getDefault(Locale.Category.DISPLAY)
        val format = Locale.getDefault(Locale.Category.FORMAT)
        try {
            Locale.setDefault(Locale.US)
            val vm = vm()
            runCurrent()
            val first = vm.state.value.list.first()
            Locale.setDefault(Locale.forLanguageTag("ar"))
            vm.onFilterChange(SearchTokenFilter("xor", emptyList()))
            val updated = vm.state.value.list.single()
            assertNotSame(first, updated)
            assertEquals(xor.printBalance(NumbersFormatter()), updated.assetAmount)
        } finally {
            Locale.setDefault(original)
            Locale.setDefault(Locale.Category.DISPLAY, display)
            Locale.setDefault(Locale.Category.FORMAT, format)
        }
    }
}
