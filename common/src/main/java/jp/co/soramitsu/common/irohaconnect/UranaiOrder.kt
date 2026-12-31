package jp.co.soramitsu.common.irohaconnect

import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import jp.co.soramitsu.common.irohaconnect.ConnectNorito.Reader
import jp.co.soramitsu.common.irohaconnect.ConnectNorito.read
import jp.co.soramitsu.common.nexus.TairaTestnetContract
import org.bouncycastle.crypto.digests.Blake3Digest

/**
 * A buy must contain a global XOR transfer followed by the pinned call. A sell
 * must be a single call. Decode the actual executable before comparing the
 * complete canonical binding metadata. Never use display text supplied by the app.
 */
internal object UranaiOrder {
    internal const val CODE = "11ce5227443125c771356e8e2f62f48d73ef023becb419ce22cf0dcb8fd15181"
    internal const val ABI = "53704f53d8ca5eef21077f3f678b89dcd3d248a7ad25eb5e33514743dcd72ca5"
    private const val BUY = "9cae63ee265fc5c61d4f9887de67e453c5d90bb545c050ab417b101dc6e667ef"
    private const val SELL = "49ce652a06d5f4f286fb43652751c12269e7107b84f156010026c93ee3eab0e5"
    private const val ARGUMENTS = "iroha_data_model::smart_contract::entrypoint::EntrypointArgumentRecordV1"
    private const val TRANSFER = "iroha_data_model::isi::transfer::TransferBox"
    private const val INSTRUCTION = "(alloc::string::String, alloc::vec::Vec<u8>)"
    private const val MAX_WIRE_BYTES = 16 * 1024
    private val asset = ConnectNorito.elements("875a0dfb5998416792b16e308295372d".hexToByteArray())

    private data class Deposit(val amount: BigDecimal, val destination: ByteArray)
    private data class Arguments(val market: String, val outcome: BigInteger, val collateral: BigInteger, val minShares: BigInteger)
    private data class Order(
        val address: String,
        val binding: String,
        val summary: List<String>,
        val debit: BigDecimal,
    )
    private data class Fees(val charges: List<Pair<String, BigDecimal>>, val gas: Long)

    fun review(bytes: ByteArray, publicKey: ByteArray, now: Long): String {
        require(bytes.size in 1..MAX_WIRE_BYTES)
        val authority = IrohaConnectIdentity.account(publicKey)
        return read(bytes) {
            nested {
                tag(0)
                require(field().contentEquals(IrohaNetworkId.parse(IrohaConnectUri.NETWORK_LITERAL)))
            }
            nested { require(vector().contentEquals(authority)) }
            val created = nested { long() }
            val order = nested { batch(authority) }
            val ttl = nested { someLong() }
            require(ttl in 1..900_000 && created > 0 && created in (now - ttl + 1)..(now + 15_000))
            require(field().contentEquals(byteArrayOf(0))) // No nonce
            val fees = nested { fees() }
            val source = nested { metadata(order.binding) }
            require(field().contentEquals(byteArrayOf(0))) // No attachments
            buildList {
                addAll(order.summary)
                add("Fee payer · Your account")
                for ((kind, amount) in fees.charges) add("Maximum " + kind + " fee " + amount.toPlainString() + " XOR")
                val total = fees.charges.fold(BigDecimal.ZERO) { sum, charge -> sum + charge.second }
                add("Maximum fees " + total.toPlainString() + " XOR")
                add("Maximum total debit " + (order.debit + total).toPlainString() + " XOR")
                add("Gas limit " + fees.gas)
                add("Asset " + TairaTestnetContract.XOR_ASSET_DEFINITION_ID)
                add("From " + IrohaConnectIdentity.literal(authority))
                add("Contract " + order.address)
                add("Code " + CODE)
                add("ABI " + ABI)
                add("Network " + IrohaConnectUri.NETWORK_LITERAL)
                add("Created (ms) " + created + " · Expires (ms) " + (created + ttl))
                if (source != null) add("Source metadata " + source)
            }.joinToString("\n")
        }
    }

    private fun Reader.batch(authority: ByteArray): Order {
        tag(4)
        return nested {
            when (long()) {
                1L -> sell()
                2L -> buy(authority)
                else -> throw IllegalArgumentException("Unsupported Uranai batch")
            }
        }
    }

