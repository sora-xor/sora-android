package jp.co.soramitsu.feature_blockexplorer_impl.data

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import jp.co.soramitsu.feature_blockexplorer_api.data.PiValidatedHistoryCache
import jp.co.soramitsu.feature_blockexplorer_api.data.PolkaswapIndexerClient
import jp.co.soramitsu.sora.substrate.substrate.Sora2SubmissionDetailsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityRemovalListenerTest {
    private val details = mockk<Sora2SubmissionDetailsStore>(relaxed = true)
    private val history = mockk<PiValidatedHistoryCache>(relaxed = true)
    private val indexer = mockk<PolkaswapIndexerClient>(relaxed = true)
    private val listener = ActivityRemovalListener(details, history, indexer)

    @Test
    fun `a removal clears all three stores and none of them can stop it`() = runTest {
        coEvery { details.retainWallets(any()) } throws IOException("disk")
        coEvery { history.retainAccounts(any()) } throws IllegalStateException("damaged")

        listener.walletsRemoved(setOf("cnKept"))

        coVerify(exactly = 1) { details.retainWallets(setOf("cnKept")) }
        coVerify(exactly = 1) { history.retainAccounts(setOf("cnKept")) }
        coVerify(exactly = 1) { indexer.retainAccounts(setOf("cnKept")) }
    }

    @Test
    fun `a cancelled removal stays cancelled`() = runTest {
        coEvery { history.retainAccounts(any()) } throws CancellationException("stopped")
        assertTrue(runCatching { listener.walletsRemoved(emptySet()) }.exceptionOrNull() is CancellationException)
    }
}
