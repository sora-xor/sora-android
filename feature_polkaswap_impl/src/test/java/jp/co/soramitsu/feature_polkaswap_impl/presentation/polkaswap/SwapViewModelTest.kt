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

package jp.co.soramitsu.feature_polkaswap_impl.presentation.polkaswap

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.androidfoundation.testing.anyNonNull
import jp.co.soramitsu.androidfoundation.testing.getOrAwaitValue
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.DuplicateWaitingTransactionException
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.domain.NetworkFeeUnavailable
import jp.co.soramitsu.common.domain.PoolDex
import jp.co.soramitsu.common.domain.TransactionChainFailure
import jp.co.soramitsu.common.domain.TransactionNodeRefusal
import jp.co.soramitsu.common.domain.TransactionOutcome
import jp.co.soramitsu.common.network.BoundedHttpTextException
import jp.co.soramitsu.common.presentation.compose.states.ButtonState
import jp.co.soramitsu.common.presentation.transaction.TransactionResultBadge
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.AssetItemCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.mapAssetsToCardState
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_assets_api.presentation.TransactionScreen
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.SwapInteractor
import jp.co.soramitsu.feature_polkaswap_api.domain.model.SwapDetails
import jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap.SwapViewModel
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.WalletInteractor
import jp.co.soramitsu.test_data.PolkaswapTestData
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.test_data.TestTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyDouble
import org.mockito.BDDMockito.given
import org.mockito.Mock
import org.mockito.junit.MockitoJUnitRunner
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.whenever
import org.mockito.kotlin.verify as kVerify
import org.mockito.kotlin.willSuspendableAnswer

