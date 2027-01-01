package jp.co.soramitsu.sora.substrate.substrate

import com.google.gson.Gson
import io.mockk.*
import jp.co.soramitsu.sora.substrate.response.StateQueryResponse
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import jp.co.soramitsu.sora.substrate.runtime.poolPropertiesKey
import jp.co.soramitsu.sora.substrate.runtime.poolTotalIssuanceKey
import jp.co.soramitsu.sora.substrate.runtime.reservesKey
import jp.co.soramitsu.sora.substrate.testing.TestRuntimeSnapshots
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.exception.RpcException
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.RuntimeRequest
import jp.co.soramitsu.xsubstrate.wsrpc.response.RpcError
import jp.co.soramitsu.xsubstrate.wsrpc.response.RpcResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.*
import org.junit.Assert.*
import java.math.BigInteger

class SubstratePoolReadTest {
    private val socket = mockk<SocketService>()
    private val runtime = mockk<RuntimeManager>()
    private val subject = SubstrateApiImpl(socket, runtime)
    private val cancellable = mockk<SocketService.Cancellable>(relaxed = true)
    private val snapshot get() = TestRuntimeSnapshots.mainnet133
    private val block = "0x" + "ab".repeat(32)
    private val stored = mutableMapOf<String, String?>()
    private var nodeError: (RuntimeRequest) -> RpcError? = { null }
    private val requests = mutableListOf<RuntimeRequest>()
    private var reply: (RuntimeRequest) -> Any? = { error("Unexpected RPC ${it.method}") }
    private val xor = "0x02" + "00".repeat(31)
    private val valId = "0x04" + "00".repeat(31)
    private val reward = "0x05" + "00".repeat(31)
    private val reserve = "11".repeat(32).fromHex()
    private val owner = "22".repeat(32).fromHex().toAddress(42.toShort())
    private val first = BigInteger("123456789012345678901234567890")
    private val second = BigInteger("98765432109876543210")
    @Before fun setup() {
        every { socket.jsonMapper } returns Gson()
        coEvery { runtime.getRuntimeSnapshot() } returns TestRuntimeSnapshots.mainnet133
        every { runtime.toSoraAddress(any()) } answers { firstArg<ByteArray>().toAddress(69.toShort()) }
        every { socket.executeRequest(any(), any(), any()) } answers {
            val request = firstArg<RuntimeRequest>(); requests.add(request)
            val callback = thirdArg<SocketService.ResponseListener<RpcResponse>>()
            try {
                val error = nodeError(request)
                callback.onNext(RpcResponse("2.0", if (error == null) reply(request) else null, request.id, error))
            } catch (error: Throwable) {
                callback.onError(error)
            }
            cancellable
        }
    }
    private fun u128(value: BigInteger) = (0 until 16).joinToString("") { value.shiftRight(it * 8).and(BigInteger.valueOf(255)).toString(16).padStart(2, '0') }
    private fun replies(vararg values: Any?) { var index = 0; reply = { check(index < values.size) { "Unexpected request ${it.method}" }; values[index++] } }
    @Test fun `pool reserves decode both full precision integers`() = runTest {
        replies("0x" + u128(first) + u128(second))
        assertEquals(first to second, subject.getPoolReserves(xor, valId))
        assertEquals("state_getStorage", requests.single().method)
    }
    @Test fun `missing pool reserve is absent rather than invented zero`() = runTest {
        replies(null); assertNull(subject.getPoolReserves(xor, valId))
    }
    @Test fun `malformed pool reserves cannot be used as valid balances`() = runTest {
        replies("0x01")
        try { subject.getPoolReserves(xor, valId); fail("Incomplete SCALE reserve") } catch (_: Exception) { }
    }
    @Test fun `reserve account is first account in pool properties`() = runTest {
        replies("0x" + "11".repeat(32) + "33".repeat(32))
        assertArrayEquals(reserve, subject.getPoolReserveAccount(xor, valId.fromHex()))
    }
    @Test fun `pool without properties has no reserve account`() = runTest {
        replies(null); assertNull(subject.getPoolReserveAccount(xor, valId.fromHex()))
    }
    @Test fun `pool issuance retains integer precision`() = runTest {
        replies("0x" + u128(first)); assertEquals(first, subject.getPoolTotalIssuances(reserve))
    }
    @Test fun `pool without issuance remains absent`() = runTest {
        replies(null); assertNull(subject.getPoolTotalIssuances(reserve))
    }
    private val reservesKey get() = snapshot.reservesKey(xor, valId.fromHex())
    private val propertiesKey get() = snapshot.poolPropertiesKey(xor, valId.fromHex())
    private val issuanceKey get() = snapshot.poolTotalIssuanceKey(reserve)
    private val providerKey get() = providerKey(reserve)
    private fun providerKey(account: ByteArray) = snapshot.metadata.module("PoolXYK").storage("PoolProviders")
        .storageKey(snapshot, account, owner.toAccountId())

