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

package jp.co.soramitsu.feature_blockexplorer_impl.data

import java.math.BigDecimal
import java.math.BigInteger
import jp.co.soramitsu.common.domain.AssetHolder
import jp.co.soramitsu.common.domain.Market
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.Token
import jp.co.soramitsu.common.util.BuildUtils
import jp.co.soramitsu.common.util.ext.snakeCaseToCamelCase
import jp.co.soramitsu.common.util.mapBalance
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerHistoryElement
import jp.co.soramitsu.feature_blockexplorer_api.data.IndexerHistoryItemParam
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.DemeterType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionBase
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionLiquidityType
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType
import jp.co.soramitsu.sora.substrate.runtime.Method
import jp.co.soramitsu.sora.substrate.runtime.Pallete
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider

private val HISTORY_HASH = Regex("(?:0[xX])?([0-9a-fA-F]{64})")

/** Only full transaction hashes have aliases. Other indexer event IDs are case-sensitive. */
internal fun canonicalTransactionHashOrNull(value: String): String? {
    val payload = HISTORY_HASH.matchEntire(value)?.groupValues?.get(1) ?: return null
    if (payload.all { it == '0' }) return null
    return "0x${payload.lowercase()}"
}

fun mapHistoryItemsToTransactions(
    txs: List<IndexerHistoryElement>,
    myAddress: String,
    tokens: List<Token>,
): List<Transaction> {
    if (txs.isEmpty()) return emptyList()
    val catalog = HistoryTokens(tokens, txs.size)
    val feePrecision = catalog.find(SubstrateOptionsProvider.feeAssetId)?.precision ?: OptionsProvider.defaultScale
    check(feePrecision in 0..255) { "PI_INDEXER_HISTORY_FEE_PRECISION_INVALID" }
    return txs.mapNotNull {
        mapHistoryItemToTransaction(it, myAddress, catalog, feePrecision)
    }
}

// Detail and asset previews need at most five rows. Avoid a catalog-sized map for those reads.
private const val DIRECT_LOOKUP_LIMIT = 5

/** Index only the prefix needed by this page, keeping the first entry for each ID. */
private class HistoryTokens(private val tokens: List<Token>, pageSize: Int) {
    private val byId = if (pageSize > DIRECT_LOOKUP_LIMIT) HashMap<String, Token>() else null
    private val remaining = tokens.iterator()

    fun find(id: String): Token? {
        val index = byId ?: return tokens.firstOrNull { it.id == id }
        index[id]?.let { return it }
        while (remaining.hasNext()) {
            val token = remaining.next()
            index.putIfAbsent(token.id, token)
            if (token.id == id) return token
        }
        return null
    }

    fun getByIdOrEmpty(id: String): Token = find(id) ?: AssetHolder.emptyToken
}

