package jp.co.soramitsu.common.presentation.compose.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import jp.co.soramitsu.common.R
import jp.co.soramitsu.common.presentation.WalletIssue
import jp.co.soramitsu.common.nexus.TairaSigningPolicy
import jp.co.soramitsu.common.presentation.WalletTransactionStatus
import jp.co.soramitsu.common.presentation.compose.neon.safemode.PendingCheckCard
import jp.co.soramitsu.common.presentation.walletIssue
import jp.co.soramitsu.common.presentation.walletTransactionStatus
import jp.co.soramitsu.ui_core.theme.customColors
import jp.co.soramitsu.ui_core.theme.customTypography

@Composable
fun walletStatusLabel(state: String, ambiguous: Boolean = false): String = stringResource(
    when (walletTransactionStatus(state, ambiguous)) {
        WalletTransactionStatus.CONFIRMED -> R.string.wallet_status_confirmed
        WalletTransactionStatus.FAILED -> R.string.wallet_status_failed
        WalletTransactionStatus.PENDING -> R.string.wallet_status_pending
        WalletTransactionStatus.CHECKING -> R.string.wallet_status_checking
    }
)

/**
 * What went wrong, in plain words, with Check again and the technical code on request.
 *
 * @param textStyle the message's style; a screen with notes in another style passes its own.
 */
@Composable
fun WalletErrorMessage(
    code: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
    onRecovery: (() -> Unit)? = null,
    textStyle: TextStyle = MaterialTheme.customTypography.paragraphS,
    balanceUnavailableShown: Boolean = false,
) {
    val issue = walletIssue(code)
    if (issue == WalletIssue.RECOVERY) {
        // U13 (design spec 9.2): an earlier transaction is still being checked. Information,
        // not an error: sending is paused so nothing is sent twice.
        PendingCheckCard(modifier = modifier, onOptions = onRecovery)
        return
    }
    var details by remember(code) { mutableStateOf(false) }
    Column(modifier = modifier) {
        val message = when (issue) {
            WalletIssue.RECOVERY -> R.string.safe_mode_pending_check
            WalletIssue.ADDRESS -> R.string.wallet_issue_address
            WalletIssue.AMOUNT -> R.string.wallet_issue_amount
            WalletIssue.BALANCE -> R.string.wallet_issue_balance
            WalletIssue.BALANCE_UNAVAILABLE -> R.string.balance_unavailable
            WalletIssue.QUOTE -> R.string.wallet_issue_quote
            WalletIssue.UNAVAILABLE -> R.string.wallet_issue_unavailable
            WalletIssue.CONNECTION -> R.string.wallet_issue_connection
        }
        if (issue != WalletIssue.BALANCE_UNAVAILABLE || !balanceUnavailableShown) {
            val explanation = when (code) {
                TairaSigningPolicy.DENIED -> R.string.nexus_key_denied
                TairaSigningPolicy.UNAVAILABLE -> R.string.nexus_key_policy_failed
                else -> message
            }
            Text(stringResource(explanation), color = MaterialTheme.customColors.statusError, style = textStyle)
        }
        if (onRetry != null) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.wallet_check_again)) }
        }
        TextButton(onClick = { details = !details }) {
            Text(stringResource(if (details) R.string.wallet_hide_details else R.string.wallet_technical_details))
        }
        if (details) Text(code, color = MaterialTheme.customColors.fgSecondary,
            style = MaterialTheme.customTypography.textS)
    }
}
