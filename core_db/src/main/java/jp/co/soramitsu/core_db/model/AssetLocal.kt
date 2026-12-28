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

package jp.co.soramitsu.core_db.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import java.math.BigDecimal

@Entity(
    tableName = "assets",
    primaryKeys = ["tokenId", "accountAddress"],
    foreignKeys = [
        ForeignKey(
            entity = TokenLocal::class,
            parentColumns = ["id"],
            childColumns = ["tokenId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.NO_ACTION,
        ),
        ForeignKey(
            entity = SoraAccountLocal::class,
            parentColumns = ["substrateAddress"],
            childColumns = ["accountAddress"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.NO_ACTION,
        )
    ]
)
data class AssetLocal(
    val tokenId: String,
    @ColumnInfo(index = true)
    val accountAddress: String,
    val displayAsset: Boolean,
    val position: Int,
    val free: BigDecimal,
    val reserved: BigDecimal,
    val miscFrozen: BigDecimal,
    val feeFrozen: BigDecimal,
    val bonded: BigDecimal,
    val redeemable: BigDecimal,
    val unbonding: BigDecimal,
    @ColumnInfo(defaultValue = "0") val visibility: Boolean = false,
)

/** The amounts of a stored [AssetLocal] row; the person's order, favourite and visibility stay out. */
data class AssetAmountsLocal(
    val tokenId: String,
    val accountAddress: String,
    val free: BigDecimal,
    val reserved: BigDecimal,
    val miscFrozen: BigDecimal,
    val feeFrozen: BigDecimal,
    val bonded: BigDecimal,
    val redeemable: BigDecimal,
    val unbonding: BigDecimal,
) {
    constructor(asset: AssetLocal) : this(
        tokenId = asset.tokenId,
        accountAddress = asset.accountAddress,
        free = asset.free,
        reserved = asset.reserved,
        miscFrozen = asset.miscFrozen,
        feeFrozen = asset.feeFrozen,
        bonded = asset.bonded,
        redeemable = asset.redeemable,
        unbonding = asset.unbonding,
    )
}
