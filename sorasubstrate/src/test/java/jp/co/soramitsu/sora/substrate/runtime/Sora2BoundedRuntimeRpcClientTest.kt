package jp.co.soramitsu.sora.substrate.runtime

import com.google.gson.Gson
import com.google.gson.JsonObject
import java.math.BigInteger
import java.util.ArrayDeque
import jp.co.soramitsu.common.account.Sora2AddressCodec
import jp.co.soramitsu.sora.substrate.substrate.extrinsicHash
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAddress
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Sora2BoundedRuntimeRpcClientTest {

    private val gson = Gson()
    private val genesisHash = Sora2RuntimeContract.SORA_MAINNET_GENESIS_HASH
    private val finalizedHash = "0x${"ab".repeat(32)}"
    private val accountAddress = requireNotNull(
        Sora2AddressCodec().toSoraAddressOrNull(
            ByteArray(32) { index -> (index + 1).toByte() }
        )
    )

    @Test
    fun `finalized identity uses canonical checkpoint requests and method-specific limits`() =
        runTest {
            val transport = ScriptedTransport(
                result(1, gson.toJson(genesisHash)),
                result(2, gson.toJson(finalizedHash)),
                result(3, runtimeVersionResult()),
                result(4, "{\"number\":\"0x2a\"}"),
            )
            val client = Sora2BoundedRuntimeRpcClient(transport, gson)

            val identity = client.getFinalizedIdentity()

            assertEquals(genesisHash, identity.genesisHash)
            assertEquals(finalizedHash, identity.finalizedHash)
            assertEquals(130, identity.runtimeVersion.specVersion)
            assertEquals(130, identity.runtimeVersion.transactionVersion)
            assertEquals(42L, identity.finalizedBlockNumber)
            assertEquals(
                listOf(
                    Sora2BoundedRuntimeRpcClient.MAXIMUM_HASH_RESPONSE_BYTES,
                    Sora2BoundedRuntimeRpcClient.MAXIMUM_HASH_RESPONSE_BYTES,
                    Sora2BoundedRuntimeRpcClient.MAXIMUM_RUNTIME_VERSION_RESPONSE_BYTES,
                    Sora2BoundedRuntimeRpcClient.MAXIMUM_HEADER_RESPONSE_BYTES,
                ),
                transport.limits,
            )
            assertRequest(transport.requests[0], 1, "chain_getBlockHash", "[0]")
            assertRequest(transport.requests[1], 2, "chain_getFinalizedHead", "[]")
            assertRequest(
                transport.requests[2],
                3,
                "state_getRuntimeVersion",
                gson.toJson(listOf(finalizedHash)),
            )
            assertRequest(
                transport.requests[3],
                4,
                "chain_getHeader",
                gson.toJson(listOf(finalizedHash)),
            )
            assertEquals("https://mof2.sora.org", Sora2RuntimeContract.RUNTIME_RPC_ENDPOINT)
        }

    @Test
    fun `canonical block retains only exact requested extrinsic hashes`() = runTest {
        val encoded = "0x00"
        val hash = encoded.extrinsicHash()
        val blockHash = "0x${"cd".repeat(32)}"
        val transport = ScriptedTransport(
            result(1, gson.toJson(blockHash)),
            result(
                2,
                "{\"block\":{\"header\":{\"number\":\"0x7\"}," +
                    "\"extrinsics\":[\"0x01\",\"$encoded\"]}," +
                    "\"justifications\":null}",
            ),
        )
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        val block = client.getCanonicalBlock(
            blockNumber = 7L,
            finalizedHeight = 9L,
            recoveryHashes = setOf(hash),
        )

        assertEquals(blockHash, block.blockHash)
        assertEquals(7L, block.blockNumber)
        assertEquals(mapOf(hash to 1), block.matchingExtrinsicIndices)
        assertRequest(transport.requests[0], 1, "chain_getBlockHash", "[7]")
        assertRequest(
            transport.requests[1],
            2,
            "chain_getBlock",
            gson.toJson(listOf(blockHash)),
        )
    }

    @Test
    fun `canonical block rejects duplicate inclusion for one recovery hash`() = runTest {
        val encoded = "0x00"
        val blockHash = "0x${"cd".repeat(32)}"
        val client = Sora2BoundedRuntimeRpcClient(
            ScriptedTransport(
                result(1, gson.toJson(blockHash)),
                result(
                    2,
                    "{\"block\":{\"header\":{\"number\":\"0x7\"}," +
                        "\"extrinsics\":[\"$encoded\",\"$encoded\"]}}",
                ),
            ),
            gson,
        )

        val error = captureFailure {
            client.getCanonicalBlock(7L, 9L, setOf(encoded.extrinsicHash()))
        }

        assertEquals("SORA2_STATUS_DUPLICATE_EXTRINSIC", error.message)
    }

    @Test
    fun `storage status read is pinned to exact block and rejects malformed payload`() = runTest {
        val storageKey = "0x${"11".repeat(32)}"
        val blockHash = "0x${"cd".repeat(32)}"
        val transport = ScriptedTransport(result(1, gson.toJson("0x0102")))
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        assertEquals("0x0102", client.getStorageAt(storageKey, blockHash))
        assertRequest(
            transport.requests.single(),
            1,
            "state_getStorage",
            gson.toJson(listOf(storageKey, blockHash)),
        )

        val malformed = Sora2BoundedRuntimeRpcClient(
            ScriptedTransport(result(1, gson.toJson("0x0"))),
            gson,
        )
        assertEquals(
            "SORA2_STATUS_STORAGE_INVALID",
            captureFailure { malformed.getStorageAt(storageKey, blockHash) }.message,
        )
    }

    @Test
    fun `signed submission is one bounded exact hash checked request`() = runTest {
        val encoded = "0x00"
        val expectedHash = encoded.extrinsicHash()
        val transport = ScriptedTransport(result(1, gson.toJson(expectedHash)))
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        assertEquals(expectedHash, client.submitExtrinsicOnce(encoded))
        assertEquals(
            listOf(Sora2BoundedRuntimeRpcClient.MAXIMUM_HASH_RESPONSE_BYTES),
            transport.limits,
        )
        assertRequest(
            transport.requests.single(),
            1,
            "author_submitExtrinsic",
            gson.toJson(listOf(encoded)),
        )
    }

    @Test
    fun `signed submission rejects returned hash mismatch without retry`() = runTest {
        val transport = ScriptedTransport(
            result(1, gson.toJson("0x${"ef".repeat(32)}")),
        )
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        val error = captureFailure { client.submitExtrinsicOnce("0x00") }

        assertEquals("SORA2_SUBMISSION_HASH_MISMATCH", error.message)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `metadata request is pinned to admitted finalized hash and bounded before decode`() =
        runTest {
            val transport = ScriptedTransport(result(1, gson.toJson("0x0102")))
            val client = Sora2BoundedRuntimeRpcClient(transport, gson)

            assertEquals("0x0102", client.getMetadataAtFinalized(finalizedHash))
            assertEquals(
                listOf(Sora2BoundedRuntimeRpcClient.MAXIMUM_METADATA_RESPONSE_BYTES),
                transport.limits,
            )
            assertRequest(
                transport.requests.single(),
                1,
                "state_getMetadata",
                gson.toJson(listOf(finalizedHash)),
            )
        }

    @Test
    fun `metadata never sends a malformed finalized checkpoint`() = runTest {
        val transport = ScriptedTransport(result(1, gson.toJson("0x0102")))
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        val error = captureFailure { client.getMetadataAtFinalized("latest") }

        assertEquals("SORA2_RUNTIME_RPC_FINALIZED_INVALID", error.message)
        assertEquals(emptyList<String>(), transport.requests)
    }

    @Test
    fun `account nonce preserves the exact canonical u32 wire integer`() = runTest {
        listOf("0", "2147483648", "4294967295").forEach { rawNonce ->
            val transport = ScriptedTransport(result(1, rawNonce))
            val client = Sora2BoundedRuntimeRpcClient(transport, gson)

            assertEquals(
                BigInteger(rawNonce),
                client.getAccountNextIndex(accountAddress),
            )
            assertEquals(
                listOf(
                    Sora2BoundedRuntimeRpcClient
                        .MAXIMUM_ACCOUNT_NONCE_RESPONSE_BYTES
                ),
                transport.limits,
            )
            assertRequest(
                transport.requests.single(),
                1,
                "system_accountNextIndex",
                gson.toJson(listOf(accountAddress)),
            )
        }
    }

    @Test
    fun `account nonce rejects normalized signed quoted and overflowing values`() = runTest {
        val invalidResponses = listOf(
            result(1, "1.0") to "SORA2_RUNTIME_RPC_NONCE_INVALID",
            result(1, "1e3") to "SORA2_RUNTIME_RPC_NONCE_INVALID",
            result(1, "-1") to "SORA2_RUNTIME_RPC_NONCE_INVALID",
            result(1, "01") to "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, "+1") to "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, gson.toJson("1")) to
                "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, "true") to "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, "4294967296") to "SORA2_RUNTIME_RPC_NONCE_INVALID",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":1,\"result\":2}" to
                "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
        )

        invalidResponses.forEach { (response, expectedCode) ->
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(response),
                gson,
            )

            val error = captureFailure {
                client.getAccountNextIndex(accountAddress)
            }

            assertEquals(expectedCode, error.message)
        }
    }

    @Test
    fun `account nonce rejects a noncanonical SORA2 account before transport`() = runTest {
        val transport = ScriptedTransport(result(1, "0"))
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)
        val otherNetworkAddress =
            ByteArray(32) { index -> (index + 1).toByte() }
                .toAddress(42.toShort())

        listOf("not-a-sora2-account", otherNetworkAddress).forEach { address ->
            val error = captureFailure {
                client.getAccountNextIndex(address)
            }

            assertEquals("SORA2_RUNTIME_RPC_ACCOUNT_INVALID", error.message)
        }
        assertEquals(emptyList<String>(), transport.requests)
    }

    @Test
    fun `strict envelope rejects version id extra fields null and result error ambiguity`() =
        runTest {
            val cases = listOf(
                "{\"jsonrpc\":\"1.0\",\"id\":1,\"result\":\"0x0102\"}" to
                    "SORA2_RUNTIME_RPC_VERSION_INVALID",
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":\"0x0102\"}" to
                    "SORA2_RUNTIME_RPC_ID_MISMATCH",
                "{\"jsonrpc\":\"2.0\",\"id\":1.0,\"result\":\"0x0102\"}" to
                    "SORA2_RUNTIME_RPC_ID_MISMATCH",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"0x0102\",\"extra\":true}" to
                    "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"id\":1,\"result\":\"0x0102\"}" to
                    "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":null}" to
                    "SORA2_RUNTIME_RPC_RESULT_MISSING",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"0x0102\"," +
                    "\"error\":{\"code\":-1,\"message\":\"ambiguous\"}}" to
                    "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":\"0x0102\"}{}" to
                    "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
                "{jsonrpc:\"2.0\",id:1,result:\"0x0102\"}" to
                    "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            )

            cases.forEach { (response, expectedCode) ->
                val client = Sora2BoundedRuntimeRpcClient(
                    ScriptedTransport(response),
                    gson,
                )
                val error = captureFailure {
                    client.getMetadataAtFinalized(finalizedHash)
                }
                assertEquals(expectedCode, error.message)
            }
        }

    @Test
    fun `strict remote error is safe and never publishes remote message or data`() = runTest {
        val transport = ScriptedTransport(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{" +
                "\"code\":-32603,\"message\":\"secret remote detail\"," +
                "\"data\":{\"untrusted\":true}}}",
        )
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        val error = captureFailure { client.getMetadataAtFinalized(finalizedHash) }

        assertEquals("SORA2_RUNTIME_RPC_REMOTE_ERROR", error.message)
        assertEquals(-32603L, (error as Sora2RuntimeRpcRemoteException).code)
        assertEquals(null, error.remoteData)
        assertEquals(false, error.toString().contains("secret remote detail"))
    }

    @Test
    fun `submission rejection keeps the node error code and reason for callers`() = runTest {
        val transport = ScriptedTransport(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{" +
                "\"code\":1010,\"message\":\"Invalid Transaction\"," +
                "\"data\":\"Inability to pay some fees (e.g. account balance too low)\"}}",
        )
        val client = Sora2BoundedRuntimeRpcClient(transport, gson)

        val error = captureFailure {
            client.getMetadataAtFinalized(finalizedHash)
        } as Sora2RuntimeRpcRemoteException

        assertEquals("SORA2_RUNTIME_RPC_REMOTE_ERROR", error.message)
        assertEquals(1010L, error.code)
        assertEquals("Invalid Transaction", error.remoteMessage)
        assertEquals(
            "Inability to pay some fees (e.g. account balance too low)",
            error.remoteData,
        )
    }

    @Test
    fun `runtime version requires canonical integer spec and transaction fields`() = runTest {
        val invalidVersions = listOf(
            "{\"specVersion\":130.0,\"transactionVersion\":130}",
            "{\"specVersion\":130,\"transactionVersion\":1e2}",
            "{\"specVersion\":0,\"transactionVersion\":130}",
            "{\"specVersion\":130}",
            "{\"specVersion\":2147483648,\"transactionVersion\":130}",
        )

        invalidVersions.forEach { invalidVersion ->
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(
                    result(1, gson.toJson(genesisHash)),
                    result(2, gson.toJson(finalizedHash)),
                    result(3, invalidVersion),
                ),
                gson,
            )
            val error = captureFailure { client.getFinalizedIdentity() }
            assertEquals("SORA2_RUNTIME_RPC_VERSION_RESULT_INVALID", error.message)
        }
    }

    @Test
    fun `runtime version rejects duplicate security fields before Gson materialization`() =
        runTest {
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(
                    result(1, gson.toJson(genesisHash)),
                    result(2, gson.toJson(finalizedHash)),
                    result(
                        3,
                        "{\"specVersion\":130,\"specVersion\":131," +
                            "\"transactionVersion\":130}",
                    ),
                ),
                gson,
            )

            val error = captureFailure { client.getFinalizedIdentity() }

            assertEquals("SORA2_RUNTIME_RPC_RESPONSE_INVALID", error.message)
        }

    @Test
    fun `runtime version structured depth and token work are independently bounded`() = runTest {
        val deeplyNested = "[".repeat(33) + "0" + "]".repeat(33)
        val tooManyTokens = List(4_097) { "0" }.joinToString(",")
        listOf(
            "{\"specVersion\":130,\"transactionVersion\":130," +
                "\"apis\":$deeplyNested}",
            "{\"specVersion\":130,\"transactionVersion\":130," +
                "\"apis\":[$tooManyTokens]}",
        ).forEach { runtimeResult ->
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(
                    result(1, gson.toJson(genesisHash)),
                    result(2, gson.toJson(finalizedHash)),
                    result(3, runtimeResult),
                ),
                gson,
            )

            val error = captureFailure { client.getFinalizedIdentity() }

            assertEquals("SORA2_RUNTIME_RPC_RESPONSE_INVALID", error.message)
        }
    }

    @Test
    fun `identity rejects non-string and noncanonical block hashes`() = runTest {
        val cases = listOf(
            result(1, "42") to "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, gson.toJson("0x1234")) to "SORA2_RUNTIME_RPC_GENESIS_INVALID",
            result(1, gson.toJson("0X${"ab".repeat(32)}")) to
                "SORA2_RUNTIME_RPC_GENESIS_INVALID",
        )

        cases.forEach { (response, expectedCode) ->
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(response),
                gson,
            )
            val error = captureFailure { client.getFinalizedIdentity() }
            assertEquals(expectedCode, error.message)
        }
    }

    @Test
    fun `malformed error envelope and non-string metadata fail closed`() = runTest {
        val responses = listOf(
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{" +
                "\"code\":-32603.0,\"message\":\"bad code\"}}" to
                "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{" +
                "\"code\":-32603,\"message\":\"\"}}" to
                "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
            result(1, "[]") to "SORA2_RUNTIME_RPC_RESPONSE_INVALID",
        )

        responses.forEach { (response, expectedCode) ->
            val client = Sora2BoundedRuntimeRpcClient(
                ScriptedTransport(response),
                gson,
            )
            val error = captureFailure { client.getMetadataAtFinalized(finalizedHash) }
            assertEquals(expectedCode, error.message)
        }
    }

    @Test
    fun `malformed metadata hex is rejected before publication`() = runTest {
        val client = Sora2BoundedRuntimeRpcClient(
            ScriptedTransport(result(1, gson.toJson("not-metadata"))),
            gson,
        )

        val error = captureFailure { client.getMetadataAtFinalized(finalizedHash) }

        assertEquals("SORA2_RUNTIME_METADATA_INVALID", error.message)
    }

    @Test
    fun `mutation transport accepts only exact reviewed websocket counterpart`() {
        assertEquals(
            Sora2RuntimeContract.RUNTIME_WS_ENDPOINT,
            requireReviewedSora2WebSocketEndpoint("wss://mof2.sora.org"),
        )
        assertEquals(
            Sora2RuntimeContract.RUNTIME_WS_ENDPOINT,
            requireReviewedSora2WebSocketEndpoint("wss://mof2.sora.org/"),
        )
        listOf(
            null,
            "ws://mof2.sora.org",
            "wss://ws.mof2.sora.org",
            "wss://mof2.sora.org:443",
            "wss://user@mof2.sora.org",
            "wss://mof2.sora.org/?selected=other",
            "WSS://WS.MOF.SORA.ORG",
        ).forEach { endpoint ->
            assertEquals(
                "SORA2_MUTATION_TRANSPORT_UNREVIEWED",
                assertThrows(Sora2RuntimeIdentityException::class.java) {
                    requireReviewedSora2WebSocketEndpoint(endpoint)
                }.message,
            )
        }
    }

    @Test
    fun `fee quote reads partialFee for the exact signed bytes from the reviewed endpoint`() =
        runTest {
            val transport = ScriptedTransport(
                result(
                    1,
                    "{\"weight\":{\"ref_time\":7249687304,\"proof_size\":1260290}," +
                        "\"class\":\"normal\",\"partialFee\":\"100021012589707326\"}",
                ),
                result(2, "{\"weight\":1,\"class\":\"normal\",\"partialFee\":7}"),
                result(3, "{\"weight\":1,\"class\":\"normal\",\"partialFee\":\"-7\"}"),
                result(4, "{\"weight\":1,\"class\":\"normal\"}"),
            )
            val client = Sora2BoundedRuntimeRpcClient(
                transport = transport,
                gson = gson,
            )

            assertEquals(BigInteger("100021012589707326"), client.queryPartialFee("0x0102"))
            assertEquals(BigInteger.valueOf(7), client.queryPartialFee("0x0102"))
            assertEquals(
                "SORA2_FEE_RESULT_INVALID",
                captureFailure { client.queryPartialFee("0x0102") }.message,
            )
            assertEquals(
                "SORA2_FEE_RESULT_INVALID",
                captureFailure { client.queryPartialFee("0x0102") }.message,
            )
            assertEquals(
                "SORA2_FEE_EXTRINSIC_INVALID",
                captureFailure { client.queryPartialFee("0x012") }.message,
            )
            assertRequest(transport.requests[0], 1, "payment_queryInfo", "[\"0x0102\"]")
        }

    @Test
    fun `signed bytes are applied without being imported through a call public nodes answer`() = runTest {
        val transport = ScriptedTransport(
            result(1, "\"0x0000\""),
            result(2, "\"0x000\""),
            result(3, "7"),
        )
        val client = Sora2BoundedRuntimeRpcClient(transport = transport, gson = gson)

        assertEquals("0x0000", client.applyWithoutImporting("0x0102"))
        assertEquals(
            "SORA2_DRY_RUN_RESULT_INVALID",
            captureFailure { client.applyWithoutImporting("0x0102") }.message,
        )
        captureFailure { client.applyWithoutImporting("0x0102") }
        assertEquals(
            "SORA2_DRY_RUN_EXTRINSIC_INVALID",
            captureFailure { client.applyWithoutImporting("0x012") }.message,
        )
        assertRequest(transport.requests[0], 1, "state_call", "[\"BlockBuilder_apply_extrinsic\",\"0x0102\"]")
    }

    @Test
    fun `a single endpoint returns a discarded-state answer unchanged`() = runTest {
        // With one endpoint there is nowhere else to ask. The two-endpoint rules, including the
        // archive read after this answer, are covered by Sora2RuntimeRpcFailoverTest.
        val blockHash = "0x${"cd".repeat(32)}"
        val storageKey = "0x26aa394eea5630e07c48ae0c9558cef780d41e5e16056765bc8461851072c9d7"
        val transport = ScriptedTransport(
            discardedState(1, blockHash),
            remoteError(2, -32603, "Internal error"),
        )
        val client = Sora2BoundedRuntimeRpcClient(transport = transport, gson = gson)

        val discarded = captureFailure { client.getStorageAt(storageKey, blockHash) }
        assertTrue((discarded as Sora2RuntimeRpcRemoteException).isDiscardedStateError())
        val other = captureFailure { client.getStorageAt(storageKey, blockHash) }
        assertEquals(-32603L, (other as Sora2RuntimeRpcRemoteException).code)
        assertEquals(false, other.isDiscardedStateError())
        assertRequest(
            transport.requests[0],
            1,
            "state_getStorage",
            gson.toJson(listOf(storageKey, blockHash)),
        )
    }

    @Test fun `canonical block rejects malformed structure proof height and encoded extrinsics`() = runTest {
        val validHash = "0x" + "cd".repeat(32)
        val cases = listOf(
            "[]" to "SORA2_STATUS_BLOCK_INVALID",
            "{\"unexpected\":true}" to "SORA2_STATUS_BLOCK_INVALID",
            "{}" to "SORA2_STATUS_BLOCK_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x7\"}}}" to "SORA2_STATUS_BLOCK_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x8\"},\"extrinsics\":[]}}" to "SORA2_STATUS_BLOCK_NUMBER_MISMATCH",
            "{\"block\":{\"header\":{\"number\":\"0x7\"},\"extrinsics\":{}}}" to "SORA2_STATUS_BLOCK_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x7\"},\"extrinsics\":[true]}}" to "SORA2_STATUS_EXTRINSIC_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x7\"},\"extrinsics\":[\"0x1\"]}}" to "SORA2_STATUS_EXTRINSIC_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x7\"},\"extrinsics\":[\"not-hex\"]}}" to "SORA2_STATUS_EXTRINSIC_INVALID",
            "{\"block\":{\"header\":{\"number\":\"0x7\"},\"extrinsics\":[${List(2049) { "\"0x00\"" }.joinToString()}]}}" to "SORA2_STATUS_BLOCK_TOO_LARGE",
        )
        for ((body, code) in cases) {
            val transport = ScriptedTransport(result(1, gson.toJson(validHash)), result(2, body))
            val client = Sora2BoundedRuntimeRpcClient(transport, gson)
            assertEquals(code, captureFailure { client.getCanonicalBlock(7, 9, setOf("0x00".extrinsicHash())) }.message)
            assertEquals(2, transport.requests.size)
        }
    }

    @Test fun `canonical block header requires unsigned bounded hex height`() = runTest {
        for (header in listOf("[]", "{}", "{\"number\":7}", "{\"number\":\"-1\"}", "{\"number\":\"0x8000000000000000\"}")) {
            val transport = ScriptedTransport(result(1, gson.toJson(finalizedHash)), result(2, "{\"block\":{\"header\":$header,\"extrinsics\":[]}}"))
            assertEquals("SORA2_STATUS_HEADER_INVALID", captureFailure { Sora2BoundedRuntimeRpcClient(transport, gson).getCanonicalBlock(7, 9, setOf("0x00".extrinsicHash())) }.message)
        }
    }

    @Test fun `invalid recovery requests account selectors and submissions never reach transport`() = runTest {
        val transport = ScriptedTransport(); val client = Sora2BoundedRuntimeRpcClient(transport, gson)
        for ((number, finalized, hashes) in listOf(Triple(-1L, 9L, setOf(finalizedHash)), Triple(10L, 9L, setOf(finalizedHash)), Triple(1L, 9L, emptySet()), Triple(1L, 9L, (1..17).map { "0x"+it.toString(16).padStart(64, '0') }.toSet()))) {
            assertEquals("SORA2_STATUS_BLOCK_REQUEST_INVALID", captureFailure { client.getCanonicalBlock(number, finalized, hashes) }.message)
        }
        assertEquals("SORA2_STATUS_HASH_SET_INVALID", captureFailure { client.getCanonicalBlock(1, 9, setOf(finalizedHash, finalizedHash.uppercase().replace("0X", "0x"))) }.message)
        for (value in listOf("", "wrong-account")) assertEquals("SORA2_RUNTIME_RPC_ACCOUNT_INVALID", captureFailure { client.getAccountNextIndex(value) }.message)
        for (value in listOf("", "0x1", "0xzz", "00")) assertEquals("SORA2_SUBMISSION_EXTRINSIC_INVALID", captureFailure { client.submitExtrinsicOnce(value) }.message)
        for (value in listOf("wrong-key", "0x"+"aa".repeat(5000))) assertEquals("SORA2_STATUS_STORAGE_KEY_INVALID", captureFailure { client.getStorageAt(value, finalizedHash) }.message)
        assertTrue(transport.requests.isEmpty())
    }

    @Test fun `malformed storage values cannot become authoritative event proof`() = runTest {
        for (value in listOf("0xg0", "0x1", "plain-text")) {
            val client = Sora2BoundedRuntimeRpcClient(ScriptedTransport(result(1, gson.toJson(value))), gson)
            assertEquals("SORA2_STATUS_STORAGE_INVALID", captureFailure { client.getStorageAt("0x11", finalizedHash) }.message)
        }
    }

    @Test fun `runtime version malformed typed fields never qualify a historic snapshot`() = runTest {
        val base = gson.fromJson(runtimeVersionResult(), JsonObject::class.java)
        for ((field, value) in listOf("specVersion" to gson.toJsonTree(0), "transactionVersion" to gson.toJsonTree(-1))) {
            val bad = base.deepCopy().apply { add(field, value) }
            val client = Sora2BoundedRuntimeRpcClient(ScriptedTransport(result(1, bad.toString())), gson)
            assertEquals("SORA2_RUNTIME_RPC_VERSION_RESULT_INVALID", captureFailure { client.getHistoricRuntimeVersionForStatus(finalizedHash) }.message)
        }
    }

    private fun discardedState(id: Int, blockHash: String): String =
        remoteError(
            id,
            4003,
            "Client error: UnknownBlock: State already discarded for $blockHash",
        )

    private fun remoteError(id: Int, code: Int, message: String): String =
        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"error\":{\"code\":$code," +
            "\"message\":\"$message\"}}"

    private fun assertRequest(
        raw: String,
        id: Int,
        method: String,
        paramsJson: String,
    ) {
        val request = gson.fromJson(raw, JsonObject::class.java)
        assertEquals(setOf("jsonrpc", "id", "method", "params"), request.keySet())
        assertEquals("2.0", request.get("jsonrpc").asString)
        assertEquals(id, request.get("id").asInt)
        assertEquals(method, request.get("method").asString)
        assertEquals(paramsJson, gson.toJson(request.get("params")))
    }

    private fun runtimeVersionResult(): String =
        "{\"specName\":\"sora\",\"implName\":\"sora\"," +
            "\"authoringVersion\":1,\"specVersion\":130,\"implVersion\":0," +
            "\"apis\":[],\"transactionVersion\":130,\"stateVersion\":1}"

    private fun result(id: Int, resultJson: String): String =
        "{\"jsonrpc\":\"2.0\",\"id\":$id,\"result\":$resultJson}"

    private suspend fun captureFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Exception) {
            return error
        }
        throw AssertionError("Expected bounded runtime RPC validation to fail")
    }

    private class ScriptedTransport(
        vararg responses: String,
    ) : Sora2RuntimeRpcTransport {
        private val pending = ArrayDeque(responses.toList())
        val requests = mutableListOf<String>()
        val limits = mutableListOf<Int>()

        override suspend fun post(
            requestBody: String,
            maximumResponseBytes: Int,
        ): String {
            requests += requestBody
            limits += maximumResponseBytes
            return pending.removeFirst()
        }
    }
}
