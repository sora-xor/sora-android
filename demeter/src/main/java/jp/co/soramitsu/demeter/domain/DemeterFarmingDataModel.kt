/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.demeter.domain

import java.math.BigDecimal
import java.math.RoundingMode
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.StringTriple

data class DemeterFarmingPool(
    val tokenBase: Token,
    val tokenTarget: Token,
    val tokenReward: Token,
    val apr: Double,
    val amount: BigDecimal,
    val amountReward: BigDecimal,
)

data class DemeterFarmingBasicPool(
    val tokenBase: Token,
    val tokenTarget: Token,
    val tokenReward: Token,
    val apr: Double,
    val tvl: BigDecimal,
    val fee: Double,
    /** The farm ended: it takes no new stake and pays no new reward, but a stake can leave it and its rewards be claimed. */
    val isRemoved: Boolean = false,
)

/**
 * The farm of a stake the farm list does not have. Whether it still takes stakes is not known, so it
 * only lets the stake out.
 */
fun DemeterFarmingPool.endedFarm() =
    DemeterFarmingBasicPool(tokenBase, tokenTarget, tokenReward, 0.0, BigDecimal.ZERO, 0.0, isRemoved = true)

enum class FarmChange { DEPOSIT, WITHDRAW }

/**
 * What turns [stake] into [target] pool tokens in a farm; null when there is nothing to sign.
 * An ended farm lets a stake out and never takes one: the chain refuses a deposit there.
 */
fun farmChange(isRemoved: Boolean, stake: BigDecimal, target: BigDecimal): FarmChange? = when {
    target < stake -> FarmChange.WITHDRAW
    target > stake && !isRemoved -> FarmChange.DEPOSIT
    else -> null
}

/**
 * The share of the pool tokens, 0 to 1, the farm editor opens with. Only no stake is 0 and only
 * everything is 1, so those two always mean a change for any other stake, however small.
 */
fun farmOpeningShare(stake: BigDecimal, owned: BigDecimal): BigDecimal = when {
    owned.signum() <= 0 || stake.signum() <= 0 -> BigDecimal.ZERO
    stake >= owned -> BigDecimal.ONE
    else -> stake.divide(owned, FARM_UNITS, RoundingMode.DOWN).coerceIn(BigDecimal("0.0001"), BigDecimal("0.9999"))
}

/**
 * The pool tokens the farm holds once [share] is confirmed. The share the editor opened with is the
 * stake itself, 0 is nothing and 1 is everything; the rest is rounded down to a whole unit. A
 * difference of 0.001% of the pool tokens is the slider's own, not a choice.
 */
fun farmTarget(opening: BigDecimal, share: BigDecimal, stake: BigDecimal, owned: BigDecimal): BigDecimal {
    if (share.compareTo(opening) == 0) return stake
    if (share.signum() <= 0) return BigDecimal.ZERO
    if (share >= BigDecimal.ONE) return owned
    val target = (owned * share).setScale(FARM_UNITS, RoundingMode.DOWN)
    return if ((target - stake).abs() <= owned.movePointLeft(5)) stake else target
}

private const val FARM_UNITS = 18

fun DemeterFarmingBasicPool.isFilterMatch(filter: String): Boolean {
    val t1 = tokenBase.name.lowercase().contains(filter.lowercase()) ||
        tokenBase.symbol.lowercase().contains(filter.lowercase()) ||
        tokenBase.id.lowercase().contains(filter.lowercase())
    val t2 = tokenTarget.name.lowercase().contains(filter.lowercase()) ||
        tokenTarget.symbol.lowercase().contains(filter.lowercase()) ||
        tokenTarget.id.lowercase().contains(filter.lowercase())
    val t3 = tokenReward.name.lowercase().contains(filter.lowercase()) ||
        tokenReward.symbol.lowercase().contains(filter.lowercase()) ||
        tokenReward.id.lowercase().contains(filter.lowercase())
    return t1 || t2 || t3
}

fun DemeterFarmingBasicPool.ids() = StringTriple(this.tokenBase.id, this.tokenTarget.id, this.tokenReward.id)
