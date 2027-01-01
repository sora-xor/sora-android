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

package jp.co.soramitsu.feature_wallet_impl.presentation.wallet

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit4.MockKRule
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.verify
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.domain.CardHub
import jp.co.soramitsu.common.domain.CardHubType
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.interfaces.WithProgress
import jp.co.soramitsu.common.nexus.WalletNetworkAction
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.SendSound
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoriteAssetsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.FavoritePoolsCardState
import jp.co.soramitsu.common_wallet.presentation.compose.states.TitledAmountCardState
import jp.co.soramitsu.demeter.domain.DemeterFarmingInteractor
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.presentation.AssetsRouter
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import jp.co.soramitsu.feature_polkaswap_api.launcher.PolkaswapRouter
import jp.co.soramitsu.feature_referral_api.ReferralRouter
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientNotice
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientRow
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendButton
import jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioRepository
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPreparedSend
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendProgress
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendResult
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusTransactionCoordinator
import jp.co.soramitsu.feature_wallet_impl.domain.CardsHubInteractorImpl
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.CardsHubViewModel
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusAssetPresentation
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusRoutes
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusSendChecks
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusSendStep
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.button
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.checks
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.needsStatusCheck
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.step
import jp.co.soramitsu.common.base.theOnlyRoute
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import jp.co.soramitsu.test_data.PolkaswapTestData.POOL_DATA
import jp.co.soramitsu.test_data.TestAssets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@ExperimentalCoroutinesApi
class CardsHubViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @get:Rule
    val mockkRule = MockKRule(this)

    @MockK
    private lateinit var assetsInteractor: AssetsInteractor

    @MockK
    private lateinit var poolsInteractor: PoolsInteractor

    @MockK
    private lateinit var cardsHubInteractorImpl: CardsHubInteractorImpl

    private val numbersFormatter = NumbersFormatter()

    @MockK
    private lateinit var progress: WithProgress

    @MockK
    private lateinit var assetsRouter: AssetsRouter

    @MockK
    private lateinit var referralRouter: ReferralRouter

    @MockK
    private lateinit var router: WalletRouter

    @MockK
    private lateinit var mainRouter: MainRouter

    @MockK
    private lateinit var polkaswapRouter: PolkaswapRouter

    @MockK
    private lateinit var coroutineManager: CoroutineManager

    @MockK
    private lateinit var demeterFarmingInteractor: DemeterFarmingInteractor

    @MockK
    private lateinit var nexusPortfolioRepository: NexusPortfolioRepository

    @MockK
    private lateinit var nexusTransactionCoordinator: NexusTransactionCoordinator

    @MockK(relaxed = true)
    private lateinit var nexusPresentation: NexusAssetPresentation

    @MockK(relaxed = true)
    private lateinit var sendSound: SendSound

    /** Every "test-…" text is a Taira address and every "cn…" one SORA2's; whom it was asked to suggest, and for whom. */
    private val suggested = mutableListOf<Triple<WalletNetworkId, String, List<String>>>()
    private var suggestions = listOf(SendRecipientRow("test-savings", "Savings"), SendRecipientRow("test-friend"))
    private var loadSuggestions: suspend (List<String>) -> List<SendRecipientRow> = { suggestions }
    private val recipientBook = object : SendRecipientBook {
        override suspend fun suggestions(network: WalletNetworkId, walletId: String, sentTo: List<String>): List<SendRecipientRow> {
            suggested += Triple(network, walletId, sentTo)
            return loadSuggestions(sentTo)
        }
        override fun isAddress(network: WalletNetworkId, text: String) =
            text.startsWith(if (network == WalletNetworkId.SORA2) "cn" else "test-")
    }

    private lateinit var cardsHubViewModel: CardsHubViewModel
    private lateinit var favoriteReadFailure: MutableStateFlow<Throwable?>

    private val account = SoraAccount("address", "name")
    private val secondAccount = SoraAccount("second-address", "second-name")
    private lateinit var selectedAccountFlow: MutableStateFlow<SoraAccount>
    private lateinit var firstXorFlow: MutableStateFlow<Asset?>
    private lateinit var secondXorFlow: MutableStateFlow<Asset?>
    private lateinit var nexusPortfolioFlow: MutableStateFlow<List<NexusPortfolioBalance>>

    @OptIn(ExperimentalStdlibApi::class)
    @Before
    fun setUp() = runTest {
        nexusPortfolioFlow = MutableStateFlow(emptyList())
        every { nexusPortfolioRepository.observeCurrentWallet() } returns nexusPortfolioFlow
        mockkObject(OptionsProvider)
        every { OptionsProvider.header } returns "test android client"
        selectedAccountFlow = MutableStateFlow(account)
        firstXorFlow = MutableStateFlow(
            TestAssets.xorAsset(BigDecimal("1.25")).copy(favorite = false)
        )
        secondXorFlow = MutableStateFlow(null)
        every { assetsInteractor.flowCurSoraAccount() } returns selectedAccountFlow
        every {
            assetsInteractor.subscribeAssetOfAccount(
                account,
                SubstrateOptionsProvider.feeAssetId,
            )
        } returns firstXorFlow
        every {
            assetsInteractor.subscribeAssetOfAccount(
                secondAccount,
                SubstrateOptionsProvider.feeAssetId,
            )
        } returns secondXorFlow
        favoriteReadFailure = MutableStateFlow(null)
        every { assetsInteractor.subscribeAssetsFavoriteOfAccount(account) } returns
            favoriteReadFailure.map { failure ->
                failure?.let { throw it }
                // XOR remains deliberately not favorite.
                listOf(TestAssets.valAsset())
            }
        every { poolsInteractor.subscribePoolsCacheOfAccount(account) } returns
            flow {
                emit(listOf(POOL_DATA))
            }
        coEvery { cardsHubInteractorImpl.updateCardVisibilityOnCardHub(any(), any(), any()) } returns Unit
        // Three accounts on this phone, one of them read-only.
        coEvery { cardsHubInteractorImpl.accountSigningCounts() } returns (3 to 2)
        coEvery { demeterFarmingInteractor.getFarmedPools() } returns emptyList()
        every { demeterFarmingInteractor.subscribeFarms(any()) } returns flow { emit("") }
        every { cardsHubInteractorImpl.subscribeVisibleCardsHubList() } returns
            flow {
                emit(
                    account to listOf(
                        CardHub(
                            CardHubType.ASSETS,
                            true,
                            0,
                            false
                        ),
                        CardHub(
                            CardHubType.POOLS,
                            true,
                            1,
                            false
                        ),
                        CardHub(
                            CardHubType.REFERRAL_SYSTEM,
                            visibility = true,
                            sortOrder = 2,
                            collapsed = false
                        )
                    )
                )
            }
        every { coroutineManager.io } returns this.coroutineContext[CoroutineDispatcher]!!
        every { nexusTransactionCoordinator.isSending(any(), any()) } returns false
        every { assetsRouter.showAssetDetails(any()) } returns Unit
        every { nexusPresentation.recipients } returns recipientBook
        every { router.openQrCodeFlow() } returns Unit
        cardsHubViewModel = CardsHubViewModel(
            assetsInteractor,
            poolsInteractor,
            cardsHubInteractorImpl,
            demeterFarmingInteractor,
            numbersFormatter,
            router,
            mainRouter,
            assetsRouter,
            referralRouter,
            polkaswapRouter,
            coroutineManager,
            nexusPortfolioRepository,
            nexusTransactionCoordinator,
            nexusPresentation,
            sendSound,
        )
    }

    @Test
    fun `the upgrade sheet is given how many accounts can really sign`() = runTest {
        advanceUntilIdle()
        assertEquals(3, cardsHubViewModel.state.value.accountCount)
        assertEquals(2, cardsHubViewModel.state.value.signingAccountCount)
    }

    @Test
    fun `failed downstream holdings read clears previous cards without crashing`() = runTest {
        advanceUntilIdle()
        assertTrue(cardsHubViewModel.state.value.cards.isNotEmpty())
        io.mockk.mockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics)
        every { jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(any()) } just Runs
        try {
            favoriteReadFailure.value = IllegalStateException("PI_INDEXER_GRAPHQL_ERROR")
            advanceUntilIdle()
            assertTrue(cardsHubViewModel.state.value.cards.isEmpty())
            assertFalse(cardsHubViewModel.state.value.loading)
        } finally { io.mockk.unmockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics) }
    }

    @Test
    fun `cancelled downstream holdings read is not converted to unavailable state`() = runTest {
        advanceUntilIdle()
        val before = cardsHubViewModel.state.value
        io.mockk.mockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics)
        every { jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(any()) } just Runs
        try {
            favoriteReadFailure.value = kotlinx.coroutines.CancellationException("stop display subscription")
            advanceUntilIdle()
            assertEquals(before, cardsHubViewModel.state.value)
            io.mockk.verify(exactly = 0) { jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(any()) }
        } finally { io.mockk.unmockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics) }
    }

    @Test
    fun `SORA2 portfolio keeps XOR row when XOR is not favorite`() = runTest {
        advanceUntilIdle()

        val sora2 = cardsHubViewModel.sora2Portfolio.value
        assertNotNull(sora2)
        assertEquals(account.substrateAddress, sora2?.address)
        assertEquals(
            firstXorFlow.value?.balance?.transferable
                ?.stripTrailingZeros()
                ?.toPlainString(),
            sora2?.xorQuantity,
        )
    }

    @Test
    fun `SORA2 account switch never pairs address with another wallet balance`() = runTest {
        advanceUntilIdle()
        assertEquals(
            account.substrateAddress to "1.25",
            cardsHubViewModel.sora2Portfolio.value?.let {
                it.address to it.xorQuantity
            },
        )

        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()

        assertEquals(
            secondAccount.substrateAddress,
            cardsHubViewModel.sora2Portfolio.value?.address,
        )
        assertNull(cardsHubViewModel.sora2Portfolio.value?.xorQuantity)

        secondXorFlow.value =
            TestAssets.xorAsset(BigDecimal("9.5")).copy(favorite = false)
        advanceUntilIdle()

        assertEquals(
            secondAccount.substrateAddress to "9.5",
            cardsHubViewModel.sora2Portfolio.value?.let {
                it.address to it.xorQuantity
            },
        )
    }

    @Test
    fun `account switch dismisses previous wallet Nexus confirmation`() = runTest {
        val previousWalletBalance = NexusPortfolioBalance(
            walletId = account.substrateAddress,
            networkId = WalletNetworkId.MINAMOTO,
            networkName = "Minamoto",
            isTestnet = false,
            address = "previous-wallet-minamoto-address",
            xorQuantity = "1",
            assetDefinitionId = CANONICAL_XOR_DEFINITION_ID,
            explorerBaseUrl = "https://minamoto-explorer.sora.org",
            sendAvailable = true,
            pendingTransactions = emptyList(),
            confirmedTransfers = emptyList(),
            historyErrorCode = null,
            errorCode = null,
        )
        nexusPortfolioFlow.value = listOf(previousWalletBalance)
        advanceUntilIdle()

        cardsHubViewModel.openNexusSend(previousWalletBalance)
        assertTrue(cardsHubViewModel.nexusSend.value.visible)

        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()

        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.network)
    }

    @Test
    fun `Nexus send entry rejects a row from another wallet`() = runTest {
        advanceUntilIdle()
        val otherWalletBalance = NexusPortfolioBalance(
            walletId = secondAccount.substrateAddress,
            networkId = WalletNetworkId.TAIRA,
            networkName = "Taira Testnet",
            isTestnet = true,
            address = "other-wallet-taira-address",
            xorQuantity = "1",
            assetDefinitionId = CANONICAL_XOR_DEFINITION_ID,
            explorerBaseUrl = "https://taira-explorer.sora.org",
            sendAvailable = true,
            pendingTransactions = emptyList(),
            confirmedTransfers = emptyList(),
            historyErrorCode = null,
            errorCode = null,
        )

        cardsHubViewModel.openNexusSend(otherWalletBalance)

        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.network)
    }

    @Test
    fun `Nexus preparation uses immutable row wallet while cards state lags`() = runTest {
        advanceUntilIdle()
        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()
        val secondWalletBalance = nexusBalance(
            walletId = secondAccount.substrateAddress,
            networkId = WalletNetworkId.MINAMOTO,
        )
        nexusPortfolioFlow.value = listOf(secondWalletBalance)
        coEvery { nexusTransactionCoordinator.prepare(any()) } throws
            IllegalStateException("EXPECTED_STOP")
        advanceUntilIdle()

        cardsHubViewModel.openNexusSend(secondWalletBalance)
        cardsHubViewModel.setNexusRecipient("second-wallet-recipient")
        cardsHubViewModel.setNexusAmount("1")
        cardsHubViewModel.prepareNexusSend()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            nexusTransactionCoordinator.prepare(
                match {
                    it.walletId == secondAccount.substrateAddress &&
                        it.networkId == WalletNetworkId.MINAMOTO
                }
            )
        }
        assertEquals("EXPECTED_STOP", cardsHubViewModel.nexusSend.value.errorCode)
    }

    @Test
    fun `account switch cancels in-flight Nexus preparation without stale UI write`() = runTest {
        advanceUntilIdle()
        val balance = nexusBalance(
            walletId = account.substrateAddress,
            networkId = WalletNetworkId.MINAMOTO,
        )
        nexusPortfolioFlow.value = listOf(balance)
        val preparationStarted = CompletableDeferred<Unit>()
        val preparationCancelled = CompletableDeferred<Unit>()
        coEvery { nexusTransactionCoordinator.prepare(any()) } coAnswers {
            preparationStarted.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                preparationCancelled.complete(Unit)
            }
        }
        advanceUntilIdle()

        cardsHubViewModel.openNexusSend(balance)
        cardsHubViewModel.setNexusRecipient("recipient")
        cardsHubViewModel.setNexusAmount("1")
        cardsHubViewModel.prepareNexusSend()
        preparationStarted.await()

        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()

        assertTrue(preparationCancelled.isCompleted)
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.network)
        assertNull(cardsHubViewModel.nexusSend.value.prepared)
        assertNull(cardsHubViewModel.nexusSend.value.errorCode)
    }

    @Test
    fun `removing Taira row invalidates receive and send actions`() = runTest {
        advanceUntilIdle()
        val taira = nexusBalance(
            walletId = account.substrateAddress,
            networkId = WalletNetworkId.TAIRA,
        )
        nexusPortfolioFlow.value = listOf(taira)
        advanceUntilIdle()

        assertTrue(cardsHubViewModel.isCurrentNexusBalance(taira))
        cardsHubViewModel.openNexusSend(taira)
        assertTrue(cardsHubViewModel.nexusSend.value.visible)

        // This is the observable result when Test Networks is disabled: the
        // repository removes Taira immediately, before any action can run.
        nexusPortfolioFlow.value = emptyList()
        advanceUntilIdle()

        assertFalse(cardsHubViewModel.isCurrentNexusBalance(taira))
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        cardsHubViewModel.openNexusSend(taira)
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
    }

    @Test
    fun `SORA2 actions reject a stale wallet row at tap time`() = runTest {
        advanceUntilIdle()
        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()

        assertFalse(cardsHubViewModel.isCurrentSora2Wallet(account.substrateAddress))
        cardsHubViewModel.openSora2Receive(account.substrateAddress)
        cardsHubViewModel.openSora2Xor(account.substrateAddress)
        verify(exactly = 0) { router.openQrCodeFlow() }
        verify(exactly = 0) {
            assetsRouter.showAssetDetails(SubstrateOptionsProvider.feeAssetId)
        }

        cardsHubViewModel.openSora2Receive(secondAccount.substrateAddress)
        cardsHubViewModel.openSora2Xor(secondAccount.substrateAddress)
        verify(exactly = 1) { router.openQrCodeFlow() }
        verify(exactly = 1) {
            assetsRouter.showAssetDetails(SubstrateOptionsProvider.feeAssetId)
        }
    }

    @Test
    fun `network choices list only the selected wallet main network first`() = runTest {
        advanceUntilIdle()
        val taira = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
        val nexus = nexusBalance(account.substrateAddress, WalletNetworkId.MINAMOTO)
            .copy(networkLive = false, xorQuantity = null, sendAvailable = false)
        val otherWallet = nexusBalance(secondAccount.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(taira, otherWallet, nexus)
        advanceUntilIdle()

        val receive = cardsHubViewModel.networkChoices(WalletNetworkAction.RECEIVE)
        assertEquals(
            listOf(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA),
            receive.map { it.id },
        )
        assertEquals(account.substrateAddress, receive.first().address)
        assertEquals(taira.address, receive.last().address)
        assertTrue(receive.all { it.isAvailable })

        val send = cardsHubViewModel.networkChoices(WalletNetworkAction.SEND)
        assertEquals(listOf(true, false, true), send.map { it.isAvailable })

        // Another wallet's rows never become choices.
        selectedAccountFlow.value = secondAccount
        advanceUntilIdle()
        assertTrue(cardsHubViewModel.networkChoices(WalletNetworkAction.RECEIVE).none { it.address == taira.address })
    }

    @Test
    fun `the Send form's networks follow the wallet and never another one's`() = runTest {
        val seen = mutableListOf<List<WalletNetworkId>>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            cardsHubViewModel.sendNetworks.collect { choices -> seen += choices.map { it.id } }
        }
        advanceUntilIdle()
        assertEquals(listOf(WalletNetworkId.SORA2), seen.last())
        val taira = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(taira, nexusBalance(secondAccount.substrateAddress, WalletNetworkId.MINAMOTO))
        advanceUntilIdle()
        assertEquals(listOf(WalletNetworkId.SORA2, WalletNetworkId.TAIRA), seen.last())
        assertEquals(taira, cardsHubViewModel.nexusRow(WalletNetworkId.TAIRA))
        assertNull(cardsHubViewModel.nexusRow(WalletNetworkId.MINAMOTO))
        job.cancel()
    }

    @Test
    fun `call remove referral card EXPECT change card visibility`() = runTest {
        cardsHubViewModel.onRemoveReferralCard()
        advanceUntilIdle()
        coVerify {
            cardsHubInteractorImpl.updateCardVisibilityOnCardHub(
                any(),
                CardHubType.REFERRAL_SYSTEM.hubName,
                visible = false,
            )
        }
    }

    private fun nexusBalance(
        walletId: String,
        networkId: WalletNetworkId,
    ) = NexusPortfolioBalance(
        walletId = walletId,
        networkId = networkId,
        networkName = if (networkId == WalletNetworkId.TAIRA) "Taira Testnet" else "Minamoto",
        isTestnet = networkId == WalletNetworkId.TAIRA,
        address = "$walletId-${networkId.wireId}-address",
        xorQuantity = "1",
        assetDefinitionId = CANONICAL_XOR_DEFINITION_ID,
        explorerBaseUrl = "https://example.invalid",
        sendAvailable = true,
        pendingTransactions = emptyList(),
        confirmedTransfers = emptyList(),
        historyErrorCode = null,
        errorCode = null,
    )

    private companion object {
        const val CANONICAL_XOR_DEFINITION_ID = "6TEAJqbb8oEPmLncoNiMRbLEK6tw"
    }

    @Test fun `hub actions route to the selected account and pool`() = runTest {
        advanceUntilIdle()
        every { router.openQrCodeFlow(shouldNavigateToScannerDirectly = true) } returns Unit
        every { router.openEditCardsHub() } returns Unit
        every { polkaswapRouter.showPoolDetails(any()) } returns Unit
        every { polkaswapRouter.showPoolSettings() } returns Unit
        every { referralRouter.showReferrals() } returns Unit
        every { mainRouter.showAccountDetails(any()) } returns Unit
        cardsHubViewModel.openQrScanner(); cardsHubViewModel.onEditViewClick()
        cardsHubViewModel.onPoolClick("xor" to "val")
        cardsHubViewModel.onOpenFullCard(FavoritePoolsCardState(jp.co.soramitsu.common_wallet.presentation.compose.states.PoolsListState(emptyList())))
        cardsHubViewModel.onStartReferral(); cardsHubViewModel.onBackupBannerClick()
        io.mockk.verify(exactly = 1) {
            router.openQrCodeFlow(shouldNavigateToScannerDirectly = true); router.openEditCardsHub(); polkaswapRouter.showPoolDetails("xor" to "val")
            polkaswapRouter.showPoolSettings(); referralRouter.showReferrals(); mainRouter.showAccountDetails(account.substrateAddress)
        }
    }
    @Test fun `the home shows its cards while the farm rewards are still loading`() = runTest {
        // A slow or unreachable node never answers the farm read; the home must not wait for it.
        coEvery { demeterFarmingInteractor.getFarmedPools() } coAnswers { awaitCancellation() }
        val viewModel = CardsHubViewModel(
            assetsInteractor, poolsInteractor, cardsHubInteractorImpl, demeterFarmingInteractor, numbersFormatter,
            router, mainRouter, assetsRouter, referralRouter, polkaswapRouter, coroutineManager,
            nexusPortfolioRepository, nexusTransactionCoordinator, nexusPresentation, sendSound,
        )
        advanceUntilIdle()
        assertFalse(viewModel.state.value.loading)
        val cards = viewModel.state.value.cards.filterIsInstance<TitledAmountCardState>()
        assertTrue(cards.any { it.state is FavoriteAssetsCardState })
        assertTrue(cards.any { it.state is FavoritePoolsCardState })
    }
    @Test fun `the home keeps its cards when the farm rewards could not be read`() = runTest {
        coEvery { demeterFarmingInteractor.getFarmedPools() } throws java.io.IOException("socket closed")
        val viewModel = CardsHubViewModel(
            assetsInteractor, poolsInteractor, cardsHubInteractorImpl, demeterFarmingInteractor, numbersFormatter,
            router, mainRouter, assetsRouter, referralRouter, polkaswapRouter, coroutineManager,
            nexusPortfolioRepository, nexusTransactionCoordinator, nexusPresentation, sendSound,
        )
        advanceUntilIdle()
        val cards = viewModel.state.value.cards.filterIsInstance<TitledAmountCardState>()
        assertTrue(cards.any { it.state is FavoriteAssetsCardState })
        assertTrue(cards.any { it.state is FavoritePoolsCardState })
    }
    // Audit item 14, finished: a claim known on this phone is an entry on the wallet home for as
    // long as it is pending. Nothing about it opens after the PIN.
    @Test fun `the home shows its Claim entry while a claim is known and drops it when it is done`() = runTest {
        val pending = MutableStateFlow(false)
        every { cardsHubInteractorImpl.flowClaimPending() } returns pending
        val shown = mutableListOf<Boolean>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            cardsHubViewModel.claimPending.collect { shown += it }
        }
        advanceUntilIdle()
        assertEquals(listOf(false), shown)
        // The check after the PIN found a claim: the entry appears on the open home.
        pending.value = true
        advanceUntilIdle()
        // The claim completed (or another account without one was selected).
        pending.value = false
        advanceUntilIdle()
        assertEquals(listOf(false, true, false), shown)
        job.cancel()
    }
    @Test fun `the Claim entry opens the claim screen and only when it is tapped`() = runTest {
        every { cardsHubInteractorImpl.flowClaimPending() } returns MutableStateFlow(true)
        every { mainRouter.showClaim() } returns Unit
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            cardsHubViewModel.claimPending.collect { }
        }
        advanceUntilIdle()
        assertTrue(cardsHubViewModel.claimPending.value)
        io.mockk.verify(exactly = 0) { mainRouter.showClaim() }
        cardsHubViewModel.onClaimClick()
        io.mockk.verify(exactly = 1) { mainRouter.showClaim() }
        job.cancel()
    }
    @Test fun `a claim state that cannot be read shows no entry and leaves the home as it is`() = runTest {
        every { cardsHubInteractorImpl.flowClaimPending() } returns
            kotlinx.coroutines.flow.flow { throw java.io.IOException("preferences busy") }
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            cardsHubViewModel.claimPending.collect { }
        }
        advanceUntilIdle()
        assertFalse(cardsHubViewModel.claimPending.value)
        assertFalse(cardsHubViewModel.state.value.loading)
        job.cancel()
    }
    @Test fun `classic home asset, account and full card taps open their screens`() = runTest {
        advanceUntilIdle()
        every { mainRouter.showAccountList() } returns Unit
        every { router.showAssetSettings() } returns Unit
        cardsHubViewModel.onAssetClick("token-id"); cardsHubViewModel.onAccountClick()
        cardsHubViewModel.onOpenFullCard(FavoriteAssetsCardState(emptyList()))
        io.mockk.verify(exactly = 1) {
            assetsRouter.showAssetDetails("token-id"); mainRouter.showAccountList(); router.showAssetSettings()
        }
    }
    @Test fun `a failing XOR balance read leaves the SORA2 row without a balance, not another wallet's`() = runTest {
        every { assetsInteractor.subscribeAssetOfAccount(account, SubstrateOptionsProvider.feeAssetId) } returns
            flow { throw java.io.IOException("node unreachable") }
        val viewModel = CardsHubViewModel(
            assetsInteractor, poolsInteractor, cardsHubInteractorImpl, demeterFarmingInteractor, numbersFormatter,
            router, mainRouter, assetsRouter, referralRouter, polkaswapRouter, coroutineManager,
            nexusPortfolioRepository, nexusTransactionCoordinator, nexusPresentation, sendSound,
        )
        advanceUntilIdle()
        assertEquals(account.substrateAddress, viewModel.sora2Portfolio.value?.address)
        assertNull(viewModel.sora2Portfolio.value?.xorQuantity)
    }
    @Test fun `collapsing the pool card persists the requested collapsed state`() = runTest {
        coEvery { cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(any(), any(), any()) } returns Unit
        advanceUntilIdle()
        val card = cardsHubViewModel.state.value.cards.filterIsInstance<TitledAmountCardState>()
            .first { it.state is FavoritePoolsCardState }
        card.onCollapseClick(); advanceUntilIdle()
        coVerify(exactly = 1) {
            cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(account.substrateAddress, CardHubType.POOLS.hubName, true)
        }
    }

    @Test fun `identical cards on a new wallet reject stale collapse events while balances load`() = runTest {
        val cards = listOf(CardHub(CardHubType.ASSETS, true, 0, false))
        val selected = MutableStateFlow(account to cards)
        val nextAssets = kotlinx.coroutines.flow.MutableSharedFlow<List<Asset>>()
        every { cardsHubInteractorImpl.subscribeVisibleCardsHubList() } returns selected
        every { assetsInteractor.subscribeAssetsFavoriteOfAccount(secondAccount) } returns nextAssets
        coEvery { cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(any(), any(), any()) } returns Unit
        val vm = CardsHubViewModel(
            assetsInteractor, poolsInteractor, cardsHubInteractorImpl, demeterFarmingInteractor, numbersFormatter,
            router, mainRouter, assetsRouter, referralRouter, polkaswapRouter, coroutineManager,
            nexusPortfolioRepository, nexusTransactionCoordinator, nexusPresentation, sendSound,
        )
        advanceUntilIdle()
        val previous = vm.state.value.cards.single() as TitledAmountCardState
        selected.value = secondAccount to cards
        advanceUntilIdle()
        assertTrue(vm.state.value.cards.isEmpty())
        previous.onCollapseClick()
        advanceUntilIdle()
        coVerify(exactly = 0) { cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(any(), any(), any()) }
        selected.value = account to cards
        advanceUntilIdle()
        assertEquals(1, vm.state.value.cards.size)
        selected.value = secondAccount to cards
        advanceUntilIdle()
        assertTrue(vm.state.value.cards.isEmpty())
        nextAssets.emit(listOf(TestAssets.valAsset()))
        advanceUntilIdle()
        (vm.state.value.cards.single() as TitledAmountCardState).onCollapseClick()
        advanceUntilIdle()
        coVerify(exactly = 1) {
            cardsHubInteractorImpl.updateCardCollapsedStateOnCardHub(secondAccount.substrateAddress, CardHubType.ASSETS.hubName, true)
        }
    }
    private suspend fun kotlinx.coroutines.test.TestScope.reviewNexusSend(
        requestWallet: String = account.substrateAddress,
        requestNetwork: WalletNetworkId = WalletNetworkId.TAIRA,
    ): jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPreparedSend {
        advanceUntilIdle()
        val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA).copy(historyHasMore = true)
        nexusPortfolioFlow.value = listOf(balance); advanceUntilIdle()
        val prepared = jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPreparedSend(
            jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendRequest(requestWallet, requestNetwork, "recipient", "0.25"),
            "recipient", "0.25", CANONICAL_XOR_DEFINITION_ID, "0.01", "1", "quote-fixture", io.mockk.mockk(), io.mockk.mockk(),
        )
        coEvery { nexusTransactionCoordinator.prepare(any()) } returns prepared
        cardsHubViewModel.openNexusSend(balance)
        cardsHubViewModel.setNexusRecipient(" recipient "); cardsHubViewModel.setNexusAmount("0.25")
        cardsHubViewModel.prepareNexusSend(); advanceUntilIdle()
        assertEquals(prepared, cardsHubViewModel.nexusSend.value.prepared)
        assertFalse(cardsHubViewModel.nexusSend.value.preparing)
        return prepared
    }
    /** A confirmed transfer whose progress the test tells. */
    private class Sent {
        private val told = kotlinx.coroutines.channels.Channel<NexusSendProgress>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        var cancelled = false
        val flow: kotlinx.coroutines.flow.Flow<NexusSendProgress> = kotlinx.coroutines.flow.flow {
            try {
                for (progress in told) emit(progress)
            } catch (error: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw error
            }
        }
        fun tell(stage: NexusSendStage, state: String? = null) =
            told.trySend(NexusSendProgress(stage, state?.let { NexusSendResult("id", "hash", it) }))
        fun over() = told.close()
        fun fail(error: Throwable) = told.close(error)
    }
    private fun sends(prepared: NexusPreparedSend) = Sent().also { sent ->
        every { nexusTransactionCoordinator.send(prepared) } returns sent.flow
    }
    @Test fun `Nexus review confirms exactly once and keeps the final result immutable`() = runTest {
        val prepared = reviewNexusSend()
        val result = NexusSendResult("local", "0x" + "12".repeat(32), "FINALIZED")
        every { nexusTransactionCoordinator.send(prepared) } returns
            kotlinx.coroutines.flow.flowOf(NexusSendProgress(NexusSendStage.SUCCEEDED, result))
        cardsHubViewModel.confirmNexusSend(); advanceUntilIdle()
        assertEquals(result, cardsHubViewModel.nexusSend.value.result)
        assertFalse(cardsHubViewModel.nexusSend.value.submitting)
        cardsHubViewModel.confirmNexusSend(); cardsHubViewModel.setNexusRecipient("changed"); cardsHubViewModel.setNexusAmount("0.5"); cardsHubViewModel.editNexusSend()
        assertEquals("recipient", cardsHubViewModel.nexusSend.value.recipient)
        assertEquals("0.25", cardsHubViewModel.nexusSend.value.amount)
        verify(exactly = 1) { nexusTransactionCoordinator.send(prepared) }
        cardsHubViewModel.closeNexusSend(); assertFalse(cardsHubViewModel.nexusSend.value.visible)
    }
    @Test fun `editing a Nexus review discards its quote and allows fresh input`() = runTest {
        reviewNexusSend()
        cardsHubViewModel.setNexusAmount("0.5"); assertEquals("0.25", cardsHubViewModel.nexusSend.value.amount)
        cardsHubViewModel.editNexusSend()
        assertNull(cardsHubViewModel.nexusSend.value.prepared)
        cardsHubViewModel.setNexusAmount("0.5"); assertEquals("0.5", cardsHubViewModel.nexusSend.value.amount)
        cardsHubViewModel.confirmNexusSend()
        verify(exactly = 0) { nexusTransactionCoordinator.send(any()) }
    }

    @Test fun `back from a frozen review restores the freshest balance to the draft`() = runTest {
        val prepared = reviewNexusSend()
        val reviewed = send.network!!
        rows(reviewed.copy(xorQuantity = "0.1"))
        assertEquals(prepared, send.prepared)
        assertEquals(reviewed, send.network)
        cardsHubViewModel.nexusSendBack()
        assertEquals(NexusSendStep.FORM, send.step())
        assertEquals("0.25", send.amount)
        assertEquals("0.1", send.network?.xorQuantity)
        assertEquals(SendButton.NotEnough("XOR"), send.button())
    }

    @Test fun `a failed preparation restores balance updates received while checking the quote`() = runTest {
        openForm()
        cardsHubViewModel.setNexusRecipient("test-friend")
        cardsHubViewModel.setNexusAmount("0.25")
        val pending = CompletableDeferred<Unit>()
        coEvery { nexusTransactionCoordinator.prepare(any()) } coAnswers {
            pending.await()
            error("NEXUS_QUOTE_FAILED")
        }
        cardsHubViewModel.prepareNexusSend()
        runCurrent()
        rows(taira().copy(xorQuantity = "0.1"))
        pending.complete(Unit)
        advanceUntilIdle()
        assertEquals("NEXUS_QUOTE_FAILED", send.errorCode)
        assertEquals("0.1", send.network?.xorQuantity)
        assertEquals(SendButton.NotEnough("XOR"), send.button())
    }

    @Test fun `an expired unsent quote restores the current balance without another refresh`() = runTest {
        val prepared = reviewNexusSend()
        val pending = sends(prepared)
        cardsHubViewModel.confirmNexusSend()
        runCurrent()
        rows(send.network!!.copy(xorQuantity = "0.1"))
        pending.fail(jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusNotSubmittedException(
            IllegalStateException("TAIRA_QUOTE_EXPIRED")
        ))
        advanceUntilIdle()
        assertEquals(NexusSendStep.FORM, send.step())
        assertEquals("TAIRA_QUOTE_EXPIRED", send.errorCode)
        assertEquals("0.1", send.network?.xorQuantity)
        assertEquals(SendButton.NotEnough("XOR"), send.button())
    }

    @Test fun `a late Review tap cannot request a quote when the balance no longer covers the amount`() = runTest {
        openForm()
        cardsHubViewModel.setNexusRecipient("test-friend")
        cardsHubViewModel.setNexusAmount("0.25")
        assertEquals(SendButton.Review(true), send.button())
        rows(taira().copy(xorQuantity = "0.1"))
        cardsHubViewModel.prepareNexusSend()
        advanceUntilIdle()
        coVerify(exactly = 0) { nexusTransactionCoordinator.prepare(any()) }
        assertNull(send.errorCode)
        assertEquals(SendButton.NotEnough("XOR"), send.button())
    }

    @Test fun `a late recipient callback cannot leave a different person in the form after Back`() = runTest {
        reviewNexusSend()
        cardsHubViewModel.nexusRecipient.paste("test-other")
        cardsHubViewModel.nexusSendBack()
        assertEquals("recipient", send.recipient)
        assertEquals(send.recipient, recipient.chosen?.address)
    }

    @Test fun `a cancelled quote request leaves the active form available for another review`() = runTest {
        openForm()
        cardsHubViewModel.setNexusRecipient("test-friend")
        cardsHubViewModel.setNexusAmount("0.25")
        coEvery { nexusTransactionCoordinator.prepare(any()) } throws kotlinx.coroutines.CancellationException("cancelled read")
        cardsHubViewModel.prepareNexusSend()
        advanceUntilIdle()
        assertFalse(send.preparing)
        assertEquals(SendButton.Review(true), send.button())
        cardsHubViewModel.prepareNexusSend()
        advanceUntilIdle()
        coVerify(exactly = 2) { nexusTransactionCoordinator.prepare(any()) }
    }

    @Test fun `a confirmation interrupted before any result cannot lock the screen or be repeated`() = runTest {
        val prepared = reviewNexusSend()
        sends(prepared).fail(kotlinx.coroutines.CancellationException("interrupted"))
        cardsHubViewModel.confirmNexusSend()
        advanceUntilIdle()
        assertFalse(send.submitting)
        assertTrue(send.submissionNeedsCheck)
        assertEquals(NexusSendStep.OUTCOME, send.step())
        cardsHubViewModel.confirmNexusSend()
        verify(exactly = 1) { nexusTransactionCoordinator.send(prepared) }
        cardsHubViewModel.nexusSendBack()
        assertFalse(send.visible)
    }
    @Test fun `Nexus submission ambiguity stays locked against a second submission`() = runTest {
        val prepared = reviewNexusSend()
        sends(prepared).fail(IllegalStateException("transport lost"))
        cardsHubViewModel.confirmNexusSend(); advanceUntilIdle()
        assertTrue(cardsHubViewModel.nexusSend.value.submissionNeedsCheck)
        assertEquals("transport lost", cardsHubViewModel.nexusSend.value.errorCode)
        assertNull(cardsHubViewModel.nexusSend.value.prepared)
        cardsHubViewModel.editNexusSend(); cardsHubViewModel.prepareNexusSend(); cardsHubViewModel.confirmNexusSend()
        coVerify(exactly = 1) { nexusTransactionCoordinator.prepare(any()) }
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }
    }
    @Test fun `an expired unsent quote returns to the draft for a current fresh review`() = runTest {
        val prepared = reviewNexusSend()
        sends(prepared).fail(
            jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusNotSubmittedException(
                IllegalStateException("TAIRA_QUOTE_EXPIRED")
            )
        )
        cardsHubViewModel.confirmNexusSend(); advanceUntilIdle()
        val draft = cardsHubViewModel.nexusSend.value
        assertEquals(NexusSendStep.FORM, draft.step())
        assertTrue(draft.visible)
        assertFalse(draft.submissionNeedsCheck)
        assertFalse(draft.submitting)
        assertNull(draft.prepared)
        assertNull(draft.result)
        assertEquals("TAIRA_QUOTE_EXPIRED", draft.errorCode)
        assertEquals("recipient", draft.recipient)
        assertEquals("0.25", draft.amount)
        cardsHubViewModel.confirmNexusSend()
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }

        val refreshed = nexusPortfolioFlow.value.single().copy(xorQuantity = "2")
        nexusPortfolioFlow.value = listOf(refreshed); advanceUntilIdle()
        cardsHubViewModel.prepareNexusSend(); advanceUntilIdle()
        assertEquals(refreshed, cardsHubViewModel.nexusSend.value.network)
        assertEquals(prepared, cardsHubViewModel.nexusSend.value.prepared)
        assertNull(cardsHubViewModel.nexusSend.value.errorCode)
        coVerify(exactly = 2) { nexusTransactionCoordinator.prepare(any()) }

        // A wallet change still clears the recovered draft and its freshly reviewed quote.
        selectedAccountFlow.value = secondAccount; advanceUntilIdle()
        cardsHubViewModel.prepareNexusSend(); cardsHubViewModel.confirmNexusSend()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        coVerify(exactly = 2) { nexusTransactionCoordinator.prepare(any()) }
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }
    }
    @Test fun `a Nexus quote for another wallet or network is cleared before any submission`() = runTest {
        for ((wallet, network) in listOf(secondAccount.substrateAddress to WalletNetworkId.TAIRA, account.substrateAddress to WalletNetworkId.MINAMOTO)) {
            reviewNexusSend(wallet, network)
            cardsHubViewModel.confirmNexusSend(); advanceUntilIdle()
            assertFalse(cardsHubViewModel.nexusSend.value.visible)
            assertNull(cardsHubViewModel.nexusSend.value.prepared)
        }
        verify(exactly = 0) { nexusTransactionCoordinator.send(any()) }
    }
    @Test fun `Nexus confirmation cannot be closed edited or repeated while transport runs`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        assertTrue(cardsHubViewModel.nexusSend.value.submitting)
        cardsHubViewModel.confirmNexusSend(); cardsHubViewModel.closeNexusSend(); cardsHubViewModel.editNexusSend()
        sent.tell(NexusSendStage.SIGNING); runCurrent()
        cardsHubViewModel.confirmNexusSend(); cardsHubViewModel.closeNexusSend(); cardsHubViewModel.editNexusSend()
        cardsHubViewModel.showNexusSendDetails()
        assertTrue(cardsHubViewModel.nexusSend.value.visible)
        assertEquals(NexusSendStep.STATUS, cardsHubViewModel.nexusSend.value.step())
        assertEquals(prepared, cardsHubViewModel.nexusSend.value.prepared)
        sent.tell(NexusSendStage.SENDING, "SIGNED"); advanceUntilIdle()
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }
        assertEquals("SIGNED", cardsHubViewModel.nexusSend.value.result!!.state)
        assertFalse(cardsHubViewModel.nexusSend.value.submitting)
    }
    @Test fun `a selected wallet change cancels Nexus transport display without publishing a stale result`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        selectedAccountFlow.value = secondAccount; advanceUntilIdle()
        assertTrue(sent.cancelled); assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.result)
    }
    @Test fun `history pagination only asks the repository for a current incomplete history`() = runTest {
        reviewNexusSend()
        val current = nexusPortfolioFlow.value.single()
        every { nexusPortfolioRepository.loadMoreHistory(any(), any()) } just Runs
        cardsHubViewModel.loadMoreNexusHistory(current)
        nexusPortfolioFlow.value = listOf(current.copy(historyHasMore = false)); advanceUntilIdle()
        cardsHubViewModel.loadMoreNexusHistory(current)
        cardsHubViewModel.loadMoreNexusHistory(current.copy(walletId = "stale-wallet"))
        verify(exactly = 1) { nexusPortfolioRepository.loadMoreHistory(account.substrateAddress, WalletNetworkId.TAIRA) }
    }


    private fun toolbarTitle(): Any? = cardsHubViewModel.toolbarState.value?.basic?.title
    private fun toolbarShown(): Boolean = cardsHubViewModel.toolbarState.value?.basic?.visibility == true

    @Test fun `each Nexus page gets the toolbar of the SORA2 page it matches and the home none`() = runTest {
        advanceUntilIdle()
        cardsHubViewModel.setCurDestination(theOnlyRoute)
        assertFalse(toolbarShown())
        cardsHubViewModel.setCurDestination(NexusRoutes.ASSET)
        assertTrue(toolbarShown()); assertEquals("", toolbarTitle())
        cardsHubViewModel.setCurDestination(NexusRoutes.RECEIVE)
        assertTrue(toolbarShown()); assertEquals(jp.co.soramitsu.common.R.string.wallet_receive_xor, toolbarTitle())
        cardsHubViewModel.setCurDestination(NexusRoutes.TRANSFER)
        assertFalse(toolbarShown())
        cardsHubViewModel.setCurDestination(NexusRoutes.SEND)
        assertEquals(jp.co.soramitsu.common.R.string.common_send, toolbarTitle())
    }

    @Test fun `the receive page of a network that is not live is titled as its address`() = runTest {
        advanceUntilIdle()
        val production = nexusBalance(account.substrateAddress, WalletNetworkId.MINAMOTO)
            .copy(networkLive = false, sendAvailable = false, xorQuantity = null)
        nexusPortfolioFlow.value = listOf(production); advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        cardsHubViewModel.setCurDestination(NexusRoutes.RECEIVE)
        cardsHubViewModel.loadNexusReceive(production); advanceUntilIdle()
        assertEquals(jp.co.soramitsu.common.R.string.nexus_production_address, toolbarTitle())
    }

    @Test fun `Send's toolbar follows its form, its review and the transfer's page`() = runTest {
        val prepared = reviewNexusSend()
        cardsHubViewModel.setCurDestination(NexusRoutes.SEND)
        assertEquals(jp.co.soramitsu.common.R.string.confirm_sending, toolbarTitle())
        cardsHubViewModel.editNexusSend(); runCurrent()
        assertEquals(jp.co.soramitsu.common.R.string.common_send, toolbarTitle())
        cardsHubViewModel.prepareNexusSend(); advanceUntilIdle()
        val sent = sends(prepared)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        // The status has its own close, and the page behind Details is a transaction page.
        assertFalse(toolbarShown())
        sent.tell(NexusSendStage.SUCCEEDED, "COMMITTED_PENDING_RECONCILIATION"); advanceUntilIdle()
        cardsHubViewModel.showNexusSendDetails(); advanceUntilIdle()
        assertEquals(NexusSendStep.OUTCOME, cardsHubViewModel.nexusSend.value.step())
        assertFalse(toolbarShown())
    }

    @Test fun `back on Send goes from the review to its form, then closes Send`() = runTest {
        reviewNexusSend()
        cardsHubViewModel.setCurDestination(NexusRoutes.SEND)
        cardsHubViewModel.onBackPressed()
        assertTrue(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.prepared)
        assertEquals("recipient", cardsHubViewModel.nexusSend.value.recipient)
        cardsHubViewModel.onNavIcon()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        // Send closed: back is the page's own again.
        cardsHubViewModel.onNavIcon()
        assertNotNull(cardsHubViewModel.navigationPop.value)
    }

    @Test fun `back on Send does nothing while the transfer is sent, and closes its outcome`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.setCurDestination(NexusRoutes.SEND)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        cardsHubViewModel.nexusSendBack(); cardsHubViewModel.onBackPressed()
        assertTrue(cardsHubViewModel.nexusSend.value.submitting)
        assertEquals(prepared, cardsHubViewModel.nexusSend.value.prepared)
        sent.tell(NexusSendStage.SENDING, "SIGNED"); advanceUntilIdle()
        cardsHubViewModel.nexusSendBack()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        cardsHubViewModel.nexusSendBack()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
    }

    @Test fun `the status is on screen with the tap, before the network is asked`() = runTest {
        val prepared = reviewNexusSend()
        sends(prepared)
        cardsHubViewModel.confirmNexusSend()
        val shown = cardsHubViewModel.nexusSend.value
        assertEquals(NexusSendStep.STATUS, shown.step())
        assertEquals(NexusSendStage.PREPARING, shown.stage)
        verify(exactly = 0) { nexusTransactionCoordinator.send(any()) }
    }

    @Test fun `the status follows the transfer to its end and then to its final row`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        for (stage in listOf(NexusSendStage.SIGNING, NexusSendStage.SENDING, NexusSendStage.RECEIVED)) {
            sent.tell(stage); runCurrent()
            assertEquals(stage, cardsHubViewModel.nexusSend.value.stage)
        }
        // It never goes back.
        sent.tell(NexusSendStage.SENDING); runCurrent()
        assertEquals(NexusSendStage.RECEIVED, cardsHubViewModel.nexusSend.value.stage)
        sent.tell(NexusSendStage.SUCCEEDED, "COMMITTED_PENDING_RECONCILIATION"); runCurrent()
        verify(exactly = 1) { sendSound.play() }
        val done = cardsHubViewModel.nexusSend.value
        assertEquals(NexusSendStep.STATUS, done.step())
        assertNotNull(done.succeededAtMillis)
        assertFalse(done.submissionNeedsCheck)
        sent.tell(NexusSendStage.SUCCEEDED, "FINALIZED"); sent.over(); advanceUntilIdle()
        assertEquals("FINALIZED", cardsHubViewModel.nexusSend.value.result?.state)
        assertEquals(done.succeededAtMillis, cardsHubViewModel.nexusSend.value.succeededAtMillis)
        verify(exactly = 1) { sendSound.play() }
        cardsHubViewModel.confirmNexusSend()
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }
        cardsHubViewModel.showNexusSendDetails()
        assertEquals(NexusSendStep.OUTCOME, cardsHubViewModel.nexusSend.value.step())
        cardsHubViewModel.closeNexusSend()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
    }

    @Test fun `a transfer nobody could say anything about stays locked until the network does`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        sent.tell(NexusSendStage.SENDING, "SIGNED"); sent.tell(NexusSendStage.CHECKING, "UNKNOWN"); runCurrent()
        assertFalse(cardsHubViewModel.nexusSend.value.submissionNeedsCheck)
        assertEquals(NexusSendStep.STATUS, cardsHubViewModel.nexusSend.value.step())
        sent.tell(NexusSendStage.UNKNOWN, "UNKNOWN"); runCurrent()
        assertTrue(cardsHubViewModel.nexusSend.value.submissionNeedsCheck)
        cardsHubViewModel.editNexusSend(); cardsHubViewModel.prepareNexusSend(); cardsHubViewModel.confirmNexusSend()
        assertEquals(NexusSendStep.STATUS, cardsHubViewModel.nexusSend.value.step())
        verify(exactly = 0) { sendSound.play() }
        sent.tell(NexusSendStage.SUCCEEDED, "FINALIZED"); runCurrent()
        verify(exactly = 1) { sendSound.play() }
        assertFalse(cardsHubViewModel.nexusSend.value.submissionNeedsCheck)
        assertEquals(NexusSendStage.SUCCEEDED, cardsHubViewModel.nexusSend.value.stage)
        verify(exactly = 1) { nexusTransactionCoordinator.send(any()) }
        coVerify(exactly = 1) { nexusTransactionCoordinator.prepare(any()) }
    }

    @Test fun `a balance that cannot be read closes the review but not a transfer on its way`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        val row = nexusPortfolioFlow.value.single()
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        sent.tell(NexusSendStage.SENDING, "SIGNED"); runCurrent()
        // Its journal row is written just then, and the balance is read again.
        nexusPortfolioFlow.value = listOf(row.copy(sendAvailable = false, xorQuantity = null, errorCode = "NEXUS_HTTP_500"))
        advanceUntilIdle()
        assertTrue(cardsHubViewModel.nexusSend.value.visible)
        sent.tell(NexusSendStage.SUCCEEDED, "COMMITTED_PENDING_RECONCILIATION"); advanceUntilIdle()
        assertEquals(NexusSendStage.SUCCEEDED, cardsHubViewModel.nexusSend.value.stage)
        // Another wallet's screen never shows it.
        selectedAccountFlow.value = secondAccount; advanceUntilIdle()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertTrue(sent.cancelled)
    }

    @Test fun `Send says an earlier transfer is still on its way and reviews nothing until it is known`() = runTest {
        reviewNexusSend()
        every { nexusTransactionCoordinator.isSending(account.substrateAddress, WalletNetworkId.TAIRA) } returns true
        cardsHubViewModel.openNexusSend(nexusPortfolioFlow.value.single())
        val shown = cardsHubViewModel.nexusSend.value
        assertEquals(NexusSendStep.FORM, shown.step())
        assertTrue(shown.needsStatusCheck())
        every { nexusTransactionCoordinator.isSending(any(), any()) } returns false
        cardsHubViewModel.openNexusSend(nexusPortfolioFlow.value.single())
        assertFalse(cardsHubViewModel.nexusSend.value.needsStatusCheck())
    }

    @Test fun `opening Send opens the connections its review and its confirmation read over`() = runTest {
        reviewNexusSend()
        coVerify(exactly = 1) { nexusTransactionCoordinator.warm(WalletNetworkId.TAIRA) }
    }

    @Test fun `closing the status while it is followed does not reopen it`() = runTest {
        val prepared = reviewNexusSend()
        val sent = sends(prepared)
        cardsHubViewModel.setCurDestination(NexusRoutes.SEND)
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        sent.tell(NexusSendStage.SENDING, "SIGNED"); runCurrent()
        cardsHubViewModel.nexusSendBack()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        sent.tell(NexusSendStage.SUCCEEDED, "FINALIZED"); advanceUntilIdle()
        assertFalse(cardsHubViewModel.nexusSend.value.visible)
        assertNull(cardsHubViewModel.nexusSend.value.result)
        assertNull(cardsHubViewModel.nexusSend.value.stage)
    }

    @Test fun `the receive page is built for the selected wallet's address and shared from it`() = runTest {
        advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(balance); advanceUntilIdle()
        val qrCode = io.mockk.mockk<android.graphics.Bitmap>()
        val avatar = io.mockk.mockk<android.graphics.drawable.Drawable>()
        val file = io.mockk.mockk<android.net.Uri>()
        every { nexusPresentation.qrCode(balance.address) } returns qrCode
        every { nexusPresentation.avatar(WalletNetworkId.TAIRA, balance.address) } returns avatar
        every { nexusPresentation.shareFile(qrCode) } returns file
        every { nexusPresentation.shareMessage("Taira Testnet", balance.address) } returns "share message"

        // Nothing is shared before the page is built, and another wallet's row builds nothing.
        cardsHubViewModel.shareNexusAddress(balance)
        cardsHubViewModel.loadNexusReceive(balance.copy(walletId = "other-wallet")); advanceUntilIdle()
        assertNull(cardsHubViewModel.nexusShare.value)
        assertFalse(cardsHubViewModel.nexusReceive.value.isFor(balance))

        cardsHubViewModel.loadNexusReceive(balance); advanceUntilIdle()
        val receive = cardsHubViewModel.nexusReceive.value
        assertTrue(receive.isFor(balance))
        assertEquals(jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus.READY_TO_RENDER, receive.screen.screenStatus)
        assertEquals(qrCode, receive.screen.untransformedQrBitmap)
        assertEquals(avatar, receive.screen.untransformedAvatarDrawable)
        assertEquals(balance.address, receive.screen.untransformedUserAddress)
        assertTrue(receive.screen.isShareQRCodeEnabled)
        // A built page is not built again.
        cardsHubViewModel.loadNexusReceive(balance); advanceUntilIdle()
        verify(exactly = 1) { nexusPresentation.qrCode(balance.address) }

        cardsHubViewModel.shareNexusAddress(balance)
        assertEquals(file to "share message", cardsHubViewModel.nexusShare.value)

        // Account selection is a privacy boundary: the page is dropped with the wallet.
        selectedAccountFlow.value = secondAccount; advanceUntilIdle()
        assertEquals(jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.NexusReceiveUiState(), cardsHubViewModel.nexusReceive.value)
    }

    @Test fun `a Nexus receive address uses the selected wallet's name while cards still show the old one`() = runTest {
        advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        selectedAccountFlow.value = secondAccount
        val balance = nexusBalance(secondAccount.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(balance)
        advanceUntilIdle()
        cardsHubViewModel.loadNexusReceive(balance)
        advanceUntilIdle()
        val screen = cardsHubViewModel.nexusReceive.value.screen
        assertEquals(balance.address, screen.untransformedUserAddress)
        assertEquals(secondAccount.accountTitle(), screen.untransformedUserName)
    }

    @Test fun `renaming the wallet keeps its open Nexus QR available under the new name`() = runTest {
        advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(balance)
        advanceUntilIdle()
        cardsHubViewModel.loadNexusReceive(balance)
        advanceUntilIdle()
        val qr = checkNotNull(cardsHubViewModel.nexusReceive.value.screen.untransformedQrBitmap)
        val renamed = account.copy(accountName = "renamed")
        every {
            assetsInteractor.subscribeAssetOfAccount(renamed, SubstrateOptionsProvider.feeAssetId)
        } returns firstXorFlow
        selectedAccountFlow.value = renamed
        advanceUntilIdle()
        val screen = cardsHubViewModel.nexusReceive.value.screen
        assertEquals(renamed.accountTitle(), screen.untransformedUserName)
        assertEquals(qr, screen.untransformedQrBitmap)
        assertTrue(screen.isShareQRCodeEnabled)
    }

    @Test fun `a failed Nexus QR share leaves the current address available for retry`() = runTest {
        advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        io.mockk.mockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics)
        every { jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(any()) } just Runs
        try {
            val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
            nexusPortfolioFlow.value = listOf(balance)
            advanceUntilIdle()
            cardsHubViewModel.loadNexusReceive(balance)
            advanceUntilIdle()
            val bitmap = checkNotNull(cardsHubViewModel.nexusReceive.value.screen.untransformedQrBitmap)
            every { nexusPresentation.shareFile(bitmap) } throws java.io.IOException("storage unavailable")
            cardsHubViewModel.shareNexusAddress(balance)
            assertNotNull(cardsHubViewModel.errorFromResourceLiveData.value)
            assertNull(cardsHubViewModel.nexusShare.value)
            assertTrue(cardsHubViewModel.nexusReceive.value.screen.isShareQRCodeEnabled)

            val file = io.mockk.mockk<android.net.Uri>()
            every { nexusPresentation.shareFile(bitmap) } returns file
            every { nexusPresentation.shareMessage("Taira Testnet", balance.address) } returns "share message"
            cardsHubViewModel.shareNexusAddress(balance)
            assertEquals(file to "share message", cardsHubViewModel.nexusShare.value)
        } finally { io.mockk.unmockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics) }
    }

    @Test fun `a receive page that cannot be built says so and can be built again`() = runTest {
        advanceUntilIdle()
        every { coroutineManager.io } returns kotlinx.coroutines.Dispatchers.Main
        io.mockk.mockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics)
        every { jp.co.soramitsu.common.logger.WalletDiagnostics.recordException(any()) } just Runs
        try {
            val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
            nexusPortfolioFlow.value = listOf(balance); advanceUntilIdle()
            every { nexusPresentation.qrCode(any()) } throws IllegalStateException("QR_ENCODER_FAILED")
            cardsHubViewModel.loadNexusReceive(balance); advanceUntilIdle()
            assertEquals(jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus.ERROR,
                cardsHubViewModel.nexusReceive.value.screen.screenStatus)
            val failed = cardsHubViewModel.nexusReceive.value.screen
            assertEquals(balance.address, failed.copyableAddress)
            assertFalse(failed.isShareQRCodeEnabled)
            every { nexusPresentation.qrCode(any()) } returns io.mockk.mockk()
            cardsHubViewModel.loadNexusReceive(balance); advanceUntilIdle()
            assertEquals(jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus.READY_TO_RENDER,
                cardsHubViewModel.nexusReceive.value.screen.screenStatus)
        } finally { io.mockk.unmockkObject(jp.co.soramitsu.common.logger.WalletDiagnostics) }
    }

    @Test fun `copying an address or a value announces it, and only for the selected wallet`() = runTest {
        advanceUntilIdle()
        val balance = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA)
        nexusPortfolioFlow.value = listOf(balance); advanceUntilIdle()
        assertFalse(cardsHubViewModel.copyNexusAddress(balance.copy(walletId = "other-wallet")))
        cardsHubViewModel.copyNexusValue(" ")
        verify(exactly = 0) { nexusPresentation.copy(any()) }
        assertNull(cardsHubViewModel.copiedToast.value)
        assertTrue(cardsHubViewModel.copyNexusAddress(balance, announce = false))
        assertNull(cardsHubViewModel.copiedToast.value)
        cardsHubViewModel.copyNexusAddress(balance)
        cardsHubViewModel.copyNexusValue("hash")
        verify(exactly = 2) { nexusPresentation.copy(balance.address) }
        verify(exactly = 1) { nexusPresentation.copy("hash") }
        assertNotNull(cardsHubViewModel.copiedToast.value)
        every { nexusPresentation.dateTime(1L) } returns "01 Jan. 1970, 00:00"
        assertEquals("01 Jan. 1970, 00:00", cardsHubViewModel.nexusDateTime(1L))
        cardsHubViewModel.nexusAvatar(WalletNetworkId.TAIRA, "recipient")
        verify(exactly = 1) { nexusPresentation.avatar(WalletNetworkId.TAIRA, "recipient", 40) }
    }

    // ── The Send form of Taira: open at once, checked behind ──────────────────────────────────

    private fun taira() = nexusBalance(account.substrateAddress, WalletNetworkId.TAIRA).copy(address = "test-own")
    private fun unchecked() = taira().copy(sendAvailable = false, sendChecking = true)
    private val send get() = cardsHubViewModel.nexusSend.value
    private val recipient get() = cardsHubViewModel.nexusRecipient.state.value
    private fun kotlinx.coroutines.test.TestScope.rows(vararg rows: NexusPortfolioBalance) {
        nexusPortfolioFlow.value = rows.toList(); advanceUntilIdle()
    }
    private fun kotlinx.coroutines.test.TestScope.openForm(row: NexusPortfolioBalance = taira()) {
        advanceUntilIdle(); rows(row)
        cardsHubViewModel.openNexusSend(row); advanceUntilIdle()
    }

    @Test fun `the form opens before its checks are done and can be filled in meanwhile`() = runTest {
        openForm(unchecked())
        assertEquals(NexusSendStep.FORM, send.step())
        assertEquals(NexusSendChecks.CHECKING, send.checks())
        cardsHubViewModel.nexusRecipient.paste("test-friend"); cardsHubViewModel.setNexusAmount("0.25")
        assertEquals("test-friend", send.recipient)
        // The checks pass behind the form: what was entered stays, and the balance is the new one.
        rows(taira().copy(xorQuantity = "7"))
        assertEquals(NexusSendChecks.READY, send.checks())
        assertEquals("7", send.network!!.xorQuantity)
        assertEquals("test-friend" to "0.25", send.recipient to send.amount)
    }
    @Test fun `an open form shows the balance that was read last, a review keeps the one it was made from`() = runTest {
        openForm(taira()); rows(taira().copy(xorQuantity = "9"))
        assertEquals("9", send.network!!.xorQuantity)
        reviewNexusSend()
        val reviewed = send
        rows(reviewed.network!!.copy(xorQuantity = "3"))
        assertEquals(reviewed, send)
    }
    @Test fun `nothing is prepared before the checks have passed`() = runTest {
        openForm(unchecked())
        cardsHubViewModel.setNexusRecipient("test-friend"); cardsHubViewModel.setNexusAmount("0.25")
        cardsHubViewModel.prepareNexusSend(); advanceUntilIdle()
        coVerify(exactly = 0) { nexusTransactionCoordinator.prepare(any()) }
    }
    @Test fun `failed checks stand in the form with their reason, and Retry reads again`() = runTest {
        every { nexusPortfolioRepository.refresh() } just Runs
        openForm(unchecked())
        rows(taira().copy(sendAvailable = false, xorQuantity = null, errorCode = "NEXUS_BALANCE_UNAVAILABLE"))
        assertTrue(send.visible)
        assertEquals(NexusSendChecks.FAILED, send.checks())
        cardsHubViewModel.retryNexusSendChecks()
        assertEquals(NexusSendChecks.CHECKING, send.checks())
        // A second tap while the network is asked asks nothing more.
        cardsHubViewModel.retryNexusSendChecks()
        verify(exactly = 1) { nexusPortfolioRepository.refresh() }
        rows(taira())
        assertEquals(NexusSendChecks.READY, send.checks())
    }
    @Test fun `once its checks had passed, a network that stops being sendable closes the form`() = runTest {
        openForm(taira())
        rows(taira().copy(sendAvailable = false, errorCode = "NEXUS_PENDING_RECOVERY_REQUIRED"))
        assertFalse(send.visible)
        assertEquals(jp.co.soramitsu.common_wallet.presentation.compose.send.SendRecipientState(), recipient)
    }
    @Test fun `a form that is still being checked closes with its row or its wallet all the same`() = runTest {
        openForm(unchecked()); rows()
        assertFalse(send.visible)
        openForm(unchecked())
        selectedAccountFlow.value = secondAccount; advanceUntilIdle()
        assertFalse(send.visible)
        assertTrue("nobody of the previous wallet is kept", recipient.rows.isEmpty())
    }
    @Test fun `a network that has not launched opens no form`() = runTest {
        openForm(nexusBalance(account.substrateAddress, WalletNetworkId.MINAMOTO).copy(networkLive = false, sendAvailable = false, xorQuantity = null))
        assertFalse(send.visible)
    }

    // ── Its recipient ─────────────────────────────────────────────────────────────────────────

    @Test fun `an older suggestion read cannot erase new recipients when the network history arrives`() = runTest {
        val first = CompletableDeferred<List<SendRecipientRow>>()
        loadSuggestions = { sentTo ->
            if (sentTo.isEmpty()) withContext(NonCancellable) { first.await() }
            else sentTo.map { SendRecipientRow(it) }
        }
        openForm(taira().copy(historyLoading = true))
        val sent = jp.co.soramitsu.common.nexus.NexusTransferHistoryItem("ab".repeat(32), 1L, "1", "test-own", "test-shop")
        rows(taira().copy(confirmedTransfers = listOf(sent)))
        val before = recipient.rows.map { it.address }
        first.complete(emptyList())
        advanceUntilIdle()
        assertEquals(listOf("test-shop"), before)
        assertEquals(listOf("test-shop"), recipient.rows.map { it.address })
    }

    @Test fun `the form offers the other wallets and whom this one sent to, and asks again when the history arrives`() = runTest {
        val sent = jp.co.soramitsu.common.nexus.NexusTransferHistoryItem("ab".repeat(32), 1L, "1", "test-own", "test-friend")
        val dust = sent.copy(transactionHash = "cd".repeat(32), sender = "test-fr1end", receiver = "test-own")
        openForm(taira().copy(historyLoading = true))
        assertEquals(listOf("test-savings", "test-friend"), recipient.rows.map { it.address })
        assertEquals("Savings", recipient.rows.first().name)
        rows(taira().copy(confirmedTransfers = listOf(dust, sent)))
        rows(taira().copy(confirmedTransfers = listOf(dust, sent), xorQuantity = "2"))
        assertEquals(
            listOf(
                Triple(WalletNetworkId.TAIRA, account.substrateAddress, emptyList<String>()),
                Triple(WalletNetworkId.TAIRA, account.substrateAddress, listOf("test-friend")),
            ),
            suggested,
        )
    }
    @Test fun `only an address becomes the draft's recipient, and taking it back empties the draft's`() = runTest {
        openForm()
        cardsHubViewModel.nexusRecipient.paste("somebody")
        assertEquals("", send.recipient)
        assertEquals(SendRecipientNotice.NotAnAddress, recipient.notice)
        cardsHubViewModel.nexusRecipient.paste("test-own")
        assertEquals("", send.recipient)
        assertEquals(SendRecipientNotice.OwnAddress, recipient.notice)
        cardsHubViewModel.nexusRecipient.paste("cnFriend")
        assertEquals("", send.recipient)
        assertEquals(SendRecipientNotice.OtherNetwork(WalletNetworkId.SORA2, "cnFriend"), recipient.notice)
        cardsHubViewModel.nexusRecipient.edit("test-friend")
        assertEquals("test-friend", send.recipient)
        cardsHubViewModel.nexusRecipient.clear()
        assertEquals("", send.recipient)
    }
    @Test fun `a recipient the caller filled in shows in the form, with its name`() = runTest {
        openForm()
        cardsHubViewModel.setNexusRecipient("test-savings"); cardsHubViewModel.setNexusAmount("1.25")
        assertEquals("test-savings" to "Savings", recipient.chosen?.address to recipient.chosen?.name)
        assertEquals("test-savings", send.recipient)
        cardsHubViewModel.setNexusRecipient("")
        assertNull(recipient.chosen)
    }
    @Test fun `a new form starts with nobody chosen`() = runTest {
        openForm(); cardsHubViewModel.nexusRecipient.paste("test-friend")
        cardsHubViewModel.closeNexusSend()
        openForm()
        assertNull(recipient.chosen)
        assertEquals("", send.recipient)
        assertEquals(2, recipient.rows.size)
    }
    @Test fun `a scanned address is taken, anything else is said under the field`() = runTest {
        openForm(); cardsHubViewModel.setNexusAmount("0.25")
        assertTrue(cardsHubViewModel.beginNexusRecipientScan())
        assertFalse("one scan at a time", cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.finishNexusRecipientScan("hello")
        assertEquals(SendRecipientNotice.NotAnAddress, recipient.notice)
        assertEquals("", send.recipient)
        assertTrue(cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.finishNexusRecipientScan(null, cameraPermissionDenied = true)
        assertEquals(SendRecipientNotice.CameraUnavailable, recipient.notice)
        assertTrue(cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.finishNexusRecipientScan("test-friend")
        assertEquals("test-friend" to "0.25", send.recipient to send.amount)
        // A result nobody asked for, or for a draft that was changed meanwhile, is not taken.
        cardsHubViewModel.finishNexusRecipientScan("test-other")
        assertEquals("test-friend", send.recipient)
        assertTrue(cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.setNexusAmount("0.5")
        cardsHubViewModel.finishNexusRecipientScan("test-other")
        assertEquals("test-friend", send.recipient)
    }
    @Test fun `a cancelled scan changes nothing and a refused camera only says so`() = runTest {
        openForm(); cardsHubViewModel.setNexusRecipient("test-friend"); cardsHubViewModel.setNexusAmount("1.25")
        val draft = send; val shown = recipient
        for (denied in listOf(false, true)) {
            assertTrue(cardsHubViewModel.beginNexusRecipientScan())
            cardsHubViewModel.finishNexusRecipientScan(null, cameraPermissionDenied = denied)
            assertEquals(draft, send); assertEquals(shown, recipient)
        }
        // A transfer that has to be checked first takes no scan at all.
        val prepared = reviewNexusSend()
        every { nexusTransactionCoordinator.send(prepared) } returns flow { throw IllegalStateException("transport lost") }
        cardsHubViewModel.confirmNexusSend(); advanceUntilIdle()
        val uncertain = send
        assertFalse(cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.finishNexusRecipientScan("test-other", cameraPermissionDenied = true)
        assertEquals(uncertain, send)
    }
    @Test fun `the recipient can be scanned while the checks still run`() = runTest {
        openForm(unchecked())
        assertTrue(cardsHubViewModel.beginNexusRecipientScan())
        cardsHubViewModel.finishNexusRecipientScan("test-friend")
        assertEquals("test-friend", send.recipient)
    }
    @Test fun `nothing is entered into a review, a transfer or its result`() = runTest {
        val prepared = reviewNexusSend()
        cardsHubViewModel.nexusRecipient.paste("test-other"); cardsHubViewModel.setNexusRecipient("test-other")
        assertEquals("recipient", send.recipient)
        assertEquals(prepared, send.prepared)
        assertFalse(cardsHubViewModel.beginNexusRecipientScan())
    }

    // ── Leaving ───────────────────────────────────────────────────────────────────────────────

    @Test fun `back while the exact fee is read gives the review up and closes, with no stale review after it`() = runTest {
        openForm(); cardsHubViewModel.setNexusRecipient("test-friend"); cardsHubViewModel.setNexusAmount("0.25")
        var cancelled = false
        coEvery { nexusTransactionCoordinator.prepare(any()) } coAnswers { try { awaitCancellation() } finally { cancelled = true } }
        cardsHubViewModel.prepareNexusSend(); runCurrent()
        assertTrue(send.preparing)
        cardsHubViewModel.nexusSendBack(); advanceUntilIdle()
        assertTrue(cancelled)
        assertFalse(send.visible)
        assertNull(send.prepared)
        verify(exactly = 0) { nexusTransactionCoordinator.send(any()) }
    }
    @Test fun `the Send screen's send closes with it, unless a transfer is on its way`() = runTest {
        advanceUntilIdle(); rows(taira())
        cardsHubViewModel.openNexusSend(taira(), onSendScreen = true)
        assertTrue(send.onSendScreen)
        cardsHubViewModel.leaveSendScreen()
        assertFalse(send.visible)
        // A send the home shows itself is not the Send screen's to close.
        cardsHubViewModel.openNexusSend(taira())
        cardsHubViewModel.leaveSendScreen()
        assertTrue(send.visible)
        cardsHubViewModel.closeNexusSend()

        val prepared = jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPreparedSend(
            jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendRequest(account.substrateAddress, WalletNetworkId.TAIRA, "test-friend", "0.25"),
            "test-friend", "0.25", CANONICAL_XOR_DEFINITION_ID, "0.01", "1", "quote-fixture", io.mockk.mockk(), io.mockk.mockk(),
        )
        coEvery { nexusTransactionCoordinator.prepare(any()) } returns prepared
        every { nexusTransactionCoordinator.send(prepared) } returns flow { awaitCancellation() }
        cardsHubViewModel.openNexusSend(taira(), onSendScreen = true)
        cardsHubViewModel.setNexusRecipient("test-friend"); cardsHubViewModel.setNexusAmount("0.25")
        cardsHubViewModel.prepareNexusSend(); advanceUntilIdle()
        cardsHubViewModel.confirmNexusSend(); runCurrent()
        cardsHubViewModel.leaveSendScreen()
        // The transfer goes on, and the home shows how it ends.
        assertTrue(send.submitting && send.visible)
        assertFalse(send.onSendScreen)
    }
}
