package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.AccountIcon
import jp.co.soramitsu.common.presentation.compose.neon.ContentCard
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.litPad
import jp.co.soramitsu.ui_core.lit.litWell
import jp.co.soramitsu.ui_core.resources.Dimens
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

/** What the recipient card can be asked to do; nothing here sends anything. */
interface SendRecipientActions {
    fun onEdit(text: String)
    fun onPaste(text: String)
    fun onScan()
    fun onLeave()
    fun onPick(address: String)
    fun onClear()
    fun onCopy(address: String)

    /** The address belongs to [network]: the form switches there and keeps [text] and the amount. */
    fun onSwitchNetwork(network: WalletNetworkId, text: String)
}

/**
 * Who the money goes to, at the top of the form on every network: a field with Paste and Scan and
 * the people it can be under it, or, once it is someone, only them.
 *
 * @param switchable the form can switch to another network (its pills are shown).
 */
@Composable
internal fun SendRecipientCard(
    state: SendRecipientState,
    actions: SendRecipientActions,
    enabled: Boolean,
    switchable: Boolean,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val still = LocalFx.current.reduceMotion
    ContentCard(modifier = modifier.fillMaxWidth(), innerPadding = PaddingValues(Dimens.x2)) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.recipient_address),
                style = MaterialTheme.customTypography.textXSBold,
                color = MaterialTheme.customColors.fgSecondary,
                modifier = Modifier.padding(bottom = Dimens.x1),
            )
            AnimatedContent(
                targetState = state.chosen,
                transitionSpec = { cardChange(still) },
                contentKey = { it?.address },
                label = "Recipient",
            ) { chosen ->
                if (chosen != null) {
                    ChosenRecipient(chosen, enabled, onClear = actions::onClear, onCopy = { actions.onCopy(chosen.address) })
                } else {
                    Column(Modifier.fillMaxWidth()) {
                        RecipientField(state.text, actions, enabled, focusRequester)
                        RecipientNotice(state.notice, switchable, actions, still)
                        state.rows.forEachIndexed { index, row ->
                            RecipientRow(
                                item = row,
                                enabled = enabled,
                                onClick = { actions.onPick(row.address) },
                                modifier = Modifier
                                    .padding(top = if (index == 0) Dimens.x1 else 0.dp)
                                    .testTagAsId("SendRecipientRow$index"),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun AnimatedContentTransitionScope<*>.cardChange(still: Boolean): ContentTransform = if (still) {
    EnterTransition.None togetherWith ExitTransition.None using SizeTransform(clip = false) { _, _ -> tween(0) }
} else {
    fadeIn(tween(CARD_MILLIS, delayMillis = CARD_MILLIS / 3)) + scaleIn(tween(CARD_MILLIS), initialScale = .96f) togetherWith
        fadeOut(tween(CARD_MILLIS / 2)) using SizeTransform(clip = true) { _, _ -> tween(CARD_MILLIS) }
}

private const val CARD_MILLIS = 280
private const val ADDRESS_STEPS = 8
private const val HINT_STEPS = 6

@Composable
private fun RecipientField(
    text: String,
    actions: SendRecipientActions,
    enabled: Boolean,
    focusRequester: FocusRequester,
) {
    val clipboard = LocalClipboardManager.current
    val focusManager = LocalFocusManager.current
    val label = stringResource(R.string.recipient_address)
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(text) {
        // Pasted, scanned or cleared: the field shows that. Typing itself is already in it.
        if (text != field.text) field = TextFieldValue(text, TextRange(text.length))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .litWell(radius = Lit.ControlRadius, depth = 2.dp, ruled = true)
            .then(
                if (focused) {
                    Modifier.border(BorderStroke(1.5.dp, MaterialTheme.neon.textSecondary), RoundedCornerShape(Lit.ControlRadius))
                } else {
                    Modifier
                }
            )
            .padding(start = Dimens.x2, end = Dimens.x1_2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = field,
            onValueChange = { changed ->
                val line = changed.copy(text = changed.text.replace("\n", ""))
                val edited = line.text != field.text
                field = line
                // Moving the cursor is no edit.
                if (edited) actions.onEdit(line.text)
            },
            modifier = Modifier
                .weight(1f)
                .testTagAsId("SendRecipientInput")
                // Spoken while it is empty; what is in it is read out instead.
                .semantics { if (field.text.isEmpty()) contentDescription = label }
                .focusRequester(focusRequester)
                .onFocusChanged {
                    if (focused && !it.isFocused) actions.onLeave()
                    focused = it.isFocused
                }
                .padding(vertical = Dimens.x2),
            enabled = enabled,
            singleLine = true,
            textStyle = MaterialTheme.customTypography.textM.copy(color = MaterialTheme.customColors.fgPrimary),
            cursorBrush = SolidColor(MaterialTheme.customColors.fgPrimary),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
            decorationBox = { input ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (field.text.isEmpty()) {
                        FittedText(
                            text = AnnotatedString(stringResource(R.string.select_account_address_1)),
                            // The field says what it is itself.
                            modifier = Modifier.testTagAsId("SendRecipientHint").clearAndSetSemantics { },
                            style = MaterialTheme.customTypography.textM.copy(color = MaterialTheme.customColors.fgSecondary),
                            steps = HINT_STEPS,
                        )
                    }
                    input()
                }
            },
        )
        if (field.text.isEmpty()) {
            Box(
                modifier = Modifier
                    .testTagAsId("SendPaste")
                    .clip(RoundedCornerShape(Lit.ControlRadius))
                    .clickable(enabled = enabled, role = Role.Button) {
                        clipboard.getText()?.text?.takeIf { it.isNotBlank() }?.let(actions::onPaste)
                    }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(R.string.send_paste),
                    style = MaterialTheme.customTypography.textSBold,
                    color = MaterialTheme.neon.redText,
                    maxLines = 1,
                )
            }
            FieldIcon(R.drawable.ic_scan_qr, stringResource(R.string.wallet_scan_recipient), "SendScan", enabled, actions::onScan)
        } else {
            FieldIcon(R.drawable.ic_cross_24, stringResource(R.string.common_remove), "SendFieldClear", enabled) { actions.onClear() }
        }
    }
}

@Composable
private fun FieldIcon(icon: Int, description: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .testTagAsId(tag)
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = description,
            tint = MaterialTheme.neon.redText,
            modifier = Modifier.size(Dimens.x3),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecipientNotice(
    notice: SendRecipientNotice?,
    switchable: Boolean,
    actions: SendRecipientActions,
    still: Boolean,
) {
    // What was said last stays while the line closes.
    var said by remember { mutableStateOf(notice) }
    if (notice != null) said = notice
    AnimatedVisibility(
        visible = notice != null,
        enter = if (still) EnterTransition.None else expandVertically() + fadeIn(),
        exit = if (still) ExitTransition.None else shrinkVertically() + fadeOut(),
    ) {
        when (val shown = said) {
            null -> Unit
            is SendRecipientNotice.OtherNetwork -> FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = Dimens.x1),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Dimens.x1_2),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                val name = WalletNetworkDirectory.current.info(shown.network).name
                NoticeText(
                    stringResource(R.string.send_other_network, name),
                    Modifier.testTagAsId("SendOtherNetwork").padding(end = Dimens.x1),
                )
                if (switchable) {
                    NeonButton(
                        modifier = Modifier.testTagAsId("SendSwitchNetwork"),
                        size = Size.Small,
                        variant = NeonVariant.Secondary,
                        text = stringResource(R.string.portfolio_send_on, name),
                        onClick = { actions.onSwitchNetwork(shown.network, shown.text) },
                    )
                }
            }
            else -> NoticeText(
                text = stringResource(
                    when (shown) {
                        SendRecipientNotice.OwnAddress -> R.string.invoice_scan_error_match
                        SendRecipientNotice.UnreadableRequest -> R.string.invoice_scan_error_no_info
                        SendRecipientNotice.CameraUnavailable -> R.string.wallet_scan_unavailable
                        else -> R.string.send_address_invalid
                    }
                ),
                modifier = Modifier.padding(top = Dimens.x1).testTagAsId("SendRecipientNotice"),
                error = shown != SendRecipientNotice.CameraUnavailable,
            )
        }
    }
}

@Composable
private fun NoticeText(text: String, modifier: Modifier = Modifier, error: Boolean = false) = Text(
    text = text,
    modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.customTypography.textXSBold,
    color = if (error) MaterialTheme.customColors.statusError else MaterialTheme.customColors.fgPrimary,
)

@Composable
private fun RecipientRow(item: SendRecipientItem, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Lit.ControlRadius))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = Dimens.x1_2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountIcon(drawable = item.avatar, size = SendRecipientModel.AVATAR_SIZE_DP.dp)
        RecipientNames(item, Modifier.weight(1f).padding(start = 12.dp))
    }
}

