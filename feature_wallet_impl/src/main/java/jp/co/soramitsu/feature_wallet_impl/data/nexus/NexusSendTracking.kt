package jp.co.soramitsu.feature_wallet_impl.data.nexus

import jp.co.soramitsu.common.nexus.NexusNetwork
import jp.co.soramitsu.common.nexus.NexusToriiException
import jp.co.soramitsu.common.nexus.NexusToriiFailureCategory
import jp.co.soramitsu.common.nexus.NexusToriiReadClient
import jp.co.soramitsu.common.nexus.NexusTransactionHash
import jp.co.soramitsu.common.nexus.NexusTransactionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How far a confirmed transfer has come. It only ever moves forward ([follows]); a step may be left out. */
enum class NexusSendStage {
    /** Confirmed: the network is asked once more for everything the review showed. */
    PREPARING,

    /** Those checks passed: the transfer is being signed. */
    SIGNING,

    /** Its hash is in the journal and its bytes are on their way. */
    SENDING,

    /** The network answered for this hash, with nothing final yet. */
    RECEIVED,

    /** The submit call failed after the bytes had left: whether they arrived is being read. */
    CHECKING,

    /** The transfer can no longer be included, and no answer says what became of it. */
    UNKNOWN,
    REJECTED,
    EXPIRED,
    SUCCEEDED,
    ;

    /** The network has said how the transfer ended: nothing changes that. */
    val isSettled: Boolean get() = this >= REJECTED

    /** The bytes are on their way, or further: the transfer is followed whether or not anyone watches. */
    val isHandedOver: Boolean get() = this >= SENDING

    fun follows(current: NexusSendStage): Boolean = !current.isSettled && this > current
}

/** Why another transfer is not offered yet. Shown as an earlier transfer that is still being checked. */
internal const val NEXUS_SEND_UNDER_WAY = "NEXUS_TRANSFER_UNDER_WAY_RECOVERY"

/** [result] is the journal's row once the transfer has one. */
data class NexusSendProgress(val stage: NexusSendStage, val result: NexusSendResult? = null)

internal enum class NexusStatusVerdict {
    SUCCEEDED,
    REJECTED,
    EXPIRED,

    /** An answer for this transfer with nothing final in it. */
    PROGRESS,

    /** Not an answer for this transfer. */
    UNRELATED,
}

/**
 * What one answer of the status route proves about the transfer with [expectedHash]. Only what the
 * network resolved from its own state, for every lane, ends a transfer. A queue or a cache can say
 * Applied or Expired of a transfer that then ends otherwise, and Committed comes before the state
 * has it.
 */
internal fun NexusTransactionStatus.verdictFor(expectedHash: String): NexusStatusVerdict {
    if (NexusTransactionHash.normalized(hash) != expectedHash) return NexusStatusVerdict.UNRELATED
    if (!hasAuthoritativeGlobalResolution || resolvedFrom != "state") return NexusStatusVerdict.PROGRESS
    return when (status.kind.lowercase()) {
        "applied" -> NexusStatusVerdict.SUCCEEDED
        "rejected" -> NexusStatusVerdict.REJECTED
        "expired" -> NexusStatusVerdict.EXPIRED
        else -> NexusStatusVerdict.PROGRESS
    }
}

/** When the status of a handed-over transfer is read, and for how long. The iOS app reads at the same times. */
internal class NexusSendTiming(
    val wallMillis: () -> Long = System::currentTimeMillis,
    val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** The wait for the read after one that began [elapsedMillis] into the following, counted from its start. */
    fun intervalMillis(elapsedMillis: Long): Long = when {
        elapsedMillis < 10_000 -> 250
        elapsedMillis < 30_000 -> 500
        else -> 1_000
    }

    /**
     * How long a transfer signed to expire at [expiresAtMillis] can still be included, with some for
     * the clocks. A signature that names no time counts from now.
     */
    fun lifeMillis(expiresAtMillis: Long?): Long {
        val now = wallMillis()
        val expires = expiresAtMillis ?: (now + LIFETIME_MILLIS)
        return (expires + CLOCK_MARGIN_MILLIS - now).coerceIn(0, LIFETIME_MILLIS + CLOCK_MARGIN_MILLIS)
    }

    companion object {
        const val FIRST_READ_MILLIS = 150L

        /** Between the end of a slow read and the next one. */
        const val SHORTEST_PAUSE_MILLIS = 50L
        /** One read that hangs does not hold back the next. */
        const val LONGEST_READ_MILLIS = 5_000L
        const val LIFETIME_MILLIS = 100_000L
        const val CLOCK_MARGIN_MILLIS = 20_000L

        /** How long a transfer is looked for that the node refused and no read has shown it to know. */
        const val REFUSED_MILLIS = 20_000L

        /** Everything the network is asked for between Confirm and the hand-over, in all. */
        const val FRESH_ROUND_MILLIS = 25_000L
    }
}

