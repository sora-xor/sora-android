package jp.co.soramitsu.feature_blockexplorer_api.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.coEvery
import io.mockk.mockk
import java.net.UnknownHostException
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.network.BoundedHttpTextClient
import jp.co.soramitsu.common.network.BoundedHttpTextResponse
import jp.co.soramitsu.xnetworking.lib.engines.rest.api.RestClient
import jp.co.soramitsu.xnetworking.lib.engines.rest.api.models.AbstractRestServerRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Test

class PolkaswapIndexerClientTest {

    private val restClient = CapturingRestClient()
    private val client = PolkaswapIndexerClient(
        restClient,
        testJson,
        disableChainIdentityPreflightForTests = Unit,
    )

    @Test
    fun `transaction history maps loose json values and sends account filter`() = runTest {
        val rawTransactionId = "AB".repeat(32)
        val rawBlockHash = "0x${"CD".repeat(32)}"
        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    {
                      "node": {
                        "id": "$rawTransactionId",
                        "timestamp": 123,
                        "blockHash": "$rawBlockHash",
                        "blockHeight": 99,
                        "module": "Assets",
                        "method": "transfer",
                        "address": "issuer",
                        "dataFrom": "from-peer",
                        "dataTo": "to-peer",
                        "networkFee": "9",
                        "execution": { "success": false, "extra": "ignored" },
                        "data": {
                          "from": "from-peer",
                          "to": "to-peer",
                          "amount": 42,
                          "assetId": "asset-1",
                          "nullValue": null,
                          "objectValue": { "nested": true }
                        },
                        "calls": {
                          "totalCount": 1,
                          "nodes": [
                            {
                              "module": "PoolXYK",
                              "method": "deposit_liquidity",
                              "data": {
                                "input_a_desired": "7",
                                "objectParam": { "a": 1 }
                              }
                            }
                          ]
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val result = client.getTransactionHistory(
            address = "cnAccount",
            page = 1,
            pageCount = 25,
        )

        assertThat(result.endReached).isTrue()
        assertThat(result.items).hasSize(1)
        val item = result.items.single()
        assertThat(item.id).isEqualTo("0x${rawTransactionId.lowercase()}")
        assertThat(item.blockHash).isEqualTo(rawBlockHash.lowercase())
        assertThat(item.blockHeight).isEqualTo(99L)
        assertThat(item.address).isEqualTo("issuer")
        assertThat(item.dataFrom).isEqualTo("from-peer")
        assertThat(item.dataTo).isEqualTo("to-peer")
        assertThat(item.timestamp).isEqualTo("123")
        assertThat(item.networkFee).isEqualTo("9")
        assertThat(item.success).isFalse()
        assertThat(item.executionKnown).isTrue()
        assertThat(item.data).contains(IndexerHistoryItemParam("amount", "42"))
        assertThat(item.data).contains(IndexerHistoryItemParam("nullValue", ""))
        assertThat(item.data?.first { it.paramName == "objectValue" }?.paramValue)
            .contains("\"nested\":true")
        assertThat(item.nestedData).hasSize(1)
        assertThat(item.nestedData?.single()?.data?.first { it.paramName == "objectParam" }?.paramValue)
            .contains("\"a\":1")

        val request = restClient.singleRequest()
        assertThat(request.url).isEqualTo(OptionsProvider.polkaswapIndexerEndpoint)
        assertThat(request.contentType).isEqualTo(RestClient.ContentType.JSON)
        assertThat(request.query).contains("historyElements")
        assertThat(request.query).contains("blockHeight")
        // The deployed indexer's HistoryCallConnection has no arguments and no totalCount.
        assertThat(request.query).contains("calls { nodes { module method data } }")
        assertThat(request.query).doesNotContain("calls(")
        assertThat(request.query).doesNotContain("offset")
        assertThat(request.variables.toString()).contains("\"first\":25")
        assertThat(request.variables.toString()).contains("\"after\":null")
        // The first question covers every role of the account (PiHistoryCoverage).
        assertThat(request.variables.toString()).contains(EVERY_ROLE_FILTER)
    }

    @Test
    fun `history falls back to the signer when the indexer rejects the every-role question`() =
        runTest {
            restClient.enqueue(QUERY_PLAN_REJECTION)
            restClient.enqueue(signedHistoryPage("ab"))

            val result = client.getTransactionHistory("cnAccount", page = 1, pageCount = 25)

            assertThat(result.items.single().id).isEqualTo("0x${"ab".repeat(32)}")
            assertThat(restClient.requests).hasSize(2)
            assertThat(restClient.requests[0].variables.toString()).contains(EVERY_ROLE_FILTER)
            // The deployed indexer's only timestamp-ordered account plan: the exact signer.
            assertThat(restClient.requests[1].variables.toString())
                .contains("\"filter\":{\"address\":{\"equalTo\":\"cnAccount\"}}")
            assertThat(restClient.requests[1].variables.toString()).doesNotContain("dataTo")
            // Screens keep the note that received transfers may be missing.
            assertThat(PiHistoryCoverage.listsReceivedTransfers.value).isFalse()
        }

    @Test
    fun `a rejected every-role question is asked again only after the retry interval`() =
        runTest {
            var nowNanos = 1_000L
            val retryingRestClient = CapturingRestClient()
            val retryingClient = PolkaswapIndexerClient(
                restClient = retryingRestClient,
                json = testJson,
                responseCache = InMemoryResponseCache { HEALTH_NOW * 1_000 },
                nowEpochMillis = { HEALTH_NOW * 1_000 },
                nowMonotonicNanos = { nowNanos },
            )
            fun enqueueHealthy(vararg responses: String) {
                retryingRestClient.enqueue(healthResponse())
                responses.forEach(retryingRestClient::enqueue)
            }
            suspend fun read() =
                retryingClient.getLastTransactionsQualified("cnAccount", 10).value

            // Rejected once: the signer-only question answers.
            enqueueHealthy(QUERY_PLAN_REJECTION, historyResponse(address = "cnAccount"))
            read()
            assertThat(retryingRestClient.requests.map { it.variables.toString() }.count {
                it.contains("dataTo")
            }).isEqualTo(1)

            // One second before the interval ends the rejected question is not repeated.
            nowNanos += (PiHistoryCoverage.RETRY_INTERVAL_MILLIS - 1_000) * 1_000_000
            enqueueHealthy(historyResponse(address = "cnAccount"))
            read()
            assertThat(retryingRestClient.requests.map { it.variables.toString() }.count {
                it.contains("dataTo")
            }).isEqualTo(1)

            // After it, the app asks again by itself: no release is needed to pick up a fix.
            nowNanos += 2_000 * 1_000_000L
            // (The health answer of two seconds ago still qualifies this read.)
            retryingRestClient.enqueue(
                historyResponse(address = "cnSender", dataTo = "cnAccount"),
            )
            val upgraded = read()
            assertThat(retryingRestClient.requests.last().variables.toString())
                .contains(EVERY_ROLE_FILTER)
            // A transfer another account sent to this one is now listed.
            assertThat(upgraded.single().address).isEqualTo("cnSender")
            assertThat(upgraded.single().dataTo).isEqualTo("cnAccount")
            assertThat(PiHistoryCoverage.listsReceivedTransfers.value).isTrue()

            // And it keeps being asked that way.
            nowNanos += 60_000 * 1_000_000L
            enqueueHealthy(historyResponse(address = "cnSender", dataTo = "cnAccount"))
            read()
            assertThat(retryingRestClient.requests.last().variables.toString())
                .contains(EVERY_ROLE_FILTER)
        }

    /**
     * The production transport with scripted clocks: the phone's clock, the indexer host's
     * clock as its HTTP Date header, and the time the indexer says it last indexed a block.
     */
    private suspend fun healthCheckResult(
        deviceEpochSeconds: Long,
        serverDateEpochSeconds: Long?,
        indexedAtEpochSeconds: Long,
    ): Throwable? {
        val http = mockk<BoundedHttpTextClient>()
        coEvery { http.postJson(any(), any(), any(), any(), any()) } returns
            BoundedHttpTextResponse(
                body = healthResponse(indexedAt = indexedAtEpochSeconds).trimIndent(),
                serverDateEpochMillis = serverDateEpochSeconds?.times(1_000),
            )
        val clockClient = PolkaswapIndexerClient(
            boundedHttpTextClient = http,
            json = testJson,
            responseCache = InMemoryResponseCache { deviceEpochSeconds * 1_000 },
            nowEpochMillis = { deviceEpochSeconds * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        return runCatching { clockClient.requireHealthy() }.exceptionOrNull()
    }

    @Test
    fun `a wrong phone clock no longer makes a current indexer look stale`() = runTest {
        // The indexer indexed a block five seconds ago by its own clock.
        val server = HEALTH_NOW
        listOf(
            -45L, // 45 seconds slow: the indexer's time looked "from the future"
            -10 * 60L,
            6 * 60L, // six minutes fast: the indexer looked more than five minutes behind
            3 * 60 * 60L, // a wrong time zone
            -9 * 60 * 60L,
            25 * 60 * 60L,
        ).forEach { deviceOffset ->
            val failure = healthCheckResult(
                deviceEpochSeconds = server + deviceOffset,
                serverDateEpochSeconds = server,
                indexedAtEpochSeconds = server - 5,
            )
            assertThat(failure?.message).isNull()
        }
    }

    @Test
    fun `an indexer that stopped indexing is still stale whatever the phone clock says`() =
        runTest {
            val server = HEALTH_NOW
            // Six minutes without a new block, by the indexer host's own clock.
            listOf(0L, -6 * 60L, 6 * 60L, 3 * 60 * 60L).forEach { deviceOffset ->
                val failure = healthCheckResult(
                    deviceEpochSeconds = server + deviceOffset,
                    serverDateEpochSeconds = server,
                    indexedAtEpochSeconds = server - 6 * 60,
                )
                assertThat(failure).hasMessageThat().isEqualTo("PI_INDEXER_CHECKPOINT_STALE")
            }
            // A "last indexed" time ahead of the host's own clock is not accepted either.
            val ahead = healthCheckResult(
                deviceEpochSeconds = server,
                serverDateEpochSeconds = server,
                indexedAtEpochSeconds = server + 31,
            )
            assertThat(ahead).hasMessageThat().isEqualTo("PI_INDEXER_CHECKPOINT_STALE")
        }

    @Test
    fun `without a usable server date the phone clock decides as before`() = runTest {
        val now = HEALTH_NOW
        assertThat(
            healthCheckResult(
                deviceEpochSeconds = now,
                serverDateEpochSeconds = null,
                indexedAtEpochSeconds = now - 5,
            )
        ).isNull()
        assertThat(
            healthCheckResult(
                deviceEpochSeconds = now + 6 * 60,
                serverDateEpochSeconds = null,
                indexedAtEpochSeconds = now - 5,
            )
        ).hasMessageThat().isEqualTo("PI_INDEXER_CHECKPOINT_STALE")
        // Clocks more than 26 hours apart: not an ordinary mis-set phone clock. The check
        // stays as strict as it was.
        assertThat(
            healthCheckResult(
                deviceEpochSeconds = now + 27 * 60 * 60,
                serverDateEpochSeconds = now,
                indexedAtEpochSeconds = now - 5,
            )
        ).hasMessageThat().isEqualTo("PI_INDEXER_CHECKPOINT_STALE")

        assertThat(piFreshnessReferenceEpochSeconds(1_000, null)).isEqualTo(1_000)
        assertThat(piFreshnessReferenceEpochSeconds(1_000, 1_600_999)).isEqualTo(1_600)
        assertThat(piFreshnessReferenceEpochSeconds(1_000, 0)).isEqualTo(1_000)
        assertThat(
            piFreshnessReferenceEpochSeconds(
                deviceEpochSeconds = 1_000_000,
                serverDateEpochMillis = (1_000_000 + PI_MAX_DEVICE_CLOCK_SKEW_SECONDS) * 1_000,
            )
        ).isEqualTo(1_000_000 + PI_MAX_DEVICE_CLOCK_SKEW_SECONDS)
        assertThat(
            piFreshnessReferenceEpochSeconds(
                deviceEpochSeconds = 1_000_000,
                serverDateEpochMillis = (1_000_001 + PI_MAX_DEVICE_CLOCK_SKEW_SECONDS) * 1_000,
            )
        ).isEqualTo(1_000_000)
    }

    @Test
    fun `later pages repeat the question page one was answered with`() = runTest {
        // Page one: rejected, then answered for the signer.
        restClient.enqueue(QUERY_PLAN_REJECTION)
        restClient.enqueue(
            signedHistoryPage("ab", hasNextPage = true, endCursor = "c1", totalCount = 2)
        )
        client.getTransactionHistory("cnAccount", page = 1, pageCount = 1)

        // Page two walks from the start with the same question, even though a fresh client
        // state would now be allowed to try the every-role question again.
        restClient.enqueue(
            signedHistoryPage("ab", hasNextPage = true, endCursor = "c1", totalCount = 2)
        )
        restClient.enqueue(signedHistoryPage("cd", totalCount = 2))
        val second = client.getTransactionHistory("cnAccount", page = 2, pageCount = 1)

        assertThat(second.items.single().id).isEqualTo("0x${"cd".repeat(32)}")
        assertThat(restClient.requests.drop(1).map { it.variables.toString() }.none {
            it.contains("dataTo")
        }).isTrue()
    }

    @Test
    fun `an unreachable indexer is asked once more for the signer page that may be saved`() =
        runTest {
            restClient.enqueueFailure(java.net.UnknownHostException("pi"))
            restClient.enqueueFailure(java.net.UnknownHostException("pi"))

            val error = runCatching {
                client.getLastTransactions("cnAccount", 10)
            }.exceptionOrNull()

            // The first error is reported; both questions were tried.
            assertThat(error).isInstanceOf(java.net.UnknownHostException::class.java)
            assertThat(restClient.requests).hasSize(2)
            assertThat(restClient.requests[0].variables.toString()).contains(EVERY_ROLE_FILTER)
            assertThat(restClient.requests[1].variables.toString()).doesNotContain("dataTo")

            // While it stays unreachable, the next read goes straight to the signer question.
            restClient.enqueueFailure(java.net.UnknownHostException("pi"))
            runCatching { client.getLastTransactions("cnAccount", 10) }
            assertThat(restClient.requests).hasSize(3)
            assertThat(restClient.requests[2].variables.toString()).doesNotContain("dataTo")
        }

    @Test
    fun `numbered history compatibility walks bounded cursors without offsets`() = runTest {
        fun page(
            transactionByte: String,
            blockByte: String,
            hasNextPage: Boolean,
            endCursor: String?,
            totalCount: Int = 2,
        ) =
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": $totalCount,
                  "pageInfo": {
                    "hasNextPage": $hasNextPage,
                    "endCursor": ${endCursor?.let { "\"$it\"" } ?: "null"}
                  },
                  "edges": [
                    {
                      "node": {
                        "id": "${transactionByte.repeat(32)}",
                        "timestamp": 1,
                        "blockHash": "0x${blockByte.repeat(32)}",
                        "blockHeight": 1,
                        "address": "cnAccount",
                        "networkFee": "0",
                        "execution": { "success": true }
                      }
                    }
                  ]
                }
              }
            }
            """

        restClient.enqueue(page("ab", "cd", true, "history-cursor-1"))
        restClient.enqueue(page("ef", "12", false, null))

        val result = client.getTransactionHistory(
            address = "cnAccount",
            page = 2,
            pageCount = 1,
        )

        assertThat(result.items.single().id).isEqualTo("0x${"ef".repeat(32)}")
        assertThat(result.endReached).isTrue()
        assertThat(restClient.requests).hasSize(2)
        assertThat(restClient.requests[0].query).doesNotContain("offset")
        assertThat(restClient.requests[0].variables.toString())
            .contains("\"after\":null")
        assertThat(restClient.requests[1].variables.toString())
            .contains("\"after\":\"history-cursor-1\"")

        restClient.enqueue(page("34", "56", true, "history-cursor-2", totalCount = 3))
        restClient.enqueue(page("78", "90", false, null, totalCount = 3))
        val truncated = runCatching {
            client.getTransactionHistory(
                address = "cnAccount",
                page = 2,
                pageCount = 1,
            )
        }.exceptionOrNull()
        assertThat(truncated).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_PAGE")
    }

    @Test
    fun `transaction history rejects missing or non boolean execution result`() = runTest {
        val invalidExecutionFields = listOf(
            "",
            ", \"execution\": { \"success\": \"true\" }",
        )

        invalidExecutionFields.forEach { executionField ->
            restClient.enqueue(
                """
                {
                  "data": {
                    "historyElements": {
                      "totalCount": 1,
                      "pageInfo": { "hasNextPage": false },
                      "edges": [
                        {
                          "node": {
                            "id": "${"ab".repeat(32)}",
                            "timestamp": 1,
                            "blockHash": "0x${"cd".repeat(32)}",
                            "blockHeight": 1,
                            "address": "cnAccount",
                            "networkFee": "0"
                            $executionField
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )

            val error = runCatching {
                client.getTransactionHistory(
                    address = "cnAccount",
                    page = 1,
                    pageCount = 1,
                )
            }.exceptionOrNull()

            assertThat(error).isInstanceOf(IllegalStateException::class.java)
            assertThat(error).hasMessageThat()
                .isEqualTo("PI_INDEXER_HISTORY_EXECUTION_INVALID")
        }
    }

    @Test
    fun `transaction history rejects missing malformed negative or decimal fee`() = runTest {
        val invalidFeeFields = listOf(
            "",
            ", \"networkFee\": \"not-a-number\"",
            ", \"networkFee\": \"-1\"",
            ", \"networkFee\": \"0.1\"",
            ", \"networkFee\": \"01\"",
        )

        invalidFeeFields.forEach { feeField ->
            restClient.enqueue(
                """
                {
                  "data": {
                    "historyElements": {
                      "totalCount": 1,
                      "pageInfo": { "hasNextPage": false },
                      "edges": [
                        {
                          "node": {
                            "id": "${"ab".repeat(32)}",
                            "address": "cnAccount",
                            "timestamp": 1,
                            "execution": { "success": true }
                            $feeField
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )

            val error = runCatching {
                client.getTransactionHistory(
                    address = "cnAccount",
                    page = 1,
                    pageCount = 1,
                )
            }.exceptionOrNull()

            assertThat(error).isInstanceOf(IllegalStateException::class.java)
            assertThat(error).hasMessageThat()
                .isEqualTo("PI_INDEXER_HISTORY_FEE_INVALID")
        }
    }

    @Test
    fun `transaction history rejects missing or negative timestamp`() = runTest {
        val invalidTimestampFields = listOf(
            "",
            ", \"timestamp\": -1",
        )

        invalidTimestampFields.forEach { timestampField ->
            restClient.enqueue(
                """
                {
                  "data": {
                    "historyElements": {
                      "totalCount": 1,
                      "pageInfo": { "hasNextPage": false },
                      "edges": [
                        {
                          "node": {
                            "id": "${"ab".repeat(32)}",
                            "address": "cnAccount",
                            "networkFee": "0",
                            "execution": { "success": true }
                            $timestampField
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )

            val error = runCatching {
                client.getTransactionHistory(
                    address = "cnAccount",
                    page = 1,
                    pageCount = 1,
                )
            }.exceptionOrNull()

            assertThat(error).isInstanceOf(IllegalStateException::class.java)
            assertThat(error).hasMessageThat()
                .isEqualTo("PI_INDEXER_HISTORY_TIMESTAMP_INVALID")
        }
    }

    @Test
    fun `transaction history rejects invalid page before network`() = runTest {
        val error = runCatching {
            client.getTransactionHistory(
                address = "cnAccount",
                page = -5,
                pageCount = 10,
            )
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(error).hasMessageThat().contains("PI_INDEXER_PAGE_LIMIT_EXCEEDED")
        assertThat(restClient.requests).isEmpty()
    }

    @Test
    fun `general history accepts synthetic bridge ids but exact lookup remains hash only`() = runTest {
        val transactionHash = "0x${"ab".repeat(32)}"
        val syntheticId = "$transactionHash-mint"
        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    {
                      "node": {
                        "id": "$syntheticId",
                        "timestamp": 1,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "blockHeight": 1,
                        "address": "cnAccount",
                        "networkFee": "0",
                        "execution": { "success": true }
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val page = client.getTransactionHistory(
            address = "cnAccount",
            page = 1,
            pageCount = 1,
        )

        assertThat(page.items.single().id).isEqualTo(syntheticId)
        val requestCount = restClient.requests.size
        val lookupError = runCatching {
            client.getTransaction(syntheticId)
        }.exceptionOrNull()
        assertThat(lookupError).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(lookupError).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_TRANSACTION_ID")
        assertThat(restClient.requests).hasSize(requestCount)
    }

    @Test
    fun `transaction history rejects malformed transaction and block identities`() = runTest {
        listOf(
            Pair(
                """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    { "node": { "id": " tx-1", "timestamp": 1, "networkFee": "0", "execution": { "success": true } } }
                  ]
                }
              }
            }
            """,
                "PI_INDEXER_INVALID_IDENTIFIER",
            ),
            Pair(
                """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    {
                      "node": {
                        "id": "0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        "timestamp": 1,
                        "blockHash": "block-1",
                        "blockHeight": 1,
                        "networkFee": "0",
                        "execution": { "success": true }
                      }
                    }
                  ]
                }
              }
            }
            """,
                "PI_INDEXER_INVALID_BLOCK_HASH",
            ),
            Pair(
                """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    {
                      "node": {
                        "id": "${"x".repeat(513)}",
                        "timestamp": 1,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "blockHeight": 1,
                        "networkFee": "0",
                        "execution": { "success": true }
                      }
                    }
                  ]
                }
              }
            }
            """,
                "PI_INDEXER_INVALID_IDENTIFIER",
            ),
        ).forEach { (response, expectedError) ->
            restClient.enqueue(response)

            val error = runCatching {
                client.getLastTransactions("cnAccount", 1)
            }.exceptionOrNull()

            assertThat(error).hasMessageThat()
                .isEqualTo(expectedError)
        }
    }

    @Test
    fun `recent peers are whom the account sent to in its own signed history, newest first`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 4,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    { "node": { "id": "0x1111111111111111111111111111111111111111111111111111111111111111", "timestamp": 4, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnAccount", "dataTo": "cnBob", "data": {} } },
                    { "node": { "id": "0x2222222222222222222222222222222222222222222222222222222222222222", "timestamp": 3, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnAccount", "dataTo": "cnCarol", "data": { "to": "cnCarol" } } },
                    { "node": { "id": "0x3333333333333333333333333333333333333333333333333333333333333333", "timestamp": 2, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnAccount", "dataTo": "cnBob", "data": { "memo": "cnMemo", "amount": "1" } } },
                    { "node": { "id": "0x4444444444444444444444444444444444444444444444444444444444444444", "timestamp": 1, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "data": { "from": "cnAccount", "to": "cnDave" } } }
                  ]
                }
              }
            }
            """
        )

        val result = client.getRecentTransactionPeers("cnAccount")

        assertThat(result).containsExactly("cnBob", "cnCarol", "cnDave").inOrder()
        val request = restClient.singleRequest()
        // The signer plan the deployed indexer serves; never a substring scan of every account.
        assertThat(request.variables.toString()).contains("\"address\":{\"equalTo\":\"cnAccount\"}")
        assertThat(request.variables.toString()).doesNotContain("includesInsensitive")
        assertThat(request.variables.toString()).contains("\"first\":100")
    }

    @Test
    fun `recent peers leave out whoever only sent something to the account`() = runTest {
        // The indexer answers the every-role question: received transfers are in the page as well.
        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 6,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    { "node": { "id": "0x1111111111111111111111111111111111111111111111111111111111111111", "timestamp": 6, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnBobLookalike", "dataFrom": "cnBobLookalike", "dataTo": "cnAccount", "data": { "from": "cnBobLookalike", "to": "cnAccount", "amount": "0.0000001" } } },
                    { "node": { "id": "0x2222222222222222222222222222222222222222222222222222222222222222", "timestamp": 5, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnAccount", "dataTo": "cnBob", "data": { "from": "cnAccount", "to": "cnBob", "amount": "5" } } },
                    { "node": { "id": "0x3333333333333333333333333333333333333333333333333333333333333333", "timestamp": 4, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnCarol", "dataTo": "cnAccount", "data": { "to": "cnAccount" } } },
                    { "node": { "id": "0x4444444444444444444444444444444444444444444444444444444444444444", "timestamp": 3, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnDave", "dataFrom": "cnAccount", "dataTo": "cnDave", "data": { "from": "cnAccount", "to": "cnDave" } } },
                    { "node": { "id": "0x5555555555555555555555555555555555555555555555555555555555555555", "timestamp": 2, "networkFee": "0", "module": "referrals", "method": "setReferrer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnAccount", "dataTo": "cnReferrer", "data": { "from": "cnAccount", "to": "cnReferrer" } } },
                    { "node": { "id": "0x6666666666666666666666666666666666666666666666666666666666666666", "timestamp": 1, "networkFee": "0", "module": "assets", "method": "transfer", "execution": { "success": true }, "address": "cnAccount", "dataFrom": "cnEve", "dataTo": "cnFrank", "data": { "from": "cnEve", "to": "cnFrank" } } }
                  ]
                }
              }
            }
            """
        )

        // A sender, a transfer somebody else signed, another operation and another sender's
        // transfer are nobody this account has sent to.
        assertThat(client.getRecentTransactionPeers("cnAccount")).containsExactly("cnBob")
    }

    @Test
    fun `recent peers are empty for an account without signed history`() = runTest {
        restClient.enqueue(emptyHistoryResponse(hasNextPage = false))

        assertThat(client.getRecentTransactionPeers("cnAccount")).isEmpty()
    }

    @Test
    fun `transaction lookup uses exact hash filter`() = runTest {
        restClient.enqueue(emptyHistoryResponse(hasNextPage = false))
        val hash = "0x" + "ab".repeat(32)

        assertThat(client.getTransaction(hash)).isEmpty()

        val request = restClient.singleRequest()
        assertThat(request.variables.toString()).contains("\"id\":{\"equalTo\":\"$hash\"}")
        assertThat(request.variables.toString()).contains("\"first\":1")

        restClient.enqueue(
            """
            { "data": { "historyElements": {
              "totalCount": 2,
              "pageInfo": { "hasNextPage": true, "endCursor": "ambiguous-hash" },
              "edges": [ { "node": {
                "id": "$hash", "timestamp": 1, "networkFee": "0",
                "execution": { "success": true }
              } } ]
            } } }
            """
        )
        val ambiguous = runCatching { client.getTransaction(hash) }.exceptionOrNull()
        assertThat(ambiguous).hasMessageThat()
            .isEqualTo("PI_INDEXER_TRANSACTION_LOOKUP_AMBIGUOUS")
    }

    @Test
    fun `assets info skips network for empty ids`() = runTest {
        assertThat(client.getAssetsInfo(emptyList())).isEmpty()
        assertThat(restClient.requests).isEmpty()
    }

    @Test
    fun `assets info splits long id lists into indexer sized requests`() = runTest {
        val ids = (1..150).map { "asset-$it" }
        fun page(chunk: List<String>) = chunk.joinToString(
            prefix = """{ "data": { "assets": { "edges": [""",
            postfix = """], "pageInfo": { "hasNextPage": false }, "totalCount": ${chunk.size} } } }""",
        ) { """{ "node": { "id": "$it", "priceUSD": "1", "liquidity": "1", "priceChangeDay": 0 } }""" }
        restClient.enqueue(page(ids.take(100)))
        restClient.enqueue(page(ids.drop(100)))

        val result = client.getAssetsInfo(ids)

        assertThat(result.map { it.id }).containsExactlyElementsIn(ids).inOrder()
        assertThat(restClient.requests).hasSize(2)
        assertThat(restClient.requests[0].variables.toString()).contains("\"first\":100")
        assertThat(restClient.requests[0].variables.toString()).contains("\"asset-100\"")
        assertThat(restClient.requests[0].variables.toString()).doesNotContain("\"asset-101\"")
        assertThat(restClient.requests[1].variables.toString()).contains("\"first\":50")
        assertThat(restClient.requests[1].variables.toString()).contains("\"asset-150\"")
    }

    @Test
    fun `assets info sends id in filter and decodes null market fields`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "assets": {
                  "edges": [
                    { "node": { "id": "asset-1", "priceUSD": null, "liquidity": "100", "priceChangeDay": null } },
                    { "node": { "id": "asset-2", "priceUSD": "2.5", "liquidity": null, "priceChangeDay": -4.5 } }
                  ],
                  "pageInfo": { "hasNextPage": false },
                  "totalCount": 2
                }
              }
            }
            """
        )

        val result = client.getAssetsInfo(listOf("asset-1", "asset-2"))

        assertThat(result).containsExactly(
            IndexerAssetInfo("asset-1", null, "100", null),
            IndexerAssetInfo("asset-2", "2.5", null, -4.5),
        ).inOrder()
        val variables = restClient.singleRequest().variables.toString()
        assertThat(variables).contains("\"first\":2")
        assertThat(variables).contains("\"after\":null")
        assertThat(variables).contains("\"id\":{\"in\":[\"asset-1\",\"asset-2\"]}")
    }

    @Test
    fun `price refresh distinguishes a cached response even when live health is still valid`() = runTest {
        val checked = qualifiedHistoryClient()
        restClient.enqueue(healthResponse())
        restClient.enqueue(assetsPage())
        val live = checked.getFiatQuotes()
        assertThat(live.hasCachedPage).isFalse()
        assertThat(live.items.single().priceUSD).isEqualTo("5.7")

        restClient.enqueueFailure(UnknownHostException("offline"))
        val cached = checked.getFiatQuotes()
        assertThat(cached.hasCachedPage).isTrue()
        assertThat(cached.items).isEqualTo(live.items)
    }

    @Test
    fun `a live final batch does not make cached liquidity fresh`() = runTest {
        val checked = qualifiedHistoryClient()
        val firstBatch = listOf("xor") + List(99) { "token-$it" }
        restClient.enqueue(healthResponse())
        restClient.enqueue(assetsPage())
        assertThat(checked.getAssetQuotes(firstBatch).hasCachedPage).isFalse()

        restClient.enqueueFailure(UnknownHostException("first batch offline"))
        restClient.enqueue(assetsPage().replace("xor", "val"))
        val mixed = checked.getAssetQuotes(firstBatch + "val")
        assertThat(mixed.hasCachedPage).isTrue()
        assertThat(mixed.items.map { it.id }).containsExactly("xor", "val").inOrder()
    }

    @Test
    fun `fiat query walks bounded cursors without truncating prices`() = runTest {
        restClient.enqueue(
            """
            { "data": { "assets": { "edges": [
              { "node": { "id": "xor", "priceUSD": "1", "liquidity": "2", "priceChangeDay": 3.0 } }
            ], "pageInfo": { "hasNextPage": true, "endCursor": "asset-cursor-1" }, "totalCount": 2 } } }
            """
        )
        restClient.enqueue(
            """
            { "data": { "assets": { "edges": [
              { "node": { "id": "val", "priceUSD": "4", "liquidity": "5", "priceChangeDay": 6.0 } }
            ], "pageInfo": { "hasNextPage": false, "endCursor": null }, "totalCount": 2 } } }
            """
        )

        assertThat(client.getFiat()).containsExactly(
            IndexerAssetInfo("xor", "1", "2", 3.0),
            IndexerAssetInfo("val", "4", "5", 6.0),
        ).inOrder()

        assertThat(restClient.requests).hasSize(2)
        assertThat(restClient.requests[0].variables.toString()).contains("\"first\":100")
        assertThat(restClient.requests[0].variables.toString()).contains("\"after\":null")
        assertThat(restClient.requests[0].variables.toString())
            .contains("\"filter\":{\"priceUSD\":{\"greaterThan\":\"0\"}}")
        assertThat(restClient.requests[1].variables.toString())
            .contains("\"after\":\"asset-cursor-1\"")
        assertThat(restClient.requests[0].query).contains("pageInfo { hasNextPage endCursor }")
        assertThat(restClient.requests[0].query).contains("totalCount")
    }

    @Test
    fun `priced tokens fall back to the whole catalog when the indexer has no plan for them`() = runTest {
        restClient.enqueue(QUERY_PLAN_REJECTION)
        restClient.enqueue(
            """{ "data": { "assets": { "edges": [
              { "node": { "id": "xor", "priceUSD": "1", "liquidity": "2", "priceChangeDay": 3.0 } },
              { "node": { "id": "none", "priceUSD": null, "liquidity": "2", "priceChangeDay": null } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 2 } } }"""
        )

        assertThat(client.getFiat().map { it.id to it.priceUSD })
            .containsExactly("xor" to "1", "none" to null).inOrder()
        assertThat(restClient.requests[1].variables.toString()).contains("\"filter\":null")
    }

    @Test
    fun `a certified partial mode serves prices pools history and statistics`() = runTest {
        val reads = listOf<Triple<String, String, suspend (PolkaswapIndexerClient) -> Any>>(
            Triple("prices", assetsPage(), { it.getFiat() }),
            Triple("pools", poolsPage(), { it.getPoolApys() }),
            Triple("history", emptyHistoryResponse(false), { it.getLastTransactions("cnAccount", 10) }),
            Triple("price history", priceHistory(), { it.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, HOURS) }),
            Triple("network", networkHistory(), { it.getNetworkHistory() }),
        )
        reads.forEach { (name, answer, read) ->
            val rest = CapturingRestClient()
            rest.enqueue(healthResponse(ok = false, capabilities = capabilities()))
            rest.enqueue(answer)
            rest.enqueue(healthResponse(ok = false, capabilities = capabilities(), workerIndexedBlock = HEALTH_BLOCK + 1))
            val error = runCatching { read(partialClient(rest)) }.exceptionOrNull()
            assertWithMessage(name).that(error).isNull()
            assertWithMessage(name).that(rest.requests).hasSize(3)
        }
    }

    @Test
    fun `entitlements and markets are refused in every partial mode`() = runTest {
        val reads = listOf<Pair<String, suspend (PolkaswapIndexerClient) -> Any?>>(
            "health" to { it.requireHealthy() },
            "rewards" to { it.getReferralRewards("cnAccount") },
            "mobile config" to { it.getMobileConfig() },
            "required mobile config" to { it.requireMobileConfig() },
            "market" to { it.getMarket("1") },
            "markets" to { it.getMarkets() },
            "market snapshots" to { it.getMarketSnapshotsQualified(1L) },
            "positions" to { it.getAccountPositionsQualified("cnAccount") },
            "trades" to { it.getAccountTradesQualified("cnAccount") },
            "signals" to { it.getPolkamarktSignalsQualified() },
        )
        reads.forEach { (name, read) ->
            val rest = CapturingRestClient()
            rest.enqueue(healthResponse(ok = false, capabilities = capabilities()))
            val error = runCatching { read(partialClient(rest)) }.exceptionOrNull()
            assertWithMessage(name).that(error).hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
            assertWithMessage(name).that(rest.requests).hasSize(1)
        }
    }

    @Test
    fun `a partial mode with any other missing or malformed field is refused`() = runTest {
        val good = capabilities()
        val wrong = mapOf(
            "schema" to capabilities(schemaVersion = "2"),
            "schema as text" to capabilities(schemaVersion = "\"1\""),
            "genesis" to capabilities(genesisHash = "0x" + "1".repeat(64)),
            "mode" to capabilities(mode = "canonical-stats-history-2"),
            "policy" to capabilities(policyHash = "0x" + "2".repeat(64)),
            "stats not ready" to capabilities(statsReady = "false"),
            "flag as text" to capabilities(statsReady = "\"true\""),
            "flag null" to capabilities(coreViewsReady = "null"),
            "absent record" to null,
            "null record" to "null",
            "list" to "[$good]",
            "text" to "\"canonical-stats-history\"",
        ) + CAPABILITY_FIELDS.associate { field -> "without $field" to good.replace("\"$field\"", "\"other\"") }
        wrong.forEach { (name, record) ->
            val rest = CapturingRestClient()
            rest.enqueue(healthResponse(ok = false, capabilities = record))
            val error = runCatching { partialClient(rest).getFiat() }.exceptionOrNull()
            assertWithMessage(name).that(error).hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
            assertWithMessage(name).that(rest.requests).hasSize(1)
        }
    }

    @Test
    fun `each partial read needs its own readiness flag`() = runTest {
        suspend fun refused(record: String, read: suspend (PolkaswapIndexerClient) -> Any): Boolean {
            val rest = CapturingRestClient()
            rest.enqueue(healthResponse(ok = false, capabilities = record))
            val message = runCatching { read(partialClient(rest)) }.exceptionOrNull()?.message
            return message == "PI_INDEXER_NOT_READY"
        }
        val history: suspend (PolkaswapIndexerClient) -> Any = { it.getLastTransactions("cnAccount", 10) }
        val chart: suspend (PolkaswapIndexerClient) -> Any = { it.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, HOURS) }
        assertThat(refused(capabilities(historyReady = "false"), history)).isTrue()
        assertThat(refused(capabilities(statsReady = "false"), history)).isFalse()
        assertThat(refused(capabilities(statsReady = "false"), chart)).isTrue()
        assertThat(refused(capabilities(historyReady = "false", coreViewsReady = "false"), chart)).isFalse()
    }

    @Test
    fun `every other health check still applies in partial mode`() = runTest {
        val bad = mapOf(
            healthResponse(ok = false, capabilities = capabilities(), workerReady = false) to "PI_INDEXER_NOT_READY",
            healthResponse(ok = false, capabilities = capabilities(), indexedAt = HEALTH_NOW - 301) to
                "PI_INDEXER_CHECKPOINT_STALE",
            healthResponse(ok = false, capabilities = capabilities(), workerLag = 9) to
                "PI_INDEXER_CHECKPOINT_MISMATCH",
            healthResponse(ok = false, capabilities = capabilities(), chainId = "other") to
                "PI_INDEXER_CHAIN_MISMATCH",
        )
        bad.forEach { (health, code) ->
            val rest = CapturingRestClient()
            rest.enqueue(health)
            assertThat(runCatching { partialClient(rest).getFiat() }.exceptionOrNull())
                .hasMessageThat().isEqualTo(code)
        }
        // The answer is refused when the certificate is gone by the time it has arrived.
        val rest = CapturingRestClient()
        rest.enqueue(healthResponse(ok = false, capabilities = capabilities()))
        rest.enqueue(assetsPage())
        rest.enqueue(healthResponse(ok = false, capabilities = capabilities(statsReady = "false")))
        assertThat(runCatching { partialClient(rest).getFiat() }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
    }

    @Test
    fun `a read that falls between two blocks is asked again and never as another query`() = runTest {
        val healthy = healthResponse(ok = false, capabilities = capabilities())
        val betweenBlocks = healthResponse(ok = false, capabilities = capabilities(coreViewsReady = "false"))
        listOf("STATS_CORE_NOT_READY", "CHECKPOINT_VIEW_UNAVAILABLE").forEach { code ->
            val error = """{"errors":[{"message":"later","extensions":{"code":"$code"}}],"data":null}"""
            val rest = CapturingRestClient()
            listOf(healthy, error, betweenBlocks, healthy, assetsPage(), healthy).forEach(rest::enqueue)
            assertThat(partialClient(rest).getFiat().map { it.id }).containsExactly("xor")
            // Both times the priced tokens were asked for: the whole catalog is no answer to this.
            assertThat(rest.requests.filter { "query Assets" in it.query }.map { it.variables.toString() }.distinct())
                .containsExactly("""{"first":100,"after":null,"filter":{"priceUSD":{"greaterThan":"0"}}}""")
        }
    }

    @Test
    fun `an indexer that stays between blocks is refused after three attempts`() = runTest {
        val rest = CapturingRestClient()
        repeat(3) { rest.enqueue(healthResponse(ok = false, capabilities = capabilities(coreViewsReady = "false"))) }
        assertThat(runCatching { partialClient(rest).getFiat() }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
        assertThat(rest.requests).hasSize(3)
        // Charts and history do not read the views that are being rebuilt.
        val chart = CapturingRestClient()
        val health = healthResponse(ok = false, capabilities = capabilities(coreViewsReady = "false"))
        listOf(health, priceHistory(), health).forEach(chart::enqueue)
        assertThat(partialClient(chart).getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, HOURS)).hasSize(1)
    }

    @Test
    fun `a walk whose cursor ended with its block starts again from the first page`() = runTest {
        fun page(id: String, next: Boolean) = """{ "data": { "assets": { "edges": [
            { "node": { "id": "$id", "priceUSD": "1", "liquidity": "2", "priceChangeDay": 3.0 } }
        ], "pageInfo": { "hasNextPage": $next, "endCursor": ${if (next) "\"to-$id\"" else "null"} }, "totalCount": 2 } } }"""
        val ended = """{"errors":[{"message":"Stats core generation changed; restart from the first page","extensions":{"code":"BAD_USER_INPUT"}}]}"""
        listOf(page("a", true), ended, page("a", true), page("b", false)).forEach(restClient::enqueue)
        assertThat(client.getFiat().map { it.id }).containsExactly("a", "b").inOrder()
        assertThat(restClient.requests).hasSize(4)
        assertThat(restClient.requests.all { "greaterThan" in it.variables.toString() }).isTrue()

        val never = CapturingRestClient()
        repeat(3) {
            never.enqueue(page("a", true))
            never.enqueue(ended)
        }
        assertThat(runCatching { PolkaswapIndexerClient(never, testJson, Unit).getFiat() }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_CURSOR_ENDED")
        assertThat(never.requests).hasSize(6)
    }

    @Test
    fun `only pools that pay a bonus are asked for unless the indexer cannot tell them apart`() = runTest {
        restClient.enqueue("""{ "data": { "poolXYKs": { "edges": [], "pageInfo": { "hasNextPage": false }, "totalCount": 0 } } }""")
        assertThat(client.getPoolApys()).isEmpty()
        assertThat(restClient.singleRequest().query).contains("filter: { strategicBonusApy: { greaterThan: \"0\" } }")

        restClient.enqueue(QUERY_PLAN_REJECTION)
        restClient.enqueue(poolsPage())
        assertThat(client.getPoolApys().map { it.id }).containsExactly("pool")
        assertThat(restClient.requests.last().query).doesNotContain("filter")
    }

    @Test
    fun `an ok indexer needs no capabilities whatever it says about them`() = runTest {
        listOf(null, "null", "7", capabilities(mode = "full"), capabilities(schemaVersion = "9")).forEach { record ->
            val rest = CapturingRestClient()
            rest.enqueue(healthResponse(ok = true, capabilities = record))
            rest.enqueue(assetsPage())
            rest.enqueue(healthResponse(ok = true, capabilities = record))
            assertThat(partialClient(rest).getFiat().map { it.id }).containsExactly("xor")
        }
    }

    @Test
    fun `an indexer without capabilities is asked for its health alone and must be ok`() = runTest {
        val rejection = """{"errors":[{"message":"Cannot query field \"indexerCapabilities\" on type \"Query\".","extensions":{"code":"GRAPHQL_VALIDATION_FAILED"}}]}"""
        val rest = CapturingRestClient()
        rest.enqueue(rejection)
        rest.enqueue(healthResponse())
        rest.enqueue(assetsPage())
        rest.enqueue(healthResponse())
        assertThat(partialClient(rest).getFiat().map { it.id }).containsExactly("xor")
        assertThat(rest.requests[0].query).contains("indexerCapabilities")
        assertThat(rest.requests[1].query).doesNotContain("indexerCapabilities")
        assertThat(rest.requests[3].query).doesNotContain("indexerCapabilities")

        val notOk = CapturingRestClient()
        notOk.enqueue(rejection)
        notOk.enqueue(healthResponse(ok = false))
        assertThat(runCatching { partialClient(notOk).getFiat() }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
    }

    @Test
    fun `a health record that qualified statistics never opens an entitlement read`() = runTest {
        // Without the check after each answer, one health record serves reads for 30 seconds.
        val rest = CapturingRestClient()
        val cached = qualifiedHistoryClient(rest)
        rest.enqueue(healthResponse(ok = false, capabilities = capabilities()))
        rest.enqueue(assetsPage())
        rest.enqueue(poolsPage())
        assertThat(cached.getFiat()).hasSize(1)
        assertThat(cached.getPoolApys()).hasSize(1)
        assertThat(rest.requests).hasSize(3)
        rest.enqueue(healthResponse(ok = false, capabilities = capabilities()))
        assertThat(runCatching { cached.getReferralRewards("cnAccount") }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_NOT_READY")
    }

    @Test
    fun `price history asks for each token and window by name`() = runTest {
        restClient.enqueue(
            """{ "data": {
              "s0": { "nodes": [ ${snapshot("xor", 7_200, "2.5")}, ${snapshot("xor", 3_600, "2")} ] },
              "s1": { "nodes": [ ${snapshot("xor", 10_800, "3")} ] },
              "s2": { "nodes": [] },
              "s3": { "nodes": [ ${snapshot("val", 10_800, "0.5")} ] }
            } }"""
        )
        val answer = client.getPriceHistory(
            listOf("xor", "val"),
            PiStatsBucket.HOUR,
            listOf(PiStatsWindow(3_600, 10_800), PiStatsWindow(10_800, 18_000)),
        )
        assertThat(answer.getValue("xor").map { it.timestamp to it.close })
            .containsExactly(3_610L to 2.0, 7_210L to 2.5, 10_810L to 3.0).inOrder()
        assertThat(answer.getValue("val").map { it.close }).containsExactly(0.5)
        val request = restClient.singleRequest()
        assertThat(request.query).contains("s3: assetSnapshots(first: 100, orderBy: [TIMESTAMP_DESC], filter: \$f3)")
        assertThat(request.query).doesNotContain("volume")
        assertThat(request.variables.getValue("f1").toString()).isEqualTo(
            """{"assetId":{"equalTo":"xor"},"type":{"equalTo":"HOUR"},"timestamp":{"greaterThanOrEqualTo":10800,"lessThan":18000}}"""
        )
    }

    @Test
    fun `price history leaves out buckets without a usable price`() = runTest {
        val unusable = listOf("null", """{"close":null}""", """{"close":"0"}""", """{"close":"-1"}""",
            """{"close":"NaN"}""", """{"close":"Infinity"}""", """{"close":"1e5"}""", """{"close":""}""", "{}")
        val nodes = unusable.mapIndexed { index, price ->
            """{ "id": "asset-xor-HOUR-${(index + 1) * 3_600}", "timestamp": ${(index + 1) * 3_600}, "priceUSD": $price }"""
        } + """{ "id": "asset-xor-HOUR-72000", "timestamp": 72100, "priceUSD": { "close": "4", "low": "9", "high": null }, "volume": { "amountUSD": "12.5" } }"""
        restClient.enqueue("""{ "data": { "s0": { "nodes": [ ${nodes.joinToString()} ] } } }""")
        val points = client.getPriceHistory(
            listOf("xor"), PiStatsBucket.HOUR, listOf(PiStatsWindow(0, 80_000)), withVolume = true,
        ).getValue("xor")
        // The close always lies inside the bucket's range, whatever the indexer says.
        assertThat(points).containsExactly(IndexerPricePoint(72_100, close = 4.0, low = 4.0, high = 4.0, volumeUsd = 12.5))
        assertThat(restClient.singleRequest().query).contains("priceUSD volume")
    }

    @Test
    fun `price history of another token bucket or time is refused whole`() = runTest {
        val wrong = mapOf(
            "another token" to snapshot("val", 3_600, "1"),
            "another bucket" to """{ "id": "asset-xor-DAY-0", "timestamp": 3600, "priceUSD": null }""",
            "no bucket" to """{ "id": "asset-xor-HOUR-", "timestamp": 3600, "priceUSD": null }""",
            "a crooked bucket" to """{ "id": "asset-xor-HOUR-3601", "timestamp": 3700, "priceUSD": null }""",
            "a time before its bucket" to """{ "id": "asset-xor-HOUR-7200", "timestamp": 7100, "priceUSD": null }""",
            "a time after its bucket" to """{ "id": "asset-xor-HOUR-3600", "timestamp": 7300, "priceUSD": null }""",
            "outside the window" to snapshot("xor", 360_000, "1"),
        )
        wrong.forEach { (name, node) ->
            restClient.enqueue("""{ "data": { "s0": { "nodes": [ $node ] } } }""")
            val error = runCatching {
                client.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, listOf(PiStatsWindow(0, 80_000)))
            }.exceptionOrNull()
            assertWithMessage(name).that(error).isInstanceOf(IllegalStateException::class.java)
        }
        restClient.enqueue("""{ "data": { "s1": { "nodes": [] } } }""")
        assertThat(runCatching { client.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, HOURS) }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_INVALID_PAGE")
    }

    @Test
    fun `price history splits long token lists and refuses windows that need a cursor`() = runTest {
        val windows = List(4) { PiStatsWindow(it * 100_000L, (it + 1) * 100_000L) }
        fun empty(count: Int) = (0 until count).joinToString(prefix = "{ \"data\": {", postfix = "} }") { "\"s$it\": { \"nodes\": [] }" }
        restClient.enqueue(empty(8))
        restClient.enqueue(empty(8))
        restClient.enqueue(empty(4))
        val answer = client.getPriceHistory((1..5).map { "asset-$it" }, PiStatsBucket.HOUR, windows)
        assertThat(answer.keys).hasSize(5)
        assertThat(restClient.requests.map { it.variables.size }).containsExactly(8, 8, 4).inOrder()

        assertThat(client.getPriceHistory(emptyList(), PiStatsBucket.HOUR, windows)).isEmpty()
        listOf(emptyList(), listOf(PiStatsWindow(0, 360_000))).forEach { bad ->
            assertThat(runCatching { client.getPriceHistory(listOf("xor"), PiStatsBucket.HOUR, bad) }.exceptionOrNull())
                .isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(restClient.requests).hasSize(3)
    }

    @Test
    fun `network history reads days and hours and keeps unknown figures unknown`() = runTest {
        restClient.enqueue(
            """{ "data": {
              "days": { "nodes": [
                { "id": "network-all-DAY-172800", "timestamp": 180000, "transactions": 28, "fees": "3411071134224802541",
                  "liquidityUSD": "81916.10", "volumeUSD": "1040.26", "bridgeIncomingTransactions": 2, "bridgeOutgoingTransactions": 0 },
                { "id": "network-all-DAY-86400", "timestamp": 172790, "transactions": null, "fees": "1.5",
                  "liquidityUSD": "-4", "volumeUSD": null }
              ] },
              "hours": { "nodes": [ { "id": "network-all-HOUR-176400", "timestamp": 180000, "transactions": 1, "volumeUSD": "0" } ] }
            } }"""
        )
        val history = client.getNetworkHistory()
        assertThat(history.days.map { it.bucketStart }).containsExactly(86_400L, 172_800L).inOrder()
        val older = history.days[0]
        assertThat(listOf(older.transactions, older.fees, older.liquidityUsd, older.volumeUsd, older.bridgeIncoming))
            .containsExactly(null, null, null, null, null)
        assertThat(history.days[1].fees).isEqualTo("3411071134224802541".toBigInteger())
        assertThat(history.days[1].bridgeOutgoing).isEqualTo(0L)
        assertThat(history.hours.single().volumeUsd!!.signum()).isEqualTo(0)
        assertThat(restClient.singleRequest().variables.toString()).isEqualTo(
            """{"days":{"type":{"equalTo":"DAY"}},"hours":{"type":{"equalTo":"HOUR"}}}"""
        )

        restClient.enqueue("""{ "data": { "days": { "nodes": [ { "id": "network-other-DAY-86400", "timestamp": 86500 } ] }, "hours": { "nodes": [] } } }""")
        assertThat(runCatching { client.getNetworkHistory() }.exceptionOrNull())
            .hasMessageThat().isEqualTo("PI_INDEXER_SNAPSHOT_IDENTITY_MISMATCH")
    }

    /** The production order: health, the read, health again. */
    private fun partialClient(rest: CapturingRestClient) = PolkaswapIndexerClient(
        restClient = rest,
        json = testJson,
        responseCache = InMemoryResponseCache { HEALTH_NOW * 1_000 },
        nowEpochMillis = { HEALTH_NOW * 1_000 },
        nowMonotonicNanos = { 1_000L },
        enforceResponseCheckpointPostflight = true,
    )

    private fun capabilities(
        schemaVersion: String = "1",
        genesisHash: String = "0x7e4e32d0feafd4f9c9414b0be86373f9a1efa904809b683453a9af6856d38ad5",
        mode: String = "canonical-stats-history",
        policyHash: String = "0x1f4e11427a9c0a61a4868af40c9e0bdf263bb44a9ee59886a537c52164f3cdbb",
        statsReady: String = "true",
        historyReady: String = "true",
        coreViewsReady: String = "true",
    ) = """{ "schemaVersion": $schemaVersion, "genesisHash": "$genesisHash", "mode": "$mode",
        "policyHash": "$policyHash", "statsReady": $statsReady, "historyReady": $historyReady,
        "coreViewsReady": $coreViewsReady }"""

    private fun assetsPage() =
        """{ "data": { "assets": { "edges": [
          { "node": { "id": "xor", "priceUSD": "5.7", "liquidity": "2", "priceChangeDay": 3.0 } }
        ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }"""

    private fun poolsPage() =
        """{ "data": { "poolXYKs": { "edges": [ { "cursor": "a", "node": { "id": "pool", "strategicBonusApy": null } } ],
          "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }"""

    private fun priceHistory() = """{ "data": { "s0": { "nodes": [ ${snapshot("xor", 3_600, "1")} ] } } }"""

    private fun networkHistory() = """{ "data": { "days": { "nodes": [] }, "hours": { "nodes": [] } } }"""

    private fun snapshot(asset: String, bucket: Long, price: String) =
        """{ "id": "asset-$asset-HOUR-$bucket", "timestamp": ${bucket + 10},
          "priceUSD": { "open": "$price", "high": "$price", "low": "$price", "close": "$price" } }"""

    @Test
    fun `asset reads reject returned ids outside the request and inexact prices`() = runTest {
        restClient.enqueue(
            """
            { "data": { "assets": { "edges": [
              { "node": { "id": "asset-2", "priceUSD": "1", "liquidity": "2" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )
        val identityError = runCatching {
            client.getAssetsInfo(listOf("asset-1"))
        }.exceptionOrNull()
        assertThat(identityError).hasMessageThat()
            .isEqualTo("PI_INDEXER_ASSET_IDENTITY_MISMATCH")

        restClient.enqueue(
            """
            { "data": { "assets": { "edges": [
              { "node": { "id": "asset-1", "priceUSD": "1e3", "liquidity": "2" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )
        val priceError = runCatching {
            client.getAssetsInfo(listOf("asset-1"))
        }.exceptionOrNull()
        assertThat(priceError).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_PRICE")

    }

    @Test
    fun `referral rewards reject missing values and walk bounded cursors`() = runTest {
        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-missing", "referrer": "cnReferrer", "referral": null, "blockHeight": "1", "amount": null } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )

        val missingError = runCatching {
            client.getReferralRewards("cnReferrer")
        }.exceptionOrNull()
        assertThat(missingError).hasMessageThat()
            .isEqualTo("PI_INDEXER_REFERRAL_IDENTITY_MISSING")

        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-missing-amount", "referrer": "cnReferrer", "referral": "cnReferral", "blockHeight": "1", "amount": null } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )
        val missingAmountError = runCatching {
            client.getReferralRewards("cnReferrer")
        }.exceptionOrNull()
        assertThat(missingAmountError).hasMessageThat()
            .isEqualTo("PI_INDEXER_REWARD_AMOUNT_MISSING")

        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-1", "referrer": "cnReferrer", "referral": "cnReferral1", "blockHeight": "1", "amount": "123" } }
            ], "pageInfo": { "hasNextPage": true, "endCursor": "reward-cursor-1" }, "totalCount": 2 } } }
            """
        )
        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-2", "referrer": "cnReferrer", "referral": "cnReferral2", "blockHeight": "2", "amount": "456" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 2 } } }
            """
        )
        assertThat(client.getReferralRewards("cnReferrer")).containsExactly(
            IndexerReferralReward("cnReferral1", "123"),
            IndexerReferralReward("cnReferral2", "456"),
        ).inOrder()
        assertThat(restClient.requests).hasSize(4)
        assertThat(restClient.requests[2].variables.toString())
            .contains("\"referrer\":{\"equalTo\":\"cnReferrer\"}")
        assertThat(restClient.requests[3].variables.toString())
            .contains("\"after\":\"reward-cursor-1\"")
    }

    @Test
    fun `referral rewards reject another returned referrer`() = runTest {
        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-1", "referrer": "cnOther", "referral": "cnReferral", "blockHeight": "1", "amount": "1" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )

        val error = runCatching {
            client.getReferralRewards("cnReferrer")
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_REFERRER_IDENTITY_MISMATCH")
    }

    @Test
    fun `pool apys allow null values while walking bounded cursors`() = runTest {
        restClient.enqueue(
            """
            { "data": { "poolXYKs": { "edges": [
              { "node": { "id": "pool-1", "strategicBonusApy": null } }
            ], "pageInfo": { "hasNextPage": true, "endCursor": "pool-cursor-1" }, "totalCount": 2 } } }
            """
        )
        restClient.enqueue(
            """
            { "data": { "poolXYKs": { "edges": [
              { "node": { "id": "pool-2", "strategicBonusApy": "0.123" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 2 } } }
            """
        )

        assertThat(client.getPoolApys()).containsExactly(
            IndexerPoolApy("pool-1", null),
            IndexerPoolApy("pool-2", "0.123"),
        ).inOrder()
        assertThat(restClient.requests).hasSize(2)
        assertThat(restClient.requests[1].variables.toString())
            .contains("\"after\":\"pool-cursor-1\"")
        assertThat(restClient.requests[0].variables.toString()).doesNotContain("\"filter\"")
    }

    @Test
    fun `pool apys reject negative values`() = runTest {
        restClient.enqueue(
            """
            { "data": { "poolXYKs": { "edges": [
              { "node": { "id": "pool-1", "strategicBonusApy": "-0.1" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )

        val error = runCatching {
            client.getPoolApys()
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_POOL_APY")
    }

    @Test
    fun `graphql errors fail without exposing server supplied values`() = runTest {
        restClient.enqueue(
            """
            {
              "errors": [
                { "message": "bad filter" },
                { "message": "schema rejected request" }
              ]
            }
            """
        )

        val error = runCatching {
            client.getFiat()
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_GRAPHQL_ERROR")
        assertThat(error).hasMessageThat().doesNotContain("bad filter")
    }

    @Test
    fun `missing graphql data fails instead of returning defaults`() = runTest {
        restClient.enqueue("""{ "data": null }""")

        val error = runCatching {
            client.getPoolApys()
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `cursor connections reject missing pagination metadata instead of defaulting empty`() =
        runTest {
            listOf(
                """{ "data": { "assets": { "edges": [], "totalCount": 0 } } }""",
                """{ "data": { "assets": { "edges": [], "pageInfo": { "hasNextPage": false } } } }""",
            ).forEach { response ->
                restClient.enqueue(response)
                val error = runCatching { client.getFiat() }.exceptionOrNull()
                assertThat(error).isInstanceOf(SerializationException::class.java)
            }
        }

    @Test
    fun `non object history data is treated as absent params`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    { "node": { "id": "0xaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "timestamp": 1, "networkFee": "0", "execution": { "success": true }, "data": ["unexpected"], "calls": { "totalCount": 1, "nodes": [ { "data": ["unexpected"] } ] } } }
                  ]
                }
              }
            }
            """
        )

        val item = client.getLastTransactions("cnAccount", 1).single()

        assertThat(item.data).isNull()
        assertThat(item.nestedData).hasSize(1)
        assertThat(item.nestedData?.single()?.data).isEmpty()

        restClient.enqueue(
            """
            {
              "data": {
                "historyElements": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false },
                  "edges": [
                    { "node": { "id": "0xbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "timestamp": 1, "networkFee": "0", "execution": { "success": true }, "calls": { "totalCount": 2, "nodes": [ { "data": {} } ] } } }
                  ]
                }
              }
            }
            """
        )
        // A leftover totalCount from another schema is ignored; every returned call is kept.
        val calls = client.getLastTransactions("cnAccount", 1).single().nestedData
        assertThat(calls).hasSize(1)
    }

    @Test
    fun `health rejects an indexer connected to a different chain`() = runTest {
        restClient.enqueue(healthResponse(chainId = "wrong-chain"))

        val error = runCatching {
            client.requireHealthy(
                expectedChainId = "expected-chain",
                nowEpochSeconds = HEALTH_NOW,
            )
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error).hasMessageThat().contains("PI_INDEXER_CHAIN_MISMATCH")
    }

    @Test
    fun `health accepts a fresh coherent production checkpoint`() = runTest {
        restClient.enqueue(healthResponse())

        val health = client.requireHealthy(nowEpochSeconds = HEALTH_NOW)

        assertThat(health.latestIndexedBlock).isNull()
        assertThat(health.workerLatestIndexedBlock).isEqualTo(HEALTH_BLOCK.toString())
        assertThat(health.workerLatestFinalizedBlock)
            .isEqualTo((HEALTH_BLOCK + 4).toString())
        assertThat(restClient.singleRequest().query)
            .contains("workerLastSuccessfulIndexTimestamp")
        // Asked together, so what is certified and the checkpoint describe one moment.
        assertThat(restClient.singleRequest().query).contains("indexerCapabilities")
        assertThat(restClient.singleRequest().query.substringBefore("indexerCapabilities"))
            .doesNotContain("genesisHash")
        assertThat(restClient.singleRequest().query).doesNotContain("latestIndexedBlockHash")
    }

    @Test
    fun `health rejects stale and incoherent checkpoints`() = runTest {
        restClient.enqueue(healthResponse(indexedAt = HEALTH_NOW - 301))

        val stale = runCatching {
            client.requireHealthy(nowEpochSeconds = HEALTH_NOW)
        }.exceptionOrNull()

        assertThat(stale).hasMessageThat().contains("PI_INDEXER_CHECKPOINT_STALE")

        restClient.enqueue(
            healthResponse(
                workerIndexedBlock = HEALTH_BLOCK - 1,
                workerLag = 4,
            )
        )
        val incoherent = runCatching {
            client.requireHealthy(nowEpochSeconds = HEALTH_NOW)
        }.exceptionOrNull()

        assertThat(incoherent).hasMessageThat().contains("PI_INDEXER_CHECKPOINT_MISMATCH")
    }

    @Test
    fun `health rejects non canonical or oversized checkpoint integers`() = runTest {
        val indexedCheckpoint =
            "\"workerLatestIndexedBlock\": $HEALTH_BLOCK"
        restClient.enqueue(
            healthResponse().replace(
                indexedCheckpoint,
                "\"workerLatestIndexedBlock\": 2.7e7",
            )
        )

        val exponent = runCatching {
            client.requireHealthy(nowEpochSeconds = HEALTH_NOW)
        }.exceptionOrNull()

        assertThat(exponent)
            .hasMessageThat()
            .contains("PI_INDEXER_INTEGER_LEXEME_INVALID")

        restClient.enqueue(
            healthResponse().replace(
                indexedCheckpoint,
                "\"workerLatestIndexedBlock\": 99999999999999999999",
            )
        )
        val oversized = runCatching {
            client.requireHealthy(nowEpochSeconds = HEALTH_NOW)
        }.exceptionOrNull()

        assertThat(oversized)
            .hasMessageThat()
            .contains("PI_INDEXER_WORKER_CHECKPOINT_INVALID")
    }

    @Test
    fun `response block heights cannot exceed attributed PI checkpoint`() = runTest {
        restClient.enqueue(healthResponse())
        val health = client.requireHealthy(nowEpochSeconds = HEALTH_NOW)

        PiResponseCheckpointValidator.requireBounded(
            blockHeights = listOf(null, 0L, HEALTH_BLOCK),
            health = health,
        )
        val error = runCatching {
            PiResponseCheckpointValidator.requireBounded(
                blockHeights = listOf(HEALTH_BLOCK + 1),
                health = health,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_RESPONSE_BLOCK_AFTER_CHECKPOINT")
    }

    @Test
    fun `qualified history rejects a row after its attributed PI checkpoint`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            qualifiedRestClient,
            testJson,
        )
        qualifiedRestClient.enqueue(
            healthResponse(indexedAt = System.currentTimeMillis() / 1_000)
        )
        qualifiedRestClient.enqueue(
            historyResponse(
                address = "cnAccount",
                blockHeight = HEALTH_BLOCK + 1,
            )
        )

        val error = runCatching {
            qualifiedClient.getLastTransactionsQualified(
                address = "cnAccount",
                count = 10,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_RESPONSE_BLOCK_AFTER_CHECKPOINT")
        assertThat(qualifiedRestClient.requests).hasSize(2)
    }

    @Test
    fun `row after attributed checkpoint is rejected before offline cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            historyResponse(
                address = "cnAccount",
                blockHeight = HEALTH_BLOCK + 1,
            )
        )

        val error = runCatching {
            qualifiedClient.getLastTransactionsQualified(
                address = "cnAccount",
                count = 10,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_RESPONSE_BLOCK_AFTER_CHECKPOINT")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `history without canonical block coordinates is rejected before cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            historyResponse(
                address = "cnAccount",
                blockHeight = HEALTH_BLOCK,
                blockHash = null,
            )
        )

        val error = runCatching {
            qualifiedClient.getLastTransactionsQualified(
                address = "cnAccount",
                count = 10,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_HISTORY_CHAIN_COORDINATES_INVALID")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `qualified account history rejects a row for another account before cache write`() =
        runTest {
            val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
            val qualifiedRestClient = CapturingRestClient()
            val qualifiedClient = PolkaswapIndexerClient(
                restClient = qualifiedRestClient,
                json = testJson,
                responseCache = cache,
                nowEpochMillis = { HEALTH_NOW * 1_000 },
                nowMonotonicNanos = { 1_000 },
            )
            qualifiedRestClient.enqueue(healthResponse())
            qualifiedRestClient.enqueue(
                historyResponse(
                    address = "cnDifferentAccount",
                    blockHeight = HEALTH_BLOCK,
                )
            )

            val error = runCatching {
                qualifiedClient.getLastTransactionsQualified(
                    address = "cnAccount",
                    count = 10,
                )
            }.exceptionOrNull()

            assertThat(error).hasMessageThat()
                .isEqualTo("PI_INDEXER_HISTORY_ACCOUNT_MISMATCH")
            assertThat(cache.entries).isEmpty()
        }

    @Test
    fun `qualified transaction lookup rejects a different returned hash`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            qualifiedRestClient,
            testJson,
        )
        qualifiedRestClient.enqueue(
            healthResponse(indexedAt = System.currentTimeMillis() / 1_000)
        )
        qualifiedRestClient.enqueue(
            historyResponse(
                address = "cnAccount",
                blockHeight = HEALTH_BLOCK,
                transactionId = "ab".repeat(32),
            )
        )

        val error = runCatching {
            qualifiedClient.getTransactionQualified("ef".repeat(32))
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_HISTORY_TRANSACTION_MISMATCH")
    }

    @Test
    fun `filtered asset identity is rejected before offline cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            { "data": { "assets": {
              "edges": [
                { "node": { "id": "different-asset", "priceUSD": "1" } }
              ],
              "pageInfo": { "hasNextPage": false },
              "totalCount": 1
            } } }
            """
        )

        val error = runCatching {
            qualifiedClient.getAssetsInfo(listOf("expected-asset"))
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_ASSET_IDENTITY_MISMATCH")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `qualified market lookup rejects another market before cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "market": {
                  "id": "different-market",
                  "marketId": 1,
                  "status": "Open",
                  "updatedAtBlock": $HEALTH_BLOCK
                }
              }
            }
            """
        )

        val error = runCatching {
            qualifiedClient.getMarketQualified("expected-market")
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_IDENTITY_MISMATCH")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `qualified market catalog rejects a mismatched requested status`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            qualifiedRestClient,
            testJson,
        )
        qualifiedRestClient.enqueue(
            healthResponse(indexedAt = System.currentTimeMillis() / 1_000)
        )
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "market-1",
                      "node": {
                        "id": "market-1",
                        "marketId": 1,
                        "status": "Closed",
                        "updatedAtBlock": $HEALTH_BLOCK
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val error = runCatching {
            qualifiedClient.getMarketsQualified(
                status = "Open",
                pageSize = 1,
                maxPages = 1,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_STATUS_MISMATCH")
    }

    @Test
    fun `invalid market quantities are rejected before offline cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "market": {
                  "id": "market-1",
                  "marketId": 1,
                  "status": "Open",
                  "liquidityUSD": "-1",
                  "updatedAtBlock": $HEALTH_BLOCK
                }
              }
            }
            """
        )

        val error = runCatching {
            qualifiedClient.getMarketQualified("market-1")
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_LIQUIDITY")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `invalid dpm enrichment is rejected before offline cache write`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "market": {
                  "id": "market-1",
                  "marketId": 1,
                  "status": "Open",
                  "dpmCollateral": "-1",
                  "updatedAtBlock": $HEALTH_BLOCK
                }
              }
            }
            """
        )

        val error = runCatching {
            qualifiedClient.getMarketQualified("market-1")
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_DPM_STATE")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `polkamarkt rows require checkpoint semantics and consistent aliases before cache write`() =
        runTest {
            val snapshotCache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
            val snapshotRestClient = CapturingRestClient()
            val snapshotClient = PolkaswapIndexerClient(
                restClient = snapshotRestClient,
                json = testJson,
                responseCache = snapshotCache,
                nowEpochMillis = { HEALTH_NOW * 1_000 },
                nowMonotonicNanos = { 1_000 },
            )
            snapshotRestClient.enqueue(healthResponse())
            snapshotRestClient.enqueue(
                """
                {
                  "data": {
                    "marketSnapshots": {
                      "totalCount": 1,
                      "pageInfo": { "hasNextPage": false, "endCursor": null },
                      "edges": [
                        {
                          "cursor": "snapshot-1",
                          "node": {
                            "id": "snapshot-1",
                            "marketId": 7,
                            "timestamp": 100,
                            "type": "DEFAULT"
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )

            val snapshotError = runCatching {
                snapshotClient.getMarketSnapshotsQualified(
                    marketId = 7,
                    pageSize = 1,
                    maxPages = 1,
                )
            }.exceptionOrNull()
            assertThat(snapshotError).hasMessageThat()
                .isEqualTo("PI_INDEXER_INVALID_MARKET_SNAPSHOT_SEMANTICS")
            assertThat(snapshotCache.entries).isEmpty()
            assertThat(snapshotRestClient.requests.last().variables.toString())
                .contains("\"type\":{\"equalTo\":\"DEFAULT\"}")

            val tradeCache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
            val tradeRestClient = CapturingRestClient()
            val tradeClient = PolkaswapIndexerClient(
                restClient = tradeRestClient,
                json = testJson,
                responseCache = tradeCache,
                nowEpochMillis = { HEALTH_NOW * 1_000 },
                nowMonotonicNanos = { 1_000 },
            )
            tradeRestClient.enqueue(healthResponse())
            tradeRestClient.enqueue(
                """
                {
                  "data": {
                    "accountTrades": {
                      "totalCount": 1,
                      "pageInfo": { "hasNextPage": false, "endCursor": null },
                      "edges": [
                        {
                          "cursor": "trade-1",
                          "node": {
                            "id": "trade-1",
                            "account": "cnAccount",
                            "marketId": 7,
                            "shares": "1",
                            "sharesAmount": "2",
                            "blockNumber": $HEALTH_BLOCK,
                            "blockHash": "0x${"cd".repeat(32)}",
                            "extrinsicHash": "0x${"ef".repeat(32)}",
                            "market": {
                              "id": "market-7",
                              "marketId": 7,
                              "status": "Open",
                              "updatedAtBlock": $HEALTH_BLOCK
                            }
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )

            val tradeError = runCatching {
                tradeClient.getAccountTradesQualified(
                    account = "cnAccount",
                    pageSize = 1,
                    maxPages = 1,
                )
            }.exceptionOrNull()
            assertThat(tradeError).hasMessageThat()
                .isEqualTo("PI_INDEXER_INVALID_SHARES")
            assertThat(tradeCache.entries).isEmpty()
        }

    @Test
    fun `polkamarkt trade block hashes are canonical ASCII and nonzero before cache write`() =
        runTest {
            listOf(
                "cd".repeat(32),
                "0x${"00".repeat(32)}",
                "0x${"\u0661".repeat(64)}",
            ).forEach { blockHash ->
                val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
                val rest = CapturingRestClient()
                val qualifiedClient = PolkaswapIndexerClient(
                    restClient = rest,
                    json = testJson,
                    responseCache = cache,
                    nowEpochMillis = { HEALTH_NOW * 1_000 },
                    nowMonotonicNanos = { 1_000 },
                )
                rest.enqueue(healthResponse())
                rest.enqueue(
                    """
                    {
                      "data": {
                        "accountTrades": {
                          "totalCount": 1,
                          "pageInfo": { "hasNextPage": false, "endCursor": null },
                          "edges": [
                            {
                              "cursor": "trade-1",
                              "node": {
                                "id": "trade-1",
                                "account": "cnAccount",
                                "marketId": 7,
                                "blockNumber": $HEALTH_BLOCK,
                                "blockHash": "$blockHash",
                                "extrinsicHash": "0x${"ef".repeat(32)}",
                                "market": {
                                  "id": "market-7",
                                  "marketId": 7,
                                  "status": "Open",
                                  "updatedAtBlock": $HEALTH_BLOCK
                                }
                              }
                            }
                          ]
                        }
                      }
                    }
                    """
                )

                val error = runCatching {
                    qualifiedClient.getAccountTradesQualified(
                        account = "cnAccount",
                        pageSize = 1,
                        maxPages = 1,
                    )
                }.exceptionOrNull()

                assertThat(error).hasMessageThat()
                    .isEqualTo("PI_INDEXER_INVALID_BLOCK_HASH")
                assertThat(cache.entries).isEmpty()
            }
        }

    @Test
    fun `chart values derive only from canonical exact PI decimals`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "market": {
                  "id": "market-1",
                  "marketId": 1,
                  "status": "Open",
                  "probability": 1e-1,
                  "updatedAtBlock": $HEALTH_BLOCK
                }
              }
            }
            """
        )

        val error = runCatching {
            qualifiedClient.getMarketQualified("market-1")
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_CHART_PROBABILITY")
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `chart percentage and unit prices preserve canonical web semantics`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            responseCache = DisabledPiIndexerResponseCache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        qualifiedRestClient.enqueue(healthResponse())
        qualifiedRestClient.enqueue(
            """
            {
              "data": {
                "market": {
                  "id": "market-1",
                  "marketId": 1,
                  "status": "Open",
                  "mechanism": "LMSR",
                  "metadataUri": "ipfs://market-metadata",
                  "resolutionSource": "sora:governance:democracy:referendum:124",
                  "cancellationEvidenceUri": "https://evidence.example/cancel",
                  "probability": "50.66",
                  "priceYes": "0.5066",
                  "priceNo": "0.4934",
                  "virtualDepth": "999999999999999999999999.0001",
                  "dpmCollateral": "200.5",
                  "realYesShares": "101.25",
                  "realNoShares": "99.25",
                  "impliedYesProbabilityBps": 0,
                  "impliedNoProbabilityBps": 0,
                  "updatedAtBlock": $HEALTH_BLOCK
                }
              }
            }
            """
        )

        val market = qualifiedClient.getMarketQualified("market-1").value

        assertThat(market?.chartProbability).isWithin(0.000_000_1).of(0.5066)
        assertThat(market?.chartPriceYes).isWithin(0.000_000_1).of(0.5066)
        assertThat(market?.chartPriceNo).isWithin(0.000_000_1).of(0.4934)
        assertThat(market?.displayYesProbabilityBps).isEqualTo(5_066)
        assertThat(market?.displayNoProbabilityBps).isEqualTo(4_934)
        assertThat(market?.metadataUri).isEqualTo("ipfs://market-metadata")
        assertThat(market?.resolutionSource)
            .isEqualTo("sora:governance:democracy:referendum:124")
        assertThat(market?.cancellationEvidenceUri)
            .isEqualTo("https://evidence.example/cancel")
        assertThat(market?.virtualDepth)
            .isEqualTo("999999999999999999999999.0001")
        assertThat(market?.dpmCollateral).isEqualTo("200.5")
        assertThat(market?.realYesShares).isEqualTo("101.25")
        assertThat(market?.realNoShares).isEqualTo("99.25")
    }

    @Test
    fun `data query requires a fresh identity health preflight`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            qualifiedRestClient,
            testJson,
        )
        qualifiedRestClient.enqueue(
            healthResponse(indexedAt = System.currentTimeMillis() / 1_000)
        )
        qualifiedRestClient.enqueue(emptyHistoryResponse(hasNextPage = false))

        assertThat(
            qualifiedClient.getLastTransactions(
                address = "cnAccount",
                count = 10,
            )
        ).isEmpty()
        assertThat(qualifiedRestClient.requests).hasSize(2)
        assertThat(qualifiedRestClient.requests[0].query).contains("_health")
        assertThat(qualifiedRestClient.requests[1].query).contains("historyElements")
    }

    @Test
    fun `production read is bracketed by one stable indexer checkpoint`() = runTest {
        val qualifiedRestClient = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = qualifiedRestClient,
            json = testJson,
            enforceResponseCheckpointPostflight = true,
        )
        val now = System.currentTimeMillis() / 1_000
        qualifiedRestClient.enqueue(healthResponse(indexedAt = now))
        qualifiedRestClient.enqueue(emptyHistoryResponse(hasNextPage = false))
        qualifiedRestClient.enqueue(healthResponse(indexedAt = now))

        val read = qualifiedClient.getLastTransactionsQualified(
            address = "cnAccount",
            count = 10,
        )

        assertThat(read.fromCache).isFalse()
        assertThat(qualifiedRestClient.requests).hasSize(3)
        assertThat(qualifiedRestClient.requests[0].query).contains("_health")
        assertThat(qualifiedRestClient.requests[1].query).contains("historyElements")
        assertThat(qualifiedRestClient.requests[2].query).contains("_health")
    }

    @Test
    fun `production read follows indexer progress but rejects a checkpoint that goes back`() =
        runTest {
            val qualifiedRestClient = CapturingRestClient()
            val qualifiedClient = PolkaswapIndexerClient(
                restClient = qualifiedRestClient,
                json = testJson,
                enforceResponseCheckpointPostflight = true,
            )
            val now = System.currentTimeMillis() / 1_000
            qualifiedRestClient.enqueue(healthResponse(indexedAt = now))
            qualifiedRestClient.enqueue(historyResponse("cnAccount", blockHeight = HEALTH_BLOCK + 1))
            qualifiedRestClient.enqueue(
                healthResponse(
                    indexedAt = now,
                    workerIndexedBlock = HEALTH_BLOCK + 1,
                )
            )

            // A block indexed while the response was produced is normal progress. The row from
            // that block is accepted because the read is attributed to the later checkpoint.
            val advanced = qualifiedClient.getLastTransactionsQualified(
                address = "cnAccount",
                count = 10,
            )
            assertThat(advanced.value).hasSize(1)
            assertThat(advanced.health.workerLatestIndexedBlock)
                .isEqualTo((HEALTH_BLOCK + 1).toString())

            qualifiedRestClient.enqueue(healthResponse(indexedAt = now))
            qualifiedRestClient.enqueue(emptyHistoryResponse(hasNextPage = false))
            qualifiedRestClient.enqueue(
                healthResponse(
                    indexedAt = now,
                    workerIndexedBlock = HEALTH_BLOCK - 1,
                )
            )

            val error = runCatching {
                qualifiedClient.getLastTransactionsQualified(
                    address = "cnAccount",
                    count = 10,
                )
            }.exceptionOrNull()

            assertThat(error).hasMessageThat()
                .isEqualTo("PI_INDEXER_RESPONSE_CHECKPOINT_CHANGED")
        }

    @Test
    fun `live catalog pages may span successive checkpoints but not a rollback`() = runTest {
        val rest = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = rest,
            json = testJson,
            enforceResponseCheckpointPostflight = true,
        )
        val now = System.currentTimeMillis() / 1_000
        fun poolPage(id: String, hasNext: Boolean) =
            """
            { "data": { "poolXYKs": { "edges": [
              { "cursor": "$id", "node": { "id": "$id", "strategicBonusApy": null } }
            ], "pageInfo": { "hasNextPage": $hasNext, "endCursor": ${if (hasNext) "\"cursor-$id\"" else "null"} }, "totalCount": 2 } } }
            """
        rest.enqueue(healthResponse(indexedAt = now))
        rest.enqueue(poolPage("pool-1", hasNext = true))
        rest.enqueue(healthResponse(indexedAt = now))
        rest.enqueue(healthResponse(indexedAt = now, workerIndexedBlock = HEALTH_BLOCK + 2))
        rest.enqueue(poolPage("pool-2", hasNext = false))
        rest.enqueue(healthResponse(indexedAt = now, workerIndexedBlock = HEALTH_BLOCK + 2))

        assertThat(qualifiedClient.getPoolApys().map { it.id })
            .containsExactly("pool-1", "pool-2").inOrder()

        rest.enqueue(healthResponse(indexedAt = now, workerIndexedBlock = HEALTH_BLOCK + 2))
        rest.enqueue(poolPage("pool-1", hasNext = true))
        rest.enqueue(healthResponse(indexedAt = now, workerIndexedBlock = HEALTH_BLOCK + 2))
        rest.enqueue(healthResponse(indexedAt = now))
        rest.enqueue(poolPage("pool-2", hasNext = false))
        rest.enqueue(healthResponse(indexedAt = now))

        val rollback = runCatching { qualifiedClient.getPoolApys() }.exceptionOrNull()
        assertThat(rollback).hasMessageThat().isEqualTo("PI_INDEXER_PAGE_CHECKPOINT_CHANGED")
    }

    @Test
    fun `mobile config requires secure bounded capabilities`() = runTest {
        restClient.enqueue(
            healthResponse(indexedAt = System.currentTimeMillis() / 1_000)
        )
        restClient.enqueue(
            """
            {
              "data": {
                "mobileConfig": {
                  "blockExplorerUrl": "https://sorametrics.org/sorav2?tab=extrinsics&q={transaction}",
                  "substrateTypesUrl": "https://example.org/types.json",
                  "nodes": [{ "name": "Sora", "address": "wss://mof2.sora.org" }],
                  "nexusAvailable": true,
                  "nexusSendsAvailable": false,
                  "polkamarktVisible": true,
                  "polkamarktMutationsAvailable": false,
                  "tairaDefaultVisible": true
                }
              }
            }
            """
        )

        val config = client.requireMobileConfig()

        assertThat(config.nodes.single().address).isEqualTo("wss://mof2.sora.org")
        assertThat(config.tairaDefaultVisible).isTrue()
        assertThat(config.nexusSendsAvailable).isFalse()
        assertThat(config.typedAccountBalancesAvailable).isFalse()
        assertThat(config.capabilitiesReported).isTrue()
    }

    @Test
    fun `mobile config falls back to the deployed schema and turns capabilities off`() = runTest {
        restClient.enqueue(unknownMobileConfigFieldsResponse(LIVE_REJECTED_FIELDS))
        restClient.enqueue(legacyMobileConfigResponse())
        restClient.enqueue(legacyMobileConfigResponse())

        val first = client.getMobileConfig()
        val second = client.getMobileConfig()

        for (config in listOf(first, second)) {
            assertThat(config.substrateTypesUrl).isEqualTo("https://example.org/types.json")
            assertThat(config.nodes.single().address).isEqualTo("wss://mof2.sora.org")
            assertThat(config.nexusAvailable).isFalse()
            assertThat(config.nexusSendsAvailable).isFalse()
            assertThat(config.polkamarktVisible).isFalse()
            assertThat(config.polkamarktMutationsAvailable).isFalse()
            assertThat(config.tairaDefaultVisible).isFalse()
            assertThat(config.typedAccountBalancesAvailable).isFalse()
            // The older schema does not report the capabilities; these values are placeholders.
            assertThat(config.capabilitiesReported).isFalse()
        }
        assertThat(restClient.requests).hasSize(3)
        assertThat(restClient.requests[0].query).contains("nexusAvailable")
        // The schema choice is remembered for the process: no second rejected request.
        for (request in restClient.requests.drop(1)) {
            LIVE_REJECTED_FIELDS.forEach { field ->
                assertThat(request.query).doesNotContain(field)
            }
            assertThat(request.query).contains("substrateTypesUrl")
        }
        // SORA Card is gone: neither query depends on the indexer still serving its flag.
        restClient.requests.forEach { request ->
            assertThat(request.query).doesNotContain("soracard")
        }
    }

    @Test
    fun `required mobile config accepts the deployed schema after a fresh health check`() =
        runTest {
            restClient.enqueue(healthResponse(indexedAt = System.currentTimeMillis() / 1_000))
            restClient.enqueue(unknownMobileConfigFieldsResponse(listOf("nexusAvailable")))
            restClient.enqueue(legacyMobileConfigResponse())

            val config = client.requireMobileConfig()

            assertThat(config.blockExplorerUrl).contains("{transaction}")
            assertThat(config.nexusAvailable).isFalse()
            assertThat(config.tairaDefaultVisible).isFalse()
        }

    @Test
    fun `mobile config does not hide other schema rejections`() = runTest {
        restClient.enqueue(unknownMobileConfigFieldsResponse(listOf("blockExplorerUrl")))
        val requiredField = runCatching { client.getMobileConfig() }.exceptionOrNull()
        assertThat(requiredField).isInstanceOf(PiIndexerSchemaUnsupportedException::class.java)
        assertThat(requiredField).hasMessageThat().isEqualTo("PI_INDEXER_SCHEMA_UNSUPPORTED")

        restClient.enqueue(
            """
            { "errors": [
              { "message": "Cannot query field \"nexusAvailable\" on type \"MobileConfig\".", "extensions": { "code": "GRAPHQL_VALIDATION_FAILED" } },
              { "message": "Syntax Error: Unexpected Name", "extensions": { "code": "GRAPHQL_PARSE_FAILED" } }
            ] }
            """
        )
        val mixedCodes = runCatching { client.getMobileConfig() }.exceptionOrNull()
        assertThat(mixedCodes).hasMessageThat().isEqualTo("PI_INDEXER_GRAPHQL_ERROR")

        restClient.enqueue(
            """
            { "data": { "mobileConfig": {
                "blockExplorerUrl": "https://sorametrics.org/sorav2?tab=extrinsics&q={transaction}",
                "nodes": [{ "name": "Sora", "address": "wss://mof2.sora.org" }],
                "nexusAvailable": true,
                "nexusSendsAvailable": false,
                "polkamarktVisible": true,
                "polkamarktMutationsAvailable": false,
                "tairaDefaultVisible": true
              } }, "errors": [
              { "message": "Cannot query field \"nexusAvailable\" on type \"MobileConfig\".", "extensions": { "code": "GRAPHQL_VALIDATION_FAILED" } }
            ] }
            """
        )
        val withData = runCatching { client.getMobileConfig() }.exceptionOrNull()
        assertThat(withData).hasMessageThat().isEqualTo("PI_INDEXER_GRAPHQL_ERROR")
        assertThat(restClient.requests).hasSize(3)
        assertThat(restClient.requests.all { it.query.contains("nexusAvailable") }).isTrue()
    }

    @Test
    fun `query plan rejection is reported as an unsupported schema without server text`() =
        runTest {
            // Both the every-role question and the signer-only one are rejected.
            repeat(2) { restClient.enqueue(QUERY_PLAN_REJECTION) }

            val error = runCatching {
                client.getLastTransactions("cnAccount", 10)
            }.exceptionOrNull()

            assertThat(error).isInstanceOf(PiIndexerSchemaUnsupportedException::class.java)
            assertThat(error).hasMessageThat().doesNotContain("storage plan")
            assertThat((error as PiIndexerSchemaUnsupportedException).unknownMobileConfigFields)
                .isEmpty()
            assertThat(PiIndexerOfflineFallbackPolicy.allows(error)).isFalse()
        }

    @Test
    fun `referral rewards use the id order that the deployed indexer serves`() = runTest {
        restClient.enqueue(
            """
            { "data": { "referrerRewards": { "edges": [
              { "node": { "id": "reward-1", "referrer": "cnReferrer", "referral": "cnReferral", "blockHeight": "27973450", "amount": "0" } }
            ], "pageInfo": { "hasNextPage": false }, "totalCount": 1 } } }
            """
        )

        assertThat(client.getReferralRewards("cnReferrer"))
            .containsExactly(IndexerReferralReward("cnReferral", "0"))
        val query = restClient.singleRequest().query
        assertThat(query).contains("orderBy: [ID_ASC]")
        assertThat(query).doesNotContain("TIMESTAMP")
    }

    @Test
    fun `polkamarkt cursor pagination preserves arbitrary precision quantities`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 2,
                  "pageInfo": { "hasNextPage": true, "endCursor": "cursor-1" },
                  "edges": [
                    {
                      "cursor": "market-1",
                      "node": {
                        "id": "market-1",
                        "marketId": 1,
                        "status": "Open",
                        "updatedAtBlock": 1,
                        "collateral": "999999999999999999999999999999999999999999.000000000000000001",
                        "creatorFees": "123456789012345678901234567890"
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 2,
                  "pageInfo": { "hasNextPage": false, "endCursor": "cursor-2" },
                  "edges": [
                    {
                      "cursor": "market-2",
                      "node": {
                        "id": "market-2",
                        "marketId": 2,
                        "status": "Open",
                        "updatedAtBlock": 1
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val result = client.getMarkets(pageSize = 1, maxPages = 2)

        assertThat(result.map { it.id }).containsExactly("market-1", "market-2").inOrder()
        assertThat(result.first().collateral)
            .isEqualTo("999999999999999999999999999999999999999999.000000000000000001")
        assertThat(result.first().creatorFees).isEqualTo("123456789012345678901234567890")
        assertThat(restClient.requests[0].variables.toString()).contains("\"after\":null")
        assertThat(restClient.requests[1].variables.toString()).contains("\"after\":\"cursor-1\"")
    }

    @Test
    fun `polkamarkt quantities reject non canonical exponent notation`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "market-1",
                      "node": {
                        "id": "market-1",
                        "marketId": 1,
                        "status": "Open",
                        "updatedAtBlock": 1,
                        "collateral": "1e18"
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 1)
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error).hasMessageThat().contains("PI_INDEXER_INVALID_COLLATERAL")
    }

    @Test
    fun `polkamarkt cursor pagination rejects repeated pages`() = runTest {
        repeat(2) {
            restClient.enqueue(
                """
                {
                  "data": {
                    "markets": {
                      "totalCount": 3,
                      "pageInfo": { "hasNextPage": true, "endCursor": "same-cursor" },
                      "edges": [
                        {
                          "cursor": "same-market",
                          "node": {
                            "id": "same-market",
                            "marketId": 1,
                            "status": "Open",
                            "updatedAtBlock": 1
                          }
                        }
                      ]
                    }
                  }
                }
                """
            )
        }

        val error = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 3)
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error).hasMessageThat().contains("PI_INDEXER_REPEATED_PAGE")
    }

    @Test
    fun `market snapshots reject ordering reversals across cursor pages`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "marketSnapshots": {
                  "totalCount": 2,
                  "pageInfo": { "hasNextPage": true, "endCursor": "cursor-1" },
                  "edges": [
                    {
                      "cursor": "snapshot-1",
                      "node": {
                        "id": "snapshot-1",
                        "marketId": 7,
                        "timestamp": 100,
                        "blockHeight": 100,
                        "type": "DEFAULT"
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        restClient.enqueue(
            """
            {
              "data": {
                "marketSnapshots": {
                  "totalCount": 2,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "snapshot-2",
                      "node": {
                        "id": "snapshot-2",
                        "marketId": 7,
                        "timestamp": 101,
                        "blockHeight": 101,
                        "type": "DEFAULT"
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getMarketSnapshotsQualified(
                marketId = 7,
                pageSize = 1,
                maxPages = 2,
            )
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_SNAPSHOT_ORDER_INVALID")
    }

    @Test
    fun `polkamarkt cursor pagination rejects server overdelivery`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 2,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "market-1",
                      "node": {
                        "id": "market-1",
                        "marketId": 1,
                        "status": "Open",
                        "updatedAtBlock": 1
                      }
                    },
                    {
                      "cursor": "market-2",
                      "node": {
                        "id": "market-2",
                        "marketId": 2,
                        "status": "Open",
                        "updatedAtBlock": 1
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 1)
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalStateException::class.java)
        assertThat(error).hasMessageThat().contains("PI_INDEXER_INVALID_PAGE")
    }

    @Test
    fun `polkamarkt cursor pagination rejects overlapping item identities`() = runTest {
        restClient.enqueue(
            marketsPage("same-market", hasNextPage = true, endCursor = "cursor-1")
        )
        restClient.enqueue(
            marketsPage(
                id = "same-market",
                hasNextPage = false,
                endCursor = null,
                updatedAtBlock = 2,
            )
        )

        val error = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 2)
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_DUPLICATE_ITEM")

        restClient.enqueue(
            marketsPage(
                id = "different-row-a",
                marketId = 7,
                hasNextPage = true,
                endCursor = "cursor-2",
            )
        )
        restClient.enqueue(
            marketsPage(
                id = "different-row-b",
                marketId = 7,
                hasNextPage = false,
                endCursor = null,
            )
        )

        val duplicateRuntimeMarketError = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 2)
        }.exceptionOrNull()

        assertThat(duplicateRuntimeMarketError).hasMessageThat()
            .isEqualTo("PI_INDEXER_DUPLICATE_RUNTIME_MARKET_ID")
    }

    @Test
    fun `polkamarkt account and market reads reject mismatched returned identities`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "marketSnapshots": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "snapshot-1",
                      "node": {
                        "id": "snapshot-1",
                        "marketId": 8,
                        "timestamp": 100,
                        "blockHeight": 100,
                        "type": "DEFAULT"
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        val snapshotError = runCatching {
            client.getMarketSnapshotsQualified(marketId = 7, pageSize = 1, maxPages = 1)
        }.exceptionOrNull()
        assertThat(snapshotError).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_SNAPSHOT_IDENTITY_MISMATCH")

        restClient.enqueue(
            """
            {
              "data": {
                "accountPositions": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "position-1",
                      "node": {
                        "id": "position-1",
                        "account": "cnOther",
                        "marketId": 7,
                        "market": {
                          "id": "market-7",
                          "marketId": 7,
                          "status": "Open",
                          "updatedAtBlock": 100
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        val positionError = runCatching {
            client.getAccountPositionsQualified(
                account = "cnAccount",
                pageSize = 1,
                maxPages = 1,
            )
        }.exceptionOrNull()
        assertThat(positionError).hasMessageThat()
            .isEqualTo("PI_INDEXER_POSITION_IDENTITY_MISMATCH")

        restClient.enqueue(
            """
            {
              "data": {
                "accountTrades": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "trade-1",
                      "node": {
                        "id": "trade-1",
                        "account": "cnOther",
                        "marketId": 7,
                        "blockNumber": 100,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "extrinsicHash": "0x${"ef".repeat(32)}",
                        "market": {
                          "id": "market-7",
                          "marketId": 7,
                          "status": "Open",
                          "updatedAtBlock": 100
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        val tradeError = runCatching {
            client.getAccountTradesQualified(
                account = "cnAccount",
                pageSize = 1,
                maxPages = 1,
            )
        }.exceptionOrNull()
        assertThat(tradeError).hasMessageThat()
            .isEqualTo("PI_INDEXER_TRADE_IDENTITY_MISMATCH")
    }

    @Test
    fun `polkamarkt market ids preserve full runtime u32 range`() = runTest {
        val maximumMarketId = 4_294_967_295L
        restClient.enqueue(
            """
            {
              "data": {
                "marketSnapshots": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "snapshot-u32-max",
                      "node": {
                        "id": "snapshot-u32-max",
                        "marketId": $maximumMarketId,
                        "timestamp": 100,
                        "blockHeight": 100,
                        "type": "DEFAULT"
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val snapshots = client.getMarketSnapshotsQualified(
            marketId = maximumMarketId,
            pageSize = 1,
            maxPages = 1,
        ).value

        assertThat(snapshots.single().marketId).isEqualTo(maximumMarketId)
        assertThat(restClient.singleRequest().variables.toString())
            .contains("\"marketId\":{\"equalTo\":4294967295}")

        val requestCount = restClient.requests.size
        val overflow = runCatching {
            client.getMarketSnapshotsQualified(
                marketId = maximumMarketId + 1L,
                pageSize = 1,
                maxPages = 1,
            )
        }.exceptionOrNull()

        assertThat(overflow).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_MARKET_ID")
        assertThat(restClient.requests).hasSize(requestCount)
    }

    @Test
    fun `polkamarkt close blocks preserve only the runtime u32 range`() = runTest {
        val maximumRuntimeBlock = 4_294_967_295L
        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "market-u32-close",
                      "node": {
                        "id": "market-u32-close",
                        "marketId": 1,
                        "closeBlock": $maximumRuntimeBlock,
                        "status": "Open",
                        "updatedAtBlock": 1
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val market = client.getMarkets(pageSize = 1, maxPages = 1).single()
        assertThat(market.closeBlock).isEqualTo(maximumRuntimeBlock)

        restClient.enqueue(
            """
            {
              "data": {
                "markets": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "market-overflow-close",
                      "node": {
                        "id": "market-overflow-close",
                        "marketId": 2,
                        "closeBlock": ${maximumRuntimeBlock + 1L},
                        "status": "Open",
                        "updatedAtBlock": 1
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val overflow = runCatching {
            client.getMarkets(pageSize = 1, maxPages = 1)
        }.exceptionOrNull()
        assertThat(overflow).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_MARKET_SEMANTICS")
    }

    @Test
    fun `serializable market rejects cached close block overflow`() {
        val maximumRuntimeBlock = 4_294_967_295L
        val maximum = polkamarktMarket(closeBlock = maximumRuntimeBlock)
        assertThat(maximum.closeBlock).isEqualTo(maximumRuntimeBlock)

        val directOverflow = runCatching {
            polkamarktMarket(closeBlock = maximumRuntimeBlock + 1L)
        }.exceptionOrNull()
        assertThat(directOverflow).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_CLOSE_BLOCK")

        val cachedPayload = testJson.encodeToString(
            PolkamarktMarket.serializer(),
            maximum,
        )
        val cachedMaximum = testJson.decodeFromString(
            PolkamarktMarket.serializer(),
            cachedPayload,
        )
        assertThat(cachedMaximum.closeBlock).isEqualTo(maximumRuntimeBlock)
        val overflowPayload = cachedPayload.replace(
            "\"closeBlock\":$maximumRuntimeBlock",
            "\"closeBlock\":${maximumRuntimeBlock + 1L}",
        )
        assertThat(overflowPayload).isNotEqualTo(cachedPayload)
        val cachedOverflow = runCatching {
            testJson.decodeFromString(
                PolkamarktMarket.serializer(),
                overflowPayload,
            )
        }.exceptionOrNull()
        assertThat(cachedOverflow).isNotNull()
    }

    @Test
    fun `polkamarkt cursor pagination rejects cached and live page mixing`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val onlineRest = CapturingRestClient()
        val online = PolkaswapIndexerClient(
            restClient = onlineRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        onlineRest.enqueue(healthResponse())
        onlineRest.enqueue(marketsPage("market-1", hasNextPage = true, endCursor = "cursor-1"))
        onlineRest.enqueue(
            marketsPage(
                id = "market-2",
                marketId = 2,
                hasNextPage = false,
                endCursor = null,
            )
        )
        online.getMarketsQualified(pageSize = 1, maxPages = 2)

        val mixedRest = CapturingRestClient()
        val mixed = PolkaswapIndexerClient(
            restClient = mixedRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 2_000 },
        )
        mixedRest.enqueue(healthResponse())
        mixedRest.enqueueFailure(UnknownHostException("first page offline"))
        mixedRest.enqueue(
            marketsPage(
                id = "market-2",
                marketId = 2,
                hasNextPage = false,
                endCursor = null,
            )
        )

        val error = runCatching {
            mixed.getMarketsQualified(pageSize = 1, maxPages = 2)
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_PAGE_PROVENANCE_CHANGED")
    }

    @Test
    fun `polkamarkt cursor pagination rejects cached pages from different checkpoints`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val onlineRest = CapturingRestClient()
        val online = PolkaswapIndexerClient(
            restClient = onlineRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        onlineRest.enqueue(healthResponse())
        onlineRest.enqueue(marketsPage("market-1", hasNextPage = true, endCursor = "cursor-1"))
        onlineRest.enqueue(
            marketsPage(
                id = "market-2",
                marketId = 2,
                hasNextPage = false,
                endCursor = null,
            )
        )
        online.getMarketsQualified(pageSize = 1, maxPages = 2)

        val secondPage = cache.entries.entries.single {
            it.value.responseJson.contains("\"id\":\"market-2\"")
        }
        cache.entries[secondPage.key] = secondPage.value.copy(
            qualification = secondPage.value.qualification.copy(
                health = secondPage.value.qualification.health.copy(
                    workerLatestIndexedBlock = (HEALTH_BLOCK + 1).toString(),
                    workerLatestFinalizedBlock = (HEALTH_BLOCK + 5).toString(),
                )
            )
        )

        val offlineRest = CapturingRestClient()
        val offline = PolkaswapIndexerClient(
            restClient = offlineRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 2_000 },
        )
        offlineRest.enqueueFailure(UnknownHostException("offline preflight 1"))
        offlineRest.enqueueFailure(UnknownHostException("offline preflight 2"))

        val error = runCatching {
            offline.getMarketsQualified(pageSize = 1, maxPages = 2)
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_PAGE_CHECKPOINT_CHANGED")
    }

    @Test
    fun `snapshot order failures remain rejected when cursor pages replay from cache`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val onlineRest = CapturingRestClient()
        val online = PolkaswapIndexerClient(
            restClient = onlineRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        onlineRest.enqueue(healthResponse())
        onlineRest.enqueue(
            marketSnapshotsPage(
                id = "snapshot-1",
                timestamp = 100,
                blockHeight = 100,
                hasNextPage = true,
                endCursor = "cursor-1",
            )
        )
        onlineRest.enqueue(
            marketSnapshotsPage(
                id = "snapshot-2",
                timestamp = 101,
                blockHeight = 101,
                hasNextPage = false,
                endCursor = null,
            )
        )

        val liveError = runCatching {
            online.getMarketSnapshotsQualified(
                marketId = 7,
                pageSize = 1,
                maxPages = 2,
            )
        }.exceptionOrNull()

        assertThat(liveError).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_SNAPSHOT_ORDER_INVALID")
        assertThat(cache.entries).hasSize(2)

        val offlineRest = CapturingRestClient()
        val offline = PolkaswapIndexerClient(
            restClient = offlineRest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 2_000 },
        )
        offlineRest.enqueueFailure(UnknownHostException("offline preflight 1"))
        offlineRest.enqueueFailure(UnknownHostException("offline preflight 2"))

        val cachedError = runCatching {
            offline.getMarketSnapshotsQualified(
                marketId = 7,
                pageSize = 1,
                maxPages = 2,
            )
        }.exceptionOrNull()

        assertThat(cachedError).hasMessageThat()
            .isEqualTo("PI_INDEXER_MARKET_SNAPSHOT_ORDER_INVALID")
    }

    @Test
    fun `qualified live read is available from bounded cache after offline preflight`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val onlineRestClient = CapturingRestClient()
        val onlineClient = PolkaswapIndexerClient(
            restClient = onlineRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        onlineRestClient.enqueue(healthResponse(indexedAt = HEALTH_NOW))
        onlineRestClient.enqueue(emptyHistoryResponse(hasNextPage = false))
        onlineRestClient.enqueue(emptyHistoryResponse(hasNextPage = false))

        val live = onlineClient.getLastTransactionsQualified("cnAccount", 10)
        onlineClient.getLastTransactionsQualified("anotherAccount", 10)

        assertThat(live.fromCache).isFalse()
        assertThat(cache.entries).hasSize(2)
        assertThat(
            cache.entries.keys.all { key ->
                key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }
            }
        ).isTrue()

        val offlineRestClient = CapturingRestClient()
        val offlineClient = PolkaswapIndexerClient(
            restClient = offlineRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 2_000 },
        )
        offlineRestClient.enqueueFailure(UnknownHostException("offline"))

        val cached = offlineClient.getLastTransactionsQualified("cnAccount", 10)

        assertThat(cached.fromCache).isTrue()
        assertThat(cached.value).isEmpty()
        assertThat(cached.health.chainId).isEqualTo("sora:mainnet")
        assertThat(offlineRestClient.requests).hasSize(1)
        assertThat(offlineRestClient.requests.single().query).contains("_health")
    }

    @Test
    fun `offline cache keeps live string only quantity admission`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val onlineRestClient = CapturingRestClient()
        val onlineClient = PolkaswapIndexerClient(
            restClient = onlineRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        onlineRestClient.enqueue(healthResponse(indexedAt = HEALTH_NOW))
        onlineRestClient.enqueue(
            """
            {
              "data": {
                "assets": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "node": {
                        "id": "xor",
                        "priceUSD": "1",
                        "liquidity": "2",
                        "priceChangeDay": null
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        assertThat(onlineClient.getAssetsInfo(listOf("xor"))).hasSize(1)
        val (cacheKey, qualifiedEntry) = cache.entries.entries.single()
        val numericQuantity = qualifiedEntry.responseJson.replace(
            Regex("\\\"priceUSD\\\"\\s*:\\s*\\\"1\\\""),
            "\"priceUSD\": 1",
        )
        assertThat(numericQuantity).isNotEqualTo(qualifiedEntry.responseJson)
        cache.entries[cacheKey] = qualifiedEntry.copy(responseJson = numericQuantity)

        val offlineRestClient = CapturingRestClient()
        val offlineClient = PolkaswapIndexerClient(
            restClient = offlineRestClient,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 2_000 },
        )
        offlineRestClient.enqueueFailure(UnknownHostException("offline"))

        val error = runCatching {
            offlineClient.getAssetsInfo(listOf("xor"))
        }.exceptionOrNull()

        assertThat(error).isInstanceOf(UnknownHostException::class.java)
        assertThat(cache.entries).isEmpty()
    }

    @Test
    fun `graphql and decoding failures never fall back to a cached response`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val rest = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = rest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        rest.enqueue(healthResponse(indexedAt = HEALTH_NOW))
        rest.enqueue(emptyHistoryResponse(hasNextPage = false))
        qualifiedClient.getLastTransactions("cnAccount", 10)
        assertThat(cache.entries).hasSize(1)

        rest.enqueue("""{ "errors": [{ "message": "schema mismatch" }] }""")
        val graphQlError = runCatching {
            qualifiedClient.getLastTransactions("cnAccount", 10)
        }.exceptionOrNull()

        assertThat(graphQlError).hasMessageThat().isEqualTo("PI_INDEXER_GRAPHQL_ERROR")

        rest.enqueue("""{ "data": { "historyElements": """)
        val decodingError = runCatching {
            qualifiedClient.getLastTransactions("cnAccount", 10)
        }.exceptionOrNull()

        assertThat(decodingError).isNotNull()
        assertThat(decodingError).isNotInstanceOf(UnknownHostException::class.java)
    }

    @Test
    fun `mobile config is live only and cancellation is never hidden`() = runTest {
        val cache = InMemoryResponseCache { HEALTH_NOW * 1_000 }
        val rest = CapturingRestClient()
        val qualifiedClient = PolkaswapIndexerClient(
            restClient = rest,
            json = testJson,
            responseCache = cache,
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        rest.enqueue(healthResponse(indexedAt = HEALTH_NOW))
        rest.enqueue(mobileConfigResponse())

        qualifiedClient.requireMobileConfig()

        assertThat(cache.entries).isEmpty()

        rest.enqueueFailure(UnknownHostException("offline config"))
        val offlineConfig = runCatching {
            qualifiedClient.getMobileConfig()
        }.exceptionOrNull()

        assertThat(offlineConfig).isInstanceOf(UnknownHostException::class.java)

        rest.enqueueFailure(CancellationException("cancelled"))
        val cancellation = runCatching {
            qualifiedClient.getLastTransactions("cnAccount", 10)
        }.exceptionOrNull()

        assertThat(cancellation).isInstanceOf(CancellationException::class.java)
        assertThat(cache.entries).isEmpty()
    }

    private fun emptyHistoryResponse(hasNextPage: Boolean) =
        """
        {
          "data": {
            "historyElements": {
              "totalCount": 0,
              "pageInfo": { "hasNextPage": $hasNextPage },
              "edges": []
            }
          }
        }
        """

    /** One page of the unqualified test client: a single row signed by cnAccount. */
    private fun signedHistoryPage(
        transactionByte: String,
        hasNextPage: Boolean = false,
        endCursor: String? = null,
        totalCount: Int = 1,
    ) =
        """
        {
          "data": {
            "historyElements": {
              "totalCount": $totalCount,
              "pageInfo": {
                "hasNextPage": $hasNextPage,
                "endCursor": ${endCursor?.let { "\"$it\"" } ?: "null"}
              },
              "edges": [
                {
                  "node": {
                    "id": "${transactionByte.repeat(32)}",
                    "timestamp": 1,
                    "blockHash": "0x${"cd".repeat(32)}",
                    "blockHeight": 1,
                    "address": "cnAccount",
                    "networkFee": "0",
                    "execution": { "success": true }
                  }
                }
              ]
            }
          }
        }
        """

    private fun historyResponse(
        address: String,
        blockHeight: Long = HEALTH_BLOCK,
        transactionId: String = "ab".repeat(32),
        blockHash: String? = "0x${"cd".repeat(32)}",
        dataTo: String? = null,
    ) =
        """
        {
          "data": {
            "historyElements": {
              "totalCount": 1,
              "pageInfo": { "hasNextPage": false },
              "edges": [
                {
                  "node": {
                    "id": "$transactionId",
                    "timestamp": 1,
                    "blockHash": ${blockHash?.let { "\"$it\"" } ?: "null"},
                    "blockHeight": $blockHeight,
                    "address": "$address",
                    ${dataTo?.let { "\"dataTo\": \"$it\"," }.orEmpty()}
                    "networkFee": "0",
                    "execution": { "success": true }
                  }
                }
              ]
            }
          }
        }
        """

    private fun marketsPage(
        id: String,
        marketId: Long = 1,
        hasNextPage: Boolean,
        endCursor: String?,
        updatedAtBlock: Long = 1,
    ) =
        """
        {
          "data": {
            "markets": {
              "totalCount": 2,
              "pageInfo": {
                "hasNextPage": $hasNextPage,
                "endCursor": ${endCursor?.let { "\"$it\"" } ?: "null"}
              },
              "edges": [
                {
                  "cursor": "$id",
                  "node": {
                    "id": "$id",
                    "marketId": $marketId,
                    "status": "Open",
                    "updatedAtBlock": $updatedAtBlock
                  }
                }
              ]
            }
          }
        }
        """

    private fun marketSnapshotsPage(
        id: String,
        timestamp: Long,
        blockHeight: Long,
        hasNextPage: Boolean,
        endCursor: String?,
    ) =
        """
        {
          "data": {
            "marketSnapshots": {
              "totalCount": 2,
              "pageInfo": {
                "hasNextPage": $hasNextPage,
                "endCursor": ${endCursor?.let { "\"$it\"" } ?: "null"}
              },
              "edges": [
                {
                  "cursor": "$id",
                  "node": {
                    "id": "$id",
                    "marketId": 7,
                    "timestamp": $timestamp,
                    "blockHeight": $blockHeight,
                    "type": "DEFAULT"
                  }
                }
              ]
            }
          }
        }
        """

    private fun unknownMobileConfigFieldsResponse(fields: List<String>) =
        fields.joinToString(
            prefix = """{ "errors": [""",
            postfix = "] }",
        ) { field ->
            """{ "message": "Cannot query field \"$field\" on type \"MobileConfig\".", "locations": [{ "line": 1, "column": 2 }], "extensions": { "code": "GRAPHQL_VALIDATION_FAILED" } }"""
        }

    private fun legacyMobileConfigResponse() =
        """
        {
          "data": {
            "mobileConfig": {
              "blockExplorerUrl": "https://sorametrics.org/sorav2?tab=extrinsics&q={transaction}",
              "substrateTypesUrl": "https://example.org/types.json",
              "nodes": [{ "name": "Sora", "address": "wss://mof2.sora.org" }]
            }
          }
        }
        """

    private fun mobileConfigResponse() =
        """
        {
          "data": {
            "mobileConfig": {
              "blockExplorerUrl": "https://sorametrics.org/sorav2?tab=extrinsics&q={transaction}",
              "substrateTypesUrl": "https://example.org/types.json",
              "nodes": [{ "name": "Sora", "address": "wss://mof2.sora.org" }],
              "nexusAvailable": true,
              "nexusSendsAvailable": false,
              "polkamarktVisible": true,
              "polkamarktMutationsAvailable": false,
              "tairaDefaultVisible": true
            }
          }
        }
        """

    private fun healthResponse(
        chainId: String = "sora:mainnet",
        indexedAt: Long = HEALTH_NOW,
        workerIndexedBlock: Long = HEALTH_BLOCK,
        workerLag: Long = HEALTH_BLOCK + 4 - workerIndexedBlock,
        ok: Boolean = true,
        capabilities: String? = null,
        workerReady: Boolean = true,
    ) =
        """
        {
          "data": {
            ${capabilities?.let { "\"indexerCapabilities\": $it," }.orEmpty()}
            "_health": {
              "ok": $ok,
              "repositoryReady": true,
              "service": "polkaswap-indexer",
              "serviceId": "pi.soramitsu.io",
              "schemaVersion": 1,
              "ecosystem": "sora2",
              "chainId": "$chainId",
              "network": "mainnet",
              "publicBaseUrl": "https://pi.soramitsu.io/graphql",
              "readOnly": true,
              "workerAvailable": true,
              "workerReady": $workerReady,
              "workerReadinessReason": null,
              "workerLifecycle": "running",
              "workerStartupComplete": true,
              "workerLatestFinalizedBlock": ${HEALTH_BLOCK + 4},
              "workerLatestIndexedBlock": $workerIndexedBlock,
              "workerLag": $workerLag,
              "workerLastSuccessfulIndexTimestamp": $indexedAt,
              "workerLastError": null,
              "workerLastErrorTimestamp": null
            }
          }
        }
        """

    private data class CapturedGraphQlRequest(
        val url: String,
        val contentType: RestClient.ContentType,
        val query: String,
        val variables: JsonObject,
    )

    private class CapturingRestClient : RestClient() {
        val requests = mutableListOf<CapturedGraphQlRequest>()
        private val responses = ArrayDeque<Any>()

        fun enqueue(response: String) {
            responses.addLast(response.trimIndent())
        }

        fun enqueueFailure(error: Throwable) {
            responses.addLast(error)
        }

        fun singleRequest(): CapturedGraphQlRequest = requests.single()

        override suspend fun <T> post(request: AbstractRestServerRequest.WithBody<T>): T {
            requests += CapturedGraphQlRequest(
                url = request.url,
                contentType = request.requestContentType,
                query = request.body.readField("query") as String,
                variables = request.body.readField("variables") as JsonObject,
            )

            val response = if (responses.isEmpty()) {
                error("No queued response for ${request.body.readField("query")}")
            } else {
                responses.removeFirst()
            }

            if (response is Throwable) throw response
            return testJson.decodeFromString(
                request.responseDeserializer,
                response as String,
            )
        }

        override suspend fun postAsString(request: AbstractRestServerRequest.WithBody<String>): String =
            error("postAsString is not used by PolkaswapIndexerClient")

        override suspend fun <T> get(request: AbstractRestServerRequest<T>): T =
            error("get is not used by PolkaswapIndexerClient")

        override suspend fun getAsString(request: AbstractRestServerRequest<String>): String =
            error("getAsString is not used by PolkaswapIndexerClient")
    }

    private fun polkamarktMarket(closeBlock: Long) = PolkamarktMarket(
        id = "market-cache",
        marketId = 1L,
        title = null,
        category = null,
        tags = null,
        description = null,
        rulesUri = null,
        resolutionSource = null,
        closeBlock = closeBlock,
        status = "Open",
        mechanism = null,
        creator = null,
        collateralAsset = null,
        creatorFees = null,
        liquidityUsd = null,
        volumeUsd = null,
        chartProbability = null,
        chartPriceYes = null,
        chartPriceNo = null,
        virtualDepth = null,
        dpmCollateral = null,
        realYesShares = null,
        realNoShares = null,
        marginalYesPriceBps = null,
        marginalNoPriceBps = null,
        impliedYesProbabilityBps = null,
        impliedNoProbabilityBps = null,
        collateral = null,
        yesShares = null,
        noShares = null,
        resolutionOutcome = null,
        resolutionEvidenceUri = null,
        governanceUrl = null,
        updatedAtBlock = 1L,
        timestamp = null,
    )

    private class InMemoryResponseCache(
        private val nowEpochMillis: () -> Long,
    ) : PiIndexerResponseCache {
        val entries = mutableMapOf<String, PiIndexerCacheEntry>()

        override suspend fun load(
            key: String,
            maximumAgeMillis: Long,
        ): PiIndexerCacheEntry? = entries[key]?.takeIf {
            val age = nowEpochMillis() - it.savedAtEpochMillis
            age in 0L..maximumAgeMillis
        }

        override suspend fun store(
            key: String,
            entry: PiIndexerCacheEntry,
        ) {
            entries[key] = entry
        }

        override suspend fun remove(key: String) {
            entries.remove(key)
        }
    }

    private fun qualifiedHistoryClient(rest: CapturingRestClient = restClient) = PolkaswapIndexerClient(
        restClient = rest, json = testJson,
        responseCache = InMemoryResponseCache { HEALTH_NOW * 1_000 },
        nowEpochMillis = { HEALTH_NOW * 1_000 }, nowMonotonicNanos = { 1_000L },
    )

    private fun boundedHistoryPage(vararg bytes: String, total: Int = bytes.size, more: Boolean = false,
                                   cursor: String? = null, owner: String = "cnAccount", role: String = "address") =
        """{"data":{"historyElements":{"totalCount":$total,"pageInfo":{"hasNextPage":$more,"endCursor":${cursor?.let { "\"$it\"" } ?: "null"}},"edges":[${
            bytes.joinToString(",") { byte ->
                """{"node":{"id":"0x${byte.repeat(32)}","timestamp":1,"blockHash":"0x${"cd".repeat(32)}","blockHeight":10,"$role":"$owner","networkFee":"0","execution":{"success":true}}}"""
            }
        }]}}}"""

    @Test fun `qualified numbered page beyond the end returns an explicit empty terminal page`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse()); restClient.enqueue(boundedHistoryPage("ab"))
        val read = checked.getTransactionHistoryQualified("cnAccount", 3, 1)
        assertThat(read.value.items).isEmpty(); assertThat(read.value.endReached).isTrue()
        assertThat(read.value.totalCount).isEqualTo(1); assertThat(read.value.endCursor).isNull(); assertThat(read.fromCache).isFalse()
        assertThat(restClient.requests.count { it.query.contains("historyElements") }).isEqualTo(1)
    }
    @Test fun `qualified numbered pages reuse their decided account role filter`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse()); restClient.enqueue(QUERY_PLAN_REJECTION)
        restClient.enqueue(boundedHistoryPage("ab", total = 2, more = true, cursor = "next"))
        checked.getTransactionHistoryQualified("cnAccount", 1, 1)
        restClient.enqueue(boundedHistoryPage("ab", total = 2, more = true, cursor = "next")); restClient.enqueue(boundedHistoryPage("ef", total = 2))
        val second = checked.getTransactionHistoryQualified("cnAccount", 2, 1)
        assertThat(second.value.items.single().id).isEqualTo("0x${"ef".repeat(32)}")
        restClient.requests.takeLast(2).forEach {
            assertThat(it.variables.toString()).contains("\"filter\":{\"address\":{\"equalTo\":\"cnAccount\"}}")
            assertThat(it.variables.toString()).doesNotContain("dataTo")
        }
    }
    @Test fun `qualified numbered history rejects duplicate transactions across its cursor walk`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse())
        restClient.enqueue(boundedHistoryPage("ab", total = 2, more = true, cursor = "next")); restClient.enqueue(boundedHistoryPage("ab", total = 2))
        val error = runCatching { checked.getTransactionHistoryQualified("cnAccount", 2, 1) }.exceptionOrNull()
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_DUPLICATE_TRANSACTION")
    }
    @Test fun `qualified numbered history rejects a cursor loop before publishing requested page`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse())
        restClient.enqueue(boundedHistoryPage("ab", total = 3, more = true, cursor = "next")); restClient.enqueue(boundedHistoryPage("ef", total = 3, more = true, cursor = "next"))
        val error = runCatching { checked.getTransactionHistoryQualified("cnAccount", 2, 1) }.exceptionOrNull()
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_REPEATED_PAGE")
    }
    @Test fun `qualified history accepts the requested account as sender or recipient`() = runTest {
        for (role in listOf("address", "dataFrom", "dataTo")) {
            val rest = CapturingRestClient(); val checked = qualifiedHistoryClient(rest)
            rest.enqueue(healthResponse()); rest.enqueue(boundedHistoryPage("ab", role = role))
            assertThat(checked.getLastTransactionsQualified("cnAccount", 1).value.single().id).isEqualTo("0x${"ab".repeat(32)}")
        }
    }
    @Test fun `qualified transaction lookup preserves an exact missing hash as empty`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse()); restClient.enqueue(boundedHistoryPage())
        assertThat(checked.getTransactionQualified("ab".repeat(32)).value).isEmpty()
        assertThat(restClient.requests.last().variables.toString()).contains("0x${"ab".repeat(32)}")
    }
    @Test fun `asset request rejects duplicate identifiers before transport`() = runTest {
        val checked = qualifiedHistoryClient()
        val error = runCatching { checked.getAssetsInfo(listOf("asset", "asset")) }.exceptionOrNull()
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_DUPLICATE_ASSET"); assertThat(restClient.requests).isEmpty()
    }
    @Test fun `qualified asset response cannot substitute an unrequested token`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse())
        restClient.enqueue("""{"data":{"assets":{"totalCount":1,"pageInfo":{"hasNextPage":false},"edges":[{"node":{"id":"wrong","priceUSD":"1"}}]}}}""")
        val error = runCatching { checked.getAssetsInfo(listOf("expected")) }.exceptionOrNull()
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_ASSET_IDENTITY_MISMATCH")
    }
    @Test fun `qualified referral rewards retain exact amount and checkpoint bound`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse())
        restClient.enqueue("""{"data":{"referrerRewards":{"totalCount":1,"pageInfo":{"hasNextPage":false},"edges":[{"node":{"id":"reward-1","referrer":"cnAccount","referral":"cnFriend","amount":"123456789012345678901234567890","blockHeight":"10"}}]}}}""")
        val reward = checked.getReferralRewards("cnAccount").single()
        assertThat(reward.referral).isEqualTo("cnFriend"); assertThat(reward.amount).isEqualTo("123456789012345678901234567890")
    }
    @Test fun `qualified referral rewards reject missing checkpoint height`() = runTest {
        val checked = qualifiedHistoryClient(); restClient.enqueue(healthResponse())
        restClient.enqueue("""{"data":{"referrerRewards":{"totalCount":1,"pageInfo":{"hasNextPage":false},"edges":[{"node":{"id":"reward-1","referrer":"cnAccount","referral":"cnFriend","amount":"1"}}]}}}""")
        val error = runCatching { checked.getReferralRewards("cnAccount") }.exceptionOrNull()
        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_REWARD_BLOCK_HEIGHT_MISSING")
    }



    private fun singleMarketResponse(fields: String) =
        """{"data":{"market":{"id":"7","marketId":7,"status":"Open","updatedAtBlock":10,$fields}}}"""

    @Test fun `market percentage fallback rounds exact decimals and derives opposite probability`() = runTest {
        for ((raw, expected) in listOf("0" to 0, "33.335" to 3334, "100" to 10000)) {
            restClient.enqueue(singleMarketResponse("\"probability\":\"$raw\""))
            val market = client.getMarket("7")!!
            assertThat(market.displayYesProbabilityBps).isEqualTo(expected)
            assertThat(market.displayNoProbabilityBps).isEqualTo(10000 - expected)
            assertThat(market.chartProbability!!).isWithin(1e-12).of(raw.toDouble() / 100)
        }
    }
    @Test fun `market price fallback respects both sides and dynamic parimutuel exact probabilities`() = runTest {
        for (mechanism in listOf("Dynamic Parimutuel", "")) {
            restClient.enqueue(singleMarketResponse(""""mechanism":"$mechanism","priceYes":"0.2","priceNo":"0.8","impliedYesProbabilityBps":3333,"impliedNoProbabilityBps":6667"""))
            val market = client.getMarket("7")!!
            assertThat(market.displayYesProbabilityBps).isEqualTo(3333)
            assertThat(market.displayNoProbabilityBps).isEqualTo(6667)
            assertThat(market.chartPriceYes).isEqualTo(0.2)
            assertThat(market.chartPriceNo).isEqualTo(0.8)
        }
        restClient.enqueue(singleMarketResponse(""""mechanism":"Legacy","priceNo":"0.71235""""))
        val market = client.getMarket("7")!!
        assertThat(market.displayNoProbabilityBps).isEqualTo(7124)
        assertThat(market.displayYesProbabilityBps).isEqualTo(2876)
    }
    @Test fun `market rejects numeric negative and out of range probability wire fields`() = runTest {
        for ((field, raw) in listOf("probability" to "50", "probability" to "\"-1\"", "probability" to "\"101\"",
            "priceYes" to "0.5", "priceYes" to "\"-0.1\"", "priceYes" to "\"1.01\"",
            "priceNo" to "0.5", "priceNo" to "\"-0.1\"", "priceNo" to "\"1.01\"")) {
            restClient.enqueue(singleMarketResponse("\"$field\":$raw"))
            assertThat(runCatching { client.getMarket("7") }.exceptionOrNull()).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_CHART_PROBABILITY")
        }
    }
    @Test fun `market rejects out of range exact basis points on every probability axis`() = runTest {
        for (field in listOf("marginalYesPriceBps", "marginalNoPriceBps", "impliedYesProbabilityBps", "impliedNoProbabilityBps")) {
            for (raw in listOf(-1, 10001)) {
                restClient.enqueue(singleMarketResponse("\"$field\":$raw"))
                assertThat(runCatching { client.getMarket("7") }.exceptionOrNull()).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_BASIS_POINTS")
            }
        }
    }
    @Test fun `market pagination requires stable totals complete final pages and bounded traversal`() = runTest {
        val cases = listOf(
            listOf(marketsPage("a", hasNextPage = false, endCursor = null)) to "PI_INDEXER_INVALID_PAGE",
            listOf(marketsPage("a", hasNextPage = true, endCursor = "next"), marketsPage("b", marketId = 2, hasNextPage = false, endCursor = null).replace("\"totalCount\": 2", "\"totalCount\": 3")) to "PI_INDEXER_INVALID_PAGE",
            listOf(marketsPage("a", hasNextPage = true, endCursor = "next"), marketsPage("b", marketId = 2, hasNextPage = true, endCursor = "next")) to "PI_INDEXER_REPEATED_PAGE",
            listOf(marketsPage("a", hasNextPage = true, endCursor = "next")) to "PI_INDEXER_PAGE_LIMIT_EXCEEDED"
        )
        for ((pages, code) in cases) {
            val rest = CapturingRestClient(); val subject = PolkaswapIndexerClient(rest, testJson, disableChainIdentityPreflightForTests = Unit)
            pages.forEach(rest::enqueue)
            assertThat(runCatching { subject.getMarkets(pageSize = 1, maxPages = pages.size) }.exceptionOrNull()).hasMessageThat().isEqualTo(code)
        }
    }

    private companion object {
        const val HEALTH_NOW = 1_800_000_000L
        const val HEALTH_BLOCK = 26_000_001L

        val HOURS = listOf(PiStatsWindow(3_600, 80_000))
        val CAPABILITY_FIELDS = listOf(
            "schemaVersion", "genesisHash", "mode", "policyHash", "statsReady", "coreViewsReady",
            "historyReady",
        )

        /** The account history question that also lists received transfers. */
        const val EVERY_ROLE_FILTER =
            "\"filter\":{\"or\":[{\"address\":{\"equalTo\":\"cnAccount\"}}," +
                "{\"dataFrom\":{\"equalTo\":\"cnAccount\"}}," +
                "{\"dataTo\":{\"equalTo\":\"cnAccount\"}}]}"

        /** What the indexer deployed in October 2026 answers to that question. */
        const val QUERY_PLAN_REJECTION = """
            { "errors": [ {
              "message": "historyElements filter/orderBy combination is not backed by a bounded public storage plan",
              "extensions": { "code": "BAD_USER_INPUT" }
            } ], "data": null }
        """
        val LIVE_REJECTED_FIELDS = listOf(
            "nexusAvailable",
            "nexusSendsAvailable",
            "polkamarktVisible",
            "polkamarktMutationsAvailable",
            "tairaDefaultVisible",
        )

        val testJson = Json {
            isLenient = true
            ignoreUnknownKeys = true
        }

        fun Any.readField(name: String): Any? {
            val field = javaClass.getDeclaredField(name)
            field.isAccessible = true
            return field.get(this)
        }
    }

    @Test
    fun `polkamarkt signal quantity strings preserve exact decimals`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "polkamarktSignals": {
                  "totalVolumeUsd": "123456789012345678901234567890.123456789012345678",
                  "activeMarkets": 12,
                  "activeAccounts": 34,
                  "liquidityUsd": "999999999999999999999999.000000000000000001",
                  "liquiditySeries": [
                    {
                      "label": "now",
                      "value": "777777777777777777777.000000000000000007"
                    }
                  ],
                  "answerBreakdown": [
                    {
                      "answer": "yes",
                      "volumeUsd": "555555555555555555555.000000000000000005",
                      "markets": 9
                    }
                  ],
                  "accuracySummary": {
                    "accuracyPercent": 99.125
                  }
                }
              }
            }
            """
        )

        val result = client.getPolkamarktSignalsQualified().value

        assertThat(result.totalVolumeUsd)
            .isEqualTo("123456789012345678901234567890.123456789012345678")
        assertThat(result.liquidityUsd)
            .isEqualTo("999999999999999999999999.000000000000000001")
        assertThat(result.liquiditySeries.single().value)
            .isEqualTo("777777777777777777777.000000000000000007")
        assertThat(result.answerBreakdown.single().volumeUsd)
            .isEqualTo("555555555555555555555.000000000000000005")
        assertThat(result.accuracyPercent)
            .isEqualTo("99.125")
    }

    @Test
    fun `polkamarkt signal quantities reject numeric json tokens`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "polkamarktSignals": {
                  "totalVolumeUsd": 1.25,
                  "activeMarkets": 1,
                  "activeAccounts": 1,
                  "liquidityUsd": "1",
                  "liquiditySeries": [],
                  "answerBreakdown": []
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getPolkamarktSignalsQualified().value
        }.exceptionOrNull()

        assertThat(error).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_TOTAL_VOLUME")
    }

    @Test
    fun `polkamarkt signals reject negative counts and duplicate labels`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "polkamarktSignals": {
                  "totalVolumeUsd": "1",
                  "activeMarkets": -1,
                  "activeAccounts": 1,
                  "liquidityUsd": "1",
                  "liquiditySeries": [
                    { "label": "same", "value": "1" },
                    { "label": "same", "value": "2" }
                  ],
                  "answerBreakdown": []
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getPolkamarktSignalsQualified().value
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_SIGNALS")
    }

    @Test
    fun `polkamarkt signals reject negative volume quantities`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "polkamarktSignals": {
                  "totalVolumeUsd": "-1",
                  "activeMarkets": 1,
                  "activeAccounts": 1,
                  "liquidityUsd": "1",
                  "liquiditySeries": [],
                  "answerBreakdown": []
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getPolkamarktSignalsQualified().value
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_TOTAL_VOLUME")
    }

    @Test
    fun `polkamarkt signals reject out of range accuracy`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "polkamarktSignals": {
                  "totalVolumeUsd": "1",
                  "activeMarkets": 1,
                  "activeAccounts": 1,
                  "liquidityUsd": "1",
                  "liquiditySeries": [],
                  "answerBreakdown": [],
                  "accuracySummary": { "accuracyPercent": 100.1 }
                }
              }
            }
            """
        )

        val error = runCatching {
            client.getPolkamarktSignalsQualified().value
        }.exceptionOrNull()

        assertThat(error).hasMessageThat().isEqualTo("PI_INDEXER_INVALID_ACCURACY")
    }

    @Test
    fun `polkamarkt batch trade history preserves every claimed market`() = runTest {
        restClient.enqueue(
            """
            {
              "data": {
                "accountTrades": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "batch-claim",
                      "node": {
                        "id": "batch-claim",
                        "account": "cnAccount",
                        "marketId": 7,
                        "marketIds": [7, 8],
                        "side": "claim",
                        "blockNumber": $HEALTH_BLOCK,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "extrinsicHash": "0x${"ef".repeat(32)}",
                        "market": {
                          "id": "market-7",
                          "marketId": 7,
                          "status": "Resolved",
                          "updatedAtBlock": $HEALTH_BLOCK
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val trade = client.getAccountTradesQualified(
            account = "cnAccount",
            pageSize = 1,
            maxPages = 1,
        ).value.single()
        assertThat(trade.marketId).isEqualTo(7L)
        assertThat(trade.marketIds).containsExactly(7L, 8L).inOrder()

        restClient.enqueue(
            """
            {
              "data": {
                "accountTrades": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "legacy-cached-trade",
                      "node": {
                        "id": "legacy-cached-trade",
                        "account": "cnAccount",
                        "marketId": 7,
                        "side": "claim",
                        "blockNumber": $HEALTH_BLOCK,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "extrinsicHash": "0x${"ef".repeat(32)}",
                        "market": {
                          "id": "market-7",
                          "marketId": 7,
                          "status": "Resolved",
                          "updatedAtBlock": $HEALTH_BLOCK
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )
        val legacyCachedTrade = client.getAccountTradesQualified(
            account = "cnAccount",
            pageSize = 1,
            maxPages = 1,
        ).value.single()
        assertThat(legacyCachedTrade.marketIds).isEmpty()

        val invalidRest = CapturingRestClient()
        val invalidClient = PolkaswapIndexerClient(
            restClient = invalidRest,
            json = testJson,
            responseCache = InMemoryResponseCache { HEALTH_NOW * 1_000 },
            nowEpochMillis = { HEALTH_NOW * 1_000 },
            nowMonotonicNanos = { 1_000 },
        )
        invalidRest.enqueue(healthResponse())
        invalidRest.enqueue(
            """
            {
              "data": {
                "accountTrades": {
                  "totalCount": 1,
                  "pageInfo": { "hasNextPage": false, "endCursor": null },
                  "edges": [
                    {
                      "cursor": "invalid-batch-claim",
                      "node": {
                        "id": "invalid-batch-claim",
                        "account": "cnAccount",
                        "marketId": 7,
                        "marketIds": [8, 7],
                        "side": "claim",
                        "blockNumber": $HEALTH_BLOCK,
                        "blockHash": "0x${"cd".repeat(32)}",
                        "extrinsicHash": "0x${"ef".repeat(32)}",
                        "market": {
                          "id": "market-7",
                          "marketId": 7,
                          "status": "Resolved",
                          "updatedAtBlock": $HEALTH_BLOCK
                        }
                      }
                    }
                  ]
                }
              }
            }
            """
        )

        val invalid = runCatching {
            invalidClient.getAccountTradesQualified(
                account = "cnAccount",
                pageSize = 1,
                maxPages = 1,
            ).value
        }.exceptionOrNull()
        assertThat(invalid).hasMessageThat()
            .isEqualTo("PI_INDEXER_INVALID_TRADE_SEMANTICS")
    }
}
