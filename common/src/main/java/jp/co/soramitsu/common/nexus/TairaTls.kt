package jp.co.soramitsu.common.nexus

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.KeyStore
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCryptoProvider

private const val TLS_1_3 = "TLSv1.3"

/**
 * Taira's node accepts only TLS 1.3, which Android has offered to apps since Android 10. On
 * Android 8 and 9 the connections to Taira run on Bouncy Castle's TLS instead, and still trust
 * exactly the certificates the phone trusts. No other connection of the app uses it.
 */
object TairaTls {
    private val tairaHost: String = URI(TairaTestnetContract.TORII_ROOT).host

    private val tairaFactory: SSLSocketFactory? by lazy { factoryUnlessPhoneSpeaksTls13(phoneProtocols()) }

    /** Null for every other host, and where the phone speaks TLS 1.3 itself. */
    fun socketFactoryFor(host: String?): SSLSocketFactory? = if (host == tairaHost) tairaFactory else null

    internal fun open(url: URL): HttpURLConnection {
        val connection = url.openConnection() as HttpURLConnection
        if (connection is HttpsURLConnection) {
            socketFactoryFor(url.host)?.let { connection.sslSocketFactory = it }
        }
        return connection
    }

    internal fun factoryUnlessPhoneSpeaksTls13(protocols: Array<String>): SSLSocketFactory? =
        if (TLS_1_3 in protocols) null else Tls13SocketFactory(tairaHost)

    private fun phoneProtocols(): Array<String> = SSLContext.getDefault().defaultSSLParameters.protocols
}

/**
 * TLS 1.3 sockets to one host. The certificate must be issued for [host], whatever address the
 * socket goes to: a caller that forgets to compare the name is still safe.
 */
internal class Tls13SocketFactory(
    private val host: String,
    trustManagers: () -> Array<TrustManager> = ::phoneTrustManagers,
) : SSLSocketFactory() {
    // Making it takes a moment on an old phone, so the first connection does it on its own thread.
    private val sockets: SSLSocketFactory by lazy {
        // Handed over directly: a provider registered in the phone's list would serve other code too.
        val provider = BouncyCastleJsseProvider(false, JcaTlsCryptoProvider().setProvider(BouncyCastleProvider()))
        SSLContext.getInstance(TLS_1_3, provider)
            .apply { init(null, trustManagers(), SecureRandom()) }
            .socketFactory
    }

    override fun getDefaultCipherSuites(): Array<String> = sockets.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = sockets.supportedCipherSuites

    override fun createSocket(): Socket = restricted(sockets.createSocket())

    override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        restricted(sockets.createSocket(socket, host, port, autoClose))

    override fun createSocket(host: String, port: Int): Socket = restricted(sockets.createSocket(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        restricted(sockets.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = restricted(sockets.createSocket(host, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        restricted(sockets.createSocket(address, port, localAddress, localPort))

    /** Runs before the handshake, which starts with the first byte sent. */
    private fun restricted(socket: Socket): Socket {
        socket as BCSSLSocket
        socket.setHost(host)
        socket.parameters = socket.parameters.apply {
            protocols = arrayOf(TLS_1_3)
            // What Android itself offers. Taira's node ends a handshake that names a group it
            // prefers without a key share for it, as Bouncy Castle's own longer list does.
            namedGroups = arrayOf("x25519", "secp256r1", "secp384r1")
            endpointIdentificationAlgorithm = "HTTPS"
        }
        return socket
    }
}

private fun phoneTrustManagers(): Array<TrustManager> =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }
        .trustManagers
