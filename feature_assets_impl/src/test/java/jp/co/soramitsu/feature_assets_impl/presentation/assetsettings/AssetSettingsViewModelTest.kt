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

package jp.co.soramitsu.feature_assets_impl.presentation.assetsettings

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.every
import io.mockk.mockkObject
import java.math.BigDecimal
import java.util.Collections
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.androidfoundation.testing.getOrAwaitValue
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.DEFAULT_ICON_URI
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_impl.presentation.screens.fullassetsettings.FullAssetSettingsViewModel
import jp.co.soramitsu.feature_assets_impl.presentation.states.AssetSettingsState
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.test_data.TestTokens.daiToken
import jp.co.soramitsu.test_data.TestTokens.ethToken
import jp.co.soramitsu.test_data.TestTokens.pswapToken
import jp.co.soramitsu.test_data.TestTokens.valToken
import jp.co.soramitsu.test_data.TestTokens.xorToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.BDDMockito.given
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.junit.MockitoJUnitRunner

@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class AssetSettingsViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Mock
    private lateinit var assetsInteractor: AssetsInteractor

    @Mock
    private lateinit var router: AssetsRouter

    private val account = SoraAccount("wallet-a", "A")
    private val mockedUri = DEFAULT_ICON_URI

    private val nf = NumbersFormatter()

    private lateinit var viewModel: FullAssetSettingsViewModel

    @Before
    fun setUp() = runTest {
        mockkObject(AssetHolder)
        every { AssetHolder.knownCount() } returns 5
    }

    private suspend fun setUpStartList(
        vis: List<Boolean> = listOf(
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
            true,
        )
    ): List<Asset> {
        val assets = startList(vis)
        given(assetsInteractor.getCurSoraAccount()).willReturn(account)
        given(assetsInteractor.getWhitelistAssets(account)).willReturn(assets)
        viewModel = FullAssetSettingsViewModel(assetsInteractor, router, nf)
        viewModel.onScreenResumed()
        return assets
    }

    @Test
    fun `init check`() = runTest {
        setUpStartList()
        advanceUntilIdle()
        val state = viewModel.settingsState.getOrAwaitValue(4)
        assertEquals(9, state.size)
    }

    @Test
    fun `check visibility on after change position`() = runTest {
        val list = setUpStartList(listOf(true, true, true, true, true, false, false, false, false))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token2_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 5, 6)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility on after change position 2`() = runTest {
        val list =
            setUpStartList(listOf(true, true, false, false, true, false, false, false, false))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[2])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("0x0200050000000000000000000000000000000000000000000000000000000000"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 6, 7)
            Collections.swap(it, 5, 6)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility on after change position 3`() = runTest {
        val list = setUpStartList(listOf(true, true, true, true, true, true, false, false, false))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 5, 6)
            Collections.swap(it, 6, 7)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility on after change position 4`() = runTest {
        val list = setUpStartList(listOf(true, true, true, true, true, false, true, false, true))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[8])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token4_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 6, 7)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility on after change position 5`() = runTest {
        val list = setUpStartList(listOf(true, true, true, true, true, true, true, true, false))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[8])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token4_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 5, 6)
            Collections.swap(it, 6, 7)
            Collections.swap(it, 7, 8)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility on after change position 6`() = runTest {
        val list = setUpStartList(listOf(true, true, true, true, true, false, false, false, false))
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[8])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOn(listOf("token4_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position`() = runTest {
        val list = setUpStartList()
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 6, 7)
            Collections.swap(it, 7, 8)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position 2`() = runTest {
        val list = setUpStartList()
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token3_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 7, 8)
            Collections.swap(it, 6, 7)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position 3`() = runTest {
        val list = setUpStartList()
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token3_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 7, 8)
            Collections.swap(it, 6, 7)
            Collections.swap(it, 5, 6)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position 3 all`() = runTest {
        val list = setUpStartList()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[8])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token4_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position 4 all`() = runTest {
        val list = setUpStartList()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[0])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("0x0200000000000000000000000000000000000000000000000000000000000000"), account)
        viewModel.onFavoriteClick(mappedModels[1])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("0x0200040000000000000000000000000000000000000000000000000000000000"), account)
        viewModel.onFavoriteClick(mappedModels[2])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("0x0200050000000000000000000000000000000000000000000000000000000000"), account)
        viewModel.onFavoriteClick(mappedModels[3])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("0x0200060000000000000000000000000000000000000000000000000000000000"), account)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[8])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token4_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `check visibility after change position 3 order`() = runTest {
        val list = setUpStartList()
        advanceUntilIdle()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token3_id"), account)
        viewModel.onFavoriteClick(mappedModels[5])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token_id"), account)
        viewModel.onFavoriteClick(mappedModels[6])
        advanceUntilIdle()
        verify(assetsInteractor).tokenFavoriteOff(listOf("token2_id"), account)
        viewModel.onAction()
        advanceUntilIdle()
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 7, 8)
            Collections.swap(it, 6, 7)
            Collections.swap(it, 5, 6)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `change position`() = runTest {
        val list = setUpStartList()
        advanceUntilIdle()
        val v = viewModel.assetPositionChanged(0, 1)
        advanceUntilIdle()
        assertEquals(false, v)

        val res = viewModel.assetPositionChanged(6, 7)
        advanceUntilIdle()
        val ld = viewModel.settingsState.getOrAwaitValue()
        assertEquals("token3_id", ld[6].token.id)
        assertEquals("token2_id", ld[7].token.id)
        assertEquals(true, res)
        val map = list.map { it.token.id }.let {
            Collections.swap(it, 6, 7)
            it
        }.mapIndexed { index, s -> s to index }.toMap()
        verify(assetsInteractor).updateAssetPositions(map, account)
    }

    @Test
    fun `click back`() = runTest {
        setUpStartList()
        viewModel.onAction()
        advanceUntilIdle()
        verify(router).popBackStackFragment()
    }

    @Test
    fun `click done`() = runTest {
        setUpStartList()
        viewModel.onAction()
        advanceUntilIdle()
        verify(router).popBackStackFragment()
    }

    @Test
    fun `check changed`() = runTest {
        val list = setUpStartList()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[0])
        advanceUntilIdle()
        viewModel.onAction()
        advanceUntilIdle()
        verify(router).popBackStackFragment()
    }

    @Test
    fun `check changed add remove`() = runTest {
        val list = setUpStartList()
        val mappedModels = mapModels(list)
        viewModel.onFavoriteClick(mappedModels[0])
        advanceUntilIdle()
        viewModel.onFavoriteClick(mappedModels[1])
        advanceUntilIdle()
        viewModel.onAction()
        advanceUntilIdle()
        verify(router).popBackStackFragment()
    }

    @Test
    fun `favorite move back`() = runTest {
        val list = setUpStartList()
        val mappedModels = mapModels(list)
        advanceUntilIdle()
        val before = viewModel.settingsState.getOrAwaitValue()
        assertTrue(before.all { it.favorite })
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        val mid = viewModel.settingsState.getOrAwaitValue()
        assertFalse(mid[7].favorite)
        assertTrue(mid[8].favorite)
        val v = viewModel.assetPositionChanged(7, 8)
        advanceUntilIdle()
        Collections.swap(mappedModels, 7, 8)
        val pos = viewModel.settingsState.getOrAwaitValue()
        assertTrue(v)
        assertEquals("token4_id", pos[7].token.id)
        assertEquals("token3_id", pos[8].token.id)
        viewModel.onFavoriteClick(mappedModels[7])
        advanceUntilIdle()
        val after = viewModel.settingsState.getOrAwaitValue()
        assertFalse(after[7].favorite)
        assertFalse(after[8].favorite)
    }

    private fun startList(visibility: List<Boolean>) = listOf(
        Asset(
            xorToken,
            visibility[0],
            1,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            valToken,
            visibility[1],
            2,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            pswapToken,
            visibility[2],
            3,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            daiToken,
            visibility[3],
            4,
            TestAssets.balance(BigDecimal.ONE),
            true
        ),
        Asset(
            ethToken,
            visibility[4],
            5,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            Token(
                "token_id",
                "token name",
                "token symbol",
                18,
                true,
                mockedUri,
                null,
                null,
                null
            ),
            visibility[5],
            6,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            Token(
                "token2_id",
                "token2 name",
                "token2 symbol",
                18,
                true,
                mockedUri,
                null,
                null,
                null
            ),
            visibility[6],
            7,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            Token(
                "token3_id",
                "token3 name",
                "token3 symbol",
                18,
                true,
                mockedUri,
                null,
                null,
                null
            ),
            visibility[7],
            8,
            TestAssets.balance(BigDecimal.ONE),
            true,
        ),
        Asset(
            Token(
                "token4_id",
                "token4 name",
                "token4 symbol",
                18,
                true,
                mockedUri,
                null,
                null,
                null
            ),
            visibility[8],
            9,
            TestAssets.balance(BigDecimal.ONE),
            true,
        )
    )

    private fun mapModels(list: List<Asset>) = list.map {
        AssetSettingsState(
            it.token,
            it.token.printBalance(it.balance.transferable, nf, 8),
            it.token.symbol,
            it.favorite,
            it.visibility,
            fiat = 0.0,
        )
    }
}
