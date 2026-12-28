package jp.co.soramitsu.feature_wallet_impl.domain

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import jp.co.soramitsu.feature_polkaswap_api.domain.interfaces.PoolsInteractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PoolsFeatureStorageManagerTest {
    private val pools = mockk<PoolsInteractor>()
    private val manager = PoolsFeatureStorageManager(pools)

    @Test
    fun `a read before the token list arrived is tried again and ends no subscription`() = runTest {
        every { pools.subscribePoolsChangesOfAccount("owner") } returns flowOf("first")
        var reads = 0
        coEvery { pools.updatePools() } coAnswers {
            // What the read of an account's pools throws while the base token has no known precision.
            if (reads++ < 2) throw IllegalArgumentException("Required value was null.")
        }
        assertEquals(listOf("first"), manager.subscribe("owner").toList())
        assertEquals(3, reads)
    }

    @Test
    fun `a read that keeps failing gives up until the next change`() = runTest {
        every { pools.subscribePoolsChangesOfAccount("owner") } returns flow {
            emit("first"); delay(200_000); emit("second")
        }
        var reads = 0
        coEvery { pools.updatePools() } coAnswers { reads++; if (currentTime < 200_000) throw IllegalStateException("node error") }
        assertEquals(listOf("first", "second"), manager.subscribe("owner").toList())
        assertEquals(7, reads)
    }

    @Test
    fun `cancelling a read cancels the subscription`() = runTest {
        every { pools.subscribePoolsChangesOfAccount("owner") } returns flowOf("first")
        coEvery { pools.updatePools() } throws CancellationException("closed")
        assertTrue(runCatching { manager.subscribe("owner").toList() }.exceptionOrNull() is CancellationException)
        coVerify(exactly = 1) { pools.updatePools() }
    }
}
