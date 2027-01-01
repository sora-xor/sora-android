package jp.co.soramitsu.feature_ecosystem_impl.explore

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common_wallet.domain.model.BasicPoolData
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemToken
import jp.co.soramitsu.feature_ecosystem_impl.domain.EcoSystemTokens
import jp.co.soramitsu.feature_ecosystem_impl.domain.deepestFirst
import jp.co.soramitsu.feature_ecosystem_impl.domain.exploreHighlights
import jp.co.soramitsu.feature_ecosystem_impl.domain.poolDepths
import jp.co.soramitsu.feature_ecosystem_impl.domain.tokenDepths
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which tokens and pools reach the Explore page, and in which order, with exact amounts. */
class ExploreHighlightsTest {
    private val xor = SubstrateOptionsProvider.feeAssetId

    private fun token(id: String, price: Double? = null) = Token(id, "Token $id", id.uppercase(), 18, true, null, price, 0.0, "$")
    private fun pool(base: String, target: String, baseReserves: String, targetReserves: String, price: Double? = null) =
        BasicPoolData(token(base, price), token(target), BigDecimal(baseReserves), BigDecimal(targetReserves), BigDecimal.ONE, "reserve", null)

    private fun priced(vararg liquidity: Pair<String, Double?>) =
        EcoSystemTokens(liquidity.map { (id, dollars) -> EcoSystemToken(token(id), dollars) })
    private fun unpriced(vararg ids: String) = EcoSystemTokens(ids.map { EcoSystemToken(token(it), null) })

    private fun ids(pools: List<BasicPoolData>) = pools.map { it.baseToken.id to it.targetToken.id }
    private fun depths(vararg pools: BasicPoolData) =
        poolDepths(pools.toList()).entries.associate { (pool, depth) -> (pool.baseToken.id to pool.targetToken.id) to depth }
    private fun assertAmount(expected: String, actual: BigDecimal?) =
        assertTrue("expected $expected, was $actual", actual != null && BigDecimal(expected).compareTo(actual) == 0)

    // With prices

    @Test fun `bounded rankings match stable full sorts including cutoff ties and exact reserves`() {
        val rng = Random(509)
        repeat(30) {
            val entries = List(100) { index ->
                val id = "token-${rng.nextInt(24)}"
                val dollars = listOf(null, 0.0, 999.99, 1000.0, 2000.0, 2000.0000000000002, 4500.0).random(rng)
                EcoSystemToken(token(id).copy(name = "row-$index"), dollars)
            }
            val pools = entries.mapIndexed { index, item ->
                val reserve = listOf("499.99", "500", "500.01", "500.010000000000000001", "1000").random(rng)
                pool(xor, item.token.id, reserve, "1", 1.0).copy(reserveAccount = "row-$index")
            }
            val page = exploreHighlights(EcoSystemTokens(entries), pools)
            val tokensByLiquidity = entries.filter { (it.liquidityFiat ?: 0.0) >= 1000.0 }
                .sortedWith(compareByDescending<EcoSystemToken> { it.liquidityFiat }.thenBy { it.token.id })
            val poolsByLiquidity = pools.filter { it.tvl!! >= BigDecimal(1000) }
                .sortedWith(compareByDescending<BasicPoolData> { it.tvl }.thenBy { it.targetToken.id })
            assertEquals(tokensByLiquidity.take(8), page.tokens)
            assertEquals(poolsByLiquidity.take(12), page.pools)

            val unpriced = EcoSystemTokens(entries.map { EcoSystemToken(it.token, null) })
            val fallback = exploreHighlights(unpriced, pools)
            val depths = poolDepths(pools)
            val held = tokenDepths(depths)
            val tokensByDepth = unpriced.tokens.sortedWith(compareByDescending<EcoSystemToken> { held[it.token.id] }.thenBy { it.token.id })
            val poolsByDepth = depths.keys.sortedWith(compareByDescending<BasicPoolData> { depths[it] }.thenBy { it.targetToken.id })
            assertEquals(tokensByDepth.take(8), fallback.tokens)
            assertEquals(poolsByDepth.take(12), fallback.pools)
        }
    }

