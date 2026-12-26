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

package jp.co.soramitsu.feature_assets_impl.presentation.fullassetlist

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import java.io.IOException
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.presentation.screens.fullassetlist.FullAssetListViewModel
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.test_data.TestTokens
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.BDDMockito.given
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.junit.MockitoJUnitRunner

/**
 * The classic Wallet home's "Expand" opens the full asset list: visible assets worth at least one
 * unit of fiat on top, the rest below, and a search that also finds the hidden ones.
 */
@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class FullAssetListViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Mock
    private lateinit var assetsInteractor: AssetsInteractor

    @Mock
    private lateinit var router: AssetsRouter

    private val nf = NumbersFormatter()

    private val pricedXor = TestAssets.xorAsset(BigDecimal.TEN)
        .copy(token = TestTokens.xorToken.copy(fiatPrice = 2.0, fiatSymbol = "$"))
    private val valAsset = TestAssets.valAsset(BigDecimal.ONE)
    private val pswapAsset = TestAssets.pswapAsset(BigDecimal.ONE)

    private suspend fun viewModel(
        visible: Flow<List<Asset>> = flowOf(listOf(pricedXor, valAsset)),
        all: List<Asset> = listOf(pricedXor, valAsset, pswapAsset),
        notListed: Flow<List<Asset>> = flowOf(emptyList()),
    ): FullAssetListViewModel {
        given(assetsInteractor.getWhitelistAssets()).willReturn(all)
        given(assetsInteractor.subscribeAssetsVisibleOfCurAccount()).willReturn(visible)
        given(assetsInteractor.subscribeAssetsNotListedOfCurAccount()).willReturn(notListed)
        return FullAssetListViewModel(assetsInteractor, router, nf)
    }

    @Test
    fun `visible assets split at one unit of fiat and hidden ones stay out`() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.searchMode)
        assertEquals(listOf(pricedXor.token.id), state.topList.map { it.tokenId })
        assertEquals(listOf(valAsset.token.id), state.bottomList.map { it.tokenId })
        assertTrue(state.fiatSum, state.fiatSum.contains("20"))
        val toolbar = viewModel.toolbarState.value!!.basic
        assertTrue(toolbar.searchEnabled)
        assertEquals("", toolbar.searchValue)
    }

    @Test
    fun `search finds hidden assets too and sums both lists`() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onToolbarSearch("pswap")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.searchMode)
        assertTrue(state.topList.isEmpty())
        assertEquals(listOf(pswapAsset.token.id), state.bottomList.map { it.tokenId })
        assertEquals("pswap", viewModel.toolbarState.value!!.basic.searchValue)

        viewModel.onToolbarSearch("")
        advanceUntilIdle()
        assertFalse(viewModel.state.value.searchMode)
        assertEquals(listOf(pricedXor.token.id), viewModel.state.value.topList.map { it.tokenId })
    }

    @Test
    fun `a list worth under a cent totals less than a cent, never zero`() = runTest {
        // 5 XOR at $0.001
        val dust = TestAssets.xorAsset(BigDecimal("5")).copy(token = TestTokens.xorToken.copy(fiatPrice = 0.001, fiatSymbol = "$"))
        val viewModel = viewModel(visible = flowOf(listOf(dust)), all = listOf(dust))
        advanceUntilIdle()

        assertEquals("<$0.01", viewModel.state.value.fiatSum)
        assertEquals("<$0.01", viewModel.state.value.bottomList.single().assetFiatAmount)
    }

    @Test
    fun `an empty priced token beside a held token without a price shows no total, never zero`() = runTest {
        // XOR has a price and a balance of 0; 1 VAL is held and has no price. The header said "$0".
        val emptyXor = TestAssets.xorAsset(BigDecimal.ZERO).copy(token = TestTokens.xorToken.copy(fiatPrice = 2.0, fiatSymbol = "$"))
        val viewModel = viewModel(visible = flowOf(listOf(emptyXor, valAsset)), all = listOf(emptyXor, valAsset))
        advanceUntilIdle()
        assertEquals("the list's worth is unknown, not $0", "", viewModel.state.value.fiatSum)

        // Nothing is held at all: $0 is the truth and stays.
        val nothing = viewModel(visible = flowOf(listOf(emptyXor)), all = listOf(emptyXor))
        advanceUntilIdle()
        assertTrue(nothing.state.value.fiatSum, nothing.state.value.fiatSum.contains("0"))

        // The held token without a price is one Polkaswap does not list (shown on top, marked):
        // the list on screen is still not worth "$0".
        val unpricedNotListed = TestAssets.ethAsset(BigDecimal("5")).let { it.copy(token = it.token.copy(fiatPrice = null)) }
        val beside = viewModel(visible = flowOf(listOf(emptyXor)), all = listOf(emptyXor), notListed = flowOf(listOf(unpricedNotListed)))
        advanceUntilIdle()
        assertTrue(beside.state.value.topList.any { it.notListed })
        assertEquals("", beside.state.value.fiatSum)

        // All of it reserved, nothing transferable: still held, still not "$0".
        val reservedOnly = unpricedNotListed.copy(
            balance = unpricedNotListed.balance.copy(transferable = BigDecimal.ZERO, reserved = BigDecimal("5"), total = BigDecimal("5")),
        )
        val reserved = viewModel(visible = flowOf(listOf(emptyXor)), all = listOf(emptyXor), notListed = flowOf(listOf(reservedOnly)))
        advanceUntilIdle()
        assertEquals("", reserved.state.value.fiatSum)
    }

    @Test
    fun `a search that finds only holdings without a price shows no total`() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onToolbarSearch("pswap")
        advanceUntilIdle()

        assertEquals(listOf(pswapAsset.token.id), viewModel.state.value.bottomList.map { it.tokenId })
        assertEquals("no price, no total: never $0", "", viewModel.state.value.fiatSum)
    }

    @Test
    fun `a search matching a visible asset lists it on top`() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onToolbarSearch("XOR")
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.searchMode)
        assertEquals(listOf(pricedXor.token.id), state.topList.map { it.tokenId })
        assertTrue(state.bottomList.isEmpty())
        assertTrue(state.fiatSum, state.fiatSum.contains("20"))
    }

    @Test
    fun `edit opens the asset settings and a row opens its details`() = runTest {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.onAction()
        viewModel.onAssetClick(valAsset.token.id)

        verify(router).showFullAssetsSettings()
        verify(router).showAssetDetails(valAsset.token.id)
    }

    @Test
    fun `a failing balance stream keeps the empty list`() = runTest {
        val viewModel = viewModel(visible = flow { throw IOException("database closed") })
        advanceUntilIdle()

        val state = viewModel.state.value
        assertTrue(state.topList.isEmpty())
        assertTrue(state.bottomList.isEmpty())
    }

    // ETH stands for a token on Polkaswap's blacklist that the account holds.
    private val heldNotListed = TestAssets.ethAsset(BigDecimal("5"))

    @Test
    fun `a held token Polkaswap does not list is on top, marked, and opens its page`() = runTest {
        val viewModel = viewModel(notListed = flowOf(listOf(heldNotListed)))
        advanceUntilIdle()

        val state = viewModel.state.value
        assertEquals(listOf(pricedXor.token.id, heldNotListed.token.id), state.topList.map { it.tokenId })
        assertEquals(listOf(false, true), state.topList.map { it.notListed })
        assertEquals(listOf(valAsset.token.id), state.bottomList.map { it.tokenId })
        assertFalse(state.bottomList.single().notListed)

        viewModel.onAssetClick(heldNotListed.token.id)
        verify(router).showAssetDetails(heldNotListed.token.id)
    }

    @Test
    fun `search finds a held token Polkaswap does not list and keeps its mark`() = runTest {
        val viewModel = viewModel(notListed = flowOf(listOf(heldNotListed)))
        advanceUntilIdle()

        viewModel.onToolbarSearch("eth")
        advanceUntilIdle()
        assertEquals(listOf(heldNotListed.token.id), viewModel.state.value.topList.map { it.tokenId })
        assertTrue(viewModel.state.value.topList.single().notListed)

        viewModel.onToolbarSearch("pswap")
        advanceUntilIdle()
        assertTrue(viewModel.state.value.topList.isEmpty())
        assertEquals(listOf(pswapAsset.token.id), viewModel.state.value.bottomList.map { it.tokenId })
    }

    @Test
    fun `a failing stream of not listed tokens keeps the listed assets`() = runTest {
        val viewModel = viewModel(notListed = flow { throw IOException("database closed") })
        advanceUntilIdle()

        assertEquals(listOf(pricedXor.token.id), viewModel.state.value.topList.map { it.tokenId })
    }
}
