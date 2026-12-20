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

package jp.co.soramitsu.feature_main_impl.presentation.pincode

import jp.co.soramitsu.common.security.BiometricUnlockGate
import javax.crypto.Cipher
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.androidfoundation.testing.MainCoroutineRule
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.interfaces.WithProgress
import jp.co.soramitsu.common.presentation.compose.neon.safemode.WalletSessionState
import jp.co.soramitsu.common.util.KeyMaterialUnavailableException
import jp.co.soramitsu.common.util.WalletDecryptionException
import jp.co.soramitsu.common.vibration.DeviceVibrator
import jp.co.soramitsu.feature_account_api.domain.PhoneScreenLock
import jp.co.soramitsu.feature_account_api.domain.ScreenLockConfirmation
import jp.co.soramitsu.feature_account_api.domain.ScreenLockConfirmationRequiredException
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionPreview
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionResult
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionScope
import jp.co.soramitsu.feature_account_api.domain.model.WalletDeletionTarget
import jp.co.soramitsu.feature_main_api.domain.model.PinCodeAction
import jp.co.soramitsu.feature_main_api.launcher.MainRouter
import jp.co.soramitsu.feature_main_impl.domain.MainInteractor
import jp.co.soramitsu.feature_main_impl.domain.PinCodeInteractor
import jp.co.soramitsu.feature_main_impl.domain.WalletRemovalBriefing
import jp.co.soramitsu.feature_select_node_api.SelectNodeRouter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.verifyNoInteractions
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.junit.MockitoJUnitRunner
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.willSuspendableAnswer

@ExperimentalCoroutinesApi
@RunWith(MockitoJUnitRunner::class)
class PinCodeViewModelTest {

    @Rule
    @JvmField
    val rule: TestRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule()

    @Mock
    lateinit var interactor: PinCodeInteractor

    @Mock
    lateinit var mainInteractor: MainInteractor

    @Mock
    lateinit var mainRouter: MainRouter

    @Mock
    lateinit var selectNodeRouter: SelectNodeRouter

    @Mock
    lateinit var progress: WithProgress

    @Mock
    lateinit var resourceManager: ResourceManager

    @Mock
    lateinit var vibrator: DeviceVibrator

    @Mock lateinit var biometricGate: BiometricUnlockGate

    private lateinit var pinCodeViewModel: PinCodeViewModel

    private val setupTitle = "Set pincode"
    private val enterPincode = "Enter pincode"
    private val confirmTitle = "Confirm title"
    private val connected = MutableStateFlow(true)

    @Before
    fun setUp() = runTest {
        given(resourceManager.getString(R.string.pincode_enter_pin_code)).willReturn(enterPincode)
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(setupTitle)
        given(resourceManager.getString(R.string.pincode_confirm_your_pin_code)).willReturn(
            confirmTitle
        )

        given(interactor.isBiometryEnabled()).willReturn(true)
        given(interactor.needsMigration()).willReturn(false)
        given(interactor.retrieveTriesUsed()).willReturn(0)
        given(interactor.retrieveTimerStartedTimestamp()).willReturn(0)

        pinCodeViewModel =
            PinCodeViewModel(
                interactor,
                mainInteractor,
                mainRouter,
                resourceManager,
                selectNodeRouter,
                progress,
                vibrator,
                biometricGate,
            )
    }

