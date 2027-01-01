package jp.co.soramitsu.feature_polkaswap_impl.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import io.mockk.*
import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.data.network.dto.PoolDataDto
import jp.co.soramitsu.common.domain.WhitelistTokensManager
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.AssetDao
import jp.co.soramitsu.core_db.dao.PoolDao
import jp.co.soramitsu.core_db.model.BasePoolWithTokenLocal
import jp.co.soramitsu.core_db.model.BasicPoolLocal
import jp.co.soramitsu.core_db.model.PoolBaseTokenLocal
import jp.co.soramitsu.core_db.model.TokenBalanceMetadata
import jp.co.soramitsu.core_db.model.TokenLocal
import jp.co.soramitsu.core_db.model.UserPoolJoinedLocal
import jp.co.soramitsu.core_db.model.UserPoolLocal
import jp.co.soramitsu.feature_blockexplorer_api.data.BlockExplorerManager
import jp.co.soramitsu.feature_polkaswap_impl.data.mappers.SwapMarketMapper
import jp.co.soramitsu.sora.substrate.runtime.*
import jp.co.soramitsu.sora.substrate.substrate.SubstrateApi
import jp.co.soramitsu.sora.substrate.substrate.SubstrateApiImpl
import jp.co.soramitsu.sora.substrate.substrate.SubstrateCalls
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.runtime.RuntimeSnapshot
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.RuntimeRequest
import jp.co.soramitsu.xsubstrate.wsrpc.response.RpcResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The refresh of the pool table, from the requests a node gets to the rows that are stored. */
class BasicPoolsSyncTest {
    private val snapshot: RuntimeSnapshot = PoolSubscriptionsContractTest.snapshot
    private val db = mockk<AppDatabase>()
    private val pools = mockk<PoolDao>()
    private val assets = mockk<AssetDao>()
    private val runtime = mockk<RuntimeManager>()
    private val socket = mockk<SocketService>()
    private val whitelist = mockk<WhitelistTokensManager>().also { every { it.blacklistIds } returns emptySet() }
    private val subject = PolkaswapSubscriptionRepositoryImpl(
        db, SubstrateApiImpl(socket, runtime), SwapMarketMapper(), SubstrateCalls(socket, runtime, mockk()),
        mockk<BlockExplorerManager>(), runtime, socket, whitelist,
    )

    private val xor = "0x0200000000000000000000000000000000000000000000000000000000000000"
    private val xstusd = "0x0200080000000000000000000000000000000000000000000000000000000000"
    private val kusd = "0x02000c0000000000000000000000000000000000000000000000000000000000"
    private val vxor = "0x006a271832f44c93bd8692584d85415f0f3dccef9748fecd129442c8edcb4361"
    private val bases = listOf(xor, xstusd, kusd, vxor)
    private val dexes = snapshot.metadata.module(Pallete.DEX_MANAGER.palletName).storage(Storage.DEX_INFOS.storageName)

    /** What the node has stored, the requests it got, and what the app's own table holds. */
    private val chain = linkedMapOf<String, String>()
    private val requests = mutableListOf<RuntimeRequest>()
    private var answer: (RuntimeRequest) -> Any? = ::fromChain
    private val storedBases = mutableListOf<BasePoolWithTokenLocal>()
    private val stored = linkedMapOf<Pair<String, String>, BasicPoolLocal>()
    private val owned = mutableSetOf<Pair<String, String>>()
    private val tokens = mutableMapOf<String, TokenBalanceMetadata>()
    private val metadataQueries = mutableListOf<List<String>>()

    private fun token(index: Int) = "0xaa" + index.toString(16).padStart(62, '0')
    private fun u128(value: BigInteger) =
        (0 until 16).joinToString("") { value.shiftRight(it * 8).and(BigInteger.valueOf(255)).toString(16).padStart(2, '0') }
    private fun baseRow(id: String, dex: Int) =
        BasePoolWithTokenLocal(PoolBaseTokenLocal(id, dex), TokenLocal(id, id, id, 18, true, "SORA", false))
    private fun account(base: String, target: String) = (base + target).fromHexParts()
    private fun String.fromHexParts() = ByteArray(32) { index -> (hashCode() shr (index % 4 * 8)).toByte().plus(index).toByte() }

