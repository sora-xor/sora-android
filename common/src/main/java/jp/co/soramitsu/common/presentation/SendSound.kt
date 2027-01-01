// This file is part of the SORA network and Polkaswap app.
// SPDX-License-Identifier: Apache-2.0

package jp.co.soramitsu.common.presentation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.data.SoraPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** One app-wide preference. Audio failures must never change the result of a transfer. */
class SendSound @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferences: SoraPreferences,
    private val coroutines: CoroutineManager,
) {
    val enabled = preferences.getBooleanFlow(KEY, defaultValue = true).distinctUntilChanged()

    suspend fun setEnabled(enabled: Boolean) = preferences.putBoolean(KEY, enabled)

    fun play() {
        coroutines.applicationScope.launch(coroutines.io) {
            try {
                if (!enabled.first()) return@launch
                val audio = context.getSystemService(AudioManager::class.java) ?: return@launch
                if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return@launch
                playKoto()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Timber.w(failure, "Could not play the send sound")
            }
        }
    }

    private suspend fun playKoto() {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val player = MediaPlayer.create(context, R.raw.send_koto, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
            ?: return
        try {
            val finished = CompletableDeferred<Unit>()
            player.setOnCompletionListener { finished.complete(Unit) }
            player.setOnErrorListener { _, _, _ -> finished.complete(Unit); true }
            player.start()
            // Keep the player alive for the 760 ms cue, even if the receipt is dismissed.
            withTimeoutOrNull(3_000) { finished.await() }
        } finally {
            player.release()
        }
    }

    private companion object {
        const val KEY = "KEY_SEND_SOUND_ENABLED"
    }
}