    @Test
    fun `start auth with CREATE_PIN_CODE action`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)

        advanceUntilIdle()

        assertEquals(PinCodeScreenState(toolbarTitleString = titleString), pinCodeViewModel.state)
    }

    @Test
    fun `start auth with OPEN_PASSPHRASE action`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_enter_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)

        advanceUntilIdle()

        assertEquals(
            PinCodeScreenState(
                toolbarTitleString = titleString,
                isBiometricButtonVisible = false
            ),
            pinCodeViewModel.state
        )
    }

    @Test
    fun `start auth with TIMEOUT_CHECK action and saved pin code in prefs`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_enter_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)

        advanceUntilIdle()

        assertNotNull(pinCodeViewModel.showFingerPrintEventLiveData.value)
        assertEquals(PinCodeScreenState(toolbarTitleString = titleString), pinCodeViewModel.state)
        verify(interactor).isCodeSet()
        verifyNoInteractions(progress)
    }

    @Test
    fun `start auth with TIMEOUT_CHECK action and no saved pin code`() = runTest {
        given(interactor.isCodeSet()).willReturn(false)
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)

        advanceUntilIdle()

        assertEquals(PinCodeScreenState(toolbarTitleString = titleString), pinCodeViewModel.state)
        verify(interactor).isCodeSet()
        verifyNoInteractions(progress)
    }

    @Test
    fun `pinCodeNumberClicked() changes progress and deleteBtn visibility`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)

        advanceUntilIdle()

        pinCodeViewModel.pinCodeNumberClicked("1")

        assertEquals(
            PinCodeScreenState(
                toolbarTitleString = titleString,
                checkedDotsCount = 1,
                isBackButtonVisible = true
            ),
            pinCodeViewModel.state
        )
    }

    @Test
    fun `pinCodeDeleteClicked() changes progress and deleteBtn visibility`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeDeleteClicked()
        pinCodeViewModel.pinCodeDeleteClicked()
        advanceUntilIdle()

        assertEquals(PinCodeScreenState(toolbarTitleString = titleString), pinCodeViewModel.state)
    }

    @Test
    fun `pin code overclicks`() = runTest {
        pinCodeViewModel.addresses = listOf("address")
        given(interactor.checkPin(anyString())).willReturn(true)

        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)
        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        verify(interactor).checkPin("123456")
        verify(mainRouter).popBackStack()
        verify(mainRouter).showBackupPassphrase("address")
        verifyNoInteractions(progress)
    }

    @Test
    fun `pin code entered once while creating`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_confirm_your_pin_code)).willReturn(
            titleString
        )

        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        assertEquals(PinCodeScreenState(toolbarTitleString = titleString), pinCodeViewModel.state)
    }

    @Test
    fun `pin code entered correctly second time while creating`() = runTest {
        given(interactor.savePin(anyString(), anyOrNull())).willReturn(Unit)
        given(interactor.isBiometryAvailable()).willReturn(true)

        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        verify(interactor).savePin("123456")
        verifyNoInteractions(progress)
    }

    @Test
    fun `pin code entered wrong second time while creating`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("1")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("2")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("3")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("4")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("5")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("6")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("1")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("2")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("3")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("4")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("5")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("5")
        advanceUntilIdle()

        assertEquals(
            PinCodeScreenState(
                toolbarTitleString = titleString,
                enableShakeAnimation = true,
                isBackButtonVisible = false,
                checkedDotsCount = 0
            ),
            pinCodeViewModel.state
        )
    }

    @Test
    fun `pin code check error`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)

        given(interactor.checkPin(anyString())).willReturn(false)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        assertTrue(pinCodeViewModel.state.enableShakeAnimation)

        verify(interactor).checkPin(anyString())
    }

    @Test
    fun `pin code entered correct with OPEN_PASSPHRASE action`() = runTest {
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)

        given(interactor.checkPin(anyString())).willReturn(true)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)
        verify(interactor).checkPin(anyString())
        verify(mainRouter).showBackupPassphrase("address")
    }

    @Test
    fun `a busy disk keeps asking for the stored pin and never offers a new one`() =
        runTest {
            // Update rule of 2026-11-09: a read that fails for a moment is not a missing PIN.
            given(interactor.isCodeSet())
                .willThrow(java.io.UncheckedIOException(java.io.IOException("busy")))
            given(interactor.checkPin(anyString())).willReturn(true)

            pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
            advanceUntilIdle()

            assertEquals(enterPincode, pinCodeViewModel.state.toolbarTitleString)
            repeat(6) { pinCodeViewModel.pinCodeNumberClicked("1") }
            advanceUntilIdle()

            verify(interactor).checkPin(anyString())
            verify(interactor, never()).savePin(anyString(), anyOrNull())
        }

    @Test
    fun `unusable wallet key keeps asking for the stored pin and never offers a new one`() =
        runTest {
            // The PIN is stored but cannot be decrypted right now (busy or missing Keystore key).
            given(interactor.isCodeSet())
                .willThrow(KeyMaterialUnavailableException("busy", transient = true))
            given(interactor.checkPin(anyString())).willReturn(true)

            pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
            advanceUntilIdle()

            assertEquals(enterPincode, pinCodeViewModel.state.toolbarTitleString)
            repeat(6) { pinCodeViewModel.pinCodeNumberClicked("1") }
            advanceUntilIdle()

            // The typed PIN is checked against the stored one, not saved as a new PIN.
            verify(interactor).checkPin(anyString())
            verify(interactor, never()).savePin(anyString(), anyOrNull())
        }

    // ---- a stored PIN that cannot be read (damaged data), audit item 16 ----------------------

    private var elapsedMillis = 1_000_000L
    private val phoneScreenLock = PhoneScreenLock(deviceSecure = { true }, elapsedMillis = { elapsedMillis })

    /** What the system prompt reports for the screen lock itself, and for a fingerprint or face. */
    private val SCREEN_LOCK = androidx.biometric.BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL
    private val BIOMETRIC = androidx.biometric.BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC
    private val KEYGUARD_PRE_R = ScreenLockPrompt.SCREEN_LOCK_OR_SYSTEM_BIOMETRIC_PRE_R
    private val ANDROID_10 = 29
    private val ANDROID_11 = 30

    /** The screen as the app builds it: with the phone's screen lock to ask. */
    private fun viewModelWithScreenLock() = PinCodeViewModel(
        interactor, mainInteractor, mainRouter, resourceManager, selectNodeRouter, progress,
        vibrator, biometricGate, null, phoneScreenLock,
    )

    private fun PinCodeViewModel.countScreenLockPrompts(): () -> Int {
        var shown = 0
        screenLockPromptEvent.observeForever { shown++ }
        return { shown }
    }

    private suspend fun TestScope.startWithUnreadablePin(model: PinCodeViewModel, needsScreenLock: Boolean) {
        given(interactor.isCodeSet()).willAnswer { throw WalletDecryptionException("PIN_UNREADABLE") }
        given(interactor.newPinNeedsScreenLock()).willReturn(needsScreenLock)
        model.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
    }

    private fun TestScope.typeTwice(model: PinCodeViewModel, pin: String) {
        repeat(2) {
            pin.forEach { model.pinCodeNumberClicked(it.toString()) }
            advanceUntilIdle()
        }
    }

    @Test
    fun `an unreadable stored PIN with accounts asks for the phone's screen lock before any new PIN`() =
        runTest {
            val model = viewModelWithScreenLock()
            val prompts = model.countScreenLockPrompts()

            startWithUnreadablePin(model, needsScreenLock = true)

            // The system prompt is asked for at once, with no message of the app's own over it.
            assertEquals(1, prompts())
            assertEquals(setupTitle, model.state.toolbarTitleString)
            assertNull(model.errorLiveData.value)
            assertNull(model.alertDialogLiveData.value)
            assertNull(model.errorFromResourceLiveData.value)
            // Until it is passed the keypad takes no digit and no PIN can be saved.
            typeTwice(model, "123456")
            assertEquals(0, model.state.checkedDotsCount)
            verify(interactor, never()).savePin(anyString(), anyOrNull())
            verify(interactor, never()).checkPin(anyString())
            verify(mainRouter, never()).popBackStack()
        }

    @Test
    fun `cancelling the screen lock prompt returns to it at the next touch and Back leaves the app`() =
        runTest {
            val model = viewModelWithScreenLock()
            val prompts = model.countScreenLockPrompts()
            startWithUnreadablePin(model, needsScreenLock = true)
            assertEquals(1, prompts())

            // The prompt was cancelled: nothing reaches the view model. Each touch asks again.
            model.pinCodeNumberClicked("1")
            assertEquals(2, prompts())
            model.pinCodeNumberClicked("2")
            assertEquals(3, prompts())
            assertEquals(0, model.state.checkedDotsCount)

            model.onBackPressed()
            assertNotNull(model.closeAppLiveData.value)
            verify(interactor, never()).savePin(anyString(), anyOrNull())
        }

    @Test
    fun `after the screen lock the owner's new PIN is saved with that confirmation and opens the wallet`() =
        runTest {
            val model = viewModelWithScreenLock()
            val prompts = model.countScreenLockPrompts()
            startWithUnreadablePin(model, needsScreenLock = true)
            given(interactor.isBiometryAvailable()).willReturn(false)

            model.onScreenLockConfirmed(SCREEN_LOCK, ANDROID_11)
            typeTwice(model, "123456")

            val confirmation = argumentCaptor<ScreenLockConfirmation>()
            verify(interactor).savePin(org.mockito.kotlin.eq("123456"), confirmation.capture())
            // The one the system prompt's success made, still good for the repository.
            assertTrue(phoneScreenLock.isFresh(confirmation.firstValue))
            assertEquals(1, prompts())
            verify(mainRouter).popBackStack()
        }

    @Test
    fun `a phone without a screen lock is offered the new PIN as before`() = runTest {
        val model = viewModelWithScreenLock()
        val prompts = model.countScreenLockPrompts()
        startWithUnreadablePin(model, needsScreenLock = false)
        given(interactor.isBiometryAvailable()).willReturn(false)

        assertEquals(0, prompts())
        assertEquals(setupTitle, model.state.toolbarTitleString)
        typeTwice(model, "123456")

        verify(interactor).savePin("123456", null)
        verify(mainRouter).popBackStack()
    }

    @Test
    fun `while the accounts cannot be read the stored PIN keeps being asked for`() = runTest {
        val model = viewModelWithScreenLock()
        val prompts = model.countScreenLockPrompts()
        given(interactor.isCodeSet()).willAnswer { throw WalletDecryptionException("PIN_UNREADABLE") }
        given(interactor.newPinNeedsScreenLock())
            .willThrow(java.io.UncheckedIOException(java.io.IOException("busy")))

        model.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()

        assertEquals(enterPincode, model.state.toolbarTitleString)
        assertEquals(0, prompts())
        typeTwice(model, "123456")
        verify(interactor, never()).savePin(anyString(), anyOrNull())
    }

    @Test
    fun `a new PIN the repository refuses asks for the screen lock and is chosen again after it`() =
        runTest {
            // The repository is the rule: a save it refuses (the confirmation ran out while the
            // PIN was typed) saves nothing, and the same system prompt is the way on.
            val model = viewModelWithScreenLock()
            val prompts = model.countScreenLockPrompts()
            startWithUnreadablePin(model, needsScreenLock = true)
            given(interactor.isBiometryAvailable()).willReturn(false)
            model.onScreenLockConfirmed(SCREEN_LOCK, ANDROID_11)
            var refused = true
            given(interactor.savePin(anyString(), anyOrNull()))
                .willAnswer { if (refused) throw ScreenLockConfirmationRequiredException() }

            typeTwice(model, "123456")

            assertEquals(2, prompts())
            assertEquals(setupTitle, model.state.toolbarTitleString)
            assertEquals(0, model.state.checkedDotsCount)
            verify(mainRouter, never()).popBackStack()
            assertNull(model.errorLiveData.value)
            // Not passed yet: the keypad asks again instead of taking digits.
            model.pinCodeNumberClicked("1")
            assertEquals(3, prompts())

            refused = false
            model.onScreenLockConfirmed(SCREEN_LOCK, ANDROID_11)
            typeTwice(model, "654321")

            verify(interactor).savePin(org.mockito.kotlin.eq("654321"), org.mockito.kotlin.isNotNull())
            verify(mainRouter).popBackStack()
        }

    @Test
    fun `a screen lock success nobody asked for confirms nothing`() = runTest {
        val model = viewModelWithScreenLock()
        given(interactor.isCodeSet()).willReturn(false)
        given(interactor.isBiometryAvailable()).willReturn(false)
        model.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()

        model.onScreenLockConfirmed(SCREEN_LOCK, ANDROID_11)
        typeTwice(model, "123456")

        verify(interactor).savePin("123456", null)
    }

    // Codex review 1: the screen lock is the proof, so a fingerprint or face that the system
    // prompt might accept in its place confirms nothing.
    @Test
    fun `a fingerprint or face in place of the screen lock confirms nothing`() = runTest {
        val model = viewModelWithScreenLock()
        val prompts = model.countScreenLockPrompts()
        startWithUnreadablePin(model, needsScreenLock = true)

        model.onScreenLockConfirmed(BIOMETRIC, ANDROID_11)

        // Still waiting for the screen lock: the keypad takes no digit and asks again.
        model.pinCodeNumberClicked("1")
        assertEquals(2, prompts())
        assertEquals(0, model.state.checkedDotsCount)
        typeTwice(model, "123456")
        verify(interactor, never()).savePin(anyString(), anyOrNull())
    }

    // Codex re-review 1: on Android 11 and later Keyguard's result (which may come from a
    // fingerprint) confirms nothing; only the device credential does.
    @Test
    fun `on Android 11 and later Keyguard's result confirms nothing`() = runTest {
        val model = viewModelWithScreenLock()
        val prompts = model.countScreenLockPrompts()
        startWithUnreadablePin(model, needsScreenLock = true)

        model.onScreenLockConfirmed(KEYGUARD_PRE_R, ANDROID_11)

        model.pinCodeNumberClicked("1")
        assertEquals(2, prompts())
        assertEquals(0, model.state.checkedDotsCount)
        verify(interactor, never()).savePin(anyString(), anyOrNull())
    }

    // Platform limit, kept on purpose: Android 8 to 10 have no screen-lock-only API, so
    // Keyguard's confirmation lets the owner choose the new PIN there; a BiometricPrompt
    // biometric does not.
    @Test
    fun `on Android 8 to 10 Keyguard's confirmation lets the owner choose the new PIN`() = runTest {
        val model = viewModelWithScreenLock()
        startWithUnreadablePin(model, needsScreenLock = true)
        given(interactor.isBiometryAvailable()).willReturn(false)

        model.onScreenLockConfirmed(BIOMETRIC, ANDROID_10)
        model.onScreenLockConfirmed(KEYGUARD_PRE_R, ANDROID_10)
        typeTwice(model, "123456")

        verify(interactor).savePin(org.mockito.kotlin.eq("123456"), org.mockito.kotlin.isNotNull())
    }

    // Codex review 3: while the new PIN is being written, the keypad takes nothing, so the last
    // digit cannot be removed and typed again to send a second replacement.
    @Test
    fun `the keypad takes nothing while a new PIN is being saved`() = runTest {
        val model = viewModelWithScreenLock()
        startWithUnreadablePin(model, needsScreenLock = true)
        given(interactor.isBiometryAvailable()).willReturn(false)
        model.onScreenLockConfirmed(SCREEN_LOCK, ANDROID_11)
        val writing = kotlinx.coroutines.CompletableDeferred<Unit>()
        given(interactor.savePin(anyString(), anyOrNull())).willSuspendableAnswer { writing.await() }

        typeTwice(model, "123456")
        // The save is under way and has not answered.
        verify(interactor, times(1)).savePin(anyString(), anyOrNull())
        model.pinCodeDeleteClicked()
        assertEquals(6, model.state.checkedDotsCount)
        model.pinCodeNumberClicked("6")
        model.pinCodeNumberClicked("1")
        advanceUntilIdle()
        assertEquals(6, model.state.checkedDotsCount)
        verify(interactor, times(1)).savePin(anyString(), anyOrNull())

        writing.complete(Unit)
        advanceUntilIdle()
        verify(interactor, times(1)).savePin(anyString(), anyOrNull())
        verify(mainRouter).popBackStack()
    }

    @Test
    fun `pin code entered correct with TIMEOUT_CHECK action`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)

        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)

        given(interactor.checkPin(anyString())).willReturn(true)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        delay(20L)

        verify(interactor).isCodeSet()
        verify(interactor).checkPin(anyString())
        verify(mainRouter).popBackStack()
    }

    // Offline unlock: the PIN is checked on the phone and the wallet opens while SORA2 is
    // disconnected, so Taira and offline addresses stay reachable. The optional claim check runs
    // afterwards and is never waited for (update rule of 2026-11-09; PinCodeAccountCheckTest).
    @Test
    fun `offline unlock grants access only after correct PIN`() = runTest {
        connected.value = false
        given(interactor.isCodeSet()).willReturn(true)
        given(interactor.checkPin(anyString())).willReturn(false, true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()

        "123456".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
        advanceUntilIdle()
        verify(mainRouter, never()).popBackStack()

        "123456".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
        advanceUntilIdle()
        verify(interactor, times(2)).checkPin("123456")
        verify(mainRouter).popBackStack()
        verify(interactor).needsMigration()
    }

    @Test
    fun `offline onboarding enters wallet after PIN confirmation`() = runTest {
        connected.value = false
        given(interactor.isBiometryAvailable()).willReturn(false)
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        "123456".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
        advanceUntilIdle()
        verify(mainRouter, never()).popBackStack()
        "123456".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
        advanceUntilIdle()
        verify(interactor).savePin("123456")
        verify(mainRouter).popBackStack()
    }

    @Test
    fun `pin code entered correct with CUSTOM_NODE action`() = runTest {
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.CUSTOM_NODE)

        given(interactor.checkPin(anyString())).willReturn(true)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        advanceUntilIdle()
        verify(interactor).checkPin(anyString())
        verify(selectNodeRouter).returnFromPinCodeCheck()
    }

    @Test
    fun `the PIN for a Google backup returns the confirmation to Account options`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.GOOGLE_BACKUP)
        advanceUntilIdle()
        assertEquals(false, pinCodeViewModel.state.isBiometricButtonVisible)

        given(interactor.checkPin(anyString())).willReturn(true)
        listOf("1", "2", "3", "4", "5", "6").forEach(pinCodeViewModel::pinCodeNumberClicked)
        advanceUntilIdle()

        verify(interactor).checkPin(anyString())
        verify(mainRouter).returnFromPinConfirmation(PinCodeAction.GOOGLE_BACKUP)
        verify(mainRouter, never()).popBackStack()
    }

    @Test
    fun `the PIN for a HASHI bridge signature returns the confirmation to the bridge screen`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.CONFIRM_BRIDGE)
        advanceUntilIdle()
        assertEquals(false, pinCodeViewModel.state.isBiometricButtonVisible)

        given(interactor.checkPin(anyString())).willReturn(true)
        listOf("1", "2", "3", "4", "5", "6").forEach(pinCodeViewModel::pinCodeNumberClicked)
        advanceUntilIdle()

        verify(mainRouter).returnFromPinConfirmation(PinCodeAction.CONFIRM_BRIDGE)
        verify(mainRouter, never()).popBackStack()
    }

    @Test
    fun `a wrong PIN or biometrics alone never confirm a HASHI bridge signature`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.CONFIRM_BRIDGE)
        advanceUntilIdle()
        pinCodeViewModel.onAuthenticationSucceeded()
        given(interactor.checkPin(anyString())).willReturn(false)
        listOf("1", "2", "3", "4", "5", "6").forEach(pinCodeViewModel::pinCodeNumberClicked)
        advanceUntilIdle()

        verify(mainRouter, never()).returnFromPinConfirmation(PinCodeAction.CONFIRM_BRIDGE)
    }

    @Test
    fun `a wrong PIN for a Google backup confirms nothing`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.GOOGLE_BACKUP)
        given(interactor.checkPin(anyString())).willReturn(false)
        listOf("1", "2", "3", "4", "5", "6").forEach(pinCodeViewModel::pinCodeNumberClicked)
        advanceUntilIdle()

        verify(mainRouter, never()).returnFromPinConfirmation(PinCodeAction.GOOGLE_BACKUP)
    }

    @Test
    fun `biometrics cannot confirm a Google backup`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.GOOGLE_BACKUP)
        advanceUntilIdle()
        pinCodeViewModel.onAuthenticationSucceeded()
        advanceUntilIdle()

        verify(mainRouter, never()).returnFromPinConfirmation(PinCodeAction.GOOGLE_BACKUP)
    }

    @Test
    fun `pin code entered correct with SELECT_NODE action`() = runTest {
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.SELECT_NODE)

        given(interactor.checkPin(anyString())).willReturn(true)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        pinCodeViewModel.pinCodeNumberClicked("5")
        pinCodeViewModel.pinCodeNumberClicked("6")

        advanceUntilIdle()
        verify(interactor).checkPin(anyString())
        verify(selectNodeRouter).returnFromPinCodeCheck()
    }

    @Test
    fun `back pressed closing the app on CREATE_PIN_CODE action`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        pinCodeViewModel.onBackPressed()

        pinCodeViewModel.closeAppLiveData.observeForever {
            assertNotNull(it)
        }
        assertNotNull(pinCodeViewModel.closeAppLiveData.value)
    }

    @Test
    fun `back pressed closing the app on TIMEOUT_CHECK action`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)

        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        pinCodeViewModel.onBackPressed()

        pinCodeViewModel.closeAppLiveData.observeForever {
            assertNotNull(it)
        }
        assertNotNull(pinCodeViewModel.closeAppLiveData.value)
    }

    @Test
    fun `back pressed hiding pin code view on OPEN_PASSPHRASE action`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)
        advanceUntilIdle()
        pinCodeViewModel.onBackPressed()
    }

    @Test
    fun `back pressed leads to reset pin view on CREATE_PIN_CODE action`() = runTest {
        val titleString = "Set pincode"
        given(resourceManager.getString(R.string.pincode_set_your_pin_code)).willReturn(titleString)

        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)

        pinCodeViewModel.pinCodeNumberClicked("1")
        pinCodeViewModel.pinCodeNumberClicked("2")
        pinCodeViewModel.pinCodeNumberClicked("3")
        pinCodeViewModel.pinCodeNumberClicked("4")
        advanceUntilIdle()
        pinCodeViewModel.onBackPressed()
        advanceUntilIdle()

        assertEquals(
            PinCodeScreenState(toolbarTitleString = titleString, checkedDotsCount = 4),
            pinCodeViewModel.state
        )
    }

    @Test
    fun `onResume() starts fingerprint scanner on OPEN_PASSPHRASE action`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        pinCodeViewModel.onResume()

        pinCodeViewModel.startFingerprintScannerEventLiveData.observeForever {
            assertNotNull(it)
        }
    }

    @Test
    fun `onResume() starts fingerprint scanner on TIMEOUT_CHECK action`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)

        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        pinCodeViewModel.onResume()

        pinCodeViewModel.startFingerprintScannerEventLiveData.observeForever {
            assertNotNull(it)
        }
    }

    @Test
    fun `fingerprint success cannot open passphrase screen`() =
        runTest {
            pinCodeViewModel.addresses = listOf("address")

            pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)
            advanceUntilIdle()
            pinCodeViewModel.onAuthenticationSucceeded()
            advanceUntilIdle()
            verify(mainRouter, never()).showBackupPassphrase("address")
        }

    @Test
    fun `biometric unlock requires a verified cryptographic operation`() =
        runTest {
            given(interactor.isCodeSet()).willReturn(true)
            pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
            advanceUntilIdle()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            given(biometricGate.isAvailable()).willReturn(true)
            given(biometricGate.prepare()).willReturn(cipher)
            given(biometricGate.consume(cipher)).willReturn(true)
            assertEquals(cipher, pinCodeViewModel.prepareBiometricUnlock())
            pinCodeViewModel.onAuthenticationSucceeded(cipher)
            advanceUntilIdle()
            verify(mainRouter).popBackStack()
            verify(interactor, never()).resetTriesUsed()
            verify(interactor, never()).resetTimerStartedTimestamp()
        }

    @Test
    fun `a biometric failure never starts a missing PIN timer from a stale count`() = runTest {
        // Another confirmation can clear the lock between the count and timestamp reads.
        given(interactor.retrieveTriesUsed()).willReturn(3)
        given(interactor.retrieveTimerStartedTimestamp()).willReturn(0L)

        pinCodeViewModel.onAuthenticationFailed()
        advanceUntilIdle()

        verify(interactor, never()).saveTimerStartedTimestamp(org.mockito.ArgumentMatchers.anyLong())
        verify(biometricGate, never()).cancel()
    }

    @Test
    fun `typed PIN with CUSTOM_NODE action returns to node details`() =
        runTest {
            pinCodeViewModel.startAuth(PinCodeAction.CUSTOM_NODE)
            advanceUntilIdle()
            enterCorrectPin()
            advanceUntilIdle()
            verify(selectNodeRouter).returnFromPinCodeCheck()
        }

    @Test
    fun `typed PIN with SELECT_NODE action returns to node details`() =
        runTest {
            pinCodeViewModel.startAuth(PinCodeAction.SELECT_NODE)
            advanceUntilIdle()
            enterCorrectPin()
            advanceUntilIdle()
            verify(selectNodeRouter).returnFromPinCodeCheck()
        }