    private fun addDexes() = bases.forEachIndexed { index, base ->
        val key = dexes.storageKey(snapshot, index.toBigInteger())
        chain[key] = "0x" + base.drop(2) + xstusd.drop(2) + "01"
    }

    private fun addPool(
        base: String,
        target: String,
        reserveBase: String = "2000000000000000000",
        reserveTarget: String = "3000000",
        issuance: String? = "5000000000000000000",
        precision: Int = 6,
        whitelistName: String = "SORA",
    ) {
        tokens[target] = TokenBalanceMetadata(target, precision, whitelistName)
        val id = account(base, target)
        chain[snapshot.reservesKey(base, target.fromHex())] = "0x" + u128(BigInteger(reserveBase)) + u128(BigInteger(reserveTarget))
        chain[snapshot.poolKey(Storage.PROPERTIES, base.mapCodeToken(), target.fromHex().mapCodeToken())] =
            "0x" + id.toHexString() + "00".repeat(32)
        if (issuance != null) chain[snapshot.poolKey(Storage.TOTAL_ISSUANCES, id)] = "0x" + u128(BigInteger(issuance))
    }

    private fun RuntimeSnapshot.poolKey(storage: Storage, vararg arguments: Any) =
        metadata.module(Pallete.POOL_XYK.palletName).storage(storage.storageName).storageKey(this, *arguments)

    private fun fromChain(request: RuntimeRequest): Any? = when (request.method) {
        "state_getKeys" -> chain.keys.filter { it.startsWith(request.params.single() as String) }
        "state_getStorage" -> chain[request.params.single()]
        "state_queryStorageAt" -> listOf(
            mapOf(
                "block" to "0x" + "ab".repeat(32),
                "changes" to (request.params.first() as List<*>).map { listOf(it, chain[it]) },
            )
        )
        else -> error("Unexpected RPC ${request.method}")
    }

    @Before fun setup() {
        mockkStatic("androidx.room.RoomDatabaseKt")
        every { db.poolDao() } returns pools; every { db.assetDao() } returns assets
        coEvery { runtime.getRuntimeSnapshot() } returns snapshot
        every { runtime.toSoraAddress(any()) } answers { firstArg<ByteArray>().toAddress(69.toShort()) }
        coEvery { assets.getTokenBalanceMetadataByIds(any()) } answers {
            val ids = firstArg<List<String>>()
            metadataQueries += ids
            // SQL does not guarantee the order of the returned rows.
            ids.mapNotNull(tokens::get).reversed()
        }
        coEvery { pools.getPoolBaseTokens() } answers { storedBases.toList() }
        coEvery { pools.getBasicPools() } answers { stored.values.toList() }
        coEvery { pools.getOwnedBasicPools() } answers { stored.values.filter { (it.tokenIdBase to it.tokenIdTarget) in owned } }
        coEvery { pools.insertBasicPools(any()) } answers {
            firstArg<List<BasicPoolLocal>>().forEach { stored[it.tokenIdBase to it.tokenIdTarget] = it }
        }
        // As the tables are declared: the accounts' rows go with the pool they belong to.
        coEvery { pools.deleteBasicPools(any()) } answers {
            firstArg<List<BasicPoolLocal>>().forEach { (it.tokenIdBase to it.tokenIdTarget).let { key -> stored -= key; owned -= key } }
        }
        coEvery { db.withTransaction(any<suspend () -> Unit>()) } coAnswers { secondArg<suspend () -> Unit>().invoke() }
        coEvery { pools.clearPoolBaseTokens() } answers { storedBases.clear() }
        coEvery { pools.insertPoolBaseTokens(any()) } answers {
            firstArg<List<PoolBaseTokenLocal>>().forEach { storedBases += baseRow(it.tokenId, it.dexId) }
        }
        every { socket.jsonMapper } returns Gson()
        every { socket.executeRequest(any(), any(), any()) } answers {
            val request = firstArg<RuntimeRequest>()
            synchronized(requests) { requests += request }
            val callback = thirdArg<SocketService.ResponseListener<RpcResponse>>()
            try { callback.onNext(RpcResponse("2.0", answer(request), request.id, null)) }
            catch (error: Throwable) { callback.onError(error) }
            mockk(relaxed = true)
        }
        bases.forEachIndexed { index, base -> storedBases += baseRow(base, index) }
    }