private fun mapHistoryItemToTransaction(
    tx: IndexerHistoryElement,
    myAddress: String,
    tokens: HistoryTokens,
    feePrecision: Int,
): Transaction? {
    val transactionBase = TransactionBase(
        txHash = canonicalTransactionHashOrNull(tx.id) ?: tx.id,
        blockHash = tx.blockHash,
        fee = mapBalance(tx.networkFee.toNonNegativeBigInteger(), feePrecision),
        status = tx.getSuccess(),
        timestamp = tx.getTimestamp(),
    )
    val transaction = if (tx.isMatch(Pallete.ASSETS, Method.TRANSFER)) {
        tx.data?.toTransfer { to, from, amount, tokenId ->
            Transaction.Transfer(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                peer = if (to == myAddress) from else to,
                transferType = if (to == myAddress) TransactionTransferType.INCOMING else TransactionTransferType.OUTGOING,
                token = tokens.getByIdOrEmpty(tokenId),
            )
        }
    } else if (tx.isMatch(Pallete.ETH_BRIDGE, Method.TRANSFER_TO_SIDECHAIN) && BuildUtils.isProdPlayMarket().not()) {
        tx.data?.toEthTransfer { amount, tokenId, hash, address ->
            Transaction.EthTransfer(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                token = tokens.getByIdOrEmpty(tokenId),
                ethToken = tokens.getByIdOrEmpty(SubstrateOptionsProvider.ethTokenId),
                requestHash = hash,
                sidechainAddress = address,
            )
        }
    } else if (tx.isMatch(Pallete.Referrals, Method.RESERVE)) {
        tx.data?.toReferralBond { amount ->
            Transaction.ReferralBond(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                token = tokens.getByIdOrEmpty(SubstrateOptionsProvider.feeAssetId)
            )
        }
    } else if (tx.isMatch(Pallete.Referrals, Method.UNRESERVE)) {
        tx.data?.toReferralUnbond { amount ->
            Transaction.ReferralUnbond(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                token = tokens.getByIdOrEmpty(SubstrateOptionsProvider.feeAssetId)
            )
        }
    } else if (tx.isMatch(Pallete.Referrals, Method.SET_REFERRER)) {
        tx.data?.toReferralSetReferrer(myAddress) { address, my ->
            Transaction.ReferralSetReferrer(
                base = transactionBase,
                who = address,
                myReferrer = my,
                token = tokens.getByIdOrEmpty(SubstrateOptionsProvider.feeAssetId)
            )
        }
    } else if (tx.isMatch(Pallete.LIQUIDITY_PROXY, Method.SWAP)) {
        tx.data?.toSwap { selectedMarket, baseTokenId, targetTokenId, baseTokenAmount, targetTokenAmount ->
            Transaction.Swap(
                base = transactionBase,
                tokenFrom = tokens.getByIdOrEmpty(baseTokenId),
                tokenTo = tokens.getByIdOrEmpty(targetTokenId),
                amountFrom = baseTokenAmount.toNonNegativeBigDecimal(),
                amountTo = targetTokenAmount.toNonNegativeBigDecimal(),
                market = Market.entries.find { m -> m.backString == selectedMarket } ?: Market.SMART,
            )
        }
    } else if (tx.isMatch(
            Pallete.POOL_XYK,
            Method.DEPOSIT_LIQUIDITY
        ) || tx.isMatch(Pallete.POOL_XYK, Method.WITHDRAW_LIQUIDITY)
    ) {
        tx.data?.toLiquidity { baseTokenId, targetTokenId, baseTokenAmount, targetTokenAmount ->
            Transaction.Liquidity(
                base = transactionBase,
                token1 = tokens.getByIdOrEmpty(baseTokenId),
                token2 = tokens.getByIdOrEmpty(targetTokenId),
                amount1 = baseTokenAmount.toNonNegativeBigDecimal(),
                amount2 = targetTokenAmount.toNonNegativeBigDecimal(),
                type = if (tx.isMatch(
                        Pallete.POOL_XYK,
                        Method.DEPOSIT_LIQUIDITY
                    )
                ) TransactionLiquidityType.ADD else TransactionLiquidityType.WITHDRAW,
            )
        }
    } else if (tx.isMatch(Pallete.UTILITY, Method.BATCH) || tx.isMatch(
            Pallete.UTILITY,
            Method.BATCH_ALL
        )
    ) {
        val dl = tx.nestedData?.find { it.method.isMatch(Method.DEPOSIT_LIQUIDITY) }
        if (dl != null) {
            dl.data.toLiquidityBatch { baseTokenId, targetTokenId, baseTokenAmount, targetTokenAmount ->
                Transaction.Liquidity(
                    base = transactionBase,
                    token1 = tokens.getByIdOrEmpty(baseTokenId),
                    token2 = tokens.getByIdOrEmpty(targetTokenId),
                    amount1 = baseTokenAmount.toNonNegativeBigDecimal(),
                    amount2 = targetTokenAmount.toNonNegativeBigDecimal(),
                    type = TransactionLiquidityType.ADD,
                )
            }
        } else {
            val wl = tx.nestedData?.find { it.method.isMatch(Method.WITHDRAW_LIQUIDITY) }
            wl?.data?.toLiquidityBatch { baseTokenId, targetTokenId, baseTokenAmount, targetTokenAmount ->
                Transaction.Liquidity(
                    base = transactionBase,
                    token1 = tokens.getByIdOrEmpty(baseTokenId),
                    token2 = tokens.getByIdOrEmpty(targetTokenId),
                    amount1 = baseTokenAmount.toNonNegativeBigDecimal(),
                    amount2 = targetTokenAmount.toNonNegativeBigDecimal(),
                    type = TransactionLiquidityType.WITHDRAW,
                )
            }
        }
    } else if (tx.isMatch(Pallete.DEMETER_FARMING, Method.DEMETER_STAKE)) {
        tx.data?.toDemeterStake { amount, base, target, reward ->
            Transaction.DemeterFarming(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                type = DemeterType.STAKE,
                baseToken = tokens.getByIdOrEmpty(base),
                targetToken = tokens.getByIdOrEmpty(target),
                rewardToken = tokens.getByIdOrEmpty(reward),
            )
        }
    } else if (tx.isMatch(Pallete.DEMETER_FARMING, Method.DEMETER_UNSTAKE)) {
        tx.data?.toDemeterStake { amount, base, target, reward ->
            Transaction.DemeterFarming(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                type = DemeterType.UNSTAKE,
                baseToken = tokens.getByIdOrEmpty(base),
                targetToken = tokens.getByIdOrEmpty(target),
                rewardToken = tokens.getByIdOrEmpty(reward),
            )
        }
    } else if (tx.isMatch(Pallete.DEMETER_FARMING, Method.DEMETER_REWARDS)) {
        tx.data?.toDemeterReward { amount, base ->
            val token = tokens.getByIdOrEmpty(base)
            Transaction.DemeterFarming(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                type = DemeterType.REWARD,
                baseToken = token,
                targetToken = token,
                rewardToken = token,
            )
        }
    } else if (tx.isMatch(Pallete.LIQUIDITY_PROXY, Method.SWAP_TRANSFER_BATCH)) {
        tx.data?.toAdarIncome(myAddress) { amount, token, peer ->
            Transaction.AdarIncome(
                base = transactionBase,
                amount = amount.toNonNegativeBigDecimal(),
                peer = peer,
                token = tokens.getByIdOrEmpty(token),
            )
        }
    } else {
        null
    }
    return transaction
}

