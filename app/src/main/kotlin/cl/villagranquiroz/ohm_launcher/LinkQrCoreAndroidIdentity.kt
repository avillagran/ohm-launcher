package cl.villagranquiroz.ohm_launcher

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.KeyManager
import javax.net.ssl.X509ExtendedKeyManager

internal interface LinkQrClientIdentity {
    fun keyManagers(): Array<KeyManager>
    fun certificate(): X509Certificate
}

/** Dedicated, non-exportable AndroidKeyStore identity; never shares Flux credentials. */
internal class AndroidKeyStoreLinkQrIdentity(
    private val persistedPeerExists: () -> Boolean,
    private val alias: String = "ohm.link.qr.client.v1"
) : LinkQrClientIdentity {
    override fun keyManagers(): Array<KeyManager> {
        ensureIdentity()
        val store = keyStore()
        val key = store.getKey(alias, null) as? java.security.PrivateKey
            ?: throw IllegalStateException("Secure Link identity is incomplete")
        val chain = store.getCertificateChain(alias)?.map {
            it as? X509Certificate ?: throw IllegalStateException("Secure Link identity is incomplete")
        }?.toTypedArray() ?: throw IllegalStateException("Secure Link identity is incomplete")
        return arrayOf(LinkQrDedicatedX509KeyManager(alias, key, chain))
    }

    override fun certificate(): X509Certificate {
        ensureIdentity()
        return keyStore().getCertificate(alias) as? X509Certificate
            ?: throw IllegalStateException("Secure Link identity unavailable")
    }

    private fun ensureIdentity() {
        val store = keyStore()
        if (store.containsAlias(alias)) {
            require(store.getKey(alias, null) is java.security.PrivateKey && store.getCertificate(alias) is X509Certificate) {
                "Secure Link identity is incomplete"
            }
            return
        }
        LinkQrIdentityCreationPolicy.requireSafeToCreate(aliasPresent = false, persistedPeerPresent = persistedPeerExists())
        val now = System.currentTimeMillis()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .setCertificateSubject(javax.security.auth.x500.X500Principal("CN=Omarchy Link client"))
                .setCertificateSerialNumber(BigInteger.ONE)
                .setCertificateNotBefore(Date(now - 60_000L))
                .setCertificateNotAfter(Date(now + 10L * 365 * 24 * 60 * 60 * 1000)).build())
        }.generateKeyPair()
        val created = keyStore()
        require(created.getKey(alias, null) is java.security.PrivateKey && created.getCertificateChain(alias)?.isNotEmpty() == true) {
            "Secure Link identity creation failed"
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Prove the prehashed EC signing operation used by the platform TLS stack. */
    fun verifyTlsSigning(): Boolean {
        ensureIdentity()
        val store = keyStore()
        val key = store.getKey(alias, null) as java.security.PrivateKey
        val cert = store.getCertificate(alias) as X509Certificate
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("ohm-link-local-tls-signing-check-v2".toByteArray(Charsets.US_ASCII))
        val proof = Signature.getInstance("NONEwithECDSA").run {
            initSign(key); update(digest); sign()
        }
        return Signature.getInstance("NONEwithECDSA").run {
            initVerify(cert.publicKey); update(digest); verify(proof)
        }
    }

    companion object {
        private const val CURRENT_ALIAS = "ohm.link.qr.client.v2"
        private const val PREVIOUS_ALIAS = "ohm.link.qr.client.v1"

        /** Existing peers must keep their exact key; never recreate or rotate one implicitly. */
        fun aliasForPeer(clientPin: String?): String {
            if (clientPin == null) return CURRENT_ALIAS
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            return listOf(CURRENT_ALIAS, PREVIOUS_ALIAS).firstOrNull { candidate ->
                val cert = store.getCertificate(candidate) as? X509Certificate
                cert != null && LinkQrTlsClient.fingerprint(cert) == clientPin
            } ?: throw IllegalStateException("Saved Link identity unavailable")
        }

        /** Metadata only; the previous key is retained and is never exported or deleted. */
        fun previousIdentitySupportsTls(): Boolean? {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (!store.containsAlias(PREVIOUS_ALIAS)) return null
            val key = store.getKey(PREVIOUS_ALIAS, null) as java.security.PrivateKey
            val info = java.security.KeyFactory.getInstance(key.algorithm, "AndroidKeyStore")
                .getKeySpec(key, android.security.keystore.KeyInfo::class.java)
            return info.digests.any { it.equals(KeyProperties.DIGEST_NONE, ignoreCase = true) }
        }
    }
}

