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

package jp.co.soramitsu.sora.substrate.runtime

import java.math.BigInteger
import jp.co.soramitsu.androidfoundation.format.addHexPrefix
import jp.co.soramitsu.common.data.network.dto.TokenInfoDto
import jp.co.soramitsu.sora.substrate.runtime.SubstrateOptionsProvider.syntheticTokenRegex
import jp.co.soramitsu.sora.substrate.substrate.fromHex
import jp.co.soramitsu.xcrypto.util.fromHex
import jp.co.soramitsu.xcrypto.util.toHexString
import jp.co.soramitsu.xsubstrate.encrypt.EncryptionType
import jp.co.soramitsu.xsubstrate.runtime.RuntimeSnapshot
import jp.co.soramitsu.xsubstrate.runtime.definitions.types.composite.Struct
import jp.co.soramitsu.xsubstrate.runtime.metadata.module
import jp.co.soramitsu.xsubstrate.runtime.metadata.storage
import jp.co.soramitsu.xsubstrate.runtime.metadata.storageKey
import jp.co.soramitsu.xsubstrate.scale.datatype.uint32
import jp.co.soramitsu.xsubstrate.ss58.SS58Encoder.toAccountId

object SubstrateOptionsProvider {
    const val mortalEraLength = 64
    val syntheticTokenRegex = "0[xX]03[0-9a-fA-F]+".toRegex()
    val encryptionType = EncryptionType.SR25519
    val existentialDeposit: BigInteger = BigInteger.ZERO
    const val feeAssetId = "0x0200000000000000000000000000000000000000000000000000000000000000"
    const val pswapAssetId = "0x0200050000000000000000000000000000000000000000000000000000000000"
    const val ethTokenId = "0x0200070000000000000000000000000000000000000000000000000000000000"
    const val kusdAssetId = "0x02000c0000000000000000000000000000000000000000000000000000000000"
}

fun String.isSynthetic(): Boolean = this.matches(syntheticTokenRegex)

fun Struct.Instance.getTokenId() = get<List<*>>("code")
    ?.map { (it as BigInteger).toByte() }
    ?.toByteArray()

fun Struct.Instance.mapToToken(field: String) =
    this.get<Struct.Instance>(field)?.getTokenId()?.toHexString(true)

fun String.mapCodeToken() = Struct.Instance(
    mapOf("code" to this.mapAssetId())
)

fun ByteArray.mapCodeToken() = Struct.Instance(
    mapOf("code" to this.mapAssetId())
)

fun String.mapAssetId() = this.fromHex().mapAssetId()
fun ByteArray.mapAssetId() = this.toList().map { it.toInt().toBigInteger() }

fun String.assetIdFromKey() = this.takeLast(64).addHexPrefix()
fun String.assetIdFromKey(pos: Int): String =
    this.substring(0, this.length - (64 * pos)).assetIdFromKey()

fun String.takeInt32() = uint32.fromHex(this.takeLast(8)).toInt()
fun Any.createAsset(id: String): TokenInfoDto? =
    (this as? List<*>)?.let {
        val s = (it[0] as? ByteArray)?.toString(Charsets.UTF_8)
        val n = (it[1] as? ByteArray)?.toString(Charsets.UTF_8)
        val p = (it[2] as? BigInteger)?.toInt()
        val m = it[3] as? Boolean
        if (s != null && n != null && p != null && m != null)
            TokenInfoDto(id, n, s, p, m) else null
    }

fun RuntimeSnapshot.accountPoolsKey(address: String): String =
    this.metadata.module(Pallete.POOL_XYK.palletName)
        .storage(Storage.ACCOUNT_POOLS.storageName)
        .storageKey(this, address.toAccountId())

fun RuntimeSnapshot.poolTBCReserves(tokenId: ByteArray): String =
    this.metadata.module(Pallete.POOL_TBC.palletName)
        .storage(Storage.RESERVES_COLLATERAL.storageName)
        .storageKey(
            this,
            tokenId.mapCodeToken(),
        )

