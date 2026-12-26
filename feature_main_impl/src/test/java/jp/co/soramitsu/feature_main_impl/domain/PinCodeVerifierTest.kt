package jp.co.soramitsu.feature_main_impl.domain

import io.mockk.*
import jp.co.soramitsu.feature_account_api.domain.WalletPinVerifier
import jp.co.soramitsu.feature_account_api.domain.WalletPinLockedException
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PinCodeVerifierTest {
    private var tries = 0
    private var started = 0L
    private var startedElapsed = -1L
    private var clock = 1_900_000_000_000L
    private var uptime = 5_000_000L
    private val repository = mockk<UserRepository> {
        coEvery { retrievePin() } returns "123456"
        coEvery { retrievePinTriesUsed() } answers { tries }
        coEvery { retrieveTimerStartedTimestamp() } answers { started }
        coEvery { retrieveTimerStartedElapsed() } answers { startedElapsed }
        coEvery { savePinTriesUsed(any()) } coAnswers { tries = firstArg() }
        coEvery { saveTimerStartedTimestamp(any()) } coAnswers { started = firstArg() }
        coEvery { savePinTriesAndTimerStarted(any(), any(), any()) } coAnswers {
            tries = firstArg()
            started = secondArg()
            startedElapsed = thirdArg()
        }
        coEvery { resetTriesUsed() } coAnswers { tries = 0 }
        coEvery { resetTimerStartedTimestamp() } coAnswers { started = 0L; startedElapsed = -1L }
    }

    /** A new process on the same phone. */
    private fun verifier() = WalletPinVerifier(repository).also {
        it.now = { clock }
        it.elapsed = { uptime }
    }

    private suspend fun remainingAfter(pin: String): Long? =
        (runCatching { verifier().verify(pin) }.exceptionOrNull() as? WalletPinLockedException)?.remainingMillis

    @Test fun `a clock set back after a lock never keeps the right PIN out`() = runTest {
        repeat(3) { runCatching { verifier().verify("000000") } }
        assertEquals(3, tries)
        // The date was a year ahead when the PIN was locked, and is corrected now.
        clock -= 365L * 24 * 60 * 60_000L
        uptime += 60_000L
        assertTrue(verifier().verify("123456"))
        assertEquals(0, tries)
        assertEquals(0L, started)
        assertEquals(-1L, startedElapsed)
    }

    @Test fun `moving the clock forward does not lift a lock`() = runTest {
        repeat(3) { runCatching { verifier().verify("000000") } }
        clock += 24 * 60 * 60_000L
        uptime += 20_000L
        assertEquals(40_000L, remainingAfter("123456"))
        coVerify(exactly = 3) { repository.retrievePin() }
    }

    @Test fun `restarting the phone begins the step again once`() = runTest {
        repeat(3) { runCatching { verifier().verify("000000") } }
        clock += 24 * 60 * 60_000L
        uptime = 30_000L
        assertEquals(60_000L, remainingAfter("123456"))
        uptime += 50_000L
        assertEquals(10_000L, remainingAfter("123456"))
        uptime += 10_000L
        assertTrue(verifier().verify("123456"))
    }

    @Test fun `a lock saved by an earlier version is not extended and a stuck one is freed`() = runTest {
        tries = 4
        started = clock - 100_000L
        assertEquals(200_000L, remainingAfter("123456"))
        assertEquals(-1L, startedElapsed)
        coVerify(exactly = 0) { repository.savePinTriesAndTimerStarted(any(), any(), any()) }
        // A start later than now: the clock was set back before the update.
        started = clock + 365L * 24 * 60 * 60_000L
        assertEquals(300_000L, remainingAfter("123456"))
        assertEquals(clock, started)
        assertEquals(uptime, startedElapsed)
        uptime += 299_999L
        assertEquals(1L, remainingAfter("123456"))
        uptime += 1L
        assertTrue(verifier().verify("123456"))
    }

    @Test fun `a restarted step that cannot be saved is still locked`() = runTest {
        tries = 3
        started = clock + 1L
        coEvery { repository.savePinTriesAndTimerStarted(any(), any(), any()) } throws java.io.IOException("full")
        assertEquals(60_000L, remainingAfter("123456"))
        assertEquals(60_000L, verifier().lockRemainingMillis())
        coVerify(exactly = 0) { repository.retrievePin() }
    }

    @Test fun `invalid stored counts cannot wrap the shared budget`() = runTest {
        assertEquals(1, WalletPinVerifier.nextTries(Int.MIN_VALUE))
        assertEquals(Int.MAX_VALUE, WalletPinVerifier.nextTries(Int.MAX_VALUE))
        tries = Int.MAX_VALUE
        val verifier = WalletPinVerifier(repository)
        val error = runCatching { verifier.verify("000000") }.exceptionOrNull() as WalletPinLockedException
        assertEquals(1_800_000L, error.remainingMillis)
        assertEquals(Int.MAX_VALUE, tries)
        assertTrue(started > 0L)
        assertTrue(runCatching { verifier.verify("123456") }.exceptionOrNull() is WalletPinLockedException)
        coVerify(exactly = 1) { repository.retrievePin() }
    }

    @Test fun `parallel flows share the persistent budget and never compare PINs during lockout`() = runTest {
        val first = WalletPinVerifier(repository)
        val second = WalletPinVerifier(repository)
        (0..9).map { i -> async {
            runCatching { (if (i % 2 == 0) first else second).verify("654321") }
        } }.awaitAll()
        assertEquals(3, tries)
        coVerify(exactly = 3) { repository.retrievePin() }
        assertTrue(runCatching { WalletPinVerifier(repository).verify("123456") }
            .exceptionOrNull() is WalletPinLockedException)
        coVerify(exactly = 3) { repository.retrievePin() }
    }

    @Test fun `correct PIN resets budget after cooldown and next failure starts at one`() = runTest {
        tries = 3
        started = System.currentTimeMillis() - 61_000
        val verifier = WalletPinVerifier(repository)
        assertTrue(verifier.verify("123456"))
        assertEquals(0, tries)
        assertEquals(0L, started)
        assertFalse(verifier.verify("000000"))
        assertEquals(1, tries)
    }

    @Test fun `empty or unreadable stored PIN never authorizes`() = runTest {
        val verifier = WalletPinVerifier(repository)
        coEvery { repository.retrievePin() } returns ""
        assertFalse(verifier.verify(""))
        coEvery { repository.retrievePin() } throws IllegalStateException("fixture unavailable")
        assertTrue(runCatching { verifier.verify("123456") }.isFailure)
        coVerify(exactly = 0) { repository.resetTriesUsed() }
    }

    @Test fun `with no stored PIN an entry is refused without counting or locking`() = runTest {
        val verifier = WalletPinVerifier(repository)
        coEvery { repository.retrievePin() } returns ""
        repeat(5) { assertFalse(verifier.verify("123456")) }
        assertEquals(0, tries)
        assertEquals(0L, started)
        coVerify(exactly = 0) { repository.savePinTriesUsed(any()) }
        coVerify(exactly = 0) { repository.saveTimerStartedTimestamp(any()) }
        coVerify(exactly = 0) { repository.savePinTriesAndTimerStarted(any(), any(), any()) }
    }

    /** The app is stopped (killed) during a preferences edit: nothing of that edit is saved. */
    private class AppStopped : RuntimeException("APP_STOPPED")

    @Test fun `a stop while a locking wrong entry is saved never leaves the lock without its start`() = runTest {
        // Two wrong entries are saved; the third locks PIN entry. The app is stopped at the
        // first and then at the second preferences edit of that third entry.
        for (stopAt in 1..2) {
            tries = 2
            started = 0L
            var edits = 0
            fun edit(write: () -> Unit) {
                edits += 1
                if (edits == stopAt) throw AppStopped()
                write()
            }
            coEvery { repository.savePinTriesUsed(any()) } coAnswers {
                val value = firstArg<Int>()
                edit { tries = value }
            }
            coEvery { repository.saveTimerStartedTimestamp(any()) } coAnswers {
                val value = firstArg<Long>()
                edit { started = value }
            }
            coEvery { repository.savePinTriesAndTimerStarted(any(), any(), any()) } coAnswers {
                val count = firstArg<Int>()
                val at = secondArg<Long>()
                edit {
                    tries = count
                    started = at
                }
            }

            runCatching { WalletPinVerifier(repository).verify("000000") }

            // What the next start reads: a count that locks PIN entry always has its start
            // time, so the PIN screen runs the timer and no entry is compared meanwhile.
            assertFalse(
                "stop at edit $stopAt saved $tries wrong entries with no lock start",
                tries >= 3 && started == 0L,
            )
            if (tries >= 3) {
                assertTrue(
                    runCatching { WalletPinVerifier(repository).verify("123456") }
                        .exceptionOrNull() is WalletPinLockedException
                )
            } else {
                assertEquals(2, tries)
            }
        }
    }
}
