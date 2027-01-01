package jp.co.soramitsu.feature_wallet_impl.presentation.cardshub

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.RadioButton
import androidx.compose.material.RadioButtonDefaults
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.nexus.NexusKeyAlgorithm
import jp.co.soramitsu.common.nexus.WalletNetworkDirectory
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.nexus.TairaSigningPolicy
import jp.co.soramitsu.common.presentation.compose.components.WalletSheet
import jp.co.soramitsu.common.presentation.compose.neon.NeonButton
import jp.co.soramitsu.common.presentation.compose.neon.NeonVariant
import jp.co.soramitsu.common.presentation.compose.theme.neon.neon
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusPortfolioBalance
import jp.co.soramitsu.ui_core.component.button.properties.Size
import jp.co.soramitsu.ui_core.theme.customTypography
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun NexusKeyPicker(
    balance: NexusPortfolioBalance,
    preview: suspend (NexusPortfolioBalance, NexusKeyAlgorithm) -> String,
    select: suspend (NexusPortfolioBalance, NexusKeyAlgorithm, String) -> Unit,
    loadPolicy: suspend () -> TairaSigningPolicy,
) = key(balance.walletId, balance.networkId, balance.address) {
    var open by rememberSaveable { mutableStateOf(false) }
    val palette = MaterialTheme.neon
    Row(
        Modifier.fillMaxWidth().testTag("NexusKeyPicker")
            .clickable(role = Role.Button) { open = true }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.nexus_key_title), style = MaterialTheme.customTypography.textXS, color = palette.textSecondary)
            Text(balance.keyAlgorithm.label, style = MaterialTheme.customTypography.textMBold, color = palette.textPrimary)
        }
        Text(stringResource(R.string.nexus_key_compare), style = MaterialTheme.customTypography.textSBold, color = palette.link)
    }
    if (open) NexusKeySheet(balance, preview, select, loadPolicy, onClose = { open = false })
}

