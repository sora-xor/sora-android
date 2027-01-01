package jp.co.soramitsu.feature_wallet_impl.domain.portfolio

import java.math.BigDecimal
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.DAI
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.MAIN
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.SAVINGS
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.TRADING
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.dai
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.eth
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.holding
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.kxor
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.pswap
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.snapshot
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.valToken
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.xor
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioFixtures.xstusd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioCalculatorTest {

    @Test
    fun `dashboard and full groups agree for indexed and cold wallets across scopes`() {
        val random = kotlin.random.Random(311)
        val wallets = listOf(MAIN, SAVINGS, TRADING)
        val tokens = listOf(xor, valToken, kxor, dai, pswap)
        repeat(30) {
            val rows = List(random.nextInt(80)) {
                holding(
                    wallets.random(random),
                    tokens.random(random),
                    random.nextInt(0, 5000).toString(),
                    network = WalletNetworkId.entries.random(random),
                    hidden = random.nextInt(5) == 0,
                )
            }
            val snapshot = snapshot(rows)
            repeat(2) { pass ->
                if (pass == 1) PortfolioCalculator.walletSummaries(snapshot, 0)
                for (ids in listOf(emptyList(), listOf(MAIN), wallets, listOf(SAVINGS, MAIN, MAIN), listOf("missing"))) {
                    val (groups, networks) = PortfolioCalculator.dashboardGroups(snapshot, ids)
                    assertEquals(PortfolioCalculator.groups(snapshot, ids, PortfolioLens.TOKENS), groups)
                    val full = PortfolioCalculator.groups(snapshot, ids, PortfolioLens.NETWORKS)
                    assertEquals(PortfolioCalculator.fan(full), networks)
                }
            }
        }
    }

    @Test
    fun `empty and overflowing network totals leave no misleading allocation`() {
        val ids = listOf(MAIN)
        val empty = snapshot(emptyList())
        assertEquals(
            PortfolioCalculator.fan(PortfolioCalculator.groups(empty, ids, PortfolioLens.NETWORKS)),
            PortfolioCalculator.dashboardGroups(empty, ids).second,
        )
        val huge = holding(MAIN, dai.copy(price = Double.MAX_VALUE), "1")
        val other = holding(MAIN, xor.copy(price = Double.MAX_VALUE), "1", network = WalletNetworkId.MINAMOTO)
        val finite = snapshot(listOf(huge, other))
        val total = PortfolioCalculator.totals(finite.holdings)
        assertFalse(total.known)
        assertNull(total.changeFraction)
        val single = PortfolioCalculator.totals(listOf(huge))
        assertTrue(single.known)
        assertFalse((single + single).known)
        assertNull(single.copy(change = Double.NEGATIVE_INFINITY).changeFraction)
        assertNull(single.copy(change = -Double.MAX_VALUE).changeFraction)
        assertEquals(
            PortfolioCalculator.fan(PortfolioCalculator.groups(finite, ids, PortfolioLens.NETWORKS)),
            PortfolioCalculator.dashboardGroups(finite, ids).second,
        )
        val (groups, networks) = PortfolioCalculator.dashboardGroups(snapshot(listOf(huge, huge, other)), ids)
        assertTrue(networks.isEmpty())
        assertTrue(groups.all { it.share.isFinite() })
        assertTrue(PortfolioRings.of(groups, PortfolioCalculator.fan(groups), networks).isEmpty)
    }

    @Test
    fun `tied network totals use the leading holding and preserve stable ties and rounding`() {
        val rows = listOf(
            holding(MAIN, dai, "1"),
            holding(MAIN, xor.copy(price = 1.0), "5"),
            holding(MAIN, dai, "6", network = WalletNetworkId.MINAMOTO),
            holding(MAIN, dai, "100", network = WalletNetworkId.TAIRA),
            holding(MAIN, dai, "999", hidden = true),
        )
        for (order in listOf(rows, rows.reversed())) {
            val (_, networks) = PortfolioCalculator.dashboardGroups(snapshot(order), listOf(MAIN))
            assertEquals(
                listOf(FanSlice(WalletNetworkId.SORA2.wireId, 6.0, 50), FanSlice(WalletNetworkId.MINAMOTO.wireId, 6.0, 50)),
                networks,
            )
        }
    }

    @Test
    fun `bad quotes and overflowing amounts cannot hide valid holdings on their network`() {
        val invalid = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -1.0, Double.MAX_VALUE)
            .map { holding(MAIN, xor.copy(price = it), "2") }
        for (row in invalid) {
            assertEquals(Exclusion.UNPRICED, PortfolioCalculator.exclusion(row))
            assertNull(PortfolioCalculator.countedFiat(row))
            assertNull(PortfolioCalculator.countedFiat(row, BigDecimal.ONE))
            assertNull(PortfolioCalculator.countedChange(row))
        }
        val good = holding(MAIN, dai, "8")
        val zero = holding(MAIN, xor.copy(price = 0.0), "7")
        val rows = invalid + good + zero
        val totals = PortfolioCalculator.totals(rows)
        assertEquals(8.0, totals.fiat, 0.0)
        assertEquals(invalid.size, totals.unpriced)
        assertEquals(2, totals.priced)
        val (groups, networks) = PortfolioCalculator.dashboardGroups(snapshot(rows), listOf(MAIN))
        assertEquals(listOf(FanSlice(dai.id, 8.0, 100)), PortfolioCalculator.fan(groups))
        assertEquals(listOf(FanSlice(WalletNetworkId.SORA2.wireId, 8.0, 100)), networks)
        assertEquals(Exclusion.TESTNET, PortfolioCalculator.exclusion(invalid.first().copy(network = WalletNetworkId.TAIRA)))
        assertEquals(Exclusion.HIDDEN, PortfolioCalculator.exclusion(invalid.first().copy(hidden = true)))
    }

    @Test
    fun `invalid day changes do not invalidate a good price`() {
        val rows = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -0.9)
            .map { holding(MAIN, dai.copy(price = Double.MAX_VALUE, change24h = it), "1") }
        for (row in rows) {
            assertNull(PortfolioCalculator.countedChange(row))
            val totals = PortfolioCalculator.totals(listOf(row))
            assertTrue(totals.known)
            assertFalse(totals.changeKnown)
            assertEquals(Double.MAX_VALUE, totals.fiat, 0.0)
        }
    }

    @Test
    fun `holding lookup preserves exact first matches before and after wallet grouping`() {
        val first = holding("w|sora2", xor.copy(id = "x"), "1", network = WalletNetworkId.TAIRA)
        val collision = holding("w", xor.copy(id = "taira|x"), "2")
        assertEquals(first.key, collision.key)
        val main = holding(MAIN, xor, "3", hidden = true)
        val rows = listOf(first, main, collision, main.copy(hidden = false), holding("", xor.copy(id = ""), "4"),
            holding("財布", xor.copy(id = "🪙|ä"), "5"))
        val keys = rows.map { it.key } + listOf("", MAIN, "||", "|sora2", "w|SORA2|taira|x", main.key + " ", "x" + main.key)
        val forward = snapshot(rows)
        for (snapshot in listOf(forward, forward.copy(holdings = rows.reversed()))) {
            repeat(2) { pass ->
                if (pass == 1) snapshot.holdingsForWallet(MAIN)
                for (key in keys) {
                    assertSame(key, snapshot.holdings.firstOrNull { it.key == key }, snapshot.holding(key))
                }
            }
        }
    }

    private val mixed = listOf(
        holding(MAIN, xor, "1000"),
        holding(MAIN, eth, "1"),
        holding(MAIN, dai, "50", hidden = true),
        holding(MAIN, kxor, "10"),
        holding(MAIN, xor, "500", network = WalletNetworkId.TAIRA),
        holding(MAIN, xor, "250", network = WalletNetworkId.MINAMOTO),
    )
    @Test
    fun `token detail reuses group rows and preserves source metadata and mainnet amounts`() {
        val snapshot = snapshot(listOf(
            holding(MAIN, xor.copy(symbol = "hidden"), "1000", hidden = true),
            holding(MAIN, xor.copy(symbol = "testnet"), "100", network = WalletNetworkId.TAIRA),
            holding(MAIN, xor, "1"),
            holding(SAVINGS, xor.copy(symbol = "largest", price = 8.0), "30"),
            holding(MAIN, dai, "17.00", network = WalletNetworkId.TAIRA),
        ))
        val ids = listOf(MAIN, SAVINGS)
        for (group in PortfolioCalculator.groups(snapshot, ids, PortfolioLens.TOKENS)) {
            val locations = group.tokenLocations()!!
            assertEquals(PortfolioCalculator.tokenLocations(snapshot, ids, group.key), locations)
            assertSame(if (group.testnetOnly) dai else xor, locations.token)
            assertSame(group.holdings, locations.holdings)
            assertSame(group.networks, locations.networks)
            if (group.testnetOnly) assertEquals(BigDecimal.ZERO, locations.countedAmount)
        }
    }

    @Test
    fun `single wallet groups agree before and after indexing interleaved rows`() {
        val snapshot = snapshot(listOf(
            holding(SAVINGS, xor, "300"),
            holding(MAIN, xor, "1.00", network = WalletNetworkId.TAIRA),
            holding(MAIN, dai, "5", hidden = true),
            holding(SAVINGS, dai, "7"),
            holding(MAIN, xor, "2.001"),
        ))
        for (wallet in listOf(MAIN, SAVINGS, TRADING, "absent")) {
            val ids = listOf(wallet)
            val cold = snapshot.copy()
            val expected = PortfolioLens.entries.map { PortfolioCalculator.groups(cold, ids, it) }
            PortfolioCalculator.walletSummaries(cold, 0L)
            assertEquals(expected, PortfolioLens.entries.map { PortfolioCalculator.groups(cold, ids, it) })
        }
    }

    @Test
    fun `bulk row labels use the first matching wallet in the current snapshot`() {
        val wallets = (0 until 24).map { PortfolioWallet("wallet-$it", "Wallet $it", it == 0) }
        val first = wallets[3]
        val duplicate = first.copy(name = "Duplicate")
        val initial = snapshot(emptyList()).copy(wallets = wallets + duplicate)
        for (rowCount in listOf(2, 24, 25, 80)) {
            for (wallet in wallets) assertSame(wallet, initial.walletForRow(wallet.id, rowCount))
            assertNull(initial.walletForRow("absent", rowCount))
        }
        val updated = initial.copy(wallets = initial.wallets - first - wallets[1])
        assertSame(duplicate, updated.walletForRow(first.id, 80))
        assertNull(updated.walletForRow(wallets[1].id, 80))
    }

    @Test
    fun `complete group memberships retain roster order independently of the caller`() {
        val ids = mutableListOf(SAVINGS, MAIN)
        val rows = listOf(xor, dai).flatMap { token -> listOf(holding(MAIN, token, "2"), holding(SAVINGS, token, "4")) }
        val groups = PortfolioCalculator.groups(snapshot(rows), ids, PortfolioLens.TOKENS)
        ids.clear()
        for (group in groups) {
            assertEquals(listOf(SAVINGS, MAIN), group.walletIds)
            assertEquals(listOf(WalletNetworkId.SORA2), group.networks)
        }
        assertSame(groups.first().walletIds, groups.last().walletIds)
        assertSame(groups.first().networks, groups.last().networks)
    }

    @Test
    fun `five wallet colours match full group ordering including ties and empty wallets`() {
        val ids = listOf("test", "duplicate", "hidden", "empty", "funded", "zero", "duplicate", "tail")
        val snap = snapshot(listOf(
            holding("test", xor, "10", network = WalletNetworkId.TAIRA),
            holding("hidden", xor, "10", hidden = true),
            holding("funded", xor, "100"),
            holding("zero", kxor, "20"),
        ), wallets = ids)
        val top = PortfolioCalculator.groups(snap, ids, PortfolioLens.WALLETS).map { it.key }.take(5)
        assertEquals(top, PortfolioCalculator.walletSlotRanking(PortfolioCalculator.walletSummaries(snap, 0)))
    }

    @Test
    fun `prices are old only after ten minutes without a new one`() {
        val now = 1_000_000_000L
        assertFalse(PortfolioFreshness.pricesAreOld(null, now))
        assertFalse(PortfolioFreshness.pricesAreOld(now, now))
        assertFalse(PortfolioFreshness.pricesAreOld(now - PortfolioFreshness.PRICES_OLD_AFTER_MS, now))
        assertTrue(PortfolioFreshness.pricesAreOld(now - PortfolioFreshness.PRICES_OLD_AFTER_MS - 1, now))
    }


    @Test
    fun `counts only visible priced mainnet holdings and names the rest`() {
        val totals = PortfolioCalculator.totals(mixed)
        // XOR 1000 × 0.004 + ETH 1 × 2000 + Minamoto XOR 250 × 0.004 (its own price).
        assertEquals(4.0 + 2000.0 + 1.0, totals.fiat, 1e-9)
        assertEquals(1, totals.hidden)
        assertEquals(1, totals.unpriced)
        assertEquals(1, totals.testnet)
        assertEquals(3, totals.excluded)
    }

    @Test
    fun `exclusion kinds and counted fiat use the asset's own price only`() {
        assertEquals(Exclusion.TESTNET, PortfolioCalculator.exclusion(holding(MAIN, xor, "1", network = WalletNetworkId.TAIRA)))
        assertEquals(Exclusion.HIDDEN, PortfolioCalculator.exclusion(holding(MAIN, kxor, "1", hidden = true)))
        assertEquals(Exclusion.UNPRICED, PortfolioCalculator.exclusion(holding(MAIN, kxor, "1")))
        assertNull(PortfolioCalculator.exclusion(holding(MAIN, xor, "1", network = WalletNetworkId.MINAMOTO)))
        assertNull(PortfolioCalculator.countedFiat(holding(MAIN, kxor, "10")))
        assertNull(PortfolioCalculator.countedFiat(holding(MAIN, xor, "10", network = WalletNetworkId.TAIRA)))
        assertEquals(0.04, PortfolioCalculator.countedFiat(holding(MAIN, xor, "10"))!!, 1e-12)
    }

    @Test
    fun `a row's value prices exactly the amount it shows`() {
        val partly = holding(MAIN, xor, "100", transferable = "20")
        assertEquals(0.4, PortfolioCalculator.countedFiat(partly)!!, 1e-12)
        assertEquals(0.08, PortfolioCalculator.countedFiat(partly, partly.transferable)!!, 1e-12)
        assertNull(PortfolioCalculator.countedFiat(holding(MAIN, kxor, "100", transferable = "20"), BigDecimal("20")))
        assertNull(PortfolioCalculator.countedFiat(holding(MAIN, xor, "100", network = WalletNetworkId.TAIRA), BigDecimal("20")))
    }

    @Test
    fun `a copied holding uses its new amount price and eligibility everywhere`() {
        val original = holding(MAIN, xor.copy(price = 2.0), "10")
        val repriced = original.copy(token = original.token.copy(price = 3.0))
        val higher = original.copy(total = BigDecimal("20.000000000000000001"))
        val hidden = higher.copy(hidden = true)
        val testnet = higher.copy(network = WalletNetworkId.TAIRA)
        val unpriced = higher.copy(token = higher.token.copy(price = null))
        val rows = listOf(original, testnet, unpriced, hidden, repriced, higher)
        val group = PortfolioCalculator.groups(snapshot(rows), listOf(MAIN), PortfolioLens.TOKENS).single()

        assertEquals(listOf(higher, repriced, original, unpriced, testnet), group.holdings)
        assertEquals(BigDecimal("60.000000000000000002"), group.amount)
        assertEquals(90.0, group.countedFiat, 0.0)
        assertEquals(90.0, PortfolioCalculator.totals(rows).fiat, 0.0)
        for (excluded in listOf(testnet, unpriced, hidden)) assertNull(PortfolioCalculator.countedFiat(excluded))
    }

    @Test
    fun `shares accumulate interleaved holdings in source order before sorting`() {
        val a = xor.copy(price = 1.0)
        val b = dai.copy(price = 1.0)
        val rows = listOf(holding(MAIN, a, "1"), holding(MAIN, b, "10000000000000000"), holding(SAVINGS, a, "1"))
        val groups = PortfolioCalculator.groups(snapshot(rows), listOf(MAIN, SAVINGS), PortfolioLens.TOKENS)

        // Each one rounds away beside 1e16. Summing the two A rows first would change the denominator.
        assertEquals(1.0, groups.first().share, 0.0)
        assertEquals(2.0 / 1e16, groups.last().share, 0.0)
    }

    @Test
    fun `each token lists its own wallets once in last occurrence roster order`() {
        val ids = (0..99).map { "wallet-$it" } + "wallet-2"
        val rows = listOf(
            holding("wallet-2", xor, "3"),
            holding("wallet-99", dai, "4"),
            holding("wallet-99", xor, "1"),
            holding("wallet-2", xor, "1", network = WalletNetworkId.TAIRA),
            holding("wallet-1", dai, "1"),
        )
        val groups = PortfolioCalculator.groups(snapshot(rows, wallets = ids), ids, PortfolioLens.TOKENS)
            .associate { it.key to it.walletIds }

        assertEquals(listOf("wallet-99", "wallet-2"), groups[xor.id])
        assertEquals(listOf("wallet-1", "wallet-99"), groups[dai.id])
    }

    @Test
    fun `24 h change comes from each counted token's own price change`() {
        val totals = PortfolioCalculator.totals(listOf(holding(MAIN, xor, "1000"), holding(MAIN, eth, "1"), holding(MAIN, pswap, "100")))
        val xorChange = 4.0 - 4.0 / 1.05
        val ethChange = 2000.0 - 2000.0 / 1.25
        assertEquals(xorChange + ethChange, totals.change, 1e-9)
        assertTrue(totals.changeKnown)
        val fiat = 4.0 + 2000.0 + 0.1
        assertEquals((xorChange + ethChange) / (fiat - xorChange - ethChange), totals.changeFraction!!, 1e-12)
        assertNull(PortfolioCalculator.totals(listOf(holding(MAIN, pswap, "100"))).changeFraction)
    }

    @Test
    fun `all wallets total is the sum of each wallet's own total with its own hidden choices`() {
        val snap = snapshot(
            listOf(
                holding(MAIN, eth, "1"),
                holding(SAVINGS, dai, "100", hidden = true),
                holding(TRADING, dai, "100"),
                holding(TRADING, kxor, "5"),
            )
        )
        val all = PortfolioCalculator.scopeTotals(snap, snap.wallets.map { it.id })
        val perWallet = snap.wallets.map { w ->
            PortfolioCalculator.totals(snap.holdings.filter { it.walletId == w.id })
        }
        assertEquals(perWallet.sumOf { it.fiat }, all.fiat, 1e-9)
        assertEquals(2100.0, all.fiat, 1e-9)
        assertEquals(1, all.hidden)
        assertEquals(1, all.unpriced)
        assertEquals(2000.0, PortfolioCalculator.scopeTotals(snap, listOf(MAIN)).fiat, 1e-9)
    }

    @Test
    fun `wallet summaries visit the full holdings list once per snapshot`() {
        val rows = listOf(holding(MAIN, eth, "1"), holding(SAVINGS, dai, "7"), holding(MAIN, xor, "250"))
        var visits = 0
        val countedRows = object : AbstractList<PortfolioHolding>() {
            override val size get() = rows.size
            override fun get(index: Int): PortfolioHolding {
                visits++
                return rows[index]
            }
        }
        val snap = snapshot(countedRows)
        val summaries = PortfolioCalculator.walletSummaries(snap, 1_000L)
        assertEquals(listOf(2001.0, 7.0, 0.0), summaries.map { it.totals.fiat })
        assertEquals(2001.0, PortfolioCalculator.walletTotals(snap, MAIN).fiat, 0.0)
        assertEquals(rows.size, visits)

        val next = snap.copy(holdings = listOf(holding(MAIN, dai, "2")))
        assertEquals(2.0, PortfolioCalculator.walletTotals(next, MAIN).fiat, 0.0)
        assertEquals(PortfolioTotals.ZERO, PortfolioCalculator.walletTotals(next, SAVINGS))
    }

    @Test
    fun `All wallets appears with two or more wallets and is their default`() {
        assertEquals(PortfolioScope.SELECTED, PortfolioCalculator.effectiveScope(null, 1))
        assertEquals(PortfolioScope.SELECTED, PortfolioCalculator.effectiveScope(PortfolioScope.ALL, 1))
        assertEquals(PortfolioScope.ALL, PortfolioCalculator.effectiveScope(null, 2))
        assertEquals(PortfolioScope.SELECTED, PortfolioCalculator.effectiveScope(PortfolioScope.SELECTED, 3))
        val snap = snapshot(emptyList(), selected = SAVINGS)
        assertEquals(listOf(SAVINGS), PortfolioCalculator.scopeWalletIds(snap, PortfolioScope.SELECTED))
        assertEquals(listOf(MAIN, SAVINGS, TRADING), PortfolioCalculator.scopeWalletIds(snap, PortfolioScope.ALL))
    }

    @Test
    fun `tokens lens groups one token across networks and wallets and rows add up to the header`() {
        val snap = snapshot(
            listOf(
                holding(MAIN, xor, "1000"),
                holding(TRADING, xor, "500"),
                holding(MAIN, xor, "250", network = WalletNetworkId.MINAMOTO),
                holding(MAIN, xor, "999", network = WalletNetworkId.TAIRA),
                holding(SAVINGS, eth, "1"),
                holding(SAVINGS, kxor, "7"),
                holding(SAVINGS, dai, "3", hidden = true),
            )
        )
        val ids = snap.wallets.map { it.id }
        val groups = PortfolioCalculator.groups(snap, ids, PortfolioLens.TOKENS)
        val order = listOf(PortfolioSlots.ETH_ID, AssetHolder.XOR_ASSET_ID, PortfolioFixtures.KXOR)
        assertEquals(order, groups.map { it.key })
        val xorGroup = groups.single { it.key == AssetHolder.XOR_ASSET_ID }
        assertEquals(listOf(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA), xorGroup.networks)
        assertEquals(listOf(MAIN, TRADING), xorGroup.walletIds)
        // The token's amount is its visible mainnet amount; Taira is listed but not counted.
        assertEquals(0, BigDecimal("1750").compareTo(xorGroup.amount))
        assertEquals(4, xorGroup.holdings.size)
        assertEquals(WalletNetworkId.TAIRA, xorGroup.holdings.last().network)
        assertEquals(PortfolioCalculator.scopeTotals(snap, ids).fiat, groups.sumOf { it.countedFiat }, 1e-9)
        assertEquals(1.0, groups.sumOf { it.share }, 1e-9)
        assertTrue(groups.none { group -> group.holdings.any { it.hidden } })
        assertTrue(groups.none { it.key == DAI })
    }

    @Test
    fun `a testnet-only token keeps its testnet amount and sorts after counted tokens`() {
        val snap =
            snapshot(listOf(holding(MAIN, xor, "999", network = WalletNetworkId.TAIRA), holding(MAIN, valToken, "10")))
        val groups = PortfolioCalculator.groups(snap, listOf(MAIN), PortfolioLens.TOKENS)
        assertEquals(PortfolioSlots.VAL_ID, groups.first().key)
        val test = groups.last()
        assertTrue(test.testnetOnly)
        assertEquals(0, BigDecimal("999").compareTo(test.amount))
        assertEquals(0.0, test.countedFiat, 0.0)
    }

    @Test
    fun `networks lens groups by network and never counts Taira`() {
        val snap = snapshot(
            listOf(
                holding(MAIN, xor, "1000"),
                holding(MAIN, eth, "1"),
                holding(MAIN, xor, "500", network = WalletNetworkId.MINAMOTO),
                holding(TRADING, xor, "100", network = WalletNetworkId.TAIRA),
            )
        )
        val groups = PortfolioCalculator.groups(snap, snap.wallets.map { it.id }, PortfolioLens.NETWORKS)
        assertEquals(listOf("sora2", "minamoto", "taira"), groups.map { it.key })
        assertEquals(2004.0, groups[0].countedFiat, 1e-9)
        assertEquals(2.0, groups[1].countedFiat, 1e-9)
        assertEquals(0.0, groups[2].countedFiat, 0.0)
        assertTrue(groups[2].testnetOnly)
        assertEquals(1.0, groups.sumOf { it.share }, 1e-9)
    }

    @Test
    fun `wallets lens lists every wallet in scope, empty ones too`() {
        val snap = snapshot(listOf(holding(SAVINGS, eth, "1"), holding(MAIN, xor, "1000")))
        val groups = PortfolioCalculator.groups(snap, snap.wallets.map { it.id }, PortfolioLens.WALLETS)
        assertEquals(listOf(SAVINGS, MAIN, TRADING), groups.map { it.key })
        assertTrue(groups.last().holdings.isEmpty())
        assertEquals(0.0, groups.last().share, 0.0)
    }

    @Test
    fun `fan has at most five slots plus Other and always 100 rays`() {
        val tokens = (1..7).map { PortfolioFixtures.token("token-$it", "T$it", 1.0) }
        val snap =
            snapshot(tokens.mapIndexed { i, t -> holding(MAIN, t, (100 - i * 10).toString()) })
        val groups = PortfolioCalculator.groups(snap, listOf(MAIN), PortfolioLens.TOKENS)
        val fan = PortfolioCalculator.fan(groups)
        assertEquals(6, fan.size)
        val keys = listOf("token-1", "token-2", "token-3", "token-4", "token-5", null)
        assertEquals(keys, fan.map { it.key })
        assertEquals(100, fan.sumOf { it.rays })
        assertEquals(listOf(21, 19, 16, 14, 12, 18), fan.map { it.rays })
        // Other folds everything after the top five: 50 + 40.
        assertEquals(90.0, fan.last().countedFiat, 1e-9)
        assertTrue(PortfolioCalculator.fan(PortfolioCalculator.groups(snapshot(emptyList()), listOf(MAIN), PortfolioLens.TOKENS)).isEmpty())
    }

    @Test
    fun `Other gets its share even when its positive finite groups overflow a Double sum`() {
        val group = PortfolioCalculator.groups(snapshot(listOf(holding(MAIN, xor, "1"))), listOf(MAIN), PortfolioLens.TOKENS).single()
        val groups = List(8) { group.copy(key = it.toString(), countedFiat = Double.MAX_VALUE) }
        val fan = PortfolioCalculator.fan(groups)
        assertEquals(listOf(13, 13, 12, 12, 12, 38), fan.map { it.rays })
        assertEquals(listOf(100), PortfolioCalculator.fan(groups, maxSlots = 0).map { it.rays })
    }

    @Test
    fun `fan preserves tie order for unsorted input and keeps positive slices with zero rays`() {
        val group = PortfolioCalculator.groups(snapshot(listOf(holding(MAIN, xor, "1"))), listOf(MAIN), PortfolioLens.TOKENS).single()
        val groups = listOf(0.01, Double.NaN, 99.0, 99.0, -1.0).mapIndexed { i, value ->
            group.copy(key = i.toString(), countedFiat = value)
        }
        val fan = PortfolioCalculator.fan(groups)
        assertEquals(listOf("2", "3", "0"), fan.map { it.key })
        assertEquals(listOf(50, 50, 0), fan.map { it.rays })
    }

    @Test
    fun `fan without Other when five or fewer groups are counted`() {
        val snap =
            snapshot(listOf(holding(MAIN, xor, "1000"), holding(MAIN, xstusd, "4"), holding(MAIN, kxor, "9")))
        val fan = PortfolioCalculator.fan(PortfolioCalculator.groups(snap, listOf(MAIN), PortfolioLens.TOKENS))
        assertEquals(listOf(AssetHolder.XOR_ASSET_ID, PortfolioSlots.XSTUSD_ID), fan.map { it.key })
        assertEquals(listOf(50, 50), fan.map { it.rays })
    }

    @Test
    fun `freshness states and the worst wallet`() {
        val now = 10_000_000L
        val connected = snapshot(
            emptyList(),
            sync = mapOf(
                MAIN to WalletSync(refreshedAtMillis = now - 5_000, live = true),
                SAVINGS to WalletSync(refreshedAtMillis = now - 31_000),
                TRADING to WalletSync(refreshedAtMillis = now - 3 * 3_600_000L),
            ),
        )
        val freshness = { id: String -> PortfolioFreshness.of(connected.sync[id], true, now) }
        assertEquals(FreshnessKind.LIVE, freshness(MAIN).kind)
        assertEquals(FreshnessKind.LIVE, freshness(SAVINGS).kind)
        assertEquals(FreshnessKind.SAVED, freshness(TRADING).kind)
        assertEquals(FreshnessKind.SAVED, PortfolioFreshness.of(null, true, now).kind)
        assertNull(PortfolioFreshness.of(null, true, now).updatedAtMillis)
        val worst = PortfolioCalculator.worstFreshness(connected, connected.wallets.map { it.id }, now)!!
        assertEquals(FreshnessKind.SAVED, worst.kind)
        assertEquals(now - 3 * 3_600_000L, worst.updatedAtMillis)
        // Among live wallets the oldest age is shown.
        val live = PortfolioCalculator.worstFreshness(connected, listOf(MAIN, SAVINGS), now)!!
        assertEquals(FreshnessKind.LIVE, live.kind)
        assertEquals(now - 31_000, live.updatedAtMillis)

        val partial = connected.copy(sync = connected.sync + (SAVINGS to WalletSync(now, setOf(WalletNetworkId.MINAMOTO))))
        val worstPartial = PortfolioCalculator.worstFreshness(partial, partial.wallets.map { it.id }, now)!!
        assertEquals(FreshnessKind.PARTIAL, worstPartial.kind)
        assertEquals(setOf(WalletNetworkId.MINAMOTO), worstPartial.unreachable)

        val offline = connected.copy(connected = false)
        assertEquals(FreshnessKind.OFFLINE, PortfolioCalculator.worstFreshness(offline, listOf(MAIN), now)!!.kind)
    }

    @Test
    fun `while the node does not answer nothing is live, however recent`() {
        val now = 10_000_000L
        val reconnecting = snapshot(
            emptyList(),
            sync = mapOf(
                MAIN to WalletSync(refreshedAtMillis = now - 5_000, live = true),
                SAVINGS to WalletSync(refreshedAtMillis = now - 40_000),
            ),
        ).copy(nodeUp = false)
        for (id in listOf(MAIN, SAVINGS)) {
            val freshness = PortfolioFreshness.of(reconnecting.sync[id], reconnecting.connected, now, reconnecting.nodeUp)
            assertEquals(FreshnessKind.SAVED, freshness.kind)
        }
        // The chip still says how old the saved numbers are.
        val worst = PortfolioCalculator.worstFreshness(reconnecting, listOf(MAIN, SAVINGS), now)!!
        assertEquals(FreshnessKind.SAVED, worst.kind)
        assertEquals(now - 40_000, worst.updatedAtMillis)
        // A wallet never read on this phone is still being read, and a failed network is still named.
        assertEquals(FreshnessKind.READING, PortfolioFreshness.of(WalletSync(null, unread = true), true, now, nodeUp = false).kind)
        assertEquals(
            FreshnessKind.PARTIAL,
            PortfolioFreshness.of(WalletSync(now, setOf(WalletNetworkId.MINAMOTO)), true, now, nodeUp = false).kind,
        )
        assertEquals(FreshnessKind.OFFLINE, PortfolioFreshness.of(reconnecting.sync[MAIN], false, now, nodeUp = false).kind)
    }

    @Test
    fun `a read stamped just after the dashboard's clock ticked is live, one from the clock's future is not`() {
        val now = 10_000_000L
        val justAfter = WalletSync(refreshedAtMillis = now + 400)
        assertEquals(FreshnessKind.LIVE, PortfolioFreshness.of(justAfter, true, now).kind)
        val clockWentBack = WalletSync(refreshedAtMillis = now + 3_600_000L)
        assertEquals(FreshnessKind.SAVED, PortfolioFreshness.of(clockWentBack, true, now).kind)
    }

    @Test
    fun `wallets are re-read at most once a minute`() {
        assertTrue(PortfolioFreshness.isDue(null, 1_000))
        assertTrue(!PortfolioFreshness.isDue(1_000, 30_000))
        assertTrue(PortfolioFreshness.isDue(1_000, 61_000))
        assertTrue(PortfolioFreshness.isDue(90_000, 1_000)) // the clock went back
    }

    @Test
    fun `where it lives lists every visible holding of one token, testnet last`() {
        val snap = snapshot(
            listOf(
                holding(MAIN, xor, "1000"),
                holding(MAIN, xor, "999", network = WalletNetworkId.TAIRA),
                holding(TRADING, xor, "3000", network = WalletNetworkId.MINAMOTO),
                holding(SAVINGS, xor, "1", hidden = true),
                holding(SAVINGS, eth, "1"),
            )
        )
        val ids = snap.wallets.map { it.id }
        val locations = PortfolioCalculator.tokenLocations(snap, ids, AssetHolder.XOR_ASSET_ID)!!
        val order = listOf(WalletNetworkId.MINAMOTO, WalletNetworkId.SORA2, WalletNetworkId.TAIRA)
        assertEquals(order, locations.holdings.map { it.network })
        assertEquals(0, BigDecimal("4000").compareTo(locations.countedAmount))
        assertEquals(16.0, locations.countedFiat, 1e-9)
        assertEquals(16.0 / 2016.0, locations.share, 1e-12)
        assertEquals(listOf(WalletNetworkId.SORA2, WalletNetworkId.MINAMOTO, WalletNetworkId.TAIRA), locations.networks)
        assertNull(PortfolioCalculator.tokenLocations(snap, listOf(MAIN), PortfolioSlots.ETH_ID))
    }

    @Test
    fun `wallet summaries carry each wallet's own total and freshness`() {
        val now = 5_000_000L
        val snap = snapshot(
            listOf(holding(MAIN, eth, "1"), holding(SAVINGS, xor, "1000", network = WalletNetworkId.MINAMOTO)),
            sync = mapOf(MAIN to WalletSync(now, live = true), SAVINGS to WalletSync(now - 10_000)),
        )
        val summaries = PortfolioCalculator.walletSummaries(snap, now)
        assertEquals(listOf(MAIN, SAVINGS, TRADING), summaries.map { it.wallet.id })
        assertEquals(2000.0, summaries[0].totals.fiat, 1e-9)
        assertEquals(listOf(WalletNetworkId.MINAMOTO), summaries[1].networks)
        assertEquals(FreshnessKind.SAVED, summaries[2].freshness!!.kind)
    }

    @Test
    fun `a total counts priced holdings only, and is unknown while none is priced`() {
        val noPrices = PortfolioFixtures.snapshot(
            listOf(holding(PortfolioFixtures.MAIN, kxor, "5"), holding(PortfolioFixtures.SAVINGS, kxor, "6")),
        )
        val totals = PortfolioCalculator.scopeTotals(noPrices, noPrices.wallets.map { it.id })
        assertFalse(totals.known)
        assertEquals(2, totals.unpriced)
        val mixed = PortfolioFixtures.snapshot(
            listOf(holding(PortfolioFixtures.MAIN, kxor, "5"), holding(PortfolioFixtures.SAVINGS, dai, "6")),
        )
        val some = PortfolioCalculator.scopeTotals(mixed, mixed.wallets.map { it.id })
        assertTrue(some.known)
        assertEquals(6.0, some.fiat, 1e-9)
        assertEquals(1, some.unpriced)
        assertEquals(1, some.priced)
    }

    @Test
    fun `an unread wallet is named in the totals and reads as reading, not as zero`() {
        val snapshot = PortfolioFixtures.snapshot(
            emptyList(),
            wallets = listOf(PortfolioFixtures.MAIN, PortfolioFixtures.SAVINGS),
            sync = mapOf(
                PortfolioFixtures.MAIN to WalletSync(1_000L, live = true),
                PortfolioFixtures.SAVINGS to WalletSync(null, unread = true),
            ),
        )
        val totals = PortfolioCalculator.scopeTotals(snapshot, snapshot.wallets.map { it.id })
        assertFalse(totals.known)
        assertEquals(1, totals.unread)
        assertEquals(1, totals.excluded)
        assertEquals(FreshnessKind.READING, PortfolioFreshness.of(snapshot.sync[PortfolioFixtures.SAVINGS], true, 2_000L).kind)
        assertEquals(FreshnessKind.READING, PortfolioCalculator.worstFreshness(snapshot, snapshot.wallets.map { it.id }, 2_000L)?.kind)
        assertEquals(FreshnessKind.OFFLINE, PortfolioFreshness.of(snapshot.sync[PortfolioFixtures.SAVINGS], false, 2_000L).kind)
        assertEquals(1, PortfolioCalculator.walletSummaries(snapshot, 2_000L).last().totals.unread)
    }

    @Test
    fun `without prices the known tokens keep the app's order`() {
        val noPrice = { token: PortfolioToken -> token.copy(price = null) }
        val snapshot = PortfolioFixtures.snapshot(
            listOf(
                holding(PortfolioFixtures.MAIN, noPrice(kxor), "5"),
                holding(PortfolioFixtures.MAIN, noPrice(valToken), "5"),
                holding(PortfolioFixtures.MAIN, noPrice(xor), "5"),
            ),
        )
        val order = PortfolioCalculator.groups(snapshot, listOf(PortfolioFixtures.MAIN), PortfolioLens.TOKENS).map { it.holdings.first().token.symbol }
        assertEquals(listOf("XOR", "VAL", "KXOR"), order)
    }
}
