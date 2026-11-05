package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import com.termux.terminal.TerminalEmulator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigInteger
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuakeNativeTerminalCodecTest {
    @Test fun actualOwnedRustCliCorpusDecodesAndPaintsThroughTheRealTerminalEmulator() {
        val bytes = javaClass.getResourceAsStream("/herdr/native-cli-owner-bound.jsonl")!!.use { it.readBytes() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("102a3e8e07dce3c2e3ffe9048e0735cbc46bec284cee0a27635c8e5de93cdd7d", hash)
        val records = mutableListOf<QuakeNativeTerminalRecord>()
        var start = 0
        for (index in bytes.indices) if (bytes[index] == '\n'.code.toByte()) {
            val raw = bytes.copyOfRange(start, index + 1)
            val record = QuakeNativeTerminalCodec.decode(raw)
            if (record is QuakeNativeTerminalRecord.Frame) {
                assertEquals(MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }, record.wireSha256)
            }
            records += record
            start = index + 1
        }
        assertEquals("Captured native records must retain their exact newline", bytes.size, start)
        val first = records.first() as QuakeNativeTerminalRecord.Frame
        assertTrue(first.full)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            view.layout(0, 0, 800, 600)
            for (frame in records.filterIsInstance<QuakeNativeTerminalRecord.Frame>()) {
                assertEquals(80, frame.columns)
                assertEquals(24, frame.rows)
                view.appendRemoteOutput(frame.bytes)
            }
            view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(800, 600, android.graphics.Bitmap.Config.ARGB_8888)))
            val receipts = records.filterIsInstance<QuakeNativeTerminalRecord.Receipt>()
            assertEquals(listOf(BigInteger.ONE, BigInteger.TWO), receipts.map { it.sequence })
            assertTrue(receipts.all { it.status == "pty_written" })
            assertEquals("quarantined", (records.last() as QuakeNativeTerminalRecord.Closed).status)
        } finally { activity.finish() }
    }

    @Test fun nativeSyscallReceiptAndQuarantinedCloseRemainDistinctFromApplicationSettlement() {
        val receipt = QuakeNativeTerminalCodec.decode("""{"type":"terminal.receipt","status":"pty_written","sequence":"9007199254740993"}""".toByteArray())
        assertEquals("pty_written", receipt.javaClass.getDeclaredMethod("getStatus").invoke(receipt))
        assertEquals(BigInteger("9007199254740993"), receipt.javaClass.getDeclaredMethod("getSequence").invoke(receipt))
        val closed = QuakeNativeTerminalCodec.decode("""{"type":"terminal.closed","status":"quarantined"}""".toByteArray())
        assertEquals("quarantined", closed.javaClass.getDeclaredMethod("getStatus").invoke(closed))
        assertNotEquals(receipt.javaClass, closed.javaClass)
    }

    @Test fun framesRejectDuplicateFieldsUnsafeGeometryNoncanonicalBase64AndNonUnsignedSequences() {
        val valid = """{"type":"terminal.frame","seq":1,"encoding":"ansi","width":80,"height":24,"full":true,"bytes":"QQ=="}"""
        val invalid = listOf(
            valid.replace("\"seq\":1", "\"seq\":1,\"seq\":2"),
            valid.replace("\"seq\":1", "\"seq\":1.0"),
            valid.replace("\"seq\":1", "\"seq\":18446744073709551616"),
            valid.replace("\"seq\":1", "\"seq\":-1"),
            valid.replace("\"seq\":1", "\"seq\":0"),
            valid.replace("\"width\":80", "\"width\":501"),
            valid.replace("\"height\":24", "\"height\":1"),
            valid.replace("QQ==", "QR=="),
            valid.replace("QQ==", "QQ"),
            valid.replace("\"full\":true", "\"full\":\"true\""),
            valid.replace("\"ansi\"", "\"qml\""),
            valid.dropLast(1) + ",\"owner\":\"inferred\"}"
        )
        for (line in invalid) {
            assertTrue("Malformed frame accepted", runCatching { QuakeNativeTerminalCodec.decode(line.toByteArray()) }.isFailure)
        }
    }

    @Test fun nativeCliFramePreservesUnsignedSequenceAndFeedsTheRealEmulator() {
        // Synthetic record uses the exact fields of protected_session.rs::flush_frames.
        val type = runCatching {
            Class.forName("cl.villagranquiroz.ohm_launcher.QuakeNativeTerminalCodec")
        }.getOrNull()
        assertNotNull("Native stdout records need a strict Android codec", type)
        val instance = type!!.getDeclaredField("INSTANCE").get(null)
        val line = """{"type":"terminal.frame","seq":18446744073709551615,"encoding":"ansi","width":80,"height":24,"full":true,"bytes":"RXhhY3QgT21p"}""".toByteArray()
        val frame = type.getDeclaredMethod("decode", ByteArray::class.java).invoke(instance, line)
        assertEquals(BigInteger("18446744073709551615"), frame.javaClass.getDeclaredMethod("getSequence").invoke(frame))
        val bytes = frame.javaClass.getDeclaredMethod("getBytes").invoke(frame) as ByteArray
        assertArrayEquals("Exact Omi".toByteArray(), bytes)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            view.appendRemoteOutput(bytes)
            val emulator: TerminalEmulator = view.emulator
            assertTrue(emulator.getSelectedText(0, 0, 79, 0).contains("Exact Omi"))
        } finally { activity.finish() }
    }
}
