package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class LinkQrImageDecoderTest {
    private fun decode(pixels: IntArray, width: Int, height: Int): String? {
        val implementation = runCatching {
            Class.forName("cl.villagranquiroz.ohm_launcher.LinkQrImageDecoder")
        }.getOrNull()
        assertNotNull("A local decoder is required; secure QR credentials must not use an HTTP camera hop", implementation)
        val type = checkNotNull(implementation)
        return type.getMethod("decode", IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(type.getField("INSTANCE").get(null), pixels, width, height) as? String
    }

    @Test fun decodesSystemCameraPixelsLocally() {
        val payload = "OMARCHY-LINK:1:c3ludGhldGlj"
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 360, 360)
        val pixels = IntArray(360 * 360) { index ->
            if (matrix[index % 360, index / 360]) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        assertEquals(payload, decode(pixels, 360, 360))
    }

    @Test fun rejectsInvalidOrOversizedPixelPlanes() {
        assertNull(decode(intArrayOf(), 0, 0))
        assertNull(decode(IntArray(4), 3, 3))
        assertNull(decode(intArrayOf(), Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test fun ordinaryPhotoIsNotAPairingPayload() {
        assertNull(decode(IntArray(100 * 100) { 0xff808080.toInt() }, 100, 100))
    }
}