    private fun addPool(
        token: ByteArray = valId.fromHex(),
        account: ByteArray = reserve,
        amount: BigInteger = first,
        provider: BigInteger = second,
    ) {
        stored[snapshot.reservesKey(xor, token)] = "0x" + u128(amount) + u128(second)
        stored[snapshot.poolPropertiesKey(xor, token)] = account.toHexString(true) + "33".repeat(32)
        stored[snapshot.poolTotalIssuanceKey(account)] = "0x" + u128(amount)
        stored[providerKey(account)] = "0x" + u128(provider)
    }

    private fun keys(request: RuntimeRequest): List<String> {
        assertEquals("state_queryStorageAt", request.method)
        return (request.params.first() as List<*>).map { it as String }
    }

    private fun answer(
        request: RuntimeRequest,
        hash: String? = block,
        transform: (List<List<String?>>) -> List<List<String?>> = { it },
    ): List<Map<String, Any?>> {
        val changes = keys(request).reversed().map { listOf(it, stored.getValue(it)) }
        return listOf(mapOf("block" to hash, "changes" to transform(changes)))
    }

    @Test fun `pool reads preserve input order duplicates and exact amounts across reversed answers`() = runTest {
        val max = BigInteger.ONE.shiftLeft(128) - BigInteger.ONE
        addPool()
        addPool(reward.fromHex(), "44".repeat(32).fromHex(), max, max)
        reply = { answer(it) }
        val pools = subject.getUserPoolsData(owner, xor, listOf(valId.fromHex(), reward.fromHex(), valId.fromHex()))
        assertEquals(listOf(valId, reward, valId), pools.map { it.assetId })
        assertEquals(pools[0], pools[2])
        val pool = pools.first()
        assertEquals(xor, pool.baseAssetId)
        assertEquals(first, pool.reservesFirst)
        assertEquals(second, pool.reservesSecond)
        assertEquals(first, pool.totalIssuance)
        assertEquals(second, pool.poolProvidersBalance)
        assertEquals(reserve.toAddress(69.toShort()), pool.reservesAccount)
        assertEquals(max, pools[1].reservesFirst)
        assertEquals(max, pools[1].totalIssuance)
        assertEquals(max, pools[1].poolProvidersBalance)
        assertEquals(listOf(4, 2, 2), requests.map { keys(it).size })
        assertEquals(1, requests.first().params.size)
        assertTrue(requests.drop(1).all { it.params[1] == block })
        coVerify(exactly = 1) { runtime.getRuntimeSnapshot() }
    }

    @Test fun `only an explicit null provider means zero ownership of an existing pool`() = runTest {
        addPool()
        stored[providerKey] = null
        reply = { answer(it) }
        assertEquals(BigInteger.ZERO, subject.getUserPoolsData(owner, xor, listOf(valId.fromHex())).single().poolProvidersBalance)
    }