    private fun Reader.buy(authority: ByteArray): Order {
        val instruction = nested { tag(0); field() }
        val transfer = read(instruction) {
            nested { require(field().contentEquals("iroha.transfer".toByteArray())) }
            val frame = nested { vector() }
            read(frame) {
                framed(TRANSFER) {
                    tag(2)
                    nested {
                        nested {
                            nested { require(vector().contentEquals(authority)) }
                            require(field().contentEquals(asset))
                            nested { tag(0) }
                        }
                        val amount = nested { quantity(0) }
                        Deposit(amount, nested { vector() })
                    }
                }
            }
        }
        return nested {
            tag(1)
            nested {
                val address = nested { String(field(), Charsets.US_ASCII) }
                require(transfer.destination.contentEquals(IrohaConnectIdentity.vault(address)))
                require(field().contentEquals(CODE.hexToByteArray()))
                nested { require(field().contentEquals("buy".toByteArray())) }
                val record = nested { require(byte() == 1); nested { vector() } }
                val arguments = read(record) { arguments() }
                require(transfer.amount == arguments.collateral.toBigDecimal())
                val summary = listOf(
                    "Uranai · Buy on Taira",
                    "Market " + arguments.market,
                    "Outcome index " + arguments.outcome,
                    "Transfer to vault " + arguments.collateral + " XOR",
                    "Minimum shares " + arguments.minShares,
                    "Vault " + IrohaConnectIdentity.literal(transfer.destination),
                    "Entrypoint buy · universal",
                )
                Order(address, binding(address, instruction, record, arguments), summary, transfer.amount)
            }
        }
    }

    private fun Reader.sell(): Order = nested {
        tag(1)
        nested {
            val address = nested { String(field(), Charsets.US_ASCII) }
            // Enforce the canonical address and universal dataspace even without a deposit.
            IrohaConnectIdentity.vault(address)
            require(field().contentEquals(CODE.hexToByteArray()))
            nested { require(field().contentEquals("sell".toByteArray())) }
            val record = nested { require(byte() == 1); nested { vector() } }
            read(record) {
                framed(ARGUMENTS) {
                    require(field().contentEquals(SELL.hexToByteArray()))
                    nested {
                        count(4)
                        val market = marketId()
                        val outcome = integerPointer()
                        val shares = integerPointer()
                        val minimum = integerPointer()
                        require(outcome < BigInteger.valueOf(32))
                        require(shares.signum() > 0)
                        require(minimum.signum() > 0)
                        val payload = """{"market_id":"$market","min_collateral_out":"$minimum","outcome_index":"$outcome","shares_in":"$shares"}"""
                        val summary = listOf(
                            "Uranai · Sell on Taira",
                            "Market " + market,
                            "Outcome index " + outcome,
                            "Shares to sell " + shares,
                            "Minimum proceeds " + minimum + " XOR before fees",
                            "Entrypoint sell · universal",
                        )
                        Order(address, batchBinding(address, record, payload, null), summary, BigDecimal.ZERO)
                    }
                }
            }
        }
    }

    private fun Reader.marketId(): String =
        pointer(3, "iroha_data_model::name::model::Name", 2) {
            String(field(), Charsets.US_ASCII).also { require(it.matches(Regex("[a-zA-Z0-9_.-]{1,255}"))) }
        }

    private fun Reader.arguments(): Arguments = framed(ARGUMENTS) {
        require(field().contentEquals(BUY.hexToByteArray()))
        nested {
            count(4)
            val market = marketId()
            val outcome = integerPointer()
            val collateral = integerPointer()
            val minShares = integerPointer()
            require(outcome < BigInteger.valueOf(32))
            require(collateral.signum() > 0 && collateral <= BigInteger.valueOf(9_007_199_254_740_991L))
            Arguments(market, outcome, collateral, minShares)
        }
    }

    private fun Reader.integerPointer() =
        pointer(17, "iroha.numeric.IntValueV1", 0) { integer() }

    private fun <T> Reader.pointer(tag: Int, type: String, flags: Int, block: Reader.() -> T): T = nested {
        tag(2)
        val pointer = nested { vector() }
        read(pointer) {
            expect(byteArrayOf(0, tag.toByte(), 1))
            val size = ByteBuffer.wrap(take(4)).int
            val frame = take(size)
            expect(IrohaConnectCrypto.transactionDigest(frame))
            read(frame) { framed(type, flags, block) }
        }
    }

