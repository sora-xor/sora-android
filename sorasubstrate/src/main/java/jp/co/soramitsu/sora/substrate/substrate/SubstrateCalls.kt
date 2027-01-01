/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2020, 2021, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/

package jp.co.soramitsu.sora.substrate.substrate

import io.emeraldpay.polkaj.scale.ScaleCodecReader
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import jp.co.soramitsu.androidfoundation.format.removeHexPrefix
import jp.co.soramitsu.androidfoundation.format.safeCast
import jp.co.soramitsu.common.data.network.dto.FinalizedRuntimeValue
import jp.co.soramitsu.common.data.network.dto.PolkamarktAuthoritativeMarketDto
import jp.co.soramitsu.common.data.network.dto.PolkamarktBuyQuoteDto
import jp.co.soramitsu.common.data.network.dto.PolkamarktClaimableDto
import jp.co.soramitsu.common.data.network.dto.PolkamarktMarketId
import jp.co.soramitsu.common.data.network.dto.PolkamarktMarketStateDto
import jp.co.soramitsu.common.data.network.dto.PolkamarktSellQuoteDto
import jp.co.soramitsu.common.data.network.dto.TokenInfoDto
import jp.co.soramitsu.common.util.ext.sumByBigInteger
import jp.co.soramitsu.common_wallet.data.XorBalanceDto
import jp.co.soramitsu.sora.substrate.models.ExtrinsicStatusResponse
import jp.co.soramitsu.sora.substrate.request.BlockHashRequest
import jp.co.soramitsu.sora.substrate.request.ChainHeaderRequest
import jp.co.soramitsu.sora.substrate.request.FinalizedHeadRequest
import jp.co.soramitsu.sora.substrate.request.StateKeys
import jp.co.soramitsu.sora.substrate.request.StateKeysPaged
import jp.co.soramitsu.sora.substrate.request.StateQueryStorageAt
import jp.co.soramitsu.sora.substrate.response.ChainHeaderResponse
import jp.co.soramitsu.sora.substrate.response.StateQueryResponse
import jp.co.soramitsu.sora.substrate.runtime.Pallete
import jp.co.soramitsu.sora.substrate.runtime.RuntimeManager
import jp.co.soramitsu.sora.substrate.runtime.Storage
import jp.co.soramitsu.sora.substrate.runtime.assetIdFromKey
import jp.co.soramitsu.sora.substrate.runtime.createAsset
import jp.co.soramitsu.sora.substrate.runtime.mapCodeToken
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.composite.DictEnum
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.composite.Struct
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.fromHex
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId
import jp.co.soramitsu.xsubstrate.wsrpc.SocketService
import jp.co.soramitsu.xsubstrate.wsrpc.executeAsyncMapped
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.nonNull
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.pojo
import jp.co.soramitsu.xsubstrate.wsrpc.mappers.pojoList
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.RuntimeRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.author.SubmitAndWatchExtrinsicRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.author.SubmitExtrinsicRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.storage.GetStorageRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.storage.SubscribeStorageRequest
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.storage.SubscribeStorageResult
import jp.co.soramitsu.xsubstrate.wsrpc.request.runtime.storage.storageChange
import jp.co.soramitsu.xsubstrate.wsrpc.subscriptionFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.bouncycastle.util.encoders.Hex

internal fun calculateSora2TransferableTokenBalance(
    free: BigInteger,
    frozen: BigInteger,
): BigInteger {
    check(free.signum() >= 0 && frozen.signum() >= 0) {
        "SORA2_TOKEN_BALANCE_INVALID"
    }
    return free.subtract(frozen).max(BigInteger.ZERO)
}

