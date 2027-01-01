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

package jp.co.soramitsu.feature_polkaswap_api.domain.model

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.PoolDex

data class SwapDetails(
    val amount: BigDecimal,
    val per1: BigDecimal,
    val per2: BigDecimal,
    val minmax: BigDecimal,
    val networkFee: BigDecimal,
    val dex: PoolDex,
    val swapRoute: List<String>? = null,
    /** Signed percentage change in tokens received per token spent, for display only. */
    val priceImpactPercent: BigDecimal? = null,
)

data class SwapQuote(
    val amount: BigDecimal,
    val route: List<String>? = null,
    val amountWithoutImpact: BigDecimal? = null,
) {
    /** With fixed output the quote is the cost, so compare its reciprocal. */
    fun priceImpactPercent(fixedInput: Boolean): BigDecimal? {
        val reference = amountWithoutImpact?.takeIf { it.signum() > 0 } ?: return null
        if (amount.signum() <= 0) return null
        val rate = if (fixedInput) amount.divide(reference, java.math.MathContext.DECIMAL128)
            else reference.divide(amount, java.math.MathContext.DECIMAL128)
        return (rate - BigDecimal.ONE).movePointRight(2)
    }
}
