package cl.villagranquiroz.ohm_launcher

import org.bouncycastle.cms.CMSAuthEnvelopedData
import org.bouncycastle.cms.jcajce.JceKeyTransAuthEnvelopedRecipient
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.json.JSONObject
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64

/** Data only, protected for the existing TLS identity. Never loads plugins/code. */
internal object LinkSecure {
    const val SCHEMA = "omarchy-link.secure.v1"
    const val MAX_BYTES = 256 * 1024
    fun fingerprint(certificate: X509Certificate) = MessageDigest.getInstance("SHA-256")
        .digest(certificate.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun open(wrapper: JSONObject, certificate: X509Certificate, key: PrivateKey): String {
        require(wrapper.keys().asSequence().toSet() == setOf("schema","algorithm","recipient","ciphertext"))
        require(wrapper.getString("schema") == SCHEMA && wrapper.getString("algorithm") == "CMS-AES256-GCM")
        require(wrapper.getString("recipient") == fingerprint(certificate))
        val encoded=wrapper.getString("ciphertext"); require(encoded.length <= MAX_BYTES)
        val cms=CMSAuthEnvelopedData(Base64.getDecoder().decode(encoded))
        require(cms.encryptionAlgOID == "2.16.840.1.101.3.4.1.46") // AES-256-GCM only.
        val recipients=cms.recipientInfos.recipients
        require(recipients.size == 1)
        val recipient=recipients.first()
        require(recipient.keyEncryptionAlgOID == "1.2.840.113549.1.1.7") // RSA-OAEP.
        val clear=recipient.getContent(JceKeyTransAuthEnvelopedRecipient(key).setProvider(BouncyCastleProvider()))
        try {
            require(clear.size <= MAX_BYTES)
            return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(clear)).toString()
        } finally { clear.fill(0) }
    }

    fun proof(operation: String, request: JSONObject, challenge: String, key: PrivateKey): JSONObject {
        require(Regex("[0-9a-f]{32}").matches(challenge))
        val payload=JSONObject().put("schema",SCHEMA).put("challenge",challenge)
            .put("operation",operation).put("request",request).toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= 16384)
        val signature=Signature.getInstance("SHA256withRSA").apply { initSign(key); update(payload) }.sign()
        return JSONObject().put("payload",Base64.getEncoder().encodeToString(payload))
            .put("signature",Base64.getEncoder().encodeToString(signature))
    }

    /** Strict allowlist, including all fields/roles. QML and URLs never reach native apply. */
    fun palette(document: JSONObject): OmarchyThemePalette {
        require(document.keys().asSequence().toSet() == setOf("type","palette","sha256"))
        require(document.getString("type") == "palette")
        val raw=document.getJSONObject("palette")
        require(raw.keys().asSequence().toSet() == setOf("name","mode","colors"))
        val name=raw.getString("name");require(name.isNotBlank() && name.length <= 80 && name.none { it.code < 32 })
        require(raw.getString("mode") in setOf("light","dark"))
        val colors=raw.getJSONObject("colors");require(colors.length() in 1..64)
        colors.keys().forEach { role ->
            require(Regex("[a-z][a-z0-9_]{0,39}").matches(role))
            require(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?").matches(colors.getString(role)))
        }
        // Canonical ASCII JSON is shared with Python's canonical(); roles/values
        // are ASCII and names use escaped UTF-16 code units.
        val hash=MessageDigest.getInstance("SHA-256").digest(canonical(raw).toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        require(document.getString("sha256") == hash)
        return OmarchyThemePalette.parse(raw)
    }

    fun canonical(value: Any?): String = when(value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",","{","}") { canonical(it)+":"+canonical(value.get(it)) }
        is String -> "\""+value.map { c -> when(c) {
            '\\' -> "\\\\"; '"' -> "\\\""; '\n' -> "\\n"; '\r' -> "\\r"; '\t' -> "\\t"; '\b' -> "\\b"; '\u000c' -> "\\f"
            else -> if(c.code < 32 || c.code > 126) "\\u%04x".format(c.code) else c.toString()
        } }.joinToString("")+"\""
        is Boolean, is Number -> value.toString()
        else -> error("Unsupported declarative value")
    }
}