private fun IndexerHistoryElement.getSuccess(): TransactionStatus =
    if (this.executionKnown) {
        if (this.success) TransactionStatus.COMMITTED else TransactionStatus.REJECTED
    } else {
        throw IllegalStateException("PI_INDEXER_HISTORY_EXECUTION_INVALID")
    }

private fun IndexerHistoryElement.getTimestamp(): Long {
    val seconds = timestamp.toLongOrNull()
        ?: throw IllegalStateException("PI_INDEXER_HISTORY_TIMESTAMP_INVALID")
    check(seconds >= 0L) { "PI_INDEXER_HISTORY_TIMESTAMP_INVALID" }
    return try {
        Math.multiplyExact(seconds, 1_000L)
    } catch (_: ArithmeticException) {
        throw IllegalStateException("PI_INDEXER_HISTORY_TIMESTAMP_INVALID")
    }
}

private const val MAXIMUM_EXACT_QUANTITY_LENGTH = 4_096
private val exactNonNegativeDecimal =
    Regex("^(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?$")
private val exactNonNegativeInteger = Regex("^(?:0|[1-9][0-9]*)$")

private fun String.toNonNegativeBigDecimal(): BigDecimal {
    check(
        length in 1..MAXIMUM_EXACT_QUANTITY_LENGTH &&
            exactNonNegativeDecimal.matches(this)
    ) { "PI_INDEXER_HISTORY_QUANTITY_INVALID" }
    return try {
        BigDecimal(this)
    } catch (_: NumberFormatException) {
        throw IllegalStateException("PI_INDEXER_HISTORY_QUANTITY_INVALID")
    }
}