@Composable
private fun NexusKeySheet(
    balance: NexusPortfolioBalance,
    preview: suspend (NexusPortfolioBalance, NexusKeyAlgorithm) -> String,
    select: suspend (NexusPortfolioBalance, NexusKeyAlgorithm, String) -> Unit,
    loadPolicy: suspend () -> TairaSigningPolicy,
    onClose: () -> Unit,
) {
    val palette = MaterialTheme.neon
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable { mutableStateOf(balance.keyAlgorithm) }
    var saving by remember { mutableStateOf(false) }
    val active = selected == balance.keyAlgorithm
    val taira = balance.networkId == WalletNetworkId.TAIRA
    var retry by remember { mutableIntStateOf(0) }
    var policy by remember(retry) { mutableStateOf<TairaSigningPolicy?>(null) }
    var lookupFailed by remember(retry) { mutableStateOf(false) }
    LaunchedEffect(retry) {
        if (taira) {
            try {
                policy = loadPolicy()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                lookupFailed = true
            }
        }
    }
    val checking = taira && policy == null && !lookupFailed
    val allowed = selected.canSelect(balance.networkId, policy)
    val pending = balance.unsettledTransfers > 0 || balance.recoveryPendingTransactions.isNotEmpty()
    // Key both the data and the request. A slow derivation never enables Apply for another choice.
    var address by remember(selected, allowed, retry) { mutableStateOf(balance.address.takeIf { active && allowed }) }
    var error by remember(selected, retry) { mutableStateOf<Int?>(null) }
    fun onFailure(failure: Exception) {
        error = failure.keyError()
        if (error == R.string.nexus_key_policy_failed || error == R.string.nexus_key_denied) {
            // Admission changed since the sheet opened. Drop the stale address and availability.
            policy = null
            lookupFailed = true
        }
    }
    LaunchedEffect(selected, allowed, retry) {
        if (allowed && !active) {
            try {
                address = preview(balance, selected)
            } catch (failure: Exception) {
                onFailure(failure)
            }
        }
    }
    WalletSheet(
        title = stringResource(R.string.nexus_key_title),
        onClose = onClose,
        dismissEnabled = !saving,
        footer = {
            val candidate = address
            val issue = when {
                !active && allowed && pending -> R.string.nexus_key_pending
                error != null -> error
                else -> null
            }
            if (issue != null) {
                Text(stringResource(issue), color = palette.error, style = MaterialTheme.customTypography.paragraphS,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            } else if (!active && allowed) {
                // Keep the destination visible next to the confirmation even on small screens.
                Text(
                    text = if (candidate == null) stringResource(R.string.common_loading)
                        else if (candidate.length <= 26) candidate else "${candidate.take(14)}…${candidate.takeLast(12)}",
                    color = palette.textPrimary,
                    style = MaterialTheme.customTypography.paragraphSBold.copy(textDirection = TextDirection.Ltr),
                    modifier = Modifier.align(Alignment.CenterHorizontally).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            NeonButton(
                modifier = Modifier.fillMaxWidth().testTag("NexusKeyApply"),
                variant = NeonVariant.Primary,
                size = Size.Large,
                enabled = !saving && (active || (allowed && candidate != null && !pending && error == null)),
                loading = saving,
                text = if (active || !allowed) stringResource(R.string.common_done)
                    else stringResource(R.string.nexus_key_use, selected.label),
                maxLines = 2,
            ) {
                if (active || !allowed) {
                    onClose()
                } else if (candidate != null && !saving) {
                    saving = true
                    val choice = selected
                    scope.launch {
                        try {
                            select(balance, choice, candidate)
                            // The network row now observes the new address and closes this sheet.
                            onClose()
                        } catch (failure: Exception) {
                            onFailure(failure)
                            saving = false
                        }
                    }
                }
            }
        },
    ) {
        Text(stringResource(R.string.nexus_key_scope, WalletNetworkDirectory.current.info(balance.networkId).name),
            style = MaterialTheme.customTypography.paragraphM, color = palette.textPrimary)
        if (!balance.networkLive) {
            Text(stringResource(R.string.nexus_production_address_notice),
                style = MaterialTheme.customTypography.paragraphSBold, color = palette.textPrimary)
        }
        val policyError = error == R.string.nexus_key_policy_failed || error == R.string.nexus_key_denied
        if (taira && (checking || lookupFailed || policyError ||
                NexusKeyAlgorithm.entries.any { !it.canSelect(balance.networkId, policy) })) {
            Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
                if (!policyError) {
                    Text(
                        text = stringResource(when {
                            checking -> R.string.nexus_key_checking
                            lookupFailed -> R.string.nexus_key_policy_failed
                            else -> R.string.nexus_key_admission
                        }),
                        color = palette.textPrimary,
                        style = MaterialTheme.customTypography.paragraphS,
                    )
                }
                if (!checking) {
                    Text(stringResource(R.string.wallet_check_again),
                        modifier = Modifier.testTag("NexusKeyRetry")
                            .clickable(enabled = !saving, role = Role.Button) { retry++ }
                            .padding(vertical = 14.dp),
                        color = palette.link, style = MaterialTheme.customTypography.textSBold)
                }
            }
        }
        Column(Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(20.dp)).background(palette.glassSolid)) {
            NexusKeyAlgorithm.entries.forEachIndexed { index, algorithm ->
                if (index > 0) Divider(color = palette.hairline)
                val available = algorithm.canSelect(balance.networkId, policy)
                val status = when {
                    !available && checking -> stringResource(R.string.common_loading)
                    !available -> stringResource(R.string.nexus_key_unavailable)
                    algorithm == balance.keyAlgorithm -> stringResource(R.string.nexus_key_active)
                    else -> null
                }
                KeyOption(algorithm, algorithm == selected, status, available && !saving) { selected = algorithm }
            }
        }
        val candidate = address
        if (allowed && selected != NexusKeyAlgorithm.ED25519) {
            Text(stringResource(if (candidate?.isTooLongForQr() == true) R.string.nexus_key_text_only else R.string.nexus_key_connect),
                color = palette.textPrimary, style = MaterialTheme.customTypography.paragraphS)
        }
        if (candidate != null) {
            KeyAddress(candidate)
        } else if (allowed && error == null) {
            Text(stringResource(R.string.common_loading), color = palette.textSecondary)
        }
        if (allowed) {
            Text(stringResource(R.string.nexus_key_restore), style = MaterialTheme.customTypography.paragraphS, color = palette.textSecondary)
        }
    }
}

private fun Exception.keyError(): Int = when {
    this is CancellationException -> throw this
    message == TairaSigningPolicy.DENIED -> R.string.nexus_key_denied
    message == TairaSigningPolicy.UNAVAILABLE -> R.string.nexus_key_policy_failed
    message == "NEXUS_KEY_TRANSFER_PENDING" -> R.string.nexus_key_pending
    message == "NEXUS_KEY_RESTORE_MISMATCH" -> R.string.nexus_key_legacy
    else -> R.string.nexus_key_error
}

@Composable
private fun KeyOption(
    algorithm: NexusKeyAlgorithm,
    selected: Boolean,
    status: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.neon
    val type = MaterialTheme.customTypography
    val tint by animateColorAsState(if (selected) palette.link.copy(alpha = .09f) else Color.Transparent)
    Row(
        Modifier.fillMaxWidth().background(tint).testTag("NexusKey.${algorithm.name}")
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(
            selectedColor = palette.link, unselectedColor = palette.textSecondary))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(listOfNotNull(algorithm.label, status).joinToString(" · "), style = type.textMBold, color = palette.textPrimary)
            Text(stringResource(when (algorithm) {
                NexusKeyAlgorithm.ED25519 -> R.string.nexus_key_ed
                NexusKeyAlgorithm.SECP256K1 -> R.string.nexus_key_secp
                NexusKeyAlgorithm.ML_DSA_65 -> R.string.nexus_key_ml65
                NexusKeyAlgorithm.ML_DSA_87 -> R.string.nexus_key_ml87
                NexusKeyAlgorithm.AIGIS -> R.string.nexus_key_aigis
                NexusKeyAlgorithm.BLS_NORMAL -> R.string.nexus_key_bls_normal
                NexusKeyAlgorithm.BLS_SMALL -> R.string.nexus_key_bls_small
                NexusKeyAlgorithm.SM2 -> R.string.nexus_key_sm2
                NexusKeyAlgorithm.GOST_256_A, NexusKeyAlgorithm.GOST_256_B, NexusKeyAlgorithm.GOST_256_C,
                NexusKeyAlgorithm.GOST_512_A, NexusKeyAlgorithm.GOST_512_B -> R.string.nexus_key_gost
            }), style = type.paragraphS, color = palette.textSecondary)
            Text(stringResource(R.string.nexus_key_sizes, algorithm.publicKeyBytes, algorithm.signatureBytes),
                style = type.paragraphXS, color = if (selected) palette.link else palette.textSecondary)
        }
    }
}

