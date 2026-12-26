package jp.co.soramitsu.common.hashi

import java.io.IOException
import java.math.BigInteger
import jp.co.soramitsu.common.ethereum.EthAbi
import jp.co.soramitsu.common.ethereum.EthHex
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Ethereum and SORA JSON-RPC clients against scripted endpoints. */
class HashiRpcClientsTest {

    /** Answers each request with [answer] (method, params) → result | error | throw. */
    private class Scripted(
        val answer: (endpoint: String, method: String, params: JsonArray) -> Any?,
    ) : HashiRpcTransport {
        val calls = mutableListOf<Pair<String, String>>()

        override suspend fun post(endpoint: String, body: String): String {
            val request = Json.parseToJsonElement(body).jsonObject
            val method = request.getValue("method").jsonPrimitive.content
            val id = request.getValue("id").jsonPrimitive.long
            calls += endpoint to method
            return when (val result = answer(endpoint, method, request.getValue("params").jsonArray)) {
                is Throwable -> throw result
                is RpcError -> buildJsonObject {
                    put("jsonrpc", "2.0"); put("id", id)
                    put("error", buildJsonObject {
                        put("code", result.code); put("message", result.message)
                        if (result.data != null) put("data", result.data)
                    })
                }.toString()
                else -> buildJsonObject {
                    put("jsonrpc", "2.0"); put("id", id)
                    put("result", result as? JsonElement ?: (result as? String)?.let(::JsonPrimitive) ?: JsonNull)
                }.toString()
            }
        }
    }

    private class RpcError(val code: Int, val message: String, val data: String? = null)

    private val endpoints = listOf("https://a.example", "https://b.example")