private fun String.toNonNegativeBigInteger(): BigInteger {
    check(
        length in 1..MAXIMUM_EXACT_QUANTITY_LENGTH &&
            exactNonNegativeInteger.matches(this)
    ) { "PI_INDEXER_HISTORY_FEE_INVALID" }
    return try {
        BigInteger(this)
    } catch (_: NumberFormatException) {
        throw IllegalStateException("PI_INDEXER_HISTORY_FEE_INVALID")
    }
}

private fun List<IndexerHistoryItemParam>.toReferralBond(block: (amount: String) -> Transaction.ReferralBond): Transaction.ReferralBond? {
    val amount = this.firstOrNull { it.paramName == "amount" }
    return if (amount != null) {
        block.invoke(amount.paramValue)
    } else null
}

private fun List<IndexerHistoryItemParam>.toReferralUnbond(block: (amount: String) -> Transaction.ReferralUnbond): Transaction.ReferralUnbond? {
    val amount = this.firstOrNull { it.paramName == "amount" }
    return if (amount != null) {
        block.invoke(amount.paramValue)
    } else null
}

private fun List<IndexerHistoryItemParam>.toReferralSetReferrer(
    myAddress: String,
    block: (String, Boolean) -> Transaction.ReferralSetReferrer
): Transaction.ReferralSetReferrer? {
    val to = this.firstOrNull { it.paramName == "to" }
    val from = this.firstOrNull { it.paramName == "from" }
    return if (to != null && from != null && (to.paramValue == myAddress || from.paramValue == myAddress)) {
        val f = from.paramValue == myAddress
        block.invoke(if (f) to.paramValue else from.paramValue, f)
    } else null
}

private fun List<IndexerHistoryItemParam>.toAdarIncome(my: String, block: (amount: String, token: String, peer: String) -> Transaction.AdarIncome): Transaction.AdarIncome? {
    val to = this.firstOrNull { it.paramName == "to" }
    val from = this.firstOrNull { it.paramName == "from" }
    val token = this.firstOrNull { it.paramName == "assetId" }
    val amount = this.firstOrNull { it.paramName == "amount" }
    return if (to != null && from != null && token != null && amount != null && my == to.paramValue)
        block.invoke(amount.paramValue, token.paramValue, from.paramValue)
    else null
}

private fun List<IndexerHistoryItemParam>.toDemeterStake(block: (amount: String, base: String, target: String, reward: String) -> Transaction.DemeterFarming): Transaction.DemeterFarming? {
    val base = this.firstOrNull { it.paramName == "baseAssetId" }
    val target = this.firstOrNull { it.paramName == "assetId" }
    val reward = this.firstOrNull { it.paramName == "rewardAssetId" }
    val amount = this.firstOrNull { it.paramName == "amount" }
    return if (base != null && target != null && amount != null && reward != null)
        block.invoke(amount.paramValue, base.paramValue, target.paramValue, reward.paramValue)
    else null
}

private fun List<IndexerHistoryItemParam>.toDemeterReward(block: (amount: String, base: String) -> Transaction.DemeterFarming): Transaction.DemeterFarming? {
    val base = this.firstOrNull { it.paramName == "assetId" }
    val amount = this.firstOrNull { it.paramName == "amount" }
    return if (base != null && amount != null)
        block.invoke(amount.paramValue, base.paramValue)
    else null
}

private fun List<IndexerHistoryItemParam>.toTransfer(block: (to: String, from: String, amount: String, tokenId: String) -> Transaction.Transfer): Transaction.Transfer? {
    val to = this.firstOrNull { it.paramName == "to" }
    val from = this.firstOrNull { it.paramName == "from" }
    val amount = this.firstOrNull { it.paramName == "amount" }
    val tokenId = this.firstOrNull { it.paramName == "assetId" }
    return if (to != null && from != null && amount != null && tokenId != null)
        block.invoke(to.paramValue, from.paramValue, amount.paramValue, tokenId.paramValue)
    else null
}

