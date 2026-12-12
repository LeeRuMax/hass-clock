package io.github.leerumax.hassclock.compat

import android.content.Context
import android.util.Log
import io.github.leerumax.hassclock.R
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * TLS backport: adds the Let's Encrypt roots the system trust store is missing.
 *
 * - Android < 7.1.1 does not ship ISRG Root X1. Since the DST Root CA X3 cross-sign
 *   was retired, every Let's Encrypt certificate fails on those devices.
 * - Android <= 13 does not ship ISRG Root X2 (ECDSA). Let's Encrypt ECDSA chains
 *   (E5–E9, and the 2026 "Generation Y" YE1–YE3 → Root YE → X2) fail on those devices
 *   whenever the server does not also send the X2-by-X1 cross-sign.
 *   Observed on Android 7.1.1 (API 25): RadioBrowser lookups failed -> "stream unavailable".
 *
 * At startup we look at the actual system store: if both roots are present, nothing
 * changes (platform default factory). Otherwise we trust the system store PLUS the
 * bundled roots, with TLS 1.2 explicitly enabled on every socket.
 */
object Tls {
    private const val TAG = "HassClockTls"

    @Volatile
    private var factory: SSLSocketFactory? = null

    /** Call once from Application.onCreate(). Makes every HttpsURLConnection use the backport if needed. */
    fun install(context: Context) {
        runCatching {
            val f = buildFactoryIfNeeded(context.applicationContext) ?: return
            factory = f
            HttpsURLConnection.setDefaultSSLSocketFactory(f)
        }.onFailure { Log.w(TAG, "TLS backport init failed, using platform defaults", it) }
    }

    @Volatile
    private var trustManager: javax.net.ssl.X509TrustManager? = null

    fun socketFactory(): SSLSocketFactory =
        factory ?: (SSLSocketFactory.getDefault() as SSLSocketFactory)

    /** Backport trust manager (system CAs + ISRG roots), or null when the platform default is used. */
    fun backportTrustManager(): javax.net.ssl.X509TrustManager? = trustManager

    /** Backport socket factory, or null when the platform default is used. */
    fun backportSocketFactory(): SSLSocketFactory? = factory

    /**
     * Opens a TLS socket the safe way on every API level:
     * TCP connect with timeout, then wrap with the hostname so SNI is sent, then
     * handshake and verify the hostname (SSLSocketFactory does not do that by itself).
     */
    fun connect(host: String, port: Int, timeoutMs: Int): Socket {
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(host, port), timeoutMs)
            val ssl = socketFactory().createSocket(plain, host, port, true) as SSLSocket
            enableModernProtocols(ssl)
            ssl.soTimeout = timeoutMs.coerceAtLeast(5_000)
            ssl.startHandshake()
            val ok = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)
            if (!ok) {
                runCatching { ssl.close() }
                throw javax.net.ssl.SSLPeerUnverifiedException("Hostname $host not verified")
            }
            return ssl
        } catch (t: Throwable) {
            runCatching { plain.close() }
            throw t
        }
    }

    private fun enableModernProtocols(s: SSLSocket) {
        val wanted = s.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
        if (wanted.isNotEmpty()) {
            val enabled = (s.enabledProtocols.toSet() + wanted).toTypedArray()
            runCatching { s.enabledProtocols = enabled }
        }
    }

    /** Returns null when the system store already contains every bundled root. */
    private fun buildFactoryIfNeeded(context: Context): SSLSocketFactory? {
        val cf = CertificateFactory.getInstance("X.509")

        // Bundled Let's Encrypt roots.
        val bundled = mutableListOf<Pair<String, X509Certificate>>()
        for ((name, res) in listOf("isrg_x1" to R.raw.isrg_root_x1, "isrg_x2" to R.raw.isrg_root_x2)) {
            runCatching {
                context.resources.openRawResource(res).use { input ->
                    bundled += name to (cf.generateCertificate(input) as X509Certificate)
                }
            }.onFailure { Log.w(TAG, "Could not load $name", it) }
        }

        // All system (and user-installed) CAs.
        val system = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        val systemCerts = system.aliases().toList().mapNotNull { system.getCertificate(it) as? X509Certificate }

        val missing = bundled.filter { (_, root) ->
            systemCerts.none { it.subjectX500Principal == root.subjectX500Principal && it.publicKey == root.publicKey }
        }
        if (missing.isEmpty()) return null
        Log.i(TAG, "System trust store lacks ${missing.joinToString { it.first }}: enabling TLS backport")

        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        systemCerts.forEachIndexed { i, cert -> ks.setCertificateEntry("sys_$i", cert) }
        bundled.forEach { (name, cert) -> ks.setCertificateEntry(name, cert) }

        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        trustManager = tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().firstOrNull()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        return Tls12SocketFactory(ctx.socketFactory)
    }

    /** Delegating factory that forces TLS 1.2 on for every socket it creates. */
    private class Tls12SocketFactory(private val d: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        private fun p(s: Socket): Socket = s.also { if (it is SSLSocket) enableModernProtocols(it) }
        override fun createSocket(): Socket = p(d.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            p(d.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = p(d.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: java.net.InetAddress, localPort: Int): Socket =
            p(d.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: java.net.InetAddress, port: Int): Socket = p(d.createSocket(host, port))
        override fun createSocket(address: java.net.InetAddress, port: Int, localAddress: java.net.InetAddress, localPort: Int): Socket =
            p(d.createSocket(address, port, localAddress, localPort))
    }
}
