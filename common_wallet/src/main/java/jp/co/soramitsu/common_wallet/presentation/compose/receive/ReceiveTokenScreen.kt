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

package jp.co.soramitsu.common_wallet.presentation.compose.receive

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.graphics.get
import jp.co.soramitsu.androidfoundation.format.TextValue
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.domain.AssetAmountInputState
import jp.co.soramitsu.common.presentation.compose.AccountIcon
import jp.co.soramitsu.common.presentation.compose.TokenBadge
import jp.co.soramitsu.common.presentation.compose.components.transactionField
import jp.co.soramitsu.common.presentation.compose.components.transactionSurface
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.presentation.compose.uikit.organisms.LoadableContentCard
import jp.co.soramitsu.common.presentation.compose.uikit.tokens.ScreenStatus
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

data class ReceiveTokenByQrScreenState(
    val screenStatus: ScreenStatus,
    val untransformedQrBitmap: Bitmap?,
    val untransformedUserName: String?,
    val untransformedAvatarDrawable: Drawable?,
    val untransformedUserAddress: String?,
) {

    val userAddressTitle: TextValue
        get() {
            if (untransformedUserName == null)
                return TextValue.StringRes(
                    id = R.string.common_error_general_title
                )

            return TextValue.SimpleText(
                text = untransformedUserName
            )
        }

    val userAddressBody: TextValue
        get() {
            if (untransformedUserAddress == null)
                return TextValue.StringRes(
                    id = R.string.common_error_general_title
                )

            return TextValue.SimpleText(
                text = untransformedUserAddress
            )
        }

    // An encoding failure can leave a verified address, never a stale bitmap from another wallet.
    val copyableAddress: String?
        get() = untransformedUserAddress?.takeIf {
            it.isNotBlank() && (screenStatus == ScreenStatus.READY_TO_RENDER ||
                (screenStatus == ScreenStatus.ERROR && untransformedQrBitmap == null))
        }

    val isShareQRCodeEnabled: Boolean =
        screenStatus === ScreenStatus.READY_TO_RENDER &&
            untransformedQrBitmap != null &&
            !untransformedUserAddress.isNullOrBlank() &&
            untransformedAvatarDrawable != null
}

/**
 * Receive: the QR code of the address, the address to copy, Share, and Scan QR code. SORA2 and
 * the other networks receive on this one screen. The parameters after [onTryAgainClick] default
 * to the SORA2 Receive screen.
 *
 * @param notice what the sender must know, above the code (for example the network to use).
 * @param scanQrAvailable false leaves out Scan QR code, which pays a SORA2 request.
 */
