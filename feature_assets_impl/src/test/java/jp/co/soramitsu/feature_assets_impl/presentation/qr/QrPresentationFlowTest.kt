package jp.co.soramitsu.feature_assets_impl.presentation.qr

import android.graphics.Bitmap
import android.graphics.drawable.PictureDrawable
import android.net.Uri
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelStore
import io.mockk.*
import java.io.IOException
import java.math.BigDecimal
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.androidfoundation.phone.BasicClipboardManager
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.account.*
import jp.co.soramitsu.common.io.FileManager
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.common.util.*
import jp.co.soramitsu.feature_assets_api.domain.*
import jp.co.soramitsu.feature_assets_impl.presentation.screens.receiverequest.*
import jp.co.soramitsu.feature_wallet_api.launcher.WalletRouter
import jp.co.soramitsu.test_data.TestAssets
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*

/** Real QR presentation state; bitmaps, files, clipboard and navigation are inert boundaries. */
@OptIn(ExperimentalCoroutinesApi::class)
class QrPresentationFlowTest {
    @get:Rule val main = MainCoroutineRule()
    @get:Rule val liveData = InstantTaskExecutorRule()
    private val assets = MutableStateFlow(listOf(TestAssets.xorAsset(BigDecimal.TEN), TestAssets.valAsset(BigDecimal.TEN)))
    private val firstKey = ByteArray(32) { 0x11 }
    private val secondKey = ByteArray(32) { 0x22 }
    private val firstAddress = firstKey.toAddress(69.toShort())
    private val secondAddress = secondKey.toAddress(69.toShort())
    private var account = SoraAccount(firstAddress, "Wallet one")
    private val interactor = mockk<AssetsInteractor>()
    private val qr = mockk<QrCodeInteractor>()
    private val generator = mockk<QrCodeGenerator>()
    private val avatar = mockk<AccountAvatarGenerator>()
    private val clipboard = mockk<BasicClipboardManager>(relaxed = true)
    private val resources = mockk<ResourceManager>()
    private val files = mockk<FileManager>()
    private val router = mockk<WalletRouter>(relaxed = true)
    private val bitmap = mockk<Bitmap>()
    private val picture = mockk<PictureDrawable>()
    private val uri = mockk<Uri>()
    private val store = ViewModelStore()
    private val dispatchers = mockk<CoroutineManager> { every { io } returns Dispatchers.Main; every { main } returns Dispatchers.Main }
    @Before fun setup() {
        mockkStatic(Uri::parse); every { Uri.parse(any()) } returns uri
        mockkObject(WalletDiagnostics); every { WalletDiagnostics.recordException(any()) } just Runs
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets
        coEvery { interactor.getCurSoraAccount() } answers { account }
        every { interactor.flowCurSoraAccount() } returns flow { emit(account) }
        every { avatar.createAvatar(any(), any()) } returns picture
        coEvery { qr.createQrInput(any(), any(), any(), any(), any()) } returns "public QR fixture"
        every { generator.generateQrBitmap(any(), any()) } returns bitmap
        every { resources.getString(any()) } answers { "resource-${firstArg<Int>()}" }
        every { resources.getString(R.string.wallet_qr_share_message_empty_template_v2) } returns "Please send %s on %s\n%s"
        every { resources.getString(R.string.xor) } returns "XOR"
        every { files.writeExternalCacheBitmap(any(), any(), any(), any()) } returns uri
    }
    @After fun cleanup() { store.clear(); unmockkStatic(Uri::parse); unmockkObject(WalletDiagnostics) }
    private fun vm() = QRCodeFlowViewModel(interactor, qr, dispatchers, generator, avatar, clipboard,
        NumbersFormatter(), resources, files, router).also { store.put("vm", it) }
    @Test fun receiveShareUsesRenderedBitmapAndExactAddress() = runTest {
        val vm = vm(); runCurrent(); vm.onShareQrCodeInReceiveScreen()
        assertEquals(uri, vm.shareQrCodeEvent.value!!.first)
        assertEquals("Please send XOR on SORA2\n$firstAddress", vm.shareQrCodeEvent.value!!.second)
        verify(exactly = 1) { files.writeExternalCacheBitmap(bitmap, "qrcodefile.png", Bitmap.CompressFormat.PNG, 100) }
    }
    @Test fun failedShareWritesLeaveBothQrScreensAvailableForRetry() = runTest {
        val vm = vm()
        runCurrent()
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        every { files.writeExternalCacheBitmap(any(), any(), any(), any()) } throws IOException("storage unavailable")
        vm.onShareQrCodeInReceiveScreen()
        assertNotNull(vm.errorFromResourceLiveData.value)
        assertNull(vm.shareQrCodeEvent.value)
        vm.onShareQrCodeInRequestConfirmScreen()
        assertNull(vm.shareQrCodeEvent.value)
        verify(exactly = 2) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }
        every { files.writeExternalCacheBitmap(any(), any(), any(), any()) } returns uri
        vm.onShareQrCodeInRequestConfirmScreen()
        assertEquals(uri, vm.shareQrCodeEvent.value?.first)
    }

    @Test fun receiveShareBeforeLoadingCreatesNoFile() = runTest {
        coEvery { interactor.getCurSoraAccount() } coAnswers { awaitCancellation() }
        val vm = vm(); runCurrent(); vm.onShareQrCodeInReceiveScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }; assertNull(vm.shareQrCodeEvent.value)
    }
    @Test fun requestShareBeforeConfirmationCreatesNoFile() = runTest {
        val vm = vm(); runCurrent(); vm.onShareQrCodeInRequestConfirmScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }
    }
    @Test fun requestShareKeepsTheEncodedAmountWhenTheDraftChanges() = runTest {
        val vm = vm()
        runCurrent()
        val exact = "0.000000000000000001"
        vm.onRequestAmountChange(BigDecimal(exact))
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(firstAddress, any(), any(), assets.value[0].token.id, exact) }
        vm.onRequestAmountChange(BigDecimal("2.50"))
        vm.onShareQrCodeInRequestConfirmScreen()
        assertEquals("Please send $exact XOR on SORA2\n$firstAddress", vm.shareQrCodeEvent.value?.second)
    }

    @Test fun amountFreeRequestSharesOnlyTheTokenNetworkAndAddress() = runTest {
        val vm = vm()
        runCurrent()
        vm.onSelectToken(assets.value[1].token.id)
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("4"))
        vm.onRequestAmountChange(BigDecimal.ZERO)
        // The editor keeps the zero, so "0." is not rewritten to "0" while the user types.
        assertEquals(BigDecimal.ZERO, vm.requestTokenScreenState.value.assetAmountInputState!!.amount)
        assertTrue(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        vm.onShareQrCodeInRequestConfirmScreen()
        coVerify { qr.createQrInput(firstAddress, any(), any(), assets.value[1].token.id, null) }
        assertEquals(null, vm.requestTokenConfirmScreenState.value.assetAmountInputState?.amount)
        assertEquals("Please send ${assets.value[1].token.symbol} on SORA2\n$firstAddress", vm.shareQrCodeEvent.value?.second)
    }

    @Test fun requestShareUsesConfirmedTokenAndBitmap() = runTest {
        val vm = vm(); runCurrent(); vm.onSelectToken(assets.value[1].token.id); vm.onRequestAmountChange(BigDecimal("1.25")); runCurrent()
        vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent(); vm.onShareQrCodeInRequestConfirmScreen()
        assertEquals(uri, vm.shareQrCodeEvent.value!!.first)
        assertEquals("Please send 1.25 ${assets.value[1].token.symbol} on SORA2\n$firstAddress", vm.shareQrCodeEvent.value!!.second)
        assertTrue(vm.requestTokenConfirmScreenState.value.assetAmountInputState!!.readOnly)
        assertFalse(vm.requestTokenConfirmScreenState.value.assetAmountInputState!!.enabled)
    }
    @Test fun requestAmountAndBalanceUseSubCentValuesOnlyWhenPriced() = runTest {
        val first = assets.value.first()
        val priced = first.copy(token = first.token.copy(fiatPrice = 0.0001, fiatSymbol = "$"))
        assets.value = listOf(priced)
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("0.000000000000000001"))
        val input = vm.requestTokenScreenState.value.assetAmountInputState!!
        assertEquals("10 (<$0.01)", input.balance)
        assertEquals("<$0.01", input.amountFiat)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals("<$0.01", vm.requestTokenConfirmScreenState.value.assetAmountInputState?.amountFiat)

        assets.value = listOf(first)
        runCurrent()
        val unpriced = vm.requestTokenScreenState.value.assetAmountInputState!!
        assertEquals("10", unpriced.balance)
        assertEquals("", unpriced.amountFiat)
        assertEquals(input.amount, unpriced.amount)
    }

    @Test fun tokenSwitchRepricesCompatibleAmounts() = runTest {
        val first = assets.value.first()
        val next = assets.value.last()
        val selected = next.copy(token = next.token.copy(precision = 2, fiatPrice = 4.0, fiatSymbol = "$"))
        assets.value = listOf(first.copy(token = first.token.copy(fiatPrice = 2.0, fiatSymbol = "$")), selected)
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("1.25000000"))
        val initial = vm.requestTokenScreenState.value.assetAmountInputState!!
        vm.onSelectToken(selected.token.id)
        assertFalse(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        runCurrent()
        val changed = vm.requestTokenScreenState.value.assetAmountInputState!!
        assertEquals(BigDecimal("1.25"), changed.amount)
        assertNotEquals(initial.amountFiat, changed.amountFiat)
        assertEquals("$5", changed.amountFiat)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(any(), any(), any(), selected.token.id, "1.25") }
    }

    @Test fun incompatibleAmountNeverEncodesAfterSwitchingToLowerPrecision() = runTest {
        val next = assets.value.last()
        val selected = next.copy(token = next.token.copy(precision = 2))
        assets.value = listOf(assets.value.first(), selected)
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("1.234567890123456789"))
        vm.onSelectToken(selected.token.id)
        runCurrent()
        val invalid = vm.requestTokenScreenState.value
        assertFalse(invalid.isCreateQRRequestEnabled)
        assertTrue(invalid.assetAmountInputState!!.error)
        assertEquals(BigDecimal("1.234567890123456789"), invalid.assetAmountInputState.amount)
        assertFalse(invalid.copy(assetAmountInputState = invalid.assetAmountInputState.copy(error = false)).isCreateQRRequestEnabled)
        assertEquals("", invalid.assetAmountInputState.amountFiat)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.requestTokenConfirmScreenState.value.screenStatus)
        coVerify(exactly = 0) { qr.createQrInput(any(), any(), any(), selected.token.id, any()) }

        vm.onRequestAmountChange(BigDecimal("1.23"))
        assertTrue(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(any(), any(), any(), selected.token.id, "1.23") }
    }

    @Test fun switchingBackToACompatibleTokenRestoresTheRejectedDraftExactly() = runTest {
        val original = assets.value.first()
        val next = assets.value.last()
        val selected = next.copy(token = next.token.copy(precision = 2))
        assets.value = listOf(original, selected)
        val vm = vm()
        runCurrent()
        val draft = BigDecimal("12.345678901234567891")
        vm.onRequestAmountChange(draft)
        vm.onSelectToken(selected.token.id)
        runCurrent()
        assertFalse(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        vm.onSelectToken(original.token.id)
        runCurrent()
        assertTrue(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        assertEquals(draft, vm.requestTokenScreenState.value.assetAmountInputState?.amount)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(firstAddress, any(), any(), original.token.id, draft.toPlainString()) }
    }

    @Test fun negativeRequestCannotReachEncoderAndCanBeCorrected() = runTest {
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("-0.25"))
        val invalid = vm.requestTokenScreenState.value
        assertFalse(invalid.isCreateQRRequestEnabled)
        assertEquals(resources.getString(R.string.portfolio_positive_amount), invalid.assetAmountInputState!!.errorHint)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.requestTokenConfirmScreenState.value.screenStatus)
        coVerify(exactly = 0) { qr.createQrInput(any(), any(), any(), assets.value.first().token.id, any()) }

        vm.onRequestAmountChange(BigDecimal("0.25"))
        assertTrue(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(any(), any(), any(), assets.value.first().token.id, "0.25") }
    }

    @Test fun clearingRequestAmountEncodesAnAmountFreeQr() = runTest {
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("1.25"))
        vm.onRequestAmountChange(BigDecimal.ZERO)
        val cleared = vm.requestTokenScreenState.value
        assertTrue(cleared.isCreateQRRequestEnabled)
        // The editor keeps the zero it sent; the request below still has no amount.
        assertEquals(BigDecimal.ZERO, cleared.assetAmountInputState!!.amount)
        assertEquals("", cleared.assetAmountInputState.amountFiat)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(ScreenStatus.READY_TO_RENDER, vm.requestTokenConfirmScreenState.value.screenStatus)
        assertNull(vm.requestTokenConfirmScreenState.value.assetAmountInputState!!.amount)
        coVerify { qr.createQrInput(any(), any(), any(), assets.value.first().token.id, null) }
    }

    @Test fun exactDecimalAmountIsPassedToQrEncoder() = runTest {
        val vm = vm(); runCurrent(); vm.onRequestAmountChange(BigDecimal("0.000000000000000001"))
        vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        coVerify { qr.createQrInput(account.substrateAddress, "0x" + "11".repeat(32), account.accountName,
            assets.value.first().token.id, "0.000000000000000001") }
    }
    @Test fun searchTextSurvivesLeavingAndReturningToTokenPicker() = runTest {
        val vm = vm(); runCurrent(); vm.onToolbarSearch("VAL"); vm.onCurrentDestinationChanged(QRCodeFlowRoute.MainScreen.route)
        assertFalse(vm.toolbarState.value!!.basic.searchEnabled); assertEquals("", vm.toolbarState.value!!.basic.searchValue)
        vm.onCurrentDestinationChanged(QRCodeFlowRoute.SelectToken.route)
        assertTrue(vm.toolbarState.value!!.basic.searchEnabled); assertEquals("VAL", vm.toolbarState.value!!.basic.searchValue)
        assertEquals("VAL", vm.selectTokenScreenState.value.filter)
    }
    @Test fun confirmationToolbarIdentifiesTheSora2Request() = runTest {
        val vm = vm(); vm.onCurrentDestinationChanged(QRCodeFlowRoute.ConfirmRequestByQRCode.route)
        assertEquals(R.string.receive_request_title, vm.toolbarState.value!!.basic.title)
        assertEquals(QRCodeFlowRoute.MainScreen.route, vm.startScreen())
    }
    @Test fun unknownRouteClearsSearchAndTitle() = runTest {
        val vm = vm(); vm.onToolbarSearch("VAL"); vm.onCurrentDestinationChanged("unknown")
        assertEquals("", vm.toolbarState.value!!.basic.title); assertFalse(vm.toolbarState.value!!.basic.searchEnabled)
    }
    @Test fun requestAddressCanBeCopiedEvenWhenReceiveQrFails() = runTest {
        every { generator.generateQrBitmap(any(), any()) } throws IllegalStateException("bitmap failed")
        val vm = vm()
        runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.receiveTokenByQrScreenState.value.screenStatus)
        assertEquals(ScreenStatus.READY_TO_RENDER, vm.requestTokenScreenState.value.screenStatus)
        vm.onUserAddressClickInRequestScreen(firstAddress)
        verify(exactly = 1) { clipboard.addToClipboard(account.substrateAddress, any()) }
    }

    @Test fun qrFailureAllowsCopyOnlyOfTheVerifiedCurrentAddressAndNeverShares() = runTest {
        every { generator.generateQrBitmap(any(), any()) } throws IllegalStateException("bitmap failed")
        val vm = vm()
        runCurrent()
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(firstAddress, vm.receiveTokenByQrScreenState.value.copyableAddress)
        assertEquals(firstAddress, vm.requestTokenConfirmScreenState.value.receiveState.copyableAddress)
        vm.onUserAddressClickInReceiveScreen(firstAddress)
        vm.onUserAddressClickInRequestConfirmScreen(firstAddress)
        vm.onShareQrCodeInReceiveScreen()
        vm.onShareQrCodeInRequestConfirmScreen()
        verify(exactly = 2) { clipboard.addToClipboard(firstAddress, any()) }
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }

        coEvery { interactor.getCurSoraAccount() } throws IllegalStateException("wallet unavailable")
        vm.onLoadReceiveScreenDataAgainClick()
        runCurrent()
        assertNull(vm.receiveTokenByQrScreenState.value.copyableAddress)
        assertNull(vm.requestTokenConfirmScreenState.value.receiveState.copyableAddress)
        vm.onUserAddressClickInReceiveScreen(firstAddress)
        vm.onUserAddressClickInRequestConfirmScreen(firstAddress)
        verify(exactly = 2) { clipboard.addToClipboard(any(), any()) }
    }

    @Test fun staleTapsAndClipboardFailuresNeverConfirmACopy() = runTest {
        val vm = vm()
        runCurrent()
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertFalse(vm.onUserAddressClickInReceiveScreen(secondAddress))
        assertFalse(vm.onUserAddressClickInRequestScreen(secondAddress))
        assertFalse(vm.onUserAddressClickInRequestConfirmScreen(secondAddress))
        verify(exactly = 0) { clipboard.addToClipboard(any(), any()) }

        every { clipboard.addToClipboard(firstAddress, any()) } throws SecurityException("clipboard restricted")
        assertFalse(vm.onUserAddressClickInReceiveScreen(firstAddress))
        assertFalse(vm.onUserAddressClickInRequestScreen(firstAddress))
        assertFalse(vm.onUserAddressClickInRequestConfirmScreen(firstAddress))
        every { clipboard.addToClipboard(firstAddress, any()) } just Runs
        assertTrue(vm.onUserAddressClickInReceiveScreen(firstAddress))
        assertTrue(vm.onUserAddressClickInRequestScreen(firstAddress))
        assertTrue(vm.onUserAddressClickInRequestConfirmScreen(firstAddress))
    }

    @Test fun unreadyCopyDoesNotOverwriteClipboard() = runTest {
        coEvery { interactor.getCurSoraAccount() } coAnswers { awaitCancellation() }
        val vm = vm(); runCurrent(); vm.onUserAddressClickInReceiveScreen(firstAddress); vm.onUserAddressClickInRequestScreen(firstAddress); vm.onUserAddressClickInRequestConfirmScreen(firstAddress)
        verify(exactly = 0) { clipboard.addToClipboard(any(), any()) }
    }
    private suspend fun TestScope.scanError(error: QrException, resource: Int) {
        coEvery { qr.processQrResult("invalid") } throws error
        val vm = vm(); runCurrent(); vm.onReceiveQRCodeScanUriResult("invalid"); runCurrent()
        assertEquals("resource-${R.string.status_error}" to "resource-$resource", vm.alertDialogLiveData.value)
        verify(exactly = 0) { router.showValTransferAmount(any(), any(), any()) }
    }
    @Test fun unknownRecipientDisplaysSpecificScanError() = runTest { scanError(QrException.userNotFoundError(), R.string.invoice_scan_error_user_not_found) }
    @Test fun selfTransferDisplaysSpecificScanError() = runTest { scanError(QrException.sendingToMyselfError(), R.string.invoice_scan_error_match) }
    @Test fun malformedQrDisplaysSpecificScanError() = runTest { scanError(QrException.decodeError(), R.string.invoice_scan_error_no_info) }
    @Test fun failedScanLookupShowsAnErrorWithoutOpeningSend() = runTest {
        coEvery { qr.processQrResult("request") } throws IOException("account unavailable")
        val vm = vm()
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("request")
        runCurrent()
        assertNotNull(vm.errorFromResourceLiveData.value)
        verify(exactly = 0) { router.showValTransferAmount(any(), any(), any()) }
    }

    @Test fun anOlderScanCannotOpenSendAfterANewerScan() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("older") } coAnswers {
            withContext(NonCancellable) { release.await() }
            Triple("old recipient", "VAL", "1")
        }
        coEvery { qr.processQrResult("newer") } returns Triple("new recipient", "XOR", "2")
        val vm = vm()
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("older")
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("newer")
        runCurrent()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 1) { router.showValTransferAmount("new recipient", "XOR", "2") }
        verify(exactly = 0) { router.showValTransferAmount("old recipient", any(), any()) }
    }

    @Test fun anOlderScanErrorCannotInterruptANewerTransfer() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("older") } coAnswers {
            withContext(NonCancellable) { release.await() }
            throw QrException.decodeError()
        }
        coEvery { qr.processQrResult("newer") } returns Triple("new recipient", "XOR", "2")
        val vm = vm()
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("older")
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("newer")
        runCurrent()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 1) { router.showValTransferAmount("new recipient", "XOR", "2") }
        assertNull(vm.alertDialogLiveData.value)
    }

    @Test fun aScanCannotOpenSendAfterAWalletSwitch() = runTest {
        val wallets = MutableStateFlow(account)
        every { interactor.flowCurSoraAccount() } returns wallets
        val release = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("held") } coAnswers {
            withContext(NonCancellable) { release.await() }
            Triple("recipient", "XOR", "3")
        }
        val vm = vm()
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("held")
        runCurrent()
        wallets.value = SoraAccount(secondAddress, "Wallet two")
        runCurrent()
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.showValTransferAmount(any(), any(), any()) }
    }

    @Test fun aWalletChangeBeforeItsFlowEmissionInvalidatesTheLookup() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { qr.processQrResult("held") } coAnswers {
            release.await()
            Triple("recipient", "XOR", "3")
        }
        val vm = vm()
        runCurrent()
        vm.onReceiveQRCodeScanUriResult("held")
        runCurrent()
        account = SoraAccount(secondAddress, "Wallet two")
        release.complete(Unit)
        runCurrent()
        verify(exactly = 0) { router.showValTransferAmount(any(), any(), any()) }
    }

    @Test fun scanCancellationNeverNavigates() = runTest {
        coEvery { qr.processQrResult("cancel") } throws CancellationException("fixture")
        val vm = vm(); runCurrent(); val job = vm.onReceiveQRCodeScanUriResult("cancel"); runCurrent()
        assertTrue(job.isCancelled); verify(exactly = 0) { router.showValTransferAmount(any(), any(), any()) }
    }
    @Test fun receiveReloadCanRecoverFromBitmapFailure() = runTest {
        every { generator.generateQrBitmap(any(), any()) } throws IllegalStateException("bitmap failed")
        val vm = vm(); runCurrent(); assertEquals(ScreenStatus.ERROR, vm.receiveTokenByQrScreenState.value.screenStatus)
        every { generator.generateQrBitmap(any(), any()) } returns bitmap
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent(); assertEquals(ScreenStatus.READY_TO_RENDER, vm.receiveTokenByQrScreenState.value.screenStatus)
    }
    @Test fun requestConfirmationCanRecoverFromEncoderFailure() = runTest {
        val vm = vm(); runCurrent(); coEvery { qr.createQrInput(any(), any(), any(), any(), any()) } throws IllegalStateException("encoder failed")
        vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent(); assertEquals(ScreenStatus.ERROR, vm.requestTokenConfirmScreenState.value.screenStatus)
        coEvery { qr.createQrInput(any(), any(), any(), any(), any()) } returns "recovered"
        vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent(); assertEquals(ScreenStatus.READY_TO_RENDER, vm.requestTokenConfirmScreenState.value.screenStatus)
    }
    @Test fun emptyAssetsCanRecoverWithoutRecreatingViewModel() = runTest {
        assets.value = emptyList(); val vm = vm(); runCurrent(); assertEquals(ScreenStatus.ERROR, vm.requestTokenScreenState.value.screenStatus)
        assets.value = listOf(TestAssets.valAsset(BigDecimal.TEN)); runCurrent()
        assertEquals(ScreenStatus.READY_TO_RENDER, vm.requestTokenScreenState.value.screenStatus)
        assertEquals(assets.value.single().token.id, vm.requestTokenScreenState.value.assetAmountInputState!!.token.id)
    }
    @Test fun retryAfterAssetStreamFailureRestartsTheRequestAndKeepsObserving() = runTest {
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns flow { throw IOException("assets unavailable") }
        val vm = vm()
        runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.requestTokenScreenState.value.screenStatus)
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets
        vm.onLoadRequestScreenDataClick()
        runCurrent()
        assertTrue(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
        assertEquals(1, assets.subscriptionCount.value)
        assets.value = emptyList()
        runCurrent()
        assertFalse(vm.requestTokenScreenState.value.isCreateQRRequestEnabled)
    }

    @Test fun reorderingAssetsNeverChangesTheTokenOfADraftRequest() = runTest {
        val vm = vm()
        runCurrent()
        val initialId = assets.value.first().token.id
        vm.onRequestAmountChange(BigDecimal("1.25"))
        assets.value = assets.value.reversed()
        runCurrent()
        assertEquals(initialId, vm.requestTokenScreenState.value.assetAmountInputState?.token?.id)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        coVerify { qr.createQrInput(any(), any(), any(), initialId, "1.25") }
    }

    @Test fun selectingTheCurrentTokenKeepsTheRequestAndSubscription() = runTest {
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("3.25"))
        val draft = vm.requestTokenScreenState.value
        vm.onSelectToken(draft.assetAmountInputState!!.token.id)
        runCurrent()
        assertEquals(draft, vm.requestTokenScreenState.value)
        verify(exactly = 1) { interactor.subscribeAssetsActiveOfCurAccount() }
    }

    @Test fun replacingAnUnavailableTokenCannotSilentlyReuseItsAmount() = runTest {
        val vm = vm()
        runCurrent()
        val available = assets.value.first()
        vm.onSelectToken(assets.value.last().token.id)
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("3.25"))
        assets.value = listOf(available)
        runCurrent()
        val input = vm.requestTokenScreenState.value.assetAmountInputState!!
        assertEquals(available.token.id, input.token.id)
        assertNull(input.amount)
        assertEquals("", input.amountFiat)
    }

    @Test fun supersededTokenLookupCannotClearTheNextSelectionOrItsAmount() = runTest {
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("3.25"))
        val release = CompletableDeferred<Unit>()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns flow {
            withContext(NonCancellable) { release.await() }
            emit(emptyList())
        }
        vm.onSelectToken(assets.value.last().token.id)
        runCurrent()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets
        vm.onSelectToken(assets.value.first().token.id)
        runCurrent()
        release.complete(Unit)
        runCurrent()
        val input = vm.requestTokenScreenState.value.assetAmountInputState!!
        assertEquals(assets.value.first().token.id, input.token.id)
        assertEquals(BigDecimal("3.25"), input.amount)
        assertNull(vm.errorFromResourceLiveData.value)
    }

    @Test fun missingSelectedTokenFallsBackToAvailableAsset() = runTest {
        val vm = vm(); runCurrent(); vm.onSelectToken("missing"); runCurrent()
        assertEquals(assets.value.first().token.id, vm.requestTokenScreenState.value.assetAmountInputState!!.token.id)
    }
    @Test fun accountLookupFailureDoesNotKillRequestReload() = runTest {
        coEvery { interactor.getCurSoraAccount() } throws IllegalStateException("locked")
        val vm = vm(); runCurrent(); assertEquals(ScreenStatus.ERROR, vm.requestTokenScreenState.value.screenStatus)
        coEvery { interactor.getCurSoraAccount() } answers { account }
        vm.onLoadRequestScreenDataClick(); runCurrent()
        assertEquals(ScreenStatus.READY_TO_RENDER, vm.requestTokenScreenState.value.screenStatus)
    }
    @Test fun failedReceiveReloadCannotSharePreviousAccountsQr() = runTest {
        val vm = vm(); runCurrent(); coEvery { interactor.getCurSoraAccount() } throws IllegalStateException("account changed")
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent(); vm.onShareQrCodeInReceiveScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }
    }
    @Test fun failedConfirmationReloadCannotSharePreviousAmountQr() = runTest {
        val vm = vm(); runCurrent(); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        coEvery { qr.createQrInput(any(), any(), any(), any(), any()) } throws IllegalStateException("encoder failed")
        vm.onRequestAmountChange(BigDecimal("7")); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent(); vm.onShareQrCodeInRequestConfirmScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }
    }
    @Test fun walletSwitchRebindsBothTabsAndConfirmationToOneAddressAndPublicKey() = runTest {
        val wallets = MutableStateFlow(account)
        every { interactor.flowCurSoraAccount() } returns wallets
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal("3.25"))
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(firstAddress, vm.requestTokenConfirmScreenState.value.untransformedUserAddress)

        val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(secondAddress, any(), any(), any(), any()) } coAnswers {
            release.await()
            "second account qr"
        }
        // A separate lookup would still yield the old account during the handover.
        wallets.value = SoraAccount(secondAddress, "Wallet two")
        runCurrent()
        assertNull(vm.receiveTokenByQrScreenState.value.untransformedQrBitmap)
        assertNull(vm.requestTokenConfirmScreenState.value.untransformedQrBitmap)
        assertEquals(secondAddress, vm.requestTokenScreenState.value.untransformedUserAddress)
        vm.onUserAddressClickInReceiveScreen(firstAddress)
        vm.onUserAddressClickInRequestConfirmScreen(firstAddress)
        vm.onShareQrCodeInReceiveScreen()
        vm.onShareQrCodeInRequestConfirmScreen()
        verify(exactly = 0) { clipboard.addToClipboard(any(), any()) }
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }

        release.complete(Unit)
        runCurrent()
        assertEquals(secondAddress, vm.receiveTokenByQrScreenState.value.untransformedUserAddress)
        assertEquals(secondAddress, vm.requestTokenConfirmScreenState.value.untransformedUserAddress)
        assertEquals(BigDecimal("3.25"), vm.requestTokenConfirmScreenState.value.assetAmountInputState?.amount)
        coVerify { qr.createQrInput(secondAddress, "0x" + "22".repeat(32), "Wallet two", null, null) }
        coVerify { qr.createQrInput(secondAddress, "0x" + "22".repeat(32), "Wallet two", assets.value.first().token.id, "3.25") }
        vm.onUserAddressClickInReceiveScreen(secondAddress)
        vm.onUserAddressClickInRequestScreen(secondAddress)
        vm.onUserAddressClickInRequestConfirmScreen(secondAddress)
        verify(exactly = 3) { clipboard.addToClipboard(secondAddress, any()) }
        vm.onShareQrCodeInRequestConfirmScreen()
        assertEquals("Please send 3.25 XOR on SORA2\n$secondAddress", vm.shareQrCodeEvent.value!!.second)
    }

    @Test fun lateReceiveAndConfirmationCannotPublishAfterWalletSwitch() = runTest {
        val wallets = MutableStateFlow(account)
        every { interactor.flowCurSoraAccount() } returns wallets
        val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(firstAddress, any(), any(), any(), any()) } coAnswers {
            withContext(NonCancellable) { release.await() }
            "first wallet qr"
        }
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal.ONE)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        wallets.value = SoraAccount(secondAddress, "Wallet two")
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(secondAddress, vm.receiveTokenByQrScreenState.value.untransformedUserAddress)
        assertEquals(secondAddress, vm.requestTokenConfirmScreenState.value.untransformedUserAddress)
        assertEquals(1, assets.subscriptionCount.value)
    }

    @Test fun missingTokenCannotBecomeADifferentConfirmationDuringWalletSwitch() = runTest {
        val wallets = MutableStateFlow(account)
        every { interactor.flowCurSoraAccount() } returns wallets
        val vm = vm()
        runCurrent()
        vm.onRequestAmountChange(BigDecimal.ONE)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        every { interactor.subscribeAssetsActiveOfCurAccount() } returns flow { emit(listOf(assets.value.last())) }
        wallets.value = SoraAccount(secondAddress, "Wallet two")
        runCurrent()
        val confirmation = vm.requestTokenConfirmScreenState.value
        assertEquals(ScreenStatus.ERROR, confirmation.screenStatus)
        assertNull(confirmation.untransformedQrBitmap)
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.requestTokenConfirmScreenState.value.screenStatus)
        vm.onShareQrCodeInRequestConfirmScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }

        every { interactor.subscribeAssetsActiveOfCurAccount() } returns assets
        vm.onLoadRequestConfirmScreenDataAgainClick()
        runCurrent()
        val restored = vm.requestTokenConfirmScreenState.value
        assertEquals(secondAddress, restored.untransformedUserAddress)
        assertEquals(assets.value.first().token.id, restored.assetAmountInputState?.token?.id)
        assertEquals(BigDecimal.ONE, restored.assetAmountInputState?.amount)
    }

    @Test fun asynchronousConfirmationKeepsQrAndDisplayedAmountConsistent() = runTest {
        val vm = vm(); runCurrent(); vm.onRequestAmountChange(BigDecimal("1.25"))
        val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(any(), any(), any(), any(), any()) } coAnswers { release.await(); "first amount qr" }
        vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent(); vm.onRequestAmountChange(BigDecimal("9.5")); release.complete(Unit); runCurrent()
        assertEquals(BigDecimal("1.25"), vm.requestTokenConfirmScreenState.value.assetAmountInputState!!.amount)
    }
    @Test fun clearingViewModelStopsAssetCollection() = runTest {
        val vm = vm(); runCurrent(); val prior = vm.requestTokenScreenState.value; store.clear()
        assets.value = emptyList(); runCurrent(); assertEquals(prior, vm.requestTokenScreenState.value)
    }
    @Test fun receiveReloadCannotShareOldQrWhileNewAccountLoads() = runTest {
        val vm = vm(); runCurrent()
        coEvery { interactor.getCurSoraAccount() } coAnswers { awaitCancellation() }
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent(); vm.onShareQrCodeInReceiveScreen()
        verify(exactly = 0) { files.writeExternalCacheBitmap(any(), any(), any(), any()) }
    }
    @Test fun failedReceiveReloadCannotCopyPreviousAccountsAddress() = runTest {
        val vm = vm(); runCurrent(); coEvery { interactor.getCurSoraAccount() } throws IllegalStateException("account changed")
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent(); vm.onUserAddressClickInReceiveScreen(firstAddress)
        verify(exactly = 0) { clipboard.addToClipboard(any(), any()) }
    }
    @Test fun incompleteRequestCannotBecomeReadyConfirmation() = runTest {
        assets.value = emptyList(); val vm = vm(); runCurrent(); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        assertEquals(ScreenStatus.ERROR, vm.requestTokenConfirmScreenState.value.screenStatus)
        assertNull(vm.requestTokenConfirmScreenState.value.untransformedQrBitmap)
    }
    @Test fun olderReceiveRequestCannotReplaceNewAccountsQr() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(firstAddress, any(), any(), any(), any()) } coAnswers {
            withContext(NonCancellable) { release.await() }; "old account qr"
        }
        val vm = vm(); runCurrent(); account = SoraAccount(secondAddress, "Wallet two")
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent(); release.complete(Unit); runCurrent()
        assertEquals(secondAddress, vm.receiveTokenByQrScreenState.value.untransformedUserAddress)
    }
    @Test fun olderConfirmationCannotReplaceLaterAmount() = runTest {
        val vm = vm(); runCurrent(); val release = CompletableDeferred<Unit>()
        val oldBitmap = mockk<Bitmap>()
        every { generator.generateQrBitmap("old amount qr", any()) } returns oldBitmap
        coEvery { qr.createQrInput(any(), any(), any(), any(), "1.25") } coAnswers {
            withContext(NonCancellable) { release.await() }; "old amount qr"
        }
        vm.onRequestAmountChange(BigDecimal("1.25")); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        vm.onRequestAmountChange(BigDecimal("9.5")); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        val newerBitmap = vm.requestTokenConfirmScreenState.value.untransformedQrBitmap
        release.complete(Unit); runCurrent()
        assertEquals(BigDecimal("9.5"), vm.requestTokenConfirmScreenState.value.assetAmountInputState!!.amount)
        assertSame(newerBitmap, vm.requestTokenConfirmScreenState.value.untransformedQrBitmap)
        coVerify(exactly = 1) { qr.createQrInput(any(), any(), any(), any(), "9.5") }
    }


    @Test fun failedSupersededReceiveCannotHideTheCurrentAccountsQr() = runTest {
        val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(firstAddress, any(), any(), any(), any()) } coAnswers {
            withContext(NonCancellable) { release.await(); throw IllegalStateException("old request failed") }
        }
        val vm = vm(); runCurrent(); account = SoraAccount(secondAddress, "Wallet two")
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent()
        val current = vm.receiveTokenByQrScreenState.value
        assertEquals(ScreenStatus.READY_TO_RENDER, current.screenStatus)
        release.complete(Unit); runCurrent()
        assertEquals(current, vm.receiveTokenByQrScreenState.value)
        assertNull(vm.errorLiveData.value); assertNull(vm.errorFromResourceLiveData.value)
    }
    @Test fun failedSupersededConfirmationCannotHideTheCurrentAmountQr() = runTest {
        val vm = vm(); runCurrent(); val release = CompletableDeferred<Unit>()
        coEvery { qr.createQrInput(any(), any(), any(), any(), "1.25") } coAnswers {
            withContext(NonCancellable) { release.await(); throw IllegalStateException("old request failed") }
        }
        vm.onRequestAmountChange(BigDecimal("1.25")); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        vm.onRequestAmountChange(BigDecimal("9.5")); vm.onLoadRequestConfirmScreenDataAgainClick(); runCurrent()
        val current = vm.requestTokenConfirmScreenState.value
        assertEquals(ScreenStatus.READY_TO_RENDER, current.screenStatus)
        release.complete(Unit); runCurrent()
        assertEquals(current, vm.requestTokenConfirmScreenState.value)
        assertNull(vm.errorLiveData.value); assertNull(vm.errorFromResourceLiveData.value)
    }


    @Test fun reloadDuringAvatarGenerationCannotPublishTheSupersededAccount() = runTest {
        val vm = vm(); runCurrent(); val release = CompletableDeferred<Unit>(); var requested = false
        coEvery { qr.createQrInput(secondAddress, any(), any(), any(), any()) } coAnswers {
            release.await(); "new account qr"
        }
        every { avatar.createAvatar(firstAddress, any()) } answers {
            if (!requested) {
                requested = true
                account = SoraAccount(secondAddress, "Wallet two")
                vm.onLoadReceiveScreenDataAgainClick()
            }
            picture
        }
        vm.onLoadReceiveScreenDataAgainClick(); runCurrent()
        assertEquals(ScreenStatus.LOADING, vm.receiveTokenByQrScreenState.value.screenStatus)
        assertNull(vm.receiveTokenByQrScreenState.value.untransformedUserAddress)
        release.complete(Unit); runCurrent()
        assertEquals(secondAddress, vm.receiveTokenByQrScreenState.value.untransformedUserAddress)
    }

}
