@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package jp.co.soramitsu.sora.neon

import android.view.KeyEvent
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextSelection
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.LocalTextClassifierCoroutineContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.util.Locale
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.ui_core.component.input.number.BasicNumberInput
import jp.co.soramitsu.ui_core.component.input.number.DefaultCursorPosition
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The amount field with real key presses, on frames the test counts out one by one. */
@RunWith(AndroidJUnit4::class)
class AmountFieldTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** What the screen behind the field holds, and what the field told it. */
    private val amount = mutableStateOf<BigDecimal?>(null)
    private val told = mutableListOf<BigDecimal>()
    private val suggestions = TestCoroutineScheduler()

    private fun show(onValueChanged: (BigDecimal) -> Unit = { amount.value = it }) {
        val dispatcher = StandardTestDispatcher(suggestions)
        compose.setContent {
            SoraAppTheme {
                CompositionLocalProvider(LocalTextClassifierCoroutineContext provides dispatcher) {
                    BasicNumberInput(
                        modifier = Modifier.fillMaxWidth(),
                        initial = amount.value,
                        textStyle = TextStyle(fontSize = 48.sp),
                        enabled = true,
                        precision = 18,
                        defaultCursorPosition = DefaultCursorPosition.START,
                        decimalFormatSymbols = DecimalFormatSymbols(Locale.US),
                        onValueChanged = { told += it; onValueChanged(it) },
                    )
                }
            }
        }
        field().performClick()
        compose.waitForIdle()
    }

    private fun field() = compose.onNode(hasSetTextAction())
    private fun shown() = field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun selection() = field().fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]

    private fun press(char: Char) = compose.runOnUiThread {
        val code = if (char == '.') KeyEvent.KEYCODE_PERIOD else KeyEvent.KEYCODE_0 + char.digitToInt()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            compose.activity.window.decorView.dispatchKeyEvent(KeyEvent(action, code))
        }
    }

    private fun frames(count: Int) = repeat(count) { compose.mainClock.advanceTimeByFrame() }

    private fun settle() {
        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
    }

    private fun clear() {
        compose.runOnUiThread { amount.value = null }
        settle()
        assertEquals("", shown())
        told.clear()
    }

    @Test fun everyKeyIsKeptHoweverFastItIsTyped() {
        show()
        val wrong = mutableListOf<String>()
        for ((typed, expected) in listOf("1234567" to "1,234,567", "0.57" to "0.57", ".57" to "0.57", "1050.25" to "1,050.25")) {
            for (gap in 0..5) {
                clear()
                compose.mainClock.autoAdvance = false
                for (char in typed) {
                    press(char)
                    frames(gap)
                }
                settle()
                if (shown() != expected || amount.value?.compareTo(BigDecimal(typed)) != 0) {
                    wrong += "$typed, $gap frames apart: shown ${shown()}, amount ${amount.value}"
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test fun aScreenThatAnswersLateDoesNotUndoTyping() {
        val answers = ArrayDeque<BigDecimal>()
        show { answers += it }
        val wrong = mutableListOf<String>()
        for (late in 1..3) {
            for (gap in 1..4) {
                clear()
                answers.clear()
                compose.mainClock.autoAdvance = false
                for (char in "1234567") {
                    press(char)
                    if (answers.size > late) compose.runOnUiThread { amount.value = answers.removeFirst() }
                    frames(gap)
                }
                while (answers.isNotEmpty()) {
                    compose.runOnUiThread { amount.value = answers.removeFirst() }
                    frames(gap)
                }
                settle()
                // TextSelectionRange addresses the seven input digits. EditableText includes two visual commas.
                if (shown() != "1,234,567" || amount.value?.compareTo(BigDecimal("1234567")) != 0 || selection() != TextRange(7)) {
                    wrong += "$late keys late, $gap frames apart: shown ${shown()}, cursor ${selection()}, amount ${amount.value}"
                }
                // Verify that the next physical key actually appends at the end, even as the commas move.
                press('8')
                compose.runOnUiThread { amount.value = answers.removeFirst() }
                settle()
                assertEquals("12,345,678", shown())
                assertEquals(BigDecimal("12345678"), amount.value)
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The field must never go on showing another amount than the one the screen works with. */
    @Test fun aScreenThatStaysAtAnOlderAmountIsFollowed() {
        val limit = BigDecimal("12")
        show { if (it <= limit) amount.value = it }
        for (char in "123") press(char)
        compose.runOnUiThread { amount.value = limit }
        settle()
        assertEquals("12", shown())
        assertEquals(limit, amount.value)
    }

    @Test fun anAmountTheScreenChoosesReplacesTheTypedOne() {
        show()
        for (char in "1234") press(char)
        settle()
        compose.runOnUiThread { amount.value = BigDecimal("98765.4321") }
        compose.waitForIdle()
        assertEquals("98,765.4321", shown())
        assertEquals(TextRange(0), selection())
        compose.runOnUiThread { amount.value = BigDecimal("1234") }
        compose.waitForIdle()
        assertEquals("1,234", shown())
    }

    @Test fun theScreenIsToldEachAmountOnce() {
        show()
        compose.mainClock.autoAdvance = false
        for (char in "105") {
            press(char)
            frames(1)
        }
        settle()
        assertEquals(listOf("1", "10", "105"), told.map(BigDecimal::toPlainString))
    }

    /** A long press asks Android for a better selection. The amount can change before the answer comes. */
    @Test fun aLateSelectionSuggestionDoesNotCrashAChangedAmount() {
        val asked = mutableListOf<String>()
        compose.runOnUiThread {
            compose.activity.getSystemService(TextClassificationManager::class.java).setTextClassifier(object : TextClassifier {
                override fun suggestSelection(request: TextSelection.Request): TextSelection {
                    asked += request.text.toString()
                    return TextSelection.Builder(request.startIndex, request.endIndex).build()
                }
            })
        }
        amount.value = BigDecimal("1234")
        show()
        field().performTouchInput { longClick(Offset(60f, centerY)) }
        compose.waitForIdle()
        assertFalse(selection().collapsed)
        assertEquals(emptyList<String>(), asked)

        compose.runOnUiThread { amount.value = BigDecimal.ONE }
        compose.waitForIdle()
        compose.runOnUiThread { suggestions.runCurrent() }
        compose.waitForIdle()

        assertEquals(listOf("1,234"), asked)
        assertEquals("1", shown())
    }
}