//    @Test
//    fun `onAuthFailed() set fingerPrintAutFailedLiveData value`() = runTest {
//        pinCodeViewModel.onAuthenticationFailed()
//        advanceUntilIdle()
//        pinCodeViewModel.fingerPrintAutFailedLiveData.observeForever {
//            assertNotNull(it)
//        }
//    }
//
//    @Test
//    fun `onAuthenticationError() set fingerPrintErrorLiveData value`() {
//        val message = "test message"
//        pinCodeViewModel.onAuthenticationError(message)
//
//        pinCodeViewModel.fingerPrintAutFailedLiveData.observeForever {
//            assertEquals(message, it)
//        }
//    }

    // ---- "Forget account": the backup is shown before anything is removed ------------------

    private val phrase = listOf(
        "alpha", "bravo", "charlie", "delta", "echo", "foxtrot",
        "golf", "hotel", "india", "juliet", "kilo", "lima",
    )

    private fun briefing(
        removesEverything: Boolean = false,
        phraseWords: List<String> = phrase,
        seedHex: String = "",
        canExportJson: Boolean = true,
        retainedKeySets: Int = 0,
        restorableKeySets: Int = 0,
    ) = WalletRemovalBriefing(
        accounts = listOf(
            WalletRemovalBriefing.Account(
                address = "address",
                name = "Wallet",
                phraseWords = phraseWords,
                seedHex = seedHex,
                canExportJson = canExportJson,
            ),
        ),
        removesEverything = removesEverything,
        retainedKeySets = retainedKeySets,
        restorableKeySets = restorableKeySets,
    )

    private suspend fun TestScope.openRemovalScreen(briefing: WalletRemovalBriefing) {
        given(interactor.walletRemovalBriefing(listOf("address"))).willReturn(briefing)
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.LOGOUT)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
    }

    private fun acknowledgeWrittenDown() {
        pinCodeViewModel.onRemovalRevealed()
        pinCodeViewModel.onRemovalWrittenDown(true)
    }

    @Test
    fun `after the PIN the matching recovery phrase is shown and nothing is removed yet`() = runTest {
        openRemovalScreen(briefing())

        val removal = requireNotNull(pinCodeViewModel.removal)
        assertEquals(phrase, removal.accounts.single().phraseWords)
        assertTrue(removal.showsBackup)
        assertFalse(removal.revealed)
        assertFalse(removal.canRemove)
        verify(interactor, never()).createWalletDeletionPreview(anyOrNull())
    }

    @Test
    fun `nothing is removed until the phrase was shown and written down`() = runTest {
        openRemovalScreen(briefing())

        // Ticking before the phrase was shown does not count.
        pinCodeViewModel.onRemovalWrittenDown(true)
        assertFalse(requireNotNull(pinCodeViewModel.removal).writtenDown)
        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()
        verify(interactor, never()).createWalletDeletionPreview(anyOrNull())

        pinCodeViewModel.onRemovalRevealed()
        assertFalse(requireNotNull(pinCodeViewModel.removal).canRemove)
        pinCodeViewModel.onRemovalWrittenDown(true)
        assertTrue(requireNotNull(pinCodeViewModel.removal).canRemove)
    }

    @Test
    fun `removing the only account removes everything and restarts the app`() = runTest {
        val preview = deletionPreview(WalletDeletionScope.ALL)
        given(interactor.createWalletDeletionPreview(listOf("address"))).willReturn(preview)
        given(interactor.confirmAndExecuteWalletDeletion(preview)).willReturn(
            WalletDeletionResult(WalletDeletionScope.ALL, "")
        )
        openRemovalScreen(briefing(removesEverything = true, retainedKeySets = 2))
        assertTrue(requireNotNull(pinCodeViewModel.removal).removesEverything)
        assertEquals(2, requireNotNull(pinCodeViewModel.removal).retainedKeySets)

        acknowledgeWrittenDown()
        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()

        verify(interactor).confirmAndExecuteWalletDeletion(preview)
        assertEquals(Unit, pinCodeViewModel.resetApplicationEvent.value)
        assertNull(pinCodeViewModel.switchAccountEvent.value)
        verify(progress).showProgress()
        verify(progress).hideProgress()
    }

    @Test
    fun `removing one of several accounts switches to another account`() = runTest {
        val preview = deletionPreview(WalletDeletionScope.SINGLE)
        given(interactor.createWalletDeletionPreview(listOf("address"))).willReturn(preview)
        given(interactor.confirmAndExecuteWalletDeletion(preview)).willReturn(
            WalletDeletionResult(WalletDeletionScope.SINGLE, "address2")
        )
        openRemovalScreen(briefing())

        acknowledgeWrittenDown()
        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()

        verify(interactor).confirmAndExecuteWalletDeletion(preview)
        assertEquals(Unit, pinCodeViewModel.switchAccountEvent.value)
        assertNull(pinCodeViewModel.resetApplicationEvent.value)
    }

    @Test
    fun `a raw seed is shown when no recovery phrase matches the account`() = runTest {
        openRemovalScreen(briefing(phraseWords = emptyList(), seedHex = "ab".repeat(32)))

        val account = requireNotNull(pinCodeViewModel.removal).accounts.single()
        assertTrue(account.phraseWords.isEmpty())
        assertEquals("0x" + "ab".repeat(32), account.seed)
        assertTrue(requireNotNull(pinCodeViewModel.removal).showsBackup)
    }

    @Test
    fun `an account without a matching backup says so, offers the JSON export and asks for its own acknowledgement`() =
        runTest {
            openRemovalScreen(briefing(phraseWords = emptyList(), canExportJson = true))

            val removal = requireNotNull(pinCodeViewModel.removal)
            assertFalse(removal.showsBackup)
            assertTrue(removal.hasAccountWithoutBackup)
            assertFalse(removal.canRemove)

            pinCodeViewModel.onRemovalExportJson()
            verify(mainRouter).showBackupJson(listOf("address"))

            // "I have written it down" is not what is asked for here.
            pinCodeViewModel.onRemovalWrittenDown(true)
            assertFalse(requireNotNull(pinCodeViewModel.removal).canRemove)
            pinCodeViewModel.onRemovalUnderstoodNoBackup(true)
            assertTrue(requireNotNull(pinCodeViewModel.removal).canRemove)
        }

    @Test
    fun `a read-only account without a backup is not offered an export that cannot be made`() = runTest {
        openRemovalScreen(briefing(phraseWords = emptyList(), canExportJson = false))

        pinCodeViewModel.onRemovalExportJson()

        verify(mainRouter, never()).showBackupJson(anyOrNull())
        assertFalse(requireNotNull(pinCodeViewModel.removal).accounts.single().canExportJson)
    }

    @Test
    fun `cancelling removes nothing and leaves the screen`() = runTest {
        openRemovalScreen(briefing())

        pinCodeViewModel.onBackPressed()

        assertNull(pinCodeViewModel.removal)
        verify(mainRouter).popBackStack()
        verify(interactor, never()).createWalletDeletionPreview(anyOrNull())
    }

    @Test
    fun `the PIN is asked for once - returning to the removal screen starts no new authentication`() =
        runTest {
            openRemovalScreen(briefing())
            pinCodeViewModel.onRemovalRevealed()
            val before = pinCodeViewModel.startFingerprintScannerEventLiveData.value

            pinCodeViewModel.onResume()
            advanceUntilIdle()

            assertEquals(before, pinCodeViewModel.startFingerprintScannerEventLiveData.value)
            // The screen is as the person left it, and the briefing was read once.
            assertTrue(requireNotNull(pinCodeViewModel.removal).revealed)
            verify(interactor, times(1)).walletRemovalBriefing(listOf("address"))
        }

    @Test
    fun `found wallets the PIN can still restore need their own acknowledgement`() = runTest {
        // Removing the only account removes the PIN: the two found wallets it can restore
        // today would need their own recovery phrases afterwards.
        openRemovalScreen(briefing(removesEverything = true, retainedKeySets = 3, restorableKeySets = 2))
        val removal = requireNotNull(pinCodeViewModel.removal)
        assertEquals(2, removal.restorableKeySets)
        assertTrue(removal.strandsFoundWallets)

        acknowledgeWrittenDown()
        assertFalse(requireNotNull(pinCodeViewModel.removal).canRemove)
        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()
        verify(interactor, never()).createWalletDeletionPreview(anyOrNull())

        pinCodeViewModel.onRemovalUnderstoodFoundWallets(true)
        assertTrue(requireNotNull(pinCodeViewModel.removal).canRemove)
    }

    @Test
    fun `one of several accounts never asks about found wallets`() = runTest {
        // The PIN stays, so "Wallets found on this phone" keeps working.
        openRemovalScreen(briefing(removesEverything = false, restorableKeySets = 2))
        assertFalse(requireNotNull(pinCodeViewModel.removal).strandsFoundWallets)

        acknowledgeWrittenDown()
        assertTrue(requireNotNull(pinCodeViewModel.removal).canRemove)
    }

    @Test
    fun `leaving the removal screen veils the phrase and keeps what was acknowledged`() = runTest {
        openRemovalScreen(briefing())
        acknowledgeWrittenDown()
        assertTrue(requireNotNull(pinCodeViewModel.removal).revealed)

        // Another app, the recents screen or the JSON export came in front.
        pinCodeViewModel.onRemovalHidden()

        val hidden = requireNotNull(pinCodeViewModel.removal)
        assertFalse(hidden.revealed)
        // It was shown and ticked: that stays, and Remove needs no second reveal.
        assertTrue(hidden.writtenDown)
        assertTrue(hidden.canRemove)
    }

    @Test
    fun `coming back from the JSON export keeps the removal screen and asks for nothing`() = runTest {
        openRemovalScreen(briefing(phraseWords = emptyList()))
        pinCodeViewModel.onRemovalUnderstoodNoBackup(true)
        pinCodeViewModel.onRemovalExportJson()
        verify(mainRouter).showBackupJson(listOf("address"))

        // Back on the export returns to this destination, whose view is created again.
        pinCodeViewModel.startAuth(PinCodeAction.LOGOUT)
        pinCodeViewModel.onResume()
        advanceUntilIdle()

        val removal = requireNotNull(pinCodeViewModel.removal)
        assertTrue(removal.understoodNoBackup)
        assertTrue(removal.canRemove)
        verify(interactor, times(1)).walletRemovalBriefing(listOf("address"))
    }

    @Test
    fun `an unfinished transaction is said right after the PIN, before any phrase is shown`() = runTest {
        given(interactor.walletRemovalBriefing(listOf("address")))
            .willThrow(IllegalStateException("WALLET_DELETION_PENDING_TRANSACTIONS"))
        given(resourceManager.getString(R.string.account_removal_not_removed_title))
            .willReturn("Not removed")
        given(resourceManager.getString(R.string.account_removal_pending_transactions))
            .willReturn("Wait for the transaction")
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.LOGOUT)
        advanceUntilIdle()

        enterCorrectPin()
        advanceUntilIdle()

        // No removal screen, so no phrase to reveal and write down for a removal that
        // cannot happen yet; the text says what has to happen first.
        assertNull(pinCodeViewModel.removal)
        assertEquals(
            "Not removed" to "Wait for the transaction",
            pinCodeViewModel.alertDialogLiveData.value,
        )
        assertNull(pinCodeViewModel.errorFromResourceLiveData.value)
        verify(mainRouter, never()).popBackStack()
    }

    @Test
    fun `read-only mode of the whole app is said right after the PIN`() = runTest {
        given(interactor.walletRemovalBriefing(listOf("address")))
            .willThrow(IllegalStateException("WALLET_RECOVERY_READ_ONLY"))
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.LOGOUT)
        advanceUntilIdle()

        enterCorrectPin()
        advanceUntilIdle()

        assertNull(pinCodeViewModel.removal)
        assertEquals(
            R.string.safe_mode_read_only_title to R.string.safe_mode_read_only_body,
            pinCodeViewModel.errorFromResourceLiveData.value,
        )
    }

    @Test
    fun `a transaction that started while the screen was open is named at the last step too`() = runTest {
        given(interactor.createWalletDeletionPreview(listOf("address")))
            .willThrow(IllegalStateException("WALLET_DELETION_PENDING_TRANSACTIONS"))
        given(interactor.walletDeletionFailureCode()).willReturn(null)
        given(interactor.areListed(listOf("address"))).willReturn(true)
        given(resourceManager.getString(R.string.account_removal_not_removed_title))
            .willReturn("Not removed")
        given(resourceManager.getString(R.string.account_removal_pending_transactions))
            .willReturn("Wait for the transaction")
        openRemovalScreen(briefing())
        acknowledgeWrittenDown()

        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()

        assertEquals(
            "Not removed" to "Wait for the transaction",
            pinCodeViewModel.alertDialogLiveData.value,
        )
        assertFalse(requireNotNull(pinCodeViewModel.removal).working)
        verify(interactor, never()).confirmAndExecuteWalletDeletion(anyOrNull())
    }

    @Test
    fun `a check that does not pass keeps the screen and says that nothing was removed`() = runTest {
        given(interactor.createWalletDeletionPreview(listOf("address")))
            .willThrow(IllegalStateException("WALLET_DELETION_SELECTION_INVALID"))
        given(interactor.walletDeletionFailureCode()).willReturn(null)
        given(interactor.areListed(listOf("address"))).willReturn(true)
        given(resourceManager.getString(R.string.account_removal_not_removed_title))
            .willReturn("Not removed")
        given(resourceManager.getString(R.string.account_removal_not_removed))
            .willReturn("Nothing was removed (%1\$s)")
        openRemovalScreen(briefing())
        acknowledgeWrittenDown()

        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()

        assertEquals(
            "Not removed" to "Nothing was removed (WALLET_DELETION_SELECTION_INVALID)",
            pinCodeViewModel.alertDialogLiveData.value,
        )
        val removal = requireNotNull(pinCodeViewModel.removal)
        assertFalse(removal.working)
        assertTrue(removal.canRemove)
        assertNull(pinCodeViewModel.resetApplicationEvent.value)
        verify(interactor, never()).confirmAndExecuteWalletDeletion(anyOrNull())
        verify(progress).hideProgress()
    }

    @Test
    fun `journaled deletion failure hides progress and restarts into recovery`() = runTest {
        val preview = deletionPreview(WalletDeletionScope.SINGLE)
        given(interactor.createWalletDeletionPreview(listOf("address"))).willReturn(preview)
        given(interactor.confirmAndExecuteWalletDeletion(preview))
            .willThrow(IllegalStateException("WALLET_DELETION_PREFERENCES_CHANGED"))
        given(interactor.walletDeletionFailureCode())
            .willReturn("WALLET_DELETION_PREFERENCES_CHANGED")
        openRemovalScreen(briefing())
        acknowledgeWrittenDown()

        pinCodeViewModel.onRemovalConfirmed()
        advanceUntilIdle()

        verify(progress).showProgress()
        verify(progress).hideProgress()
        assertEquals(
            "WALLET_DELETION_PREFERENCES_CHANGED",
            pinCodeViewModel.errorLiveData.value,
        )
        assertEquals(Unit, pinCodeViewModel.resetApplicationEvent.value)
    }

    @Test
    fun `a removal that failed after the accounts were removed restarts instead of claiming nothing happened`() =
        runTest {
            val preview = deletionPreview(WalletDeletionScope.SINGLE)
            given(interactor.createWalletDeletionPreview(listOf("address"))).willReturn(preview)
            given(interactor.confirmAndExecuteWalletDeletion(preview))
                .willThrow(IllegalStateException("disk I/O error"))
            given(interactor.walletDeletionFailureCode()).willReturn(null)
            given(interactor.areListed(listOf("address"))).willReturn(false)
            openRemovalScreen(briefing())
            acknowledgeWrittenDown()

            pinCodeViewModel.onRemovalConfirmed()
            advanceUntilIdle()

            assertEquals(Unit, pinCodeViewModel.resetApplicationEvent.value)
            assertNull(pinCodeViewModel.alertDialogLiveData.value)
            assertNull(pinCodeViewModel.removal)
        }

    @Test
    fun `accounts that changed while the screen was open are described again and nothing is removed`() =
        runTest {
            // The screen described the removal of one of several accounts; by now it is the last.
            val preview = deletionPreview(WalletDeletionScope.ALL)
            given(interactor.createWalletDeletionPreview(listOf("address"))).willReturn(preview)
            openRemovalScreen(briefing(removesEverything = false))
            acknowledgeWrittenDown()

            pinCodeViewModel.onRemovalConfirmed()
            advanceUntilIdle()

            verify(interactor, never()).confirmAndExecuteWalletDeletion(anyOrNull())
            verify(interactor, times(2)).walletRemovalBriefing(listOf("address"))
            val removal = requireNotNull(pinCodeViewModel.removal)
            assertFalse(removal.revealed)
            assertFalse(removal.canRemove)
        }

    @Test
    fun `when the backup cannot be read nothing is removed and the message stays on the screen`() = runTest {
        given(interactor.walletRemovalBriefing(listOf("address")))
            .willThrow(IllegalStateException("KEYSTORE_BUSY"))
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.LOGOUT)
        advanceUntilIdle()

        enterCorrectPin()
        advanceUntilIdle()

        assertNull(pinCodeViewModel.removal)
        assertEquals(
            R.string.failure_generic_title to R.string.failure_generic_message,
            pinCodeViewModel.errorFromResourceLiveData.value,
        )
        // Leaving the screen at once would take the message with it.
        verify(mainRouter, never()).popBackStack()
        verify(interactor, never()).createWalletDeletionPreview(anyOrNull())
    }

    private fun deletionPreview(scope: WalletDeletionScope): WalletDeletionPreview =
        WalletDeletionPreview(
            previewId = "preview",
            scope = scope,
            targets = listOf(WalletDeletionTarget("address", "Wallet")),
            selectedBefore = "address",
            selectedAfter = if (scope == WalletDeletionScope.ALL) "" else "address2",
            snapshotHash = "0".repeat(64),
            beforePreferencesHash = "1".repeat(64),
            afterPreferencesHash = "2".repeat(64),
            removeLegacyUnsuffixed = false,
            expiresAtElapsedRealtime = Long.MAX_VALUE,
        )

    @Test fun `six digit PIN change authenticates old PIN before confirming and saving the new PIN`() = runTest {
        given(interactor.isPincodeUpdateNeeded()).willReturn(false)
        given(interactor.checkPin("123456")).willReturn(true)
        given(resourceManager.getString(R.string.pincode_enter_current_pin_code)).willReturn("Current PIN")
        given(resourceManager.getString(R.string.pincode_enter_new_pin_code)).willReturn("New PIN")
        given(resourceManager.getString(R.string.pincode_confirm_new_pin_code)).willReturn("Confirm new PIN")
        pinCodeViewModel.startAuth(PinCodeAction.CHANGE_PIN_CODE)
        advanceUntilIdle()
        assertEquals("Current PIN", pinCodeViewModel.state.toolbarTitleString)
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        assertEquals("New PIN", pinCodeViewModel.state.toolbarTitleString)
        assertEquals(false, pinCodeViewModel.showFingerPrintEventLiveData.value)
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()
        assertEquals("Confirm new PIN", pinCodeViewModel.state.toolbarTitleString)
        verify(interactor, never()).savePin(anyString(), anyOrNull())
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()
        verify(interactor).savePin("654321")
        verify(mainRouter).popBackStack()
        assertNotNull(pinCodeViewModel.pincodeChangedEvent.value)
    }

    // An update never stops the owner (rule of 2026-11-09): a 4-digit PIN that SORA 2.x made
    // unlocks as it is, with no explanation and no new PIN to make.
    @Test fun `a 4-digit PIN from SORA 2_x unlocks at startup with its 4 digits and nothing else`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        given(interactor.isPincodeUpdateNeeded()).willReturn(true)
        given(interactor.checkPin("1234")).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        assertEquals(4, pinCodeViewModel.state.maxDotsCount)
        "1234".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
        advanceUntilIdle()
        verify(interactor).checkPin("1234")
        verify(mainRouter).popBackStack()
        assertFalse(pinCodeViewModel.state.isLengthInfoAlertVisible)
        verify(interactor, never()).savePin(anyString(), anyOrNull())
        assertNull(pinCodeViewModel.closeAppLiveData.value)
    }

    @Test fun `every PIN check takes the stored PIN's length and a new PIN always has 6 digits`() = runTest {
        given(interactor.isPincodeUpdateNeeded()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_PASSPHRASE)
        advanceUntilIdle()
        assertEquals(4, pinCodeViewModel.state.maxDotsCount)
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        assertEquals(6, pinCodeViewModel.state.maxDotsCount)
    }

    @Test fun `changing a 4-digit PIN in Settings explains the new length and can be cancelled`() = runTest {
        given(interactor.isPincodeUpdateNeeded()).willReturn(true)
        given(interactor.checkPin("1234")).willReturn(true)
        given(resourceManager.getString(R.string.pincode_enter_current_pin_code)).willReturn("Current PIN")
        given(resourceManager.getString(R.string.pincode_enter_new_pin_code)).willReturn("New PIN")
        pinCodeViewModel.startAuth(PinCodeAction.CHANGE_PIN_CODE)
        advanceUntilIdle()
        assertEquals(4, pinCodeViewModel.state.maxDotsCount)
        pinCodeViewModel.pinCodeNumberClicked("1234")
        advanceUntilIdle()
        assertEquals(6, pinCodeViewModel.state.maxDotsCount)
        assertTrue(pinCodeViewModel.state.isLengthInfoAlertVisible)
        pinCodeViewModel.setNewLengthPinCodeClicked()
        assertFalse(pinCodeViewModel.state.isLengthInfoAlertVisible)
        pinCodeViewModel.onBackPressed()
        verify(mainRouter).popBackStack()
        assertNull(pinCodeViewModel.closeAppLiveData.value)
        verify(interactor, never()).savePin(anyString(), anyOrNull())
    }

    @Test fun `optional PIN change can be canceled after authenticating the old PIN`() = runTest {
        given(interactor.isPincodeUpdateNeeded()).willReturn(false)
        given(resourceManager.getString(R.string.pincode_enter_current_pin_code)).willReturn("Current PIN")
        given(resourceManager.getString(R.string.pincode_enter_new_pin_code)).willReturn("New PIN")
        pinCodeViewModel.startAuth(PinCodeAction.CHANGE_PIN_CODE)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        pinCodeViewModel.onBackPressed()
        verify(mainRouter).popBackStack()
        verify(interactor, never()).savePin(anyString(), anyOrNull())
    }

    @Test fun `JSON export receives all authorized addresses after authentication`() = runTest {
        pinCodeViewModel.addresses = listOf("first", "second")
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_JSON)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        verify(mainRouter).showBackupJson(listOf("first", "second"))
        verify(mainRouter).popBackStack()
    }

    @Test fun `seed export receives the selected address after authentication`() = runTest {
        pinCodeViewModel.addresses = listOf("first", "second")
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_SEED)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        verify(mainRouter).showBackupSeed("first")
        verify(mainRouter).popBackStack()
    }

    @Test fun `an offline unlock opens the wallet and reads no claim state first`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        connected.value = false
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        verify(mainRouter).popBackStack()
        verify(mainRouter, never()).showClaim()
    }

    @Test fun `migration check failure leaves optional claim for next unlock and opens wallet`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        given(interactor.needsMigration()).willThrow(IllegalStateException("claim lookup failed"))
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        verify(mainRouter).popBackStack()
        verify(mainRouter, never()).showClaim()
    }

    @Test fun `a claim known on this phone is never put in front of the wallet after the PIN`() = runTest {
        // Audit item 14, finished: the claim is an entry on the wallet home (CardsHubViewModel
        // claimPending), so the unlock opens the wallet and nothing else, whatever is pending.
        given(interactor.isCodeSet()).willReturn(true)
        given(interactor.needsMigration()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        pinCodeViewModel.onResume()
        advanceUntilIdle()
        verify(mainRouter, times(1)).popBackStack()
        verify(mainRouter, never()).showClaim()
    }

    @Test fun `a claim the network finds after the PIN never diverts the wallet that opened`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        given(interactor.needsMigration()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
        verify(mainRouter).popBackStack()
        verify(mainRouter, never()).showClaim()
        verify(interactor).needsMigration()
    }

    @Test fun `accepting biometric setup persists consent and proceeds`() = runTest {
        given(interactor.isBiometryAvailable()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.CREATE_PIN_CODE)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        pinCodeViewModel.biometryDialogYesClicked()
        advanceUntilIdle()
        verify(interactor).setBiometryEnabled(true)
        verify(mainRouter).popBackStack()
    }

    @Test fun `authentication errors and canceled prompts reach their dedicated UI events`() {
        pinCodeViewModel.onAuthenticationError("Use your PIN")
        assertEquals("Use your PIN", pinCodeViewModel.fingerPrintErrorLiveData.value)
        pinCodeViewModel.canceledFromPrompt()
        assertNotNull(pinCodeViewModel.fingerPrintCanceledFromPromptEvent.value)
        pinCodeViewModel.changeFingerPrintButtonVisibility(false)
        assertFalse(pinCodeViewModel.state.isBiometricButtonVisible)
        pinCodeViewModel.changeFingerPrintButtonVisibility(true)
        assertFalse(pinCodeViewModel.state.isBiometricButtonVisible)
        pinCodeViewModel.popBackToAccountList()
        verify(mainRouter).popBackStackToAccountList()
    }

    @Test fun `failed PIN check clears typed digits and shake animation can be acknowledged`() = runTest {
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_JSON)
        advanceUntilIdle()
        given(interactor.checkPin("123456")).willThrow(IllegalStateException("keystore busy"))
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        assertEquals(0, pinCodeViewModel.state.checkedDotsCount)
        assertFalse(pinCodeViewModel.state.isBackButtonVisible)
        assertNotNull(pinCodeViewModel.errorFromResourceLiveData.value)
        pinCodeViewModel.onWrongPinAnimationEnd()
        assertFalse(pinCodeViewModel.state.enableShakeAnimation)
    }

    private suspend fun enterCorrectPin() {
        given(interactor.checkPin("123456")).willReturn(true)
        "123456".forEach { pinCodeViewModel.pinCodeNumberClicked(it.toString()) }
    }

    @Test fun `every sensitive route rejects biometric proof and never starts a scanner`() = runTest {
        org.mockito.Mockito.lenient().`when`(biometricGate.isAvailable()).thenReturn(true)
        given(resourceManager.getString(R.string.pincode_enter_current_pin_code)).willReturn("Current PIN")
        given(interactor.isPincodeUpdateNeeded()).willReturn(false)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        pinCodeViewModel.addresses = listOf("address")
        PinCodeAction.values().filter { it != PinCodeAction.TIMEOUT_CHECK }.forEach { action ->
            pinCodeViewModel.startAuth(action)
            advanceUntilIdle()
            pinCodeViewModel.onResume()
            pinCodeViewModel.changeFingerPrintButtonVisibility(true)
            assertFalse(pinCodeViewModel.state.isBiometricButtonVisible)
            assertNull(pinCodeViewModel.prepareBiometricUnlock())
            pinCodeViewModel.onAuthenticationSucceeded(cipher)
            advanceUntilIdle()
        }
        verifyNoInteractions(mainRouter, selectNodeRouter)
        verify(interactor, never()).walletRemovalBriefing(anyOrNull())
        verify(biometricGate, never()).consume(anyOrNull())
    }

    @Test fun `a success callback without a verified operation never unlocks`() = runTest {
        given(interactor.isCodeSet()).willReturn(true)
        given(biometricGate.isAvailable()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        pinCodeViewModel.onAuthenticationSucceeded()
        pinCodeViewModel.onAuthenticationSucceeded(Cipher.getInstance("AES/GCM/NoPadding"))
        advanceUntilIdle()
        verifyNoInteractions(mainRouter)
    }

    @Test fun `only a correct typed PIN approves a first enrollment`() = runTest {
        given(interactor.checkPin("654321")).willReturn(false)
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_JSON)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()
        verify(biometricGate, never()).approveFirstEnrollmentAfterPin()
        enterCorrectPin()
        advanceUntilIdle()
        verify(biometricGate).approveFirstEnrollmentAfterPin()
        verify(biometricGate, never()).approveEnrollmentAfterPin()
    }

    @Test fun `changed biometrics never stop the unlock and the typed PIN approves nothing`() = runTest {
        // Before the update rule (2026-11-09) this waited for a Keep or Turn off answer.
        org.mockito.Mockito.lenient().`when`(biometricGate.enrollmentChanged()).thenReturn(true)
        org.mockito.Mockito.lenient().`when`(interactor.isBiometryEnabled()).thenReturn(true)
        org.mockito.Mockito.lenient().`when`(interactor.isBiometryAvailable()).thenReturn(true)
        given(interactor.isCodeSet()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()

        assertEquals(false, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(mainRouter).popBackStack()
        // Only an enrollment never approved here is approved by the PIN (the gate leaves a
        // changed approval as it is); the changed one waits for the owner in Settings.
        verify(biometricGate).approveFirstEnrollmentAfterPin()
        verify(biometricGate, never()).approveEnrollmentAfterPin()
        verify(interactor, never()).setBiometryEnabled(org.mockito.kotlin.any())
    }

    @Test fun `changed biometrics never stop a confirmation either`() = runTest {
        org.mockito.Mockito.lenient().`when`(biometricGate.enrollmentChanged()).thenReturn(true)
        org.mockito.Mockito.lenient().`when`(interactor.isBiometryEnabled()).thenReturn(true)
        org.mockito.Mockito.lenient().`when`(interactor.isBiometryAvailable()).thenReturn(true)
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_JSON)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()

        assertEquals(false, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(mainRouter).showBackupJson(listOf("address"))
        verify(biometricGate, never()).approveEnrollmentAfterPin()
    }

    private suspend fun TestScope.approveBiometricsInSettings(changed: Boolean) {
        given(biometricGate.enrollmentChanged()).willReturn(changed)
        pinCodeViewModel.startAuth(PinCodeAction.APPROVE_BIOMETRICS)
        advanceUntilIdle()
        enterCorrectPin()
        advanceUntilIdle()
    }

    @Test fun `turning biometrics on in Settings asks about a changed enrollment after the PIN`() = runTest {
        approveBiometricsInSettings(changed = true)

        assertEquals(true, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(biometricGate, never()).approveEnrollmentAfterPin()
        verify(interactor, never()).setBiometryEnabled(org.mockito.kotlin.any())
        verify(mainRouter, never()).popBackStack()
    }

    @Test fun `keeping changed biometrics in Settings approves and turns them on`() = runTest {
        approveBiometricsInSettings(changed = true)

        pinCodeViewModel.onEnrollmentChangeKept()
        advanceUntilIdle()

        assertEquals(false, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(biometricGate).approveEnrollmentAfterPin()
        verify(interactor).setBiometryEnabled(true)
        verify(mainRouter).popBackStack()
    }

    @Test fun `refusing changed biometrics in Settings keeps them off without approving`() = runTest {
        approveBiometricsInSettings(changed = true)

        pinCodeViewModel.onEnrollmentChangeRefused()
        advanceUntilIdle()

        assertEquals(false, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(interactor).setBiometryEnabled(false)
        verify(biometricGate, never()).approveEnrollmentAfterPin()
        verify(mainRouter).popBackStack()
    }

    @Test fun `biometrics never approved here are approved by the PIN in Settings`() = runTest {
        approveBiometricsInSettings(changed = false)

        assertEquals(false, pinCodeViewModel.enrollmentChangeQuestion.value)
        verify(biometricGate).approveEnrollmentAfterPin()
        verify(interactor).setBiometryEnabled(true)
        verify(mainRouter).popBackStack()
    }

    @Test fun `a wrong PIN in Settings approves nothing`() = runTest {
        given(interactor.checkPin("654321")).willReturn(false)
        pinCodeViewModel.startAuth(PinCodeAction.APPROVE_BIOMETRICS)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()

        verify(biometricGate, never()).approveEnrollmentAfterPin()
        verify(interactor, never()).setBiometryEnabled(org.mockito.kotlin.any())
        verify(mainRouter, never()).popBackStack()
    }

    @Test fun `an answer nobody was asked for does nothing`() = runTest {
        pinCodeViewModel.addresses = listOf("address")
        pinCodeViewModel.startAuth(PinCodeAction.OPEN_JSON)
        advanceUntilIdle()

        pinCodeViewModel.onEnrollmentChangeKept()
        pinCodeViewModel.onEnrollmentChangeRefused()
        advanceUntilIdle()

        verify(biometricGate, never()).approveEnrollmentAfterPin()
        verify(interactor, never()).setBiometryEnabled(false)
        verify(mainRouter, never()).showBackupJson(listOf("address"))
    }

    @Test fun `a new PIN after checking the current one approves no biometrics`() = runTest {
        given(interactor.isPincodeUpdateNeeded()).willReturn(false)
        given(interactor.checkPin("123456")).willReturn(true)
        given(resourceManager.getString(R.string.pincode_enter_current_pin_code)).willReturn("Current PIN")
        given(resourceManager.getString(R.string.pincode_enter_new_pin_code)).willReturn("New PIN")
        given(resourceManager.getString(R.string.pincode_confirm_new_pin_code)).willReturn("Confirm new PIN")
        pinCodeViewModel.startAuth(PinCodeAction.CHANGE_PIN_CODE)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("654321")
        advanceUntilIdle()

        verify(interactor).savePin("654321")
        verify(biometricGate, never()).approveEnrollmentAfterPin()
    }

    @Test fun `a first PIN approves the biometrics the owner is asked about right after`() = runTest {
        given(interactor.isCodeSet()).willReturn(false)
        given(interactor.isBiometryAvailable()).willReturn(true)
        pinCodeViewModel.startAuth(PinCodeAction.TIMEOUT_CHECK)
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()
        pinCodeViewModel.pinCodeNumberClicked("123456")
        advanceUntilIdle()

        verify(interactor).savePin("123456")
        verify(biometricGate).approveEnrollmentAfterPin()
        assertNotNull(pinCodeViewModel.biometryInitialDialogEvent.value)
    }

    @Test fun `coming back from the background closes the removal screen`() = runTest {
        openRemovalScreen(briefing())
        pinCodeViewModel.onRemovalRevealed()
        assertNotNull(pinCodeViewModel.removal)

        WalletSessionState.markReturnedFromBackground()
        pinCodeViewModel.onResume()
        advanceUntilIdle()

        assertNull(pinCodeViewModel.removal)
        verify(mainRouter).popBackStack()
    }

    @Test fun `coming back from the background leaves a running removal to finish`() = runTest {
        openRemovalScreen(briefing())
        pinCodeViewModel.onRemovalRevealed()
        pinCodeViewModel.onRemovalWrittenDown(true)
        pinCodeViewModel.onRemovalConfirmed()
        assertTrue(requireNotNull(pinCodeViewModel.removal).working)

        WalletSessionState.markReturnedFromBackground()
        pinCodeViewModel.onResume()

        assertTrue(requireNotNull(pinCodeViewModel.removal).working)
        verify(mainRouter, never()).popBackStack()
    }

}