    @Test
    fun `an endpoint on another chain is never used and the next one answers`() = runBlocking {
        val transport = Scripted { endpoint, method, _ ->
            when {
                method == "eth_chainId" && endpoint.contains("a.") -> "0x5"
                method == "eth_chainId" -> "0x1"
                method == "eth_blockNumber" -> "0x10"
                else -> error(method)
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        assertEquals(BigInteger.valueOf(16), client.blockNumber())
        assertEquals(BigInteger.valueOf(16), client.blockNumber())
        // a.example was asked for its chain once and then left out.
        assertEquals(1, transport.calls.count { it.first.contains("a.") })
        assertEquals(listOf("eth_chainId", "eth_blockNumber", "eth_blockNumber"), transport.calls.filter { it.first.contains("b.") }.map { it.second })
    }

    @Test
    fun `transport failures and rate limits fail over, every endpoint failing is unavailable`() = runBlocking {
        val transport = Scripted { endpoint, method, _ ->
            when {
                endpoint.contains("a.") && method == "eth_chainId" -> IOException("down")
                method == "eth_chainId" -> "0x1"
                endpoint.contains("b.") -> RpcError(-32005, "rate limit exceeded")
                else -> error("unreachable")
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        assertTrue(runCatching { client.blockNumber() }.exceptionOrNull() is HashiRpcUnavailableException)
    }

    @Test
    fun `a revert is final and its reason is decoded`() = runBlocking {
        val reason = EthAbi.selector("Error(string)") + EthAbi.uintWord(BigInteger.valueOf(32)) +
            EthAbi.uintWord(BigInteger.valueOf(19)) + "txHash already used".toByteArray().copyOf(32)
        val transport = Scripted { _, method, _ ->
            when (method) {
                "eth_chainId" -> "0x1"
                "eth_estimateGas" -> RpcError(3, "execution reverted: txHash already used", EthHex.encode(reason))
                "eth_call" -> RpcError(-32000, "execution reverted")
                else -> error(method)
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        val estimate = runCatching { client.estimateGas(ByteArray(20), ByteArray(20), ByteArray(4)) }.exceptionOrNull()
        assertTrue(estimate is EthCallRevertedException)
        assertEquals("txHash already used", (estimate as EthCallRevertedException).reason)
        val call = runCatching { client.call(ByteArray(20), ByteArray(4)) }.exceptionOrNull() as EthCallRevertedException
        assertNull(call.reason)
        // Only the first endpoint was asked: a revert is the chain's answer, not the node's.
        assertTrue(transport.calls.none { it.first.contains("b.") })
    }

    @Test
    fun `a refusal after an earlier endpoint took the transaction without answering is unknown, not a refusal`() = runBlocking {
        val hash = ByteArray(32) { 9 }
        var second: Any = RpcError(-32000, "replacement transaction underpriced")
        val transport = Scripted { endpoint, method, _ ->
            when {
                method == "eth_chainId" -> "0x1"
                endpoint.contains("a.") -> IOException("timeout after the request was sent")
                else -> second
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        assertTrue(runCatching { client.sendRawTransaction(byteArrayOf(2), hash) }.exceptionOrNull() is HashiRpcUnavailableException)
        second = RpcError(-32000, "nonce too low")
        assertTrue(runCatching { client.sendRawTransaction(byteArrayOf(2), hash) }.exceptionOrNull() is HashiRpcUnavailableException)
        // "Already known" is still the node holding these very bytes.
        second = RpcError(-32000, "already known")
        assertArrayEquals(hash, client.sendRawTransaction(byteArrayOf(2), hash))
        // Reads are not affected: a final answer stays final.
        second = RpcError(3, "execution reverted")
        assertTrue(runCatching { client.estimateGas(ByteArray(20), ByteArray(20), ByteArray(4)) }.exceptionOrNull() is EthCallRevertedException)
    }

    private val transaction = ByteArray(32) { 0x4a }
    private val blockHash = "0x" + "ab".repeat(32)
    private val log = buildJsonObject {
        put("address", "0x" + "44".repeat(20))
        put("topics", JsonArray(listOf(JsonPrimitive("0x" + "12".repeat(32)))))
        put("data", "0x1234")
    }

    private fun mined(hash: ByteArray, status: String = "0x1", block: String = "0x10") = buildJsonObject {
        put("transactionHash", EthHex.encode(hash))
        put("status", status)
        put("blockNumber", block)
        put("blockHash", blockHash)
        put("logs", JsonArray(listOf(log)))
    }

    private fun receipts(first: JsonElement, second: JsonElement = first) = Scripted { endpoint, method, params ->
        when (method) {
            "eth_chainId" -> "0x1"
            "eth_getTransactionReceipt" -> {
                assertEquals(EthHex.encode(transaction), params.single().jsonPrimitive.content)
                if (endpoint == endpoints.first()) first else second
            }
            "eth_getTransactionByHash" -> JsonNull
            else -> error(method)
        }
    }

    @Test
    fun `response version must be a string and the requested id must be numeric`() {
        val wrong = listOf(
            """{"jsonrpc":2.0,"id":7,"result":null}""",
            """{"jsonrpc":"2.0","id":"7","result":null}""",
            """{"jsonrpc":"2.0","id":8,"result":null}""",
            """{"jsonrpc":"1.0","id":7,"result":null}""",
            """{"jsonrpc":"2.0","id":7}""",
        )
        val accepted = wrong.filter { runCatching { HashiJsonRpc.result(it, 7) }.isSuccess }
        assertEquals(emptyList<String>(), accepted)
        assertEquals(JsonNull, HashiJsonRpc.result("""{"jsonrpc":"2.0","id":7,"result":null}""", 7))
    }

    @Test
    fun `a response cannot report both a result and an RPC error`() {
        val body = """{"jsonrpc":"2.0","id":7,"result":null,"error":{"code":-32000,"message":"reverted"}}"""
        assertTrue(runCatching { HashiJsonRpc.result(body, 7) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `a result accompanied by a null error is not a valid response`() {
        val body = """{"jsonrpc":"2.0","id":7,"result":null,"error":null}"""
        assertTrue(runCatching { HashiJsonRpc.result(body, 7) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `an unrelated or malformed transaction cannot count as a pending attempt`() = runBlocking {
        val correct = JsonPrimitive(EthHex.encode(transaction))
        val invalid = listOf(
            JsonObject(emptyMap()),
            buildJsonObject { put("hash", JsonNull) },
            buildJsonObject { put("hash", "0x12") },
            buildJsonObject { put("hash", EthHex.encode(ByteArray(32) { 0x54 })) },
            buildJsonObject { put("hash", correct); put("blockNumber", "invalid") },
        )
        val accepted = invalid.indices.filter { i ->
            val transport = Scripted { _, method, _ ->
                when (method) {
                    "eth_chainId" -> "0x1"
                    "eth_getTransactionReceipt" -> JsonNull
                    "eth_getTransactionByHash" -> invalid[i]
                    else -> error(method)
                }
            }
            runCatching { EthereumRpcClient(transport, endpoints).lookupEverywhere(transaction) }
                .exceptionOrNull() !is HashiRpcUnavailableException
        }
        assertEquals(emptyList<Int>(), accepted)
    }

    @Test
    fun `mined receipt must include a matching transaction hash`() = runBlocking {
        val valid = mined(transaction)
        val invalid = listOf(
            JsonObject(valid - "transactionHash"),
            JsonObject(valid + ("transactionHash" to JsonNull)),
            mined(ByteArray(32) { 0x2c }),
            mined(ByteArray(31) { 0x4a }),
        )
        val accepted = invalid.indices.filter { i ->
            runCatching { EthereumRpcClient(receipts(invalid[i]), endpoints).receipt(transaction) }
                .exceptionOrNull() !is HashiRpcUnavailableException
        }
        assertEquals(emptyList<Int>(), accepted)
    }

    @Test
    fun `a receipt without its transaction hash falls back to the matching endpoint`() = runBlocking {
        val transport = receipts(JsonObject(mined(transaction) - "transactionHash"), mined(transaction, block = "0x11"))
        val receipt = checkNotNull(EthereumRpcClient(transport, endpoints).receipt(transaction))
        assertArrayEquals(transaction, receipt.transactionHash)
        assertEquals(BigInteger.valueOf(17), receipt.blockNumber)
        assertEquals(endpoints, transport.calls.filter { it.second == "eth_getTransactionReceipt" }.map { it.first })
    }

    @Test
    fun `the receipt query ignores a response envelope belonging to a different request`() = runBlocking {
        val queried = mutableListOf<String>()
        val transport = HashiRpcTransport { endpoint, body ->
            val request = Json.parseToJsonElement(body).jsonObject
            val id = request.getValue("id").jsonPrimitive.long
            val receipt = request.getValue("method").jsonPrimitive.content == "eth_getTransactionReceipt"
            if (receipt) queried += endpoint
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", if (receipt && endpoint == endpoints.first()) id + 1 else id)
                put("result", if (receipt) mined(transaction) else JsonPrimitive("0x1"))
            }.toString()
        }
        val found = checkNotNull(EthereumRpcClient(transport, endpoints).receipt(transaction))
        assertEquals(endpoints, queried)
        assertArrayEquals(transaction, found.transactionHash)
    }

    @Test
    fun `an invalid transaction identity cannot mask a healthy reverted receipt`() = runBlocking {
        val transport = receipts(mined(ByteArray(32) { 0x4b }), mined(transaction, "0x0"))
        val found = checkNotNull(EthereumRpcClient(transport, endpoints).receipt(transaction))
        assertArrayEquals(transaction, found.transactionHash)
        assertEquals(0, found.status)
    }

    @Test
    fun `a malformed nonnull receipt cannot hide the matching mined transaction`() = runBlocking {
        val valid = mined(transaction)
        fun withMalformedLog(value: JsonElement) = JsonObject(valid + ("logs" to JsonArray(listOf(value))))
        val invalid = listOf(
            JsonObject(valid - "blockNumber"),
            JsonObject(valid + ("blockNumber" to JsonNull)),
            JsonObject(valid - "status"),
            mined(transaction, "0x2"),
            mined(transaction, "0x100000001"),
            JsonObject(valid - "blockHash"),
            JsonObject(valid + ("blockHash" to JsonPrimitive("0x12"))),
            JsonObject(valid - "logs"),
            JsonObject(valid + ("logs" to JsonNull)),
            JsonObject(valid + ("logs" to JsonPrimitive("invalid"))),
            withMalformedLog(JsonPrimitive("invalid")),
            withMalformedLog(JsonObject(log + ("topics" to JsonArray(listOf(JsonPrimitive("0x01")))))),
            withMalformedLog(JsonObject(log - "data")),
            withMalformedLog(JsonObject(log - "topics")),
            withMalformedLog(JsonObject(log - "address")),
        )
        val healthy = mined(transaction, block = "0x11")
        val failed = invalid.indices.filter { i ->
            val receipt = EthereumRpcClient(receipts(invalid[i], healthy), endpoints).receipt(transaction)
            receipt?.blockNumber != BigInteger.valueOf(17)
        }
        assertEquals(emptyList<Int>(), failed)
    }

    @Test
    fun `transaction lookup applies full receipt validation before narrowing status`() = runBlocking {
        val valid = mined(transaction)
        val invalid = listOf(
            mined(transaction, "0x2"),
            mined(transaction, "0x100000001"),
            mined(transaction, "0x100000000"),
            mined(ByteArray(32) { 0x54 }),
            JsonObject(valid - "transactionHash"),
            JsonObject(valid - "blockHash"),
            JsonObject(valid - "logs"),
            JsonObject(valid + ("logs" to JsonArray(listOf(JsonObject(log - "topics"))))),
        )
        val accepted = invalid.indices.filter { i ->
            runCatching { EthereumRpcClient(receipts(invalid[i]), endpoints).lookupEverywhere(transaction) }
                .exceptionOrNull() !is HashiRpcUnavailableException
        }
        assertEquals(emptyList<Int>(), accepted)
    }

    @Test
    fun `explicit null remains pending and canonical receipts preserve both statuses and the log`() = runBlocking {
        val transport = receipts(JsonNull, mined(transaction))
        assertNull(EthereumRpcClient(transport, endpoints).receipt(transaction))
        assertEquals(1, transport.calls.count { it.second == "eth_getTransactionReceipt" })
        for (status in 0..1) {
            val client = EthereumRpcClient(receipts(mined(transaction, "0x$status")), endpoints)
            val receipt = checkNotNull(client.receipt(transaction))
            assertEquals(status, receipt.status)
            assertArrayEquals(transaction, receipt.transactionHash)
            assertArrayEquals(EthHex.decode(blockHash), receipt.blockHash)
            assertArrayEquals(EthHex.decode("0x1234"), receipt.logs.single().data)
            assertEquals(EthTransactionLookup.Mined(status), client.lookupEverywhere(transaction))
        }
    }

    @Test
    fun `a deposit mapping is read from the finalized block and never from the best block`() = runBlocking {
        val key = HashiSoraStorage.loadToIncomingRequestHashKey(transaction)
        val finalized = "0x" + "11".repeat(32)
        val best = "0x" + "22".repeat(32)
        val calls = mutableListOf<String?>()
        val client = HashiSoraRpcClient(Scripted { _, method, params ->
            when (method) {
                "chain_getFinalizedHead" -> blockHash
                "chain_getHeader" -> buildJsonObject { put("number", "0x10") }
                "state_queryStorageAt" -> {
                    assertEquals(key, params.first().jsonArray.single().jsonPrimitive.content)
                    val at = params.getOrNull(1)?.jsonPrimitive?.content
                    calls += at
                    storageResponse(key, if (at == blockHash) finalized else best)
                }
                else -> error(method)
            }
        })
        assertArrayEquals(EthHex.decode(finalized), client.incomingRequestHash(transaction))
        assertEquals(listOf(blockHash), calls)
    }

    private fun storageResponse(key: String, value: String, block: String = blockHash) = buildJsonArray {
        add(buildJsonObject {
            put("block", block)
            put("changes", JsonArray(listOf(JsonArray(listOf(JsonPrimitive(key), JsonPrimitive(value))))))
        })
    }

    @Test
    fun `a transaction is absent only when at least two endpoints answer and none has it`() = runBlocking {
        val hash = ByteArray(32) { 7 }
        var a: (String) -> Any? = { null }
        var b: (String) -> Any? = { null }
        val transport = Scripted { endpoint, method, _ ->
            when {
                method == "eth_chainId" -> "0x1"
                endpoint.contains("a.") -> a(method)
                else -> b(method)
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        assertEquals(EthTransactionLookup.Unknown, client.lookupEverywhere(hash))
        // One endpoint down: not enough answers to call it absent.
        a = { IOException("down") }
        assertTrue(runCatching { client.lookupEverywhere(hash) }.exceptionOrNull() is HashiRpcUnavailableException)
        // The lagging one has nothing, the other has it mined.
        a = { null }
        b = { method -> if (method == "eth_getTransactionReceipt") mined(hash, "0x1", "0x10") else null }
        assertEquals(EthTransactionLookup.Mined(1), client.lookupEverywhere(hash))
        // Pending somewhere.
        b = { method -> if (method == "eth_getTransactionByHash") buildJsonObject { put("hash", EthHex.encode(hash)) } else null }
        assertEquals(EthTransactionLookup.Pending, client.lookupEverywhere(hash))
    }

    @Test
    fun `a status-0 receipt on one endpoint never hides the same transaction pending or mined on another`() = runBlocking {
        val hash = ByteArray(32) { 8 }
        // After a reorganisation a lagging endpoint can still hold the old, reverted receipt.
        val reverted = mined(hash, "0x0", "0x10")
        var b: (String) -> Any? = { method -> if (method == "eth_getTransactionByHash") buildJsonObject { put("hash", EthHex.encode(hash)) } else null }
        val transport = Scripted { endpoint, method, _ ->
            when {
                method == "eth_chainId" -> "0x1"
                endpoint.contains("a.") -> if (method == "eth_getTransactionReceipt") reverted else null
                else -> b(method)
            }
        }
        val client = EthereumRpcClient(transport, endpoints)
        assertEquals(EthTransactionLookup.Pending, client.lookupEverywhere(hash))
        b = { method -> if (method == "eth_getTransactionReceipt") mined(hash, "0x1", "0x11") else null }
        assertEquals(EthTransactionLookup.Mined(1), client.lookupEverywhere(hash))
        // Only then does the reverted receipt count.
        b = { null }
        assertEquals(EthTransactionLookup.Mined(0), client.lookupEverywhere(hash))
        // The other endpoint has it mined but no receipt to show: during a reorganisation that can
        // be another block, where it succeeded. It is live, never "reverted, sign it again".
        b = { method -> if (method == "eth_getTransactionByHash") buildJsonObject { put("hash", EthHex.encode(hash)); put("blockNumber", "0x10") } else null }
        assertEquals(EthTransactionLookup.Pending, client.lookupEverywhere(hash))
        // The other endpoint does not answer: a reverted receipt alone is not enough to sign again.
        b = { IOException("timeout") }
        assertTrue(runCatching { client.lookupEverywhere(hash) }.exceptionOrNull() is HashiRpcUnavailableException)
    }

    @Test
    fun `a transaction mined where no receipt can be read yet counts as live`() = runBlocking {
        val hash = ByteArray(32) { 6 }
        val transport = Scripted { endpoint, method, _ ->
            when {
                method == "eth_chainId" -> "0x1"
                endpoint.contains("a.") -> null
                method == "eth_getTransactionByHash" -> buildJsonObject { put("hash", EthHex.encode(hash)); put("blockNumber", "0x12") }
                else -> null
            }
        }
        assertEquals(EthTransactionLookup.Pending, EthereumRpcClient(transport, endpoints).lookupEverywhere(hash))
    }

    @Test
    fun `a transaction the node already has keeps its own hash, another hash is refused`() = runBlocking {
        val hash = ByteArray(32) { 9 }
        var reply: Any = RpcError(-32000, "already known")
        val client = EthereumRpcClient(Scripted { _, method, _ -> if (method == "eth_chainId") "0x1" else reply }, endpoints)
        assertArrayEquals(hash, client.sendRawTransaction(byteArrayOf(2), hash))
        reply = EthHex.encode(ByteArray(32) { 8 })
        assertTrue(runCatching { client.sendRawTransaction(byteArrayOf(2), hash) }.isFailure)
        reply = RpcError(-32000, "nonce too low")
        assertTrue(runCatching { client.sendRawTransaction(byteArrayOf(2), hash) }.exceptionOrNull() is HashiRpcErrorException)
    }

    @Test
    fun `receipts, base fee and contract reads parse`() = runBlocking {
        val block = "0x" + "ab".repeat(32)
        val client = EthereumRpcClient(
            Scripted { endpoint, method, params ->
                when (method) {
                    "eth_chainId" -> "0x1"
                    "eth_getTransactionReceipt" -> when {
                        params[0].jsonPrimitive.content.endsWith("01") -> JsonNull
                        // A receipt without its log list.
                        params[0].jsonPrimitive.content.endsWith("02") ->
                            JsonObject(mined(EthHex.decode(params[0].jsonPrimitive.content)) - "logs")
                        // The first endpoint leaves out the block hash: the next one is asked.
                        params[0].jsonPrimitive.content.endsWith("03") && endpoint == endpoints[0] ->
                            JsonObject(mined(EthHex.decode(params[0].jsonPrimitive.content)) - "blockHash")
                        else -> buildJsonObject {
                            put("transactionHash", params[0])
                            put("status", "0x1")
                            put("blockNumber", "0x10")
                            put("gasUsed", "0x5208")
                            put("logs", JsonArray(emptyList()))
                            put("blockHash", block)
                        }
                    }
                    "eth_getBlockByNumber" -> buildJsonObject { put("baseFeePerGas", "0x3b9aca00"); put("number", "0x1") }
                    "eth_call" -> EthHex.encode(EthAbi.uintWord(BigInteger.ONE))
                    else -> error(method)
                }
            },
            endpoints,
        )
        assertNull(client.receipt(ByteArray(31) + byteArrayOf(1)))
        val receipt = checkNotNull(client.receipt(ByteArray(32)))
        assertEquals(1, receipt.status)
        assertEquals(BigInteger.valueOf(16), receipt.blockNumber)
        assertArrayEquals(EthHex.decode(block), receipt.blockHash)
        assertArrayEquals(EthHex.decode(block), checkNotNull(client.receipt(ByteArray(31) + byteArrayOf(3))).blockHash)
        // Missing logs are an unreadable receipt (read again later), not an empty event list.
        assertTrue(runCatching { client.receipt(ByteArray(31) + byteArrayOf(2)) }.isFailure)
        assertEquals(BigInteger.valueOf(1_000_000_000), client.latestBaseFee())
        assertTrue(client.isUsed(HashiBridgeContract.bridge, ByteArray(32)))
    }

    @Test
    fun `what is final is read at Ethereum's finalized block`() = runBlocking {
        val asked = mutableListOf<Pair<String, String>>()
        val client = EthereumRpcClient(
            Scripted { _, method, params ->
                when (method) {
                    "eth_chainId" -> "0x1"
                    "eth_getBlockByNumber" -> {
                        asked += method to params[0].jsonPrimitive.content
                        buildJsonObject { put("number", "0x64"); put("baseFeePerGas", "0x1") }
                    }
                    "eth_getTransactionCount" -> {
                        asked += method to params[1].jsonPrimitive.content
                        "0x7"
                    }
                    "eth_call" -> {
                        asked += method to params[1].jsonPrimitive.content
                        // Claimed in the newest block, not yet in the finalized one.
                        EthHex.encode(EthAbi.uintWord(if (params[1].jsonPrimitive.content == "latest") BigInteger.ONE else BigInteger.ZERO))
                    }
                    else -> error(method)
                }
            },
            endpoints,
        )
        assertEquals(BigInteger.valueOf(100), client.finalizedBlockNumber())
        assertEquals(BigInteger.valueOf(7), client.finalizedNonce(ByteArray(20)))
        assertTrue(client.isUsed(HashiBridgeContract.bridge, ByteArray(32)))
        assertFalse(client.isUsedFinalized(HashiBridgeContract.bridge, ByteArray(32)))
        // What is final is asked of every endpoint (two here); the latest state of the first only.
        assertEquals(
            listOf(
                "eth_getBlockByNumber" to "finalized", "eth_getBlockByNumber" to "finalized",
                "eth_getTransactionCount" to "finalized", "eth_getTransactionCount" to "finalized",
                "eth_call" to "latest", "eth_call" to "finalized", "eth_call" to "finalized",
            ),
            asked,
        )
    }

    @Test
    fun `a finalized read one endpoint cannot answer is asked of the next one`() = runBlocking {
        val three = endpoints + "https://c.example"
        val client = EthereumRpcClient(
            Scripted { endpoint, method, _ ->
                when {
                    method == "eth_chainId" -> "0x1"
                    // The first endpoint has no finalized block to give (a null result) and no number.
                    endpoint == endpoints[0] -> null
                    method == "eth_getBlockByNumber" -> buildJsonObject { put("number", "0x64") }
                    method == "eth_getTransactionCount" -> "0x7"
                    method == "eth_call" -> EthHex.encode(EthAbi.uintWord(BigInteger.ONE))
                    else -> error(method)
                }
            },
            three,
        )
        assertEquals(BigInteger.valueOf(100), client.finalizedBlockNumber())
        assertEquals(BigInteger.valueOf(7), client.finalizedNonce(ByteArray(20)))
        assertTrue(client.isUsedFinalized(HashiBridgeContract.bridge, ByteArray(32)))
        // With only one endpoint able to answer, what is final is not known (never one node's word).
        val lonely = EthereumRpcClient(
            Scripted { endpoint, method, _ -> if (method == "eth_chainId") "0x1" else if (endpoint == endpoints[0]) null else "0x7" },
            endpoints,
        )
        assertTrue(runCatching { lonely.finalizedNonce(ByteArray(20)) }.exceptionOrNull() is HashiRpcUnavailableException)
    }

    @Test
    fun `what is final is the most cautious answer of the endpoints`() = runBlocking {
        val client = EthereumRpcClient(
            Scripted { endpoint, method, _ ->
                val first = endpoint == endpoints[0]
                when (method) {
                    "eth_chainId" -> "0x1"
                    // The first endpoint calls its newest block "finalized".
                    "eth_getBlockByNumber" -> buildJsonObject { put("number", if (first) "0xc8" else "0x64") }
                    "eth_getTransactionCount" -> if (first) "0x9" else "0x7"
                    "eth_call" -> EthHex.encode(EthAbi.uintWord(if (first) BigInteger.ONE else BigInteger.ZERO))
                    else -> error(method)
                }
            },
            endpoints,
        )
        assertEquals(BigInteger.valueOf(100), client.finalizedBlockNumber())
        assertEquals(BigInteger.valueOf(7), client.finalizedNonce(ByteArray(20)))
        assertFalse("paid for good only when every endpoint says so", client.isUsedFinalized(HashiBridgeContract.bridge, ByteArray(32)))
    }

    @Test
    fun `a receipt's block counts as the chain's only when most endpoints name it`() = runBlocking {
        val kept = "0x" + "aa".repeat(32)
        val dropped = "0x" + "bb".repeat(32)
        var answers = listOf<String?>(kept, kept, dropped)
        val three = endpoints + "https://c.example"
        val client = EthereumRpcClient(
            Scripted { endpoint, method, params ->
                when (method) {
                    "eth_chainId" -> "0x1"
                    "eth_getBlockByNumber" -> {
                        assertEquals("0x64", params[0].jsonPrimitive.content)
                        answers[three.indexOf(endpoint)]?.let { hash -> buildJsonObject { put("hash", hash) } }
                    }
                    else -> error(method)
                }
            },
            three,
        )
        val height = BigInteger.valueOf(100)
        // One lagging node still has the dropped block: the two others outweigh it.
        assertTrue(client.isCanonicalBlock(height, EthHex.decode(kept)))
        assertFalse("the dropped block is not the chain's", client.isCanonicalBlock(height, EthHex.decode(dropped)))
        // One for, one against, one without the height: not proven.
        answers = listOf(kept, dropped, null)
        assertFalse(client.isCanonicalBlock(height, EthHex.decode(kept)))
        // Only one endpoint answers: unknown, never a yes.
        answers = listOf(kept, null, null)
        assertTrue(runCatching { client.isCanonicalBlock(height, EthHex.decode(kept)) }.exceptionOrNull() is HashiRpcUnavailableException)
    }

    @Test
    fun `an empty number from a node is unreadable, never a zero balance`() = runBlocking {
        var reply = "0x"
        val client = EthereumRpcClient(Scripted { _, method, _ -> if (method == "eth_chainId") "0x1" else reply }, endpoints)
        // The balance is unknown: the read fails, nothing is shown as 0.
        assertTrue(runCatching { client.balance(ByteArray(20)) }.isFailure)
        reply = "0x0"
        assertEquals(BigInteger.ZERO, client.balance(ByteArray(20)))
    }

    // --- SORA ---------------------------------------------------------------------------------

    private fun soraClient(values: Map<String, String?>, fail: Boolean = false) = HashiSoraRpcClient(
        Scripted { _, method, params ->
            if (fail) return@Scripted IOException("down")
            if (method == "chain_getFinalizedHead") return@Scripted blockHash
            if (method == "chain_getHeader") return@Scripted buildJsonObject { put("number", "0x10") }
            check(method == "state_queryStorageAt")
            val keys = params[0].jsonArray.map { it.jsonPrimitive.content }
            buildJsonArray {
                add(buildJsonObject {
                    put("block", "0x" + "ab".repeat(32))
                    put("changes", JsonArray(keys.filter { values.containsKey(it) }.map { key ->
                        JsonArray(listOf(JsonPrimitive(key), values[key]?.let(::JsonPrimitive) ?: JsonNull))
                    }))
                })
            }
        },
        "https://sora.example",
    )

    @Test
    fun `request statuses, incoming hashes and the denominator decode`() = runBlocking {
        val hash = ByteArray(32) { 1 }
        val client = soraClient(
            mapOf(
                HashiSoraStorage.requestStatusKey(hash) to "0x04",
                HashiSoraStorage.loadToIncomingRequestHashKey(hash) to "0x" + "22".repeat(32),
                // u128 little endian.
                HashiSoraStorage.denominatorKey to EthHex.encode(BigInteger.TEN.pow(38).toByteArray().reversedArray().copyOf(16)),
            )
        )
        assertEquals(HashiRequestStatus.DONE, client.requestStatus(hash))
        assertNull(client.requestStatus(ByteArray(32) { 2 }))
        assertArrayEquals(ByteArray(32) { 0x22 }, client.incomingRequestHash(hash))
        assertNull(client.incomingRequestHash(ByteArray(32) { 3 }))
        assertEquals(BigInteger.TEN.pow(38), client.denominator())
        assertEquals(BigInteger.TEN.pow(38), client.denominationFactor(HashiBridgeContract.TBCD_ASSET_ID))
        assertEquals(BigInteger.ONE, client.denominationFactor(HashiBridgeContract.XOR_ASSET_ID))
    }

    @Test
    fun `a storage answer with a key that was not asked is refused`() = runBlocking {
        val client = HashiSoraRpcClient(
            Scripted { _, _, _ ->
                buildJsonArray {
                    add(buildJsonObject {
                        put("block", "0x00")
                        put("changes", JsonArray(listOf(JsonArray(listOf(JsonPrimitive("0x1234"), JsonPrimitive("0x01"))))))
                    })
                }
            },
            "https://sora.example",
        )
        assertTrue(runCatching { client.storage(listOf(HashiSoraStorage.bridgeStatusKey())) }.isFailure)
        // A read that fails is never an available bridge.
        val availability = client.availability({ "{}" }, java.time.Instant.now())
        assertEquals(setOf(HashiBlock.READ_FAILED), availability.blocks)
        assertFalse(availability.newTransfersAllowed)
    }
}
