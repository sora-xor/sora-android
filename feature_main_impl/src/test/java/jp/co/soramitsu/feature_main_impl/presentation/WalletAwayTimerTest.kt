package jp.co.soramitsu.feature_main_impl.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WalletAwayTimerTest {
    private var now = 1_000L
    private val timer = WalletAwayTimer { now }

    private fun awayFor(millis: Long): Boolean? {
        timer.left()
        now += millis
        return timer.returned()
    }

    @Test
    fun `the PIN is due from exactly five minutes on`() {
        assertEquals(false, awayFor(0))
        assertEquals(false, awayFor(299_999))
        assertEquals(true, awayFor(300_000))
        assertEquals(true, awayFor(Long.MAX_VALUE / 2))
    }

    @Test
    fun `a wallet that did not leave is not back`() {
        assertNull(timer.returned())
        timer.left()
        timer.returned()
        assertNull(timer.returned())
    }

    @Test
    fun `leaving again before the wallet was back does not start the time anew`() {
        timer.left()
        now += 299_000
        timer.left()
        now += 1_000

        assertEquals(true, timer.returned())
    }

    @Test
    fun `every absence is measured by itself`() {
        repeat(3) { assertEquals(false, awayFor(200_000)) }
    }

    @Test
    fun `a time before the start asks for the PIN`() {
        assertEquals(true, awayFor(-1))
    }
}
