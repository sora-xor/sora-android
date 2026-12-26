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

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import jp.co.soramitsu.androidfoundation.coroutine.CoroutineManager
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PolkaswapSubscriptionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When an empty pool table may be taken for "no pools". */
@OptIn(ExperimentalCoroutinesApi::class)
class PoolsUpdateSubscriptionTest {
    private val repository = mockk<PolkaswapSubscriptionRepository>()

    private fun TestScope.subject() = PoolsUpdateSubscriptionImpl(
        repository,
        mockk<CoroutineManager> { every { io } returns StandardTestDispatcher(testScheduler) },
    )

    @Test fun `the read is pending before it starts, while it runs, and again when it runs again`() = runTest {
        var gate = CompletableDeferred<Unit>()
        coEvery { repository.updateBasicPools() } coAnswers { gate.await() }
        val subject = subject()
        assertTrue(subject.isPending.value)
        repeat(2) {
            gate = CompletableDeferred()
            val run = launch { subject.updateBasicPools() }
            runCurrent(); assertTrue(subject.isPending.value)
            gate.complete(Unit); run.join(); assertFalse(subject.isPending.value)
        }
    }

    @Test fun `a read that fails is over, and its failure still reaches the caller`() = runTest {
        coEvery { repository.updateBasicPools() } throws IOException("offline")
        val subject = subject()
        assertTrue(runCatching { subject.updateBasicPools() }.exceptionOrNull() is IOException)
        assertFalse(subject.isPending.value)
    }

    @Test fun `a read that times out by itself is over`() = runTest {
        coEvery { repository.updateBasicPools() } coAnswers { withTimeout(10) { awaitCancellation() } }
        val subject = subject()
        assertTrue(runCatching { subject.updateBasicPools() }.isFailure)
        assertFalse(subject.isPending.value)
    }

    @Test fun `a read cancelled for another account stays pending for that account's read`() = runTest {
        coEvery { repository.updateBasicPools() } coAnswers { awaitCancellation() }
        val subject = subject()
        val run = launch { subject.updateBasicPools() }
        runCurrent(); run.cancelAndJoin()
        assertTrue(subject.isPending.value)
    }

    @Test fun `a read that will not come is not waited for`() = runTest {
        val subject = subject(); subject.skip()
        assertFalse(subject.isPending.value)
    }
}
