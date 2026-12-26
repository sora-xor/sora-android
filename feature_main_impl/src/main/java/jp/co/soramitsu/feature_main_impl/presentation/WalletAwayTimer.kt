package jp.co.soramitsu.feature_main_impl.presentation

import android.os.SystemClock

/**
 * Whether the wallet was off the screen long enough to ask for the PIN again.
 *
 * The time is the one since the phone started, which also runs while it sleeps: setting the date
 * neither delays the PIN nor brings it on. It is kept for the process and not for the screen,
 * since Android makes the screen anew when the theme, language, font or size changes while the
 * wallet is away, and the new one has to know how long that was. A new process asks for the PIN
 * at its start.
 */
internal class WalletAwayTimer(private val elapsed: () -> Long = SystemClock::elapsedRealtime) {
    private var leftAt: Long? = null

    /** The wallet left the screen. Until it is back the first time counts. */
    fun left() {
        if (leftAt == null) leftAt = elapsed()
    }

    /** The wallet is back: null when it had not left, otherwise whether the PIN is due. */
    fun returned(): Boolean? {
        val since = leftAt ?: return null
        leftAt = null
        // A time before the start cannot be measured, so it counts as too long.
        return elapsed() - since !in 0 until PIN_AFTER_MILLIS
    }

    companion object {
        const val PIN_AFTER_MILLIS = 5 * 60 * 1000L

        val shared = WalletAwayTimer()
    }
}