    /** Minimal signed 512-bit little-endian integer, zero encoded with an empty mantissa. */
    private fun Reader.integer(): BigInteger {
        val length = ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int
        require(length in 0..64)
        if (length == 0) return BigInteger.ZERO
        val bytes = take(length).reversedArray()
        val value = BigInteger(bytes)
        require(value.signum() > 0 && value.toByteArray().contentEquals(bytes))
        return value
    }

    private fun Reader.quantity(maxScale: Int): BigDecimal {
        val value = nested { integer() }
        val scale = nested { ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int }
        require(value.signum() > 0 && scale in 0..maxScale)
        require(scale == 0 || value.mod(BigInteger.TEN) != BigInteger.ZERO)
        return BigDecimal(value, scale)
    }

    private fun Reader.someLong(): Long {
        require(byte() == 1)
        return nested { long() }
    }

    private fun Reader.fees(): Fees {
        tag(0) // Authority pays. No sponsor, program, unknown fee assets or unbounded gas.
        return nested {
            val charges = nested {
                val n = long().also { require(it <= 2) }
                var previous = -1
                List(n.toInt()) {
                    nested {
                        val kind = nested { ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int }
                        require(kind in 0..1 && kind > previous)
                        previous = kind
                        require(field().contentEquals(asset))
                        val amount = nested { quantity(TairaTestnetContract.XOR_SCALE) }
                        (if (kind == 0) "Nexus" else "pipeline gas") to amount
                    }
                }
            }
            val gas = nested { someLong() }
            require(gas in 1..9_007_199_254_740_991L)
            Fees(charges, gas)
        }
    }

    private fun Reader.metadata(expected: String): String? {
        val n = long()
        require(n in 1..2)
        fun entry(name: String): String = nested {
            nested { require(field().contentEquals(name.toByteArray())) }
            nested { nested { String(field(), Charsets.US_ASCII) } }
        }
        require(entry("contract_batch_binding_v1") == expected)
        if (n == 1L) return null
        val source = entry("source")
        require(source.matches(Regex("\"[a-zA-Z0-9_.-]{1,64}\"")))
        return source
    }

    private fun digest(bytes: ByteArray): String {
        val hash = Blake3Digest()
        hash.update(bytes, 0, bytes.size)
        return ByteArray(32).also { hash.doFinal(it, 0) }.toHexString()
    }

    private fun binding(address: String, instruction: ByteArray, record: ByteArray, args: Arguments): String {
        val transferHash = digest("iroha:contract-call-batch-instruction:v1\u0000".toByteArray() +
            ConnectNorito.frame(INSTRUCTION, instruction))
        val payload = """{"collateral_in":"${args.collateral}","market_id":"${args.market}","min_shares_out":"${args.minShares}","outcome_index":"${args.outcome}"}"""
        return batchBinding(address, record, payload, transferHash)
    }

    private fun batchBinding(address: String, record: ByteArray, payload: String, transferHash: String?): String {
        val argumentsHash = digest("iroha:contract-call-batch-arguments:v1\u0000".toByteArray() + byteArrayOf(1) + record)
        val payloadHash = digest(payload.toByteArray())
        val index = if (transferHash == null) 0 else 1
        val selector = if (transferHash == null) "sell" else "buy"
        // All interpolated strings have already been restricted to canonical, escape-free alphabets.
        val prefix = if (transferHash == null) "" else
            """{"index":0,"instruction_digest_hex":"$transferHash","kind":"instruction","wire_id":"iroha.transfer"},"""
        val call = """{"abi_hash_hex":"$ABI","arguments_digest_hex":"$argumentsHash","code_hash_hex":"$CODE","contract_address":"$address","dataspace":"universal","entrypoint":"$selector","index":$index,"kind":"contract_call","payload_digest_hex":"$payloadHash"}"""
        val binding = """{"items":[$prefix$call],"version":1}"""
        val hash = digest(("iroha:contract-call-batch-binding:v1\u0000" + binding).toByteArray())
        return """{"binding":$binding,"binding_digest_hex":"$hash"}"""
    }
}