@Suppress("EXPERIMENTAL_API_USAGE")
@Singleton
class SubstrateCalls @Inject constructor(
    private val socketService: SocketService,
    private val runtimeManager: RuntimeManager,
    private val connectionManager: ConnectionManager,
) {

    companion object {
        const val FINALIZED = "finalized"
        private const val FINALITY_TIMEOUT = "finalityTimeout"
        const val DEFAULT_ASSETS_PAGE_SIZE = 100
        private const val MAX_TOKEN_PAGES_IN_FLIGHT = 4
    }

    fun observeStorage(key: String): Flow<String> {
        return socketService.subscriptionFlow(
            SubscribeStorageRequest(key),
            "state_unsubscribeStorage",
        )
            .map {
                it.storageChange().getSingleChange().orEmpty()
            }
    }

    fun observeBulk(key: String): Flow<String> = flow {
        val bulk = BulkRetriever()
        val keys = bulk.retrieveAllKeys(socketService, key)
        emitAll(
            socketService.subscriptionFlow(
                SubscribeStorageRequest(keys),
                "state_unsubscribeStorage",
            ).map { "" }
        )
    }

    suspend fun getBulk(key: String): Map<String, String?> {
        val bulk = BulkRetriever()
        return bulk.retrieveAllValues(socketService, key)
    }

    suspend fun getStorageHex(storageKey: String): String? =
        socketService.executeAsyncMapped(
            request = GetStorageRequest(listOf(storageKey)),
            mapper = pojo<String>(),
        ).result

    /**
     * What is stored under each of [keys], in their order, null where nothing is. The pages do not
     * depend on each other, so they are asked for together. An answer that is not the whole read that
     * was asked for fails it: a missing value is never taken for an empty one.
     */
    suspend fun getStorageValues(keys: List<String>): List<String?> = coroutineScope {
        keys.chunked(DEFAULT_ASSETS_PAGE_SIZE).map { page ->
            async {
                socketService.executeAsyncMapped(
                    request = StateQueryStorageAt(listOf(page)),
                    mapper = pojoList<StateQueryResponse>().nonNull(),
                ).single().valuesOf(page)
            }
        }.awaitAll().flatten()
    }

    suspend fun getStateKeys(partialKey: String): List<String> =
        socketService.executeAsyncMapped(
            request = StateKeys(listOf(partialKey)),
            mapper = pojoList<String>(),
        ).result ?: emptyList()

    /**
     * The XOR balance of an account, with what is staked and bonded.
     *
     * The account, its staking controller, the active era and its referral bond are one read of
     * four keys at one block, so the parts always belong together: XOR that moves from the free
     * balance into the referral bond between two reads can no longer be counted twice. The
     * staking ledger needs the controller first and is read at that same block. Until
     * 2026-11-22 these were up to five separate requests and a subscription.
     *
     * Zero only for an account the node answers has no storage. A node error, an answer that
     * is not the read that was asked for, or a stored value that does not decode, fails the
     * read: whoever asked keeps the balance it had, and never shows 0 for it.
     *
     * [forDisplay]: the amounts are shown, so every part of the total must have been read. The
     * check before a transfer leaves this false and keeps the tolerance it always had for the
     * parts it does not use: a referral bond that does not decode counts as none, and a record
     * without a reserved balance as zero reserved. What a transfer may spend (the free balance and
     * its locks) is read strictly either way.
     */
    suspend fun fetchXORBalances(
        accountId: String,
        forDisplay: Boolean = false,
    ): XorBalanceDto {
        val runtime = runtimeManager.getRuntimeSnapshot()
        val account = runtime.metadata.module(Pallete.SYSTEM.palletName)
            .storage(Storage.ACCOUNT.storageName)
        val staking = runtime.metadata.module(Pallete.STAKING.palletName)
        val referral = runtime.metadata.module(Pallete.Referrals.palletName)
            .storage(Storage.REFERRER_BALANCE.storageName)
        val owner = accountId.toAccountId()
        val accountKey = account.storageKey(runtime, owner)
        val controllerKey = staking.storage(Storage.BONDED.storageName)
            .storageKey(runtime, owner)
        val eraKey = staking.storage(Storage.ACTIVE_ERA.storageName).storageKey()
        val referralKey = referral.storageKey(runtime, owner)
        val keys = listOf(accountKey, controllerKey, eraKey, referralKey)
        val answer = socketService.executeAsyncMapped(
            request = StateQueryStorageAt(listOf(keys)),
            mapper = pojoList<StateQueryResponse>().nonNull(),
        ).single()
        val (accountHex, controllerHex, eraHex, referralHex) = answer.valuesOf(keys)
        // The ledger is read at this block: an answer that does not name one cannot be joined.
        val block = answer.requireBlock()

        if (accountHex == null) {
            // No account: nothing staked or bonded either.
            return XorBalanceDto(
                BigInteger.ZERO,
                BigInteger.ZERO,
                BigInteger.ZERO,
                BigInteger.ZERO,
                BigInteger.ZERO,
                BigInteger.ZERO,
                BigInteger.ZERO
            )
        }
        val balance = decodeXorAccountData(
            runtime = runtime,
            accountStorage = account,
            storageHex = accountHex,
            requireReserved = forDisplay,
        )
        val bonded = referralHex?.let {
            val bond = runCatching { referral.type.value?.fromHex(runtime, it)?.safeCast<BigInteger>() }.getOrNull()
            bond ?: if (forDisplay) throw IllegalStateException("SORA2_REFERRAL_BOND_INVALID") else BigInteger.ZERO
        } ?: BigInteger.ZERO
        // The era is read for every account that exists, staking or not, as it always was: an
        // answer without it fails the read.
        val activeEra = ActiveEraInfo.read(
            (eraHex ?: throw IllegalStateException("SORA2_ACTIVE_ERA_MISSING")).fromHex()
        )[ActiveEraInfo.index].toLong().toBigInteger()
        var redeemable = BigInteger.ZERO
        var unbonding = BigInteger.ZERO
        val controller = controllerHex?.let {
            runtimeManager.toSoraAddressOrNull(ScaleCodecReader(Hex.decode(it.removeHexPrefix())).readByteArray(32))
        }
        if (controller != null) {
            val ledgerKey = staking.storage(Storage.LEDGER.storageName)
                .storageKey(runtime, controller.toAccountId())
            val ledgerHex = socketService.executeAsyncMapped(
                request = StateQueryStorageAt(listOf(listOf(ledgerKey), block)),
                mapper = pojoList<StateQueryResponse>().nonNull(),
            ).single().valuesOf(listOf(ledgerKey), atBlock = block).single()
                ?: throw IllegalStateException("SORA2_STAKING_LEDGER_MISSING")
            val ledger = StakingLedger.read(ledgerHex.fromHex())
            redeemable = ledger[StakingLedger.unlocking].filter {
                it[UnlockChunk.era] <= activeEra
            }.sumByBigInteger { it[UnlockChunk.value] }
            unbonding = ledger[StakingLedger.unlocking].filter {
                it[UnlockChunk.era] > activeEra
            }.sumByBigInteger { it[UnlockChunk.value] }
        }

        return XorBalanceDto(
            balance.free,
            balance.reserved,
            balance.miscFrozen,
            balance.feeFrozen,
            bonded,
            redeemable,
            unbonding,
        )
    }

    suspend fun fetchAssetsList(): List<TokenInfoDto> {
        val storage = runtimeManager.getRuntimeSnapshot().metadata.module(Pallete.ASSETS.palletName)
            .storage(Storage.ASSET_INFOS.storageName)
        val key = storage.storageKey()
        val type = storage.type.value
        var loaded: Int
        val amount = 400
        var lastKey: String? = null
        val assetKeys = mutableListOf<String>()
        do {
            val request =
                lastKey?.let { StateKeysPaged(listOf(key, amount, it)) } ?: StateKeysPaged(
                    listOf(
                        key,
                        amount
                    )
                )
            val a =
                socketService.executeAsyncMapped(request = request, mapper = pojoList<String>().nonNull())
            assetKeys.addAll(a)
            lastKey = a.lastOrNull()
            loaded = a.size
        } while (loaded >= amount && lastKey != null)
        if (assetKeys.isEmpty()) return emptyList()
        return socketService.executeAsyncMapped(
            request = StateQueryStorageAt(listOf(assetKeys)),
            mapper = pojoList<SubscribeStorageResult>().nonNull(),
        ).let {
            it.firstOrNull()?.changes.orEmpty().mapNotNull { asset ->
                val id = asset.getOrNull(0)
                val raw = asset.getOrNull(1)
                if (id != null && raw != null) {
                    val decoded = type?.fromHex(runtimeManager.getRuntimeSnapshot(), raw)
                    decoded?.createAsset(id.assetIdFromKey())
                } else {
                    null
                }
            }
        }
    }

    fun observeReferrerBalance(from: String): Flow<BigInteger?> = flow {
        val runtime = runtimeManager.getRuntimeSnapshot()
        val storage = runtime.metadata.module(Pallete.Referrals.palletName)
            .storage(Storage.REFERRER_BALANCE.storageName)
        val storageKey = storage.storageKey(runtime, from.toAccountId())
        val resultFlow = observeStorage(storageKey).map { hex ->
            if (hex.isNotEmpty()) {
                runCatching {
                    storage.type.value?.fromHex(runtime, hex)?.safeCast<BigInteger>()
                }.getOrNull()
            } else {
                null
            }
        }
        emitAll(resultFlow)
    }

    suspend fun fetchBalances(
        accountId: String,
        assetIds: List<String>,
        blockHash: String? = null,
    ): List<BigInteger> = fetchTokenBalances(accountId, assetIds, blockHash, transferable = false)

    /** Transfer checks need the spendable balance after locks. Display reads retain the full free balance. */
    suspend fun fetchTransferableBalances(
        accountId: String,
        assetIds: List<String>,
        blockHash: String? = null,
    ): List<BigInteger> = fetchTokenBalances(accountId, assetIds, blockHash, transferable = true)

    private suspend fun fetchTokenBalances(
        accountId: String,
        assetIds: List<String>,
        blockHash: String?,
        transferable: Boolean,
    ): List<BigInteger> {
        if (assetIds.isEmpty()) return emptyList()
        // Capture the order before suspending. Keys and values must use the same runtime metadata.
        val ids = assetIds.toList()
        val runtime = runtimeManager.getRuntimeSnapshot()
        val account = accountId.toAccountId()
        val storage = runtime.metadata.module(Pallete.TOKENS.palletName).storage(Storage.ACCOUNTS.storageName)

        // The same key can appear on opposite sides of a page boundary or use different hex casing.
        val slots = LinkedHashMap<String, Int>(ids.size)
        val order = IntArray(ids.size)
        val context = currentCoroutineContext()
        ids.forEachIndexed { index, id ->
            context.ensureActive()
            val key = storage.storageKey(runtime, account, id.mapCodeToken())
            order[index] = slots.getOrPut(key) { slots.size }
        }

        fun decode(hex: String?): BigInteger {
            // Only an explicit null for a requested key means the account has no balance.
            if (hex == null) return BigInteger.ZERO
            val row = storage.type.value?.fromHex(runtime, hex)?.safeCast<Struct.Instance>()
                ?: error("SORA2_TOKEN_BALANCE_INVALID")
            val free = row.get<BigInteger>("free") ?: error("SORA2_TOKEN_BALANCE_INVALID")
            if (!transferable) return free
            val frozen = row.get<BigInteger>("frozen") ?: error("SORA2_TOKEN_BALANCE_INVALID")
            return calculateSora2TransferableTokenBalance(free, frozen)
        }

        val pages = slots.keys.chunked(DEFAULT_ASSETS_PAGE_SIZE)
        val amounts = arrayOfNulls<BigInteger>(slots.size)
        suspend fun readPage(index: Int) {
            val keys = pages[index]
            val reply = socketService.executeAsyncMapped(
                request = StateQueryStorageAt(if (blockHash == null) listOf(keys) else listOf(keys, blockHash)),
                mapper = pojoList<StateQueryResponse>().nonNull(),
            ).singleOrNull() ?: error(StateQueryResponse.STORAGE_ANSWER_INCOMPLETE)
            val offset = index * DEFAULT_ASSETS_PAGE_SIZE
            reply.valuesOf(keys, atBlock = blockHash).forEachIndexed { i, hex -> amounts[offset + i] = decode(hex) }
        }

        if (pages.size == 1) {
            readPage(0)
        } else coroutineScope {
            // Keep ordinary whitelists concurrent without starting one socket request per page of a large list.
            val next = AtomicInteger()
            List(minOf(MAX_TOKEN_PAGES_IN_FLIGHT, pages.size)) {
                async {
                    while (true) {
                        ensureActive()
                        val index = next.getAndIncrement()
                        if (index >= pages.size) break
                        readPage(index)
                    }
                }
            }.awaitAll()
        }
        return order.map { checkNotNull(amounts[it]) }
    }

    suspend fun needsMigration(irohaAddress: String): Boolean =
        socketService.executeAsyncMapped(
            request = RuntimeRequest("irohaMigration_needsMigration", listOf(irohaAddress)),
            mapper = pojo<Boolean>().nonNull(),
        )

    suspend fun polkamarktQuoteBuy(
        marketId: Long,
        outcome: String,
        collateralIn: BigInteger,
        blockHash: String? = null,
    ): FinalizedRuntimeValue<PolkamarktBuyQuoteDto> {
        val canonicalMarketId = PolkamarktMarketId.requireValid(marketId)
        val at = blockHash ?: getFinalizedHead()
        return FinalizedRuntimeValue(
            blockHash = at,
            value = socketService.executeAsyncMapped(
                request = RuntimeRequest(
                    "polkamarkt_quoteBuy",
                    listOf(canonicalMarketId, outcome, collateralIn.toString(), at),
                ),
                mapper = pojo<PolkamarktBuyQuoteDto>(),
            ).result,
        )
    }

    suspend fun polkamarktQuoteSell(
        marketId: Long,
        outcome: String,
        sharesIn: BigInteger,
        blockHash: String? = null,
    ): FinalizedRuntimeValue<PolkamarktSellQuoteDto> {
        val canonicalMarketId = PolkamarktMarketId.requireValid(marketId)
        val at = blockHash ?: getFinalizedHead()
        return FinalizedRuntimeValue(
            blockHash = at,
            value = socketService.executeAsyncMapped(
                request = RuntimeRequest(
                    "polkamarkt_quoteSell",
                    listOf(canonicalMarketId, outcome, sharesIn.toString(), at),
                ),
                mapper = pojo<PolkamarktSellQuoteDto>(),
            ).result,
        )
    }

    suspend fun polkamarktMarketState(
        marketId: Long,
        blockHash: String? = null,
    ): FinalizedRuntimeValue<PolkamarktMarketStateDto> {
        val canonicalMarketId = PolkamarktMarketId.requireValid(marketId)
        val at = blockHash ?: getFinalizedHead()
        return FinalizedRuntimeValue(
            blockHash = at,
            value = socketService.executeAsyncMapped(
                request = RuntimeRequest(
                    "polkamarkt_marketState",
                    listOf(canonicalMarketId, at),
                ),
                mapper = pojo<PolkamarktMarketStateDto>(),
            ).result,
        )
    }

    suspend fun polkamarktClaimable(
        accountId: String,
        marketId: Long,
        blockHash: String? = null,
    ): FinalizedRuntimeValue<PolkamarktClaimableDto> {
        val canonicalMarketId = PolkamarktMarketId.requireValid(marketId)
        val at = blockHash ?: getFinalizedHead()
        return FinalizedRuntimeValue(
            blockHash = at,
            value = socketService.executeAsyncMapped(
                request = RuntimeRequest(
                    "polkamarkt_claimable",
                    listOf(accountId, canonicalMarketId, at),
                ),
                mapper = pojo<PolkamarktClaimableDto>(),
            ).result,
        )
    }

    suspend fun polkamarktAuthoritativeMarket(
        marketId: Long,
        blockHash: String? = null,
    ): FinalizedRuntimeValue<PolkamarktAuthoritativeMarketDto> {
        val canonicalMarketId = PolkamarktMarketId.requireValid(marketId)
        val at = blockHash ?: getFinalizedHead()
        val runtime = runtimeManager.getRuntimeSnapshot()
        val storage = runtime.metadata.module("Polkamarkt").storage("Markets")
        val storageKey = storage.storageKey(
            runtime,
            PolkamarktMarketId.toScale(canonicalMarketId),
        )
        val raw = socketService.executeAsyncMapped(
            request = GetStorageRequest(listOf(storageKey, at)),
            mapper = pojo<String>(),
        ).result
        val decoded = raw?.let {
            storage.type.value?.fromHex(runtime, it)?.safeCast<Struct.Instance>()
        }
        val value = decoded?.let { market ->
            val storedStatus = checkNotNull(
                market.get<DictEnum.Entry<*>>("status")
            ) { "POLKAMARKT_RUNTIME_MARKET_INVALID" }.name
            val closeBlock = checkNotNull(market.get<BigInteger>("close_block")) {
                "POLKAMARKT_RUNTIME_MARKET_INVALID"
            }
            val observedBlock = BigInteger(
                getChainHeader(at).number.removeHexPrefix(),
                16,
            )
            PolkamarktAuthoritativeMarketDto(
                marketId = canonicalMarketId,
                status = if (storedStatus == "Open" && observedBlock >= closeBlock) {
                    "Locked"
                } else {
                    storedStatus
                },
                closeBlock = closeBlock,
                observedBlockNumber = observedBlock,
            )
        }
        return FinalizedRuntimeValue(at, value)
    }

    suspend fun submitExtrinsic(
        extrinsic: String,
    ): String {
        val transportLease = connectionManager.acquireReviewedSora2MutationTransport()
        return try {
            socketService.executeAsyncMapped(
                request = SubmitExtrinsicRequest(extrinsic),
                mapper = pojo<String>().nonNull(),
            )
        } finally {
            transportLease.close()
        }
    }

    fun submitAndWatchExtrinsic(
        extrinsic: String,
        // Keep the transport primitive secure-by-default. Mapping a reorgable
        // `inBlock` notification to ExtrinsicStatusFinalized lets any future
        // direct caller accidentally publish non-canonical terminal state.
        finalizedKey: String = FINALIZED,
    ): Flow<Pair<String, ExtrinsicStatusResponse>> {
        val hash = extrinsic.extrinsicHash()
        return flow {
            val transportLease = connectionManager.acquireReviewedSora2MutationTransport()
            try {
                emitAll(
                    socketService.subscriptionFlow(
                        request = SubmitAndWatchExtrinsicRequest(extrinsic),
                        unsubscribeMethod = "author_unwatchExtrinsic",
                    ).map {
                        val subscriptionId = it.subscriptionId
                        val result = it.params.result
                        val mapped = result.safeCast<Map<String, *>>()
                        val statusResponse: ExtrinsicStatusResponse = when {
                            mapped?.containsKey(finalizedKey) ?: false ->
                                ExtrinsicStatusResponse.ExtrinsicStatusFinalized(
                                    subscriptionId,
                                    mapped?.getValue(finalizedKey) as String
                                )

                            mapped?.containsKey(FINALITY_TIMEOUT) ?: false ->
                                ExtrinsicStatusResponse.ExtrinsicStatusFinalityTimeout(
                                    subscriptionId
                                )

                            else -> ExtrinsicStatusResponse.ExtrinsicStatusPending(subscriptionId)
                        }
                        hash to statusResponse
                    }
                )
            } finally {
                transportLease.close()
            }
        }
    }

    suspend fun getBlockHash(number: Int = 0): String {
        return socketService.executeAsyncMapped(
            request = BlockHashRequest(number),
            mapper = pojo<String>().nonNull(),
        )
    }

    suspend fun getFinalizedHead(): String {
        return socketService.executeAsyncMapped(
            request = FinalizedHeadRequest(),
            mapper = pojo<String>().nonNull()
        )
    }

    suspend fun getChainHeader(hash: String): ChainHeaderResponse {
        return socketService.executeAsyncMapped(
            request = ChainHeaderRequest(hash),
            mapper = pojo<ChainHeaderResponse>().nonNull(),
        )
    }
}
