package jp.co.soramitsu.ui_core.component.input.number

import androidx.compose.ui.text.input.OffsetMapping

/**
 * [RangeBasedOffsetMapping] is an implementation of [OffsetMapping]
 * that determines offsetMapping for clients like BasicTextField that can utilize
 * movable cursor
 *
 * It belongs to one text and never changes: Compose keeps it and can ask it again after
 * the text was changed, and it throws when an answer lies outside the text it was made for
 *
 * [RangeBasedOffsetMapping] has some optimization over straightforward implementation
 * of OffsetMapping (iteration over transformed, and untransformed strings to determine offset)
 * Main intention behind this optimization: cursor movement should not lag when
 * it tries to understand its next position offset to improve user experience
 *
 * In order to achieve this, we will reduce length of possible checkpoints from max possible
 * which is the length of transformed string (e.g., 123,456,789.12345, length would be 17 chars)
 * to just a length of a list of insertions that should be jump over by user (in string 123,456,789.12345,
 * length of a list of insertions would 3, due to 3 grouping separators in exponent part
 * that were inserted)
 *
 * String of length 17, or something similar is not a heavy operation for a CPU, but
 * its implementation with some extension functions, and not in-place list sorting, or mappings
 * as Internet bloggers can suggest can badly result on smoothness of cursor movement animation
 * In addition, length equal to 17, or similar to it is not always guaranteed but UX can be harmed
 *
 * @param jumpOverRanges - is a list of IntRanges that MUST be provided in ASC order
 */
internal class RangeBasedOffsetMapping(
    private val transformedText: String,
    private val jumpOverRanges: List<IntRange>,
) : OffsetMapping {

    /*
        Look for condition variables names to see main logic
     */
    override fun originalToTransformed(offset: Int): Int {
        var offsetToOffset = 0

        for (range in jumpOverRanges) {
            val isOffsetInPreviousRange = (range.first - offsetToOffset) > offset

            if (isOffsetInPreviousRange)
                break

            val isRangeEndEqualsEntireTextLength = range.last == transformedText.length

            if (isRangeEndEqualsEntireTextLength)
                return range.first

            val isOffsetReadyToBeJumped = (range.first - offsetToOffset) == offset

            if (isOffsetReadyToBeJumped)
                return range.last

            offsetToOffset += range.last - range.first
        }

        return offset + offsetToOffset
    }


    /*
        Look for condition variables names to see main logic
     */
    override fun transformedToOriginal(offset: Int): Int {
        var offsetToOffset = 0

        for (range in jumpOverRanges) {
            val isOffsetInPreviousRange = range.first > offset

            if (isOffsetInPreviousRange)
                break

            val isRangeEndEqualsEntireTextLength = range.last == transformedText.length

            if (isRangeEndEqualsEntireTextLength)
                return range.first - offsetToOffset

            val isOffsetInCurrentRange = range.first <= offset && range.last > offset

            if (isOffsetInCurrentRange)
                return range.first - offsetToOffset

            offsetToOffset += range.last - range.first
        }

        return offset - offsetToOffset
    }
}
