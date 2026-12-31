package jp.co.soramitsu.common.irohaconnect

/** A Taira network that a Connect link may name. Both use the wallet's Taira account. */
data class IrohaConnectLedger(
    val networkIdLiteral: String,
    val toriiRoot: String,
    /** True: the wallet signs bridge transfers here and nothing else. False: everything except bridge transfers. */
    val isBridge: Boolean = false,
) {
    init {
        IrohaNetworkId.parse(networkIdLiteral)
    }
}

object IrohaConnectLedgers {
    val taira = IrohaConnectLedger(IrohaConnectUri.NETWORK_LITERAL, IrohaConnectUri.TORII_ROOT)

    /** Where the network answers that the TONSWAP bridge locks XOR and KUSD on. Only Connect uses it. */
    const val BRIDGE_TORII_ROOT = "https://taira.sora.org:9445"

    /** The id of that network, `hash:<64 hex>#<4 hex>`. Null until it is founded; links for it are refused until then. */
    val BRIDGE_NETWORK_ID: String? = null

    val all: List<IrohaConnectLedger> = listOfNotNull(taira, BRIDGE_NETWORK_ID?.let(::bridge))

    fun bridge(networkId: String) = IrohaConnectLedger(networkId, BRIDGE_TORII_ROOT, isBridge = true)
}
