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

package jp.co.soramitsu.common.data.network.dto

import com.google.gson.JsonElement
import com.google.gson.annotations.SerializedName
import java.math.BigInteger
import jp.co.soramitsu.common.util.ParseModel

data class SwapFeeDto(
    val amount: BigInteger,
    val route: List<String>? = null,
    // Optional display metadata. An invalid reference must not invalidate the executable quote.
    @SerializedName(value = "amountWithoutImpact", alternate = ["amount_without_impact"])
    val amountWithoutImpact: JsonElement? = null,
) : ParseModel()
