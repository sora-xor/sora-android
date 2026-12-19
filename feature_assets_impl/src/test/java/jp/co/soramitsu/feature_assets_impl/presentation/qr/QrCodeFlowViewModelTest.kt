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

package jp.co.soramitsu.feature_assets_impl.presentation.qr

import android.graphics.Bitmap
import android.graphics.drawable.PictureDrawable
import android.net.Uri
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.impl.annotations.MockK
import io.mockk.junit4.MockKRule
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.verify
import java.util.StringJoiner
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.format.Big100
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.account.AccountAvatarGenerator
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.domain.Asset
import jp.co.soramitsu.common.io.FileManager
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.common.util.QrCodeGenerator
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_api.domain.QrCodeInteractor
import jp.co.soramitsu.feature_assets_impl.presentation.screens.receiverequest.QRCodeFlowViewModel
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

@OptIn(
    ExperimentalStdlibApi::class,
    ExperimentalCoroutinesApi::class
)
class QrCodeFlowViewModelTest {

    private lateinit var viewModel: QRCodeFlowViewModel

    private val publicKey = ByteArray(32) { 0x11 }
    private val address = publicKey.toAddress(69.toShort())
    private val mockedUri = mockk<Uri>()
    private val drawable = mockk<PictureDrawable>()
    private val bitmap = mockk<Bitmap>()

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    val mockkRule = MockKRule(this)

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @MockK
    private lateinit var assetsInteractor: AssetsInteractor

    @MockK
    private lateinit var qrCodeInteractor: QrCodeInteractor

    @MockK
    private lateinit var coroutineManager: CoroutineManager

    @MockK
    private lateinit var qrCodeGenerator: QrCodeGenerator

    @MockK
    private lateinit var avatarGenerator: AccountAvatarGenerator

    @MockK
    private lateinit var clipboardManager: BasicClipboardManager

    @MockK
    private lateinit var resourceManager: ResourceManager

    @MockK
    private lateinit var fileManager: FileManager

    @MockK
    private lateinit var walletRouter: WalletRouter

    private val numbersFormatter = NumbersFormatter()

    @Before
    fun init() = runTest {
        mockkStatic(Uri::parse)
        every { Uri.parse(any()) } returns mockedUri
        val testAssetsList = testAssetsList()
        val testAssetsListFlow = testAssetsListFlow(testAssetsList)
        val testSoraAccount = testSoraAccount()
        every { coroutineManager.io } returns this.coroutineContext[CoroutineDispatcher]!!
        every { coroutineManager.main } returns kotlinx.coroutines.Dispatchers.Main
        every { assetsInteractor.subscribeAssetsActiveOfCurAccount() } returns testAssetsListFlow
        coEvery { assetsInteractor.getCurSoraAccount() } returns testSoraAccount
        every { assetsInteractor.flowCurSoraAccount() } returns flow { emit(testSoraAccount) }
        every { avatarGenerator.createAvatar(any(), any()) } returns drawable
        coEvery { qrCodeInteractor.createQrInput(any(), any(), any(), any(), any()) } returns "qr string"
        every { qrCodeGenerator.generateQrBitmap(any(), any()) } returns bitmap
        every { walletRouter.showValTransferAmount(any(), any(), any()) } returns Unit
        every { clipboardManager.addToClipboard(any(), any()) } returns Unit

        viewModel = createViewModel()
    }

