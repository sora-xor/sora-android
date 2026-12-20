package jp.co.soramitsu.feature_account_api.domain

import java.security.MessageDigest
import javax.inject.Inject
import jp.co.soramitsu.common.account.WalletMutationCoordinator
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository

class WalletPinLockedException(val remainingMillis: Long) : Exception("PIN_LOCKED")

/** Shared persistent attempt budget for wallet unlock and per-request signature approval. */
class WalletPinVerifier @Inject constructor(private val repository: UserRepository) {
    internal var now: () -> Long = System::currentTimeMillis

    suspend fun verify(pin: String): Boolean = WalletMutationCoordinator.withLock {
        val tries = repository.retrievePinTriesUsed().coerceAtLeast(0)
        val started = repository.retrieveTimerStartedTimestamp()
        val remaining = remainingMillis(tries, started, now())
        if (remaining > 0) throw WalletPinLockedException(remaining)
        val stored = repository.retrievePin()
        // With no PIN there is nothing to guess, so this is not a failed attempt. Counting it
        // would lock the keypad that creates the first PIN.
        if (stored.isEmpty()) return@withLock false
        if (MessageDigest.isEqual(stored.toByteArray(), pin.toByteArray())) {
            repository.resetTriesUsed()
            repository.resetTimerStartedTimestamp()
            true
        } else {
            val next = nextTries(tries)
            val lock = lockMillis(next)
            if (lock > 0) {
                // The count and the lock's start are saved in one edit: a stop between two
                // saves would leave the count without the start the lock timer runs from.
                repository.savePinTriesAndTimerStarted(next, now().coerceAtLeast(1L))
                throw WalletPinLockedException(lock)
            }
            repository.savePinTriesUsed(next)
            false
        }
    }

    companion object {
        /** Shared by unlock, signature approval and wallet repair. Saturate before adding. */
        fun nextTries(stored: Int): Int = stored.coerceIn(0, Int.MAX_VALUE - 1) + 1

        /** Subtract only ordered positive times. A clock rollback leaves at most one lock period. */
        fun remainingMillis(tries: Int, started: Long, now: Long): Long {
            if (started <= 0L) return 0L
            val duration = lockMillis(tries)
            if (now <= started) return duration
            return (duration - (now - started)).coerceAtLeast(0L)
        }

        fun lockMillis(tries: Int): Long = when {
            tries >= 6 -> 30 * 60_000L
            tries == 5 -> 15 * 60_000L
            tries == 4 -> 5 * 60_000L
            tries == 3 -> 60_000L
            else -> 0L
        }
    }
}