    @Test fun `null reserves properties or issuance omit only that pool and preserve lookup dependencies`() = runTest {
        addPool(reward.fromHex(), "44".repeat(32).fromHex())
        reply = { answer(it) }
        for (missing in listOf(reservesKey, propertiesKey, issuanceKey)) {
            requests.clear()
            addPool()
            stored[missing] = null
            val pools = subject.getUserPoolsData(owner, xor, listOf(valId.fromHex(), reward.fromHex()))
            assertEquals(reward, pools.single().assetId)
            val requested = requests.flatMap(::keys)
            if (missing == propertiesKey) assertFalse(issuanceKey in requested)
            if (missing != reservesKey) assertFalse(providerKey in requested)
        }
    }

    @Test fun `an empty dependent stage makes no RPC calls`() = runTest {
        reply = { answer(it) }
        for ((index, missing) in listOf(propertiesKey, issuanceKey).withIndex()) {
            requests.clear()
            addPool()
            stored[missing] = null
            assertTrue(subject.getUserPoolsData(owner, xor, listOf(valId.fromHex())).isEmpty())
            assertEquals(index + 1, requests.size)
        }
    }

    @Test fun `malformed SCALE at any stage fails the entire wallet read`() = runTest {
        addPool(reward.fromHex(), "44".repeat(32).fromHex())
        reply = { answer(it) }
        for (key in listOf(reservesKey, propertiesKey, issuanceKey, providerKey)) {
            addPool()
            stored[key] = "0x01"
            val result = runCatching { subject.getUserPoolsData(owner, xor, listOf(reward.fromHex(), valId.fromHex())) }
            assertTrue(result.isFailure)
        }
    }

    @Test fun `a missing duplicated unexpected or malformed provider row is never zero`() = runTest {
        addPool()
        val failures = listOf<(RuntimeRequest) -> Any>(
            { emptyList<Any>() },
            { answer(it) + answer(it) },
            { request -> answer(request) { emptyList() } },
            { request -> answer(request) { it + it } },
            { request -> answer(request) { listOf(listOf("unknown", null)) } },
            { request -> answer(request) { listOf(listOf(providerKey)) } },
            { answer(it, "0x" + "cd".repeat(32)) },
        )
        for (failure in failures) {
            reply = { if (providerKey in keys(it)) failure(it) else answer(it) }
            val error = runCatching { subject.getUserPoolsData(owner, xor, listOf(valId.fromHex())) }.exceptionOrNull()
            assertEquals(StateQueryResponse.STORAGE_ANSWER_INCOMPLETE, error?.message)
        }
    }

    @Test fun `an unpinned first answer cannot be joined to another read`() = runTest {
        addPool()
        reply = { answer(it, null) }
        val error = runCatching { subject.getUserPoolsData(owner, xor, listOf(valId.fromHex())) }.exceptionOrNull()
        assertEquals(StateQueryResponse.STORAGE_ANSWER_INCOMPLETE, error?.message)
        assertEquals(1, requests.size)
    }

    @Test fun `node errors transport failures and cancellation propagate without partial pools`() = runTest {
        addPool()
        val tokens = listOf(valId.fromHex())
        reply = { answer(it) }
        nodeError = { if (providerKey in keys(it)) RpcError(-32000, "state pruned") else null }
        val error = runCatching { subject.getUserPoolsData(owner, xor, tokens) }.exceptionOrNull()
        assertTrue(error is RpcException)
        assertEquals("state pruned", error?.message)
        nodeError = { null }
        for (failure in listOf(IllegalStateException("offline"), CancellationException("wallet changed"))) {
            reply = { if (issuanceKey in keys(it)) throw failure else answer(it) }
            val result = runCatching { subject.getUserPoolsData(owner, xor, tokens) }
            assertEquals(failure::class, result.exceptionOrNull()?.let { it::class })
        }
    }

    private fun token(index: Int) = index.toString(16).padStart(64, '0').fromHex()

