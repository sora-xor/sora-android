package jp.co.soramitsu.sora.irohaconnect

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import jp.co.soramitsu.common.R
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.irohaconnect.IrohaConnectBridgeTransfer
import jp.co.soramitsu.common.irohaconnect.IrohaConnectSigningKind
import jp.co.soramitsu.common.presentation.compose.neon.FilledButton
import jp.co.soramitsu.ui_core.component.button.properties.Order
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.lit.litContentWidth
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlinx.coroutines.delay

/** Shares the wallet's typography, surfaces, theme preference and action hierarchy. */
@Composable
fun IrohaConnectScreen(
    state: IrohaConnectUiState,
    onApprovePairing: () -> Unit,
    onRejectPairing: () -> Unit,
    onApproveSigning: () -> Unit,
    onRejectSigning: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.customColors.bgPage)
            .windowInsetsPadding(WindowInsets.safeDrawing).litContentWidth()
            .verticalScroll(rememberScrollState()).padding(24.dp)
            .testTag("iroha_connect_root"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text("SORA · Connect", style = MaterialTheme.customTypography.headline2,
            color = MaterialTheme.customColors.fgPrimary)
        if (state.phase == IrohaConnectUiPhase.CONNECTED || state.phase == IrohaConnectUiPhase.CLOSED ||
            state.phase == IrohaConnectUiPhase.ERROR
        ) {
            state.signingPublicKey?.let { key ->
                Detail(stringResource(R.string.wallet_connect_signing_key), key)
            }
        }
        when (state.phase) {
            IrohaConnectUiPhase.PAIRING -> state.pairing?.let { review ->
                Title(stringResource(R.string.wallet_connect_to_app, review.appName))
                Body(stringResource(R.string.wallet_connect_intro))
                Detail(stringResource(R.string.wallet_connect_application), review.appUrl ?: stringResource(R.string.wallet_connect_missing_website))
                Detail(stringResource(R.string.wallet_connect_network), review.networkName)
                Detail(stringResource(R.string.wallet_connect_account), "${state.accountName}\n${state.accountAddress}")
                val methods = review.permissions?.methods.orEmpty()
                Detail(stringResource(R.string.wallet_connect_access), buildList {
                    add(stringResource(R.string.wallet_connect_view_address))
                    if ("sign_raw" in methods) add(stringResource(R.string.wallet_connect_request_messages))
                    if ("sign_transaction" in methods) {
                        add(stringResource(R.string.wallet_connect_request_transactions))
                        if (review.hasBridge) add(stringResource(R.string.wallet_connect_request_bridge))
                    }
                }.joinToString("\n"))
                review.permissions?.resources?.takeIf { it.isNotEmpty() }?.let {
                    Detail(stringResource(R.string.wallet_connect_scopes), it.joinToString("\n"))
                }
                Body(stringResource(R.string.wallet_connect_transaction_block_notice))
                var details by remember(review.sessionFingerprint) { mutableStateOf(false) }
                TextButton(onClick = { details = !details }) { Text(if (details) stringResource(R.string.wallet_connect_hide_session) else stringResource(R.string.wallet_connect_session_details)) }
                if (details) Detail(stringResource(R.string.wallet_connect_fingerprint), review.sessionFingerprint.chunked(4).joinToString(" "))
                Approval(stringResource(R.string.wallet_connect_action_connect), "approve_pairing", review.sessionFingerprint, onApprovePairing)
                TextButton(onClick = onRejectPairing, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.wallet_connect_action_decline)) }
            }
            IrohaConnectUiPhase.SIGNING -> state.signing?.let { request ->
                val readable = request.readableMessage.takeIf { request.isReviewable }
                val transfer = request.bridgeTransfer.takeIf { request.isReviewable }
                Title(stringResource(when {
                    transfer != null -> R.string.wallet_connect_bridge_title
                    readable == null -> R.string.wallet_connect_unsupported_title
                    request.kind == IrohaConnectSigningKind.TRANSACTION -> R.string.wallet_connect_trade_title
                    else -> R.string.wallet_connect_auth_title
                }))
                Detail(stringResource(R.string.wallet_connect_application), state.appName)
                Detail(stringResource(R.string.wallet_connect_network), state.networkName)
                Detail(stringResource(R.string.wallet_connect_account), "${state.accountName}\n${state.accountAddress}")
                if (transfer != null) {
                    BridgeTransfer(transfer)
                    Approval(stringResource(R.string.wallet_connect_action_sign), "approve_signing", request.requestToken, onApproveSigning)
                } else if (readable == null) {
                    Body(if (request.kind == IrohaConnectSigningKind.TRANSACTION)
                        stringResource(R.string.wallet_connect_unsupported_transaction)
                    else stringResource(R.string.wallet_connect_unsupported_message))
                } else {
                    request.domainTag?.let { Detail(stringResource(R.string.wallet_connect_scope), it) }
                    Body(stringResource(R.string.wallet_connect_signature_warning))
                    SelectionContainer {
                        Text(readable, modifier = Modifier.fillMaxWidth()
                            .background(MaterialTheme.customColors.bgSurface).padding(16.dp),
                            style = MaterialTheme.customTypography.paragraphM,
                            color = MaterialTheme.customColors.fgPrimary,
                            fontFamily = FontFamily.Monospace)
                    }
                    Approval(stringResource(R.string.wallet_connect_action_sign), "approve_signing", request.requestToken, onApproveSigning)
                }
                TextButton(onClick = onRejectSigning, modifier = Modifier.fillMaxWidth()
                    .testTag("reject_signing")) { Text(stringResource(R.string.wallet_connect_action_reject)) }
                var details by remember(request.requestToken) { mutableStateOf(false) }
                TextButton(onClick = { details = !details }) { Text(if (details) stringResource(R.string.wallet_connect_hide_technical) else stringResource(R.string.wallet_connect_technical)) }
                if (details) {
                    transfer?.let { Detail(stringResource(R.string.wallet_connect_bridge_revision), it.routeRevision.toString()) }
                    Detail(stringResource(R.string.wallet_connect_payload_size), stringResource(R.string.wallet_connect_byte_count, request.byteLength))
                    Detail(stringResource(R.string.wallet_connect_payload_hex), request.payloadPreviewHex)
                }
            }
            IrohaConnectUiPhase.ERROR, IrohaConnectUiPhase.CLOSED -> {
                Title(if (state.phase == IrohaConnectUiPhase.ERROR) stringResource(R.string.wallet_connect_stopped) else stringResource(R.string.wallet_connect_closed))
                Body(state.error ?: state.message.ifBlank { stringResource(R.string.wallet_connect_reading) })
                PrimaryAction(stringResource(R.string.wallet_connect_done), "terminal_action", onClose)
            }
            else -> {
                Title(when (state.phase) {
                    IrohaConnectUiPhase.CONNECTED -> stringResource(R.string.wallet_connected_to_app, state.appName)
                    IrohaConnectUiPhase.AUTHORIZING -> stringResource(R.string.wallet_connect_confirming)
                    IrohaConnectUiPhase.WAITING_FOR_APP -> stringResource(R.string.wallet_connect_waiting)
                    else -> stringResource(R.string.wallet_connect_connecting)
                })
                Body(state.message.ifBlank { stringResource(R.string.wallet_connect_reading) })
                if (state.accountAddress.isNotBlank()) {
                    Detail(stringResource(R.string.wallet_connect_network), state.networkName)
                    Detail(stringResource(R.string.wallet_connect_account), "${state.accountName}\n${state.accountAddress}")
                }
                TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()
                    .testTag("close_session")) { Text(stringResource(R.string.wallet_connect_action_close)) }
            }
        }
        if (state.phase != IrohaConnectUiPhase.ERROR && state.phase != IrohaConnectUiPhase.CLOSED) {
            // Below the actions, so that it moves none of them.
            state.notice?.let { Text(it, modifier = Modifier.testTag("connect_notice").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.customTypography.paragraphM, color = MaterialTheme.customColors.fgPrimary) }
        }
    }
}

