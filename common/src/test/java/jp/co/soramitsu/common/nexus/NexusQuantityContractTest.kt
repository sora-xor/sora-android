package jp.co.soramitsu.common.nexus

import java.math.BigDecimal
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusQuantityContractTest {

    @Test
    fun `wire and input quantities share the 255 digit scale boundary`() {
        val maximumScale = quantityWithScale(NexusQuantityContract.MAX_SCALE)
        val overMaximumScale = quantityWithScale(NexusQuantityContract.MAX_SCALE + 1)

        assertTrue(NexusQuantityContract.isWireQuantity(maximumScale))
        assertFalse(NexusQuantityContract.isWireQuantity(overMaximumScale))
        assertTrue(NexusQuantityContract.isInputQuantity(maximumScale))
        assertFalse(NexusQuantityContract.isInputQuantity(overMaximumScale))
    }

    @Test
    fun `wire quantities reject normalization and exponent coercion`() {
        assertFalse(NexusQuantityContract.isWireQuantity(" 1"))
        assertFalse(NexusQuantityContract.isWireQuantity("1 "))
        assertFalse(NexusQuantityContract.isWireQuantity("1e3"))
        assertFalse(NexusQuantityContract.isWireQuantity("+1"))
    }

    @Test
    fun `draft amount accepts an unfinished decimal but the wire requires fraction digits`() {
        listOf("0", "1", "10.0", "0.000000001").forEach {
            assertTrue(it, NexusQuantityContract.isInputQuantity(it))
            assertTrue(it, NexusQuantityContract.isWireQuantity(it))
        }
        listOf("0.", "1.").forEach {
            assertTrue(it, NexusQuantityContract.isInputQuantity(it))
            assertFalse(it, NexusQuantityContract.isWireQuantity(it))
        }
    }

    @Test
    fun `both input and wire reject partial parses and non ASCII quantities`() {
        listOf(
            "", ".", ".5", "01", "00.1", "-1", "-0", "1,25", "1.2.3", "1XOR",
            "1e3", "1e+", "+1", "１", "١", "1\n", "1\r", "1\t", " 1", "1 ", "1\u0000",
        ).forEach {
            assertFalse(it, NexusQuantityContract.isInputQuantity(it))
            assertFalse(it, NexusQuantityContract.isWireQuantity(it))
        }
    }

    @Test
    fun `wire character budget applies before parsing to both input and read quantities`() {
        val limit = NexusQuantityContract.MAX_WIRE_CHARACTERS
        listOf("9".repeat(limit), "9".repeat(limit - 2) + ".1").forEach {
            assertTrue(NexusQuantityContract.isInputQuantity(it))
            assertTrue(NexusQuantityContract.isWireQuantity(it))
            assertFalse(NexusQuantityContract.isInputQuantity(it + "1"))
            assertFalse(NexusQuantityContract.isWireQuantity(it + "1"))
        }
    }

    @Test
    fun `asset scale limits count trailing zeros and never round excess precision`() {
        assertTrue(NexusQuantityContract.hasScaleAtMost("1", 0))
        assertFalse(NexusQuantityContract.hasScaleAtMost("1.0", 0))
        assertTrue(NexusQuantityContract.hasScaleAtMost("1.00", 2))
        assertFalse(NexusQuantityContract.hasScaleAtMost("1.000", 2))
        assertFalse(NexusQuantityContract.hasScaleAtMost("1.", 2))
        assertTrue(NexusQuantityContract.isTairaXorQuantity("0.000000001"))
        assertFalse(NexusQuantityContract.isTairaXorQuantity("0.0000000001"))
        assertFalse(NexusQuantityContract.isTairaXorQuantity("1.0000000000"))
    }

    @Test
    fun `normalization agrees with exact decimal arithmetic across the admitted wire grammar`() {
        val random = Random(82017)
        val values = mutableListOf(
            "0", "0.00", "12000", "12000.00", "10.0100", "0.00001", "1.", "01.00", "1e2",
            "9".repeat(4096), "1" + "0".repeat(4092) + ".00", quantityWithScale(255), quantityWithScale(256),
        )
        repeat(256) {
            val whole = if (it % 3 == 0) "0" else random.nextInt(1, Int.MAX_VALUE).toString()
            val fraction = buildString { repeat(random.nextInt(1, 251)) { append(random.nextInt(10)) } }
            values += "$whole.$fraction" + "0".repeat(random.nextInt(7))
        }
        val wire = Regex("(?:0|[1-9][0-9]*)(?:\\.[0-9]{1,255})?")
        for (value in values) {
            val expected = if (value.length <= 4096 && wire.matches(value)) BigDecimal(value).stripTrailingZeros().toPlainString() else null
            assertEquals(value, expected, NexusQuantityContract.canonicalWireQuantityOrNull(value))
        }
    }

    private fun quantityWithScale(scale: Int): String =
        "0." + "0".repeat(scale - 1) + "1"
}
