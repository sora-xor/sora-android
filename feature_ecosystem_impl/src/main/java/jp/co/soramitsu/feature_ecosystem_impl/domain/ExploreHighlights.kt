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

package jp.co.soramitsu.feature_ecosystem_impl.domain

import java.math.BigDecimal
import java.math.MathContext
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider

/** What a token or a pool must hold, in dollars, to be on the Explore page. */
internal const val EXPLORE_MIN_LIQUIDITY = 1000
internal const val EXPLORE_MAX_TOKENS = 8
internal const val EXPLORE_MAX_POOLS = 12

/** The tokens and pools of the Explore page: the ones that hold the most, largest first. */
class ExploreHighlights(
    val tokens: List<EcoSystemToken>,
    val pools: List<BasicPoolData>,
    val pricesKnown: Boolean,
    /** No pool is stored yet and the chain is still being read: [pools] being empty says nothing. */
    val poolsPending: Boolean = false,
)

/**
 * Picks the page's rows out of the whole catalog. With prices, a row is ranked by the dollars it
 * holds and must hold [EXPLORE_MIN_LIQUIDITY]. Without them (the price indexer did not answer), it
 * is ranked by what the chain says is in the pools, counted in XOR; no price stored earlier is used.
 */
fun exploreHighlights(
    tokens: EcoSystemTokens,
    pools: List<BasicPoolData>,
    poolsPending: Boolean = false,
): ExploreHighlights =
    if (tokens.pricesKnown) {
        val minimum = BigDecimal(EXPLORE_MIN_LIQUIDITY)
        ExploreHighlights(
            tokens = tokens.tokens.largest(EXPLORE_MAX_TOKENS, { it.token.id }) { item ->
                item.liquidityFiat?.takeIf { it >= EXPLORE_MIN_LIQUIDITY }
            },
            pools = pools.largest(EXPLORE_MAX_POOLS, { it.key }) { pool -> pool.tvl?.takeIf { it >= minimum } },
            pricesKnown = true,
            poolsPending = poolsPending,
        )
    } else {
        val depths = poolDepths(pools)
        val held = tokenDepths(depths)
        ExploreHighlights(
            tokens = tokens.tokens.largest(EXPLORE_MAX_TOKENS, { it.token.id }) { held[it.token.id] },
            pools = depths.keys.largest(EXPLORE_MAX_POOLS, { it.key }, depths::get),
            pricesKnown = false,
            poolsPending = poolsPending,
        )
    }

/** Every pool, the one that holds the most first and those without a depth last; equal ones by their ids. */
internal fun deepestFirst(pools: List<BasicPoolData>): List<BasicPoolData> {
    val depths = poolDepths(pools)
    return pools.sortedWith(
        compareByDescending<BasicPoolData, BigDecimal?>(nullsFirst()) { depths[it] }.thenBy { it.key }
    )
}

/**
 * What each pool holds on both sides, in XOR: twice its base reserves at the base token's rate.
 * A pool that is empty, or whose base token cannot be traced to XOR, is left out.
 */
internal fun poolDepths(
    pools: List<BasicPoolData>,
    xorId: String = SubstrateOptionsProvider.feeAssetId,
): Map<BasicPoolData, BigDecimal> {
    val filled = pools.filter { it.baseReserves.signum() > 0 && it.targetReserves.signum() > 0 }
    val xorPools = filled.filter { it.baseToken.id == xorId }.associateBy { it.targetToken.id }
    val rates = filled.groupBy { it.baseToken.id }.mapValues { (base, ofBase) ->
        if (base == xorId) BigDecimal.ONE else xorPerBase(xorPools[base], ofBase, xorPools)
    }
    return buildMap {
        filled.forEach { pool ->
            rates[pool.baseToken.id]?.let { put(pool, TWO.multiply(pool.baseReserves).multiply(it, PRECISION)) }
        }
    }
}

/**
 * XOR for one base token: the ratio of its own XOR pool, or else through the token both it and XOR
 * are paired with, taking the one whose XOR pool holds the most.
 */
private fun xorPerBase(
    direct: BasicPoolData?,
    ofBase: List<BasicPoolData>,
    xorPools: Map<String, BasicPoolData>,
): BigDecimal? {
    if (direct != null) return direct.baseReserves.divide(direct.targetReserves, PRECISION)
    val (xorPool, basePool) = ofBase
        .mapNotNull { pool -> xorPools[pool.targetToken.id]?.let { it to pool } }
        .minWithOrNull(
            compareByDescending<Pair<BasicPoolData, BasicPoolData>> { it.first.baseReserves }
                .thenBy { it.first.targetToken.id }
        ) ?: return null
    return xorPool.baseReserves.divide(xorPool.targetReserves, PRECISION)
        .multiply(basePool.targetReserves.divide(basePool.baseReserves, PRECISION), PRECISION)
}

/** What each token holds over all its pools, in XOR: half of every pool it is a side of. */
internal fun tokenDepths(pools: Map<BasicPoolData, BigDecimal>): Map<String, BigDecimal> = buildMap {
    pools.forEach { (pool, depth) ->
        val half = depth.divide(TWO, PRECISION)
        val base = pool.baseToken.id
        val target = pool.targetToken.id
        put(base, this[base]?.add(half) ?: half)
        put(target, this[target]?.add(half) ?: half)
    }
}

private val TWO = BigDecimal(2)
private val PRECISION = MathContext.DECIMAL128

private val BasicPoolData.key: String get() = "${baseToken.id}/${targetToken.id}"

private class Ranked<T, V>(val item: T, val size: V, val id: String)

/** Keep only the page's eight or twelve rows. Equal values follow id order, then input order. */
private inline fun <T, V : Comparable<V>> Iterable<T>.largest(count: Int, id: (T) -> String, size: (T) -> V?): List<T> {
    val top = ArrayList<Ranked<T, V>>(count)
    for (item in this) {
        val value = size(item) ?: continue
        if (top.size == count && value < top.last().size) continue
        val key = id(item)
        var index = top.size
        while (index > 0) {
            val previous = top[index - 1]
            val comparison = value.compareTo(previous.size)
            if (comparison < 0 || (comparison == 0 && key >= previous.id)) break
            index--
        }
        if (index == count) continue
        if (top.size == count) top.removeAt(count - 1)
        top.add(index, Ranked(item, value, key))
    }
    return top.map { it.item }
}
