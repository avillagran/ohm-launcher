package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Official v0.10.1 sendFile/ShareText bodies (internal/core/share.go at
 * 1605304ac1bf6b132472fa248238be3d05ff1899); no sockets, files, trust or permissions. */
class FluxOfficialShareCompatibilityTest {
    private fun offer(dialect: FluxDialect, open: Any? = null, count: Int = 1): String {
        val body = JSONObject().put("filename", "synthetic.txt").put("lastModified", 1700000000000L)
            .put("numberOfFiles", count).put("totalPayloadSize", 9L * count)
        if (open != null) body.put("open", open)
        val frame = JSONObject().put("id", 1L).put("type", FluxWire.type(FluxWire.SHARE, dialect)).put("body", body)
            .put("payloadSize", 9).put("payloadTransferInfo", JSONObject().put("port", 1739))
        return requireNotNull(FluxWire.incoming(frame.toString(), dialect)).toString()
    }

    @Test fun officialSingleFileWithoutOpenAndExplicitFalseAreAcceptedBothDialects() {
        for (dialect in FluxDialect.entries) for (open in listOf(null, false)) {
            assertEquals(FluxIncomingFile("synthetic.txt", 9, 1739), FluxIncomingFileParser.parse(offer(dialect, open)))
        }
    }

    @Test fun openTrueInvalidTypeAndBatchRemainRejected() {
        for (open in listOf(true, "false", 0, JSONObject.NULL))
            assertNull(FluxIncomingFileParser.parse(offer(FluxDialect.FLUX, open)))
        assertNull(FluxIncomingFileParser.parse(offer(FluxDialect.FLUX, count = 2)))
    }

    @Test fun officialEpochAndPreEpochModificationDatesAreAdvisoryIntegers() {
        for (date in listOf(0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE)) {
            val frame = JSONObject(offer(FluxDialect.FLUX))
            frame.getJSONObject("body").put("lastModified", date)
            assertNotNull(FluxIncomingFileParser.parse(frame.toString()))
        }
        for (invalid in listOf("0", 1.5, JSONObject.NULL)) {
            val frame = JSONObject(offer(FluxDialect.FLUX))
            frame.getJSONObject("body").put("lastModified", invalid)
            assertNull(FluxIncomingFileParser.parse(frame.toString()))
        }
    }

    @Test fun officialZeroDateRetainsUtf8FilenameSafetyAndBounds() {
        for (dialect in FluxDialect.entries) {
            val frame = JSONObject(offer(dialect))
            val body = frame.getJSONObject("body").put("lastModified", 0L)
            for (name in listOf("a\\b.txt", "control\n.txt", "control\u0085.txt", "", "   ", ".", "..",
                                "dir/file.txt", "é".repeat(128), "\uD800")) {
                body.put("filename", name)
                assertNull(name, FluxIncomingFileParser.parse(frame.toString()))
            }
            val valid = "é".repeat(127) + "x" // 255 UTF-8 bytes, same as Link's fixture.
            body.put("filename", valid)
            assertEquals(FluxIncomingFile(valid, 9, 1739), FluxIncomingFileParser.parse(frame.toString()))
        }
    }

    @Test fun reverseTunnelOfficialOfferHasOnlyOneEndpoint() {
        val frame = JSONObject(offer(FluxDialect.FLUX))
        frame.put("payloadTransferInfo", JSONObject().put("tunnel", "0123456789abcdef01234567"))
        assertEquals(FluxIncomingFile("synthetic.txt", 9, tunnel = "0123456789abcdef01234567"), FluxIncomingFileParser.parse(frame.toString()))
        frame.getJSONObject("payloadTransferInfo").put("port", 1739)
        assertNull(FluxIncomingFileParser.parse(frame.toString()))
    }

    @Test fun fileOfferCannotDispatchFromUnpairedOrReplacedSession() {
        var offers = 0
        val frame = offer(FluxDialect.FLUX)
        FluxIncomingFileGate.deliver(frame, false, true) { offers++ }
        FluxIncomingFileGate.deliver(frame, true, false) { offers++ }
        assertEquals(0, offers)
        FluxIncomingFileGate.deliver(frame, true, true) { offers++ }
        assertEquals(1, offers)
    }

    @Test fun linkBoundedTextAndUrlOfficialBodiesNormalizeAndParseBothDialects() {
        for (dialect in FluxDialect.entries) {
            for ((key, value) in listOf("text" to "synthetic <text>\nline", "text" to "<".repeat(8 * 1024),
                                       "url" to "https://example.invalid/path?q=synthetic")) {
                val frame = FluxWire.packet(FluxWire.SHARE, JSONObject().put(key, value), dialect)
                val normalized = requireNotNull(FluxWire.incoming(frame.trim(), dialect)).toString()
                assertNotNull(FluxIncomingShareParser.parse(normalized))
            }
        }
    }

    @Test fun linkRejectedUrlsAreAlsoRejectedByAndroidParser() {
        for (url in listOf("file:///tmp/file", "https://user:pass@example.invalid", "https://example.invalid/#fragment",
                           "https://example.invalid:", "https://example.invalid:0", "https://example.invalid:08080",
                           "https://example.invalid/%ZZ", "https://exa_mple.invalid", "https://example.invalid/<bad>", "https://example.invalid/a b")) {
            val frame = FluxWire.packet(FluxWire.SHARE, JSONObject().put("url", url))
            assertNull(url, FluxIncomingShareParser.parse(frame.trim()))
        }
    }
}
