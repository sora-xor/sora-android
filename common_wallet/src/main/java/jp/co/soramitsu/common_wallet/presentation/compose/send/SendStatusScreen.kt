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

package jp.co.soramitsu.common_wallet.presentation.compose.send

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import java.text.NumberFormat
import java.util.Locale
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.neon.TextButton
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.lit.LocalLitPalette
import jp.co.soramitsu.ui_core.sacred.SendScene
import jp.co.soramitsu.ui_core.sacred.SendSceneView
import jp.co.soramitsu.ui_core.theme.customTypography

/**
 * How far a confirmed send has come, for whichever network sends it. A step only ever goes forward
 * (in this order), and a network without one of them leaves it out.
 */
enum class SendStatusStep(@StringRes val word: Int) {
    /** Confirmed; the last checks run. */
    PREPARING(R.string.send_status_preparing),
    SIGNING(R.string.send_status_signing),

    /** SORA2 reports the outcome in one operation, without an intermediate broadcast acknowledgement. */
    PROCESSING(R.string.send_status_sending),

    /** The bytes are on their way. From here on the screen may be closed. */
    SENDING(R.string.send_status_sending),

    /** The network has the transfer, not yet its result. */
    CONFIRMING(R.string.send_status_confirming),

    /** The call that sent it failed. Whether it arrived is being read. */
    CHECKING(R.string.send_status_checking),

    /** Nobody could say what became of it; an answer can still come. */
    UNKNOWN(R.string.wallet_transaction_status_unknown),

    /** The network answered that it will not happen. */
    REJECTED(R.string.tx_outcome_not_sent_title),
    EXPIRED(R.string.send_status_expired),
    SUCCEEDED(R.string.common_sent),
    ;

    /** The transfer has ended, or the network has no answer yet. The receipt actions are available. */
    val isEnd: Boolean get() = this >= UNKNOWN

    /** Whether the transfer has left the phone. */
    val hasLeft: Boolean get() = this >= SENDING

    internal val scene: SendScene.Step
        get() = when (this) {
            PREPARING, SIGNING -> SendScene.Step.SIGNING
            // Being checked on is not further along: the scene slows its bead where it is.
            PROCESSING, SENDING, CHECKING -> SendScene.Step.SENDING
            CONFIRMING -> SendScene.Step.RECEIVED
            UNKNOWN -> SendScene.Step.UNKNOWN
            REJECTED, EXPIRED -> SendScene.Step.FAILED
            SUCCEEDED -> SendScene.Step.SUCCEEDED
        }
}

/**
 * What the status screen shows of a transfer. It knows nothing of the network the transfer runs on.
 *
 * @param amount as it is written everywhere: "12.5 XOR"
 * @param tokenId the token's asset ID, for its artwork; [tokenIcon] is its catalogue artwork
 * @param recipient the whole recipient, for a screen reader; [recipientShort] is what is shown
 * @param message the one line of explanation a step may have
 * @param startedAtMillis when Confirm was tapped, and [succeededAtMillis] when the transfer was
 * through, both by the same clock
 */
@Immutable
data class SendStatusModel(
    val amount: String,
    val symbol: String,
    val tokenId: String,
    val tokenIcon: String?,
    val recipient: String,
    val recipientShort: String,
    val step: SendStatusStep,
    val message: String? = null,
    val startedAtMillis: Long,
    val succeededAtMillis: Long? = null,
)

object SendStatusFormat {
    /** How long the transfer took, to a tenth of a second ("1.4"); null for a time nobody is proud of. */
    fun elapsed(startedAtMillis: Long, succeededAtMillis: Long, locale: Locale): String? {
        val taken = succeededAtMillis - startedAtMillis
        if (taken !in 0 until MAX_MILLIS) return null
        return NumberFormat.getNumberInstance(locale).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }.format(taken.coerceAtLeast(100) / 1000.0)
    }

    private const val MAX_MILLIS = 60_000L
}

