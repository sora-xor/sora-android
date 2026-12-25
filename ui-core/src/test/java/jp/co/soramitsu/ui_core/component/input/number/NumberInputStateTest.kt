package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumberInputStateTest {

    private val symbols = DecimalFormatSymbols(Locale.US)
    private val formatter = DecimalFormatSymbolsBigDecimalFormatter().apply { decimalPrecision = 4 }
    private val state = NumberInputState()

    private fun type(text: String, cursor: Int = text.length) =
        state.type(TextFieldValue(text, TextRange(cursor)), formatter, symbols)?.toPlainString()

    private fun compare(amount: String?) = state.compare(amount?.toBigDecimal(), formatter, symbols)

    private fun show(amount: String?, cursor: DefaultCursorPosition = DefaultCursorPosition.END) =
        state.show(amount?.toBigDecimal(), cursor, formatter, symbols)

    private fun assertField(text: String, cursor: Int = text.length) =
        assertEquals(text to TextRange(cursor), state.value.text to state.value.selection)

    @Test
    fun `a key is in the field as soon as it was typed`() {
        assertEquals("1", type("1"))
        assertField("1")
        assertEquals("12", type("12"))
        assertField("12")
    }

    @Test
    fun `a refused key leaves the field as it was`() {
        type("1.2345")
        for (refused in listOf("1.23456", "1.23.45", "1.2x345")) assertNull(type(refused))
        assertField("1.2345")
    }

    @Test
    fun `moving the cursor tells the screen nothing`() {
        type("123")
        assertNull(type("123", cursor = 1))
        assertField("123", cursor = 1)
    }

    /** With two keys before the next redraw, the text arrives as it was typed and not as it was shown. */
    @Test
    fun `the cursor stays behind the digit that was typed`() {
        type(".5")
        assertField("0.5")
        type("0075")
        assertField("75")
        type("07.5", cursor = 2)
        assertField("7.5", cursor = 1)
    }

    @Test
    fun `text the keyboard is still composing stays that way`() {
        state.type(TextFieldValue("12", TextRange(2), composition = TextRange(0, 2)), formatter, symbols)
        assertEquals(TextRange(0, 2), state.value.composition)
    }

    @Test
    fun `answers that come after more was typed are late`() {
        for (text in listOf("1", "12", "123")) type(text)
        assertEquals(ScreenAmount.LATE_ANSWER, compare("1"))
        assertEquals(ScreenAmount.LATE_ANSWER, compare("12"))
        assertEquals(ScreenAmount.SHOWN, compare("123"))
        assertField("123")
    }

    @Test
    fun `the screen can skip answers`() {
        for (text in listOf("1", "12", "123", "1234")) type(text)
        assertEquals(ScreenAmount.LATE_ANSWER, compare("123"))
        assertEquals("an amount before the last answer is a new one", ScreenAmount.NEW, compare("12"))
    }

    @Test
    fun `a digit typed and deleted again does not mix up the answers`() {
        for (text in listOf("1", "12", "1")) type(text)
        assertEquals(ScreenAmount.SHOWN, compare("1"))
        assertEquals(ScreenAmount.LATE_ANSWER, compare("12"))
        assertEquals(ScreenAmount.SHOWN, compare("1"))
    }

    @Test
    fun `an answer can be written differently`() {
        type("1.50")
        assertEquals(ScreenAmount.SHOWN, compare("1.5"))
        type("")
        assertEquals("nothing typed is told as zero", ScreenAmount.SHOWN, compare(null))
    }

    @Test
    fun `an amount the screen chose is new`() {
        type("12")
        assertEquals(ScreenAmount.NEW, compare("7"))
        show("7", DefaultCursorPosition.START)
        assertField("7", cursor = 0)
        assertEquals("the typed amount no longer counts", ScreenAmount.NEW, compare("12"))
    }

    @Test
    fun `typed amounts are forgotten after a while`() {
        type("1")
        type("12")
        state.stopWaiting()
        assertEquals(ScreenAmount.NEW, compare("1"))
        assertEquals(ScreenAmount.SHOWN, compare("12"))
    }

    @Test
    fun `zero and nothing are an empty field`() {
        for (nothing in listOf(null, "0")) {
            show("5")
            show(nothing)
            assertField("")
            assertEquals(ScreenAmount.SHOWN, compare(nothing))
        }
    }

    @Test
    fun `an amount with too many decimals is not cut off`() {
        show("1.5")
        show("1.23456")
        assertField("1.5")
    }
}
