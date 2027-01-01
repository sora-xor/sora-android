package jp.co.soramitsu.feature_blockexplorer_api.stats

import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.Transaction
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionBase
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatus
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionStatusDetail
import jp.co.soramitsu.feature_blockexplorer_api.presentation.txhistory.TransactionTransferType
import org.junit.Test

class ActivityStatsTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val now = LocalDateTime.of(2026, 12, 25, 0, 30)

    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    private fun base(
        at: LocalDateTime,
        status: TransactionStatus = TransactionStatus.COMMITTED,
        detail: TransactionStatusDetail.Kind? = null,
    ) = TransactionBase("0x$at", null, BigDecimal("0.5"), status, millis(at), detail?.let(::TransactionStatusDetail))

    private fun transfer(base: TransactionBase, incoming: Boolean = false) = Transaction.Transfer(
        base, BigDecimal.ONE, "peer", if (incoming) TransactionTransferType.INCOMING else TransactionTransferType.OUTGOING, mockk(),
    )

    private fun swap(base: TransactionBase) = Transaction.Swap(base, mockk(), mockk(), BigDecimal.ONE, BigDecimal.ONE, mockk())

    private fun of(vararg loaded: Transaction, endReached: Boolean = true) =
        ActivityStats.of(loaded.toList(), endReached, millis(now), zone)

    @Test
    fun `each transaction lands on its day of this phone's calendar`() {
        val stats = of(
            transfer(base(now.minusMinutes(5))),
            transfer(base(now.minusMinutes(35)), incoming = true),
            swap(base(now.minusHours(2))),
            Transaction.ReferralBond(base(now.minusDays(29)), BigDecimal.ONE, mockk()),
            swap(base(now.minusDays(29).minusHours(1))),
        )!!
        assertThat(stats.days).hasSize(30)
        assertThat(stats.days[29]).isEqualTo(ActivityDay(sent = 1))
        assertThat(stats.days[28]).isEqualTo(ActivityDay(received = 1, swapped = 1))
        assertThat(stats.days[0]).isEqualTo(ActivityDay(other = 1))
        assertThat(stats.days.subList(1, 28).toSet()).containsExactly(ActivityDay())
        assertThat(stats.sum).isEqualTo(ActivityDay(1, 1, 1, 1))
        assertThat(stats.firstDay).isEqualTo(LocalDate.of(2026, 11, 26))
        assertThat(stats.isComplete).isTrue()
    }

    @Test
    fun `only what a block has is counted, and only what this account paid`() {
        val day = now.minusDays(3)
        val stats = of(
            transfer(base(day)),
            transfer(base(day), incoming = true),
            Transaction.AdarIncome(base(day), BigDecimal.ONE, "peer", mockk()),
            Transaction.ReferralSetReferrer(base(day), "me", false, mockk()),
            Transaction.ReferralSetReferrer(base(day), "them", true, mockk()),
            swap(base(day, TransactionStatus.PENDING)),
            swap(base(day, TransactionStatus.REJECTED, TransactionStatusDetail.Kind.FAILED_ON_CHAIN)),
            swap(base(day, TransactionStatus.REJECTED)),
            swap(base(day, TransactionStatus.REJECTED, TransactionStatusDetail.Kind.NOT_INCLUDED)),
            swap(base(day, TransactionStatus.REJECTED, TransactionStatusDetail.Kind.REFUSED_CANNOT_PAY_FEE)),
        )!!
        assertThat(stats.sum).isEqualTo(ActivityDay(sent = 1, received = 2, swapped = 0, other = 4))
        assertThat(stats.feesXor).isEqualToIgnoringScale("2")
        // One whose fee nobody has told yet leaves the sum open, not lower.
        val unknown = Transaction.Sora2Submission(base(day), "sora2", false, 1L)
        assertThat(of(transfer(base(day)), unknown)!!.feesXor).isNull()
        assertThat(of(transfer(base(day)), unknown)!!.sum).isEqualTo(ActivityDay(sent = 1, other = 1))
    }

    @Test
    fun `a list with more to load counts from the day after its oldest row`() {
        val rows = arrayOf(transfer(base(now.minusDays(1))), transfer(base(now.minusDays(4))))
        val partly = of(*rows, endReached = false)!!
        assertThat(partly.isComplete).isFalse()
        assertThat(partly.firstDay).isEqualTo(LocalDate.of(2026, 12, 22))
        assertThat(partly.days).containsExactly(ActivityDay(), ActivityDay(), ActivityDay(sent = 1), ActivityDay()).inOrder()
        assertThat(partly.feesXor).isEqualToIgnoringScale("0.5")
        assertThat(of(*rows)!!.isComplete).isTrue()
        assertThat(of(*rows)!!.sum.sent).isEqualTo(2)
        assertThat(of(*rows, transfer(base(now.minusDays(31))), endReached = false)!!.isComplete).isTrue()
        // Two whole days, or none with anything in them, are not worth a card.
        assertThat(of(transfer(base(now)), transfer(base(now.minusDays(2))), endReached = false)).isNull()
        assertThat(of(transfer(base(now.minusDays(9))), endReached = false)).isNull()
    }

    @Test
    fun `intersection of date and kind includes only counted rows and their own fees`() {
        val today = now.toLocalDate()
        val sent = transfer(base(now))
        val prior = transfer(base(now.minusDays(1)))
        val rejected = swap(base(now.minusMinutes(8), TransactionStatus.REJECTED))
        val pending = swap(base(now.minusMinutes(1), TransactionStatus.PENDING))
        val stats = of(sent, prior, rejected, pending)!!
        val selected = stats.matching(ActivityFilter(today, ActivityKind.SENT))
        assertThat(selected.map { it.hash }).containsExactly(sent.base.txHash)
        assertThat(ActivityStats.fees(selected)).isEqualToIgnoringScale("0.5")
        assertThat(stats.matching(ActivityFilter(kind = ActivityKind.SENT))).hasSize(2)
        assertThat(stats.matching(ActivityFilter(today, ActivityKind.OTHER)).single().hash).isEqualTo(rejected.base.txHash)
        assertThat(stats.matching(ActivityFilter(today, ActivityKind.SWAPPED))).isEmpty()
        assertThat(stats.matching(ActivityFilter())).hasSize(3)
    }

    @Test
    fun `nothing in thirty days is nothing to show`() {
        assertThat(of()).isNull()
        assertThat(of(transfer(base(now.minusDays(30))))).isNull()
        assertThat(of(transfer(base(now, TransactionStatus.PENDING)))).isNull()
    }
}
