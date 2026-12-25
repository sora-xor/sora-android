package jp.co.soramitsu.feature_wallet_impl.data.portfolio

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import java.io.IOException
import jp.co.soramitsu.common.data.SoraPreferences
import jp.co.soramitsu.common.data.WalletPreferenceKeys
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioLens
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioScope
import jp.co.soramitsu.feature_wallet_impl.domain.portfolio.PortfolioSlots
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortfolioPreferencesTest {

    private val store = mockk<SoraPreferences>()
    private val preferences = PortfolioPreferences(store)

    @Test
    fun `the scope is remembered per device`() = runTest {
        coEvery { store.getString(PortfolioPreferences.SCOPE_KEY) } returns "all"
        coEvery { store.putString(any(), any()) } just runs
        assertEquals(PortfolioScope.ALL, preferences.scope())
        preferences.setScope(PortfolioScope.SELECTED)
        coVerify { store.putString("portfolio.scope.v1", "selected") }
    }

    @Test
    fun `nothing stored means the defaults apply`() = runTest {
        coEvery { store.getString(any()) } returns ""
        assertNull(preferences.scope())
        every { store.getStringFlow(PortfolioPreferences.SLOTS_KEY) } returns MutableStateFlow("")
        assertEquals(PortfolioSlotState(emptyMap(), null), preferences.observeSlots().first())
    }

    @Test
    fun `slot maps round-trip and an unreadable value falls back to the seed`() {
        val maps =
            mapOf("all|tokens" to mapOf("xor" to 0, "val" to 1), "wallet:w|networks" to mapOf("sora2" to 0))
        assertEquals(maps, PortfolioPreferences.decodeSlotMaps(PortfolioPreferences.encodeSlotMaps(maps)))
        assertTrue(PortfolioPreferences.decodeSlotMaps("{not json").isEmpty())
        assertTrue(PortfolioPreferences.decodeSlotMaps("").isEmpty())
    }

    private fun chartStorage(initial: String?): MutableStateFlow<String?> {
        val raw = MutableStateFlow(initial)
        every { store.getStringFlow(PortfolioPreferences.SLOTS_KEY) } returns raw.map { it.orEmpty() }
        coEvery { store.updateString(PortfolioPreferences.SLOTS_KEY, any()) } answers {
            raw.value = secondArg<(String?) -> String?>()(raw.value)
        }
        return raw
    }

    @Test
    fun `admitting a roster compacts only exact v1 token defaults and forgets removed addresses`() = runTest {
        val seed = PortfolioSlots.seed(PortfolioLens.TOKENS)
        val reversed = seed.entries.reversed().associate { it.toPair() }
        val partial = seed - seed.keys.last()
        val different = seed + (PortfolioSlots.VAL_ID to 0)
        val explicit = linkedMapOf(
            "wallet:partial|tokens" to partial,
            "wallet:different|tokens" to different,
            "wallet:kept|id|networks" to seed,
            "wallet:kept|id|future" to seed,
            "household|tokens" to seed,
            "all|wallets" to mapOf("kept|id" to 4),
        )
        val original = explicit + mapOf(
            "all|tokens" to reversed,
            "wallet:kept|id|tokens" to seed,
            "wallet:removed|tokens" to partial,
            "all|wallets" to mapOf("removed" to 3, "kept|id" to 4),
        )
        val raw = chartStorage(PortfolioPreferences.encodeSlotMaps(original))
        preferences.retainWallets(setOf("partial", "different", "kept|id"), 1L)
        assertEquals(PortfolioPreferences.encodeSlotMaps(explicit), raw.value)
        for (ranked in listOf(seed.keys.toList().reversed(), listOf("new", PortfolioSlots.ETH_ID), emptyList())) {
            val before = PortfolioSlots.assign(reversed, ranked, seed)
            val after = PortfolioSlots.assign(preferences.observeSlots().first().maps["all|tokens"], ranked, seed)
            assertEquals(before.entries.toList(), after.entries.toList())
        }
    }

    @Test
    fun `restoring token defaults clears the final preference and stale writers cannot recreate it`() = runTest {
        val key = "wallet:w|tokens"
        val seed = PortfolioSlots.seed(PortfolioLens.TOKENS)
        val custom = mapOf("custom" to 2)
        val raw = chartStorage(PortfolioPreferences.encodeSlotMaps(mapOf(key to custom)))
        preferences.retainWallets(setOf("w"), 1L)
        val before = preferences.observeSlots().first()
        preferences.updateSlots(before, mapOf(key to seed))
        assertNull(raw.value)
        preferences.updateSlots(before, mapOf(key to mapOf("stale" to 1)))
        assertNull(raw.value)

        // A restored file can contain a legacy explicit seed after roster admission.
        val current = preferences.observeSlots().first()
        raw.value = PortfolioPreferences.encodeSlotMaps(mapOf(key to seed))
        val recovered = preferences.observeSlots().first()
        assertFalse(key in recovered.maps)
        preferences.updateSlots(current, mapOf(key to custom))
        preferences.updateSlots(recovered, mapOf(key to seed))
        assertEquals(mapOf(key to custom), preferences.observeSlots().first().maps)
    }

    @Test
    fun `authoritative rosters remove addresses from scope keys and wallet assignments`() = runTest {
        val original = mapOf(
            "all|tokens" to mapOf("xor" to 2),
            "all|wallets" to mapOf("kept" to 3, "removed" to 1),
            "wallet:kept|wallets" to mapOf("removed" to 1, "kept" to 2),
            "wallet:kept|tokens" to mapOf("val" to 4),
            "wallet:removed|tokens" to mapOf("xor" to 0),
        )
        val raw = chartStorage(PortfolioPreferences.encodeSlotMaps(original))
        val cold = preferences.observeSlots().first()
        assertEquals(original, cold.maps)
        preferences.updateSlots(cold, mapOf("all|tokens" to emptyMap()))
        assertEquals(original, PortfolioPreferences.decodeSlotMaps(raw.value!!))
        preferences.retainWallets(setOf("kept", "removed"), 1L)
        val old = preferences.observeSlots().first()
        preferences.retainWallets(setOf("kept"), 2L)
        assertFalse(raw.value!!.contains("removed"))
        assertEquals(mapOf("kept" to 3), preferences.observeSlots().first().maps["all|wallets"])
        assertEquals(original["wallet:kept|tokens"], preferences.observeSlots().first().maps["wallet:kept|tokens"])
        preferences.retainWallets(setOf("kept", "removed"), 3L)
        preferences.updateSlots(old, mapOf("wallet:removed|networks" to mapOf("sora2" to 0)))
        assertFalse(raw.value!!.contains("removed"))
        preferences.retainWallets(emptySet(), 4L)
        assertNull(raw.value)
    }

    @Test
    fun `overlapping dashboard updates preserve disjoint scopes and reject stale colours`() = runTest {
        val raw = chartStorage(null)
        preferences.retainWallets(setOf("a"), 1L)
        val expected = preferences.observeSlots().first()
        val wallet = "wallet:a|tokens" to mapOf("xor" to 0)
        val all = "all|wallets" to mapOf("a" to 1)
        preferences.updateSlots(expected, mapOf(wallet))
        preferences.updateSlots(expected, mapOf(all, wallet.first to mapOf("xor" to 3)))
        assertEquals(mapOf(wallet, all), PortfolioPreferences.decodeSlotMaps(raw.value!!))
        val beforeWipe = preferences.observeSlots().first()
        raw.value = null
        preferences.updateSlots(beforeWipe, mapOf(wallet.first to mapOf("xor" to 4)))
        assertNull(raw.value)
    }

    @Test
    fun `a failed deletion invalidates old writers until storage recovers`() = runTest {
        val raw = chartStorage(null)
        preferences.retainWallets(setOf("old"), 1L)
        val old = preferences.observeSlots().first()
        coEvery { store.updateString(PortfolioPreferences.SLOTS_KEY, any()) } throws IOException("disk full")
        val failure = runCatching { preferences.retainWallets(emptySet(), 2L) }.exceptionOrNull()
        assertTrue(failure is IOException)
        preferences.updateSlots(old, mapOf("wallet:old|tokens" to mapOf("xor" to 0)))
        assertNull(raw.value)
        assertNull(preferences.observeSlots().first().generation)
        chartStorage(null)
        preferences.retainWallets(emptySet(), 2L)
        assertEquals(2L, preferences.observeSlots().first().generation)
    }

    @Test
    fun `current generation edits cannot restore removed scope keys or wallet assignments`() = runTest {
        val raw = chartStorage(null)
        val ids = mutableSetOf("kept|id")
        preferences.retainWallets(ids, 1L)
        ids.add("removed") // The admitted roster belongs to the preferences transaction.
        val expected = preferences.observeSlots().first()
        val allowed = mapOf(
            "wallet:kept|id|tokens" to mapOf("removed" to 1), // A token id in this lens.
            "all|wallets" to mapOf("kept|id" to 3),
        )
        val mixed = allowed + mapOf(
            "wallet:removed|tokens" to mapOf("xor" to 0),
            "all|wallets" to mapOf("kept|id" to 3, "removed" to 4),
        )
        preferences.updateSlots(expected, mixed)
        assertEquals(allowed, PortfolioPreferences.decodeSlotMaps(raw.value!!))

        // Restore an older file after the roster was admitted. A read filters it and a write cleans it.
        raw.value = PortfolioPreferences.encodeSlotMaps(mixed)
        val recovered = preferences.observeSlots().first()
        assertEquals(allowed, recovered.maps)
        preferences.updateSlots(recovered, mapOf("all|wallets" to allowed.getValue("all|wallets")))
        assertEquals(allowed, PortfolioPreferences.decodeSlotMaps(raw.value!!))
        preferences.invalidateWriters(emptySet())
        val invalidated = preferences.observeSlots().first()
        assertNull(invalidated.generation)
        assertTrue(invalidated.maps.isEmpty())
        preferences.retainWallets(emptySet(), 2L)
        raw.value = PortfolioPreferences.encodeSlotMaps(mixed)
        val emptyRoster = preferences.observeSlots().first()
        assertTrue(emptyRoster.maps.isEmpty())
        preferences.updateSlots(emptyRoster, mixed)
        assertNull(raw.value)
    }

    @Test
    fun `an unchanged edit preserves exact JSON and a competing edit compares against disk`() = runTest {
        val original = """{ "all|tokens" : { "a" : 0 } }"""
        val raw = chartStorage(original)
        preferences.retainWallets(setOf("w"), 1L)
        val expected = preferences.observeSlots().first()
        preferences.updateSlots(expected, expected.maps)
        assertEquals(original, raw.value)
        raw.value = """{"all|tokens":{"a":2}}"""
        preferences.updateSlots(expected, mapOf("all|tokens" to mapOf("a" to 3), "wallet:w|tokens" to mapOf("b" to 0)))
        assertEquals(mapOf("all|tokens" to mapOf("a" to 2), "wallet:w|tokens" to mapOf("b" to 0)),
            PortfolioPreferences.decodeSlotMaps(raw.value!!))
    }

    @Test
    fun `an observer cannot alter an unrelated saved scope by mutating its decoded maps`() = runTest {
        val raw = chartStorage("""{"all|tokens":{"original":0}}""")
        preferences.retainWallets(setOf("w"), 1L)
        val expected = preferences.observeSlots().first()
        runCatching { (expected.maps.getValue("all|tokens") as MutableMap<String, Int>)["original"] = 4 }
        runCatching { (expected.maps as MutableMap<String, Map<String, Int>>)["wallet:w|tokens"] = mapOf("extra" to 4) }
        preferences.updateSlots(expected, mapOf("all|wallets" to mapOf("w" to 0)))
        assertEquals(mapOf("all|tokens" to mapOf("original" to 0), "all|wallets" to mapOf("w" to 0)),
            PortfolioPreferences.decodeSlotMaps(raw.value!!))
    }

    @Test
    fun `unreadable chart history is cleared when the roster arrives`() = runTest {
        val raw = chartStorage("{wallet:removed")
        preferences.retainWallets(setOf("a"), 1L)
        assertNull(raw.value)
    }

    @Test
    fun `dashboard keys never hold wallet state`() {
        listOf(PortfolioPreferences.SCOPE_KEY, PortfolioPreferences.SLOTS_KEY).forEach {
            assertFalse(it, WalletPreferenceKeys.isWalletStateKey(it))
        }
    }
}
