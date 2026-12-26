package jp.co.soramitsu.common.hashi

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Amount rules of the bridge, as the pallet applies them (`ethBridge` `OutgoingTransfer::validate`,
 * `IncomingRequest::try_from_contract_event`, `convert_precision`).
 *
 * - Outgoing assets with a registered token (`Sidechain`, `SidechainOwned`): the SORA amount is
 *   converted to the token's Ethereum decimals (`OutgoingTransfer::sidechain_amount`). For
 *   `Sidechain` the pallet refuses digits below those decimals with `NonZeroDust`; for
 *   `SidechainOwned` it skips that check and would drop them. The wallet refuses such an input
 *   for both; it never rounds or truncates an amount the person typed.
 * - `Thischain` assets are not converted: the Ethereum amount is the SORA amount times the
 *   denomination factor (1 except TBCD).
 * - Incoming: the Ethereum amount is divided by the denomination factor and, for `Sidechain`
 *   assets, converted to SORA precision. Both drop a remainder; the wallet only accepts amounts
 *   for which nothing is dropped and the SORA credit is not zero.
 */
object HashiAmounts {

    private val U128_MAX = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
    private val U256_MAX = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)

    fun pow10(exponent: Int): BigInteger {
        require(exponent in 0..80) { "HASHI_EXPONENT_INVALID" }
        return BigInteger.TEN.pow(exponent)
    }

    /** The smallest step of an outgoing SORA amount (in SORA units). */
    fun outgoingStep(asset: HashiBridgeAsset): BigInteger =
        if (asset.kind != HashiAssetKind.THISCHAIN && asset.soraPrecision > asset.ethDecimals) {
            pow10(asset.soraPrecision - asset.ethDecimals)
        } else {
            BigInteger.ONE
        }

    /** Decimal places an outgoing amount may have. */
    fun outgoingScale(asset: HashiBridgeAsset): Int =
        if (asset.kind != HashiAssetKind.THISCHAIN) minOf(asset.soraPrecision, asset.ethDecimals) else asset.soraPrecision

    fun hasOutgoingDust(soraAmount: BigInteger, asset: HashiBridgeAsset): Boolean =
        soraAmount.mod(outgoingStep(asset)).signum() != 0

    /** Largest whole step count that both the SORA debit and Ethereum payout can represent. */
    fun maximumOutgoing(spendable: BigInteger, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger {
        val step = outgoingStep(asset)
        val payout = expectedEthAmount(step, asset, denominationFactor)
        val steps = spendable.max(BigInteger.ZERO).min(U128_MAX).divide(step).min(U256_MAX.divide(payout))
        return steps.multiply(step)
    }

    /** The amount on the sheet must be an exact, positive debit and yield a uint256 payout. */
    fun outgoingPayout(soraAmount: BigInteger, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger? {
        if (soraAmount.signum() <= 0 || soraAmount > U128_MAX || hasOutgoingDust(soraAmount, asset)) return null
        return expectedEthAmount(soraAmount, asset, denominationFactor).takeIf { it <= U256_MAX }
    }

    /** Typed amounts must fit exactly. Only the Max action rounds down. */
    fun outgoingUnits(amount: BigDecimal, asset: HashiBridgeAsset, denominationFactor: BigInteger = BigInteger.ONE): BigInteger? {
        if (amount.signum() <= 0 || decimalsOf(amount) > outgoingScale(asset)) return null
        val units = amount.movePointRight(asset.soraPrecision).toBigIntegerExact()
        return units.takeIf { outgoingPayout(it, asset, denominationFactor) != null }
    }

    /** Both base-unit amounts of an exact deposit, in Ethereum then SORA units. */
    fun incomingAmounts(amount: BigDecimal, asset: HashiBridgeAsset, denominationFactor: BigInteger): Pair<BigInteger, BigInteger>? {
        if (amount.signum() <= 0 || decimalsOf(amount) > asset.ethDecimals) return null
        val units = amount.movePointRight(asset.ethDecimals).toBigIntegerExact()
        val credit = incomingSoraAmount(units, asset, denominationFactor) ?: return null
        return units to credit
    }

    fun incomingUnits(amount: BigDecimal, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger? =
        incomingAmounts(amount, asset, denominationFactor)?.first

    /** Significant decimal places of [amount] (trailing zeros do not count). */
    fun decimalsOf(amount: BigDecimal): Int = maxOf(0, amount.stripTrailingZeros().scale())

    /**
     * The Ethereum amount an outgoing transfer is expected to pay, for display only. The claim
     * itself always uses the amount the chain approved, never this.
     */
    fun expectedEthAmount(soraAmount: BigInteger, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger {
        require(denominationFactor.signum() > 0) { "HASHI_DENOMINATION_INVALID" }
        // The pallet converts every asset with a registered token, owned ones included.
        val converted = if (asset.kind != HashiAssetKind.THISCHAIN) {
            convertPrecision(asset.soraPrecision, asset.ethDecimals, soraAmount).first
        } else {
            soraAmount
        }
        return converted.multiply(denominationFactor)
    }

    /** The smallest step of an incoming Ethereum amount (in token units) that loses nothing. */
    fun incomingStep(asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger {
        require(denominationFactor.signum() > 0) { "HASHI_DENOMINATION_INVALID" }
        val precisionStep = if (asset.kind == HashiAssetKind.SIDECHAIN && asset.ethDecimals > asset.soraPrecision) {
            pow10(asset.ethDecimals - asset.soraPrecision)
        } else {
            BigInteger.ONE
        }
        return denominationFactor.multiply(precisionStep)
    }

    /**
     * Largest deposit in token units after reserving gas. Each exact step must fit both
     * before and after SORA converts its precision. Only Max rounds down, never typed input.
     */
    fun maximumIncoming(spendable: BigInteger, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger {
        val step = incomingStep(asset, denominationFactor)
        if (spendable.signum() <= 0) return BigInteger.ZERO
        val denominated = step.divide(denominationFactor)
        val credit = if (asset.kind == HashiAssetKind.SIDECHAIN) outgoingStep(asset) else BigInteger.ONE
        val steps = spendable.min(U256_MAX).divide(step).min(U128_MAX.divide(denominated)).min(U128_MAX.divide(credit))
        return steps.multiply(step)
    }

    /**
     * The SORA amount an Ethereum deposit of [ethAmount] credits. Null when the pallet would drop
     * part of it, credit nothing, or exceed u128 before or after precision conversion.
     */
    fun incomingSoraAmount(ethAmount: BigInteger, asset: HashiBridgeAsset, denominationFactor: BigInteger): BigInteger? {
        if (ethAmount.signum() <= 0 || ethAmount > U256_MAX) return null
        if (ethAmount.mod(incomingStep(asset, denominationFactor)).signum() != 0) return null
        val denominated = ethAmount.divide(denominationFactor)
        if (denominated > U128_MAX) return null
        val sora = if (asset.kind == HashiAssetKind.SIDECHAIN) {
            convertPrecision(asset.ethDecimals, asset.soraPrecision, denominated).first
        } else {
            denominated
        }
        return sora.takeIf { it.signum() > 0 && it <= U128_MAX }
    }

    /** The pallet's `convert_precision`: (converted, dropped remainder). */
    fun convertPrecision(from: Int, to: Int, amount: BigInteger): Pair<BigInteger, BigInteger> = when {
        from == to -> amount to BigInteger.ZERO
        from < to -> amount.multiply(pow10(to - from)) to BigInteger.ZERO
        else -> {
            val step = pow10(from - to)
            val converted = amount.divide(step)
            converted to amount.subtract(converted.multiply(step))
        }
    }

    fun fromUnits(units: BigInteger, decimals: Int): BigDecimal = BigDecimal(units, decimals)
}
