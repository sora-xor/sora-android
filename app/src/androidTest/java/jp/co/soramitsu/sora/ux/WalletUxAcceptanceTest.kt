@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.ux

import jp.co.soramitsu.sora.testutil.NativeDisplayCapture

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.google.zxing.client.android.Intents
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkClass
import jp.co.soramitsu.common.nexus.*
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.util.QrCodeDecoder
import jp.co.soramitsu.common_wallet.presentation.compose.send.*
import jp.co.soramitsu.feature_assets_api.domain.AssetsInteractor
import jp.co.soramitsu.feature_assets_impl.presentation.screens.scan.QRCodeScannerActivity
import jp.co.soramitsu.feature_assets_impl.presentation.screens.scan.QrCodeScannerViewModel
import jp.co.soramitsu.feature_multiaccount_impl.presentation.OnboardingActivity
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.feature_wallet_impl.data.nexus.*
import jp.co.soramitsu.feature_wallet_impl.domain.CardsHubInteractorImpl
import jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * Test-only acceptance checks. No production activity/manifest, signer or transport changes.
 *
 * The full suite is qualified on the 4 KB SORA-Api34 emulator. MockK 1.14.3's JVMTI agent has
 * aligned PT_LOAD segments, but its GNU_RELRO end still fails the repository's strict 16 KB
 * alignment gate. The full suite remains unqualified on 16 KB; this is not a claim that a
 * device loader has rejected the current agent.
 */
