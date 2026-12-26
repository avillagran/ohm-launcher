package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.*
import org.junit.Test

class LinkQrCompactTest {
    /** Shared with the desktop daemon: address, ports, pin 00..1f, ticket 40..4f, secret 80..9f. */
    private val shared = "OMARCHY-LINK:3:YCUACHZCGIRDGAABAIBQIBIGA4EASCQLBQGQ4DYQCEJBGFAVCYLRQGI2DMOB2HQ7IBAUEQ2EIVDEOSCJJJFUYTKOJ6AIDAUDQSCYNB4IRGFIXDENR2HZBEMSSOKJLFUXTCMZVG44TWPJ6"

    @Test fun readsTheSharedVector() {
        assertTrue(LinkQrLivePayload.accepts(shared))
        LinkPairQr.parse(shared).use {
            assertEquals("192.168.1.31", it.host)
            assertEquals(8754 to 8755, it.port to it.bootstrapPort)
            assertEquals(hex(0..0x1f), it.serverPin)
            assertEquals(hex(0x40..0x4f), it.ticket)
            assertEquals(hex(0x80..0x9f), String(it.consumeSecretCharsForAttempt()!!))
        }
    }

    @Test fun acceptsPrivateIpv6AndASinglePort() {
        val text = "OMARCHY-LINK:3:7UJAAAAAAAAAAAAAAAAAAAAAAEQOIIHEAAAQEAYEAUDAOCAJBIFQYDIOB4IBCEQTCQKRMFYYDENBWHA5DYPUAQKCINCEKRSHJBEUUS2MJVHE7AEBQKBYJBMGQ6EITCULRSGY5D4QSGJJHFEVS2LZRGM2TOOJ3HU7"
        LinkPairQr.parse(text).use {
            assertTrue(LinkQrHost.isPrivateLiteral(it.host))
            assertEquals(8420 to 8420, it.port to it.bootstrapPort)
        }
    }

    @Test fun rejectsAlteredCodes() {
        val body = shared.removePrefix(LinkPairQr.COMPACT_PREFIX)
        for (text in listOf(body.lowercase(), body.dropLast(1), body + "A", "$body=", body.dropLast(1) + "7", body.replaceFirst('Y', '1'),
            "A".repeat(141), "BAEAQCBA" + body.drop(8), "")) {
            assertFalse(text, LinkQrLivePayload.accepts(LinkPairQr.COMPACT_PREFIX + text))
        }
        // Same bytes with the API port set to zero.
        assertFalse(LinkQrLivePayload.accepts(LinkPairQr.COMPACT_PREFIX + "YCUACHYAAARDG" + body.drop(13)))
    }

    @Test fun staysSmallEnoughForACamera() {
        val matrix = QRCodeWriter().encode(shared, BarcodeFormat.QR_CODE, 1, 1,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
        assertEquals(45, matrix.width)
    }

    private fun hex(range: IntRange) = range.joinToString("") { "%02x".format(it) }
}