@FlowPreview
@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class SwapViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Mock
    private lateinit var assetsInteractor: AssetsInteractor

    @Mock
    private lateinit var walletInteractor: WalletInteractor

    @Mock
    private lateinit var swapInteractor: SwapInteractor

    private val numbersFormatter: NumbersFormatter = NumbersFormatter()

    @Mock
    private lateinit var resourceManager: ResourceManager

    private lateinit var viewModel: SwapViewModel

    private lateinit var assets: List<Asset>

    @Mock
    private lateinit var assetsRouter: AssetsRouter

    private val networkFee = BigDecimal.TEN

    /** When set, the fee query fails with it (for example while the SORA endpoint is down). */
    private var feeFailure: Throwable? = null

    private val assetsListItems: List<AssetItemCardState> by lazy {
        mapAssetsToCardState(assets, numbersFormatter)
    }

    private suspend fun initViewModel(
        xorBalance: BigDecimal = BigDecimal.ONE,
        valBalance: BigDecimal = BigDecimal.ONE,
        pswapBalance: BigDecimal = BigDecimal.ONE,
        firstTokenId: String? = null,
        secondTokenId: String? = null,
        emptyCatalog: Boolean = false,
        poolUpdates: Flow<String> = flowOf(""),
        valPrecision: Int = TestTokens.valToken.precision,
    ) = runTest {
        assets = if (emptyCatalog) emptyList() else listOf(
            TestAssets.xorAsset(xorBalance),
            TestAssets.valAsset(valBalance).let { it.copy(token = it.token.copy(precision = valPrecision)) },
            TestAssets.pswapAsset(pswapBalance)
        )
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(flowOf(assets))
        given(
            assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = any(),
                xorChange = anyOrNull(),
            )
        ).willReturn(false)

        setUpAfterViewModelInit(poolUpdates)
        viewModel = SwapViewModel(
            assetsInteractor,
            walletInteractor,
            swapInteractor,
            numbersFormatter,
            resourceManager,
            assetsRouter,
            firstTokenId ?: TestAssets.xorAsset().token.id,
            secondTokenId ?: "",
        )
    }

    private fun setUpAfterViewModelInit(poolUpdates: Flow<String>) = runTest {
        given(swapInteractor.observeSwap()).willReturn(
            flow {
                emit(true)
            }
        )
        given(swapInteractor.observeSelectedMarket()).willReturn(
            flow {
                emit(Market.TBC)
            }
        )
        given(swapInteractor.observePoolReserves()).willReturn(poolUpdates)
        given(walletInteractor.getFeeToken()).willReturn(TestTokens.xorToken)
        given(swapInteractor.fetchSwapNetworkFee(anyNonNull())).willAnswer {
            feeFailure?.let { throw it }
            networkFee
        }
        given(swapInteractor.getPolkaswapDisclaimerVisibility()).willReturn(flowOf(true))
        given(resourceManager.getString(R.string.choose_tokens)).willReturn("Choose token")
        given(resourceManager.getString(R.string.wallet_assets_unavailable)).willReturn("Assets unavailable")
        given(resourceManager.getString(R.string.balance_unavailable)).willReturn("Balance unavailable")
        given(resourceManager.getString(R.string.common_confirm)).willReturn("Confirm")
        given(resourceManager.getString(R.string.common_enter_amount)).willReturn("Enter amount")
        given(resourceManager.getString(R.string.polkaswap_pool_not_created)).willReturn("Pool not created")
        given(resourceManager.getString(R.string.review)).willReturn("Review")
        given(resourceManager.getString(R.string.polkaswap_insufficient_balance)).willReturn("Insufficient balance")
        given(resourceManager.getString(R.string.polkaswap_insufficient_liqudity)).willReturn("Insufficient liquidity")
        given(resourceManager.getString(R.string.polkaswap_output_estimated)).willReturn("Receive at least %s")
        given(resourceManager.getString(R.string.polkaswap_input_estimated)).willReturn("Pay at most %s")
    }

    @Test
    fun `missing asset catalog keeps swap visible and disabled`() = runTest {
        initViewModel(emptyCatalog = true)
        advanceUntilIdle()
        val state = viewModel.swapMainState.value
        assertEquals(null, state.tokenFromState)
        assertEquals(null, state.tokenToState)
        org.junit.Assert.assertTrue(state.assetCatalogUnavailable)
        assertEquals("Assets unavailable", state.swapButtonState.text)
        assertFalse(state.swapButtonState.enabled)
        assertFalse(state.confirmButtonState.enabled)
        kVerify(assetsInteractor, org.mockito.kotlin.never()).getAssetOrThrow(any())
    }

    @Test
    fun `missing preselection keeps active tokens available until that token appears`() = runTest {
        val pending = TestAssets.valAsset().let { it.copy(token = it.token.copy(id = "pending")) }
        initViewModel(secondTokenId = pending.token.id)
        advanceUntilIdle()
        assertFalse(viewModel.swapMainState.value.assetCatalogUnavailable)
        assertNull(viewModel.swapMainState.value.tokenToState)
        viewModel.toCardClicked()
        assertEquals(assets.drop(1).map { it.token.id }, viewModel.swapTokensFilter.value.tokenIds)

        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(flowOf(assets + pending))
        viewModel.retryAssets()
        advanceUntilIdle()
        assertEquals(pending.token, viewModel.swapMainState.value.tokenToState?.token)
        kVerify(assetsInteractor, org.mockito.kotlin.never()).getAssetOrThrow(any())
    }

    @Test
    fun `retry restores assets and keeps the pay token out of the open receive picker`() = runTest {
        initViewModel(emptyCatalog = true)
        advanceUntilIdle()
        viewModel.toCardClicked()
        assertTrue(viewModel.swapTokensFilter.value.tokenIds.isEmpty())
        val xor = TestAssets.xorAsset()
        val other = TestAssets.valAsset()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(flowOf(listOf(xor, other)))

        viewModel.retryAssets()
        advanceUntilIdle()

        kVerify(assetsInteractor).updateBalanceVisibleAssets()
        val state = viewModel.swapMainState.value
        assertFalse(state.assetCatalogUnavailable)
        assertFalse(state.refreshingAssets)
        assertEquals(xor.token.id, state.tokenFromState?.token?.id)
        assertEquals(listOf(other.token.id), viewModel.swapTokensFilter.value.tokenIds)
        assertFalse(state.confirmButtonState.enabled)
    }

    @Test
    fun init() = runTest {
        initViewModel()
        advanceUntilIdle()
        val buttonState = ButtonState(text = "Choose token", enabled = false, loading = false)
        viewModel.swapMainState.value.slippage.let {
            assertEquals(0.5, it, 0.1)
        }
        viewModel.navigationDisclaimerEvent.getOrAwaitValue()

        assertEquals(buttonState, viewModel.swapMainState.value.swapButtonState)
    }

    @Test
    fun `preselected VAL to XOR loads markets and can review a quote`() = runTest {
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willReturn(
                SwapDetails(
                    BigDecimal.TEN,
                    BigDecimal.ONE,
                    BigDecimal.ONE,
                    BigDecimal.ONE,
                    networkFee,
                    PoolDex(0, TestTokens.xorToken.id, "XOR"),
                    null,
                )
            )

        initViewModel(
            xorBalance = BigDecimal("100"),
            valBalance = BigDecimal("100"),
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
        )
        advanceUntilIdle()

        kVerify(swapInteractor).fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id)
        kVerify(assetsInteractor, org.mockito.kotlin.never()).getAssetOrThrow(any())
        assertEquals("Enter amount", viewModel.swapMainState.value.swapButtonState.text)

        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()

        assertEquals(BigDecimal.TEN, viewModel.swapMainState.value.tokenToState?.amount)
        assertEquals("Review", viewModel.swapMainState.value.swapButtonState.text)
        assertTrue(viewModel.swapMainState.value.swapButtonState.enabled)

        val quote = viewModel.swapMainState.value
        viewModel.fromCardClicked()
        viewModel.fromAssetSelected(TestTokens.valToken.id)
        advanceUntilIdle()
        viewModel.toCardClicked()
        viewModel.toAssetSelected(TestTokens.xorToken.id)
        advanceUntilIdle()
        assertEquals(quote, viewModel.swapMainState.value)
        kVerify(swapInteractor).calcDetails(any(), any(), any(), any(), any(), anyDouble())
        kVerify(swapInteractor).fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id)
    }

    @Test
    fun `token cards without a fiat price show the balance without empty parentheses`() = runTest {
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))

        // The test tokens have no fiat price, as every token has while the price feed is down.
        initViewModel(
            xorBalance = BigDecimal("100"),
            valBalance = BigDecimal("2.5"),
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
        )
        advanceUntilIdle()

        assertEquals("2.5", viewModel.swapMainState.value.tokenFromState?.balance)
        assertEquals("100", viewModel.swapMainState.value.tokenToState?.balance)
    }

    @Test
    fun `repeated confirmation submits a swap only once while pending`() = runTest {
        val submitted = CompletableDeferred<TransactionOutcome>()
        doSuspendableAnswer { submitted.await() }.whenever(swapInteractor)
            .swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willReturn(
                SwapDetails(
                    BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                    networkFee, PoolDex(0, TestTokens.xorToken.id, "XOR"), null,
                )
            )
        initViewModel(
            xorBalance = BigDecimal("100"),
            valBalance = BigDecimal("100"),
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
        )
        advanceUntilIdle()
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
        // The swap screen is in front, so the transaction page opens when the result arrives.
        pageOpens { true }
        viewModel.onScreenResumed()

        viewModel.onConfirmClicked()
        viewModel.onConfirmClicked()
        advanceUntilIdle()
        assertTrue(viewModel.swapMainState.value.confirmButtonState.loading)
        submitted.complete(TransactionOutcome.Confirmed("swap-hash", "0xblock"))
        advanceUntilIdle()

        kVerify(swapInteractor, times(1))
            .swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
        kVerify(assetsRouter, times(1)).showTxResult("swap-hash", TransactionScreen.SWAP)
        assertFalse(viewModel.swapMainState.value.confirmButtonState.loading)
    }

    // A swap that was not sent (the store version returned no transaction hash for it) leaves
    // Confirm available again after the quote is refreshed.
    @Test
    fun `swap that was not sent can be retried after refreshing the quote`() = runTest {
        stubOutcomeTexts()
        var attempts = 0
        given(swapInteractor.swap(any(), any(), any(), any(), any(), any(), any(), any(), any()))
            .willAnswer {
                attempts += 1
                if (attempts == 1) throw BoundedHttpTextException("BOUNDED_HTTP_IO")
                TransactionOutcome.Confirmed("retry-hash", "0xblock")
            }
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willReturn(
                SwapDetails(
                    BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                    networkFee, PoolDex(0, TestTokens.xorToken.id, "XOR"), null,
                )
            )
        initViewModel(
            xorBalance = BigDecimal("100"),
            valBalance = BigDecimal("100"),
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
        )
        advanceUntilIdle()
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        pageOpens { true }
        viewModel.onScreenResumed()
        viewModel.onConfirmClicked()
        advanceUntilIdle()
        kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())

        viewModel.onFromAmountChange(BigDecimal("2"))
        advanceUntilIdle()
        assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
        viewModel.onConfirmClicked()
        advanceUntilIdle()

        kVerify(swapInteractor, times(2))
            .swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
        kVerify(assetsRouter).showTxResult("retry-hash", TransactionScreen.SWAP)
    }

    @Test
    fun `reversing XOR to VAL reloads markets for VAL to XOR`() = runTest {
        given(swapInteractor.fetchAvailableSources(TestTokens.xorToken.id, TestTokens.valToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.TBC))
        initViewModel(
            firstTokenId = TestTokens.xorToken.id,
            secondTokenId = TestTokens.valToken.id,
        )
        advanceUntilIdle()

        viewModel.onTokensSwapClick()
        advanceUntilIdle()

        kVerify(swapInteractor).fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id)
        viewModel.onMarketClick()
        assertEquals(
            listOf(Market.SMART, Market.TBC),
            viewModel.swapMainState.value.selectMarketState?.second,
        )
        assertEquals("Enter amount", viewModel.swapMainState.value.swapButtonState.text)
    }

    @Test
    fun `empty markets are retried on the next block after pool sync`() = runTest {
        val poolUpdates = MutableSharedFlow<String>()
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(null)
        initViewModel(
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
            poolUpdates = poolUpdates,
        )
        advanceUntilIdle()
        assertEquals("Pool not created", viewModel.swapMainState.value.swapButtonState.text)

        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willReturn(setOf(Market.SMART, Market.XYK))
        clearInvocations(swapInteractor)
        poolUpdates.emit("next block")
        advanceUntilIdle()

        kVerify(swapInteractor)
            .fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id)
        assertEquals("Enter amount", viewModel.swapMainState.value.swapButtonState.text)
    }

    @Test
    fun fromAndToAssetsSelected() = runTest {
        initViewModel()
        advanceUntilIdle()
        val fromAsset = assetsListItems.first()
        val toAsset = assetsListItems[1]

        viewModel.fromAssetSelected(fromAsset.tokenId)
        advanceUntilIdle()
        assertEquals(viewModel.swapMainState.value.tokenFromState?.token, assets[0].token)
        assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)

        viewModel.toAssetSelected(toAsset.tokenId)
        advanceUntilIdle()
        assertEquals(viewModel.swapMainState.value.tokenToState?.token, assets[1].token)
        assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)
    }

    @Test
    fun fromInputPercentCalledWithLowBalance() = runTest {
        initViewModel()
        given(
            swapInteractor.fetchAvailableSources(
                assetsListItems.first().tokenId,
                assetsListItems.last().tokenId,
            )
        ).willReturn(
            setOf(Market.SMART)
        )
        given(
            swapInteractor.checkSwapBalances(
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
            )
        ).willReturn(TestTokens.xorToken)
        given(
            swapInteractor.calcDetails(
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyDouble(),
            )
        ).willReturn(
            SwapDetails(
                BigDecimal("0.02"),
                BigDecimal("12.2"),
                BigDecimal("18.3"),
                BigDecimal("22.33"),
                networkFee,
                PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId),
                null,
            )
        )
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(100)
        advanceUntilIdle()
        assertEquals(BigDecimal.ONE, viewModel.swapMainState.value.tokenFromState?.amount)
        val btn = viewModel.swapMainState.value.swapButtonState
        assertEquals("Insufficient balance", btn.text)
        assertEquals(false, btn.enabled)
    }

    @Test
    fun fromInputPercentCalledWithXor() = runTest {
        initViewModel(xorBalance = 100.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(100)
        assertEquals(BigDecimal(90.0), viewModel.swapMainState.value.tokenFromState?.amount)
    }

    @Test
    fun fromInputPercentHalfCalledWithXor() = runTest {
        initViewModel(xorBalance = 100.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(50)
        assertEquals(BigDecimal(50.0).setScale(18), viewModel.swapMainState.value.tokenFromState?.amount)
    }

    @Test
    fun `percent click 50 balance 16 amount less then fee`() = runTest {
        initViewModel(xorBalance = 16.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(50)
        assertEquals(BigDecimal(8.0).setScale(18), viewModel.swapMainState.value.tokenFromState?.amount)
    }

    @Test
    fun `percent click 50 balance 50`() = runTest {
        initViewModel(xorBalance = 50.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(50)
        assertEquals(BigDecimal(25).setScale(18), viewModel.swapMainState.value.tokenFromState?.amount)
    }

    @Test
    fun `percent click 50 balance val 100`() = runTest {
        initViewModel(xorBalance = 100.toBigDecimal(), valBalance = 100.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems[1].tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(100)
        assertEquals(BigDecimal(100.0), viewModel.swapMainState.value.tokenFromState?.amount)
    }

    @Test
    fun `onTokensSwapClicked called`() = runTest {
        initViewModel(xorBalance = 100.toBigDecimal(), valBalance = 100.toBigDecimal())
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems[1].tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.onTokensSwapClick()
        assertEquals(assetsListItems.last().tokenId, viewModel.swapMainState.value.tokenFromState?.token?.id)
        assertEquals(assetsListItems[1].tokenId, viewModel.swapMainState.value.tokenToState?.token?.id)
    }

    @Test
    fun `WHEN user enters amount starting with XOR EXPECT transaction reminder is checked`() =
        runTest {
            initViewModel(
                firstTokenId = PolkaswapTestData.XOR_ASSET.token.id,
                secondTokenId = PolkaswapTestData.VAL_ASSET.token.id
            )

            advanceUntilIdle()

            viewModel.onFromAmountChange(BigDecimal.ONE)

            advanceUntilIdle()

            kVerify(
                assetsInteractor,
                atLeastOnce()
            ).isNotEnoughXorLeftAfterTransaction(
                xorChange = BigDecimal.ONE,
                networkFeeInXor = networkFee,
            )

            viewModel.onToAmountChange(BigDecimal.ONE)

            advanceUntilIdle()

            kVerify(
                mock = assetsInteractor,
                atLeast(1)
            ).isNotEnoughXorLeftAfterTransaction(
                xorChange = BigDecimal.ONE,
                networkFeeInXor = networkFee,
            )

            viewModel.fromAssetSelected(TestAssets.pswapAsset().token.id)

            advanceUntilIdle()

            viewModel.onFromAmountChange(BigDecimal.TEN)

            advanceUntilIdle()

            kVerify(
                mock = assetsInteractor,
                atLeast(1)
            ).isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = networkFee,
                xorChange = null,
            )
        }

    @Test
    fun `a failed local read while recalculating neither ends the app nor leaves a spinner`() =
        runTest {
            initViewModel(
                firstTokenId = PolkaswapTestData.XOR_ASSET.token.id,
                secondTokenId = PolkaswapTestData.VAL_ASSET.token.id
            )
            // The XOR reminder reads the account's XOR row; that read can fail. Before, the
            // exception left viewModelScope uncaught (runTest reports that), which ends the app.
            given(
                assetsInteractor.isNotEnoughXorLeftAfterTransaction(
                    networkFeeInXor = any(),
                    xorChange = anyOrNull(),
                )
            ).willAnswer { throw NoSuchElementException("0x0200 not found") }
            advanceUntilIdle()

            viewModel.onFromAmountChange(BigDecimal.ONE)
            advanceUntilIdle()

            assertEquals(false, viewModel.swapMainState.value.swapButtonState.loading)
            // The collector is still alive: a later amount is recalculated as well.
            viewModel.onFromAmountChange(BigDecimal.TEN)
            advanceUntilIdle()
            kVerify(assetsInteractor, atLeast(2)).isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = any(),
                xorChange = anyOrNull(),
            )
        }

    @Test
    fun `WHEN user enters amount starting without XOR EXPECT transaction reminder is checked`() =
        runTest {
            initViewModel(
                firstTokenId = TestAssets.pswapAsset().token.id,
                secondTokenId = TestAssets.valAsset().token.id
            )

            advanceUntilIdle()

            viewModel.onFromAmountChange(BigDecimal.ONE)

            advanceUntilIdle()

            viewModel.onToAmountChange(BigDecimal.ONE)

            advanceUntilIdle()

            kVerify(
                mock = assetsInteractor,
                atLeast(1)
            ).isNotEnoughXorLeftAfterTransaction(
                networkFeeInXor = networkFee,
                xorChange = null,
            )

            viewModel.fromAssetSelected(TestAssets.xorAsset().token.id)

            advanceUntilIdle()

            viewModel.onFromAmountChange(BigDecimal.TEN)

            advanceUntilIdle()

            kVerify(
                mock = assetsInteractor,
                times(1)
            ).isNotEnoughXorLeftAfterTransaction(
                xorChange = BigDecimal.TEN,
                networkFeeInXor = networkFee,
            )
        }

    @Test
    fun `unreachable SORA endpoint shows the fee notice and Try again recovers`() = runTest {
        // 3.9.0 asks the reviewed endpoint for fees; the node chosen in More > Nodes is not used.
        feeFailure = IllegalStateException(
            "SORA2_RUNTIME_REFRESH_FAILED",
            BoundedHttpTextException("BOUNDED_HTTP_IO"),
        )
        given(resourceManager.getString(R.string.network_fee_unavailable_short))
            .willReturn("Network fee unavailable")
        initViewModel(xorBalance = 100.toBigDecimal())
        given(
            swapInteractor.fetchAvailableSources(
                assetsListItems.first().tokenId,
                assetsListItems.last().tokenId,
            )
        ).willReturn(setOf(Market.SMART))
        advanceUntilIdle()
        // The balance subscription survived the failure and the cause is named calmly.
        assertEquals(
            NetworkFeeUnavailable.NETWORK_UNREACHABLE,
            viewModel.swapMainState.value.feeUnavailable,
        )

        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()

        var state = viewModel.swapMainState.value
        assertEquals(NetworkFeeUnavailable.NETWORK_UNREACHABLE, state.feeUnavailable)
        assertEquals("Network fee unavailable", state.swapButtonState.text)
        assertFalse(state.swapButtonState.enabled)
        assertFalse(state.swapButtonState.loading)
        assertEquals(null, viewModel.errorFromResourceLiveData.value)

        // The endpoint is back.
        feeFailure = null
        viewModel.onRetryFee()
        advanceUntilIdle()

        state = viewModel.swapMainState.value
        assertEquals(null, state.feeUnavailable)
        org.junit.Assert.assertNotEquals("Network fee unavailable", state.swapButtonState.text)
        kVerify(swapInteractor, atLeastOnce()).calcDetails(
            anyNonNull(),
            anyNonNull(),
            anyNonNull(),
            anyNonNull(),
            anyNonNull(),
            anyDouble(),
        )
    }

    @Test
    fun `markets that could not be read are not a pool that does not exist`() = runTest {
        val poolUpdates = MutableSharedFlow<String>()
        given(resourceManager.getString(R.string.tx_outcome_quote_unavailable)).willReturn("Price unavailable")
        var offline = true
        given(swapInteractor.fetchAvailableSources(TestTokens.valToken.id, TestTokens.xorToken.id))
            .willAnswer { if (offline) throw java.io.IOException("socket closed") else emptySet<Market>() }
        initViewModel(
            xorBalance = BigDecimal("100"),
            valBalance = BigDecimal("100"),
            firstTokenId = TestTokens.valToken.id,
            secondTokenId = TestTokens.xorToken.id,
            poolUpdates = poolUpdates,
        )
        advanceUntilIdle()
        assertEquals("Enter amount", viewModel.swapMainState.value.swapButtonState.text)
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        assertEquals("Price unavailable", viewModel.swapMainState.value.swapButtonState.text)
        assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)
        assertFalse(viewModel.swapMainState.value.swapButtonState.loading)

        // The next block asks again. An answer without markets is a pool that does not exist.
        offline = false
        poolUpdates.emit("next block")
        advanceUntilIdle()
        assertEquals("Pool not created", viewModel.swapMainState.value.swapButtonState.text)
    }

    @Test
    fun `Max pressed before the fee is known leaves the fee when it arrives`() = runTest {
        feeFailure = BoundedHttpTextException("BOUNDED_HTTP_IO")
        initViewModel(xorBalance = 100.toBigDecimal(), secondTokenId = TestTokens.valToken.id)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(100)
        advanceUntilIdle()
        assertEquals(0, BigDecimal(100).compareTo(viewModel.swapMainState.value.tokenFromState?.amount))

        feeFailure = null
        viewModel.onRetryFee()
        advanceUntilIdle()
        assertEquals(0, BigDecimal(90).compareTo(viewModel.swapMainState.value.tokenFromState?.amount))
    }

    @Test
    fun `an amount typed after Max is not changed when the fee arrives`() = runTest {
        feeFailure = BoundedHttpTextException("BOUNDED_HTTP_IO")
        initViewModel(xorBalance = 100.toBigDecimal(), secondTokenId = TestTokens.valToken.id)
        advanceUntilIdle()
        viewModel.fromInputPercentClicked(100)
        viewModel.onFromAmountChange(BigDecimal(95))
        advanceUntilIdle()

        feeFailure = null
        viewModel.onRetryFee()
        advanceUntilIdle()
        assertEquals(0, BigDecimal(95).compareTo(viewModel.swapMainState.value.tokenFromState?.amount))
    }

    // --- audit A5: one truthful result for every outcome of Confirm -------------------------

    private val txHash = "0x" + "ab".repeat(32)

    /** Brings the screen to the reviewed state in which Confirm is available. */
    private suspend fun TestScope.readyToConfirmSwap(
        limit: BigDecimal = BigDecimal("22.33"),
        quoteFee: BigDecimal = networkFee,
        poolUpdates: Flow<String> = flowOf(""),
        outputTemplate: String = "Receive at least %s",
    ) {
        initViewModel(xorBalance = 100.toBigDecimal(), poolUpdates = poolUpdates)
        given(resourceManager.getString(R.string.polkaswap_output_estimated)).willReturn(outputTemplate)
        given(resourceManager.getString(R.string.review)).willReturn("Review")
        given(
            swapInteractor.fetchAvailableSources(
                assetsListItems.first().tokenId,
                assetsListItems.last().tokenId,
            )
        ).willReturn(setOf(Market.SMART))
        given(
            swapInteractor.calcDetails(
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyNonNull(),
                anyDouble(),
            )
        ).willReturn(
            SwapDetails(
                BigDecimal("0.02"),
                BigDecimal("12.2"),
                BigDecimal("18.3"),
                limit,
                quoteFee,
                PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId),
                null,
            )
        )
        advanceUntilIdle()
        viewModel.fromAssetSelected(assetsListItems.first().tokenId)
        advanceUntilIdle()
        viewModel.toAssetSelected(assetsListItems.last().tokenId)
        advanceUntilIdle()
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        // The swap screen is the screen in front, as it is when Confirm is tapped, and the
        // router opens the transaction page when asked.
        pageOpens { true }
        viewModel.onScreenResumed()
    }

    /** What the router answers when asked to open the transaction page. */
    private fun pageOpens(answer: () -> Boolean) {
        org.mockito.Mockito.lenient()
            .`when`(assetsRouter.showTxResult(any(), any()))
            .thenAnswer { answer() }
    }

    private suspend fun swapAnswers(confirmedDuplicate: Boolean, answer: () -> TransactionOutcome) {
        given(
            swapInteractor.swap(
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                eq(confirmedDuplicate),
            )
        ).willAnswer { answer() }
    }

    private fun stubOutcomeTexts() {
        listOf(
            R.string.tx_outcome_refused_title,
            R.string.tx_outcome_note_refused_fee,
            R.string.tx_outcome_not_sent_title,
            R.string.tx_outcome_not_sent_network,
            R.string.tx_outcome_duplicate_title,
            R.string.tx_outcome_duplicate_message,
            R.string.tx_outcome_duplicate_send_again,
            R.string.tx_outcome_duplicate_wait,
        ).forEach { id ->
            given(resourceManager.getString(id)).willReturn("text-$id")
        }
    }

    @Test fun clearingEitherInputExpiresTheEntireQuote() = runTest {
        readyToConfirmSwap()
        viewModel.swapClicked()
        viewModel.onFromAmountChange(BigDecimal.ZERO)
        assertFalse(viewModel.swapMainState.value.confirmButtonState.enabled)
        advanceUntilIdle()
        val emptyPay = viewModel.swapMainState.value
        assertEquals(null, emptyPay.tokenToState?.amount)
        assertEquals("", emptyPay.tokenToState?.amountFiat)
        assertEquals("", emptyPay.details.minmaxValue)
        assertEquals("", emptyPay.details.transactionFee)
        assertEquals("", emptyPay.confirmText.text)
        assertFalse(emptyPay.swapButtonState.enabled)

        viewModel.onToAmountChange(BigDecimal("4.5"))
        advanceUntilIdle()
        assertEquals(BigDecimal("0.02"), viewModel.swapMainState.value.tokenFromState?.amount)
        viewModel.onToAmountChange(BigDecimal.ZERO)
        advanceUntilIdle()
        val emptyReceive = viewModel.swapMainState.value
        assertEquals(null, emptyReceive.tokenFromState?.amount)
        assertEquals("", emptyReceive.tokenFromState?.amountFiat)
        assertEquals("", emptyReceive.details.minmaxValue)
        assertEquals("", emptyReceive.confirmText.text)
        assertFalse(emptyReceive.confirmButtonState.enabled)
    }

    @Test fun switchingFocusIgnoresThePreviousDirectionsDelayedQuote() = runTest {
        val pools = MutableSharedFlow<String>()
        readyToConfirmSwap(poolUpdates = pools)
        val pending = kotlinx.coroutines.CompletableDeferred<SwapDetails?>()
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willSuspendableAnswer { pending.await() }
        pools.emit("refresh")
        advanceUntilIdle()
        val to = viewModel.swapMainState.value.tokenToState!!.amount
        viewModel.toAmountFocused()
        val switching = viewModel.swapMainState.value
        assertEquals(to, switching.tokenToState?.amount)
        assertEquals(null, switching.tokenFromState?.amount)
        assertEquals("", switching.details.minmaxValue)
        assertFalse(switching.confirmButtonState.enabled)
        pending.complete(
            SwapDetails(BigDecimal("9"), BigDecimal.ONE, BigDecimal.ONE, BigDecimal("8.9"),
                networkFee, PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId), null)
        )
        runCurrent()
        assertEquals(to, viewModel.swapMainState.value.tokenToState?.amount)
        assertEquals("", viewModel.swapMainState.value.confirmText.text)
        advanceUntilIdle()
        val outputQuote = viewModel.swapMainState.value
        assertEquals(to, outputQuote.tokenToState?.amount)
        assertEquals(BigDecimal("9"), outputQuote.tokenFromState?.amount)
        assertEquals("Pay at most 8.9 XOR", outputQuote.confirmText.text)
        viewModel.fromAmountFocused()
        assertEquals(BigDecimal("9"), viewModel.swapMainState.value.tokenFromState?.amount)
        assertEquals(null, viewModel.swapMainState.value.tokenToState?.amount)
        assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)
    }

    @Test fun exchangeRatesKeepTheSameUnitsWhenEditingTheReceiveAmount() = runTest {
        readyToConfirmSwap()
        val dex = PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId)
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble())).willReturn(
            SwapDetails(BigDecimal("5"), BigDecimal("0.4"), BigDecimal("2.5"), BigDecimal("4.975"), networkFee, dex,
                priceImpactPercent = BigDecimal("-1.25")),
            SwapDetails(BigDecimal("2"), BigDecimal("2.5"), BigDecimal("0.4"), BigDecimal("2.01"), networkFee, dex),
        )
        fun rates() = viewModel.swapMainState.value.details.run {
            mapOf(priceFromToTitle to priceFromTo, priceToFromTitle to priceToFrom)
        }
        viewModel.onFromAmountChange(BigDecimal("2"))
        advanceUntilIdle()
        val inputRates = rates()
        assertEquals("−1.25%", viewModel.swapMainState.value.details.priceImpact)
        assertEquals(mapOf("XOR / PSWAP" to "0.4", "PSWAP / XOR" to "2.5"), inputRates)
        viewModel.onToAmountChange(BigDecimal("5"))
        advanceUntilIdle()
        assertEquals(inputRates, rates())
        assertNull(viewModel.swapMainState.value.details.priceImpact)
    }

    @Test fun selectingALowerPrecisionTokenValidatesTheEditedSideOnly() = runTest {
        initViewModel(valPrecision = 2)
        given(resourceManager.getString(R.string.hashi_bridge_error_decimals)).willReturn("Up to %d decimals")
        advanceUntilIdle()
        viewModel.fromAssetSelected(assets[0].token.id)
        viewModel.toAssetSelected(assets[2].token.id)
        viewModel.onFromAmountChange(BigDecimal("1.234"))
        viewModel.fromAssetSelected(assets[1].token.id)
        advanceUntilIdle()
        val rejected = viewModel.swapMainState.value
        assertNull(rejected.tokenFromState?.amount)
        assertEquals("Up to 2 decimals", rejected.tokenFromState?.errorHint)
        assertFalse(rejected.swapButtonState.enabled)
        viewModel.onFromAmountChange(BigDecimal("1.23"))
        assertFalse(viewModel.swapMainState.value.tokenFromState!!.error)
        viewModel.fromAssetSelected(assets[0].token.id)
        viewModel.onToAmountChange(BigDecimal("1.2300"))
        viewModel.toAssetSelected(assets[1].token.id)
        advanceUntilIdle()
        val kept = viewModel.swapMainState.value
        assertEquals(BigDecimal("1.23"), kept.tokenToState?.amount)
        assertFalse(kept.tokenToState!!.error)
    }

    @Test fun tinyExchangeRatesRetainSignificantDigits() = runTest {
        readyToConfirmSwap()
        val dex = PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId)
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble())).willReturn(
            SwapDetails(BigDecimal("800000000"), BigDecimal("0.00000000125"), BigDecimal("800000000"),
                BigDecimal("796000000"), networkFee, dex)
        )
        viewModel.onFromAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        assertEquals("0.00000000125", viewModel.swapMainState.value.details.priceFromTo)
    }

    @Test fun focusingAnEmptySideAfterQuoteFailurePreservesTheDraftUntilAnEdit() = runTest {
        readyToConfirmSwap()
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble())).willReturn(null)
        viewModel.onFromAmountChange(BigDecimal.TEN)
        advanceUntilIdle()
        viewModel.toAmountFocused()
        advanceUntilIdle()
        assertEquals(BigDecimal.TEN, viewModel.swapMainState.value.tokenFromState?.amount)
        assertNull(viewModel.swapMainState.value.tokenToState?.amount)
        assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)
        viewModel.onToAmountChange(BigDecimal.ONE)
        advanceUntilIdle()
        viewModel.fromAmountFocused()
        advanceUntilIdle()
        assertEquals(BigDecimal.ONE, viewModel.swapMainState.value.tokenToState?.amount)
        assertNull(viewModel.swapMainState.value.tokenFromState?.amount)
        assertFalse(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test fun maxAndDisplayedBalanceUseTheSameEmissionEvenIfTheAssetIsReused() = runTest {
        initViewModel(xorBalance = BigDecimal("100"))
        val updates = MutableSharedFlow<List<Asset>>()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(updates)
        viewModel.retryAssets()
        runCurrent()
        updates.emit(assets)
        advanceUntilIdle()
        assets.first().balance = TestAssets.xorAsset(BigDecimal("40")).balance
        viewModel.fromInputPercentClicked(100)
        assertEquals("100", viewModel.swapMainState.value.tokenFromState?.balance)
        assertEquals(0, BigDecimal("90").compareTo(viewModel.swapMainState.value.tokenFromState?.amount))

        updates.emit(assets)
        advanceUntilIdle()
        assertEquals("40", viewModel.swapMainState.value.tokenFromState?.balance)
        viewModel.fromInputPercentClicked(100)
        assertEquals(0, BigDecimal("30").compareTo(viewModel.swapMainState.value.tokenFromState?.amount))
    }

    @Test fun duplicateBalancesDisableReviewAndRecoverWithTheNextUnambiguousCatalog() = runTest {
        readyToConfirmSwap()
        assertTrue(viewModel.swapClicked())
        val updates = MutableSharedFlow<List<Asset>>()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(updates)
        viewModel.retryAssets()
        runCurrent()
        updates.emit(assets + TestAssets.xorAsset(BigDecimal.ZERO))
        runCurrent()
        val expired = viewModel.swapMainState.value
        assertTrue(expired.assetCatalogUnavailable)
        assertFalse(expired.confirmButtonState.enabled)
        assertNull(expired.tokenToState?.amount)
        assertFalse(viewModel.swapClicked())

        updates.emit(assets)
        advanceUntilIdle()
        assertFalse(viewModel.swapMainState.value.assetCatalogUnavailable)
        assertTrue(viewModel.swapClicked())
    }

    @Test fun marketsArrivingAfterCatalogLossCannotRecreateTheQuote() = runTest {
        readyToConfirmSwap()
        val updates = MutableSharedFlow<List<Asset>>()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(updates)
        viewModel.retryAssets()
        runCurrent()
        val markets = CompletableDeferred<Set<Market>>()
        val from = assets[1].token.id
        val to = assets.last().token.id
        given(swapInteractor.fetchAvailableSources(from, to)).willSuspendableAnswer { markets.await() }
        viewModel.fromAssetSelected(from)
        advanceUntilIdle()
        kVerify(swapInteractor).fetchAvailableSources(from, to)
        clearInvocations(swapInteractor)

        updates.emit(assets + TestAssets.xorAsset(BigDecimal.ZERO))
        runCurrent()
        markets.complete(setOf(Market.SMART))
        runCurrent()
        assertTrue(viewModel.swapMainState.value.assetCatalogUnavailable)
        assertNull(viewModel.swapMainState.value.quote)
        assertFalse(viewModel.swapClicked())
        kVerify(swapInteractor, org.mockito.kotlin.never()).calcDetails(any(), any(), any(), any(), any(), anyDouble())

        updates.emit(assets)
        advanceUntilIdle()
        kVerify(swapInteractor).fetchAvailableSources(from, to)
        assertTrue(viewModel.swapClicked())
    }

    @Test fun walletListPreferencesDoNotRequestAnotherQuoteButPickerOrderTracksTheCatalog() = runTest {
        readyToConfirmSwap()
        val updates = MutableSharedFlow<List<Asset>>()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(updates)
        viewModel.retryAssets()
        runCurrent()
        updates.emit(assets)
        advanceUntilIdle()
        clearInvocations(swapInteractor)
        updates.emit(assets.map { it.copy(favorite = !it.favorite) })
        advanceUntilIdle()
        kVerify(swapInteractor, org.mockito.kotlin.never()).calcDetails(any(), any(), any(), any(), any(), anyDouble())
        viewModel.toCardClicked()
        updates.emit(assets.reversed())
        advanceUntilIdle()
        assertEquals(assets.drop(1).reversed().map { it.token.id }, viewModel.swapTokensFilter.value.tokenIds)
    }

    @Test fun incompleteBalancesImmediatelyExpireTheReviewAndRecoverTheEditedAmount() = runTest {
        readyToConfirmSwap()
        given(swapInteractor.fetchAvailableSources(any(), any())).willReturn(setOf(Market.SMART))
        viewModel.fromAssetSelected(assets[1].token.id)
        advanceUntilIdle()
        assertTrue(viewModel.swapClicked())
        val updates = MutableSharedFlow<List<Asset>>()
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(updates)
        viewModel.retryAssets()
        runCurrent()

        // VAL to PSWAP needs three balances, including the separate XOR fee token.
        for (missing in listOf(assets.drop(1), assets.dropLast(1), assets.filterNot { it == assets[1] }, emptyList())) {
            updates.emit(missing)
            runCurrent()
            val state = viewModel.swapMainState.value
            assertEquals(BigDecimal.ONE, state.tokenFromState?.amount)
            assertNull(state.tokenToState?.amount)
            assertEquals("", state.details.minmaxValue)
            assertEquals(if (missing.isEmpty()) "Assets unavailable" else "Balance unavailable", state.confirmButtonState.text)
            assertFalse(state.confirmButtonState.enabled)
            assertFalse(viewModel.swapClicked())
            viewModel.onConfirmClicked()
            if (missing.none { it.token.id == assets[1].token.id }) {
                assertEquals("", state.tokenFromState?.balance)
                viewModel.fromInputPercentClicked(100)
                assertEquals(BigDecimal.ONE, viewModel.swapMainState.value.tokenFromState?.amount)
            }
            advanceUntilIdle()
            assertFalse(viewModel.swapMainState.value.swapButtonState.enabled)

            updates.emit(assets)
            advanceUntilIdle()
            val recovered = viewModel.swapMainState.value
            assertEquals(assets[1].token.id, recovered.tokenFromState?.token?.id)
            assertEquals(BigDecimal.ONE, recovered.tokenFromState?.amount)
            assertEquals(BigDecimal("0.02"), recovered.tokenToState?.amount)
            assertTrue(recovered.confirmButtonState.enabled)
        }
        kVerify(swapInteractor, org.mockito.kotlin.never()).swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test fun swapFiatTracksPricesForBothAmountsTheLimitAndTheFee() = runTest {
        readyToConfirmSwap(limit = BigDecimal("0.019"), quoteFee = BigDecimal("0.07"))
        val initial = viewModel.swapMainState.value
        assertEquals("", initial.tokenFromState?.amountFiat)
        assertEquals("", initial.tokenToState?.amountFiat)
        assertEquals("", initial.details.minmaxValueFiat)
        assertEquals("", initial.details.transactionFeeFiat)

        val priced = assets.map { it.copy(token = it.token.copy(fiatPrice = 0.00001, fiatSymbol = "$")) }
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(flowOf(priced))
        viewModel.retryAssets()
        advanceUntilIdle()
        val updated = viewModel.swapMainState.value
        assertEquals("100 (<$0.01)", updated.tokenFromState?.balance)
        assertEquals("<$0.01", updated.tokenFromState?.amountFiat)
        assertEquals("<$0.01", updated.tokenToState?.amountFiat)
        assertEquals("<$0.01", updated.details.minmaxValueFiat)
        assertEquals("<$0.01", updated.details.transactionFeeFiat)
        assertEquals("0.019 PSWAP", updated.details.minmaxValue)
        assertEquals("0.07 XOR", updated.details.transactionFee)
    }

    @Test fun aBalanceRefreshCannotSilentlyRoundTheFixedOutput() = runTest {
        readyToConfirmSwap()
        given(resourceManager.getString(R.string.hashi_bridge_error_decimals)).willReturn("Up to %d decimals")
        viewModel.onToAmountChange(BigDecimal("1.234"))
        advanceUntilIdle()
        assertTrue(viewModel.swapClicked())
        val token = assets.last().token.copy(precision = 2)
        given(assetsInteractor.subscribeAssetsActiveOfCurAccount()).willReturn(
            flowOf(assets.dropLast(1) + assets.last().copy(token = token))
        )
        viewModel.retryAssets()
        advanceUntilIdle()
        val invalid = viewModel.swapMainState.value
        assertEquals("Up to 2 decimals", invalid.tokenToState?.errorHint)
        assertNull(invalid.tokenFromState?.amount)
        assertFalse(invalid.confirmButtonState.enabled)
        viewModel.onToAmountChange(BigDecimal("1.23"))
        advanceUntilIdle()
        assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test fun aTapOnThePreviousLimitCannotSubmitANewerPrice() = runTest {
        val updates = MutableSharedFlow<String>()
        readyToConfirmSwap(poolUpdates = updates)
        assertTrue(viewModel.swapClicked())
        val review = viewModel.swapMainState.value
        val changed = SwapDetails(
            BigDecimal("0.02"), BigDecimal("12.2"), BigDecimal("18.3"),
            BigDecimal("0.019"), networkFee, PoolDex(0, assets.first().token.id, assets.last().token.id), null,
        )
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble())).willReturn(changed)
        updates.emit("changed")
        advanceUntilIdle()
        assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
        assertEquals("0.019 PSWAP", viewModel.swapMainState.value.details.minmaxValue)
        viewModel.onConfirmClicked(review)
        val updatedReview = viewModel.swapMainState.value
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willReturn(changed.copy(dex = PoolDex(1, assets.first().token.id, assets.last().token.id)))
        updates.emit("same price on another DEX")
        advanceUntilIdle()
        assertEquals(updatedReview.details.minmaxValue, viewModel.swapMainState.value.details.minmaxValue)
        viewModel.onConfirmClicked(updatedReview)
        advanceUntilIdle()
        kVerify(swapInteractor, org.mockito.kotlin.never()).swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test fun reviewHintAndCalculatedAmountTrackRefreshingAndMissingPrices() = runTest {
        val pools = MutableSharedFlow<String>()
        readyToConfirmSwap(poolUpdates = pools)
        viewModel.swapClicked()
        assertEquals("Receive at least 22.33 PSWAP", viewModel.swapMainState.value.confirmText.text)
        val updated = SwapDetails(
            BigDecimal("2"), BigDecimal("2"), BigDecimal("0.5"),
            BigDecimal("1.998765432109876543"), networkFee,
            PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId), null,
        )
        given(swapInteractor.calcDetails(any(), any(), any(), any(), any(), anyDouble()))
            .willReturn(updated, null, updated)
        pools.emit("price changed")
        advanceUntilIdle()
        val refreshed = viewModel.swapMainState.value
        assertEquals("1.998765432109876543 PSWAP", refreshed.details.minmaxValue)
        assertEquals("Receive at least ${refreshed.details.minmaxValue}", refreshed.confirmText.text)
        assertEquals(BigDecimal("2"), refreshed.tokenToState?.amount)

        pools.emit("no price")
        advanceUntilIdle()
        val missing = viewModel.swapMainState.value
        assertEquals(BigDecimal.ONE, missing.tokenFromState?.amount)
        assertEquals(null, missing.tokenToState?.amount)
        assertEquals("", missing.tokenToState?.amountFiat)
        assertEquals("", missing.confirmText.text)
        assertEquals("", missing.details.transactionFee)
        assertFalse(missing.confirmButtonState.enabled)

        pools.emit("price recovered")
        advanceUntilIdle()
        assertEquals(refreshed.confirmText, viewModel.swapMainState.value.confirmText)
        assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test
    fun `a failed quote drops the earlier one so its limit is never signed for another amount`() =
        runTest {
            readyToConfirmSwap()
            given(resourceManager.getString(R.string.tx_outcome_quote_unavailable))
                .willReturn("Price unavailable")
            var state = viewModel.swapMainState.value
            assertEquals("Review", state.swapButtonState.text)
            assertEquals(true, state.swapButtonState.enabled)
            // The quote for 1 XOR is on screen with its minimum received.
            assertEquals(true, state.details.minmaxValue.isNotEmpty())

            // The amount changes and the request for its price fails (the connection dropped).
            var priceCanBeRead = false
            given(
                swapInteractor.calcDetails(
                    anyNonNull(),
                    anyNonNull(),
                    anyNonNull(),
                    anyNonNull(),
                    anyNonNull(),
                    anyDouble(),
                )
            ).willAnswer {
                if (!priceCanBeRead) throw java.io.IOException("socket closed")
                SwapDetails(
                    BigDecimal("0.04"),
                    BigDecimal("12.2"),
                    BigDecimal("18.3"),
                    BigDecimal("44.66"),
                    networkFee,
                    PoolDex(0, assetsListItems.first().tokenId, assetsListItems.last().tokenId),
                    null,
                )
            }
            viewModel.onFromAmountChange(BigDecimal.TEN)
            advanceUntilIdle()

            // Before (also in the store version): the error was shown, the quote for 1 XOR
            // stayed, Review stayed on, and Confirm signed 10 XOR with the limit of 1 XOR.
            state = viewModel.swapMainState.value
            assertEquals("Price unavailable", state.swapButtonState.text)
            assertFalse(state.swapButtonState.enabled)
            assertFalse(state.swapButtonState.loading)
            assertFalse(state.confirmButtonState.enabled)
            assertEquals("", state.details.minmaxValue)
            assertEquals(BigDecimal.TEN, state.tokenFromState?.amount)
            assertEquals(null, state.tokenToState?.amount)
            assertEquals("", state.tokenToState?.amountFiat)
            assertEquals("", state.confirmText.text)
            viewModel.onConfirmClicked()
            advanceUntilIdle()
            kVerify(swapInteractor, org.mockito.kotlin.never()).swap(
                any(), any(), any(), any(), any(), any(), any(), any(), any(),
            )

            // The price can be read again: the next change brings a quote and Review is back.
            priceCanBeRead = true
            viewModel.onFromAmountChange(BigDecimal("2"))
            advanceUntilIdle()

            state = viewModel.swapMainState.value
            assertEquals("Review", state.swapButtonState.text)
            assertEquals(true, state.swapButtonState.enabled)
            assertEquals(true, state.details.minmaxValue.isNotEmpty())
        }

    @Test
    fun `a confirmed swap shows confirmed and opens its transaction page`() = runTest {
        readyToConfirmSwap()
        swapAnswers(false) { TransactionOutcome.Confirmed(txHash, "0xblock") }

        viewModel.onConfirmClicked()
        runCurrent()

        assertEquals(TransactionResultBadge.CONFIRMED, viewModel.swapMainState.value.confirmResult)
        advanceUntilIdle()
        kVerify(assetsRouter).showTxResult(txHash, TransactionScreen.SWAP)
        assertEquals(null, viewModel.alertDialogLiveData.value)
    }

    @Test
    fun `a swap that is still waiting is shown as submitted and never as rejected`() = runTest {
        readyToConfirmSwap()
        // What a failed status read or an unfinished finality wait gives after a broadcast.
        swapAnswers(false) { TransactionOutcome.Waiting(txHash, acceptedByNode = true) }

        viewModel.onConfirmClicked()
        runCurrent()

        val badge = viewModel.swapMainState.value.confirmResult
        assertEquals(TransactionResultBadge.SUBMITTED, badge)
        assertEquals(R.string.wallet_transaction_submitted_1, badge?.text)
        advanceUntilIdle()
        // The transaction page carries "waiting for confirmation" and follows the result.
        kVerify(assetsRouter).showTxResult(txHash, TransactionScreen.SWAP)
        assertEquals(null, viewModel.alertDialogLiveData.value)
        assertEquals(null, viewModel.errorFromResourceLiveData.value)
        // Confirm stays off: the swap is on its way and must not be sent again from here.
        assertFalse(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test
    fun `a swap that failed on chain shows failed and opens its transaction page`() = runTest {
        readyToConfirmSwap()
        swapAnswers(false) {
            TransactionOutcome.FailedOnChain(
                txHash = txHash,
                blockHash = "0xblock",
                reason = TransactionChainFailure.EXECUTION_FAILED,
                detail = "LiquidityProxy.SlippageNotTolerated",
            )
        }

        viewModel.onConfirmClicked()
        runCurrent()

        assertEquals(TransactionResultBadge.FAILED, viewModel.swapMainState.value.confirmResult)
        advanceUntilIdle()
        kVerify(assetsRouter).showTxResult(txHash, TransactionScreen.SWAP)
    }

    @Test
    fun `a swap the node refused is a failure with its reason and is not submitted`() = runTest {
        readyToConfirmSwap()
        stubOutcomeTexts()
        swapAnswers(false) {
            TransactionOutcome.RefusedByNode(
                txHash = txHash,
                reason = TransactionNodeRefusal.CANNOT_PAY_FEE,
                nodeMessage = "Inability to pay some fees",
            )
        }

        viewModel.onConfirmClicked()
        runCurrent()

        assertEquals(TransactionResultBadge.NOT_SENT, viewModel.swapMainState.value.confirmResult)
        advanceUntilIdle()
        assertEquals(
            "text-${R.string.tx_outcome_refused_title}" to
                "text-${R.string.tx_outcome_note_refused_fee}",
            viewModel.alertDialogLiveData.value,
        )
        kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())
        // Nothing was sent, so the same screen offers Confirm again.
        org.junit.Assert.assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
        assertFalse(viewModel.swapMainState.value.confirmButtonState.loading)
    }

    @Test
    fun `a swap that could not be prepared says nothing was sent`() = runTest {
        readyToConfirmSwap()
        stubOutcomeTexts()
        swapAnswers(false) { throw BoundedHttpTextException("BOUNDED_HTTP_IO") }

        viewModel.onConfirmClicked()
        advanceUntilIdle()

        // Before the fix this path showed "Transaction rejected" and no explanation.
        assertEquals(
            "text-${R.string.tx_outcome_not_sent_title}" to
                "text-${R.string.tx_outcome_not_sent_network}",
            viewModel.alertDialogLiveData.value,
        )
        kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())
        org.junit.Assert.assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test
    fun `the same swap still waiting needs a deliberate second confirmation`() = runTest {
        readyToConfirmSwap()
        stubOutcomeTexts()
        swapAnswers(false) { throw DuplicateWaitingTransactionException(txHash, 1L) }
        swapAnswers(true) { TransactionOutcome.Waiting("0x" + "cd".repeat(32), true) }

        viewModel.onConfirmClicked()
        advanceUntilIdle()

        // The user is asked; nothing is sent and no result is claimed.
        val question = checkNotNull(viewModel.confirmDialogLiveData.value)
        assertEquals("text-${R.string.tx_outcome_duplicate_title}", question.title)
        assertEquals("text-${R.string.tx_outcome_duplicate_send_again}", question.confirmText)
        assertEquals(null, viewModel.swapMainState.value.confirmResult)
        kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())
        org.junit.Assert.assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)

        // Dismissing changes nothing; only the explicit answer sends it again.
        question.onDismiss()
        advanceUntilIdle()
        kVerify(swapInteractor, org.mockito.kotlin.never())
            .swap(any(), any(), any(), any(), any(), any(), any(), any(), eq(true))

        question.onConfirm()
        advanceUntilIdle()
        kVerify(swapInteractor)
            .swap(any(), any(), any(), any(), any(), any(), any(), any(), eq(true))
        kVerify(assetsRouter).showTxResult("0x" + "cd".repeat(32), TransactionScreen.SWAP)
    }

    // --- the result arrives while the screen is not in front -------------------------------

    @Test
    fun `a result that arrives in the background opens its page on return and not before`() =
        runTest {
            readyToConfirmSwap()
            swapAnswers(false) { TransactionOutcome.Confirmed(txHash, "0xblock") }

            viewModel.onConfirmClicked()
            runCurrent()
            // Home was pressed (or the phone locked) while the result mark was shown.
            viewModel.onScreenPaused()
            advanceUntilIdle()

            // Before the fix the page was opened from the coroutine at this moment. With the
            // activity stopped that navigation is dropped, and with the PIN lock on top it
            // removes the PIN lock.
            kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())
            // Until the page opens the confirm screen says what happened and Confirm is off.
            val state = viewModel.swapMainState.value
            assertEquals(TransactionResultBadge.CONFIRMED, state.confirmResult)
            assertFalse(state.confirmButtonState.enabled)
            assertFalse(state.confirmButtonState.loading)

            viewModel.onScreenResumed()

            kVerify(assetsRouter, times(1)).showTxResult(txHash, TransactionScreen.SWAP)

            // Shown once: a later return to the front opens nothing more.
            viewModel.onScreenPaused()
            viewModel.onScreenResumed()
            kVerify(assetsRouter, times(1)).showTxResult(any(), any())
        }

    @Test
    fun `a sent swap cannot be confirmed a second time while its page has not opened`() =
        runTest {
            readyToConfirmSwap()
            swapAnswers(false) { TransactionOutcome.Waiting(txHash, acceptedByNode = true) }

            viewModel.onConfirmClicked()
            runCurrent()
            viewModel.onScreenPaused()
            advanceUntilIdle()

            viewModel.onConfirmClicked()
            advanceUntilIdle()

            kVerify(swapInteractor, times(1))
                .swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
            assertFalse(viewModel.swapMainState.value.confirmButtonState.enabled)
        }

    @Test
    fun `a result is kept while the PIN lock is on top and shown when the screen is back`() =
        runTest {
            readyToConfirmSwap()
            // The router opens the page only when the swap screen is the current destination.
            var pinLockOnTop = true
            pageOpens { !pinLockOnTop }
            swapAnswers(false) {
                TransactionOutcome.FailedOnChain(
                    txHash = txHash,
                    blockHash = "0xblock",
                    reason = TransactionChainFailure.EXECUTION_FAILED,
                    detail = "LiquidityProxy.SlippageNotTolerated",
                )
            }

            viewModel.onConfirmClicked()
            runCurrent()
            viewModel.onScreenPaused()
            advanceUntilIdle()

            // The app returns after more than five minutes: the activity resumes this screen
            // for a moment while the PIN lock is already the current destination.
            viewModel.onScreenResumed()
            kVerify(assetsRouter, times(1)).showTxResult(txHash, TransactionScreen.SWAP)
            assertEquals(TransactionResultBadge.FAILED, viewModel.swapMainState.value.confirmResult)
            viewModel.onScreenPaused()

            // The PIN was entered and the PIN lock removed itself.
            pinLockOnTop = false
            viewModel.onScreenResumed()
            kVerify(assetsRouter, times(2)).showTxResult(txHash, TransactionScreen.SWAP)

            // Opened: nothing more is asked of the router.
            viewModel.onScreenPaused()
            viewModel.onScreenResumed()
            kVerify(assetsRouter, times(2)).showTxResult(any(), any())
        }

    @Test
    fun `a failure that arrives in the background is explained and opens nothing`() = runTest {
        readyToConfirmSwap()
        stubOutcomeTexts()
        swapAnswers(false) {
            TransactionOutcome.RefusedByNode(
                txHash = txHash,
                reason = TransactionNodeRefusal.CANNOT_PAY_FEE,
                nodeMessage = "Inability to pay some fees",
            )
        }

        viewModel.onConfirmClicked()
        runCurrent()
        viewModel.onScreenPaused()
        advanceUntilIdle()
        viewModel.onScreenResumed()

        // The dialog is held by the view model and delivered when the screen is shown again.
        assertEquals(
            "text-${R.string.tx_outcome_refused_title}" to
                "text-${R.string.tx_outcome_note_refused_fee}",
            viewModel.alertDialogLiveData.value,
        )
        kVerify(assetsRouter, org.mockito.kotlin.never()).showTxResult(any(), any())
        assertEquals(null, viewModel.swapMainState.value.confirmResult)
        org.junit.Assert.assertTrue(viewModel.swapMainState.value.confirmButtonState.enabled)
    }

    @Test
    fun `the same swap cannot be reviewed and confirmed again during the wait`() = runTest {
        readyToConfirmSwap()
        org.mockito.Mockito.lenient()
            .`when`(resourceManager.getString(R.string.polkaswap_output_estimated))
            .thenReturn("At least %s")
        val result = kotlinx.coroutines.CompletableDeferred<TransactionOutcome>()
        var sent = 0
        given(
            swapInteractor.swap(any(), any(), any(), any(), any(), any(), any(), any(), eq(false))
        ).willSuspendableAnswer {
            sent += 1
            result.await()
        }

        viewModel.onConfirmClicked()
        runCurrent()
        // Back to the amounts, Review and Confirm again while the first swap is followed.
        viewModel.swapClicked()
        // Before the fix Review switched Confirm on again and a tap sent the swap once more.
        assertFalse(viewModel.swapMainState.value.confirmButtonState.enabled)
        org.junit.Assert.assertTrue(viewModel.swapMainState.value.confirmButtonState.loading)
        viewModel.onConfirmClicked()
        runCurrent()

        assertEquals(1, sent)

        result.complete(TransactionOutcome.Confirmed(txHash, "0xblock"))
        advanceUntilIdle()
        kVerify(assetsRouter, times(1)).showTxResult(txHash, TransactionScreen.SWAP)
    }

    @Test fun `token selectors exclude the opposite asset and preserve typed search`() = runTest {
        initViewModel(firstTokenId = TestTokens.xorToken.id, secondTokenId = TestTokens.valToken.id); advanceUntilIdle()
        viewModel.fromCardClicked()
        assertFalse(viewModel.swapTokensFilter.value.tokenIds.contains(TestTokens.valToken.id))
        assertTrue(viewModel.swapTokensFilter.value.tokenIds.contains(TestTokens.xorToken.id))
        viewModel.toCardClicked()
        assertFalse(viewModel.swapTokensFilter.value.tokenIds.contains(TestTokens.xorToken.id))
        assertTrue(viewModel.swapTokensFilter.value.tokenIds.contains(TestTokens.valToken.id))
        viewModel.toAssetSelected(TestTokens.xorToken.id)
        assertEquals(TestTokens.valToken.id, viewModel.swapMainState.value.tokenToState?.token?.id)
        viewModel.onToolbarSearch("VAL")
        viewModel.setCurDestination(jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap.SwapRoutes.selectToken)
        assertEquals("VAL", viewModel.swapTokensFilter.value.filter)
        assertEquals("VAL", viewModel.toolbarState.value!!.basic.searchValue)
        assertTrue(viewModel.toolbarState.value!!.basic.searchEnabled)
        viewModel.setCurDestination(jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap.SwapRoutes.slippage)
        assertEquals(R.string.slippage, viewModel.toolbarState.value!!.basic.title)
        assertFalse(viewModel.toolbarState.value!!.basic.searchEnabled)
        assertEquals("", viewModel.toolbarState.value!!.basic.searchValue)
    }
    @Test fun `market selection delegates persistence and closes the chooser`() = runTest {
        initViewModel(); advanceUntilIdle()
        viewModel.onMarketClick()
        org.junit.Assert.assertNotNull(viewModel.swapMainState.value.selectMarketState)
        viewModel.onMarketSelected(Market.XYK)
        kVerify(swapInteractor).setSwapMarket(Market.XYK)
        assertEquals(null, viewModel.swapMainState.value.selectMarketState)
        viewModel.onSlippageClick(); viewModel.slippageChanged(2.5); advanceUntilIdle()
        assertEquals(2.5, viewModel.swapMainState.value.slippage, 0.0)
    }
    @Test fun `swap limit fee and review hint retain all 18 decimals for both directions`() = runTest {
        val limit = BigDecimal("1.123456789012345678")
        val fee = BigDecimal("0.012345678901234567")
        readyToConfirmSwap(limit, fee)

        viewModel.swapClicked()
        val minimum = viewModel.swapMainState.value
        assertEquals("1.123456789012345678 PSWAP", minimum.details.minmaxValue)
        assertEquals("0.012345678901234567 XOR", minimum.details.transactionFee)
        assertEquals("Receive at least 1.123456789012345678 PSWAP", minimum.confirmText.text)

        viewModel.toAmountFocused()
        viewModel.onToAmountChange(BigDecimal("2"))
        advanceUntilIdle()
        viewModel.swapClicked()
        val maximum = viewModel.swapMainState.value
        assertEquals("1.123456789012345678 XOR", maximum.details.minmaxValue)
        assertEquals("0.012345678901234567 XOR", maximum.details.transactionFee)
        assertEquals("Pay at most 1.123456789012345678 XOR", maximum.confirmText.text)
        kVerify(swapInteractor, org.mockito.kotlin.never()).swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test fun `review displays exact minimum output with emphasis and does not submit`() = runTest {
        readyToConfirmSwap(outputTemplate = "Receive at least %s after slippage")
        viewModel.swapClicked()
        val review = viewModel.swapMainState.value
        assertTrue(review.confirmText.text.startsWith("Receive at least "))
        assertTrue(review.confirmText.text.contains("22.33"))
        assertTrue(review.confirmText.text.contains(TestTokens.pswapToken.symbol))
        assertEquals(1, review.confirmText.spanStyles.size)
        assertTrue(review.confirmButtonState.enabled); assertFalse(review.confirmButtonState.loading)
        kVerify(swapInteractor, org.mockito.kotlin.never()).swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }
    @Test fun `output amount focus quotes maximum input and returning focus restores input quoting`() = runTest {
        readyToConfirmSwap()
        viewModel.toAmountFocused(); viewModel.onToAmountChange(BigDecimal("2")); advanceUntilIdle()
        viewModel.swapClicked()
        assertTrue(viewModel.swapMainState.value.confirmText.text.startsWith("Pay at most "))
        assertTrue(viewModel.swapMainState.value.confirmText.text.contains(TestTokens.xorToken.symbol))
        viewModel.fromAmountFocused(); viewModel.onFromAmountChange(BigDecimal.ONE); advanceUntilIdle()
        viewModel.swapClicked()
        assertTrue(viewModel.swapMainState.value.confirmText.text.startsWith("Receive at least "))
        kVerify(swapInteractor, org.mockito.kotlin.never()).swap(any(), any(), any(), any(), any(), any(), any(), any(), any())
    }
    @Test fun `translation without quantity placeholder remains readable and unstyled`() = runTest {
        readyToConfirmSwap(outputTemplate = "Review this trade")
        viewModel.swapClicked()
        assertEquals("Review this trade", viewModel.swapMainState.value.confirmText.text)
        assertTrue(viewModel.swapMainState.value.confirmText.spanStyles.isEmpty())
    }
    @Test fun `markets destination has its own title without leaking token search`() = runTest {
        initViewModel(); advanceUntilIdle(); viewModel.onToolbarSearch("XOR")
        viewModel.setCurDestination(jp.co.soramitsu.feature_polkaswap_impl.presentation.screens.swap.SwapRoutes.markets)
        assertEquals(R.string.polkaswap_market_title, viewModel.toolbarState.value!!.basic.title)
        assertFalse(viewModel.toolbarState.value!!.basic.searchEnabled)
    }

}
