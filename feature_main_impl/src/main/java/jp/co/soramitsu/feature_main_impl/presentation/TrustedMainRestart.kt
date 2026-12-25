package jp.co.soramitsu.feature_main_impl.presentation

import jp.co.soramitsu.common.presentation.compose.neon.safemode.WalletSessionState

/**
 * A restart from inside the unlocked wallet (new language, new theme, added account) skips the
 * PIN once.
 *
 * The permission lives in this process and the next start uses it up. The intent's action alone
 * is not enough: the system keeps it in the task and delivers it again when the task comes back
 * from Recents, after process death or when the phone is turned, and that start has to ask for
 * the PIN. Nor is a permission that was not used up (a theme switch that changed nothing): once
 * the wallet is locked, no start passes the PIN by.
 */
internal object TrustedMainRestart {
    @Volatile
    private var granted: String? = null

    fun grant(action: String) {
        granted = action
    }

    fun consume(action: String?): Boolean {
        val expected = granted
        granted = null
        return expected != null && expected == action && WalletSessionState.unlocked.value
    }
}
