package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.concurrent.TimeUnit

class LinkSecureTest {
    @Test fun playIdentityIsGranularAndAllUnrelatedPacketsAreRejected() {
        val body=JSONObject(FluxWire.identity("a".repeat(32),"Fixture",playStore=true,dialect=FluxDialect.FLUX)).getJSONObject("body")
        for(key in listOf("incomingCapabilities","outgoingCapabilities")) {
            val caps=body.getJSONArray(key);assertEquals(1,caps.length());assertEquals(FluxHerdr.TYPE,caps.getString(0))
        }
        for(type in listOf("flux.clipboard","flux.share.request","flux.notification","flux.mpris","flux.omarchy.theme","flux.unknown")) {
            assertNull(FluxControlFrames.decode(JSONObject().put("type",type).put("body",JSONObject()).toString(),FluxDialect.FLUX,true,true,true,true))
        }
    }
    @Test fun opensslCmsGcmAndExistingAndroidIdentityInteroperateAndRejectTampering() {
        val material=FluxIdentity.createMaterial("a".repeat(32))
        val root=Files.createTempDirectory("link-cms-interop-").toFile()
        try {
            val cert=root.resolve("certificate.pem")
            cert.writeText("-----BEGIN CERTIFICATE-----\n"+Base64.getMimeEncoder(64,byteArrayOf(10)).encodeToString(material.certificate.encoded)+"\n-----END CERTIFICATE-----\n")
            val clear="{\"synthetic\":true}"
            val process=ProcessBuilder("openssl","cms","-encrypt","-binary","-outform","DER","-aes-256-gcm","-recip",cert.path,
                "-keyopt","rsa_padding_mode:oaep","-keyopt","rsa_oaep_md:sha256","-keyopt","rsa_mgf1_md:sha256").start()
            process.outputStream.use { it.write(clear.toByteArray()) }
            val encrypted=process.inputStream.readBytes();assertTrue(process.waitFor(5,TimeUnit.SECONDS));assertEquals(0,process.exitValue())
            val wrapper=JSONObject().put("schema",LinkSecure.SCHEMA).put("algorithm","CMS-AES256-GCM")
                .put("recipient",LinkSecure.fingerprint(material.certificate)).put("ciphertext",Base64.getEncoder().encodeToString(encrypted))
            assertEquals(clear,LinkSecure.open(wrapper,material.certificate,material.privateKey))
            encrypted[encrypted.lastIndex]=(encrypted.last().toInt() xor 1).toByte()
            wrapper.put("ciphertext",Base64.getEncoder().encodeToString(encrypted))
            assertThrows(Exception::class.java) { LinkSecure.open(wrapper,material.certificate,material.privateKey) }
        } finally { root.deleteTreeNoFollow() }
    }
    @Test fun proofSignsExactIntentAndPaletteNeverAcceptsCodeOrExtraFields() {
        val material=FluxIdentity.createMaterial("b".repeat(32))
        val request=JSONObject().put("text","synthetic\n  ").put("id","c".repeat(32))
        val proof=LinkSecure.proof("reply",request,"d".repeat(32),material.privateKey)
        val payload=Base64.getDecoder().decode(proof.getString("payload"))
        assertEquals(request.toString(),JSONObject(String(payload)).getJSONObject("request").toString())
        val verifier=Signature.getInstance("SHA256withRSA").apply { initVerify(material.certificate);update(payload) }
        assertTrue(verifier.verify(Base64.getDecoder().decode(proof.getString("signature"))))
        val palette=JSONObject().put("name","Síntético").put("mode","light").put("colors",JSONObject().put("accent","#00ffff"))
        val hash=MessageDigest.getInstance("SHA-256").digest(LinkSecure.canonical(palette).toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val doc=JSONObject().put("type","palette").put("palette",palette).put("sha256",hash)
        assertEquals("Síntético",LinkSecure.palette(doc).name)
        palette.put("source","qml")
        assertThrows(IllegalArgumentException::class.java) { LinkSecure.palette(doc) }
        assertNull(FluxHerdr.decode(JSONObject().put("kind","output").put("pane",FluxHerdr.CATALOG)
            .put("text",JSONObject().put("schema",FluxHerdr.SCHEMA).put("kind","catalog").put("instances",org.json.JSONArray()).toString()),requireSecure=true))
    }
}
