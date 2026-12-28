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

package jp.co.soramitsu.feature_wallet_impl.domain

import javax.inject.Inject
import jp.co.soramitsu.common.domain.SingleFeatureStorageManager
import jp.co.soramitsu.common.logger.WalletDiagnostics
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onEach

class PoolsFeatureStorageManager @Inject constructor(
    private val poolsInteractor: PoolsInteractor
) : SingleFeatureStorageManager {

    override fun subscribe(address: String): Flow<String> {
        return poolsInteractor.subscribePoolsChangesOfAccount(address)
            .debounce(700)
            .onEach { readPools() }
    }

    /**
     * A read that fails leaves the stored pools as they are, and must not end the wallet's other
     * subscriptions with it. On a first launch it can come before the token list, without which no
     * amount has a scale, and no pool need change for a long time after: it is tried again.
     */
    private suspend fun readPools() {
        for (wait in RETRY_DELAYS_MS + null) {
            try {
                return poolsInteractor.updatePools()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                WalletDiagnostics.recordException(error)
            }
            delay(wait ?: return)
        }
    }

    private companion object {
        val RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 10_000L, 20_000L, 40_000L)
    }
}