fun RuntimeSnapshot.reservesKey(baseTokenId: String, tokenId: ByteArray): String =
    this.metadata.module(Pallete.POOL_XYK.palletName)
        .storage(Storage.RESERVES.storageName)
        .storageKey(
            this,
            baseTokenId.mapCodeToken(),
            tokenId.mapCodeToken(),
        )

fun RuntimeSnapshot.poolPropertiesKey(baseTokenId: String, tokenId: ByteArray): String =
    this.metadata.module(Pallete.POOL_XYK.palletName)
        .storage(Storage.PROPERTIES.storageName)
        .storageKey(
            this,
            baseTokenId.mapCodeToken(),
            tokenId.mapCodeToken(),
        )

fun RuntimeSnapshot.poolTotalIssuanceKey(reservesAccountId: ByteArray): String =
    this.metadata.module(Pallete.POOL_XYK.palletName)
        .storage(Storage.TOTAL_ISSUANCES.storageName)
        .storageKey(this, reservesAccountId)

fun RuntimeSnapshot.reservesKeyToken(baseTokenId: String): String =
    this.metadata.module(Pallete.POOL_XYK.palletName)
        .storage(Storage.RESERVES.storageName)
        .storageKey(
            this,
            baseTokenId.mapCodeToken(),
        )

enum class Pallete(val palletName: String) {
    ASSETS("Assets"),
    IROHA_MIGRATION("IrohaMigration"),
    SYSTEM("System"),
    LIQUIDITY_PROXY("LiquidityProxy"),
    POOL_XYK("PoolXYK"),
    POOL_TBC("MulticollateralBondingCurvePool"),
    STAKING("Staking"),
    TRADING_PAIR("TradingPair"),
    UTILITY("Utility"),
    FAUCET("Faucet"),
    Referrals("Referrals"),
    DEX_MANAGER("DEXManager"),
    XSTPool("XSTPool"),
    TOKENS("Tokens"),
    DEMETER_FARMING("DemeterFarmingPlatform"),
    ETH_BRIDGE("EthBridge"),
}

enum class Storage(val storageName: String) {
    ASSET_INFOS("AssetInfos"),
    ACCOUNT("Account"),
    ACCOUNTS("Accounts"),
    PARENT_HASH("ParentHash"),
    RESERVES("Reserves"),
    RESERVES_COLLATERAL("CollateralReserves"),
    LEDGER("Ledger"),
    ACTIVE_ERA("ActiveEra"),
    BONDED("Bonded"),
    UPGRADED_TO_DUAL_REF_COUNT("UpgradedToDualRefCount"),
    ACCOUNT_POOLS("AccountPools"),
    PROPERTIES("Properties"),
    TOTAL_ISSUANCES("TotalIssuances"),
    POOL_PROVIDERS("PoolProviders"),
    REFERRER_BALANCE("ReferrerBalances"),
    REFERRERS("Referrers"),
    REFERRALS("Referrals"),
    DEX_INFOS("DEXInfos"),
    BASE_FEE("BaseFee"),
    USER_INFOS("UserInfos"),
    TOKEN_INFOS("TokenInfos"),
    POOLS("Pools"),
}

enum class Method(val methodName: String) {
    TRANSFER("transfer"),
    MIGRATE("migrate"),
    SWAP("swap"),
    REGISTER("register"),
    INITIALIZE_POOL("initialize_pool"),
    DEPOSIT_LIQUIDITY("deposit_liquidity"),
    WITHDRAW_LIQUIDITY("withdraw_liquidity"),
    BATCH_ALL("batch_all"),
    BATCH("batch"),
    SET_REFERRER("set_referrer"),
    UNRESERVE("unreserve"),
    RESERVE("reserve"),
    TRANSFER_TO_SIDECHAIN("transfer_to_sidechain"),
    DEMETER_REWARDS("get_rewards"),
    DEMETER_STAKE("deposit"),
    DEMETER_UNSTAKE("withdraw"),
    SWAP_TRANSFER_BATCH("swap_transfer_batch"),
}

enum class Events(val eventName: String) {
    EXTRINSIC_SUCCESS("ExtrinsicSuccess"),
    EXTRINSIC_FAILED("ExtrinsicFailed"),
}

enum class Constants(val constantName: String) {
    SS58Prefix("SS58Prefix")
}