    @After fun tearDown() = unmockkStatic("androidx.room.RoomDatabaseKt")

    private fun assertDecimal(expected: String, actual: BigDecimal) = assertEquals(expected, 0, BigDecimal(expected).compareTo(actual))

    private val userRows = slot<List<UserPoolLocal>>()

    private fun accountRepository(vararg groups: Pair<String, List<String>>, api: SubstrateApi = mockk()): PolkaswapSubscriptionRepositoryImpl {
        val explorer = mockk<BlockExplorerManager>()
        coEvery { explorer.updatePoolsSbApy() } just Runs
        coEvery { pools.getPoolsList("owner") } returns emptyList()
        coEvery { pools.clearTable("owner") } just Runs
        coEvery { pools.insertUserPools(capture(userRows)) } just Runs
        // A requested pool can be absent from the returned data.
        coEvery { api.getUserPoolsTokenIds("owner") } returns groups.map { (base, ids) ->
            base to (ids + token(0)).map { it.fromHex() }
        }
        groups.forEach { (base, ids) ->
            coEvery { assets.getPrecisionOfToken(base) } returns if (base == xor) 2 else 3
            coEvery { api.getUserPoolsData("owner", base, any()) } returns ids.map { id ->
                PoolDataDto(base, id, 12345.toBigInteger(), 2345678.toBigInteger(), 56789.toBigInteger(), 34560.toBigInteger(), "reserve-$id")
            }
        }
        return PolkaswapSubscriptionRepositoryImpl(db, api, SwapMarketMapper(), mockk(), explorer, runtime, socket, whitelist)
    }

    @Test fun `account pools query returned targets per base and keep owned liquidity in response order`() = runTest {
        val listed = token(1)
        val hidden = token(2)
        val targets = listOf(hidden, token(3), token(4), token(5), listed, hidden)
        val repository = accountRepository(xor to targets, xstusd to emptyList(), kusd to listOf(listed))
        tokens[listed] = TokenBalanceMetadata(listed, 6, "Community")
        tokens[hidden] = TokenBalanceMetadata(hidden, 0, "")
        tokens[token(3)] = TokenBalanceMetadata(token(3), 6, "")
        every { whitelist.blacklistIds } returns setOf(hidden, token(4))
        val old = UserPoolLocal(xor, listed, "owner", BigDecimal.ZERO, favorite = false, sortOrder = 7)
        coEvery { pools.getPoolsList("owner") } returns listOf(UserPoolJoinedLocal(old, mockk()))

        repository.updateAccountPools("owner")

        assertEquals(listOf(targets.distinct(), listOf(listed)), metadataQueries)
        val rows = userRows.captured
        assertEquals(listOf(xor to hidden, xor to listed, xor to hidden, kusd to listed), rows.map { it.userTokenIdBase to it.userTokenIdTarget })
        assertEquals(listOf(2, 7, 3, 4), rows.map { it.sortOrder })
        assertEquals(listOf(true, false, true, true), rows.map { it.favorite })
        assertTrue(rows.all { it.accountAddress == "owner" })
        assertDecimal("345.6", rows.first().poolProvidersBalance)
        assertDecimal("34.56", rows.last().poolProvidersBalance)
        assertEquals(rows.map { it.userTokenIdBase to it.userTokenIdTarget }.toSet(), stored.keys)
        assertDecimal("2345678", stored.getValue(xor to hidden).reserveTarget)
        val pool = stored.getValue(kusd to listed)
        assertDecimal("12.345", pool.reserveBase)
        assertDecimal("2.345678", pool.reserveTarget)
        assertDecimal("56.789", pool.totalIssuance)
        assertEquals("reserve-$listed", pool.reservesAccount)
        coVerifyOrder {
            pools.clearTable("owner")
            pools.insertBasicPools(any())
            pools.insertUserPools(any())
        }
    }

