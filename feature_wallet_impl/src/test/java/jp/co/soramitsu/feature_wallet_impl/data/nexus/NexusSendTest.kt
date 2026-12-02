package jp.co.soramitsu.feature_wallet_impl.data.nexus

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import jp.co.soramitsu.common.account.SoraAccount
import jp.co.soramitsu.common.account.WalletMutationCoordinator
import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.NexusAssetBalance
import jp.co.soramitsu.common.nexus.NexusAssetDefinition
import jp.co.soramitsu.common.nexus.NexusNetworks
import jp.co.soramitsu.common.nexus.NexusSubmissionPayload
import jp.co.soramitsu.common.nexus.NexusSubmissionReceipt
import jp.co.soramitsu.common.nexus.NexusToriiClient
import jp.co.soramitsu.common.nexus.NexusToriiException
import jp.co.soramitsu.common.nexus.NexusToriiFailureCategory
import jp.co.soramitsu.common.nexus.NexusTransactionStatus
import jp.co.soramitsu.common.nexus.NexusTransactionStatusValue
import jp.co.soramitsu.common.nexus.NexusTransferHistoryItem
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import jp.co.soramitsu.common.nexus.WalletNetworkId
import jp.co.soramitsu.common.presentation.WalletIssue
import jp.co.soramitsu.common.presentation.walletIssue
import jp.co.soramitsu.core_db.AppDatabase
import jp.co.soramitsu.core_db.dao.WalletIdentityDao
import jp.co.soramitsu.core_db.model.NetworkAccountLocal
import jp.co.soramitsu.core_db.model.PendingNetworkTransactionLocal
import jp.co.soramitsu.core_db.model.WalletIdentityLocal
import jp.co.soramitsu.core_db.model.WalletMigrationIds
import jp.co.soramitsu.core_db.model.WalletMigrationJournalLocal
import jp.co.soramitsu.feature_account_api.domain.interfaces.UserRepository
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureManager
import jp.co.soramitsu.feature_blockexplorer_api.data.ProductionFeatureState
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.CHECKING
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.EXPIRED
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.PREPARING
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.RECEIVED
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.REJECTED
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.SENDING
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.SIGNING
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.SUCCEEDED
import jp.co.soramitsu.feature_wallet_impl.data.nexus.NexusSendStage.UNKNOWN
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * From Confirm to the end of a Taira transfer, on virtual time: what is told, when, and what the
 * journal and the network see meanwhile.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NexusSendTest {

    // Success.

    @Test
    fun `a status read says success while the submit call still hangs`() = send {
        submit = { awaitCancellation() }
        statusAt(600) { applied() }

        confirm()
        advanceTimeBy(649)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING), stages)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertEquals(650L, toldAt.getValue(SUCCEEDED))
        // Journaled at once, with the call still out.
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
        assertFalse(row.submissionIsAmbiguous)
        assertEquals(1, submits)
        // No read of it is made any more.
        val reads = statusReads
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(reads, statusReads)
    }

    @Test
    fun `the submit call says success while every status read fails`() = send {
        submit = { delay(1_234); receipt() }
        status = { throw NexusToriiException("NEXUS_HTTP_500", httpStatus = 500) }

        confirm()
        advanceTimeBy(1_235)
        runCurrent()

        assertEquals(listOf(PREPARING, SIGNING, SENDING, SUCCEEDED), stages)
        assertEquals(1_234L, toldAt.getValue(SUCCEEDED))
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
        assertTrue(statusReads in 4..6)
    }

    @Test
    fun `success is told before its journal row is written`() = send {
        submit = { receipt() }
        val journal = CompletableDeferred<Unit>()
        beforeUpdate = { state -> if (state == "COMMITTED_PENDING_RECONCILIATION") journal.await() }

        confirm()
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertEquals("SIGNED", row.state)

        journal.complete(Unit)
        runCurrent()
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
    }

    @Test
    fun `a submit call that fails after success changes nothing`() = send {
        submit = { delay(2_000); throw lost() }
        statusAt(150) { applied() }

        confirm()
        advanceTimeBy(151)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())

        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertTrue(CHECKING !in stages)
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
    }

    // A failed submit call.

    @Test
    fun `a submit call that fails after the bytes left is checked on and a late success wins`() = send {
        submit = { delay(300); throw lost() }
        statusAt(2_000) { applied() }

        confirm()
        advanceTimeBy(301)
        runCurrent()
        assertEquals(CHECKING, stages.last())
        assertEquals("UNKNOWN", row.state)
        assertTrue(row.submissionIsAmbiguous)

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING, CHECKING, SUCCEEDED), stages)
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
        assertFalse(row.submissionIsAmbiguous)
        assertEquals(1, submits)
        coVerify(exactly = 1) { signer.sign(any(), any()) }
    }

    @Test
    fun `an invalid receipt proves nothing and is checked on`() = send {
        submit = { receipt().let { it.copy(payload = it.payload.copy(submittedAtMillis = 0)) } }

        confirm()
        runCurrent()
        assertEquals(CHECKING, stages.last())
        assertEquals("UNKNOWN", row.state)
    }

    @Test
    fun `a transfer nobody answers for is unknown only once it can no longer be included`() = send {
        submit = { delay(300); throw lost() }

        confirm()
        // Signed 10 s after its draft: 90 s of its 100 are left, and 20 for the clocks.
        advanceTimeBy(109_999)
        runCurrent()
        assertEquals(CHECKING, stages.last())

        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING, CHECKING, UNKNOWN), stages)
        assertEquals("UNKNOWN", row.state)
        assertEquals(1, submits)
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 1) { dao.insertPendingTransaction(any()) }
    }

    @Test
    fun `a transfer the node itself refused is looked for another 20 s`() = send {
        submit = { delay(300); throw refusal() }
        confirm()
        advanceTimeBy(20_299)
        runCurrent()
        assertEquals(CHECKING, stages.last())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING, CHECKING, UNKNOWN), stages)
        assertEquals("UNKNOWN", row.state)
        assertEquals(1, submits)
    }

    @Test
    fun `a refused transfer the node knows all the same is followed for its whole life`() = send {
        // The read that knows it comes before the refusal in one send and after it in the other.
        for (known in listOf(150L, 5_000L)) {
            submit = { delay(300); throw refusal() }
            statusAt(known) { status("Queued", from = "queue") }
            stages.clear()
            confirm()
            advanceTimeBy(109_990)
            runCurrent()
            assertEquals(CHECKING, stages.last())
            advanceTimeBy(20)
            runCurrent()
            assertEquals(UNKNOWN, stages.last())
            advanceTimeBy(120_000)
            runCurrent()
        }
    }

    @Test
    fun `who answered a submit call that failed`() {
        fun failed(code: String, status: Int?, category: NexusToriiFailureCategory) =
            NexusToriiException(code, status, submissionMayHaveReachedTorii = true, category = category)
        val http = NexusToriiFailureCategory.HTTP
        val protocol = NexusToriiFailureCategory.PROTOCOL
        val node = listOf(
            refusal(),
            failed("TAIRA_SUBMIT_AND_WAIT_FAILED", 503, protocol),
            failed("TAIRA_SUBMIT_AND_WAIT_INVALID", null, protocol),
            failed("NEXUS_MCP_ERROR_-32000", null, protocol),
            failed("NEXUS_MCP_HTTP_500", 500, http),
            failed("NEXUS_HTTP_400", 400, http),
            failed("NEXUS_TRANSACTION_HASH_MISMATCH", null, NexusToriiFailureCategory.VALIDATION),
            failed("NEXUS_INVALID_RESPONSE", null, NexusToriiFailureCategory.VALIDATION),
            IllegalStateException("NEXUS_RECEIPT_INVALID"),
        )
        for (error in node) assertTrue(error.message, error.isAnsweredByNode())
        val nobody = listOf(
            lost(),
            failed("NEXUS_HTTP_502", 502, http),
            failed("NEXUS_HTTP_504", 504, http),
            failed("NEXUS_PUBLIC_INGRESS_UNAVAILABLE", 503, NexusToriiFailureCategory.DEPLOYMENT_HEALTH),
            CancellationException("gone"),
            OutOfMemoryError(),
        )
        for (error in nobody) assertFalse(error.message, error.isAnsweredByNode())
    }

    @Test
    fun `a submit call still out at the end of its life can yet bring the answer`() = send {
        submit = { delay(130_000); receipt() }

        confirm()
        advanceTimeBy(125_000)
        runCurrent()
        assertEquals(SENDING, stages.last())

        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
    }

    @Test
    fun `an answer found after giving up still shows`() = send {
        submit = { delay(300); throw lost() }
        proofsSucceed(millis = 112_000)

        confirm()
        advanceTimeBy(115_000)
        runCurrent()

        assertEquals(listOf(PREPARING, SIGNING, SENDING, CHECKING, UNKNOWN, SUCCEEDED), stages)
        assertEquals("FINALIZED", row.state)
    }

    // What is not an end.

    @Test
    fun `only what the network resolved from its own state for every lane ends a transfer`() {
        fun verdict(kind: String, from: String = "state", scope: String = "global", height: Long? = 7, hash: String = HASH) =
            status(kind, from, scope, height, hash).verdictFor(HASH)

        assertEquals(NexusStatusVerdict.SUCCEEDED, verdict("Applied"))
        assertEquals(NexusStatusVerdict.REJECTED, verdict("Rejected"))
        assertEquals(NexusStatusVerdict.EXPIRED, verdict("Expired"))
        for (kind in listOf("Applied", "Expired", "Rejected", "Committed")) {
            assertEquals(kind, NexusStatusVerdict.PROGRESS, verdict(kind, from = "cache"))
            assertEquals(kind, NexusStatusVerdict.PROGRESS, verdict(kind, from = "queue"))
            assertEquals(kind, NexusStatusVerdict.PROGRESS, verdict(kind, scope = "local"))
            assertEquals(kind, NexusStatusVerdict.UNRELATED, verdict(kind, hash = OTHER_HASH))
        }
        assertEquals(NexusStatusVerdict.PROGRESS, verdict("Applied", height = 0))
        assertEquals(NexusStatusVerdict.PROGRESS, verdict("Applied", height = null))
        for (kind in listOf("Committed", "Approved", "Queued", "Pending", "SomethingNew")) {
            assertEquals(kind, NexusStatusVerdict.PROGRESS, verdict(kind))
        }
        // The hash as Torii may write it is the same hash.
        assertEquals(NexusStatusVerdict.SUCCEEDED, verdict("Applied", hash = HASH.uppercase()))
    }

    @Test
    fun `cached ends, Committed and another lane's word are progress, another hash is nothing`() = send {
        submit = { awaitCancellation() }
        status = { status("Applied", hash = OTHER_HASH) }
        confirm()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(SENDING, stages.last())

        val weak = listOf(
            status("Expired", from = "cache"), status("Applied", from = "cache"), status("Committed"),
            status("Rejected", scope = "local"), status("Queued", from = "queue"),
        )
        for (answer in weak) {
            status = { answer }
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(listOf(PREPARING, SIGNING, SENDING, RECEIVED), stages)
            assertEquals("SIGNED", row.state)
        }

        status = { applied() }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
    }

    @Test
    fun `a rejection from the network's state ends it`() = send {
        submit = { awaitCancellation() }
        statusAt(400) { status("Rejected", height = null) }
        confirm()
        advanceTimeBy(700)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING, REJECTED), stages)
        assertEquals("REJECTED", row.state)
    }

    @Test
    fun `a transfer that expired in the network's state ends as expired`() = send {
        submit = { delay(200); throw lost() }
        statusAt(400) { status("Expired", height = null) }
        confirm()
        advanceTimeBy(700)
        runCurrent()
        assertEquals(listOf(PREPARING, SIGNING, SENDING, CHECKING, EXPIRED), stages)
        assertEquals("REJECTED", row.state)
        // Nothing is proven about it any more.
        advanceTimeBy(60_000)
        coVerify(exactly = 0) { finalityReader.finalizedCheckpoint(any()) }
    }

    @Test
    fun `steps only go forward`() {
        val order = NexusSendStage.entries
        for (from in order) for (to in order) {
            val expected = !from.isSettled && to.ordinal > from.ordinal
            assertEquals("$from to $to", expected, to.follows(from))
        }
        // Nobody could say, and then the network does.
        assertTrue(SUCCEEDED.follows(UNKNOWN) && REJECTED.follows(UNKNOWN) && EXPIRED.follows(UNKNOWN))
        assertFalse(SENDING.follows(CHECKING) || RECEIVED.follows(CHECKING))
    }

    // Reads.

    @Test
    fun `status is read first after 150 ms, then every 250 ms, 500 ms after ten seconds and 1 s after thirty`() = send {
        submit = { awaitCancellation() }
        confirm()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(listOf(150L, 400L, 650L), readTimes.take(3))
        val gaps = readTimes.zipWithNext { a, b -> a to b - a }
        for ((at, gap) in gaps) {
            val expected = if (at < 10_000) 250L else if (at < 30_000) 500L else 1_000L
            assertEquals("after $at", expected, gap)
        }
    }

    @Test
    fun `reads never overlap and a slow one is followed after a short pause`() = send {
        submit = { awaitCancellation() }
        status = { delay(900); throw NexusToriiException("NEXUS_HTTP_404", httpStatus = 404) }
        confirm()
        advanceTimeBy(5_000)
        runCurrent()

        assertEquals(1, mostReadsAtOnce)
        assertEquals(listOf(150L, 1_100L, 2_050L), readTimes.take(3))
    }

    @Test
    fun `a read that hangs takes five seconds at most and the end of its life is kept`() = send {
        submit = { delay(300); throw lost() }
        status = { awaitCancellation() }
        confirm()
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(1, mostReadsAtOnce)
        assertEquals(listOf(150L, 5_200L, 10_250L), readTimes)

        advanceTimeBy(98_000)
        runCurrent()
        assertEquals(UNKNOWN, stages.last())
        assertEquals(110_000L, toldAt.getValue(UNKNOWN))
    }

    // The proofs behind a success.

    @Test
    fun `the journal's proofs run after success and end the row, and nobody waits for them`() = send {
        submit = { receipt() }
        val proof = CompletableDeferred<Unit>()
        proofsSucceed()
        coEvery { finalityReader.finalizedCheckpoint(NexusNetworks.taira) } coAnswers {
            proof.await()
            checkpoint()
        }

        confirm()
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertEquals("COMMITTED_PENDING_RECONCILIATION", results.last()?.state)
        assertTrue(watching.isActive)

        proof.complete(Unit)
        runCurrent()
        assertEquals("FINALIZED", row.state)
        assertEquals("FINALIZED", results.last()?.state)
        assertEquals(1, stages.count { it == SUCCEEDED })
        assertFalse(watching.isActive)
        verify(exactly = 1) { recoveryScheduler.kickAfterJournal() }
    }

    @Test
    fun `the proofs wait for the submit call, and recovery leaves the row alone until then`() = send {
        val call = CompletableDeferred<Unit>()
        submit = { call.await(); throw lost() }
        statusAt(150) { applied() }
        proofsSucceed()

        confirm()
        advanceTimeBy(200)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertTrue(submissionActivity.isActive(row.localId))
        assertTrue(runCatching { coordinator.reconcile(row.localId) }.isFailure)
        coVerify(exactly = 0) { finalityReader.finalizedCheckpoint(any()) }
        verify(exactly = 0) { recoveryScheduler.kickAfterJournal() }

        call.complete(Unit)
        runCurrent()
        assertFalse(submissionActivity.isActive(row.localId))
        assertEquals("FINALIZED", row.state)
        verify(exactly = 1) { recoveryScheduler.kickAfterJournal() }
    }

    @Test
    fun `closing the screen after the hand-over stops nothing`() = send {
        submit = { delay(2_000); receipt() }
        proofsSucceed()

        confirm()
        advanceTimeBy(500)
        runCurrent()
        assertEquals(SENDING, stages.last())
        watching.cancelAndJoin()

        advanceTimeBy(1_600)
        runCurrent()
        assertEquals(SENDING, stages.last())
        assertEquals("FINALIZED", row.state)
        assertEquals(1, submits)
        assertFalse(submissionActivity.isActive(row.localId))
    }

    @Test
    fun `proofs that fail leave the success as it is`() = send {
        submit = { receipt() }
        coEvery { finalityReader.finalizedCheckpoint(NexusNetworks.taira) } throws IllegalStateException("TAIRA_HTTP_409")
        status = { applied() }

        confirm()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())
        assertEquals("COMMITTED_PENDING_RECONCILIATION", row.state)
        assertFalse(watching.isActive)
    }

    // The lock.

    @Test
    fun `the lock is free while the network is waited for after the hand-over`() = send {
        submit = { awaitCancellation() }
        confirm()
        runCurrent()
        assertEquals(SENDING, stages.last())

        var entered = false
        launch { WalletMutationCoordinator.withLock { entered = true } }
        runCurrent()
        assertTrue(entered)
        // The row keeps its wallet from being removed, and recovery from touching it.
        assertEquals("SIGNED", row.state)
        assertTrue(submissionActivity.isActive(row.localId))
    }

    @Test
    fun `nothing is asked of the network inside the lock on Taira`() = send {
        submit = { awaitCancellation() }
        prepare()
        val asked = mutableListOf<String>()
        coEvery { torii.resolveXorDefinition(any()) } coAnswers { asked += "definition"; definition() }
        coEvery { torii.getPinnedXorBalance(any(), any()) } coAnswers { asked += "balance"; balance() }
        coEvery { signer.quote(any()) } coAnswers { asked += "quote"; quote }
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            assertEquals(setOf("definition", "balance", "quote"), asked.toSet())
            journal(firstArg())
        }
        onSign = { assertEquals(3, asked.size) }

        confirmPrepared()
        runCurrent()
        assertEquals(SENDING, stages.last())
        assertEquals(listOf("definition", "quote", "balance"), asked)
    }

    @Test
    fun `the round after Confirm is asked for at once`() = send {
        prepare()
        var atOnce = 0
        var most = 0
        suspend fun <T> read(value: T): T {
            atOnce += 1
            most = maxOf(most, atOnce)
            delay(80)
            atOnce -= 1
            return value
        }
        coEvery { torii.resolveXorDefinition(any()) } coAnswers { read(definition()) }
        coEvery { torii.getPinnedXorBalance(any(), any()) } coAnswers { read(balance()) }
        coEvery { signer.quote(any()) } coAnswers { read(quote) }
        submit = { awaitCancellation() }

        val before = currentTime
        confirmPrepared()
        advanceTimeBy(81)
        runCurrent()
        assertEquals(3, most)
        assertEquals(before + 80, toldAt.getValue(SENDING))
    }

    @Test
    fun `a network that does not answer gives the draft back after 25 s and its reads are given up`() = send {
        prepare()
        var givenUp = 0
        suspend fun hang(): Nothing = try { awaitCancellation() } finally { givenUp += 1 }
        coEvery { torii.resolveXorDefinition(any()) } coAnswers { hang() }
        coEvery { torii.getPinnedXorBalance(any(), any()) } coAnswers { hang() }
        coEvery { signer.quote(any()) } coAnswers { hang() }

        confirmPrepared()
        advanceTimeBy(24_999)
        runCurrent()
        assertEquals(listOf(PREPARING), stages)
        assertNull(failure)

        advanceTimeBy(2)
        runCurrent()
        assertTrue(failure is NexusNotSubmittedException)
        assertEquals("NEXUS_NETWORK_TIMEOUT", failure?.message)
        assertEquals(WalletIssue.CONNECTION, walletIssue(checkNotNull(failure?.message)))
        assertEquals(3, givenUp)
        assertEquals(0, submits)
        assertFalse(coordinator.isSending(WALLET_ID, WalletNetworkId.TAIRA))
        coVerify(exactly = 0) { signer.sign(any(), any()) }
    }

    @Test
    fun `leaving while the network is asked gives up the reads and sends nothing`() = send {
        prepare()
        var givenUp = 0
        coEvery { signer.quote(any()) } coAnswers { try { awaitCancellation() } finally { givenUp += 1 } }
        confirmPrepared()
        runCurrent()
        watching.cancelAndJoin()
        assertEquals(1, givenUp)
        assertEquals(0, submits)
        assertFalse(coordinator.isSending(WALLET_ID, WalletNetworkId.TAIRA))
    }

    @Test
    fun `another transfer is neither reviewed nor sent while one is on its way`() = send {
        val call = CompletableDeferred<Unit>()
        submit = { call.await(); receipt() }
        prepare()
        val first = prepared
        prepare()
        val second = prepared
        prepared = first
        confirmPrepared()
        runCurrent()
        assertTrue(coordinator.isSending(WALLET_ID, WalletNetworkId.TAIRA))
        // Also once its screen is closed.
        watching.cancelAndJoin()

        val review = runCatching {
            coordinator.prepare(NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, account().address, "1"))
        }.exceptionOrNull()
        assertEquals(NEXUS_SEND_UNDER_WAY, review?.message)
        val confirmed = runCatching { coordinator.send(second).collect { } }.exceptionOrNull()
        assertTrue(confirmed is NexusNotSubmittedException)
        assertEquals(NEXUS_SEND_UNDER_WAY, confirmed?.message)
        // It is shown as the earlier transfer that is still being checked.
        assertEquals(WalletIssue.RECOVERY, walletIssue(NEXUS_SEND_UNDER_WAY))
        assertEquals(1, submits)

        call.complete(Unit)
        runCurrent()
        assertFalse(coordinator.isSending(WALLET_ID, WalletNetworkId.TAIRA))
        prepare()
    }

    @Test
    fun `the journal's times never go back although the clock does`() = send {
        val ahead = System.currentTimeMillis() + 3_600_000
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            journal(firstArg<PendingNetworkTransactionLocal>().copy(updatedAt = ahead))
        }
        submit = { receipt() }
        proofsSucceed()
        confirm()
        runCurrent()
        assertEquals("FINALIZED", row.state)
        assertEquals(ahead, row.updatedAt)
    }

    @Test
    fun `one send asks the network for exactly this`() = send {
        submit = { delay(390); receipt() }
        proofsSucceed()
        prepare()
        coVerify(exactly = 1) { torii.health(any()) }
        coVerify(exactly = 1) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 1) { torii.getPinnedXorBalance(any(), any()) }
        coVerify(exactly = 1) { signer.quote(any()) }

        confirmPrepared()
        advanceTimeBy(395)
        runCurrent()

        assertEquals("FINALIZED", row.state)
        coVerify(exactly = 1) { torii.health(any()) }
        coVerify(exactly = 2) { torii.resolveXorDefinition(any()) }
        coVerify(exactly = 2) { torii.getPinnedXorBalance(any(), any()) }
        coVerify(exactly = 0) { torii.getXorBalance(any(), any()) }
        coVerify(exactly = 2) { signer.quote(any()) }
        coVerify(exactly = 1) { signer.sign(any(), any()) }
        coVerify(exactly = 1) { torii.submit(any(), any(), any()) }
        // Beside the submit at 150 ms, and the one of the proofs.
        assertEquals(2, statusReads)
        coVerify(exactly = 1) { finalityReader.finalizedCheckpoint(any()) }
        coVerify(exactly = 1) { torii.getAssetBalanceByDefinition(any(), any(), any()) }
        coVerify(exactly = 1) { torii.hasAuthoritativeCommittedTransaction(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { torii.committedXorTransfersForHash(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `warming opens the connections and takes no answer for anything`() = send {
        coEvery { torii.health(any()) } throws NexusToriiException("NEXUS_NETWORK_IO")
        coordinator.warm(WalletNetworkId.TAIRA)
        coVerify(exactly = 4) { torii.health(NexusNetworks.taira) }
        coordinator.warm(WalletNetworkId.MINAMOTO)
        coVerify(exactly = 4) { torii.health(any()) }
    }

    // What stops a send before its bytes leave.

    @Test
    fun `a changed fee, balance, definition or draft is refused and nothing leaves`() {
        refused("NEXUS_QUOTE_CHANGED") { coEvery { signer.quote(any()) } returns quote.copy(fee = "0.2") }
        refused("NEXUS_QUOTE_CHANGED") { coEvery { signer.quote(any()) } returns quote.copy(quoteIdentity = "other") }
        refused("NEXUS_BALANCE_CHANGED") {
            coEvery { torii.getPinnedXorBalance(any(), any()) } returns balance("1.05")
        }
        refused("NEXUS_ASSET_DEFINITION_CHANGED") {
            coEvery { torii.resolveXorDefinition(any()) } returns definition().copy(id = "5TEAJqbb8oEPmLncoNiMRbLEK6tw")
        }
        refused("NEXUS_ASSET_DEFINITION_CHANGED") {
            coEvery { torii.getPinnedXorBalance(any(), any()) } returns
                balance().copy(asset = "5TEAJqbb8oEPmLncoNiMRbLEK6tw")
        }
        refused("TAIRA_QUOTE_EXPIRED") { coEvery { signer.quote(any()) } throws IllegalStateException("TAIRA_QUOTE_EXPIRED") }
        refused("TAIRA_QUOTE_EXPIRED", signed = true) { onSign = { error("TAIRA_QUOTE_EXPIRED") } }
        refused("NEXUS_INVALID_TRANSACTION_HASH", signed = true) { signedHash = "0".repeat(64) }
        refused("NEXUS_TRANSACTION_TOO_LARGE", signed = true) { signedBytes = ByteArray(2 * 1024 * 1024 + 1) { 1 } }
        refused("NEXUS_EMPTY_SIGNED_TRANSACTION", signed = true) { signedBytes = ByteArray(0) }
    }

    @Test
    fun `a switch, a kill switch, a removal, an unreadable journal or recovery is refused and nothing leaves`() {
        refused("NEXUS_SELECTED_WALLET_CHANGED") {
            coEvery { userRepository.getCurSoraAccount() } returns SoraAccount("cnOther", "Other")
        }
        refused("NEXUS_SEND_DISABLED") {
            coEvery { featureManager.getStateForNetwork(any()) } returns features().copy(nexusAvailable = false)
        }
        refused("WALLET_DELETION_ACTIVE") { coEvery { dao.hasActiveDeletionOperation() } returns true }
        refused("NEXUS_WALLET_IDENTITY_MISSING") { coEvery { dao.getWallet(any()) } returns null }
        refused("NEXUS_NETWORK_ACCOUNT_MISSING") { coEvery { dao.getNetworkAccount(any(), any()) } returns null }
        refused("NEXUS_ACCOUNT_CHANGED") {
            coEvery { dao.getNetworkAccount(any(), any()) } returns account(2)
        }
        refused("PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED") {
            coEvery { dao.countPendingTransactionsRequiringChainRecovery() } returns 1
        }
        refused("NEXUS_SIGNER_NOT_QUALIFIED") { every { signer.isQualifiedFor(any()) } returns false }
        refused("NEXUS_FINALITY_READER_NOT_QUALIFIED") { every { finalityReader.isQualifiedFor(any()) } returns false }
        refused("the journal is unreadable", signed = true) {
            coEvery { dao.insertPendingTransaction(any()) } throws IllegalStateException("the journal is unreadable")
        }
    }

    @Test
    fun `what happens while it is signed is refused at the hand-over and journaled as never sent`() {
        val meanwhile = mapOf<String, SendFixture.() -> Unit>(
            "NEXUS_SELECTED_WALLET_CHANGED" to {
                coEvery { userRepository.getCurSoraAccount() } returns SoraAccount("cnOther", "Other")
            },
            "NEXUS_SEND_DISABLED" to {
                coEvery { featureManager.getStateForNetwork(any()) } returns features().copy(tairaVisible = false)
            },
            "WALLET_DELETION_ACTIVE" to { coEvery { dao.hasActiveDeletionOperation() } returns true },
            "PENDING_TRANSACTION_CHAIN_IDENTITY_RECOVERY_REQUIRED" to {
                coEvery { dao.countPendingTransactionsRequiringChainRecovery() } returns 1
            },
        )
        for ((code, change) in meanwhile) {
            refused(code, signed = true) {
                coEvery { dao.insertPendingTransaction(any()) } coAnswers {
                    journal(firstArg())
                    change()
                }
                afterwards = {
                    assertEquals(code, "REJECTED", row.state)
                    assertFalse(row.submissionIsAmbiguous)
                    assertFalse(submissionActivity.isActive(row.localId))
                    assertTrue(signedBytes.all { it == 0.toByte() })
                }
            }
        }
    }

    @Test
    fun `leaving before the hand-over sends nothing and journals it as never sent`() = send {
        prepare()
        val journaled = CompletableDeferred<Unit>()
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            journal(firstArg())
            journaled.complete(Unit)
            awaitCancellation()
        }
        confirmPrepared()
        runCurrent()
        assertTrue(journaled.isCompleted)
        watching.cancelAndJoin()
        runCurrent()
        assertEquals(0, submits)
        assertTrue(signedBytes.all { it == 0.toByte() })
        assertFalse(submissionActivity.isActive(row.localId))
    }

    @Test
    fun `leaving between the journal and the hand-over sends nothing`() = send {
        prepare()
        // The lock is held by someone else once the row is journaled, and the send is left meanwhile.
        val release = CompletableDeferred<Unit>()
        var holder: Job? = null
        coEvery { dao.insertPendingTransaction(any()) } coAnswers {
            journal(firstArg())
            holder = this@send.launchNow { WalletMutationCoordinator.withLock { release.await() } }
        }
        confirmPrepared()
        runCurrent()
        assertEquals("SIGNED", row.state)
        watching.cancel()
        release.complete(Unit)
        runCurrent()
        holder?.join()
        watching.join()
        assertEquals(0, submits)
        assertEquals("REJECTED", row.state)
        assertFalse(submissionActivity.isActive(row.localId))
    }

    @Test
    fun `a confirmation is used once`() = send {
        submit = { receipt() }
        confirm()
        runCurrent()
        assertEquals(SUCCEEDED, stages.last())

        val again = runCatching { coordinator.send(prepared).collect { } }.exceptionOrNull()
        assertEquals("NEXUS_CONFIRMATION_ALREADY_SUBMITTED", again?.message)
        assertFalse(again is NexusNotSubmittedException)
        assertEquals(1, submits)
    }

    @Test
    fun `a submit call that never began is a transfer that was not sent`() = send {
        submit = { throw NexusToriiException("NEXUS_NETWORK_IO", submissionMayHaveReachedTorii = false) }
        confirm()
        runCurrent()
        assertTrue(failure is NexusNotSubmittedException)
        assertEquals("NEXUS_NETWORK_IO", failure?.message)
        assertEquals("REJECTED", row.state)
        assertFalse(submissionActivity.isActive(row.localId))
    }

    @Test
    fun `the signed bytes are wiped when the call is over`() = send {
        val call = CompletableDeferred<Unit>()
        submit = { call.await(); receipt() }
        confirm()
        runCurrent()
        assertTrue(signedBytes.any { it != 0.toByte() })
        call.complete(Unit)
        runCurrent()
        assertTrue(signedBytes.all { it == 0.toByte() })
    }

    @Test
    fun `a signature that names no expiry is followed for a whole life from now`() {
        val timing = NexusSendTiming(wallMillis = { 1_000_000 }, monotonicMillis = { 0 })
        assertEquals(120_000L, timing.lifeMillis(null))
        assertEquals(60_000L, timing.lifeMillis(1_040_000))
        assertEquals(0L, timing.lifeMillis(900_000))
        // A clock that jumped does not make it follow for ever.
        assertEquals(120_000L, timing.lifeMillis(9_000_000))
    }

    private fun refused(code: String, signed: Boolean = false, change: suspend SendFixture.() -> Unit) = send {
        prepare()
        change()
        confirmPrepared()
        runCurrent()
        advanceTimeBy(200)
        runCurrent()
        assertTrue("$code: $failure", failure is NexusNotSubmittedException)
        assertEquals(code, failure?.message)
        assertEquals(code, 0, submits)
        assertEquals(code, 0, statusReads)
        assertTrue(code, stages.none { it.isHandedOver })
        if (!signed) {
            coVerify(exactly = 0) { signer.sign(any(), any()) }
            coVerify(exactly = 0) { dao.insertPendingTransaction(any()) }
        }
        afterwards()
    }

    private fun send(block: suspend SendFixture.() -> Unit) = runTest { SendFixture(this).block() }

    /** A wallet with 10 test XOR, a network that answers as it is told, and a journal of one row. */
    private class SendFixture(private val scope: TestScope) {
        val database = mockk<AppDatabase>()
        val dao = mockk<WalletIdentityDao>()
        val userRepository = mockk<UserRepository>()
        val torii = mockk<NexusToriiClient>()
        val signer = mockk<NexusTransactionSigner>()
        val finalityReader = mockk<NexusFinalityReader>()
        val featureManager = mockk<ProductionFeatureManager>()
        val recoveryScheduler = mockk<NexusPendingRecoveryScheduler>(relaxed = true)
        val submissionActivity = NexusSubmissionActivityRegistry()

        /** Answers the one submit call. */
        var submit: suspend () -> NexusSubmissionReceipt = { error("not answered") }

        /** Answers a status read. */
        var status: suspend () -> NexusTransactionStatus = {
            throw NexusToriiException("NEXUS_HTTP_404", httpStatus = 404)
        }
        var beforeUpdate: suspend (state: String) -> Unit = {}
        var onSign: () -> Unit = {}
        var signedHash = HASH
        var afterwards: () -> Unit = {}

        var signedBytes = byteArrayOf(1, 2, 3)
        val stages = mutableListOf<NexusSendStage>()
        val results = mutableListOf<NexusSendResult?>()
        val toldAt = mutableMapOf<NexusSendStage, Long>()
        val readTimes = mutableListOf<Long>()
        val statusReads: Int get() = readTimes.size
        var mostReadsAtOnce = 0
        var submits = 0
        var failure: Throwable? = null
        lateinit var row: PendingNetworkTransactionLocal
        lateinit var prepared: NexusPreparedSend
        lateinit var watching: Job

        val quote = NexusTransferFeeQuote(
            networkId = WalletNetworkId.TAIRA.wireId,
            authority = account().address,
            recipient = account().address,
            assetDefinitionId = TairaTestnetContract.XOR_ASSET_DEFINITION_ID,
            amount = "1",
            fee = "0.1",
            quoteIdentity = "quote",
            validUntilBlock = null,
        )

        private val dispatcher: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler)
        private var readsAtOnce = 0
        private var sentAt = 0L
        private var proofsAt: Long? = null

        private val reconciler = NexusPendingReconciler(
            database = database,
            userRepository = userRepository,
            torii = torii,
            finalityReader = finalityReader,
            submissionActivity = submissionActivity,
        )
        val coordinator = NexusTransactionCoordinator(
            database = database,
            userRepository = userRepository,
            torii = torii,
            signer = signer,
            finalityReader = finalityReader,
            featureManager = featureManager,
            pendingRecoveryScheduler = recoveryScheduler,
            pendingReconciler = reconciler,
            submissionActivity = submissionActivity,
            work = dispatcher,
            handOverScope = scope.backgroundScope,
            timing = NexusSendTiming(
                wallMillis = { scope.currentTime },
                monotonicMillis = { scope.currentTime },
            ),
        )

        init {
            val taira = NexusNetworks.taira
            every { database.walletIdentityDao() } returns dao
            coEvery { dao.hasActiveDeletionOperation() } returns false
            coEvery { dao.countPendingTransactionsRequiringChainRecovery() } returns 0
            coEvery { dao.getMigrationJournal(WalletMigrationIds.NETWORK_ACCOUNTS_V1) } returns
                WalletMigrationJournalLocal(
                    migrationId = WalletMigrationIds.NETWORK_ACCOUNTS_V1,
                    state = "VERIFIED",
                    legacyAccountCount = 1,
                    verifiedAccountCount = 1,
                    selectedWalletId = WALLET_ID,
                    integrityHash = "verified",
                    failureCode = null,
                    startedAt = 1,
                    completedAt = 2,
                )
            coEvery { dao.getWallet(WALLET_ID) } returns WalletIdentityLocal(
                walletId = WALLET_ID,
                displayName = "Wallet",
                secretSource = "MNEMONIC",
                migrationState = "VERIFIED",
                derivationVersion = 1,
            )
            coEvery { dao.getNetworkAccount(WALLET_ID, WalletNetworkId.TAIRA.wireId) } returns account()
            coEvery { dao.insertPendingTransaction(any()) } coAnswers { journal(firstArg()) }
            coEvery { dao.getPendingTransaction(any()) } coAnswers { row }
            coEvery { dao.updatePendingTransaction(any(), any(), any(), any(), any()) } coAnswers {
                beforeUpdate(arg(2))
                row = row.copy(
                    transactionHash = secondArg(),
                    state = arg(2),
                    submissionIsAmbiguous = arg(3),
                    updatedAt = arg(4),
                )
            }
            coEvery { userRepository.getCurSoraAccount() } returns SoraAccount(WALLET_ID, "Wallet")
            coEvery { featureManager.getStateForNetwork(any()) } returns features()
            every { signer.isQualifiedFor(taira) } returns true
            every { finalityReader.isQualifiedFor(taira) } returns true
            coEvery { finalityReader.finalizedCheckpoint(taira) } throws IllegalStateException("TAIRA_HTTP_409")
            coEvery { torii.health(taira) } returns "Healthy"
            coEvery { torii.resolveXorDefinition(taira) } returns definition()
            coEvery { torii.getPinnedXorBalance(taira, any()) } returns balance()
            coEvery { signer.quote(any()) } returns quote
            coEvery { signer.sign(any(), any()) } coAnswers {
                onSign()
                // As Taira's signer: a transfer lives 100 s from its draft, which was made 10 s ago.
                NexusSignedTransaction(signedBytes, signedHash, expiresAtMillis = scope.currentTime + 90_000)
            }
            coEvery { torii.submit(taira, any(), any()) } coAnswers {
                submits += 1
                submit()
            }
            coEvery { torii.transactionStatus(taira, HASH) } coAnswers {
                readTimes += scope.currentTime - sentAt
                readsAtOnce += 1
                mostReadsAtOnce = maxOf(mostReadsAtOnce, readsAtOnce)
                try {
                    // Once its end was told, the journal's own proofs read it.
                    val proofs = proofsAt?.takeIf {
                        stages.lastOrNull() in setOf(SUCCEEDED, UNKNOWN) || row.state == "COMMITTED_PENDING_RECONCILIATION"
                    }
                    if (proofs != null && scope.currentTime - sentAt >= proofs) applied() else status()
                } finally {
                    readsAtOnce -= 1
                }
            }
        }

        fun journal(transaction: PendingNetworkTransactionLocal) {
            row = transaction
        }

        suspend fun prepare() {
            prepared = coordinator.prepare(
                NexusSendRequest(WALLET_ID, WalletNetworkId.TAIRA, account().address, "1")
            )
        }

        fun confirmPrepared() {
            sentAt = scope.currentTime
            watching = scope.backgroundScope.launch {
                try {
                    coordinator.send(prepared).collect { progress ->
                        if (stages.lastOrNull() != progress.stage) {
                            stages += progress.stage
                            toldAt[progress.stage] = scope.currentTime - sentAt
                        }
                        results += progress.result
                    }
                } catch (error: NexusNotSubmittedException) {
                    failure = error
                }
            }
        }

        suspend fun confirm() {
            prepare()
            confirmPrepared()
        }

        /** The network answers with [answer] from [millis] after Confirm on; before that it does not know the hash. */
        fun statusAt(millis: Long, answer: () -> NexusTransactionStatus) {
            status = {
                if (scope.currentTime - sentAt >= millis) answer()
                else throw NexusToriiException("NEXUS_HTTP_404", httpStatus = 404)
            }
        }

        /** Every proof the journal asks for holds from [millis] after Confirm on. */
        fun proofsSucceed(millis: Long = 0) {
            proofsAt = millis
            coEvery { finalityReader.finalizedCheckpoint(NexusNetworks.taira) } returns checkpoint()
            coEvery { torii.hasAuthoritativeCommittedTransaction(any(), any(), any(), any(), any()) } returns true
            coEvery { torii.getAssetBalanceByDefinition(any(), any(), any()) } returns balance("8.9")
            coEvery { torii.committedXorTransfersForHash(any(), any(), any(), any(), any()) } returns listOf(
                NexusTransferHistoryItem(
                    transactionHash = HASH,
                    timestampMillis = 1,
                    amount = "1",
                    sender = account().address,
                    receiver = account().address,
                )
            )
        }

        fun checkpoint() = NexusFinalityCheckpoint(
            networkId = WalletNetworkId.TAIRA,
            chainId = NexusNetworks.taira.chainId,
            finalizedBlockHeight = 10L,
            finalizedBlockHash = "ab".repeat(32),
        )

        fun launch(block: suspend () -> Unit): Job = scope.backgroundScope.launch { block() }

        /** It stands in line for whatever [block] waits for by the time this returns. */
        fun launchNow(block: suspend () -> Unit): Job =
            scope.backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { block() }
        fun advanceTimeBy(millis: Long) = scope.advanceTimeBy(millis)
        fun runCurrent() = scope.runCurrent()
        val currentTime: Long get() = scope.currentTime
    }

    private companion object {
        const val WALLET_ID = "cnWallet"
        val HASH = "ab".repeat(32)
        val OTHER_HASH = "cd".repeat(32)

        fun account(key: Byte = 1) = NetworkAccountLocal(
            walletId = WALLET_ID,
            networkId = WalletNetworkId.TAIRA.wireId,
            publicKey = "0$key".repeat(32),
            address = IrohaAddressCodec.encode(ByteArray(32) { key }, NexusNetworks.taira.chainDiscriminant),
            derivationPath = NexusNetworks.taira.derivationPath,
            derivationVersion = 1,
            enabled = true,
        )

        fun definition() = NexusAssetDefinition(id = TairaTestnetContract.XOR_ASSET_DEFINITION_ID)

        fun balance(quantity: String = "10") =
            NexusAssetBalance(asset = TairaTestnetContract.XOR_ASSET_DEFINITION_ID, quantity = quantity)

        fun features() = ProductionFeatureState(
            nexusAvailable = true,
            nexusSendsAvailable = true,
            polkamarktVisible = true,
            polkamarktMutationsAvailable = true,
            tairaAvailable = true,
            tairaVisible = true,
            tairaPreferenceIsExplicit = true,
        )

        fun receipt() = NexusSubmissionReceipt(
            payload = NexusSubmissionPayload(
                transactionHash = HASH,
                entrypointHash = HASH,
                signedTransactionHash = HASH,
                submittedAtMillis = 1,
                submittedAtHeight = 1,
            )
        )

        /** Nobody answered the submit call. */
        fun lost() = NexusToriiException(
            "NEXUS_SUBMISSION_IO",
            submissionMayHaveReachedTorii = true,
            category = NexusToriiFailureCategory.TRANSPORT,
        )

        /** The node answered it with an error. */
        fun refusal() = NexusToriiException(
            "TAIRA_SUBMIT_AND_WAIT_FAILED",
            submissionMayHaveReachedTorii = true,
            category = NexusToriiFailureCategory.PROTOCOL,
        )

        fun status(
            kind: String,
            from: String = "state",
            scope: String = "global",
            height: Long? = 7,
            hash: String = HASH,
        ) = NexusTransactionStatus(hash, NexusTransactionStatusValue(kind, height), scope, from)

        fun applied() = status("Applied")
    }
}
