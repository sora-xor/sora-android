package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.ui.text.input.OffsetMapping

/**
 * Each text owns its mapping because Compose can query an old selection after the next edit.
 * After the first group, a separator occurs every three original or four displayed characters.
 * Both sides of that separator belong to the same original cursor position.
 */
internal class RangeBasedOffsetMapping(
    private val firstSeparator: Int,
    private val separatorCount: Int,
    private val originalLength: Int,
) : OffsetMapping {

    override fun originalToTransformed(offset: Int): Int =
        offset + separatorsBefore(offset, DIGITS_PER_GROUP)

    override fun transformedToOriginal(offset: Int): Int {
        // The suffix is decoration. A tap anywhere in it goes to the end of the amount.
        if (offset >= originalLength + separatorCount) return originalLength
        return offset - separatorsBefore(offset, DIGITS_PER_GROUP + 1)
    }

    private fun separatorsBefore(offset: Int, stride: Int): Int =
        if (offset <= firstSeparator) 0 else minOf(separatorCount, 1 + (offset - firstSeparator - 1) / stride)
}
