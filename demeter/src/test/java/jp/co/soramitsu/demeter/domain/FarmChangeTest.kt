package jp.co.soramitsu.demeter.domain

import java.math.BigDecimal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the farm editor turns a share of the pool tokens into. */
class FarmChangeTest {

    private val unit = BigDecimal("0.000000000000000001")
    private val hundred = BigDecimal("100")

    private fun same(expected: BigDecimal, actual: BigDecimal) = assertEquals("$expected and $actual", 0, expected.compareTo(actual))

    @Test
    fun `a change follows the target and an ended farm never grows`() {
        for (stake in listOf(BigDecimal.ZERO, unit, BigDecimal.TEN)) {
            assertEquals(FarmChange.DEPOSIT, farmChange(isRemoved = false, stake = stake, target = stake + unit))
            assertNull(farmChange(isRemoved = true, stake = stake, target = stake + unit))
            for (removed in listOf(false, true)) {
                assertNull(farmChange(removed, stake, stake))
                if (stake.signum() > 0) assertEquals(FarmChange.WITHDRAW, farmChange(removed, stake, stake - unit))
            }
        }
    }

    @Test
    fun `the editor opens with a share that is neither none nor all unless the stake is`() {
        same(BigDecimal.ZERO, farmOpeningShare(BigDecimal.ZERO, hundred))
        same(BigDecimal.ZERO, farmOpeningShare(BigDecimal.TEN, BigDecimal.ZERO))
        same(BigDecimal.ONE, farmOpeningShare(hundred, hundred))
        same(BigDecimal("0.0001"), farmOpeningShare(unit, hundred))
        same(BigDecimal("0.9999"), farmOpeningShare(hundred - unit, hundred))
        same(BigDecimal("0.149"), farmOpeningShare(BigDecimal("14.9"), hundred))
    }

    @Test
    fun `the target of a share is exact at both ends and the stake at the opening share`() {
        for (stake in listOf(BigDecimal.ZERO, unit, BigDecimal("14.9"), hundred - unit, hundred)) {
            val opening = farmOpeningShare(stake, hundred)
            same(stake, farmTarget(opening, opening, stake, hundred))
            if (opening.signum() != 0) same(BigDecimal.ZERO, farmTarget(opening, BigDecimal.ZERO, stake, hundred))
            if (opening.compareTo(BigDecimal.ONE) != 0) same(hundred, farmTarget(opening, BigDecimal.ONE, stake, hundred))
            for (share in listOf("0.00001", "0.25", "0.5", "0.99999").map(::BigDecimal)) {
                val target = farmTarget(opening, share, stake, hundred)
                assertTrue(target.signum() >= 0 && target <= hundred)
            }
        }
        // Rounded down to a whole unit, so no more than the share is ever staked.
        same(BigDecimal("0.333333333333333333"), farmTarget(BigDecimal.ZERO, BigDecimal("0.3333333333333333339"), BigDecimal.ZERO, BigDecimal.ONE))
    }
}