@RunWith(AndroidJUnit4::class)
class WalletUxAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val choosePhoto get() = context.getString(jp.co.soramitsu.common.R.string.common_upload_from_library)
    private val screenshotDirectory get() = File(context.getExternalFilesDir(null), "ux-acceptance").apply { mkdirs() }
    private val sampleRecipient = "SampleRecipientForUxOnly1234567890123456789012345678901234567890"

    @Before fun enableTestProcessDrawing() {
        instrumentation.runOnMainSync { HardwareRenderer.setDrawingEnabled(true) }
    }

    @Test fun realQrBitmapAndPhotoUriDecodeAndInvalidImage() {
        val decoder = QrCodeDecoder(context.contentResolver)
        val matrix = MultiFormatWriter().encode(sampleRecipient, BarcodeFormat.QR_CODE, 512, 512)
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        for (y in 0 until 512) for (x in 0 until 512) bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        val photo = File(context.cacheDir, "ux-recipient-qr.png")
        photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        assertEquals(sampleRecipient, decoder.decodeQrFromUri(Uri.fromFile(photo)))
        val invalid = File(context.cacheDir, "ux-invalid-photo.png")
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also { blank ->
            blank.eraseColor(Color.WHITE)
            invalid.outputStream().use { blank.compress(Bitmap.CompressFormat.PNG, 100, it) }
            blank.recycle()
        }
        assertThrows(Exception::class.java) { decoder.decodeQrFromUri(Uri.fromFile(invalid)) }
        photo.delete(); invalid.delete()
    }

    @Test fun narrowSendKeyboardAndExactReview() {
        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            val state = mutableStateOf(NexusSendUiState(visible = true, network = sampleNetwork()))
            val recipient = SendRecipientModel(avatar = { null }, onRecipient = { state.value = state.value.copy(recipient = it) })
            recipient.start(SendRecipientRules(WalletNetworkId.TAIRA, null) { _, text -> text == sampleRecipient })
            var confirmed = false
            scenario.onActivity { activity ->
                activity.setContent {
                    SoraAppTheme {
                        NexusSendScreen(
                            state = state.value, recipient = recipient.state.collectAsState().value, recipientActions = recipient.actions(),
                            xorIcon = null, xorName = "SORA",
                            scrollState = androidx.compose.foundation.rememberScrollState(), dateTime = { "" },
                            onAmount = { state.value = state.value.copy(amount = it) },
                            onReview = { state.value = state.value.copy(prepared = prepared(state.value.recipient, state.value.amount)) },
                            onConfirm = { confirmed = true }, onRetryChecks = {}, onClose = {}, onCopy = {}, onOpenExplorer = {}, onRecovery = {},
                        )
                    }
                }
            }
            waitUntil { editableNodes().size >= 2 }
            // The recipient field takes a pasted or typed address: it is the recipient at once.
            assertTrue("Recipient input rejected ACTION_SET_TEXT", editableNodes().first().performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, sampleRecipient)
                }))
            waitUntil { state.value.recipient == sampleRecipient }
            waitUntil { editableNodes().size == 1 }
            val editable = editableNodes().last()
            editable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            assertTrue("Amount input rejected ACTION_SET_TEXT", editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "12.5")
            }))
            waitUntil { state.value.amount == "12.5" }
            // ATD system images (SORA-Api34) have no input method, so no keyboard can open there.
            // The keyboard overlap is then not checked; the rest of the flow still runs.
            val keyboardAvailable = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .enabledInputMethodList.isNotEmpty()
            if (keyboardAvailable) waitUntil {
                val visible = java.util.concurrent.atomic.AtomicBoolean(false)
                instrumentation.runOnMainSync {
                    visible.set(android.view.inspector.WindowInspector.getGlobalWindowViews().any {
                        it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
                    })
                }
                visible.get()
            } else android.util.Log.w("WalletUxAcceptanceTest", "No input method on this device; keyboard overlap not checked")
            val recipientBounds = Rect().also { requireNotNull(findText(shortAddress(sampleRecipient))).getBoundsInScreen(it) }
            assertTrue("Keyboard must keep the recipient on screen", recipientBounds.top >= 0 && recipientBounds.bottom > 0)
            capture("send-keyboard")
            // Review stands above the keyboard, without scrolling.
            clickText("Review")
            waitUntil { state.value.prepared != null }
            capture("send-review-top")
            revealText("12.51 XOR")
            assertNotNull(findText("12.51 XOR"))
            assertNotNull(findText("Send 12.5 XOR"))
            assertEquals(sampleRecipient, state.value.recipient)
            capture("send-exact-review")
            assertFalse(confirmed)
            // Back from the review is the view model's edit; the draft stays.
            instrumentation.runOnMainSync { state.value = state.value.copy(prepared = null) }
            waitUntil { findText("12.51 XOR") == null }
            assertEquals(sampleRecipient, state.value.recipient)
            assertEquals("12.5", state.value.amount)
        }
    }

    @Test fun photoPickerResultDecodesIntoActualScannerResultAndCancelStaysOpen() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val photo = qrPhoto(sampleRecipient)
        val contract = jp.co.soramitsu.feature_assets_impl.presentation.screens.scan.QrScannerContractFactoryImpl()
            .create(jp.co.soramitsu.feature_assets_api.presentation.QrScanPurpose.RECIPIENT)
        val intent = contract.createIntent(context, Unit)
        val monitor = instrumentation.addMonitor(android.content.IntentFilter("android.provider.action.PICK_IMAGES").apply {
                addAction(Intent.ACTION_OPEN_DOCUMENT); addAction(Intent.ACTION_GET_CONTENT); addDataType("image/*")
            },
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.soraFileProvider", photo))), true)
        try {
            ActivityScenario.launchActivityForResult<QRCodeScannerActivity>(intent).use { scenario ->
                waitUntil { findText(choosePhoto) != null }
                clickText(choosePhoto)
                waitUntil { scenario.state == Lifecycle.State.DESTROYED }
                assertEquals(1, monitor.hits)
                assertEquals(sampleRecipient, contract.parseResult(scenario.result.resultCode, scenario.result.resultData))
            }
        } finally { instrumentation.removeMonitor(monitor); photo.delete() }
        val cancelled = instrumentation.addMonitor(android.content.IntentFilter("android.provider.action.PICK_IMAGES").apply {
                addAction(Intent.ACTION_OPEN_DOCUMENT); addAction(Intent.ACTION_GET_CONTENT); addDataType("image/*")
            },
            Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
        try {
            ActivityScenario.launchActivityForResult<QRCodeScannerActivity>(intent).use { scenario ->
                waitUntil { findText(choosePhoto) != null }
                clickText(choosePhoto)
                instrumentation.waitForIdleSync()
                assertEquals(Lifecycle.State.RESUMED, scenario.state)
                assertEquals(1, cancelled.hits)
                scenario.onActivity { it.finish() }
                assertNull(contract.parseResult(scenario.result.resultCode, scenario.result.resultData))
            }
        } finally { instrumentation.removeMonitor(cancelled) }
    }

    @Test fun invalidPhotoKeepsActualScannerAvailableForAnotherAttempt() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val photo = File(context.cacheDir, "ux-invalid-picker.png")
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.WHITE)
            photo.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.soraFileProvider", photo)
        val contract = jp.co.soramitsu.feature_assets_impl.presentation.screens.scan.QrScannerContractFactoryImpl()
            .create(jp.co.soramitsu.feature_assets_api.presentation.QrScanPurpose.RECIPIENT)
        val monitor = instrumentation.addMonitor(android.content.IntentFilter("android.provider.action.PICK_IMAGES").apply {
            addAction(Intent.ACTION_OPEN_DOCUMENT); addAction(Intent.ACTION_GET_CONTENT); addDataType("image/*")
        }, Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)), true)
        try {
            ActivityScenario.launchActivityForResult<QRCodeScannerActivity>(contract.createIntent(context, Unit)).use { scenario ->
                waitUntil { findText(choosePhoto) != null }
                clickText(choosePhoto)
                val failed = java.util.concurrent.atomic.AtomicBoolean(false)
                waitUntil {
                    scenario.onActivity { activity ->
                        val delegate = QRCodeScannerActivity::class.java.getDeclaredField("viewModel\$delegate")
                            .apply { isAccessible = true }.get(activity) as Lazy<*>
                        failed.set((delegate.value as QrCodeScannerViewModel).qrCodeScannerScreenState.screenStatus ==
                            jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus.ERROR)
                    }
                    failed.get()
                }
                assertEquals(1, monitor.hits)
                assertEquals(Lifecycle.State.RESUMED, scenario.state)
                assertNotNull(findText(choosePhoto))
                capture("scanner-invalid-photo-recovery")
                scenario.onActivity { it.finish() }
                assertNull(contract.parseResult(scenario.result.resultCode, scenario.result.resultData))
            }
        } finally { instrumentation.removeMonitor(monitor); photo.delete() }
    }

    @Test fun activityResultReachesRealFragmentAndViewModelAndRejectsEditedDraft() {
        val vm = realSendViewModel()
        val network = sampleNetwork()
        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            lateinit var fragment: CardsHubFragment
            scenario.onActivity { activity ->
                fragment = CardsHubFragment()
                CardsHubFragment::class.java.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }
                    .set(fragment, lazyOf(vm))
                activity.supportFragmentManager.beginTransaction().add(fragment, "ux-scanner-contract")
                    .setMaxLifecycle(fragment, Lifecycle.State.CREATED).commitNow()
                // Only activate its result callback. No mocked fragment view or wallet navigation is installed.
                (fragment.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_START)
                bindSampleWallet(vm, network)
                vm.openNexusSend(network); vm.setNexusAmount("12.5")
            }
            val result = Intent().putExtra(Intents.Scan.RESULT, sampleRecipient)
            val monitor = instrumentation.addMonitor(QRCodeScannerActivity::class.java.name,
                Instrumentation.ActivityResult(Activity.RESULT_OK, result), true)
            try {
                scenario.onActivity {
                    val action = CardsHubFragment::class.java.getDeclaredMethod("scanNexusRecipient").apply { isAccessible = true }
                    action.invoke(fragment); action.invoke(fragment)
                }
                assertEquals("A double tap must launch only one scanner", 1, monitor.hits)
                instrumentation.waitForIdleSync()
                val recipient = vm.nexusRecipient.state.value
                assertEquals("Scan result should resolve an address (notice ${recipient.notice})",
                    sampleRecipient, recipient.chosen?.address)
                assertEquals(sampleRecipient, vm.nexusSend.value.recipient)
                assertEquals("12.5", vm.nexusSend.value.amount)
                scenario.onActivity {
                    CardsHubFragment::class.java.getDeclaredMethod("scanNexusRecipient").apply { isAccessible = true }.invoke(fragment)
                    vm.setNexusRecipient("edited-while-scanning")
                }
                instrumentation.waitForIdleSync()
                assertEquals("edited-while-scanning", vm.nexusSend.value.recipient)
                assertEquals(2, monitor.hits)
            } finally { instrumentation.removeMonitor(monitor) }
            scenario.onActivity {
                (fragment.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                it.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
            }
        }
    }

    @Test fun decodedCameraResultUsesRecipientContractWithoutOpeningConnect() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val text = "sora://iroha-connect?sample-only=1"
        val contract = jp.co.soramitsu.feature_assets_impl.presentation.screens.scan.QrScannerContractFactoryImpl()
            .create(jp.co.soramitsu.feature_assets_api.presentation.QrScanPurpose.RECIPIENT)
        ActivityScenario.launchActivityForResult<QRCodeScannerActivity>(contract.createIntent(context, Unit)).use { scenario ->
            scenario.onActivity { activity ->
                val manager = QRCodeScannerActivity::class.java.getDeclaredField("capture").apply { isAccessible = true }.get(activity)
                val decoded = com.journeyapps.barcodescanner.BarcodeResult(
                    com.google.zxing.Result(text, null, null, BarcodeFormat.QR_CODE), null)
                manager.javaClass.getDeclaredMethod("returnResult", com.journeyapps.barcodescanner.BarcodeResult::class.java)
                    .apply { isAccessible = true }.invoke(manager, decoded)
            }
            waitUntil { scenario.state == Lifecycle.State.DESTROYED }
            assertEquals(text, contract.parseResult(scenario.result.resultCode, scenario.result.resultData))
        }
    }

    @Test fun deniedNullActivityResultPreservesDraftAndShowsPasteRecovery() {
        // Run separately after revoking CAMERA from the shell; revoking it inside the test kills its host.
        org.junit.Assume.assumeTrue(context.checkSelfPermission(android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        val vm = realSendViewModel()
        val network = sampleNetwork()
        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            lateinit var fragment: CardsHubFragment
            scenario.onActivity { activity ->
                fragment = CardsHubFragment()
                CardsHubFragment::class.java.getDeclaredField("viewModel\$delegate").apply { isAccessible = true }
                    .set(fragment, lazyOf(vm))
                activity.supportFragmentManager.beginTransaction().add(fragment, "ux-denied-scanner")
                    .setMaxLifecycle(fragment, Lifecycle.State.CREATED).commitNow()
                (fragment.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_START)
                bindSampleWallet(vm, network)
                vm.openNexusSend(network); vm.setNexusAmount("12.5")
            }
            val monitor = instrumentation.addMonitor(QRCodeScannerActivity::class.java.name,
                Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
            try {
                scenario.onActivity {
                    CardsHubFragment::class.java.getDeclaredMethod("scanNexusRecipient").apply { isAccessible = true }.invoke(fragment)
                }
                waitUntil { vm.nexusRecipient.state.value.notice == SendRecipientNotice.CameraUnavailable }
                assertEquals("12.5", vm.nexusSend.value.amount)
                scenario.onActivity { activity ->
                    activity.setContent {
                        val state by vm.nexusSend.collectAsState()
                        val recipient by vm.nexusRecipient.state.collectAsState()
                        SoraAppTheme {
                            NexusSendScreen(
                                state = state, recipient = recipient, recipientActions = vm.nexusRecipient.actions(), xorIcon = null, xorName = null,
                                scrollState = androidx.compose.foundation.rememberScrollState(), dateTime = { "" },
                                onAmount = vm::setNexusAmount, onReview = {}, onConfirm = {}, onRetryChecks = {}, onClose = {},
                                onCopy = {}, onOpenExplorer = {}, onRecovery = {},
                            )
                        }
                    }
                }
                waitUntil { findText("Camera access is unavailable") != null }
                // The address can still be pasted, right where it says so.
                assertNotNull(findText(context.getString(jp.co.soramitsu.common.R.string.send_paste)))
                capture("send-denied-preserved-draft")
                scenario.onActivity { vm.nexusRecipient.paste(sampleRecipient) }
                assertEquals(sampleRecipient, vm.nexusSend.value.recipient)
                scenario.onActivity { vm.nexusRecipient.clear() }
                // Changing wallet while a result is queued must not apply the previous wallet's scan.
                scenario.onActivity {
                    CardsHubFragment::class.java.getDeclaredMethod("scanNexusRecipient").apply { isAccessible = true }.invoke(fragment)
                    val replacement = network.copy(walletId = "replacement-wallet")
                    vm.closeNexusSend(); bindSampleWallet(vm, replacement); vm.openNexusSend(replacement)
                    vm.setNexusRecipient("new-wallet-draft")
                }
                instrumentation.waitForIdleSync()
                assertEquals("new-wallet-draft", vm.nexusSend.value.recipient)
                assertNull(vm.nexusRecipient.state.value.notice)
            } finally { instrumentation.removeMonitor(monitor) }
            scenario.onActivity {
                (fragment.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                it.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
            }
        }
    }

    @Test fun networkPortfolioCardOpensTheSelectedWalletsXorPage() {
        val network = sampleNetwork()
        val opened = mutableListOf<NexusPortfolioBalance>()
        val page = mutableStateOf<NexusPortfolioBalance?>(null)
        val actions = mutableListOf<String>()
        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    SoraAppTheme {
                        val shown = page.value
                        if (shown == null) {
                            OtherNetworksCard(
                                balances = listOf(network, network.copy(walletId = "other-wallet", address = "OtherWalletAddressForLayoutOnly")),
                                xorIcon = null, xorName = null,
                                isNexusBalanceCurrent = { it.walletId == network.walletId },
                                onOpen = { selected -> opened += selected; page.value = selected },
                            )
                        } else {
                            NexusAssetScreen(
                                balance = shown, xorIcon = null, xorName = "SORA",
                                scrollState = androidx.compose.foundation.rememberScrollState(),
                                onRefresh = {}, onSend = { actions += "send" }, onReceive = { actions += "receive" },
                                onLoadMore = {}, onTransferClick = {}, onAddressClick = {}, onOpenExplorer = {}, onRecovery = {},
                            )
                        }
                    }
                }
            }
            waitUntil { findText("Taira") != null }
            assertNull(findText("OtherWalletAddressForLayoutOnly"))
            clickText("Taira")
            waitUntil { findText(context.getString(jp.co.soramitsu.common.R.string.asset_details_liquid_balance)) != null }
            assertEquals(listOf(network), opened)
            capture("network-xor-page")
            clickText("Receive")
            clickText("Send")
            instrumentation.waitForIdleSync()
            assertEquals(listOf("receive", "send"), actions)
        }
    }

    /** The form's actions on its recipient, as its page wires them. */
    private fun SendRecipientModel.actions() = object : SendRecipientActions {
        override fun onEdit(text: String) = edit(text)
        override fun onPaste(text: String) = paste(text)
        override fun onScan() = Unit
        override fun onLeave() = leave()
        override fun onPick(address: String) = pick(address)
        override fun onClear() = clear()
        override fun onCopy(address: String) = Unit
        override fun onSwitchNetwork(network: WalletNetworkId, text: String) = Unit
    }

    @Test fun networkPickerListsEveryNetworkAndOpensThePickedOne() {
        val taira = sampleNetwork()
        val picked = mutableListOf<WalletNetworkChoice>()
        val directory = WalletNetworkDirectory.current
        fun choices(action: WalletNetworkAction, withTaira: Boolean) = WalletNetworkChoices.make(
            action = action,
            addresses = mapOf(WalletNetworkId.SORA2 to "cnSampleSora2AddressForLayoutOnly", WalletNetworkId.MINAMOTO to "nexusSampleAddressForLayoutOnly") +
                (if (withTaira) mapOf(WalletNetworkId.TAIRA to taira.address) else emptyMap()),
            balances = mapOf(WalletNetworkId.SORA2 to "120.5", WalletNetworkId.TAIRA to "125.25"),
            canSend = { it != WalletNetworkId.MINAMOTO },
            directory = directory,
        )
        val asking = mutableStateOf(true)
        ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    SoraAppTheme {
                        if (asking.value) {
                            NetworkPickerSheet(
                                choices = choices(WalletNetworkAction.RECEIVE, withTaira = true),
                                onPick = { choice -> picked += choice; asking.value = false },
                                onClose = { asking.value = false },
                            )
                        }
                    }
                }
            }
            waitUntil { findText("Receive on") != null }
            assertNotNull(findText("Main"))
            assertNotNull(findText("Coming soon"))
            assertNotNull(findText("Testnet"))
            capture("network-choice-receive")
            clickText("Taira")
            waitUntil { picked.isNotEmpty() }
            assertEquals(WalletNetworkId.TAIRA, picked.last().id)
            waitUntil { findText("Receive on") == null }
            instrumentation.runOnMainSync { asking.value = true }
            waitUntil { findText("Receive on") != null }
            clickText("Close")
            waitUntil { findText("Receive on") == null }
            assertEquals(1, picked.size)
            // Without Taira only SORA2 is live: there is nothing to ask, and Send's form has no pills.
            assertEquals(
                WalletNetworkId.SORA2,
                WalletNetworkChoices.onlyChoice(choices(WalletNetworkAction.RECEIVE, withTaira = false))?.id,
            )
            assertTrue(SendNetworkRules.offered(choices(WalletNetworkAction.SEND, withTaira = false)).isEmpty())
            assertEquals(2, SendNetworkRules.offered(choices(WalletNetworkAction.SEND, withTaira = true)).size)
        }
    }

    @Test fun normalLocalSampleWalletReachesHomeAndCenteredPolkaswap() {
        // A disposable local account is created through the production onboarding model.
        // No phrase is read/exported, and no transport or signing action is invoked.
        // Other device suites can already have accepted the Polkaswap notice.
        // Scope this first-run preference and restore its exact presence afterward.
        val preferences = jp.co.soramitsu.common.data.SoraPreferences(context)
        val disclaimerKey = "key_disclaimer_visibility"
        val previousDisclaimer = runBlocking { preferences.getBooleanSnapshot(setOf(disclaimerKey))[disclaimerKey] }
        runBlocking { preferences.putBoolean(disclaimerKey, true) }
        var createdMain: jp.co.soramitsu.feature_main_impl.presentation.MainActivity? = null
        // Onboarding is opened here directly; in the app the startup screen opens it and gives
        // this process its pass then, so the main screen that follows opens in place.
        val passBefore = jp.co.soramitsu.common.account.WalletStartupPass.isGranted()
        jp.co.soramitsu.common.account.WalletStartupPass.grant()
        try {
            ActivityScenario.launch(OnboardingActivity::class.java).use { scenario ->
                waitUntil { findText("Create account") != null }
                clickText("Create account")
                scenario.onActivity { activity ->
                    activity.viewModel.onAccountNameChanged(androidx.compose.ui.text.input.TextFieldValue("UX sample wallet"))
                    val nav = OnboardingActivity::class.java.getDeclaredField("navController").apply { isAccessible = true }
                        .get(activity) as androidx.navigation.NavController
                    activity.viewModel.onCreateAccountContinueClicked(nav)
                }
                // The new wallet is an in-memory draft until the flow finishes; the backup screen state
                // is published once that draft exists. Only its presence is checked, never the words.
                val generated = java.util.concurrent.atomic.AtomicBoolean(false)
                waitUntil {
                    scenario.onActivity { activity ->
                        generated.set(activity.viewModel.passphraseCardState.value?.isCreatingFlow == true)
                    }
                    generated.get()
                }
                scenario.onActivity { it.viewModel.skipDialogConfirm(it) }
                lateinit var main: jp.co.soramitsu.feature_main_impl.presentation.MainActivity
                waitUntil {
                    var found = false
                    instrumentation.runOnMainSync {
                        val resumed = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        val candidate = resumed.filterIsInstance<jp.co.soramitsu.feature_main_impl.presentation.MainActivity>().firstOrNull()
                        if (candidate != null) { main = candidate; createdMain = candidate; found = true }
                    }
                    found
                }
                lateinit var pin: jp.co.soramitsu.feature_main_impl.presentation.pincode.PincodeFragment
                waitUntil {
                    var found = false
                    instrumentation.runOnMainSync {
                        fun visit(fragments: List<androidx.fragment.app.Fragment>) {
                            fragments.forEach { fragment ->
                                if (fragment is jp.co.soramitsu.feature_main_impl.presentation.pincode.PincodeFragment) {
                                    pin = fragment; found = true
                                } else visit(fragment.childFragmentManager.fragments)
                            }
                        }
                        visit(main.supportFragmentManager.fragments)
                    }
                    found
                }
                repeat(2) {
                    instrumentation.runOnMainSync {
                        repeat(pin.viewModel.state.maxDotsCount) { pin.viewModel.pinCodeNumberClicked("1") }
                    }
                    instrumentation.waitForIdleSync()
                }
                // The PIN's local account check and the first home render can take over 10 seconds in the
                // fully instrumented suite on a busy host; it took 28 s for the whole class alone.
                waitUntil(timeoutMillis = 60_000) { findText("Wallet") != null }
                capture("normal-sample-wallet-home")
                instrumentation.runOnMainSync {
                    val fab = main.findViewById<android.view.View>(jp.co.soramitsu.feature_main_impl.R.id.fabMain)
                    val location = IntArray(2); fab.getLocationOnScreen(location)
                    val displayWidth = main.resources.displayMetrics.widthPixels
                    assertTrue(kotlin.math.abs(location[0] + fab.width / 2 - displayWidth / 2) <= 2)
                    assertTrue(fab.performClick())
                }
                // The fully instrumented suite can spend over 15 seconds rendering this
                // first navigation. Wait for the actual notice, with a bounded deadline.
                waitUntil(timeoutMillis = 60_000) { findText("Disclaimer") != null }
                capture("normal-polkaswap-disclaimer")
                revealText("Close")
                clickText("Close")
                // Swap shows the account's assets when the device reaches the node, otherwise it says they
                // could not be loaded. The reverse-tokens control is on the Swap screen in both cases.
                waitUntil(timeoutMillis = 60_000) { findText("Disclaimer") == null && findText(context.getString(jp.co.soramitsu.common.R.string.wallet_swap_direction)) != null }
                capture("normal-centered-polkaswap")
            }
        } finally {
            instrumentation.runOnMainSync { createdMain?.finish() }
            if (!passBefore) jp.co.soramitsu.common.account.WalletStartupPass.revokeForTest()
            runBlocking {
                if (previousDisclaimer == null) preferences.clear(disclaimerKey)
                else preferences.putBoolean(disclaimerKey, previousDisclaimer)
                assertEquals(previousDisclaimer, preferences.getBooleanSnapshot(setOf(disclaimerKey))[disclaimerKey])
            }
        }
    }

    private val sampleAccount = MutableStateFlow<SoraAccount?>(null)
    private val sampleBalances = MutableStateFlow<List<NexusPortfolioBalance>>(emptyList())

    private fun realSendViewModel(): CardsHubViewModel {
        val assets = mockk<AssetsInteractor>(relaxed = true)
        every { assets.flowCurSoraAccount() } returns sampleAccount.filterNotNull()
        every { assets.subscribeAssetOfAccount(any(), any()) } returns emptyFlow()
        val cards = mockk<CardsHubInteractorImpl>(relaxed = true)
        every { cards.subscribeVisibleCardsHubList() } returns emptyFlow()
        val portfolio = mockk<NexusPortfolioRepository>(relaxed = true)
        every { portfolio.observeCurrentWallet() } returns sampleBalances
        val presentation = mockk<NexusAssetPresentation>(relaxed = true)
        every { presentation.recipients } returns object : jp.co.soramitsu.feature_wallet_api.domain.interfaces.SendRecipientBook {
            override suspend fun suggestions(network: WalletNetworkId, walletId: String, sentTo: List<String>) = emptyList<SendRecipientRow>()
            override fun isAddress(network: WalletNetworkId, text: String) = text == sampleRecipient
        }
        val result = AtomicReference<CardsHubViewModel>()
        instrumentation.runOnMainSync {
            val constructor = CardsHubViewModel::class.java.constructors.single()
            val arguments = constructor.parameterTypes.map { type ->
                when (type) {
                    AssetsInteractor::class.java -> assets
                    CardsHubInteractorImpl::class.java -> cards
                    NexusPortfolioRepository::class.java -> portfolio
                    NexusAssetPresentation::class.java -> presentation
                    else -> mockkClass(type.kotlin, relaxed = true)
                }
            }.toTypedArray()
            result.set(constructor.newInstance(*arguments) as CardsHubViewModel)
        }
        return result.get()
    }

    private fun bindSampleWallet(vm: CardsHubViewModel, network: NexusPortfolioBalance) {
        // Drive the same account and balance collectors that reset a draft after a wallet switch.
        sampleAccount.value = SoraAccount(network.walletId, "Sample")
        sampleBalances.value = listOf(network)
        assertTrue(vm.isCurrentNexusBalance(network))
    }

    private fun qrPhoto(value: String): File {
        val matrix = MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 512, 512)
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        for (y in 0 until 512) for (x in 0 until 512) bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        return File(context.cacheDir, "ux-picker-qr.png").also { file ->
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
    }

    private fun sampleNetwork() = NexusPortfolioBalance("sample", WalletNetworkId.TAIRA, "Taira", true,
        "SampleSenderForLayoutOnly123456789012345678901234567890", "125.25", "xor", "https://example.com", true,
        emptyList(), emptyList(), null, null)

    private fun prepared(recipient: String, amount: String): NexusPreparedSend {
        val network = sampleNetwork()
        val account = jp.co.soramitsu.core_db.model.NetworkAccountLocal("sample", "taira", "00", network.address, "", 1, true)
        val request = NexusTransferSigningRequest(NexusNetworks.taira, account, recipient, "xor", amount)
        val quote = NexusTransferFeeQuote("taira", network.address, recipient, "xor", amount, "0.01", "fixture", 123)
        return NexusPreparedSend(NexusSendRequest("sample", WalletNetworkId.TAIRA, recipient, amount),
            recipient, amount, "xor", "0.01", "125.25", "fixture", request, quote)
    }

    private fun waitUntil(timeoutMillis: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        while (!predicate()) {
            if (System.nanoTime() >= deadline) {
                capture("failure")
                error("UI condition timed out")
            }
            Thread.sleep(100)
        }
        instrumentation.waitForIdleSync()
    }

    private fun accessibilityRoot(): AccessibilityNodeInfo? {
        // Compose can replace a dialog's semantic tree while UiAutomation still
        // caches the previous one. Read the current window for every assertion.
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.clearCache()
        return instrumentation.uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun findText(text: String): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString()?.contains(text) == true || node.contentDescription?.toString()?.contains(text) == true) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { visit(it)?.let { match -> return match } }
            return null
        }
        return accessibilityRoot()?.let(::visit)
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { findEditable(it)?.let { result -> return result } }
        return node.parent?.takeIf { it.isEditable }
    }

    private fun editableNodes(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (node.isEditable || node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) result += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
        }
        accessibilityRoot()?.let(::visit)
        return result
    }

    private fun revealText(text: String) {
        repeat(24) {
            val node = findText(text)
            if (node != null) {
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                instrumentation.waitForIdleSync(); Thread.sleep(250)
                if (findText(text)?.isVisibleToUser == true) return
            }
            fun scroll(node: AccessibilityNodeInfo): Boolean {
                if (node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
                for (i in 0 until node.childCount) node.getChild(i)?.let { if (scroll(it)) return true }
                return false
            }
            accessibilityRoot()?.let(::scroll)
            instrumentation.waitForIdleSync(); Thread.sleep(250)
        }
        capture("failure-reveal")
        error("Cannot reveal $text")
    }

    private fun clickText(text: String) {
        val node = findText(text) ?: error("Missing action: $text")
        var click: AccessibilityNodeInfo? = node
        while (click != null && !click.isClickable) click = click.parent
        check(click?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Cannot click $text" }
    }

    private fun capture(name: String) {
        val suffix = InstrumentationRegistry.getArguments().getString("captureSuffix", "normal")
        val tree = StringBuilder()
        instrumentation.runOnMainSync {
            android.view.inspector.WindowInspector.getGlobalWindowViews().forEach {
                tree.append("Window IME visible=").append(it.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()))
                    .append(" IME insets=").append(it.rootWindowInsets?.getInsets(android.view.WindowInsets.Type.ime())).append("\n")
            }
        }
        fun describe(node: AccessibilityNodeInfo, depth: Int) {
            tree.append(" ".repeat(depth)).append(node.className).append(" text=").append(node.text)
                .append(" description=").append(node.contentDescription).append(" editable=").append(node.isEditable)
                .append(" actions=").append(node.actionList.map { it.id })
                .append(" bounds=").append(Rect().also { node.getBoundsInScreen(it) }).append("\n")
            for (index in 0 until node.childCount) node.getChild(index)?.let { describe(it, depth + 1) }
        }
        accessibilityRoot()?.let { describe(it, 0) }
        File(screenshotDirectory, "$name-$suffix.txt").writeText(tree.toString())
        val bitmap = NativeDisplayCapture.capture()
        try {
            File(screenshotDirectory, "$name-$suffix.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Native capture PNG could not be written" }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
