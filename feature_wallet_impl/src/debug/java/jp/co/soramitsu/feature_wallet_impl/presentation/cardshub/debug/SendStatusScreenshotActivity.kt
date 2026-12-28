package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub.debug

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusModel
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusScreen
import jp.co.soramitsu.common_wallet.presentation.compose.send.SendStatusStep
import jp.co.soramitsu.ui_core.sacred.SendSceneContactSheet
import jp.co.soramitsu.ui_core.sacred.SendSceneWarmUp
import jp.co.soramitsu.ui_core.theme.customColors
import kotlinx.coroutines.delay

/**
 * DEBUG BUILDS ONLY. Plays the send status screen through the steps of the `play` extra
 * ("0:PREPARING,200:SIGNING,1500:SUCCEEDED": milliseconds from its opening), so that every one of
 * its ways can be filmed without a network, or with `sheet` a sheet of the scene standing still at
 * given moments. `still` shows either as a phone that does not play the scene does. It reads no
 * wallet and sends nothing.
 */
class SendStatusScreenshotActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val play = (intent.getStringExtra("play") ?: FAST).split(",").map { entry ->
            val (at, step) = entry.split(":")
            at.toLong() to SendStatusStep.valueOf(step)
        }
        val still = intent.getBooleanExtra("still", false)
        val wait = intent.getLongExtra("wait", 1_500L)
        setContent {
            SoraAppTheme {
                val fx = LocalFx.current
                CompositionLocalProvider(LocalFx provides if (still) fx.copy(reduceMotion = true) else fx) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.customColors.bgPage)
                            .statusBarsPadding()
                    ) {
                        var step by remember { mutableStateOf<SendStatusStep?>(null) }
                        val started = remember { SystemClock.elapsedRealtime() + wait }
                        var succeeded by remember { mutableStateOf<Long?>(null) }
                        intent.getStringExtra("sheet")?.let { sheet ->
                            ContactSheet(sheet, moves = !still)
                            return@Box
                        }
                        SendSceneWarmUp(LocalFx.current.litMotion)
                        LaunchedEffect(Unit) {
                            for ((at, next) in play) {
                                delay((started + at - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                                if (next == SendStatusStep.SUCCEEDED) succeeded = SystemClock.elapsedRealtime()
                                step = next
                            }
                        }
                        step?.let { shown ->
                            SendStatusScreen(
                                model = SendStatusModel(
                                    amount = "12.5 XOR",
                                    symbol = "XOR",
                                    tokenId = AssetHolder.XOR_ASSET_ID,
                                    tokenIcon = null,
                                    recipient = "cnVkoGs3rEMqLqY27c2nfVXJRGdzNJk2ns78DcqtppaSRe8qm",
                                    recipientShort = "cnVko...Re8qm",
                                    step = shown,
                                    message = when (shown) {
                                        SendStatusStep.CHECKING, SendStatusStep.UNKNOWN ->
                                            stringResource(R.string.wallet_submission_uncertain)
                                        SendStatusStep.REJECTED, SendStatusStep.EXPIRED ->
                                            stringResource(R.string.wallet_submission_failed)
                                        else -> null
                                    },
                                    startedAtMillis = started,
                                    succeededAtMillis = succeeded,
                                ),
                                onDone = { finish() },
                                onDetails = {},
                                onClose = { finish() },
                            )
                        }
                    }
                }
            }
        }
    }

    /** The moments of the `sheet` extra ("0.5 SENDING,1.2 RECEIVED,2 SUCCEEDED|0.3,0.5,2.05": events, then times). */
    @Composable
    private fun ContactSheet(sheet: String, moves: Boolean) {
        val (events, times) = sheet.split("|")
        SendSceneContactSheet(
            events = events.split(",").filter { it.isNotBlank() }.map { it.substringBefore(" ").toDouble() to it.substringAfter(" ") },
            times = times.split(",").map { it.toDouble() },
            columns = intent.getIntExtra("columns", 3),
            side = intent.getIntExtra("side", 137).dp,
            moves = moves,
        ) { diameter -> TokenBadge(AssetHolder.XOR_ASSET_ID, "XOR", null, diameter) }
    }

    private companion object {
        const val FAST = "0:PREPARING,180:SIGNING,320:SENDING,800:CONFIRMING,1400:SUCCEEDED"
    }
}