private fun List<IndexerHistoryItemParam>.toEthTransfer(block: (amount: String, tokenId: String, hash: String, address: String) -> Transaction.EthTransfer): Transaction.EthTransfer? {
    val amount = this.firstOrNull { it.paramName == "amount" }
    val tokenId = this.firstOrNull { it.paramName == "assetId" }
    val requestHash = this.firstOrNull { it.paramName == "requestHash" }
    val sidechainAddress = this.firstOrNull { it.paramName == "sidechainAddress" }
    return if (amount != null && tokenId != null && requestHash != null && sidechainAddress != null)
        block.invoke(amount.paramValue, tokenId.paramValue, requestHash.paramValue, sidechainAddress.paramValue)
    else null
}

private fun List<IndexerHistoryItemParam>.toSwap(
    block: (
        selectedMarket: String,
        baseTokenId: String,
        targetTokenId: String,
        baseTokenAmount: String,
        targetTokenAmount: String,
    ) -> Transaction.Swap,
): Transaction.Swap? {
    val selectedMarket = this.firstOrNull { it.paramName == "selectedMarket" }
    val baseTokenId = this.firstOrNull { it.paramName == "baseAssetId" }
    val targetTokenId = this.firstOrNull { it.paramName == "targetAssetId" }
    val baseTokenAmount = this.firstOrNull { it.paramName == "baseAssetAmount" }
    val targetTokenAmount = this.firstOrNull { it.paramName == "targetAssetAmount" }
    return if (selectedMarket != null &&
        baseTokenId != null && targetTokenId != null &&
        baseTokenAmount != null && targetTokenAmount != null
    ) block.invoke(
        selectedMarket.paramValue,
        baseTokenId.paramValue,
        targetTokenId.paramValue,
        baseTokenAmount.paramValue,
        targetTokenAmount.paramValue
    ) else null
}

private fun List<IndexerHistoryItemParam>.toLiquidity(
    block: (
        baseTokenId: String,
        targetTokenId: String,
        baseTokenAmount: String,
        targetTokenAmount: String,
    ) -> Transaction.Liquidity,
): Transaction.Liquidity? {
    val baseTokenId = this.firstOrNull { it.paramName == "baseAssetId" }
    val targetTokenId = this.firstOrNull { it.paramName == "targetAssetId" }
    val baseTokenAmount = this.firstOrNull { it.paramName == "baseAssetAmount" }
    val targetTokenAmount = this.firstOrNull { it.paramName == "targetAssetAmount" }
    return if (baseTokenId != null &&
        targetTokenId != null && baseTokenAmount != null &&
        targetTokenAmount != null
    ) block.invoke(
        baseTokenId.paramValue,
        targetTokenId.paramValue,
        baseTokenAmount.paramValue,
        targetTokenAmount.paramValue
    ) else null
}

private fun List<IndexerHistoryItemParam>.toLiquidityBatch(
    block: (
        baseTokenId: String,
        targetTokenId: String,
        baseTokenAmount: String,
        targetTokenAmount: String,
    ) -> Transaction.Liquidity,
): Transaction.Liquidity? {
    val baseTokenId = this.firstOrNull { it.paramName == "input_asset_a" }
    val targetTokenId = this.firstOrNull { it.paramName == "input_asset_b" }
    val baseTokenAmount = this.firstOrNull { it.paramName == "input_a_desired" }
    val targetTokenAmount = this.firstOrNull { it.paramName == "input_b_desired" }
    return if (baseTokenId != null &&
        targetTokenId != null && baseTokenAmount != null &&
        targetTokenAmount != null
    ) block.invoke(
        baseTokenId.paramValue,
        targetTokenId.paramValue,
        baseTokenAmount.paramValue,
        targetTokenAmount.paramValue
    ) else null
}

private fun IndexerHistoryElement.isMatch(pallet: Pallete, method: Method): Boolean =
    this.module.lowercase() == pallet.palletName.lowercase() && this.method.isMatch(method)

private fun String.isMatch(method: Method): Boolean {
    return this.lowercase() == method.methodName.lowercase() ||
        this.lowercase() == method.methodName.snakeCaseToCamelCase().lowercase() ||
        this.snakeCaseToCamelCase().lowercase() == method.methodName.snakeCaseToCamelCase()
            .lowercase()
}
