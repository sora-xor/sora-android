package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import java.text.DecimalFormatSymbols

internal const val DIGITS_PER_GROUP = 3

class CurrencyGroupingVisualTransformation(
    private val decimalFormatSymbols: DecimalFormatSymbols,
    suffix: String = "",
) : VisualTransformation {

    private val suffix = suffix.takeUnless { it.isBlank() }.orEmpty()

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val firstDigit = if (raw.first() == decimalFormatSymbols.minusSign) 1 else 0
        val integerEnd = raw.indexOf(decimalFormatSymbols.decimalSeparator).let { if (it < 0) raw.length else it }
        val separators = (integerEnd - firstDigit - 1).coerceAtLeast(0) / DIGITS_PER_GROUP
        if (separators == 0 && suffix.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        // Append complete groups from left to right so no insertion shifts the remaining digits.
        val firstSeparator = integerEnd - separators * DIGITS_PER_GROUP
        val grouped = buildString(raw.length + separators + suffix.length) {
            append(raw, 0, firstSeparator)
            for (start in firstSeparator until integerEnd step DIGITS_PER_GROUP) {
                append(decimalFormatSymbols.groupingSeparator)
                append(raw, start, start + DIGITS_PER_GROUP)
            }
            append(raw, integerEnd, raw.length)
            append(suffix)
        }
        val mapping = RangeBasedOffsetMapping(firstSeparator, separators, raw.length)
        return TransformedText(
            text = AnnotatedString(
                text = grouped,
                spanStyles = text.spanStyles.grouped(mapping),
                paragraphStyles = text.paragraphStyles.grouped(mapping),
            ),
            offsetMapping = mapping,
        )
    }

    private fun <T> List<AnnotatedString.Range<T>>.grouped(mapping: OffsetMapping): List<AnnotatedString.Range<T>> =
        if (isEmpty()) this else map { range ->
            range.copy(
                start = mapping.originalToTransformed(range.start),
                end = mapping.originalToTransformed(range.end),
            )
        }
}
