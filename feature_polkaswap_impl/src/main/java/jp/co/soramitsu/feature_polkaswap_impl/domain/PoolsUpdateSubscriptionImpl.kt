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

package jp.co.soramitsu.feature_polkaswap_impl.domain

import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapSubscriptionRepository
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsUpdateSubscription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

class PoolsUpdateSubscriptionImpl(
    private val repository: PolkaswapSubscriptionRepository,
    private val coroutineManager: CoroutineManager,
) : PoolsUpdateSubscription {

    private val pending = MutableStateFlow(true)
    override val isPending = pending.asStateFlow()

    override fun start(): Flow<String> =
        repository
            .subscribeToBasicPools()
            .onEach {
                repository.updateBasicPools()
            }
            .flowOn(coroutineManager.io)

    override suspend fun updateBasicPools() =
        withContext(coroutineManager.io) {
            pending.value = true
            try {
                repository.updateBasicPools()
            } finally {
                // Cancelled from outside, another account was selected: its own read follows.
                if (isActive) pending.value = false
            }
        }

    override fun skip() {
        pending.value = false
    }
}
