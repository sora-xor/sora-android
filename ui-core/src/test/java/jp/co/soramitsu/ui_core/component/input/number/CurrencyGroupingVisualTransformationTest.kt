package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.TransformedText
import java.text.DecimalFormatSymbols
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CurrencyGroupingVisualTransformationTest {

    private val amounts = listOf(
        "", "0", "1", "12", "123", "1234", "123456", "1234567", "1234567890",
        "0.", "0.5", "1234.", "1234.56", "1234567.123456789012345678",
    )

    @Test
    fun `amounts are shown in groups of three`() {
        assertEquals("", shown(plain(), ""))
        assertEquals("123", shown(plain(), "123"))
        assertEquals("1,234", shown(plain(), "1234"))
        assertEquals("1,234,567.123456789", shown(plain(), "1234567.123456789"))
        assertEquals("1,234.5%", shown(percent(), "1234.5"))
    }

    /** Compose checks every answer against these bounds and throws an IllegalStateException outside them. */
    @Test
    fun `every position stays inside its own text`() {
        for (transformation in listOf(plain(), percent())) {
            for (amount in amounts) transformation.filter(AnnotatedString(amount)).assertInside(amount)
        }
    }

    /**
     * Android 17 looks for a suggested selection in the background and asks the map it was given at the start.
     * By then the amount can be another one.
     */
    @Test
    fun `an amount keeps its positions after it was changed`() {
        for (transformation in listOf(plain(), percent())) {
            for (before in amounts) {
                for (after in amounts) {
                    val shownBefore = transformation.filter(AnnotatedString(before))
                    val positions = shownBefore.positions(before)

                    transformation.filter(AnnotatedString(after))

                    shownBefore.assertInside(before)
                    assertEquals("\"$before\" after \"$after\"", positions, shownBefore.positions(before))
                }
            }
        }
    }

    private fun plain() = CurrencyGroupingVisualTransformation(DecimalFormatSymbols(Locale.US))

    private fun percent() = CurrencyGroupingVisualTransformation(DecimalFormatSymbols(Locale.US), suffix = "%")

    private fun shown(transformation: CurrencyGroupingVisualTransformation, amount: String) =
        transformation.filter(AnnotatedString(amount)).text.text

    private fun TransformedText.positions(amount: String): Pair<List<Int>, List<Int>> =
        (0..amount.length).map(offsetMapping::originalToTransformed) to
            (0..text.length).map(offsetMapping::transformedToOriginal)

    private fun TransformedText.assertInside(amount: String) {
        val (toShown, toOriginal) = positions(amount)
        assertTrue("\"$amount\" shown as \"$text\": $toShown", toShown.all { it in 0..text.length })
        assertTrue("\"$amount\" shown as \"$text\": $toOriginal", toOriginal.all { it in 0..amount.length })
    }
}
