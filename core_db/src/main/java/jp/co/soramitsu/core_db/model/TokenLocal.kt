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

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "tokens")
data class TokenLocal(
    @PrimaryKey val id: String,
    val name: String,
    val symbol: String,
    val precision: Int,
    val isMintable: Boolean,
    val whitelistName: String,
    val isHidable: Boolean,
)

/** The fields that determine which balances to refresh and how to scale them. */
data class TokenBalanceMetadata(
    val id: String,
    val precision: Int,
    val whitelistName: String,
)