@Composable
fun ReceiveTokenByQrScreen(
    scrollState: ScrollState,
    state: ReceiveTokenByQrScreenState,
    onUserAddressClick: (String) -> Boolean,
    onShareCodeClick: () -> Unit,
    onScanQrClick: () -> Unit,
    onTryAgainClick: () -> Unit,
    notice: String? = null,
    scanQrAvailable: Boolean = true,
    requestedAmount: AssetAmountInputState? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = Dimens.x2),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Reserve the action row before measuring the content. Long addresses and network
        // notices can scroll all the way up without hiding the final characters under Share.
        BoxWithConstraints(
            modifier = Modifier.weight(1f).widthIn(max = 400.dp).fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            val largeText = LocalDensity.current.fontScale >= 1.5f
            val fraction = when {
                !largeText -> .58f
                requestedAmount != null -> .4f
                else -> .46f
            }
            val codeSize = (maxHeight * fraction).coerceIn(192.dp, 280.dp)
                .coerceAtMost((maxWidth - Dimens.x3).coerceAtLeast(Dimens.x3))
            Column(
                Modifier.verticalScroll(scrollState).padding(vertical = Dimens.x2),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimens.x1_5),
            ) {
                if (notice != null) {
                    Text(
                        text = notice,
                        style = MaterialTheme.customTypography.textSBold,
                        color = MaterialTheme.customColors.fgPrimary,
                        textAlign = TextAlign.Center,
                    )
                }
                val ready = state.screenStatus == ScreenStatus.READY_TO_RENDER
                if (requestedAmount != null && ready) RequestSummary(requestedAmount)
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.transactionSurface, RoundedCornerShape(Dimens.x3))
                        .padding(top = Dimens.x1_5, bottom = Dimens.x1_2),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (!ready) {
                        ReceiveLoadingState(state.screenStatus, onTryAgainClick)
                    } else {
                        state.untransformedQrBitmap?.let { bitmap ->
                            Box(
                                Modifier.padding(horizontal = Dimens.x1_5)
                                    .size(codeSize)
                                    .clip(RoundedCornerShape(Dimens.x2))
                                    .background(Color.White),
                                contentAlignment = Alignment.Center,
                            ) {
                                val pitch = remember(bitmap) { bitmap.qrModulePixels() }
                                val side = with(LocalDensity.current) {
                                    val ideal = (codeSize - Dimens.x2).roundToPx()
                                    if (pitch == null) ideal.toDp() else {
                                        // Preserve the encoder's quiet zone. Use whole pixels per module
                                        // so downsampling cannot make adjacent squares different widths.
                                        val maxPitch = codeSize.roundToPx() * pitch / bitmap.width
                                        val pixels = (ideal * pitch.toFloat() / bitmap.width).roundToInt()
                                            .coerceIn(1, maxPitch.coerceAtLeast(1))
                                        (pixels * bitmap.width.toFloat() / pitch).roundToInt().toDp()
                                    }
                                }
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.qr_code),
                                    filterQuality = FilterQuality.None,
                                    modifier = Modifier.size(side),
                                )
                            }
                        }
                    }
                    if (ready || state.copyableAddress != null) {
                        ReceiveAddress(
                            name = state.untransformedUserName,
                            avatar = state.untransformedAvatarDrawable,
                            address = state.copyableAddress,
                            onCopy = onUserAddressClick,
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().padding(top = Dimens.x1, bottom = Dimens.x2),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.x1_5),
        ) {
            NeonButton(
                modifier = Modifier.weight(1f),
                size = Size.Large,
                variant = NeonVariant.Transaction,
                leftIcon = painterResource(id = R.drawable.ic_share_24),
                maxLines = Int.MAX_VALUE,
                enabled = state.isShareQRCodeEnabled,
                text = stringResource(id = R.string.common_share),
                onClick = onShareCodeClick,
            )
            if (scanQrAvailable) {
                Box(
                    Modifier.size(Size.Large).transactionField().clip(RoundedCornerShape(Dimens.x2))
                        .clickable(role = Role.Button, onClick = onScanQrClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_scan_qr),
                        contentDescription = stringResource(id = R.string.commom_scan_qr),
                        modifier = Modifier.size(Dimens.x3),
                        tint = MaterialTheme.neon.redText,
                    )
                }
            }
        }
    }
}

/** The top-left finder starts one dark module wide along its diagonal, after the quiet zone. */
private fun Bitmap.qrModulePixels(): Int? {
    if (width != height || width < 21 || config == Bitmap.Config.HARDWARE) return null
    val background = this[0, 0]
    val edge = (1 until width / 4).firstOrNull { this[it, it] != background } ?: return null
    val inner = (edge + 1 until width / 4).firstOrNull { this[it, it] == background } ?: return null
    return inner - edge
}

