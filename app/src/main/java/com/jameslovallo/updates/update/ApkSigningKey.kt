package com.jameslovallo.updates.update

import com.android.apksig.ApkSigner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Signs APKs that were stripped. The key ships with the app, so all installs made by this app share one
 * local signer. That signer is only used for apps this app installed itself; other installs keep their
 * original signature and are never stripped.
 */
class ApkSigningKey(
    private val privateKey: PrivateKey,
    val certificates: List<X509Certificate>,
) {
    val certificateSha256: ByteArray by lazy(LazyThreadSafetyMode.NONE) {
        MessageDigest.getInstance("SHA-256").digest(certificates.first().encoded)
    }

    fun sign(input: File, output: File) {
        val config = ApkSigner.SignerConfig.Builder("updates-local", privateKey, certificates).build()
        output.delete()
        ApkSigner.Builder(listOf(config))
            .setInputApk(input)
            .setOutputApk(output)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(26)
            .build()
            .sign()
    }

    companion object {
        fun load(privateKeyDer: InputStream, certificateDer: InputStream): ApkSigningKey {
            val keyBytes = privateKeyDer.use { it.readBytes() }
            val certBytes = certificateDer.use { it.readBytes() }
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
            return ApkSigningKey(key, listOf(certificate))
        }
    }
}
