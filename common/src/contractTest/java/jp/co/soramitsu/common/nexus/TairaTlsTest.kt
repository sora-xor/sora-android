package jp.co.soramitsu.common.nexus

import java.io.IOException
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.jsse.BCSSLSocket
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider
import org.bouncycastle.tls.crypto.impl.jcajce.JcaTlsCryptoProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The TLS that Android 8 and 9 use for Taira, against servers inside the test. */
class TairaTlsTest {
    @Test
    fun onlyAPhoneWithoutTls13GetsTheReplacement() {
        assertNotNull(TairaTls.factoryUnlessPhoneSpeaksTls13(arrayOf("TLSv1", "TLSv1.1", "TLSv1.2")))
        assertNull(TairaTls.factoryUnlessPhoneSpeaksTls13(arrayOf("TLSv1.2", "TLSv1.3")))
        val phoneSpeaksTls13 = "TLSv1.3" in SSLContext.getDefault().defaultSSLParameters.protocols
        assertEquals(phoneSpeaksTls13, TairaTls.socketFactoryFor(TAIRA) == null)
    }

    @Test
    fun noOtherHostGetsTheReplacement() {
        val others = listOf(null, "", "sora.org", "minamoto.sora.org", "taira.sora.org.example.com", "TAIRA.sora.org ")
        others.forEach { assertNull(it, TairaTls.socketFactoryFor(it)) }
    }

    @Test
    fun aTairaConnectionUsesTheReplacementOnlyWhereThePhoneNeedsIt() {
        val connection = TairaTls.open(URL(TairaTestnetContract.TORII_ROOT + "/health")) as HttpsURLConnection
        val expected = TairaTls.socketFactoryFor(TAIRA) ?: HttpsURLConnection.getDefaultSSLSocketFactory()
        assertEquals(expected, connection.sslSocketFactory)
        val other = TairaTls.open(URL("https://example.com/")) as HttpsURLConnection
        assertEquals(HttpsURLConnection.getDefaultSSLSocketFactory(), other.sslSocketFactory)
    }

    @Test
    fun theHandshakeIsTls13AndNamesTaira() = TestServer(TAIRA).use { server ->
        server.connect(Tls13SocketFactory(TAIRA) { server.trust() }).use { socket ->
            socket.startHandshake()
            assertEquals("TLSv1.3", socket.session.protocol)
            assertEquals(server.certificate, socket.session.peerCertificates.first())
        }
        assertEquals(listOf(TAIRA), server.requestedNames())
    }

    @Test
    fun aSocketMadeWithoutAHostStillNamesAndChecksTaira() = TestServer(TAIRA).use { server ->
        val socket = Tls13SocketFactory(TAIRA) { server.trust() }.createSocket() as SSLSocket
        socket.use {
            it.connect(server.address(), TIMEOUT_MILLIS)
            it.soTimeout = TIMEOUT_MILLIS
            it.startHandshake()
        }
        assertEquals(listOf(TAIRA), server.requestedNames())
    }

    @Test
    fun theOwnHttpsClientOfThePhoneWorksOnIt() = TestServer(LOCAL).use { server ->
        val factory = Tls13SocketFactory(LOCAL) { server.trust() }
        repeat(2) {
            val connection = URL("https://$LOCAL:${server.port}/health").openConnection() as HttpsURLConnection
            connection.sslSocketFactory = factory
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            assertEquals(200, connection.responseCode)
            assertEquals("Healthy", connection.inputStream.use { it.readBytes().decodeToString() })
        }
    }

    @Test
    fun aCertificateForAnotherNameIsRefused() = TestServer("taira.example.com").use { server ->
        assertRefused(server, Tls13SocketFactory(TAIRA) { server.trust() })
    }

    @Test
    fun aCertificateThePhoneDoesNotTrustIsRefused() = TestServer(TAIRA).use { server ->
        assertRefused(server, Tls13SocketFactory(TAIRA))
        TestServer(TAIRA).use { other -> assertRefused(server, Tls13SocketFactory(TAIRA) { other.trust() }) }
    }

    @Test
    fun aServerWithoutTls13IsRefused() = TestServer(TAIRA, protocol = "TLSv1.2").use { server ->
        assertRefused(server, Tls13SocketFactory(TAIRA) { server.trust() })
    }