/** Exact-alias client key manager. It retains the keystore key handle and never exports it. */
internal class LinkQrDedicatedX509KeyManager(
    private val alias: String,
    private val privateKey: java.security.PrivateKey,
    chain: Array<X509Certificate>
) : X509ExtendedKeyManager() {
    private val certificateChain = chain.copyOf()

    init {
        require(alias.isNotEmpty() && certificateChain.isNotEmpty()) { "Secure Link identity is incomplete" }
        val leaf = certificateChain[0]
        leaf.checkValidity()
        require(leaf.basicConstraints < 0) { "Secure Link identity is invalid" }
        require(leaf.extendedKeyUsage?.let { "1.3.6.1.5.5.7.3.2" in it } != false) {
            "Secure Link identity is invalid"
        }
        require(leaf.keyUsage?.getOrElse(0) { false } != false) { "Secure Link identity is invalid" }
        require(keyMatchesCertificate(privateKey, leaf)) { "Secure Link identity key does not match certificate" }
    }

    override fun getClientAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? =
        if (eligible(keyType, issuers)) arrayOf(alias) else null

    override fun chooseClientAlias(
        keyTypes: Array<out String>?,
        issuers: Array<out java.security.Principal>?,
        socket: java.net.Socket?
    ): String? = keyTypes?.firstOrNull { eligible(it, issuers) }?.let { alias }

    override fun chooseEngineClientAlias(
        keyTypes: Array<out String>?,
        issuers: Array<out java.security.Principal>?,
        engine: javax.net.ssl.SSLEngine?
    ): String? = keyTypes?.firstOrNull { eligible(it, issuers) }?.let { alias }

    override fun getCertificateChain(requestedAlias: String?): Array<java.security.cert.X509Certificate>? =
        if (requestedAlias == alias) certificateChain.copyOf() else null

    override fun getPrivateKey(requestedAlias: String?): java.security.PrivateKey? =
        if (requestedAlias == alias) privateKey else null

    override fun getServerAliases(keyType: String?, issuers: Array<out java.security.Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?): String? = null
    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out java.security.Principal>?, engine: javax.net.ssl.SSLEngine?): String? = null

    private fun eligible(keyType: String?, issuers: Array<out java.security.Principal>?): Boolean {
        if (keyType == null || !keyTypeMatches(keyType, certificateChain[0].publicKey.algorithm)) return false
        if (issuers.isNullOrEmpty()) return true
        return certificateChain.any { certificate ->
            issuers.any { it == certificate.issuerX500Principal || it == certificate.subjectX500Principal }
        }
    }

    private fun keyMatchesCertificate(key: java.security.PrivateKey, certificate: X509Certificate): Boolean {
        val signatureAlgorithm = when (certificate.publicKey.algorithm.uppercase()) {
            "EC", "ECDSA" -> "SHA256withECDSA"
            "RSA" -> "SHA256withRSA"
            else -> return false
        }
        return try {
            val challenge = "ohm-link-dedicated-client-identity-v1".toByteArray(Charsets.US_ASCII)
            val signer = Signature.getInstance(signatureAlgorithm).apply { initSign(key); update(challenge) }
            val proof = signer.sign()
            Signature.getInstance(signatureAlgorithm).run { initVerify(certificate.publicKey); update(challenge); verify(proof) }
        } catch (_: Exception) { false }
    }

    private fun keyTypeMatches(requested: String, algorithm: String): Boolean {
        val base = requested.substringBefore('_')
        return when (algorithm.uppercase()) {
            "EC", "ECDSA" -> base.equals("EC", true) || base.equals("ECDSA", true)
            "RSA" -> base.equals("RSA", true)
            else -> false
        }
    }
}

internal object LinkQrIdentityCreationPolicy {
    fun requireSafeToCreate(aliasPresent: Boolean, persistedPeerPresent: Boolean) {
        if (!aliasPresent && persistedPeerPresent) throw IllegalStateException("Secure Link identity key unavailable for saved peer")
    }
}