/** How the one submit call ended. */
internal sealed interface NexusSubmitAnswer {
    /** The network applied the transfer. */
    data object Applied : NexusSubmitAnswer

    /** The network took the transfer; what becomes of it is for the status reads to say. */
    data object Accepted : NexusSubmitAnswer

    /**
     * The call failed after the bytes had left, or its answer proves nothing. [refused]: the node
     * itself answered, with an error; otherwise nobody did, or only what stands before the node.
     */
    class Unclear(val error: Throwable, val refused: Boolean) : NexusSubmitAnswer

    /** The call failed before a single byte left. */
    class NotSent(val error: Throwable) : NexusSubmitAnswer
}

/** Whether the node answered the submit call itself: it refused the transfer, or said something that proves nothing. */
internal fun Throwable.isAnsweredByNode(): Boolean = when (this) {
    is NexusToriiException -> when (category) {
        NexusToriiFailureCategory.TRANSPORT, NexusToriiFailureCategory.DEPLOYMENT_HEALTH -> false
        // A gateway's word is no answer. What the node answered inside its own envelope is.
        NexusToriiFailureCategory.HTTP -> safeCode != "NEXUS_HTTP_$httpStatus" || (httpStatus ?: 0) < 500
        NexusToriiFailureCategory.VALIDATION, NexusToriiFailureCategory.PROTOCOL -> true
    }
    is IllegalStateException, is IllegalArgumentException -> this !is CancellationException
    else -> false
}

/** A transfer whose bytes are on their way. [progress] goes on without anyone who watches it. */
internal class NexusHandOver(
    val walletId: String,
    val network: NexusNetwork,
    val localId: String,
    val transactionHash: String,
    val lifeMillis: Long,
) {
    private class Tracked(val progress: NexusSendProgress, val failure: Throwable? = null, val over: Boolean = false)

    private val tracked = MutableStateFlow(
        Tracked(NexusSendProgress(NexusSendStage.SENDING, result("SIGNED")))
    )

    val stage: NexusSendStage get() = tracked.value.progress.stage

    /** What has become of the transfer so far, and then everything that becomes of it. */
    val progress: Flow<NexusSendProgress> = flow {
        emitAll(
            tracked.transformWhile {
                emit(it)
                !it.over
            }.map { it.failure?.let { failure -> throw failure } ?: it.progress }.distinctUntilChanged()
        )
    }

    fun result(state: String) = NexusSendResult(localId, transactionHash, state)

    /** The transfer came to [stage]; nothing happens if it is there already, or further. */
    fun advance(stage: NexusSendStage, state: String) {
        tracked.update { now ->
            if (!stage.follows(now.progress.stage)) now
            else Tracked(NexusSendProgress(stage, result(state)), now.failure, now.over)
        }
    }

    /** The journal's final word on a transfer whose end is already shown. */
    fun settled(result: NexusSendResult) {
        tracked.update { now -> Tracked(now.progress.copy(result = result), now.failure, now.over) }
    }

    fun failed(error: Throwable) {
        tracked.update { now -> Tracked(now.progress, error, now.over) }
    }

    fun over() {
        tracked.update { now -> Tracked(now.progress, now.failure, over = true) }
    }
}

/**
 * Follows one handed-over transfer to its end. The submit call and the status reads beside it run
 * together, and the first of them to show the end decides: the call can hang or fail although the
 * network has long applied the transfer. Nothing is signed or submitted here. The end is told
 * before it is journaled, and the proofs the journal still asks for ([reconcile]) keep nobody
 * waiting.
 */
