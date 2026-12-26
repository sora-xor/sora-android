// This file is part of the SORA network and Polkaswap app.
// SPDX-License-Identifier: Apache-2.0

package jp.co.soramitsu.common.presentation

import android.content.Context
import android.media.AudioManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.data.SoraPreferences
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SendSoundTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = mockk<Context>()

    private fun TestScope.sound(preferences: SoraPreferences): SendSound {
        val coroutines = mockk<CoroutineManager>()
        every { coroutines.applicationScope } returns this
        every { coroutines.io } returns StandardTestDispatcher(testScheduler)
        return SendSound(context, preferences, coroutines)
    }

    private fun TestScope.preferences() = SoraPreferences(
        PreferenceDataStoreFactory.create(scope = backgroundScope) {
            File(folder.root, "test.preferences_pb")
        }
    )

    @Test fun enabledByDefaultAndTheChoiceIsSharedWithNewSendScreens() = runTest {
        val preferences = preferences()
        val settings = sound(preferences)
        assertTrue(settings.enabled.first())
        settings.setEnabled(false)
        val receipt = sound(preferences)
        assertFalse(receipt.enabled.first())
        receipt.play()
        runCurrent()
        verify(exactly = 0) { context.getSystemService(AudioManager::class.java) }

        settings.setEnabled(true)
        assertTrue(receipt.enabled.first())
        val audio = mockk<AudioManager>()
        every { context.getSystemService(AudioManager::class.java) } returns audio
        every { audio.ringerMode } returns AudioManager.RINGER_MODE_SILENT
        receipt.play()
        runCurrent()
        verify(exactly = 1) { audio.ringerMode }
    }

    @Test fun unavailableAudioDoesNotFailTheTransfer() = runTest {
        val sound = sound(preferences())
        every { context.getSystemService(AudioManager::class.java) } throws IllegalStateException("No audio")
        sound.play()
        runCurrent()
        verify(exactly = 1) { context.getSystemService(AudioManager::class.java) }
    }
}