    private fun assertRefused(server: TestServer, factory: Tls13SocketFactory) {
        server.connect(factory).use { socket -> assertThrows(IOException::class.java) { socket.startHandshake() } }
    }

    private class TestServer(name: String, protocol: String = "TLSv1.3") : AutoCloseable {
        private val keys: KeyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        val certificate: X509Certificate = certificateFor(name, keys)
        private val names = LinkedBlockingQueue<List<String>>()
        private val listener = listen(protocol)
        val port: Int get() = listener.localPort

        init {
            thread(isDaemon = true) {
                while (!listener.isClosed) {
                    val socket = runCatching { listener.accept() as SSLSocket }.getOrNull() ?: continue
                    thread(isDaemon = true) { runCatching { socket.use(::answer) } }
                }
            }
        }

        fun address() = InetSocketAddress(InetAddress.getByName(LOOPBACK), port)

        /** A socket as the phone's HTTPS client makes it: the plain connection first, TLS on top. */
        fun connect(factory: Tls13SocketFactory): SSLSocket {
            val plain = Socket().apply { connect(address(), TIMEOUT_MILLIS); soTimeout = TIMEOUT_MILLIS }
            return factory.createSocket(plain, TAIRA, port, true) as SSLSocket
        }

        fun trust(): Array<TrustManager> = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(emptyStore().apply { setCertificateEntry("server", certificate) }) }
            .trustManagers

        /** The names the client asked for. The server may still be finishing the handshake. */
        fun requestedNames(): List<String>? = names.poll(TIMEOUT_MILLIS.toLong(), TimeUnit.MILLISECONDS)

        override fun close() = listener.close()

        private fun answer(socket: SSLSocket) {
            socket.soTimeout = TIMEOUT_MILLIS
            socket.startHandshake()
            (socket as BCSSLSocket).bcSession.requestedServerNames
                .mapNotNull { name -> runCatching { SNIHostName(name.encoded).asciiName }.getOrNull() }
                .let(names::add)
            val input = socket.inputStream.bufferedReader(Charsets.ISO_8859_1)
            while (true) {
                do { val line = input.readLine() ?: return } while (line.isNotEmpty())
                socket.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 7\r\n\r\nHealthy".toByteArray())
                socket.outputStream.flush()
            }
        }

        private fun listen(protocol: String): SSLServerSocket {
            val password = "test".toCharArray()
            val provider = BouncyCastleJsseProvider(false, JcaTlsCryptoProvider().setProvider(BouncyCastleProvider()))
            val identity = KeyManagerFactory.getInstance("PKIX", provider)
                .apply { init(emptyStore().apply { setKeyEntry("server", keys.private, password, arrayOf(certificate)) }, password) }
            val context = SSLContext.getInstance("TLS", provider).apply { init(identity.keyManagers, null, SecureRandom()) }
            return (context.serverSocketFactory.createServerSocket(0, 4, InetAddress.getByName(LOOPBACK)) as SSLServerSocket)
                .apply { enabledProtocols = arrayOf(protocol) }
        }

        private fun emptyStore() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
    }

    private companion object {
        const val TAIRA = "taira.sora.org"
        const val LOCAL = "localhost"
        const val LOOPBACK = "127.0.0.1"
        const val TIMEOUT_MILLIS = 30_000
        const val DAY_MILLIS = 86_400_000L

        fun certificateFor(name: String, keys: KeyPair): X509Certificate {
            val signing = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
            val now = System.currentTimeMillis()
            val body = V3TBSCertificateGenerator().apply {
                setSerialNumber(ASN1Integer(BigInteger.valueOf(now)))
                setSignature(signing)
                setIssuer(X500Name("CN=$name"))
                setSubject(X500Name("CN=$name"))
                setStartDate(Time(Date(now - DAY_MILLIS)))
                setEndDate(Time(Date(now + DAY_MILLIS)))
                setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(keys.public.encoded))
                setExtensions(ExtensionsGenerator().apply {
                    addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, name)))
                }.generate())
            }.generateTBSCertificate()
            val signature = Signature.getInstance("SHA256withECDSA")
                .run { initSign(keys.private); update(body.encoded); sign() }
            val encoded = DERSequence(arrayOf(body, signing, DERBitString(signature))).encoded
            return CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
        }
    }
}