    @Test fun `large wallets page unique keys at one block and restore token order`() = runTest {
        val tokens = (1..205).map(::token)
        tokens.forEachIndexed { i, id -> addPool(id, id, provider = i.toBigInteger()) }
        reply = { answer(it) }
        val pools = subject.getUserPoolsData(owner, xor, tokens + tokens.first().copyOf())
        assertEquals((0..204).map { it.toBigInteger() } + BigInteger.ZERO, pools.map { it.poolProvidersBalance })
        assertEquals(listOf(100, 100, 100, 100, 10, 100, 100, 5, 100, 100, 5), requests.map { keys(it).size })
        assertTrue(requests.drop(1).all { it.params[1] == block })
        coVerify(exactly = 1) { runtime.getRuntimeSnapshot() }
    }

    @Test fun `cancelling a large read cancels outstanding pages and schedules no more`() = runTest {
        val ready = CompletableDeferred<Unit>()
        every { socket.executeRequest(any(), any(), any()) } answers {
            val request = firstArg<RuntimeRequest>()
            requests += request
            if (requests.size == 1) {
                val changes = keys(request).map { listOf(it, null) }
                val result = listOf(mapOf("block" to block, "changes" to changes))
                thirdArg<SocketService.ResponseListener<RpcResponse>>().onNext(RpcResponse("2.0", result, request.id, null))
            }
            if (requests.size == 5) ready.complete(Unit)
            cancellable
        }
        val read = async { subject.getUserPoolsData(owner, xor, (1..305).map(::token)) }
        ready.await()
        read.cancelAndJoin()
        assertTrue(read.isCancelled)
        assertEquals(5, requests.size)
        verify(exactly = 4) { cancellable.cancel() }
    }

    @Test fun `empty requested token list makes no RPC calls`() = runTest {
        assertTrue(subject.getUserPoolsData(owner, xor, emptyList()).isEmpty()); assertTrue(requests.isEmpty())
    }
    @Test fun `account pool tokens decode their exact asset bytes and base identity`() = runTest {
        val key = "0x" + "aa".repeat(48) + xor.removePrefix("0x")
        replies(listOf(key), "0x08" + valId.removePrefix("0x") + reward.removePrefix("0x"))
        val pair = subject.getUserPoolsTokenIds(owner).single()
        assertEquals(xor, pair.first); assertEquals(2, pair.second.size)
        assertArrayEquals(valId.fromHex(), pair.second[0]); assertArrayEquals(reward.fromHex(), pair.second[1])
    }
    @Test fun `account with no pool keys does not query storage values`() = runTest {
        replies(emptyList<String>()); assertTrue(subject.getUserPoolsTokenIds(owner).isEmpty())
        assertEquals("state_getKeys", requests.single().method)
    }
    @Test fun `available path sends dex and ordered assets`() = runTest {
        replies(true); assertTrue(subject.isSwapAvailable(xor, valId, 1))
        assertEquals("liquidityProxy_isPathAvailable", requests.single().method); assertEquals(listOf(1, xor, valId), requests.single().params)
    }
    @Test fun `enabled liquidity sources retain runtime ordering`() = runTest {
        replies(listOf("XYKPool", "XSTPool")); assertEquals(listOf("XYKPool", "XSTPool"), subject.fetchAvailableSources(xor, valId, 1))
        assertEquals("liquidityProxy_listEnabledSourcesForPath", requests.single().method); assertEquals(listOf(1, xor, valId), requests.single().params)
    }
    @Test fun `pair availability keeps false and sends the requested dex`() = runTest {
        replies(false); assertFalse(subject.isPairEnabled(xor, valId, 1))
        assertEquals("tradingPair_isPairEnabled", requests.single().method); assertEquals(listOf(1, xor, valId), requests.single().params)
    }
    @Test fun `cancelled pool read is not reported as an empty wallet`() = runTest {
        reply = { throw CancellationException("wallet changed") }
        try { subject.getUserPoolsTokenIds(owner); fail("Cancellation") } catch (_: CancellationException) { }
    }
}
