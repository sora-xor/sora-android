package jp.co.soramitsu.feature_referral_impl.domain

import java.math.BigDecimal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The network takes the fee first and lets everything that is left be used. */
class ReferralFundsTest {

    private val unit = BigDecimal("0.000000000000000001")
    private val terms = ReferralAmount("owner", 18, 3, BigDecimal("0.7"), BigDecimal("0.01"))

    @Test
    fun `the whole balance can pay for invitations and their fee`() {
        val needed = terms.fee + terms.amount
        assertTrue(terms.funded(bond = true, free = needed, reserved = BigDecimal.ZERO))
        assertFalse(terms.funded(bond = true, free = needed - unit, reserved = BigDecimal.ZERO))
    }

    @Test
    fun `a balance that is exactly the fee can take invitations back`() {
        assertTrue(terms.funded(bond = false, free = terms.fee, reserved = terms.amount))
        assertFalse(terms.funded(bond = false, free = terms.fee - unit, reserved = terms.amount))
        assertFalse(terms.funded(bond = false, free = terms.fee, reserved = terms.amount - unit))
    }
}
