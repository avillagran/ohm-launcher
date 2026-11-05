package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkQrLivePayloadTest {
    private fun payload(): String {
        val json = """{"v":1,"host":"192.168.1.31","port":8754,"bootstrap":8755,"pin":"${"a".repeat(64)}","ticket":"${"b".repeat(32)}","secret":"${"c".repeat(64)}"}"""
        return LinkPairQr.PREFIX + LinkQrBase64Url.encode(json.toByteArray())
    }

    @Test fun decodesLiveLumaWithRowPaddingAndAcceptsStrictPayload() {
        val expected = payload()
        val matrix = QRCodeWriter().encode(expected, BarcodeFormat.QR_CODE, 768, 768)
        val stride = matrix.width + 32
        val bytes = ByteArray(stride * matrix.height) { 0xff.toByte() }
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            bytes[y * stride + x] = if (matrix[x, y]) 0 else 0xff.toByte()
        }
        val decoded = OmarchyQrDecoder.decode(bytes, matrix.width, matrix.height, stride, 1)
        assertEquals(expected, decoded)
        assertTrue(LinkQrLivePayload.accepts(requireNotNull(decoded)))
    }

    @Test fun rejectsLegacyAndUnrelatedQrWithoutTreatingThemAsLinks() {
        assertFalse(LinkQrLivePayload.accepts("https://example.com"))
        assertFalse(LinkQrLivePayload.accepts("omarchy://192.168.1.31:8753"))
        assertFalse(LinkQrLivePayload.accepts("OMARCHY-LINK:1:invalid"))
        assertFalse(LinkQrLivePayload.accepts("OMARCHY-LINK:1:" + "a".repeat(2048)))
    }

    @Test fun validationDoesNotConsumeTheReturnedPairingPayload() {
        val text = payload()
        assertTrue(LinkQrLivePayload.accepts(text))
        LinkPairQr.parse(text).use { parsed ->
            val secret = requireNotNull(parsed.consumeSecretCharsForAttempt())
            assertEquals(64, secret.size)
            secret.fill('\u0000')
        }
    }
}
