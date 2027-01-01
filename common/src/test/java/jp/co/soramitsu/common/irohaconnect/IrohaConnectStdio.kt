package jp.co.soramitsu.common.irohaconnect

import jp.co.soramitsu.common.nexus.IrohaAddressCodec
import jp.co.soramitsu.common.nexus.TairaTestnetContract

/** Local integration harness for the pinned JS peer. No wallet storage or network calls. */
object IrohaConnectStdio {
    internal const val NOW = 1_800_000_000_000L
    // Public test seed from apps/web/src/lib/irohaBatch.test.ts in Uranai.
    internal val seed get() = "CCF31D85E3B32A4BEA59987CE0C78E3B8E2DB93881468AB2435FE45D5C9DCD53".hexToByteArray()

    @JvmStatic
    fun main(args: Array<String>) {
        val uri = readlnOrNull() ?: return
        // Lets the peer sign bridge transfers before the wallet's network has the bridge.
        val launch = IrohaConnectUri.parse(uri, TairaTestnetContract.HAS_BRIDGE || System.getProperty("connect.test.bridge") == "true")
        val controller = seed
        val publicKey = IrohaConnectCrypto.publicKey(controller)
        val address = IrohaAddressCodec.encode(publicKey, launch.network.chainDiscriminant)
        val auth = IrohaConnectCrypto.deriveOffchainSeed(controller, launch.networkIdBytes)
        val registration = IrohaConnectSigningKey(IrohaConnectCrypto.publicKey(auth), 1)
        IrohaConnectWalletSession(launch, NOW).use { session ->
            while (true) {
                val input = IrohaConnectEncoding.base64Decode(readlnOrNull() ?: break)
                val response = when (val event = session.receive(input, NOW)) {
                    is IrohaConnectSessionEvent.PairingRequested ->
                        session.approvePairing(address, publicKey, NOW) { IrohaConnectCrypto.signEd25519(controller, it) }
                    is IrohaConnectSessionEvent.SigningRequested -> {
                        val raw = event.review.kind == IrohaConnectSigningKind.RAW
                        val token = event.review.requestToken
                        if (!event.review.isReviewable) session.rejectRequest(token, NOW)
                        else session.approveRequest(token, NOW, if (raw) registration else null) {
                            IrohaConnectCrypto.signEd25519(if (raw) auth else controller, it)
                        }
                    }
                    is IrohaConnectSessionEvent.SendFrame -> event
                    is IrohaConnectSessionEvent.Closed -> break
                    else -> continue
                }
                println(IrohaConnectEncoding.base64(response.bytes))
            }
        }
        controller.fill(0)
        auth.fill(0)
    }
}
