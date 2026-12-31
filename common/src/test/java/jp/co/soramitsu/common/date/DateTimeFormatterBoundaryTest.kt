package jp.co.soramitsu.common.date

import android.content.Context
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import jp.co.soramitsu.androidfoundation.resource.ResourceManager
import jp.co.soramitsu.common.resourses.LanguagesHolder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock

class DateTimeFormatterBoundaryTest {
    private val originalTimeZone = TimeZone.getDefault()
    private val languagesHolder = mock(LanguagesHolder::class.java)
    private val resourceManager = mock(ResourceManager::class.java)
    private val context = mock(Context::class.java)

    @Before
    fun setup() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        given(languagesHolder.getCurrentLocale()).willReturn(Locale.US)
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalTimeZone)
    }

    private fun date(value: String): Date = Date.from(Instant.parse(value))
    private fun formatter(now: String) = DateTimeFormatter(languagesHolder, resourceManager, context) { date(now) }

    @Test
    fun `only older or future dates outside the current year include the year`() {
        val formatter = formatter("2026-06-01T12:00:00Z")
        assertEquals("30 May", formatter.dateToDayWithoutCurrentYear(date("2026-05-30T12:00:00Z"), "Today", "Yesterday"))
        assertEquals("30 May 2025", formatter.dateToDayWithoutCurrentYear(date("2025-05-30T12:00:00Z"), "Today", "Yesterday"))
        assertEquals("02 January", formatter.dateToDayWithoutCurrentYear(date("2026-01-02T12:00:00Z"), "Today", "Yesterday"))
        assertEquals("01 Jan 2027", formatter.dateToDayWithoutCurrentYear(date("2027-01-01T12:00:00Z"), "Today", "Yesterday"))
    }

    @Test
    fun `a single clock snapshot decides both relative label and year display`() {
        var reads = 0
        val formatter = DateTimeFormatter(languagesHolder, resourceManager, context) {
            reads++
            date(if (reads == 1) "2025-12-31T23:59:59Z" else "2026-01-01T00:00:00Z")
        }
        assertEquals("Today", formatter.dateToDayWithoutCurrentYear(date("2025-12-31T12:00:00Z"), "Today", "Yesterday"))
        assertEquals(1, reads)
    }

    @Test
    fun `the same formatter follows app language and device zone changes`() {
        val formatter = formatter("2026-06-01T12:00:00Z")
        val timestamp = date("2026-01-01T00:15:00Z")
        assertEquals("01 January", formatter.formatDate(timestamp, DateTimeFormatter.DD_MMMM))
        assertEquals("00:15", formatter.formatTimeWithoutSeconds(timestamp))
        given(languagesHolder.getCurrentLocale()).willReturn(Locale.FRANCE)
        assertEquals("01 janvier", formatter.formatDate(timestamp, DateTimeFormatter.DD_MMMM))
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        assertEquals("31 décembre", formatter.formatDate(timestamp, DateTimeFormatter.DD_MMMM))
        assertEquals("16:15", formatter.formatTimeWithoutSeconds(timestamp))
        assertEquals("2025-12-31", formatter.formatDate(timestamp, "yyyy-MM-dd"))
    }

    @Test
    fun `a zone switch between comparison and formatting affects only the next heading`() {
        val formatter = formatter("2026-06-01T12:00:00Z")
        val timestamp = date("2026-05-28T00:15:00Z")
        given(languagesHolder.getCurrentLocale()).willAnswer {
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            Locale.US
        }
        assertEquals("28 May", formatter.dateToDayWithoutCurrentYear(timestamp, "Today", "Yesterday"))
        assertEquals("27 May", formatter.dateToDayWithoutCurrentYear(timestamp, "Today", "Yesterday"))
    }

    @Test
    fun `yesterday uses calendar days across both daylight saving transitions`() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        val spring = formatter("2026-03-09T04:15:00Z")
        val fall = formatter("2026-11-02T04:45:00Z")
        assertEquals("Yesterday", spring.dateToDayWithoutCurrentYear(date("2026-03-08T05:30:00Z"), "Today", "Yesterday"))
        assertEquals("Yesterday", fall.dateToDayWithoutCurrentYear(date("2026-10-31T05:30:00Z"), "Today", "Yesterday"))
    }

    @Test
    fun `matching ordinal days in opposite eras are distinct`() {
        fun firstDay(era: Int) = GregorianCalendar(1, 0, 1).apply { set(GregorianCalendar.ERA, era) }.time
        val formatter = formatter("2026-06-01T12:00:00Z")
        assertFalse(formatter.areInSameDay(firstDay(GregorianCalendar.BC), firstDay(GregorianCalendar.AD)))
    }

    @Test
    fun `concurrent rows match independent formatters for each pattern`() {
        val formatter = formatter("2026-06-01T12:00:00Z")
        val patterns = listOf(
            DateTimeFormatter.DD_MMM_YYYY_HH_MM, DateTimeFormatter.DD_MMM_YYYY,
            DateTimeFormatter.DD_MMMM, DateTimeFormatter.HH_mm,
        )
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = List(4) { worker ->
                Callable {
                    val reference = patterns.associateWith { SimpleDateFormat(it, Locale.US) }
                    repeat(100) { index ->
                        val timestamp = Date((worker * 100L + index) * 100_000_000L)
                        val pattern = patterns[index % patterns.size]
                        assertEquals(reference.getValue(pattern).format(timestamp), formatter.formatDate(timestamp, pattern))
                    }
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
