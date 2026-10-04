package cl.villagranquiroz.ohm_launcher

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class OmarchyQrTest {
    private val query = "id=omarchy-pc&token=0123456789abcdef0123456789abcdef"
    private val native = "omarchy://192.168.1.31:8753?$query"

    @Test fun nativeAndLegacyQrReachTheSameLocalPeer() {
        assertEquals(native, OmarchyQrPayload.nativeUri(native))
        assertEquals(native, OmarchyQrPayload.nativeUri("http://192.168.1.31:8753/pair?$query"))
        assertEquals(native, OmarchyQrPayload.nativeUri("OMARCHY://192.168.1.31:8753?$query"))
    }

    @Test fun localIpv4Ipv6AndMdnsAreAcceptedWithoutDiscovery() {
        for (host in listOf("10.2.3.4", "172.31.2.3", "169.254.2.3", "[fd12::7]", "[fe80::7]", "omarchy.local")) {
            assertNotNull(host, OmarchyQrPayload.nativeUri("omarchy://$host:8753?$query"))
        }
    }

    @Test fun externalOrLoopbackDestinationsAreRejected() {
        for (host in listOf("8.8.8.8", "127.0.0.1", "0.0.0.0", "172.32.1.2", "[::1]", "[2001:4860::8888]", "example.com", "local", "bad-.local")) {
            assertNull(host, OmarchyQrPayload.nativeUri("omarchy://$host:8753?$query"))
        }
    }

    @Test fun credentialsAndAuthorityAreStrict() {
        val values = listOf(
            "omarchy://192.168.1.31:8753?id=pc", "omarchy://192.168.1.31:8753?token=",
            "$native&token=other", "$native&cmd=open", "$native#fragment",
            "omarchy://user@192.168.1.31:8753?$query", "omarchy://192.168.1.31:0?$query",
            "omarchy://192.168.1.31:65536?$query", "omarchy://192.168.1.31?$query",
            "omarchy://192.168.1.31:8753/other?$query", "omarchy://192.168.1.31:8753?token=%00",
            "http://192.168.1.31:8753/other?$query", "https://192.168.1.31:8753/pair?$query",
            "intent://192.168.1.31:8753?$query", "omarchy://192.168.1.31:8753?token=%",
        )
        values.forEach { assertNull(it, OmarchyQrPayload.nativeUri(it)) }
        assertNull(OmarchyQrPayload.nativeUri(native + "x".repeat(4096)))
    }

    @Test fun encodedPeerNameIsPreserved() {
        val value = "omarchy://192.168.1.31:8753?id=PC+%C3%B1%26uno&token=test"
        val parsed = OmarchyPeerUri.parse(requireNotNull(OmarchyQrPayload.nativeUri(value)))!!
        assertEquals("PC ñ&uno", parsed.id)
        assertEquals("test", parsed.token)
    }

    private fun frame(value: String, padding: Int = 0, stride: Int = 1, rotate: Boolean = false): Triple<ByteArray, Int, Int> {
        val size = 320
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size)
        val row = size * stride + padding
        val bytes = ByteArray(row * size) { 127 }
        for (y in 0 until size) for (x in 0 until size) {
            val black = if (rotate) matrix[y, size - 1 - x] else matrix[x, y]
            bytes[y * row + x * stride] = if (black) 0 else 255.toByte()
        }
        return Triple(bytes, size, row)
    }

    @Test fun decodesRealQrLuma() {
        val (bytes, size, row) = frame(native)
        assertEquals(native, OmarchyQrDecoder.decode(bytes, size, size, row, 1))
    }

    @Test fun decodesPaddedAndRotatedCameraPlanes() {
        val (bytes, size, row) = frame(native, padding = 17, rotate = true)
        assertEquals(native, OmarchyQrDecoder.decode(bytes, size, size, row, 1))
    }

    @Test fun decodesInterleavedPixelsAndLegacyHttpWithoutBrowser() {
        val legacy = "http://192.168.1.31:8753/pair?$query"
        val (bytes, size, row) = frame(legacy, padding = 16, stride = 2)
        val decoded = OmarchyQrDecoder.decode(bytes, size, size, row, 2)
        assertEquals(legacy, decoded)
        assertEquals(native, OmarchyQrPayload.nativeUri(requireNotNull(decoded)))
    }

    @Test fun malformedTruncatedOrOversizedFramesFailClosed() {
        val (bytes, size, row) = frame(native)
        assertNull(OmarchyQrDecoder.decode(bytes.copyOf(bytes.size - 1), size, size, row, 1))
        assertNull(OmarchyQrDecoder.decode(bytes, 0, size, row, 1))
        assertNull(OmarchyQrDecoder.decode(bytes, size, size, row - 1, 1))
        assertNull(OmarchyQrDecoder.decode(bytes, size, size, row, 0))
        assertNull(OmarchyQrDecoder.decode(bytes, 1920, 1920, Int.MAX_VALUE, 4))
        assertNull(OmarchyQrDecoder.decode(ByteArray(1), size, size, Int.MAX_VALUE, 1))
        assertNull(OmarchyQrDecoder.decode(ByteArray(size * size) { 255.toByte() }, size, size, row, 1))
    }
}
