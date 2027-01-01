package jp.co.soramitsu.feature_blockexplorer_api.presentation.stats

import com.google.common.truth.Truth.assertThat
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import org.junit.Test

class StatsFormatTest {
    // What Android's own patterns are for these in English.
    private val patterns = mapOf(
        "Hmm" to "HH:mm", "hmm" to "h:mm a", "MMMdHmm" to "MMM d, HH:mm", "MMMdhmm" to "MMM d, h:mm a",
        "MMMd" to "MMM d", "yMMMd" to "MMM d, y",
    )
    private fun format(is24Hour: Boolean = true, zone: String = "Asia/Tokyo") =
        StatsFormat("$", Locale.US, is24Hour, ZoneId.of(zone)) { _, skeleton -> patterns.getValue(skeleton) }

    private fun String.plain() = replace('\u00A0', ' ').replace('\u202F', ' ')

    @Test
    fun `a price below a dollar keeps three figures`() {
        assertThat(format().price(0.00000213456)).isEqualTo("$0.00000213")
        assertThat(format().price(0.0456)).isEqualTo("$0.0456")
        assertThat(format().price(12.345)).isEqualTo("$12.34")
    }

    @Test
    fun `large figures are short and small ones are whole`() {
        assertThat(format().compact(1_234_567.0)).isEqualTo("$1.23M")
        assertThat(format().compact(24_120.0)).isEqualTo("$24.12K")
        assertThat(format().compact(2_400_000_000.0)).isEqualTo("$2.4B")
        assertThat(format().compact(2_412.9).plain()).isEqualTo("$2 412")
        assertThat(format().count(12_345).plain()).isEqualTo("12 345")
        assertThat(format().compact(0.004)).isEqualTo("<$0.01")
    }

    @Test
    fun `nonfinite values and overflowing percentages are shown as unknown`() {
        val format = format()
        for (value in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            assertThat(format.price(value)).isEqualTo(NO_FIGURE)
            assertThat(format.fiat(value)).isEqualTo(NO_FIGURE)
            assertThat(format.compact(value)).isEqualTo(NO_FIGURE)
            assertThat(format.percent(value)).isEqualTo(NO_FIGURE)
        }
        assertThat(format.percent(Double.MAX_VALUE)).isEqualTo(NO_FIGURE)
        assertThat(format.percent(-Double.MAX_VALUE)).isEqualTo(NO_FIGURE)
        assertThat(format.percent(0.125).plain()).isEqualTo("+12.5 %")
        assertThat(format.fiat(0.0)).isEqualTo("$0")
    }

    @Test
    fun `out of range times do not break the chart or later valid dates`() {
        val format = format()
        for (at in listOf(Long.MIN_VALUE, Instant.MIN.epochSecond, Instant.MAX.epochSecond, Long.MAX_VALUE)) {
            assertThat(format.moment(at, StatsRange.DAY)).isEqualTo(NO_FIGURE)
            assertThat(format.start(at, StatsRange.YEAR)).isEqualTo(NO_FIGURE)
            assertThat(format.utcDay(at)).isEqualTo(NO_FIGURE)
        }
        assertThat(format.utcDay(0)).isEqualTo("Jan 1")
    }

    @Test
    fun `scrubbing and accessibility share one pattern per skeleton`() {
        val requests = mutableListOf<String>()
        val format = StatsFormat("$", Locale.US, true, ZoneId.of("Asia/Tokyo")) { locale, skeleton ->
            assertThat(locale).isEqualTo(Locale.US)
            requests.add(skeleton)
            patterns.getValue(skeleton)
        }
        assertThat(requests).isEmpty()
        repeat(30) { day ->
            val date = LocalDate.of(2026, 12, day + 1)
            val at = date.atStartOfDay(ZoneId.of("UTC")).toEpochSecond()
            assertThat(format.day(date)).isEqualTo("Dec ${day + 1}")
            assertThat(format.utcDay(at)).isEqualTo(format.day(date))
            for (range in StatsRange.entries) {
                format.start(at, range)
                format.moment(at, range)
            }
        }
        assertThat(requests).containsExactly("MMMd", "Hmm", "MMMdHmm", "yMMMd")
    }

    @Test
    fun `cached formats respect each clock setting and local daylight changes`() {
        val local = format(zone = "America/New_York")
        val utc = format(is24Hour = false, zone = "UTC")
        val before = Instant.parse("2026-03-08T06:59:00Z").epochSecond
        assertThat(local.start(before, StatsRange.DAY)).isEqualTo("01:59")
        assertThat(utc.start(before, StatsRange.DAY).plain()).isEqualTo("6:59 AM")
        assertThat(local.start(before + 60, StatsRange.DAY)).isEqualTo("03:00")
        assertThat(utc.start(before + 60, StatsRange.DAY).plain()).isEqualTo("7:00 AM")
    }

    @Test
    fun `a fee is never rounded down to nothing`() {
        assertThat(format().xor(BigDecimal("0.0000012")).plain()).isEqualTo("0.0001 XOR")
        assertThat(format().xor(BigDecimal("12.5000")).plain()).isEqualTo("12.5 XOR")
    }

    @Test
    fun `moments are told in the phone's own time and the network's days in UTC`() {
        val at = 1_798_214_400L // 2026-12-25 16:00 UTC
        assertThat(format().moment(at, StatsRange.DAY)).isEqualTo("Dec 26, 01:00")
        assertThat(format(is24Hour = false, zone = "UTC").moment(at, StatsRange.WEEK).plain()).isEqualTo("Dec 25, 4:00 PM")
        assertThat(format().moment(at, StatsRange.YEAR)).isEqualTo("Dec 26, 2026")
        assertThat(format().start(at, StatsRange.DAY)).isEqualTo("01:00")
        assertThat(format().start(at, StatsRange.MONTH)).isEqualTo("Dec 26")
        assertThat(format().utcDay(at)).isEqualTo("Dec 25")
    }
}
