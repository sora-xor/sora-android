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

package jp.co.soramitsu.common_wallet.domain.model

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token

enum class WithDesired(val backString: String) {
    INPUT("WithDesiredInput"),
    OUTPUT("WithDesiredOutput")
}

data class BasicPoolData(
    val baseToken: Token,
    val targetToken: Token,
    val baseReserves: BigDecimal,
    val targetReserves: BigDecimal,
    val totalIssuance: BigDecimal,
    val reserveAccount: String,
    val sbapy: Double?,
) {
    val fiatSymbol = baseToken.fiatSymbol
    // A pool snapshot is immutable. Ranking, searching and drawing the row can share its valuation.
    val tvl: BigDecimal? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val price = baseToken.fiatPrice ?: return@lazy null
        if (!price.isFinite() || price < 0.0 || baseReserves.signum() < 0 || targetReserves.signum() < 0) return@lazy null
        val doubled = price * 2
        // Keep the existing decimal representation where possible, even at the ranking threshold.
        val rate = if (doubled.isFinite()) doubled.toBigDecimal() else price.toBigDecimal().multiply(BigDecimal(2))
        rate.multiply(baseReserves)
    }
}

val List<BasicPoolData>.fiatSymbol: String
    get() {
        return getOrNull(0)?.fiatSymbol ?: OptionsProvider.fiatSymbol
    }
