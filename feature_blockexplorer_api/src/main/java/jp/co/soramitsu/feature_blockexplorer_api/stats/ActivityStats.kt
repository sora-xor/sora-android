package jp.co.soramitsu.feature_blockexplorer_api.stats

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType

enum class ActivityKind { SENT, RECEIVED, SWAPPED, OTHER }

data class ActivityFilter(val day: LocalDate? = null, val kind: ActivityKind? = null) {
    val active get() = day != null || kind != null
}

/** Only entries counted in the chart, using its calendar and on-chain classification. */
data class CountedActivity(val hash: String, val day: LocalDate, val kind: ActivityKind, val fee: BigDecimal?)

/** How many of the account's transactions of one day were what. */
data class ActivityDay(val sent: Int = 0, val received: Int = 0, val swapped: Int = 0, val other: Int = 0) {
    val total: Int get() = sent + received + swapped + other

    fun count(kind: ActivityKind): Int = when (kind) {
        ActivityKind.SENT -> sent
        ActivityKind.RECEIVED -> received
        ActivityKind.SWAPPED -> swapped
        ActivityKind.OTHER -> other
    }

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
    val records: List<CountedActivity> = emptyList(),
) {
    val sum: ActivityDay = days.fold(ActivityDay(), ActivityDay::plus)

    /** False: only the days since [firstDay] are known. */
    val isComplete: Boolean get() = days.size == DAYS

    fun matching(filter: ActivityFilter): List<CountedActivity> = records.filter {
        (filter.day == null || it.day == filter.day) && (filter.kind == null || it.kind == filter.kind)
    }

    companion object {
        fun fees(records: List<CountedActivity>): BigDecimal? =
            records.fold(BigDecimal.ZERO) { total, record -> total + (record.fee ?: return null) }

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
            val records = counted.map { tx ->
                val fee = when {
                    !tx.isOwn -> BigDecimal.ZERO
                    tx is Transaction.Sora2Submission -> null
                    else -> tx.base.fee.max(BigDecimal.ZERO)
                }
                CountedActivity(tx.base.txHash, dayOf(tx.base.timestamp), tx.kind, fee)
            }
            val groups = records.groupBy { it.day }
            return ActivityStats(
                firstDay = first,
                days = days.map { day ->
                    val counts = groups[day].orEmpty().groupingBy { it.kind }.eachCount()
                    ActivityDay(
                        sent = counts[ActivityKind.SENT] ?: 0,
                        received = counts[ActivityKind.RECEIVED] ?: 0,
                        swapped = counts[ActivityKind.SWAPPED] ?: 0,
                        other = counts[ActivityKind.OTHER] ?: 0,
                    )
                },
                feesXor = fees(records),
                records = records,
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

        private val Transaction.kind: ActivityKind
            get() = when {
                // It was tried and paid for, but nothing was sent or swapped.
                base.status == TransactionStatus.REJECTED -> ActivityKind.OTHER
                this is Transaction.Transfer ->
                    if (transferType == TransactionTransferType.OUTGOING) ActivityKind.SENT else ActivityKind.RECEIVED
                this is Transaction.EthTransfer -> ActivityKind.SENT
                this is Transaction.AdarIncome -> ActivityKind.RECEIVED
                this is Transaction.Swap -> ActivityKind.SWAPPED
                else -> ActivityKind.OTHER
            }
    }
}
