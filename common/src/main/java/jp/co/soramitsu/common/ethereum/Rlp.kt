package jp.co.soramitsu.common.ethereum

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/**
 * Recursive Length Prefix encoding (Ethereum yellow paper, appendix B). The wallet writes its own
 * transactions and never parses RLP from the network; [readList] only reads back the wallet's own
 * saved transactions, to check them against the transfer they belong to.
 */
object Rlp {

    sealed class Item {
        class Bytes(val value: ByteArray) : Item()
        class ItemList(val items: List<Item>) : Item()
    }

    fun bytes(value: ByteArray): Item = Item.Bytes(value)

    /** A scalar: big-endian with no leading zeros; zero is the empty string. */
    fun scalar(value: BigInteger): Item {
        require(value.signum() >= 0) { "RLP_SCALAR_NEGATIVE" }
        if (value.signum() == 0) return Item.Bytes(ByteArray(0))
        val raw = value.toByteArray()
        val stripped = if (raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        return Item.Bytes(stripped)
    }

    fun scalar(value: Long): Item = scalar(BigInteger.valueOf(value))

    fun list(vararg items: Item): Item = Item.ItemList(items.toList())

    fun list(items: List<Item>): Item = Item.ItemList(items)

    fun encode(item: Item): ByteArray = when (item) {
        is Item.Bytes -> encodeBytes(item.value)
        is Item.ItemList -> {
            val body = ByteArrayOutputStream()
            item.items.forEach { body.write(encode(it)) }
            withLength(body.toByteArray(), SHORT_LIST, LONG_LIST)
        }
    }

    private fun encodeBytes(value: ByteArray): ByteArray =
        if (value.size == 1 && (value[0].toInt() and 0xff) < SHORT_STRING) {
            value.copyOf()
        } else {
            withLength(value, SHORT_STRING, LONG_STRING)
        }

    private fun withLength(body: ByteArray, shortBase: Int, longBase: Int): ByteArray {
        val out = ByteArrayOutputStream()
        if (body.size <= 55) {
            out.write(shortBase + body.size)
        } else {
            val length = BigInteger.valueOf(body.size.toLong()).toByteArray().let {
                if (it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
            }
            out.write(longBase + length.size)
            out.write(length)
        }
        out.write(body)
        return out.toByteArray()
    }

    /**
     * The items of the single RLP list that starts at [offset] and ends exactly at the end of
     * [bytes]: each string item's bytes, null for a nested list. Anything malformed (a length past
     * the end, trailing bytes, a non-canonical length) throws [IllegalArgumentException].
     */
    fun readList(bytes: ByteArray, offset: Int = 0): List<ByteArray?> {
        val (start, length, isList) = header(bytes, offset)
        require(isList && start + length == bytes.size) { "RLP_INVALID" }
        val end = start + length
        val items = mutableListOf<ByteArray?>()
        var position = start
        while (position < end) {
            val (itemStart, itemLength, nested) = header(bytes, position)
            require(itemStart + itemLength <= end) { "RLP_INVALID" }
            items += if (nested) null else bytes.copyOfRange(itemStart, itemStart + itemLength)
            position = itemStart + itemLength
        }
        return items
    }

    /** (payload start, payload length, is a list) of the item at [position], within [bytes]. */
    private fun header(bytes: ByteArray, position: Int): Triple<Int, Int, Boolean> {
        require(position >= 0 && position < bytes.size) { "RLP_INVALID" }
        val first = bytes[position].toInt() and 0xff
        val (start, length, isList) = when {
            first < SHORT_STRING -> Triple(position, 1, false)
            first <= LONG_STRING -> {
                // One byte below 0x80 is written as itself, never with a length in front.
                require(first != SHORT_STRING + 1 || position + 1 >= bytes.size || (bytes[position + 1].toInt() and 0xff) >= SHORT_STRING) {
                    "RLP_INVALID"
                }
                Triple(position + 1, first - SHORT_STRING, false)
            }
            first < SHORT_LIST -> longHeader(bytes, position, first - LONG_STRING, false)
            first <= LONG_LIST -> Triple(position + 1, first - SHORT_LIST, true)
            else -> longHeader(bytes, position, first - LONG_LIST, true)
        }
        require(length >= 0 && start.toLong() + length <= bytes.size) { "RLP_INVALID" }
        return Triple(start, length, isList)
    }

    private fun longHeader(bytes: ByteArray, position: Int, lengthOfLength: Int, isList: Boolean): Triple<Int, Int, Boolean> {
        require(lengthOfLength in 1..4 && position.toLong() + lengthOfLength < bytes.size) { "RLP_INVALID" }
        require(bytes[position + 1] != 0.toByte()) { "RLP_INVALID" }
        var length = 0L
        for (index in 1..lengthOfLength) length = (length shl 8) or (bytes[position + index].toLong() and 0xff)
        require(length in 56..Int.MAX_VALUE.toLong()) { "RLP_INVALID" }
        return Triple(position + 1 + lengthOfLength, length.toInt(), isList)
    }

    private const val SHORT_STRING = 0x80
    private const val LONG_STRING = 0xb7
    private const val SHORT_LIST = 0xc0
    private const val LONG_LIST = 0xf7
}
