package jp.co.soramitsu.common.nexus

/**
 * Shared exact-decimal wire contract for Nexus balances, fees, quotes, sends, history, and durable
 * pending records. The value stays a decimal string/BigDecimal throughout transaction handling.
 */
object NexusQuantityContract {
    // General read/display admission bound. The current Taira XOR signing writer separately
    // enforces scale <= 9 and the signed-512 magnitude encoded by current Norito.
    const val MAX_SCALE = 255
    const val MAX_WIRE_CHARACTERS = 4_096

    fun isWireQuantity(value: String): Boolean = fractionDigits(value) >= 0

    fun isInputQuantity(value: String): Boolean = fractionDigits(value, allowTrailingPoint = true) >= 0

    fun hasScaleAtMost(value: String, maximumScale: Int): Boolean {
        require(maximumScale in 0..MAX_SCALE)
        return fractionDigits(value) in 0..maximumScale
    }

    /** Plain nonnegative decimal with redundant fractional zeros removed. */
    fun canonicalWireQuantityOrNull(value: String): String? = canonicalWireQuantityOrNull(value, MAX_SCALE)

    internal fun canonicalWireQuantityOrNull(value: String, maximumScale: Int): String? {
        require(maximumScale in 0..MAX_SCALE)
        val scale = fractionDigits(value)
        if (scale !in 0..maximumScale) return null
        if (scale == 0 || value.last() != '0') return value

        var end = value.length
        while (value[end - 1] == '0') end--
        if (value[end - 1] == '.') end--
        return value.substring(0, end)
    }

    /** Returns -1 for a spelling outside the bounded ASCII decimal grammar. */
    private fun fractionDigits(value: String, allowTrailingPoint: Boolean = false): Int {
        if (value.isEmpty() || value.length > MAX_WIRE_CHARACTERS || value[0] !in '0'..'9') return -1
        var index = 1
        if (value[0] != '0') {
            while (index < value.length && value[index] in '0'..'9') index++
        }
        if (index == value.length) return 0
        if (value[index] != '.') return -1
        val scale = value.lastIndex - index
        if (scale > MAX_SCALE || (scale == 0 && !allowTrailingPoint)) return -1
        for (position in index + 1 until value.length) {
            if (value[position] !in '0'..'9') return -1
        }
        return scale
    }

    fun isTairaXorQuantity(value: String): Boolean =
        hasScaleAtMost(value, TairaTestnetContract.XOR_SCALE)
}
