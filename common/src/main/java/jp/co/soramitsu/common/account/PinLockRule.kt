package jp.co.soramitsu.common.account

/** [pinLockRemaining]: the whole step begins again now. The caller saves the new start. */
const val PIN_LOCK_RESTART = -1L

/** No uptime was saved with the start of a lock (earlier versions saved the clock only). */
const val PIN_LOCK_NO_ELAPSED = -1L

/**
 * What is left of a PIN lock of [lockMillis], or [PIN_LOCK_RESTART]. The one rule for the PIN
 * screen, signature approval, wallet repair and the recovery screen. All values are milliseconds.
 *
 * The phone's uptime decides ([startedElapsed], [nowElapsed]): it runs while the phone sleeps and
 * nobody can set it. An uptime below the saved one means that the phone restarted. The step then
 * begins again once, so a restart never shortens a lock. An uptime that is already past the saved
 * one after a restart is at most the time since the lock began, so that is never early either.
 *
 * A start saved without its uptime ([PIN_LOCK_NO_ELAPSED]) stays on the clock it was saved with.
 * If that clock was set back since, the start is in the future and would hold the lock until the
 * date is reached again: that step also begins again once.
 */
fun pinLockRemaining(
    lockMillis: Long,
    startedMillis: Long,
    startedElapsed: Long,
    nowMillis: Long,
    nowElapsed: Long,
): Long = when {
    lockMillis <= 0L -> 0L
    startedElapsed >= 0L ->
        if (nowElapsed < startedElapsed) PIN_LOCK_RESTART
        else (lockMillis - (nowElapsed - startedElapsed)).coerceAtLeast(0L)
    startedMillis <= 0L -> 0L
    nowMillis < startedMillis -> PIN_LOCK_RESTART
    else -> (lockMillis - (nowMillis - startedMillis)).coerceAtLeast(0L)
}