    @Test fun `account target batches stay within 900 ids and preserve rows across batches`() = runTest {
        val targets = (1..901).map(::token)
        targets.forEach { tokens[it] = TokenBalanceMetadata(it, 6, "SORA") }
        accountRepository(xor to targets).updateAccountPools("owner")
        assertEquals(targets.chunked(900), metadataQueries)
        assertEquals(targets, userRows.captured.map { it.userTokenIdTarget })
    }

    @Test fun `account pool refresh still requires base precision before requesting pools`() = runTest {
        val api = mockk<SubstrateApi>()
        val repository = accountRepository(xor to listOf(token(1)), api = api)
        coEvery { assets.getPrecisionOfToken(xor) } returns null
        assertTrue(runCatching { repository.updateAccountPools("owner") }.exceptionOrNull() is IllegalArgumentException)
        coVerify(exactly = 0) { api.getUserPoolsData(any(), any(), any()); pools.clearTable(any()) }
        assertTrue(metadataQueries.isEmpty())
    }

    @Test fun `account metadata errors and cancellation propagate without replacing pools`() = runTest {
        val repository = accountRepository(xor to listOf(token(1)), kusd to listOf(token(2)))
        tokens[token(1)] = TokenBalanceMetadata(token(1), 6, "SORA")
        for (failure in listOf(IllegalStateException("database"), CancellationException("cancelled"))) {
            coEvery { assets.getTokenBalanceMetadataByIds(listOf(token(2))) } throws failure
            assertSame(failure, runCatching { repository.updateAccountPools("owner") }.exceptionOrNull())
        }
        coVerify(exactly = 0) { pools.clearTable(any()); pools.insertBasicPools(any()); pools.insertUserPools(any()) }
    }

    @Test fun `every pool of the four DEXes is stored with its own amounts`() = runTest {
        val targets = listOf(token(1), token(2))
        bases.forEachIndexed { index, base -> targets.forEach { addPool(base, it, reserveBase = "${index + 1}234567890123456789") } }
        addPool(vxor, kusd, reserveTarget = "7000000000000000000", precision = 18)
        subject.updateBasicPools()
        assertEquals(bases.flatMap { base -> targets.map { base to it } }.toSet() + (vxor to kusd), stored.keys)
        bases.forEachIndexed { index, base ->
            val pool = stored.getValue(base to targets[0])
            assertDecimal("${index + 1}.234567890123456789", pool.reserveBase); assertDecimal("3", pool.reserveTarget)
            assertDecimal("5", pool.totalIssuance); assertEquals(account(base, targets[0]).toAddress(69.toShort()), pool.reservesAccount)
        }
        assertDecimal("7", stored.getValue(vxor to kusd).reserveTarget)
    }

    @Test fun `the whole chain is read in a few requests`() = runTest {
        // The pools of mainnet on 2026-12-24: XOR 322, XSTUSD 48, KUSD 29 and VXOR 33.
        bases.zip(listOf(322, 48, 29, 33)).forEach { (base, count) -> repeat(count) { addPool(base, token(it + 1)) } }
        subject.updateBasicPools()
        assertEquals(432, stored.size)
        assertEquals(322, metadataQueries.single().size)
        assertEquals(tokens.keys, metadataQueries.single().toSet())
        assertTrue("${requests.size} requests", requests.size <= 4 + 3 * 5)
        requests.filter { it.method == "state_queryStorageAt" }.forEach {
            assertTrue((it.params.first() as List<*>).size <= SubstrateCalls.DEFAULT_ASSETS_PAGE_SIZE)
        }
    }

    @Test fun `target metadata queries stay within the SQLite parameter limit`() = runTest {
        repeat(1000) { addPool(xor, token(it + 1)) }
        subject.updateBasicPools()
        assertEquals(1000, stored.size)
        assertEquals(2, metadataQueries.size)
        assertTrue(metadataQueries.all { it.size <= 999 })
        assertEquals(tokens.keys, metadataQueries.flatten().toSet())
    }