/** Every value was decoded from the bytes that the wallet signs. */
@Composable
private fun BridgeTransfer(transfer: IrohaConnectBridgeTransfer) {
    Detail(stringResource(R.string.portfolio_amount), "${transfer.amount} ${transfer.symbol}")
    Detail(stringResource(R.string.wallet_connect_bridge_destination), transfer.destination)
    Detail(stringResource(R.string.wallet_connect_bridge_recipient), transfer.recipient)
    Detail(stringResource(R.string.wallet_connect_bridge_fee), "${transfer.maximumFee} XOR")
    if (transfer.isAboveFirstLimit) {
        Detail(stringResource(R.string.wallet_connect_bridge_limit),
            stringResource(R.string.wallet_connect_bridge_limit_value, transfer.symbol))
    }
    Body(stringResource(R.string.wallet_connect_signature_warning))
}

@Composable
private fun Title(value: String) = Text(value, style = MaterialTheme.customTypography.displayS,
    color = MaterialTheme.customColors.fgPrimary)

@Composable
private fun Body(value: String) = Text(value, style = MaterialTheme.customTypography.paragraphM,
    color = MaterialTheme.customColors.fgPrimary)

@Composable
private fun Detail(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.customTypography.textS,
            color = MaterialTheme.customColors.fgPrimary)
        SelectionContainer { Text(value, style = MaterialTheme.customTypography.paragraphM,
            color = MaterialTheme.customColors.fgPrimary) }
    }
}

/** Is enabled once the request has been in front for [REVIEW_MILLIS]. */
@Composable
private fun Approval(label: String, tag: String, request: String, onClick: () -> Unit) {
    val inFront = LocalWindowInfo.current.isWindowFocused
    var isReviewed by remember(request, inFront) { mutableStateOf(false) }
    LaunchedEffect(request, inFront) {
        if (inFront) {
            delay(REVIEW_MILLIS)
            isReviewed = true
        }
    }
    PrimaryAction(label, tag, onClick, enabled = isReviewed)
}

private const val REVIEW_MILLIS = 1_000L

@Composable
private fun PrimaryAction(label: String, tag: String, onClick: () -> Unit, enabled: Boolean = true) {
    FilledButton(modifier = Modifier.fillMaxWidth().testTag(tag), text = label,
        size = Size.Large, order = Order.PRIMARY, enabled = enabled, onClick = onClick)
}


/** Wallet PIN entry uses an in-app keypad; the PIN never reaches a third-party keyboard. */
@Composable
internal fun IrohaConnectPinDialog(
    error: String?,
    onCancel: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var pin by remember { mutableStateOf("") }
    androidx.compose.material.AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.account_repair_pin_label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("•".repeat(pin.length), modifier = Modifier.fillMaxWidth())
                if (error != null) Text(error, color = MaterialTheme.colors.error)
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "⌫")).forEach { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { digit ->
                            TextButton(
                                modifier = Modifier.weight(1f),
                                enabled = digit.isNotEmpty(),
                                onClick = {
                                    if (digit == "⌫") pin = pin.dropLast(1)
                                    else if (pin.length < 6) pin += digit
                                },
                            ) { Text(digit) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = pin.length == 4 || pin.length == 6, onClick = {
                val entered = pin
                pin = ""
                onConfirm(entered)
            }) { Text(stringResource(R.string.common_confirm)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) } },
    )
}
