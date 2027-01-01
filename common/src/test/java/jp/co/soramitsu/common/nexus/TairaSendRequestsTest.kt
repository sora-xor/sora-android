package jp.co.soramitsu.common.nexus

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What one Taira send asks of the network, and that its answers leave the connections open. */
class TairaSendRequestsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val account = IrohaAddressCodec.encode(ByteArray(32) { 1 }, NexusNetworks.taira.chainDiscriminant)
    private val definition = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
    private val hash = "ab".repeat(32)

    @Test
    fun `submit and wait asks for the status every 100 ms`() {
        val request = TairaMcpContract.submitAndWaitRequest("taira-submit", byteArrayOf(1), hash)
        val arguments = request.params!!.getValue("arguments").jsonObject
        assertEquals(JsonPrimitive(100), arguments["poll_interval_ms"])
        assertEquals(JsonPrimitive(120_000), arguments["timeout_ms"])
        assertEquals(
            setOf("body_base64", "hash", "status_accept", "timeout_ms", "poll_interval_ms"),
            arguments.keys,
        )
    }

    @Test
    fun `the pinned balance is one request and is checked as every balance`() = runBlocking {
        val requested = mutableListOf<String>()
        var row = """{"account_id":"$account","asset":"$definition","asset_name":"XOR","asset_alias":"xor#universal","quantity":"2.50","scope":"global"}"""
        val client = NexusToriiClient(json, NexusToriiReadTransport { url, requireFanout ->
            requested += url
            assertTrue(requireFanout)
            """{"items":[$row],"total":1,"next_cursor":null}""".toByteArray()
        })
        val balance = client.getPinnedXorBalance(NexusNetworks.taira, account)
        assertEquals("2.5", balance.quantity)
        assertEquals(definition, balance.asset)
        assertEquals(1, requested.size)
        assertTrue(requested.single().contains("/assets"))

        row = row.replace("\"global\"", "\"local\"")
        val mismatch = runCatching { client.getPinnedXorBalance(NexusNetworks.taira, account) }.exceptionOrNull()
        assertEquals("NEXUS_BALANCE_IDENTITY_MISMATCH", mismatch?.message)
        // Where nothing is pinned there is nothing to read without asking for the definition.
        assertThrows(IllegalStateException::class.java) {
            runBlocking { client.getPinnedXorBalance(NexusNetworks.minamoto, account) }
        }
        Unit
    }

    @Test
    fun `a status read that hangs gives way to the next one long before any other read would`() = runBlocking {
        val connections = mutableListOf<Answer>()
        val client = NexusToriiClient(json, null) { url ->
            Answer(url, 404, """{"code":"not_found_yet","message":"unknown"}""").also { connections += it }
        }
        val unknown = runCatching { client.transactionStatus(NexusNetworks.taira, hash) }.exceptionOrNull()
        assertEquals(404, (unknown as NexusToriiException).httpStatus)
        assertEquals(5_000, connections.single().readTimeout)
        // An answer that was read to its end leaves the connection open for the next read.
        assertTrue(connections.single().readToEnd)

        runCatching { client.health(NexusNetworks.taira) }
        assertEquals(30_000, connections.last().readTimeout)
        assertTrue(connections.last().readToEnd)
    }

    @Test
    fun `a refused quote is read to its end too`() = runBlocking {
        for (status in listOf(400, 409, 503)) {
            val connection = Answer(URL(TairaTestnetContract.TORII_ROOT), status, "x".repeat(20_000))
            val refused = runCatching {
                TairaSigningClient.send(TairaSigningClient.Request("/v1/fees/quote", byteArrayOf(1))) { connection }
            }.exceptionOrNull()
            assertEquals(status, (refused as TairaHttpStatusException).status)
            assertTrue(connection.read >= 16 * 1024)
        }
        val short = Answer(URL(TairaTestnetContract.TORII_ROOT), 409, "{}")
        runCatching { TairaSigningClient.send(TairaSigningClient.Request("/v1/fees/quote", byteArrayOf(1))) { short } }
        assertTrue(short.readToEnd)
    }

    @Test
    fun `a read whose caller is gone is given up at once and its connection closed`() = runBlocking {
        val quote: suspend (HttpURLConnection) -> Unit = { connection ->
            TairaSigningClient.send(TairaSigningClient.Request("/v1/fees/quote", byteArrayOf(1))) { connection }
        }
        val status: suspend (HttpURLConnection) -> Unit = { connection ->
            NexusToriiClient(json, null) { connection }.transactionStatus(NexusNetworks.taira, hash)
        }
        for (read in listOf(quote, status)) {
            val hanging = Hanging()
            val began = System.nanoTime()
            assertEquals(null, withTimeoutOrNull(100) { read(hanging) })
            assertTrue(System.nanoTime() - began < 5_000_000_000)
            // The thread that hangs in it is set free by the connection closing under it.
            assertTrue(hanging.closed.await(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `a submission is waited for whatever becomes of its caller`() = runBlocking {
        val hanging = Hanging()
        val submitting = launch(Dispatchers.Default) {
            runCatching { NexusToriiClient(json, null) { hanging }.submit(NexusNetworks.taira, byteArrayOf(1), hash) }
        }
        assertTrue(hanging.entered.await(10, TimeUnit.SECONDS))
        submitting.cancel()
        assertEquals(false, hanging.closed.await(200, TimeUnit.MILLISECONDS))
        hanging.answer.countDown()
        submitting.join()
    }

    /** A connection whose answer does not come until it is closed. */
    private class Hanging : HttpURLConnection(URL(TairaTestnetContract.TORII_ROOT)) {
        val entered = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun getResponseCode(): Int {
            entered.countDown()
            answer.await()
            throw java.io.IOException("closed")
        }
        override fun getOutputStream() = java.io.ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() {
            closed.countDown()
            answer.countDown()
        }
        override fun usingProxy(): Boolean = false
    }

    /** A connection that answers [status] with [body] and knows how much of it was read. */
    private class Answer(url: URL, private val status: Int, body: String) : HttpURLConnection(url) {
        private val bytes = body.toByteArray()
        var read = 0
            private set
        var readToEnd = false
            private set
        private val stream = object : InputStream() {
            private val inner = ByteArrayInputStream(bytes)
            override fun read(): Int = inner.read().also { if (it < 0) readToEnd = true else read += 1 }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                inner.read(b, off, len).also { if (it < 0) readToEnd = true else read += it }
        }

        override fun getResponseCode(): Int = status
        override fun getHeaderField(name: String?): String? = null
        override fun getContentType(): String = "application/json"
        override fun getErrorStream(): InputStream? = if (status >= 400) stream else null
        override fun getInputStream(): InputStream = stream
        override fun getOutputStream() = java.io.ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
    }
}