    @Test fun `a page the node does not answer in full changes nothing that is stored`() = runTest {
        repeat(150) { addPool(xor, token(it + 1)) }
        subject.updateBasicPools(); val before = stored.toMap()
        addPool(xor, token(900)); chain.remove(snapshot.reservesKey(xor, token(1).fromHex()))
        fun changes(request: RuntimeRequest, change: (List<Any?>) -> List<Any?>): Any? =
            if (request.method != "state_queryStorageAt") fromChain(request)
            else listOf(mapOf("block" to "0x" + "ab".repeat(32), "changes" to change((request.params.first() as List<*>).map { listOf(it, chain[it]) })))
        val failures = listOf<(RuntimeRequest) -> Any?>(
            { request -> changes(request) { it.drop(1) } },
            { request -> changes(request) { it + it.takeLast(1) } },
            { request -> if (request.method == "state_queryStorageAt") emptyList<Any>() else fromChain(request) },
            { request -> if (request.method == "state_queryStorageAt") error("offline") else fromChain(request) },
            { error("offline") },
        )
        failures.forEach { failure ->
            answer = failure
            assertTrue(runCatching { subject.updateBasicPools() }.isFailure)
            assertEquals(before, stored)
        }
        answer = ::fromChain
        subject.updateBasicPools()
        assertEquals(before.keys - (xor to token(1)) + (xor to token(900)), stored.keys)
    }

    @Test fun `pools that left the chain are removed`() = runTest {
        addPool(xor, token(1)); addPool(kusd, token(1)); subject.updateBasicPools()
        chain.remove(snapshot.reservesKey(kusd, token(1).fromHex())); subject.updateBasicPools()
        assertEquals(setOf(xor to token(1)), stored.keys)
    }

    @Test fun `a token on no list is never read and cannot be stored`() = runTest {
        addPool(xor, token(1), whitelistName = "Community")
        addPool(xor, token(2), whitelistName = "")
        addPool(xor, token(3))
        tokens.remove(token(3)) // A missing token has no precision.
        subject.updateBasicPools()
        assertEquals(setOf(xor to token(1)), stored.keys)
        val asked = requests.filter { it.method != "state_getKeys" }.flatMap { it.params }.toString()
        listOf(token(2), token(3)).forEach { assertFalse(snapshot.reservesKey(xor, it.fromHex()) in asked) }
    }

    @Test fun `liquidity an account owns in a pair that is not listed survives the refresh`() = runTest {
        addPool(xor, token(1))
        addPool(kusd, token(2), whitelistName = "")
        addPool(vxor, token(2), whitelistName = "")
        // Stored by the read of the account's own pools; the other row is a pool nobody here owns.
        listOf(kusd, vxor).forEach { stored[it to token(2)] = BasicPoolLocal(it, token(2), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, "") }
        owned += kusd to token(2)
        repeat(2) {
            subject.updateBasicPools()
            assertEquals(setOf(kusd to token(2)), owned)
            assertEquals(setOf(xor to token(1), kusd to token(2)), stored.keys)
        }
    }

    @Test fun `without stored DEXes they are read from the chain instead of finding no pools`() = runTest {
        storedBases.clear(); addDexes(); bases.forEach { addPool(it, token(1)) }
        val before = BasicPoolLocal(xor, token(1), BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, "")
        stored[xor to token(1)] = before
        answer = { error("offline") }
        assertTrue(runCatching { subject.updateBasicPools() }.isFailure)
        assertEquals(mapOf((xor to token(1)) to before), stored); assertTrue(storedBases.isEmpty())
        answer = ::fromChain
        subject.updateBasicPools()
        assertEquals(bases.mapIndexed { index, base -> index to base }, storedBases.map { it.base.dexId to it.base.tokenId }.sortedBy { it.first })
        assertEquals(bases.map { it to token(1) }.toSet(), stored.keys)
    }

    @Test fun `a pool without issuance or account is stored without one`() = runTest {
        addPool(xor, token(1), issuance = null); addPool(xor, token(2))
        chain.remove(snapshot.poolKey(Storage.PROPERTIES, xor.mapCodeToken(), token(2).fromHex().mapCodeToken()))
        subject.updateBasicPools()
        assertDecimal("0", stored.getValue(xor to token(1)).totalIssuance); assertNotEquals("", stored.getValue(xor to token(1)).reservesAccount)
        assertDecimal("0", stored.getValue(xor to token(2)).totalIssuance); assertEquals("", stored.getValue(xor to token(2)).reservesAccount)
    }
}
