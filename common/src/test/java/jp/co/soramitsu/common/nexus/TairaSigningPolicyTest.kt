package jp.co.soramitsu.common.nexus

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TairaSigningPolicyTest {
    private val network = NexusNetworks.taira
    private val asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID
    private val classic = """"ed25519","secp256k1","bls_normal""""
    private val both = """$classic,"ml-dsa","ml-dsa-87""""

    private fun manifest(names: String, ids: String) = """
        {"custom":{"crypto_manifest_meta":{"id":"crypto_manifest_meta","payload":{
            "allowed_signing":[$names],"allowed_curve_ids":[$ids],"default_hash":"blake2b-256"
        }}}}
    """

    private fun policy(names: String) = """
        {"custom":{"crypto_admission_policy_v1":{"id":"crypto_admission_policy_v1",
            "payload":{"allowed_algorithms":[$names]}}}}
    """

    private fun node(names: String, ids: String) = """
        {"abi_version":1,"crypto":{"sm":{"allowed_signing":[$names]},
            "curves":{"registry_version":1,"allowed_curve_ids":[$ids]}}}
    """

    private fun client(
        partial: Boolean = false,
        answer: (String, JsonObject) -> String,
    ) = NexusToriiClient(Json { ignoreUnknownKeys = true }, null) { url ->
        object : HttpURLConnection(url) {
            val payload = ByteArrayOutputStream()
            override fun getOutputStream() = payload
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getHeaderField(name: String?): String? =
                if (name.equals("Content-Type", ignoreCase = true)) "application/json" else null
            override fun getInputStream(): java.io.InputStream {
                assertEquals(TairaTestnetContract.MCP_ENDPOINT, url.toString())
                assertEquals("POST", requestMethod)
                val request = Json.parseToJsonElement(payload.toString("UTF-8")).jsonObject
                val params = request.getValue("params").jsonObject
                val name = params.getValue("name").jsonPrimitive.content
                assertEquals(name, getRequestProperty("Mcp-Name"))
                assertEquals("tools/call", getRequestProperty("Mcp-Method"))
                assertEquals(TairaTestnetContract.MCP_PROTOCOL_VERSION, getRequestProperty("MCP-Protocol-Version"))
                val body = answer(name, params.getValue("arguments").jsonObject)
                val headers = when {
                    partial -> """{"x-iroha-fanout-routes-failed":"1"}"""
                    name.startsWith("iroha.accounts.") -> """{"x-iroha-routed-by":"local","x-iroha-route-lane-id":"0","x-iroha-route-dataspace-id":"0"}"""
                    else -> "{}"
                }
                return """{"jsonrpc":"2.0","id":${request["id"]},"result":{"isError":false,"content":[],
                  "structuredContent":{"status":200,"content_type":"application/json; charset=utf-8",
                    "headers":$headers,"body":$body}}}""".byteInputStream()
            }
        }
    }

    private suspend fun read(chain: String, capabilities: String, partial: Boolean = false) =
        client(partial) { tool, args ->
            assertTrue(args.isEmpty())
            when (tool) {
                "iroha.parameters.get" -> chain
                "iroha.node.capabilities" -> capabilities
                else -> error("Unexpected network call")
            }
        }.tairaSigningPolicy()

    @Test fun legacyAndCurrentPoliciesRequireTheNodesAlgorithmsAndCurves() = runBlocking {
        val all = node(both, "1,4,3,2,16")
        val denied = TairaSigningPolicy(false, false)
        assertEquals(denied, read(manifest(classic, "1,3,4"), node(classic, "1,4,3")))
        assertEquals(denied, read(manifest(classic, "1,3,4"), all))
        assertEquals(denied, read(policy(both), node(classic, "1,4,3")))
        assertEquals(TairaSigningPolicy(true, true), read(policy(both), all))
        assertEquals(TairaSigningPolicy(true, true), read(manifest(both, "1,2,3,4,16"), all))
        assertEquals(TairaSigningPolicy(true, false), read(policy(both), node(both, "1,2,3,4")))
        assertEquals(TairaSigningPolicy(false, true), read(policy("""$classic,"ml-dsa-87""""), all))
        assertEquals(TairaSigningPolicy(false, true), read(manifest(both, "1,3,4,16"), all))
    }

    private fun coexist(legacy: String, chain: String): String {
        fun declarations(value: String) = Json.parseToJsonElement(value).jsonObject.getValue("custom").jsonObject
        return buildJsonObject {
            put("custom", JsonObject(declarations(legacy) + declarations(chain)))
        }.toString()
    }

    @Test fun committedPolicySupersedesRetainedGenesisMetadataButStillRequiresTheNode() = runBlocking {
        val old = manifest(classic, "1,3,4")
        val current = policy("""$classic,"ml-dsa"""")
        val all = node(both, "1,4,3,2,16")
        assertEquals(TairaSigningPolicy(true, false), read(coexist(old, current), all))
        assertEquals(TairaSigningPolicy(true, true), read(coexist(old, policy(both)), all))
        assertEquals(TairaSigningPolicy(false, false), read(coexist(old, current), node(classic, "1,4,3")))
        assertEquals(TairaSigningPolicy(false, false), read(coexist(old, current), node(both, "1,4,3,16")))
        val previouslyAllowed = manifest(both, "1,2,3,4,16")
        assertEquals(TairaSigningPolicy(false, false), read(coexist(previouslyAllowed, policy(classic)), all))
        val extended = policy("""$classic,"bls_small","ml-dsa","gost3410-2012-256-paramset-a",
            "gost3410-2012-256-paramset-b","gost3410-2012-256-paramset-c","gost3410-2012-512-paramset-a",
            "gost3410-2012-512-paramset-b","sm2","ml-dsa-87","aigis-sig2-sm3"""")
        assertEquals(TairaSigningPolicy(true, true), read(coexist(old, extended), all))
    }

    @Test fun liveAdmissionReportsClassicRegressionsIndependentlyOfOfflineKeySelection() = runBlocking {
        val restricted = read(policy(""""secp256k1","ml-dsa""""), node(both, "1,2,3,16"))
        assertFalse(restricted.allows(NexusKeyAlgorithm.ED25519))
        assertFalse(restricted.allows(NexusKeyAlgorithm.SECP256K1))
        assertTrue(restricted.allows(NexusKeyAlgorithm.ML_DSA_65))
        assertTrue(NexusKeyAlgorithm.ED25519.canSelect(WalletNetworkId.TAIRA))
        assertTrue(NexusKeyAlgorithm.SECP256K1.canSelect(WalletNetworkId.TAIRA))
    }

    @Test fun malformedCommittedPolicyNeverFallsBackToTheGenesisManifest() = runBlocking {
        val legacy = manifest(both, "1,2,3,4,16")
        val all = node(both, "1,4,3,2,16")
        for (invalid in listOf(
            """{"custom":{"crypto_admission_policy_v1":null}}""",
            policy(both).replace(""""id":"crypto_admission_policy_v1"""", """"id":"unknown""""),
            policy(""),
            policy("""$classic,"ml-dsa","ml-dsa""""),
            policy("""$classic,"ml-dsa-87","ml-dsa""""),
            policy("""$classic,"ml-dsa","unknown""""),
            policy(both).replace(""""allowed_algorithms"""", """"extra":true,"allowed_algorithms""""),
        )) assertTrue(runCatching { read(coexist(legacy, invalid), all) }.isFailure)
    }

    @Test fun partialOrMalformedPolicyResponsesCannotGrantAccess() = runBlocking {
        val chain = policy(both)
        val all = node(both, "1,2,3,4,16")
        assertTrue(runCatching { read(chain, all, partial = true) }.isFailure)
        val legacy = manifest(both, "1,2,3,4,16")
        for (invalid in listOf(
            chain.replace(""""id":"crypto_admission_policy_v1"""", """"id":"unknown""""),
            legacy.replace(""""id":"crypto_manifest_meta"""", """"id":"unknown""""),
            policy("""$both,"ml-dsa""""),
            chain.replace(""""allowed_algorithms"""", """"extra":true,"allowed_algorithms""""),
        )) assertTrue(runCatching { read(invalid, all) }.isFailure)
        assertTrue(runCatching { read("{}", all) }.isFailure)
        assertTrue(runCatching { read(chain, node(both, """1,"2",16""")) }.isFailure)
        assertTrue(runCatching { read(chain, node(both, "1,2,2,16")) }.isFailure)
        assertTrue(runCatching { read(chain, "{}") }.isFailure)
    }

    @Test fun longAddressesUseMcpForBalancesHistoryAndConfirmation() = runBlocking {
        val hash = "ab".repeat(32)
        for (key in listOf(NexusKeyAlgorithm.ML_DSA_65, NexusKeyAlgorithm.ML_DSA_87)) {
            val account = IrohaAddressCodec.encode(ByteArray(key.publicKeyBytes) { 1 }, network.chainDiscriminant)
            val peer = IrohaAddressCodec.encode(ByteArray(key.publicKeyBytes) { 2 }, network.chainDiscriminant)
            val client = client { tool, arguments ->
                assertEquals(account, arguments.getValue("path").jsonObject.getValue("account_id").jsonPrimitive.content)
                val filter = arguments.getValue("filter").jsonPrimitive.content
                assertTrue(asset in filter)
                when (tool) {
                    "iroha.accounts.assets" -> {
                        assertTrue(arguments.getValue("include_total").jsonPrimitive.boolean)
                        """{"items":[{"account_id":"$account","asset":"$asset","asset_name":"XOR",
                            "asset_alias":"xor#universal","quantity":"2.5","scope":"global"}],"total":1,"next_cursor":null}"""
                    }
                    "iroha.accounts.history" -> {
                        assertEquals(25, arguments.getValue("limit").jsonPrimitive.int)
                        if (hash in filter) assertTrue("block_height = 7" in filter)
                        """{"items":[{"id":"$hash:$account:1","source":"transaction","type":"TRANSFER",
                            "status":"SUCCESS","result_ok":true,"asset_definition_id":"$asset","account_id":"$account",
                            "tx_hash":"$hash","amount":"1","block_height":7,"direction":"outgoing",
                            "counterparty_account_id":"$peer","timestamp_ms":100}],"next_cursor":null}"""
                    }
                    else -> error("Unexpected query")
                }
            }
            assertEquals("2.5", client.getPinnedXorBalance(network, account).quantity)
            val history = client.committedXorTransferPage(network, account, asset, null).items
            assertEquals(peer, history.single().receiver)
            assertEquals(history, client.committedXorTransfersForHash(network, account, asset, hash, 7))
        }
    }
}
