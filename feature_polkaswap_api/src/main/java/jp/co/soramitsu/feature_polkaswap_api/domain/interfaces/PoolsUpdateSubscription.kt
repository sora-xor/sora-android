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

package jp.co.soramitsu.feature_polkaswap_api.domain.interfaces

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface PoolsUpdateSubscription {
    /**
     * True until [updateBasicPools] has ended in this session, well or not, and again while it
     * runs. Only once it is false does an empty pool table mean that there are no pools.
     */
    val isPending: StateFlow<Boolean>

    fun start(): Flow<String>
    suspend fun updateBasicPools()

    /** [updateBasicPools] will not be called: what comes before it failed. */
    fun skip()
}