    @Test fun `invalid liquidity alone uses the reserve fallback while a real zero is a quote`() {
        val tokens = priced("a" to Double.NaN, "b" to Double.POSITIVE_INFINITY, "c" to -1.0)
        val page = exploreHighlights(tokens, listOf(pool(xor, "a", "3", "1", 100.0)))
        assertFalse(page.pricesKnown)
        assertTrue(tokens.tokens.all { it.liquidityFiat == null })
        assertEquals(listOf("a"), page.tokens.map { it.token.id })
        assertEquals(listOf(xor to "a"), ids(page.pools))
        assertTrue(priced("a" to 0.0).pricesKnown)
    }

    @Test fun `pool valuations are reused within a snapshot and recalculated on copy`() {
        val pool = pool(xor, "a", "15.000000000000000001", "7", 2.0)
        assertAmount("60.000000000000000004", pool.tvl)
        assertSame(pool.tvl, pool.tvl)
        assertAmount("4", pool.copy(baseReserves = BigDecimal.ONE).tvl)
        assertAmount("30.000000000000000002", pool.copy(baseToken = token(xor, 1.0)).tvl)
        assertNull(pool.copy(baseToken = token(xor)).tvl)
        val large = pool.copy(baseToken = token(xor, Double.MAX_VALUE), baseReserves = BigDecimal("0.5"))
        assertAmount(Double.MAX_VALUE.toString(), large.tvl)
    }

