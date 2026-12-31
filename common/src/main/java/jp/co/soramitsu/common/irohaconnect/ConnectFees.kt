package jp.co.soramitsu.common.irohaconnect

import java.math.BigDecimal
import jp.co.soramitsu.common.irohaconnect.ConnectNorito.Reader
import jp.co.soramitsu.common.nexus.TairaTestnetContract

/** The most that the signer lets the network charge, each in XOR. A kind without a limit permits no charge. */
internal data class ConnectFees(val charges: List<Pair<String, BigDecimal>>, val gas: Long?) {
    val total: BigDecimal get() = charges.fold(BigDecimal.ZERO) { sum, charge -> sum + charge.second }
}

/** XOR, as the wire spells its asset definition. */
internal val connectXor: ByteArray = ConnectNorito.elements("875a0dfb5998416792b16e308295372d".hexToByteArray())

internal fun Reader.fees(gasRequired: Boolean = true): ConnectFees {
    tag(0) // Authority pays. No sponsor, program, unknown fee assets or unbounded gas.
    return nested {
        val charges = nested {
            val n = long().also { require(it <= 2) }
            var previous = -1L
            List(n.toInt()) {
                nested {
                    val kind = nested { unsignedInt() }
                    require(kind in 0..1 && kind > previous)
                    previous = kind
                    require(field().contentEquals(connectXor))
                    val amount = nested { quantity(TairaTestnetContract.XOR_SCALE) }
                    (if (kind == 0L) "Nexus" else "pipeline gas") to amount
                }
            }
        }
        val gas = nested { optionalLong() }
        require(if (gas == null) !gasRequired else gas in 1..9_007_199_254_740_991L)
        ConnectFees(charges, gas)
    }
}

/** A transaction may live 15 minutes, and its maker's clock may run 15 seconds ahead. */
internal fun requireCurrent(created: Long, ttl: Long, now: Long) =
    require(ttl in 1..900_000 && created > 0 && created in (now - ttl + 1)..(now + 15_000))
