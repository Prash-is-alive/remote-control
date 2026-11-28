package org.prashisalive.tvkit

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * Trust decision for the TV's self-signed TLS certificate, scoped to one host (port of `TVTrust.swift`).
 *
 * * Only ever used for connections to the configured TV host; the hostname verifier refuses any other host.
 * * Before pairing, any certificate from that host is accepted and its SHA-256 is remembered
 *   ([observedFingerprint]) so it can be pinned once pairing succeeds (trust on first use).
 * * After pairing, only the pinned certificate is accepted; a different one fails with [TVError.CertificateChanged].
 */
class TVTrust(val host: String, val pinnedFingerprint: String?) {
    @Volatile var observedFingerprint: String? = null
        private set

    @Volatile var rejectedForPinMismatch: Boolean = false
        private set

    /** The pinning decision on its own, for tests. */
    @Synchronized
    fun decide(fingerprint: String): Boolean {
        observedFingerprint = fingerprint
        if (pinnedFingerprint != null && pinnedFingerprint != fingerprint) {
            rejectedForPinMismatch = true
            return false
        }
        rejectedForPinMismatch = false
        return true
    }

    fun accepts(requestedHost: String): Boolean = requestedHost.equals(host, ignoreCase = true)

    /** A trust manager for this TV only. A custom manager also skips Certificate Transparency, which a self-signed cert can't pass. */
    val trustManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            throw CertificateException("Client certificates are not used")

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("The TV sent no certificate")
            if (!decide(fingerprint(leaf.encoded))) throw CertificateException("The TV's certificate changed")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    companion object {
        fun fingerprint(certificateDER: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(certificateDER).joinToString("") { "%02x".format(it) }
    }
}