/** Minamoto addresses hold the whole key; Taira's have one length for every algorithm. */
internal fun String.isTooLongForQr() = length > 160

internal fun String.shortKeyAddress() = if (length > 80) "${take(22)}…${takeLast(18)}" else this

@Composable
internal fun KeyAddress(address: String) {
    var expanded by remember(address) { mutableStateOf(false) }
    val palette = MaterialTheme.neon
    Column {
        Text(stringResource(R.string.account_address), color = palette.textSecondary, style = MaterialTheme.customTypography.textXSBold)
        Text(if (expanded) address else address.shortKeyAddress(), modifier = Modifier.testTag("NexusKeyAddress"),
            color = palette.textPrimary, style = MaterialTheme.customTypography.paragraphS.copy(textDirection = TextDirection.Ltr))
        if (address.length > 80) {
            Text(stringResource(if (expanded) R.string.nexus_key_hide_full else R.string.nexus_key_show_full),
                modifier = Modifier.clickable(role = Role.Button) { expanded = !expanded }.padding(vertical = 14.dp),
                color = palette.link, style = MaterialTheme.customTypography.textSBold)
        }
    }
}

@Composable
internal fun NexusLongAddressScreen(
    balance: NexusPortfolioBalance,
    scrollState: ScrollState,
    onCopy: (String) -> Boolean,
) {
    val palette = MaterialTheme.neon
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Column(Modifier.weight(1f).verticalScroll(scrollState), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(networkLabel(balance.networkId), style = MaterialTheme.customTypography.headline2, color = palette.textPrimary)
            if (!balance.networkLive) {
                Text(stringResource(R.string.nexus_production_address_notice), style = MaterialTheme.customTypography.paragraphMBold,
                    color = palette.textPrimary)
            }
            Text(stringResource(R.string.nexus_key_text_only), style = MaterialTheme.customTypography.paragraphM,
                color = palette.textSecondary)
            KeyAddress(balance.address)
        }
        NeonButton(modifier = Modifier.fillMaxWidth(), size = Size.Large, variant = NeonVariant.Primary,
            text = stringResource(R.string.receive_copy_address)) { onCopy(balance.address) }
    }
}
