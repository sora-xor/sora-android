package jp.co.soramitsu.feature_blockexplorer_api.stats

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType

/** How many of the account's transactions of one day were what. */
data class ActivityDay(val sent: Int = 0, val received: Int = 0, val swapped: Int = 0, val other: Int = 0) {
    val total: Int get() = sent + received + swapped + other

    operator fun plus(more: ActivityDay) =
        ActivityDay(sent + more.sent, received + more.received, swapped + more.swapped, other + more.other)
}

/**
 * What the account did on SORA2 lately, counted from the history that is already on the phone: 30 days, or as many as
 * that history is sure to know in full.
 */
data class ActivityStats(
    val firstDay: LocalDate,
    /** One per day, the last one is today. */
    val days: List<ActivityDay>,
    /** Paid by this account, failed transactions included. Null while one of the fees is not known. */
    val feesXor: BigDecimal?,
) {
    val sum: ActivityDay = days.fold(ActivityDay(), ActivityDay::plus)

    /** False: only the days since [firstDay] are known. */
    val isComplete: Boolean get() = days.size == DAYS

    companion object {
        const val DAYS = 30

        /** Fewer days than this are not worth a chart. */
        private const val MIN_DAYS = 3

        /**
         * Null when there is nothing to show. [loaded] is what the history list holds; with
         * [endReached] that is all there is, otherwise the day of its oldest entry may be cut and
         * the days count from the next one. A transaction counts once a block has it: one that
         * waits or was never sent does not.
         */
        fun of(
            loaded: Collection<Transaction>,
            endReached: Boolean,
            nowMillis: Long,
            zone: ZoneId = ZoneId.systemDefault(),
        ): ActivityStats? {
            fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

            val today = dayOf(nowMillis)
            val month = today.minusDays(DAYS - 1L)
            val byDay = loaded.filter { it.isOnChain }.groupBy { dayOf(it.base.timestamp) }
            val oldest = byDay.keys.minOrNull() ?: return null
            val first = if (endReached || oldest.isBefore(month)) month else oldest.plusDays(1)
            val days = generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toList()
            val counted = days.flatMap { byDay[it].orEmpty() }
            if (days.size < MIN_DAYS || counted.isEmpty()) return null
            val own = counted.filter { it.isOwn }
            return ActivityStats(
                firstDay = first,
                days = days.map { day ->
                    byDay[day].orEmpty().fold(ActivityDay()) { sum, transaction -> sum + transaction.counted }
                },
                // An entry known by its hash alone does not say what it cost.
                feesXor = if (own.any { it is Transaction.Sora2Submission }) null else {
                    own.fold(BigDecimal.ZERO) { sum, transaction -> sum + transaction.base.fee.max(BigDecimal.ZERO) }
                },
            )
        }

        private val Transaction.isOnChain: Boolean
            get() = when (base.status) {
                TransactionStatus.COMMITTED -> true
                TransactionStatus.REJECTED -> base.statusDetail?.neverOnChain != true
                TransactionStatus.PENDING -> false
            }

        /** Whether this account signed it, and so paid for it. */
        private val Transaction.isOwn: Boolean
            get() = when (this) {
                is Transaction.Transfer -> transferType == TransactionTransferType.OUTGOING
                is Transaction.ReferralSetReferrer -> myReferrer
                is Transaction.AdarIncome -> false
                else -> true
            }

        private val Transaction.counted: ActivityDay
            get() = when {
                // It was tried and paid for, but nothing was sent or swapped.
                base.status == TransactionStatus.REJECTED -> ActivityDay(other = 1)
                this is Transaction.Transfer ->
                    if (transferType == TransactionTransferType.OUTGOING) ActivityDay(sent = 1) else ActivityDay(received = 1)
                this is Transaction.EthTransfer -> ActivityDay(sent = 1)
                this is Transaction.AdarIncome -> ActivityDay(received = 1)
                this is Transaction.Swap -> ActivityDay(swapped = 1)
                else -> ActivityDay(other = 1)
            }
    }
}
