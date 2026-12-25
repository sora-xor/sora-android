package jp.co.soramitsu.common.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinLockRuleTest {
    private val lock = 60_000L

    @Test
    fun `uptime decides within one boot whatever the clock says`() {
        for (now in listOf(Long.MIN_VALUE, 0L, 1L, 1_000L, Long.MAX_VALUE)) {
            assertEquals(60_000L, pinLockRemaining(lock, 1_000L, 5_000L, now, 5_000L))
            assertEquals(40_000L, pinLockRemaining(lock, 1_000L, 5_000L, now, 25_000L))
            assertEquals(0L, pinLockRemaining(lock, 1_000L, 5_000L, now, 65_000L))
            assertEquals(0L, pinLockRemaining(lock, 1_000L, 5_000L, now, Long.MAX_VALUE))
        }
    }

    @Test
    fun `an uptime below the saved one begins the step again`() {
        assertEquals(PIN_LOCK_RESTART, pinLockRemaining(lock, 1_000L, 5_000L, Long.MAX_VALUE, 4_999L))
        assertEquals(PIN_LOCK_RESTART, pinLockRemaining(lock, 1_000L, 5_000L, 1_000L, 0L))
    }

    @Test
    fun `a start saved without the uptime stays on its clock`() {
        assertEquals(60_000L, pinLockRemaining(lock, 1_000L, PIN_LOCK_NO_ELAPSED, 1_000L, 7L))
        assertEquals(59_999L, pinLockRemaining(lock, 1_000L, PIN_LOCK_NO_ELAPSED, 1_001L, 7L))
        assertEquals(0L, pinLockRemaining(lock, 1_000L, PIN_LOCK_NO_ELAPSED, Long.MAX_VALUE, 7L))
        assertEquals(PIN_LOCK_RESTART, pinLockRemaining(lock, 1_000L, PIN_LOCK_NO_ELAPSED, 999L, 7L))
        assertEquals(0L, pinLockRemaining(lock, 0L, PIN_LOCK_NO_ELAPSED, 5L, 7L))
    }

    @Test
    fun `no lock and extreme values stay inside one step`() {
        assertEquals(0L, pinLockRemaining(0L, 1_000L, 5_000L, 0L, 0L))
        val values = listOf(Long.MIN_VALUE, -1L, 0L, 1L, lock, Long.MAX_VALUE)
        for (started in values) for (elapsed in values) for (now in values) for (uptime in values) {
            val left = pinLockRemaining(lock, started, elapsed, now, uptime)
            assertTrue("$started $elapsed $now $uptime: $left", left in -1L..lock)
        }
    }
}
