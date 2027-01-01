package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.math.BigDecimal
import java.text.DecimalFormatSymbols

/** What an amount from the screen behind the field means for the field. */
internal enum class ScreenAmount {
    /** It is the amount the field shows. */
    SHOWN,

    /** The field sent it a moment ago and more was typed since. Newer answers should follow. */
    LATE_ANSWER,

    /** The screen chose it. */
    NEW,
}

/**
 * The text of a [BasicNumberInput].
 *
 * A key is taken or refused at once, before the field is drawn again. The text field falls back to the text
 * it was last given on every redraw, so a key that waited for a coroutine was lost to the next one.
 */
internal class NumberInputState {

    var value by mutableStateOf(TextFieldValue())
        private set

    /** Typed amounts the screen has not answered yet, the oldest first. */
    private val unanswered = ArrayDeque<BigDecimal>()

    /** The last text the screen was told, null once it chose an amount itself. */
    private var toldText: String? = null

    /** Counts the amounts told to the screen. */
    var toldCount by mutableIntStateOf(0)
        private set

    /** Takes what the keyboard made of the text. Returns the amount to tell the screen, if there is one. */
    fun type(
        typed: TextFieldValue,
        formatter: DecimalFormatSymbolsValueFormatter<BigDecimal>,
        symbols: DecimalFormatSymbols,
    ): BigDecimal? {
        val text = formatter.formatStringValueOrAbort(typed.text, symbols) ?: return null

        val selection = when {
            isOnlyAppendable(text, symbols) -> TextRange(text.length)
            /* Formatting changes the start of the text, so the cursor keeps its distance from the end */
            else -> typed.selection.movedBy(text.length - typed.text.length, text.length)
        }
        /* An unchanged text keeps what the keyboard is still composing: without it the keyboard starts over */
        value = if (text == typed.text) typed.copy(selection = selection) else TextFieldValue(text, selection)

        if (text == toldText) return null

        return formatter.convertFromString(text, symbols).also {
            toldText = text
            toldCount++
            unanswered += it
        }
    }

    fun compare(
        amount: BigDecimal?,
        formatter: DecimalFormatSymbolsValueFormatter<BigDecimal>,
        symbols: DecimalFormatSymbols,
    ): ScreenAmount {
        val received = amount ?: BigDecimal.ZERO
        val shown = formatter.convertFromString(value.text, symbols)

        /* Answers come in the order the amounts were told, but the screen can skip some */
        val answered = unanswered.indexOfFirst { it.compareTo(received) == 0 }
        repeat(answered + 1) { unanswered.removeFirst() }

        return when {
            shown == received -> ScreenAmount.SHOWN
            answered == -1 -> ScreenAmount.NEW
            /* The same number, written differently: 1.50 came back as 1.5 */
            shown.compareTo(received) == 0 -> ScreenAmount.SHOWN
            else -> ScreenAmount.LATE_ANSWER
        }
    }

    /** From here on every amount is one the screen chose. */
    fun stopWaiting() = unanswered.clear()

    /** Shows an amount the screen chose. One with more decimals than the token has leaves the text as it is. */
    fun show(
        amount: BigDecimal?,
        cursor: DefaultCursorPosition,
        formatter: DecimalFormatSymbolsValueFormatter<BigDecimal>,
        symbols: DecimalFormatSymbols,
    ) {
        stopWaiting()
        toldText = null

        val text = formatter.formatStringValueOrAbort(formatter.convertToString(amount, symbols), symbols) ?: return
        val atEnd = cursor == DefaultCursorPosition.END || isOnlyAppendable(text, symbols)
        value = TextFieldValue(text, TextRange(if (atEnd) text.length else 0))
    }

    private fun isOnlyAppendable(text: String, symbols: DecimalFormatSymbols) =
        text.isEmpty() || text == "0" || text == "0${symbols.decimalSeparator}" ||
            text == "${symbols.minusSign}0${symbols.decimalSeparator}"

    private fun TextRange.movedBy(change: Int, length: Int) =
        TextRange((start + change).coerceIn(0, length), (end + change).coerceIn(0, length))
}