    @Test
    fun `WHEN user opens confirmation screen EXPECT data loaded equals to data from request screen`() =
        runTest {
            advanceUntilIdle()
            viewModel.onLoadRequestConfirmScreenDataAgainClick()
            advanceUntilIdle()
            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.recipientAddressHeader,
                viewModel.requestTokenConfirmScreenState.value.userAddressTitle
            )

            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.recipientAddressBody,
                viewModel.requestTokenConfirmScreenState.value.userAddressBody
            )

            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.assetAmountInputState?.token?.id,
                viewModel.requestTokenConfirmScreenState.value.assetAmountInputState?.token?.id
            )

            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.assetAmountInputState?.amount,
                viewModel.requestTokenConfirmScreenState.value.assetAmountInputState?.amount
            )

            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.assetAmountInputState?.amountFiat,
                viewModel.requestTokenConfirmScreenState.value.assetAmountInputState?.amountFiat
            )

            Assert.assertEquals(
                viewModel.requestTokenScreenState.value.assetAmountInputState?.amount,
                viewModel.requestTokenConfirmScreenState.value.assetAmountInputState?.amount
            )
        }

    @Test
    fun `WHEN user opens confirmation screen without amount EXPECT QR input has null amount`() =
        runTest {
            advanceUntilIdle()
            viewModel.onLoadRequestConfirmScreenDataAgainClick()
            advanceUntilIdle()

            coVerify(exactly = 1) {
                qrCodeInteractor.createQrInput(
                    userAddress = address,
                    userPublicKey = publicKey.toHexString(true),
                    userName = "my account name",
                    tokenId = TestAssets.xorAsset(balance = Big100).token.id,
                    amount = null,
                )
            }
        }

    @Test
    fun `WHEN active assets list is empty EXPECT request QR screen is error`() =
        runTest {
            every {
                assetsInteractor.subscribeAssetsActiveOfCurAccount()
            } returns testAssetsListFlow(emptyList())
            viewModel = createViewModel()

            advanceUntilIdle()

            Assert.assertEquals(
                ScreenStatus.ERROR,
                viewModel.requestTokenScreenState.value.screenStatus
            )
            Assert.assertEquals(
                null,
                viewModel.requestTokenScreenState.value.assetAmountInputState
            )
        }

    @Test
    fun `WHEN user tries to copy user address EXPECT clipboard manager is invoked`() =
        runTest {
            advanceUntilIdle()
            viewModel.onUserAddressClickInReceiveScreen(address)
            advanceUntilIdle()
            verify(exactly = 1) { clipboardManager.addToClipboard(any(), any()) }
            viewModel.onLoadRequestConfirmScreenDataAgainClick()
            advanceUntilIdle()
            viewModel.onUserAddressClickInRequestConfirmScreen(address)
            advanceUntilIdle()
            verify(exactly = 2) { clipboardManager.addToClipboard(any(), any()) }
        }

    @Test
    fun `WHEN user has selected assets EXPECT the asset to be chosen in requestTokenByQrScreen`() =
        runTest {
            advanceUntilIdle()
            val assetInUse = TestAssets.valAsset(balance = Big100)
            viewModel.onSelectToken(assetInUse.token.id)
            advanceUntilIdle()
            Assert.assertEquals(
                assetInUse.token.id,
                viewModel.requestTokenScreenState.value.assetAmountInputState?.token?.id
            )
        }

    @Test
    fun `WHEN user has scanned a Qr code EXPECT user is sent to Transfer screen`() =
        runTest {
            advanceUntilIdle()
            val recipientId = "recipientId"
            val tokenId = "tokenId"
            val amount = "123"

            val qrCodeDataWithoutAmountInUse = testQrCodeData(
                userAddress = recipientId,
                feeId = tokenId
            )
            coEvery { qrCodeInteractor.processQrResult(qrCodeDataWithoutAmountInUse) } returns Triple(
                recipientId,
                tokenId,
                null,
            )
            viewModel.onReceiveQRCodeScanUriResult(qrCodeDataWithoutAmountInUse)
            advanceUntilIdle()
            verify(exactly = 1) { walletRouter.showValTransferAmount(recipientId, tokenId, null) }
            val qrCodeDataWithAmountInUse = testQrCodeData(
                userAddress = recipientId,
                feeId = tokenId,
                amount = amount
            )
            coEvery { qrCodeInteractor.processQrResult(qrCodeDataWithAmountInUse) } returns Triple(
                recipientId,
                tokenId,
                amount,
            )
            viewModel.onReceiveQRCodeScanUriResult(qrCodeDataWithAmountInUse)
            advanceUntilIdle()
            verify(exactly = 1) { walletRouter.showValTransferAmount(recipientId, tokenId, amount) }
        }

    private fun testAssetsListFlow(
        assetsList: List<Asset>? = null
    ) = flow {
        assetsList?.let { emit(it) }
            ?: emit(testAssetsList())
    }

    private fun testAssetsList(
        assetsList: List<Asset>? = null
    ) = assetsList
        ?: listOf(
            TestAssets.xorAsset(balance = Big100),
            TestAssets.valAsset(balance = Big100)
        )

    private fun testSoraAccount(
        substrateAddress: String? = null,
        accountName: String? = null
    ) = SoraAccount(
        substrateAddress = substrateAddress ?: address,
        accountName = accountName ?: "my account name"
    )

    private fun testQrCodeData(
        soraSubstrateAddress: String? = null,
        userAddress: String? = null,
        userPublicKey: String? = null,
        userName: String? = null,
        feeId: String? = null,
        amount: String? = null
    ) = with(StringJoiner(":")) {
        add(soraSubstrateAddress ?: "substrate address")
        add(userAddress ?: "user address")
        add(userPublicKey ?: "public key")
        add(userName ?: "user name")
        add(feeId ?: "fee id")
        if (amount != null)
            add(amount)

        return@with this.toString()
    }

    private fun createViewModel() = QRCodeFlowViewModel(
        interactor = assetsInteractor,
        qrCodeInteractor = qrCodeInteractor,
        coroutineManager = coroutineManager,
        qrCodeGenerator = qrCodeGenerator,
        avatarGenerator = avatarGenerator,
        clipboardManager = clipboardManager,
        numbersFormatter = numbersFormatter,
        resourceManager = resourceManager,
        fileManager = fileManager,
        walletRouter = walletRouter,
    )
}
