package jp.co.soramitsu.feature_blockexplorer_api.presentation.stats

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import jp.co.soramitsu.common.domain.OptionsProvider
import jp.co.soramitsu.common.domain.formatFiatAmount
import jp.co.soramitsu.common.domain.formatFiatChange
import jp.co.soramitsu.common.util.NumbersFormatter
import jp.co.soramitsu.feature_blockexplorer_api.data.PiStatsBucket
import jp.co.soramitsu.feature_blockexplorer_api.stats.StatsRange
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10

/** Dates and figures as the charts write them. */
class StatsFormat(
    private val symbol: String,
    private val locale: Locale,
    /** The phone's own setting. */
    private val is24Hour: Boolean,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val pattern: (Locale, String) -> String = DateFormat::getBestDateTimePattern,
) {
    private val numbers = NumbersFormatter()

    /** A token's price, to three figures below a dollar: with one, a line of cents would read the same all along. */
    fun price(value: Double): String {
        if (!value.isFinite()) return NO_FIGURE
        if (value <= 0.0 || value >= 1.0) return formatFiatAmount(value, symbol, numbers)
        val places = ceil(-log10(value)).toInt() + 2
        return symbol + numbers.format(value, places.coerceIn(2, OptionsProvider.defaultScale))
    }

    /** As the Wallet home prints it: a value under a cent is "<$0.01", never "$0". */
    fun fiat(value: Double): String = when {
        !value.isFinite() -> NO_FIGURE
        value > 0.0 && value < SMALLEST -> "<" + formatFiatAmount(SMALLEST, symbol, numbers)
        else -> formatFiatAmount(value, symbol, numbers)
    }

    /** "$2 400", "$24.1K", "$1.32M": for figures that are read at a glance. */
    fun compact(value: Double): String {
        if (!value.isFinite()) return NO_FIGURE
        val (part, unit) = when {
            abs(value) >= 1e9 -> value / 1e9 to "B"
            abs(value) >= 1e6 -> value / 1e6 to "M"
            abs(value) >= 1e4 -> value / 1e3 to "K"
            abs(value) >= 100 -> return symbol + numbers.format(value, 0).removeSuffix(".")
            else -> return fiat(value)
        }
        return symbol + numbers.format(part, if (abs(part) < 100) 2 else 1) + unit
    }

    fun count(value: Long): String = numbers.formatBigDecimal(BigDecimal(value), 0).removeSuffix(".")

    /** Four places at most: a fee of a few millionths is not worth more digits here. */
    fun xor(value: BigDecimal): String =
        numbers.formatBigDecimal(value.setScale(4, RoundingMode.CEILING).stripTrailingZeros(), 4) + "${OptionsProvider.nbspace}XOR"

    fun percent(fraction: Double): String =
        if ((fraction * 100).isFinite()) formatFiatChange(fraction, numbers) else NO_FIGURE

    private fun formatter(skeleton: String) = DateTimeFormatter.ofPattern(pattern(locale, skeleton), locale)

    // A chart may request all 30 day labels on each scrub. Reuse its immutable locale-specific formats.
    private val time = if (is24Hour) "Hmm" else "hmm"
    private val timeFormat by lazy { formatter(time) }
    private val momentFormat by lazy { formatter("MMMd$time") }
    private val dayFormat by lazy { formatter("MMMd") }
    private val yearFormat by lazy { formatter("yMMMd") }

    private fun date(at: Long, format: DateTimeFormatter, zone: ZoneId = this.zone): String = try {
        format.format(Instant.ofEpochSecond(at).atZone(zone))
    } catch (_: DateTimeException) {
        NO_FIGURE
    }

    /** The moment under the finger. */
    fun moment(at: Long, range: StatsRange): String =
        date(at, if (range.bucket == PiStatsBucket.HOUR) momentFormat else yearFormat)

    /** Where a line begins. */
    fun start(at: Long, range: StatsRange): String = date(
        at,
        when (range) {
            StatsRange.DAY -> timeFormat
            StatsRange.YEAR -> yearFormat
            else -> dayFormat
        },
    )

    fun day(day: LocalDate): String = dayFormat.format(day)

    /** The network's days begin at midnight UTC. */
    fun utcDay(at: Long): String = date(at, dayFormat, ZoneOffset.UTC)

    private val labels by lazy { durations(MeasureFormat.FormatWidth.NARROW) }
    private val descriptions by lazy { durations(MeasureFormat.FormatWidth.WIDE) }

    /** "24H", "7D", "30D", "1Y", in the app's language. */
    fun label(range: StatsRange): String = labels[range.ordinal]

    /** "24 hours", "7 days", as a screen reader says it. */
    fun spoken(range: StatsRange): String = descriptions[range.ordinal]

    private fun durations(width: MeasureFormat.FormatWidth): List<String> {
        val format = MeasureFormat.getInstance(locale, width)
        return StatsRange.entries.map { range ->
            val measure = when (range) {
                StatsRange.DAY -> Measure(24, MeasureUnit.HOUR)
                StatsRange.WEEK -> Measure(7, MeasureUnit.DAY)
                StatsRange.MONTH -> Measure(30, MeasureUnit.DAY)
                StatsRange.YEAR -> Measure(1, MeasureUnit.YEAR)
            }
            val text = format.format(measure)
            // A unit that is a word or an abbreviation keeps its own case.
            if (width == MeasureFormat.FormatWidth.NARROW && text.count(Char::isLetter) == 1) text.uppercase(locale) else text
        }
    }

    private companion object {
        const val SMALLEST = 0.01
    }
}

@Composable
fun rememberStatsFormat(symbol: String = OptionsProvider.fiatSymbol): StatsFormat {
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val zone = ZoneId.systemDefault()
    return remember(symbol, locale, is24Hour, zone) { StatsFormat(symbol, locale, is24Hour, zone) }
}
