package app.rekorder.conference

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * TLS für den Konferenzmodus: pro Raum ein selbst-signiertes Zertifikat (BouncyCastle, damit es
 * auf JVM und Android ohne interne APIs läuft). Der Client pinnt den SHA-256-Fingerabdruck des
 * Server-Zertifikats – im WLAN gibt es keine CA, der Fingerabdruck kommt über den QR-Code des Masters.
 */
object Tls {

    data class RoomCert(val certificate: X509Certificate, val privateKey: PrivateKey, val fingerprint: String)

    fun generateRoomCert(): RoomCert {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val now = Date()
        val until = Date(now.time + 365L * 24 * 3600 * 1000)
        val name = X500Name("CN=rekorder-conference")
        val builder = JcaX509v3CertificateBuilder(name, BigInteger(64, SecureRandom()), now, until, name, kp.public)
        val cert = JcaX509CertificateConverter()
            .getCertificate(builder.build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private)))
        return RoomCert(cert, kp.private, fingerprint(cert))
    }

    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }

    fun serverContext(rc: RoomCert, password: String = "rekorder"): SSLContext {
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null)
            setKeyEntry("room", rc.privateKey, password.toCharArray(), arrayOf(rc.certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(ks, password.toCharArray()) }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    }

    /** Client-Context, das nur das Zertifikat mit dem erwarteten Fingerabdruck akzeptiert. */
    fun clientContext(expectedFingerprint: String): SSLContext {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = check(chain)
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = check(chain)
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            private fun check(chain: Array<X509Certificate>) {
                val fp = fingerprint(chain[0])
                if (fp != expectedFingerprint) throw CertificateException("Zertifikats-Fingerabdruck stimmt nicht")
            }
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
    }

    fun serverSocket(ctx: SSLContext, port: Int = 0): SSLServerSocket =
        ctx.serverSocketFactory.createServerSocket(port) as SSLServerSocket

    /**
     * Verbindet mit Connect-/Handshake-Timeout (sonst hängt eine tote Gegenstelle ewig);
     * schlägt bei falschem Fingerabdruck mit SSLHandshakeException fehl.
     */
    fun clientSocket(
        ctx: SSLContext,
        host: String,
        port: Int,
        connectTimeoutMs: Int = 10_000,
        handshakeTimeoutMs: Int = 15_000,
    ): SSLSocket {
        val s = ctx.socketFactory.createSocket() as SSLSocket
        s.connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
        s.soTimeout = handshakeTimeoutMs
        s.startHandshake()
        s.soTimeout = 0 // nach dem Handshake wieder blockierend lesen
        return s
    }
}
