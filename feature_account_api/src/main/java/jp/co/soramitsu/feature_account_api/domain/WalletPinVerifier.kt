package jp.co.soramitsu.feature_account_api.domain

import android.os.SystemClock
import java.security.MessageDigest
import javax.inject.Inject
import jp.co.soramitsu.common.account.PIN_LOCK_RESTART
import jp.co.soramitsu.common.account.WalletMutationCoordinator
import jp.co.soramitsu.common.account.pinLockRemaining
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import kotlinx.coroutines.CancellationException

class WalletPinLockedException(val remainingMillis: Long) : Exception("PIN_LOCKED")

/** Shared persistent attempt budget for wallet unlock, per-request signature approval and repair. */
class WalletPinVerifier @Inject constructor(private val repository: UserRepository) {
    /** The clock and the uptime a lock is timed with ([pinLockRemaining]). Replaced in tests. */
    var now: () -> Long = System::currentTimeMillis
    var elapsed: () -> Long = SystemClock::elapsedRealtime

    suspend fun verify(pin: String): Boolean = WalletMutationCoordinator.withLock {
        val remaining = lockRemainingMillis()
        if (remaining > 0) throw WalletPinLockedException(remaining)
        val stored = repository.retrievePin()
        // With no PIN there is nothing to guess, so this is not a failed attempt. Counting it
        // would lock the keypad that creates the first PIN.
        if (stored.isEmpty()) return@withLock false
        if (MessageDigest.isEqual(stored.toByteArray(), pin.toByteArray())) {
            recordSuccess()
            true
        } else {
            val lock = recordFailure()
            if (lock > 0) throw WalletPinLockedException(lock)
            false
        }
    }

    /**
     * What is left of the current lock, 0 when PIN entry is open. Reads only, except when the
     * step has to begin again ([PIN_LOCK_RESTART]): its new start is then saved, once.
     */
    suspend fun lockRemainingMillis(): Long {
        val remaining = storedRemaining()
        if (remaining != PIN_LOCK_RESTART) return remaining
        return WalletMutationCoordinator.withLock {
            // Another flow can have begun the step again, or lifted the lock, meanwhile.
            val current = storedRemaining()
            if (current != PIN_LOCK_RESTART) return@withLock current
            val tries = repository.retrievePinTriesUsed()
            try {
                saveLock(tries)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Not saved (for example a full disk): still locked, and tried again next time.
            }
            lockMillis(tries)
        }
    }

    /** Counts a wrong entry. Returns the lock it begins, or 0. Call under the wallet lock. */
    suspend fun recordFailure(): Long {
        val tries = nextTries(repository.retrievePinTriesUsed())
        val lock = lockMillis(tries)
        if (lock > 0) saveLock(tries) else repository.savePinTriesUsed(tries)
        return lock
    }

    /** A right entry ends the count and the lock. Call under the wallet lock. */
    suspend fun recordSuccess() {
        repository.resetTriesUsed()
        repository.resetTimerStartedTimestamp()
    }

    private suspend fun storedRemaining(): Long = pinLockRemaining(
        lockMillis = lockMillis(repository.retrievePinTriesUsed()),
        startedMillis = repository.retrieveTimerStartedTimestamp(),
        startedElapsed = repository.retrieveTimerStartedElapsed(),
        nowMillis = now(),
        nowElapsed = elapsed(),
    )

    /**
     * The count and the lock's start are saved in one edit: a stop between two saves would
     * leave the count without the start the lock timer runs from.
     */
    private suspend fun saveLock(tries: Int) =
        repository.savePinTriesAndTimerStarted(tries, now().coerceAtLeast(1L), elapsed().coerceAtLeast(0L))

    companion object {
        /** Shared by unlock, signature approval and wallet repair. Saturate before adding. */
        fun nextTries(stored: Int): Int = stored.coerceIn(0, Int.MAX_VALUE - 1) + 1

        fun lockMillis(tries: Int): Long = when {
            tries >= 6 -> 30 * 60_000L
            tries == 5 -> 15 * 60_000L
            tries == 4 -> 5 * 60_000L
            tries == 3 -> 60_000L
            else -> 0L
        }
    }
}