/** A wallet's name over its short address, or the short address alone. */
@Composable
private fun RecipientNames(item: SendRecipientItem, modifier: Modifier = Modifier) {
    Column(modifier) {
        item.name?.let {
            Text(
                text = it,
                style = MaterialTheme.customTypography.textMBold,
                color = MaterialTheme.customColors.fgPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Both ends of it or it says nothing: with larger text it is set smaller, never cut.
        FittedText(
            text = AnnotatedString(shortAddress(item.address)),
            modifier = Modifier.semantics { contentDescription = item.address },
            style = if (item.name == null) {
                MaterialTheme.customTypography.textM.copy(color = MaterialTheme.customColors.fgPrimary)
            } else {
                MaterialTheme.customTypography.textXS.copy(color = MaterialTheme.customColors.fgSecondary)
            },
            steps = ADDRESS_STEPS,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChosenRecipient(item: SendRecipientItem, enabled: Boolean, onClear: () -> Unit, onCopy: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .testTagAsId("AccountWithIcon")
            // As before: holding the recipient copies the whole address.
            .combinedClickable(onClick = {}, onLongClick = onCopy),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountIcon(drawable = item.avatar, size = SendRecipientModel.AVATAR_SIZE_DP.dp)
        RecipientNames(item, Modifier.weight(1f).padding(horizontal = 12.dp))
        Box(
            modifier = Modifier
                .testTagAsId("SendRecipientClear")
                .size(48.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClear),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(34.dp).litPad(CircleShape, elevation = 2.dp), contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_cross_24),
                    contentDescription = stringResource(R.string.common_remove),
                    tint = MaterialTheme.neon.redText,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