    @Test fun `bad pool quotes cannot remove good pools from the priced ranking`() {
        val invalid = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -1.0)
            .map { pool(xor, "bad", "5000", "1", it) }
        assertTrue(invalid.all { it.tvl == null })
        val valid = pool(xor, "ok", "500", "1", 1.0)
        assertEquals(listOf(valid), exploreHighlights(priced("ok" to 1000.0), invalid + valid).pools)
    }

    @Test fun `priced tokens need a thousand dollars and come largest first`() {
        val result = exploreHighlights(
            priced("a" to 999.99, "b" to 1000.0, "c" to 21_200.0, "d" to null, "e" to 1500.0), emptyList(),
        )
        assertTrue(result.pricesKnown)
        assertEquals(listOf("c", "e", "b"), result.tokens.map { it.token.id })
    }

    @Test fun `priced pools need a thousand dollars on both sides together`() {
        val result = exploreHighlights(
            priced("a" to 1.0),
            listOf(
                pool(xor, "under", "499.999999999999999999", "1", price = 1.0),
                pool(xor, "exact", "500", "1", price = 1.0),
                pool("usd", "largest", "10600", "1", price = 1.0),
                pool("none", "unpriced", "1000000", "1"),
            ),
        )
        assertEquals(listOf("usd" to "largest", xor to "exact"), ids(result.pools))
    }

    @Test fun `at most eight priced tokens and twelve priced pools are kept`() {
        val result = exploreHighlights(
            EcoSystemTokens((1..20).map { EcoSystemToken(token("t$it"), 1000.0 * it) }),
            (1..20).map { pool(xor, "p$it", "${1000 * it}", "1", price = 1.0) },
        )
        assertEquals((20 downTo 13).map { "t$it" }, result.tokens.map { it.token.id })
        assertEquals((20 downTo 9).map { xor to "p$it" }, ids(result.pools))
    }

    @Test fun `equal dollars are ordered by id whatever the order they came in`() {
        val tokens = listOf("c" to 2000.0, "a" to 2000.0, "b" to 2000.0)
        val pools = listOf("c", "a", "b").map { pool(xor, it, "1000", "1", price = 1.0) }
        listOf(tokens to pools, tokens.reversed() to pools.reversed()).forEach { (someTokens, somePools) ->
            val result = exploreHighlights(priced(*someTokens.toTypedArray()), somePools)
            assertEquals(listOf("a", "b", "c"), result.tokens.map { it.token.id })
            assertEquals(listOf(xor to "a", xor to "b", xor to "c"), ids(result.pools))
        }
    }

    @Test fun `pools that differ below double precision keep their exact order`() {
        val result = exploreHighlights(
            priced("a" to 1.0),
            listOf(
                pool(xor, "a", "1000.000000000000000001", "1", price = 1.0),
                pool(xor, "b", "1000.000000000000000002", "1", price = 1.0),
            ),
        )
        assertEquals(listOf(xor to "b", xor to "a"), ids(result.pools))
    }

    @Test fun `a liquidity that is not a number is not shown`() {
        val result = exploreHighlights(
            priced("a" to Double.NaN, "b" to Double.POSITIVE_INFINITY, "c" to 5000.0), emptyList(),
        )
        assertEquals(listOf("c"), result.tokens.map { it.token.id })
    }

    @Test fun `with prices a pool is never ranked by its reserves alone`() {
        val result = exploreHighlights(priced("a" to 5000.0), listOf(pool(xor, "a", "1000000", "1")))
        assertTrue(result.pricesKnown); assertTrue(result.pools.isEmpty())
    }

    // Without prices

    @Test fun `prices stored earlier do not count as known prices`() {
        val stored = EcoSystemTokens(listOf(EcoSystemToken(token("a", price = 5.0), null)))
        assertFalse(exploreHighlights(stored, listOf(pool(xor, "a", "600", "1", price = 5.0))).pricesKnown)
    }

    @Test fun `an XOR pool counts twice its XOR`() {
        assertAmount("200", depths(pool(xor, "val", "100", "7"))[xor to "val"])
    }

    @Test fun `a base token with its own XOR pool uses that pool's ratio`() {
        // 1 VXOR is worth 50 / 200 = 0.25 XOR; the other pool with more XOR must not be used.
        val result = depths(
            pool(xor, "vxor", "50", "200"),
            pool(xor, "val", "100000", "1"),
            pool("vxor", "val", "1000", "3"),
        )
        assertAmount("500", result["vxor" to "val"])
    }

    @Test fun `XSTUSD without an XOR pool is valued through the shared token whose XOR pool holds the most`() {
        // Through VAL: 400 XOR / 800 VAL = 0.5; 60 VAL / 30 XSTUSD = 2; one XSTUSD is 1 XOR.
        // Through PSWAP it would be 10 / 10 * 500 / 10 = 50 XOR, and PSWAP's XOR pool is smaller.
        val result = depths(
            pool(xor, "val", "400", "800"),
            pool(xor, "pswap", "10", "10"),
            pool("xstusd", "pswap", "10", "500"),
            pool("xstusd", "val", "30", "60"),
            pool("xstusd", "eth", "5000", "1"),
        )
        assertAmount("60", result["xstusd" to "val"])
        assertAmount("20", result["xstusd" to "pswap"])
        // Its rate holds for every pool of the base token, also one whose other side XOR is not paired with.
        assertAmount("10000", result["xstusd" to "eth"])
    }

    @Test fun `the shared token is the first by id when two XOR pools hold the same`() {
        val pools = listOf(
            pool(xor, "b", "100", "100"),
            pool(xor, "a", "100", "50"),
            pool("usd", "b", "10", "10"),
            pool("usd", "a", "10", "10"),
        )
        // Through a: 100 / 50 * 10 / 10 = 2 XOR.
        listOf(pools, pools.reversed()).forEach { assertAmount("40", depths(*it.toTypedArray())["usd" to "a"]) }
    }

    @Test fun `a pool that cannot be traced to XOR is left out`() {
        val result = exploreHighlights(
            unpriced(xor, "val", "x", "y"),
            listOf(pool(xor, "val", "1", "1"), pool("x", "y", "1000000", "1000000")),
        )
        assertEquals(listOf(xor to "val"), ids(result.pools))
        assertEquals(listOf(xor, "val"), result.tokens.map { it.token.id })
    }

    @Test fun `an empty or negative reserve leaves the pool out and gives no rate`() {
        val result = depths(
            pool(xor, "a", "0", "10"),
            pool(xor, "b", "10", "0"),
            pool(xor, "c", "-10", "10"),
            pool(xor, "d", "10", "-10"),
            pool(xor, "usd", "10", "0.000"),
            pool("usd", "b", "10", "10"),
            pool(xor, "e", "3", "3"),
        )
        assertEquals(setOf(xor to "e"), result.keys)
    }

    @Test fun `an empty XOR pool of the base token falls back to the shared token`() {
        val result = depths(
            pool(xor, "usd", "0", "0"),
            pool(xor, "val", "100", "100"),
            pool("usd", "val", "10", "40"),
        )
        // 100 / 100 * 40 / 10 = 4 XOR.
        assertAmount("80", result["usd" to "val"])
    }

    @Test fun `a token holds half of every pool it is a side of`() {
        val pools = listOf(
            pool(xor, "val", "400", "800"),
            pool(xor, "pswap", "10", "10"),
            pool("xstusd", "val", "30", "60"),
        )
        val held = tokenDepths(poolDepths(pools))
        assertAmount("410", held[xor])
        assertAmount("430", held["val"])
        assertAmount("10", held["pswap"])
        assertAmount("30", held["xstusd"])
        assertEquals(4, held.size)
    }

    @Test fun `without prices the same caps hold and no dollar minimum applies`() {
        val pools = (1..20).map { pool(xor, "p%02d".format(it), "0.$it".padEnd(5, '0'), "1") }
        val result = exploreHighlights(unpriced(xor, *(1..20).map { "p%02d".format(it) }.toTypedArray()), pools)
        assertFalse(result.pricesKnown)
        assertEquals(8, result.tokens.size); assertEquals(12, result.pools.size)
        assertEquals(xor, result.tokens.first().token.id)
        // 0.9, 0.8, 0.7, ... are more than 0.20, 0.19, ...
        assertEquals(listOf("p09", "p08", "p07", "p06", "p05", "p04", "p03"), result.tokens.drop(1).map { it.token.id })
        assertEquals("p09", result.pools.first().targetToken.id)
    }

    @Test fun `equal depths are ordered by id whatever the order they came in`() {
        val pools = listOf("c", "a", "b").map { pool(xor, it, "10", "10") }
        listOf(pools, pools.reversed()).forEach { some ->
            val result = exploreHighlights(unpriced("c", "b", "a"), some)
            assertEquals(listOf("a", "b", "c"), result.tokens.map { it.token.id })
            assertEquals(listOf(xor to "a", xor to "b", xor to "c"), ids(result.pools))
        }
    }

    @Test fun `a token that is not listed stays off the page even when its pool is on it`() {
        val result = exploreHighlights(unpriced("val"), listOf(pool(xor, "val", "10", "10"), pool(xor, "hidden", "99", "1")))
        assertEquals(listOf("val"), result.tokens.map { it.token.id })
        assertEquals(listOf(xor to "hidden", xor to "val"), ids(result.pools))
    }

    @Test fun `the whole catalog is ordered by depth with equal and missing depths by id`() {
        val all = listOf(
            pool("lost", "z", "9000", "1"), pool(xor, "c", "5", "1"), pool("lost", "y", "1", "1"),
            pool(xor, "a", "5.0", "1"), pool(xor, "empty", "0", "1"), pool(xor, "b", "7", "1"),
        )
        val expected = listOf(xor to "b", xor to "a", xor to "c", xor to "empty", "lost" to "y", "lost" to "z")
        assertEquals(expected, ids(deepestFirst(all))); assertEquals(expected, ids(deepestFirst(all.reversed())))
    }

    @Test fun `nothing to rank gives an empty page`() {
        val result = exploreHighlights(EcoSystemTokens(emptyList()), emptyList())
        assertFalse(result.pricesKnown); assertTrue(result.tokens.isEmpty()); assertTrue(result.pools.isEmpty())
    }
}
