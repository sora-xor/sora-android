package jp.co.soramitsu.feature_referral_impl.domain

import java.math.BigDecimal
import java.math.BigInteger

/** A change invalidates the review. The user must see the new terms before another tap. */
class ReferralReviewChanged : IllegalArgumentException("Referral terms changed")

data class ReferralTarget(val owner: String, val address: String)

internal fun referralUnits(value: BigDecimal, precision: Int): BigInteger? {
    if (precision !in 0..255 || value.signum() < 0) return null
    return try {
        value.movePointRight(precision).toBigIntegerExact().takeIf { it.bitLength() <= 128 }
    } catch (_: ArithmeticException) {
        null
    }
}

internal fun fundedInvitations(reserved: BigDecimal, price: BigDecimal): Int {
    if (reserved.signum() <= 0 || price.signum() <= 0) return 0
    return reserved.divideToIntegralValue(price).min(Int.MAX_VALUE.toBigDecimal()).toInt()
}

/** The invitation price is distinct from the network fee for the selected operation. */
data class ReferralAmount(
    val owner: String,
    val precision: Int,
    val count: Int,
    val price: BigDecimal,
    val fee: BigDecimal,
) {
    val amount: BigDecimal = price.multiply(count.toBigDecimal())

    internal fun valid(): Boolean =
        owner.isNotBlank() && count > 0 && price.signum() > 0 && fee.signum() > 0 &&
            referralUnits(price, precision) != null && referralUnits(fee, precision) != null &&
            referralUnits(amount, precision) != null

    internal fun funded(bond: Boolean, free: BigDecimal, reserved: BigDecimal): Boolean {
        if (!valid() || referralUnits(free, precision) == null || referralUnits(reserved, precision) == null) {
            return false
        }
        // Keep the existing strict free-balance threshold. The fee is paid first.
        return if (bond) {
            free > fee + amount && referralUnits(reserved + amount, precision) != null
        } else {
            free > fee && reserved >= amount && referralUnits(free - fee + amount, precision) != null
        }
    }
}

// Each published action has its own identity, even if an edit restores the same value.
sealed interface ReferralAction {
    class Balance(val bond: Boolean, val terms: ReferralAmount) : ReferralAction
    class Activate(val target: ReferralTarget) : ReferralAction
}

/** Accessed only by the main-thread editor. An edit retires every earlier quote and prompt. */
internal class ReferralReviewGate {
    private var revision = Any()
    private var current: ReferralAction? = null
    private var pending: Any? = null

    fun invalidate(): Any {
        revision = Any()
        current = null
        pending = null
        return revision
    }

    fun isCurrent(edit: Any) = revision === edit

    fun publish(edit: Any, action: ReferralAction?): Boolean {
        if (!isCurrent(edit)) return false
        current = action
        return true
    }

    fun prompt(action: ReferralAction): Any? {
        if (current !== action) return null
        return Any().also { pending = it }
    }

    fun start(action: ReferralAction, ticket: Any?): Boolean {
        if (current !== action || (ticket != null && pending !== ticket)) return false
        pending = null
        return true
    }
}
