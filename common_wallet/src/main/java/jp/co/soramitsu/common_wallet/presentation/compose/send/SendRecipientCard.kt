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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Divider
import androidx.compose.material.Icon
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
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
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.compose.AccountIcon
import jp.co.soramitsu.common.presentation.compose.components.transactionField
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.theme.neon.LocalFx
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.common.util.testTagAsId
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.component.text.FittedText
import jp.co.soramitsu.ui_core.lit.Lit
import jp.co.soramitsu.ui_core.lit.NameAndFigures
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
    compact: Boolean,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val still = LocalFx.current.reduceMotion
    var fieldFocused by remember(state.chosen?.address) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().transactionField(fieldFocused && state.chosen == null).padding(vertical = Dimens.x1)) {
        AnimatedContent(
            targetState = state.chosen,
            transitionSpec = { cardChange(still) },
            contentKey = { it?.address },
            label = "Recipient",
        ) { chosen ->
            if (chosen != null) {
                ChosenRecipient(
                    item = chosen,
                    compact = compact,
                    enabled = enabled && chosen.address == state.chosen?.address,
                    onClear = actions::onClear,
                    onCopy = { actions.onCopy(chosen.address) },
                )
            } else {
                Column(Modifier.fillMaxWidth()) {
                    val editable = enabled && state.chosen == null
                    RecipientLabel(Modifier.padding(start = Dimens.x2, top = Dimens.x1_2))
                    RecipientField(state.text, actions, editable, focusRequester) { fieldFocused = it }
                    Box(Modifier.padding(horizontal = Dimens.x2)) {
                        RecipientNotice(state.notice, switchable, editable, actions, still)
                    }
                    // Keep the amount in view until someone asks for more matches or starts searching.
                    var expanded by remember(state.text) { mutableStateOf(false) }
                    val rows = if (expanded || state.text.isNotBlank()) state.rows else state.rows.take(2)
                    if (rows.isNotEmpty()) {
                        Divider(color = MaterialTheme.neon.hairline, modifier = Modifier.padding(horizontal = Dimens.x2))
                    }
                    // Compare all suggestions, including rows below Show more.
                    val abbreviations = state.rows.groupingBy { shortAddress(it.address) }.eachCount()
                    rows.forEachIndexed { index, row ->
                        RecipientRow(
                            item = row,
                            showFullAddress = abbreviations.getValue(shortAddress(row.address)) > 1,
                            enabled = editable,
                            onClick = { actions.onPick(row.address) },
                            modifier = Modifier
                                .padding(horizontal = Dimens.x1)
                                .testTagAsId("SendRecipientRow$index"),
                        )
                    }
                    if (rows.size < state.rows.size) {
                        TextButton(
                            enabled = editable,
                            onClick = { expanded = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(
                                stringResource(R.string.show_more),
                                style = MaterialTheme.customTypography.textSBold,
                                color = MaterialTheme.neon.redText,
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

private const val CARD_MILLIS = 200
private const val ADDRESS_STEPS = 8
private const val HINT_STEPS = 6

@Composable
private fun RecipientField(
    text: String,
    actions: SendRecipientActions,
    enabled: Boolean,
    focusRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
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
    // Keep the same editor focused when Paste and Scan move below a narrow field.
    val empty = field.text.isEmpty()
    val minimum = with(LocalDensity.current) { 128.dp.roundToPx() }
    NameAndFigures(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(start = Dimens.x2, end = Dimens.x1_2),
        nameFits = { room, _ -> !empty || room >= minimum },
        lineGap = 0.dp,
        name = {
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
                    .testTagAsId("SendRecipientInput")
                    // Spoken while it is empty; what is in it is read out instead.
                    .semantics { if (field.text.isEmpty()) contentDescription = label }
                    .focusRequester(focusRequester)
                    .onFocusChanged {
                        if (focused && !it.isFocused) actions.onLeave()
                        focused = it.isFocused
                        onFocusChange(focused)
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
                                style = MaterialTheme.customTypography.textM.copy(
                                    color = MaterialTheme.customColors.fgSecondary,
                                    lineBreak = LineBreak.Heading,
                                ),
                                maxLines = Int.MAX_VALUE,
                                steps = HINT_STEPS,
                            )
                        }
                        input()
                    }
                },
            )
        },
        figures = {
            if (empty) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTagAsId("SendPaste")
                            .clip(RoundedCornerShape(Lit.ControlRadius))
                            .clickable(enabled = enabled, role = Role.Button) {
                                clipboard.getText()?.text?.takeIf { it.isNotBlank() }?.let(actions::onPaste)
                            }
                            .widthIn(min = 48.dp)
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        FittedText(
                            text = AnnotatedString(stringResource(R.string.send_paste)),
                            style = MaterialTheme.customTypography.textSBold.copy(color = MaterialTheme.neon.redText),
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                    FieldIcon(R.drawable.ic_scan_qr, stringResource(R.string.wallet_scan_recipient), "SendScan", enabled, actions::onScan)
                }
            } else {
                FieldIcon(R.drawable.ic_cross_24, stringResource(R.string.common_remove), "SendFieldClear", enabled) { actions.onClear() }
            }
        },
    )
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
    enabled: Boolean,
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
                        modifier = Modifier.testTagAsId("SendSwitchNetwork").heightIn(min = 48.dp),
                        size = Size.Small,
                        enabled = enabled && shown == notice,
                        variant = NeonVariant.Tertiary,
                        maxLines = Int.MAX_VALUE,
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
private fun RecipientLabel(modifier: Modifier = Modifier) {
    FittedText(
        text = AnnotatedString(stringResource(R.string.recipient_address)),
        style = MaterialTheme.customTypography.textSBold.copy(color = MaterialTheme.customColors.fgSecondary),
        modifier = modifier,
        maxLines = Int.MAX_VALUE,
    )
}

@Composable
private fun RecipientRow(
    item: SendRecipientItem,
    showFullAddress: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Lit.ControlRadius))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = Dimens.x1, vertical = Dimens.x1_2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountIcon(drawable = item.avatar, size = SendRecipientModel.AVATAR_SIZE_DP.dp)
        RecipientNames(item, Modifier.weight(1f).padding(start = 12.dp), showFullAddress = showFullAddress)
    }
}

/** An ambiguous abbreviation is never the only way to tell two offered recipients apart. */
@Composable
private fun RecipientNames(
    item: SendRecipientItem,
    modifier: Modifier = Modifier,
    showFullAddress: Boolean = false,
    expanded: Boolean = false,
) {
    Column(modifier) {
        item.name?.let {
            Text(
                text = it,
                style = MaterialTheme.customTypography.textMBold,
                color = MaterialTheme.customColors.fgPrimary,
                maxLines = if (expanded || showFullAddress) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // The expanded card has a full-width copy target below its name.
        if (expanded) return@Column
        if (showFullAddress) {
            FullAddress(item.address)
            return@Column
        }
        // Wrap the abbreviated address when needed so the suffix remains visible.
        val addressStyle = if (item.name == null) {
            MaterialTheme.customTypography.textM.copy(color = MaterialTheme.customColors.fgPrimary)
        } else {
            MaterialTheme.customTypography.textXS.copy(color = MaterialTheme.customColors.fgSecondary)
        }
        FittedText(
            text = AnnotatedString(shortAddress(item.address)),
            modifier = Modifier.semantics { contentDescription = item.address },
            style = addressStyle.copy(textDirection = TextDirection.Ltr, lineBreak = LineBreak.Heading),
            maxLines = Int.MAX_VALUE,
            steps = ADDRESS_STEPS,
        )
    }
}

@Composable
private fun FullAddress(address: String, modifier: Modifier = Modifier) {
    Text(
        address,
        modifier,
        style = MaterialTheme.customTypography.paragraphS.copy(
            fontFamily = FontFamily.Monospace,
            textDirection = TextDirection.Ltr,
        ),
        color = MaterialTheme.customColors.fgPrimary,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChosenRecipient(
    item: SendRecipientItem,
    compact: Boolean,
    enabled: Boolean,
    onClear: () -> Unit,
    onCopy: () -> Unit,
) {
    var expanded by remember(item.address) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val copy = stringResource(R.string.copy_to_clipboard)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = Dimens.x2, end = Dimens.x1_2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 56.dp)
                    .testTagAsId("AccountWithIcon")
                    .combinedClickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = stringResource(if (expanded) R.string.common_close else R.string.common_expand),
                        onClick = {
                            if (!expanded) focus.clearFocus()
                            expanded = !expanded
                        },
                        onLongClickLabel = copy,
                        onLongClick = onCopy,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AccountIcon(drawable = item.avatar, size = SendRecipientModel.AVATAR_SIZE_DP.dp)
                Column(Modifier.weight(1f).padding(horizontal = Dimens.x1, vertical = Dimens.x1_2)) {
                    RecipientLabel()
                    RecipientNames(item, expanded = expanded)
                }
                Icon(
                    painterResource(if (expanded) R.drawable.ic_chevron_up_rounded_16 else R.drawable.ic_chevron_down_rounded_16),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.neon.textSecondary,
                )
            }
            FieldIcon(R.drawable.ic_cross_24, stringResource(R.string.common_remove), "SendRecipientClear", enabled, onClear)
        }
        if (expanded) {
            Divider(Modifier.padding(horizontal = Dimens.x2), color = MaterialTheme.neon.hairline)
            Row(
                modifier = Modifier.fillMaxWidth().testTagAsId("SendRecipientCopy")
                    .clickable(enabled = enabled, role = Role.Button, onClickLabel = copy, onClick = onCopy)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = if (compact) 10.dp else Dimens.x2, vertical = Dimens.x1),
                horizontalArrangement = Arrangement.spacedBy(if (compact) Dimens.x1 else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FullAddress(item.address, Modifier.weight(1f))
                Icon(
                    painterResource(R.drawable.ic_copy_24),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.neon.redText,
                )
            }
        }
    }
}