internal class NexusSendFollower(
    private val torii: NexusToriiReadClient,
    private val timing: NexusSendTiming,
    private val journal: suspend (transfer: NexusHandOver, state: String) -> Unit,
    /** The end was told, or nothing more is expected: the transfer is no longer on its way. */
    private val ended: (transfer: NexusHandOver) -> Unit,
    private val reconcile: suspend (transfer: NexusHandOver) -> NexusSendResult,
) {
    private sealed interface Signal {
        class Answer(val answer: NexusSubmitAnswer) : Signal
        class Status(val verdict: NexusStatusVerdict) : Signal
        data object ReadsOver : Signal
        data object PatienceOver : Signal
    }

    suspend fun follow(transfer: NexusHandOver, call: Deferred<NexusSubmitAnswer>) {
        try {
            try {
                followToItsEnd(transfer, call)
            } finally {
                ended(transfer)
            }
            // Until the call is over recovery leaves the row alone.
            call.join()
            settle(transfer)
        } finally {
            transfer.over()
        }
    }

    private suspend fun followToItsEnd(transfer: NexusHandOver, call: Deferred<NexusSubmitAnswer>) = coroutineScope {
        // The journal's lock can be busy: it is written in order, beside what is told.
        val states = Channel<String>(Channel.UNLIMITED)
        launch {
            for (state in states) {
                try {
                    journal(transfer, state)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    // The row keeps its state, and recovery reads the hash from there.
                }
            }
        }
        val signals = Channel<Signal>(Channel.UNLIMITED)
        val submission = launch { signals.send(Signal.Answer(call.await())) }
        val reads = launch {
            withTimeoutOrNull(transfer.lifeMillis) { readStatus(transfer, signals) }
            signals.send(Signal.ReadsOver)
        }
        var callOver = false
        var readsOver = false
        var unsent = false
        // A read has shown that the node knows the transfer, whatever it says of it.
        var known = false
        var patience: Job? = null
        while (!transfer.stage.isSettled && !unsent && !(callOver && readsOver)) {
            when (val signal = signals.receive()) {
                is Signal.Answer -> {
                    callOver = true
                    when (val answer = signal.answer) {
                        NexusSubmitAnswer.Applied -> succeeded(transfer, states)
                        NexusSubmitAnswer.Accepted -> {
                            transfer.advance(NexusSendStage.RECEIVED, "SUBMITTED")
                            states.send("SUBMITTED")
                        }
                        is NexusSubmitAnswer.Unclear -> {
                            // A submit call fails for reasons of its own, so this is not the end.
                            transfer.advance(NexusSendStage.CHECKING, "UNKNOWN")
                            states.send("UNKNOWN")
                            if (answer.refused && !known) {
                                patience = launch {
                                    delay(NexusSendTiming.REFUSED_MILLIS)
                                    signals.send(Signal.PatienceOver)
                                }
                            }
                        }
                        is NexusSubmitAnswer.NotSent -> {
                            states.send("REJECTED")
                            transfer.failed(NexusNotSubmittedException(answer.error))
                            unsent = true
                        }
                    }
                }
                is Signal.Status -> {
                    if (signal.verdict != NexusStatusVerdict.UNRELATED) known = true
                    when (signal.verdict) {
                        NexusStatusVerdict.SUCCEEDED -> succeeded(transfer, states)
                        NexusStatusVerdict.REJECTED -> {
                            transfer.advance(NexusSendStage.REJECTED, "REJECTED")
                            states.send("REJECTED")
                        }
                        NexusStatusVerdict.EXPIRED -> {
                            transfer.advance(NexusSendStage.EXPIRED, "EXPIRED")
                            states.send("REJECTED")
                        }
                        NexusStatusVerdict.PROGRESS -> transfer.advance(NexusSendStage.RECEIVED, "SUBMITTED")
                        NexusStatusVerdict.UNRELATED -> Unit
                    }
                }
                Signal.PatienceOver -> if (!known) readsOver = true
                // A call that is still out can yet bring the answer; it gives up soon after.
                Signal.ReadsOver -> readsOver = true
            }
        }
        if (!unsent) transfer.advance(NexusSendStage.UNKNOWN, "UNKNOWN")
        reads.cancel()
        patience?.cancel()
        submission.cancel()
        states.close()
    }

    private suspend fun succeeded(transfer: NexusHandOver, states: Channel<String>) {
        transfer.advance(NexusSendStage.SUCCEEDED, COMMITTED)
        states.send(COMMITTED)
    }

    /** One read at a time. A read that fails says nothing about the transfer and is made again. */
    private suspend fun readStatus(transfer: NexusHandOver, signals: Channel<Signal>) {
        val began = timing.monotonicMillis()
        delay(NexusSendTiming.FIRST_READ_MILLIS)
        while (true) {
            val readAt = timing.monotonicMillis()
            val verdict = try {
                withTimeoutOrNull(NexusSendTiming.LONGEST_READ_MILLIS) {
                    torii.transactionStatus(transfer.network, transfer.transactionHash)
                }?.verdictFor(transfer.transactionHash)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            verdict?.let { signals.send(Signal.Status(it)) }
            val taken = timing.monotonicMillis() - readAt
            delay((timing.intervalMillis(readAt - began) - taken).coerceAtLeast(NexusSendTiming.SHORTEST_PAUSE_MILLIS))
        }
    }

    /**
     * The journal's own proofs, behind what is already told. They end the row of a transfer that
     * succeeded, and find out what became of one nobody could say anything about: a late success
     * still wins.
     */
    private suspend fun settle(transfer: NexusHandOver) {
        val stage = transfer.stage
        if (stage != NexusSendStage.SUCCEEDED && stage != NexusSendStage.UNKNOWN) return
        val result = try {
            reconcile(transfer)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return
        }
        when {
            stage == NexusSendStage.SUCCEEDED -> transfer.settled(result)
            result.state == COMMITTED || result.state == "FINALIZED" ->
                transfer.advance(NexusSendStage.SUCCEEDED, result.state)
            result.state == "REJECTED" -> transfer.advance(NexusSendStage.REJECTED, result.state)
        }
    }

    private companion object {
        const val COMMITTED = "COMMITTED_PENDING_RECONCILIATION"
    }
}