/**
 * Where a confirmed send has got to: the pearl scene, the amount, and one word. It opens the moment
 * Confirm is tapped and shows every step in the frame it is told it, whatever is still moving.
 *
 * @param onDone closes the send, once it has come to an end
 * @param onDetails the transfer's own page; null leaves its button out
 * @param onClose closes the screen while the transfer goes on without it; offered only after it has
 * left the phone
 */
@Composable
fun SendStatusScreen(
    model: SendStatusModel,
    onDone: () -> Unit,
    onDetails: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val step = model.step
    val motion = LocalFx.current.litMotion
    SendStatusHaptics(step)
    BoxWithConstraints(modifier.fillMaxSize().testTagAsId("send.status")) {
        // 331 dp is a token of 46 dp radius; a small phone takes what there is, and large text needs its room.
        val largeText = (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)
        val compact = maxHeight < 560.dp || largeText >= 0.5f
        val side = min(min(SCENE_SIDE, maxWidth), maxHeight * (SCENE_SHARE / (1f + 0.8f * largeText)))
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(top = if (compact) 16.dp else 48.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                SendSceneView(
                    step = step.scene,
                    checking = step == SendStatusStep.CHECKING,
                    motion = motion,
                    modifier = Modifier.size(side),
                ) { diameter -> TokenBadge(model.tokenId, model.symbol, model.tokenIcon, diameter) }
                Spacer(Modifier.height(16.dp))
                // A pending or failed transfer needs its explanation before a long receipt amount.
                if (model.message != null || compact) {
                    SendStatusText(model, motion)
                    Spacer(Modifier.height(16.dp))
                    SendReceipt(model)
                } else {
                    SendReceipt(model)
                    Spacer(Modifier.height(22.dp))
                    SendStatusText(model, motion)
                }
            }
            // Its place is kept from the start, so nothing moves when the send comes to its end.
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (onDetails != null) BUTTONS_HEIGHT else BUTTON_HEIGHT)
                    .padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = 16.dp),
                contentAlignment = Alignment.BottomCenter,
            ) { if (step.isEnd) SendStatusButtons(step, motion, onDone, onDetails) }
        }
        if (step.hasLeft && !step.isEnd) {
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).testTagAsId("send.status.close")) {
                Icon(
                    painter = painterResource(jp.co.soramitsu.ui_core.R.drawable.ic_cross),
                    contentDescription = stringResource(R.string.common_close),
                    tint = LocalLitPalette.current.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun SendReceipt(model: SendStatusModel) {
    val ink = LocalLitPalette.current
    val typography = MaterialTheme.customTypography
    FittedText(
        text = AnnotatedString(model.amount),
        modifier = Modifier.testTagAsId("send.status.amount"),
        style = typography.displayL.copy(color = ink.ink, textAlign = TextAlign.Center),
        maxLines = Int.MAX_VALUE,
        steps = 18,
        smallest = typography.textM.fontSize,
    )
    val recipient = stringResource(R.string.common_recipient) + ", " + model.recipient
    Text(
        text = model.recipientShort,
        modifier = Modifier
            .padding(top = 4.dp)
            .testTagAsId("send.status.recipient")
            .semantics { contentDescription = recipient },
        style = typography.textS,
        color = ink.inkSecondary,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.MiddleEllipsis,
    )
}

@Composable
private fun SendStatusText(model: SendStatusModel, motion: Boolean) {
    val ink = LocalLitPalette.current
    val typography = MaterialTheme.customTypography
    val step = model.step
    val word = stringResource(step.word)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .testTagAsId("send.status.word")
            .clearAndSetSemantics {
                text = AnnotatedString(word)
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        contentAlignment = Alignment.Center,
    ) {
        // An end is there in the frame it comes; only the steps before it fade into one another.
        if (step.isEnd || !motion) {
            SendStatusWord(step)
        } else {
            Crossfade(targetState = step, animationSpec = tween(WORD_MILLIS), label = "sendStatusWord") { shown ->
                SendStatusWord(shown)
            }
        }
    }
    val locale = currentLocale()
    val elapsed = model.succeededAtMillis
        ?.takeIf { step == SendStatusStep.SUCCEEDED }
        ?.let { SendStatusFormat.elapsed(model.startedAtMillis, it, locale) }
    if (elapsed != null) {
        Text(
            text = stringResource(R.string.send_status_seconds, elapsed),
            modifier = Modifier.padding(top = 2.dp).testTagAsId("send.status.elapsed"),
            style = typography.textXS,
            color = ink.inkTertiary,
        )
    }
    model.message?.let { message ->
        Text(
            text = message,
            modifier = Modifier
                .padding(top = 8.dp)
                .widthIn(max = 480.dp)
                .testTagAsId("send.status.note"),
            style = typography.paragraphS,
            color = ink.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SendStatusWord(step: SendStatusStep) {
    val ink = LocalLitPalette.current
    Text(
        text = stringResource(step.word),
        // As wide as the screen, so that two words of different lengths fade where they both stand.
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.customTypography.headline2,
        color = if (step == SendStatusStep.SUCCEEDED) ink.redText else ink.ink,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

/**
 * Whole and usable from the frame they come; they only slide into place. They are not faded in: red
 * thinned over white would be pink.
 */
@Composable
private fun SendStatusButtons(
    step: SendStatusStep,
    motion: Boolean,
    onDone: () -> Unit,
    onDetails: (() -> Unit)?,
) {
    val place = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { place.animateTo(1f, tween(BUTTONS_MILLIS)) }
    Column(
        modifier = Modifier
            .widthIn(max = 480.dp)
            .graphicsLayer { translationY = (1f - place.value) * BUTTONS_SLIDE.toPx() },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NeonButton(
            modifier = Modifier.fillMaxWidth().testTagAsId("send.status.done"),
            size = Size.Large,
            variant = NeonVariant.Transaction,
            maxLines = Int.MAX_VALUE,
            text = stringResource(if (step == SendStatusStep.UNKNOWN) R.string.common_close else R.string.common_done),
            onClick = onDone,
        )
        if (onDetails != null) {
            TextButton(
                modifier = Modifier.fillMaxWidth().testTagAsId("send.status.details"),
                size = Size.Large,
                order = Order.SECONDARY,
                text = stringResource(R.string.send_status_details),
                maxLines = Int.MAX_VALUE,
                onClick = onDetails,
            )
        }
    }
}

/** A light touch for each ring that closes, and one that tells how it ended, in the frame it shows. */
@Composable
private fun SendStatusHaptics(step: SendStatusStep) {
    val view = LocalView.current
    val last = remember { arrayOf(step) }
    SideEffect {
        val before = last[0]
        if (step == before) return@SideEffect
        last[0] = step
        view.touch(step)
    }
}

private fun View.touch(step: SendStatusStep) {
    val touch = when (step) {
        SendStatusStep.SENDING, SendStatusStep.CONFIRMING -> HapticFeedbackConstants.CLOCK_TICK
        SendStatusStep.SUCCEEDED ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.LONG_PRESS
        SendStatusStep.REJECTED, SendStatusStep.EXPIRED ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.REJECT
            else HapticFeedbackConstants.LONG_PRESS
        else -> return
    }
    performHapticFeedback(touch)
}

private val SCENE_SIDE = 331.dp
private const val SCENE_SHARE = 0.46f
private val BUTTON_HEIGHT = 80.dp
private val BUTTONS_HEIGHT = 144.dp
private const val WORD_MILLIS = 180
private const val BUTTONS_MILLIS = 250
private val BUTTONS_SLIDE = 16.dp

@Preview(showBackground = true, heightDp = 780)
@Composable
private fun PreviewSendStatusScreen() {
    SendStatusScreen(
        model = SendStatusModel(
            amount = "12.5 XOR",
            symbol = "XOR",
            tokenId = AssetHolder.XOR_ASSET_ID,
            tokenIcon = null,
            recipient = "cnVkoowiejfskdfljkcnVkoowiejfskdfljk",
            recipientShort = "cnVko...dfljk",
            step = SendStatusStep.SENDING,
            startedAtMillis = 0,
        ),
        onDone = {},
        onDetails = {},
        onClose = {},
    )
}