/** Long amounts can use the full line. Keep the token badge and its symbol together. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestSummary(request: AssetAmountInputState) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimens.x1, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(Dimens.x1_2),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        request.amount?.let { amount ->
            FittedText(
                text = AnnotatedString(amount.toPlainString()),
                style = MaterialTheme.customTypography.displayM.copy(
                    color = MaterialTheme.customColors.fgPrimary,
                    textAlign = TextAlign.Center,
                    textDirection = TextDirection.Ltr,
                ),
                maxLines = Int.MAX_VALUE,
                smallest = MaterialTheme.customTypography.textM.fontSize,
                steps = 12,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.x1),
        ) {
            val token = request.token
            TokenBadge(token.id, token.symbol, token.iconFile, Dimens.x4, besideSymbol = true)
            FittedText(
                text = AnnotatedString(token.symbol),
                style = MaterialTheme.customTypography.textMBold.copy(color = MaterialTheme.customColors.fgPrimary),
                maxLines = Int.MAX_VALUE,
            )
        }
    }
}

@Composable
fun ReceiveAddress(name: String?, avatar: Drawable?, address: String?, onCopy: (String) -> Boolean) {
    val canCopy = !address.isNullOrBlank()
    val copy = stringResource(R.string.receive_copy_address)
    var copies by remember(address) { mutableIntStateOf(0) }
    LaunchedEffect(address, copies) {
        if (copies > 0) {
            delay(2_000)
            copies = 0
        }
    }
    Column(
        Modifier
            .widthIn(max = 400.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(Dimens.x2))
            .clickable(enabled = canCopy, role = Role.Button, onClickLabel = copy) {
                copies = if (address != null && onCopy(address)) copies + 1 else 0
            }
            .padding(horizontal = Dimens.x1, vertical = Dimens.x1),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimens.x1),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.x1)) {
            if (avatar != null) AccountIcon(drawable = avatar, size = Dimens.x3)
            Text(
                text = name?.trim()?.takeIf { it.isNotEmpty() && it != address } ?: stringResource(R.string.account_address),
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.customTypography.textMBold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.customColors.fgPrimary,
            )
        }
        if (!address.isNullOrBlank()) {
            FullAddress(address)
            val copied = copies > 0
            val tint = if (copied) MaterialTheme.neon.success else MaterialTheme.neon.redText
            Row(
                modifier = Modifier.heightIn(min = 32.dp).semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.x1),
            ) {
                Icon(
                    painterResource(if (copied) R.drawable.ic_checkmark_24 else R.drawable.ic_copy_24),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = tint,
                )
                Text(
                    if (copied) stringResource(R.string.receive_address_copied) else copy,
                    style = MaterialTheme.customTypography.textSBold,
                    color = tint,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Text(stringResource(R.string.wallet_value_unknown), color = MaterialTheme.customColors.fgPrimary)
        }
    }
}

/** Balance the lines by constraining the monospace column, keeping one exact string for accessibility. */
@Composable
private fun FullAddress(address: String) {
    val edge = SpanStyle(color = MaterialTheme.neon.redText, fontWeight = FontWeight.Bold)
    val value = buildAnnotatedString {
        append(address)
        if (length > 12) {
            addStyle(edge, 0, 6)
            addStyle(edge, length - 6, length)
        }
    }
    val style = MaterialTheme.customTypography.paragraphS.copy(
        color = MaterialTheme.customColors.fgPrimary,
        fontFamily = FontFamily.Monospace,
        textDirection = TextDirection.Ltr,
        textAlign = TextAlign.Center,
    )
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val fullWidth = measurer.measure(value, style, softWrap = false).size.width
        val available = constraints.maxWidth.coerceAtLeast(1)
        val lines = (fullWidth + available - 1) / available
        val columns = (address.length + lines - 1) / lines.coerceAtLeast(1)
        val widthPx = measurer.measure(value.subSequence(0, columns), style, softWrap = false).size.width + 1
        val width = with(LocalDensity.current) { widthPx.coerceAtMost(available).toDp() }
        Text(value, modifier = Modifier.width(width), style = style)
    }
}

@Composable
fun ReceiveLoadingState(status: ScreenStatus, retry: () -> Unit) {
    LoadableContentCard(
        modifier = Modifier.fillMaxWidth(),
        innerPadding = PaddingValues(Dimens.x2),
        state = status,
        cornerRadius = Dimens.x2,
        onTryAgainClick = retry,
    ) {}
}

@Preview
@Composable
private fun PreviewReceiveTokenByQrScreen() {
    ReceiveTokenByQrScreen(
        scrollState = rememberScrollState(),
        state = ReceiveTokenByQrScreenState(
            screenStatus = ScreenStatus.READY_TO_RENDER,
            untransformedQrBitmap = null,
            untransformedUserName = null,
            untransformedAvatarDrawable = null,
            untransformedUserAddress = null
        ),
        onUserAddressClick = { false },
        onScanQrClick = {},
        onShareCodeClick = {},
        onTryAgainClick = {},
    )
}
