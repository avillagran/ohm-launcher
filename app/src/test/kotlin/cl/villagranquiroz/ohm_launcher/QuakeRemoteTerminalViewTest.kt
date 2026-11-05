package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.termux.terminal.TerminalEmulator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuakeRemoteTerminalViewTest {
    private class FixtureChannel : QuakeRemoteInputChannel {
        var ready = true
        var accept = true
        var closed = false
        val rendered = mutableListOf<Pair<java.math.BigInteger, String>>()
        val sent = mutableListOf<ByteArray>()
        override val isInputReady get() = ready && !closed
        override fun sendInput(bytes: ByteArray): Boolean {
            if (!isInputReady) return false
            sent += bytes.copyOf()
            return accept
        }
        override fun close() { closed = true }
        override fun confirmRenderedFrame(sequence: java.math.BigInteger, wireSha256: String): Boolean {
            rendered += sequence to wireSha256
            return ready && !closed
        }
    }

    private fun frame(sequence: Int = 1, full: Boolean = true): QuakeNativeTerminalRecord.Frame =
        QuakeNativeTerminalCodec.decode("""{"type":"terminal.frame","seq":$sequence,"encoding":"ansi","width":80,"height":24,"full":$full,"bytes":"G1syShtbSA=="}
""".toByteArray()) as QuakeNativeTerminalRecord.Frame

    private fun showWindow(view: QuakeRemoteTerminalView) {
        // SDK 36's generic Activity fixture needs the real app-visibility callback.
        val activity = view.context as Activity
        val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
        ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
    }

    private fun paint(view: QuakeRemoteTerminalView, channel: QuakeRemoteInputChannel) {
        showWindow(view)
        view.layout(0, 0, 800, 600)
        assertTrue(view.submitRemoteFrame(channel, frame()))
        assertTrue("Capture requires an attached visible surface: attached=${view.isAttachedToWindow}, shown=${view.isShown}, window=${view.windowVisibility}",
            view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE)
        view.draw(Canvas(Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)))
    }

    @Test fun channelReadinessAloneCannotSendBeforeTheCurrentFrameIsDrawn() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val channel = FixtureChannel()
            view.bindInput(channel)
            assertFalse("Receiving authority is not proof of a rendered viewport",
                view.onCreateInputConnection(EditorInfo()).commitText("too early", 1))
            assertTrue(channel.sent.isEmpty())
        } finally { activity.finish() }
    }

    @Test fun clippedCanvasCannotConfirmTheRemoteViewport() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            showWindow(view)
            view.layout(0, 0, 1, 1)
            val channel = FixtureChannel()
            view.bindInput(channel)
            assertTrue(view.submitRemoteFrame(channel, frame()))
            view.draw(Canvas(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
            assertTrue("Clipped output is not viewport readiness", channel.rendered.isEmpty())
            assertFalse(view.onCreateInputConnection(EditorInfo()).commitText("hidden", 1))
        } finally { activity.finish() }
    }

    @Test fun firstFullFrameIsConfirmedOnlyAfterDrawingAndLaterQueuedFramesCannotReplaceIt() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            showWindow(view)
            view.layout(0, 0, 800, 600)
            val channel = FixtureChannel()
            view.bindInput(channel)
            val first = frame()
            assertTrue(view.submitRemoteFrame(channel, first))
            assertTrue(view.submitRemoteFrame(channel, frame(2, false)))
            assertTrue(channel.rendered.isEmpty())
            assertFalse(view.onCreateInputConnection(EditorInfo()).commitText("not yet", 1))
            view.draw(Canvas(Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)))
            assertEquals(listOf(first.sequence to first.wireSha256), channel.rendered)
            assertTrue(view.onCreateInputConnection(EditorInfo()).commitText("now", 1))
            view.draw(Canvas(Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)))
            assertEquals(1, channel.rendered.size)
        } finally { activity.finish() }
    }

    @Test fun staleOutputCannotRetargetAndDeniedConfirmationNeverEnablesInput() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            showWindow(view)
            view.layout(0, 0, 800, 600)
            val first = FixtureChannel()
            view.bindInput(first)
            val current = FixtureChannel().apply { ready = false }
            view.bindInput(current)
            assertFalse(view.submitRemoteFrame(first, frame()))
            assertTrue(view.submitRemoteFrame(current, frame()))
            view.draw(Canvas(Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)))
            assertTrue(current.closed)
            assertFalse(view.onCreateInputConnection(EditorInfo()).commitText("denied", 1))
            assertTrue(current.sent.isEmpty())
        } finally { activity.finish() }
    }

    @Test fun missingFullFrameAndPendingOutputOverflowFenceTheChannel() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val delta = FixtureChannel()
            view.bindInput(delta)
            assertFalse(view.submitRemoteFrame(delta, frame(full = false)))
            assertTrue(delta.closed)
            val overflow = FixtureChannel()
            view.bindInput(overflow)
            assertTrue(view.submitRemoteFrame(overflow, frame()))
            for (sequence in 2..17) assertTrue(view.submitRemoteFrame(overflow, frame(sequence, false)))
            assertFalse(view.submitRemoteFrame(overflow, frame(18, false)))
            assertTrue(overflow.closed)
            assertFalse(view.onCreateInputConnection(EditorInfo()).commitText("overflow", 1))
        } finally { activity.finish() }
    }

    @Test fun hiddenWindowInvalidatesAnAlreadyConfirmedFrameAndOldIme() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val channel = FixtureChannel()
            view.bindInput(channel)
            paint(view, channel)
            val ime = view.onCreateInputConnection(EditorInfo())
            val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", ClassParameter.from(Boolean::class.javaPrimitiveType, false))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(32))
            assertFalse(ime.commitText("hidden window", 1))
            assertTrue(channel.sent.isEmpty())
            assertTrue(channel.closed)
        } finally { activity.finish() }
    }

    @Test fun changedSurfaceSizeCannotReuseThePreviousViewportConfirmation() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val channel = FixtureChannel()
            view.bindInput(channel)
            paint(view, channel)
            val oldIme = view.onCreateInputConnection(EditorInfo())
            view.layout(0, 0, 1, 1)
            assertFalse(oldIme.commitText("old geometry", 1))
            assertTrue(channel.sent.isEmpty())
            assertTrue("Resize remains fenced until a correlated implementation exists", channel.closed)
        } finally { activity.finish() }
    }

    @Test fun hardwareArrowAndControlKeysUseTerminalEncoding() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val channel = FixtureChannel()
            view.bindInput(channel)
            paint(view, channel)
            assertTrue(view.onKeyDown(KeyEvent.KEYCODE_DPAD_UP, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
            assertArrayEquals("\u001b[A".toByteArray(), channel.sent.single())
            val control = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON)
            assertTrue(view.onKeyDown(KeyEvent.KEYCODE_C, control))
            assertArrayEquals(byteArrayOf(3), channel.sent.last())
        } finally { activity.finish() }
    }

    @Test fun oldImeCannotRetargetAfterChannelReplacement() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val first = FixtureChannel()
            view.bindInput(first)
            val oldIme = view.onCreateInputConnection(EditorInfo())
            val second = FixtureChannel()
            view.bindInput(second)
            assertTrue(first.closed)
            assertFalse(oldIme.commitText("stale", 1))
            assertTrue(second.sent.isEmpty())
            paint(view, second)
            assertTrue(view.onCreateInputConnection(EditorInfo()).commitText("current", 1))
            second.ready = false
            assertFalse(view.onCreateInputConnection(EditorInfo()).commitText("revoked", 1))
            assertEquals(1, second.sent.size)
        } finally { activity.finish() }
    }

    @Test fun uncertainSendClosesWithoutReplay() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val view = QuakeRemoteTerminalView(activity)
            activity.setContentView(view)
            val channel = FixtureChannel().apply { accept = false }
            view.bindInput(channel)
            paint(view, channel)
            val ime = view.onCreateInputConnection(EditorInfo())
            assertFalse(ime.commitText("uncertain", 1))
            assertTrue(channel.closed)
            assertFalse(ime.commitText("uncertain", 1))
            assertEquals(1, channel.sent.size)
        } finally { activity.finish() }
    }

    @Test fun committedUnicodeGoesOnlyToTheBoundChannelAndNeverEchoesLocally() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val channelType = runCatching {
                Class.forName("cl.villagranquiroz.ohm_launcher.QuakeRemoteInputChannel")
            }.getOrNull()
            assertNotNull("IME must delegate to a separately admitted remote channel", channelType)
            val sent = mutableListOf<ByteArray>()
            val channel = Proxy.newProxyInstance(channelType!!.classLoader, arrayOf(channelType)) { _, method, args ->
                when (method.name) {
                    "isInputReady" -> true
                    "sendInput" -> { sent += (args!![0] as ByteArray).copyOf(); true }
                    "close" -> null
                    "confirmRenderedFrame" -> true
                    else -> error("Unexpected channel call: ${method.name}")
                }
            }
            val type = Class.forName("cl.villagranquiroz.ohm_launcher.QuakeRemoteTerminalView")
            val view = type.getDeclaredConstructor(Context::class.java).newInstance(activity) as View
            activity.setContentView(view)
            type.getDeclaredMethod("bindInput", channelType).invoke(view, channel)
            paint(view as QuakeRemoteTerminalView, channel as QuakeRemoteInputChannel)
            val ime = view.onCreateInputConnection(EditorInfo())!!
            assertTrue(ime.commitText("real Ω input", 1))
            assertEquals(1, sent.size)
            assertArrayEquals("real Ω input".toByteArray(Charsets.UTF_8), sent.single())
            val emulator = type.getDeclaredMethod("getEmulator").invoke(view) as TerminalEmulator
            assertFalse(emulator.getSelectedText(0, 0, emulator.mColumns - 1, 0).contains("real Ω input"))
        } finally { activity.finish() }
    }

    @Test fun remoteImeExistsButCannotWriteWithoutAnAdmittedChannel() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val type = Class.forName("cl.villagranquiroz.ohm_launcher.QuakeRemoteTerminalView")
            val view = type.getDeclaredConstructor(Context::class.java).newInstance(activity) as View
            activity.setContentView(view)
            val ime = view.onCreateInputConnection(EditorInfo())
            assertNotNull("A real remote terminal needs an InputConnection", ime)
            assertFalse("No remote write is authorized by rendering alone", ime!!.commitText("not sent", 1))
        } finally { activity.finish() }
    }

    @Test fun remoteAnsiUsesTheRealEmulatorAndCanvasWithoutCreatingATerminalSession() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        try {
            val type = runCatching {
                Class.forName("cl.villagranquiroz.ohm_launcher.QuakeRemoteTerminalView")
            }.getOrNull()
            assertNotNull("A process-free remote terminal renderer is required", type)
            val view = type!!.getDeclaredConstructor(Context::class.java).newInstance(activity) as View
            activity.setContentView(view)
            view.layout(0, 0, 800, 600)
            val bytes = "\u001b[2J\u001b[H\u001b[31mExact remote Ω\u001b[0m".toByteArray(Charsets.UTF_8)
            type.getDeclaredMethod("appendRemoteOutput", ByteArray::class.java).invoke(view, bytes)
            val emulator = type.getDeclaredMethod("getEmulator").invoke(view) as TerminalEmulator
            assertTrue(emulator.getSelectedText(0, 0, emulator.mColumns - 1, 0).contains("Exact remote Ω"))
            assertFalse(emulator.getSelectedText(0, 0, emulator.mColumns - 1, 0).contains("[31m"))
            val bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertTrue("Remote surface has an IME path, not an EditText or local process", view.onCheckIsTextEditor())
            assertFalse(type.declaredFields.any { it.type.name == "com.termux.terminal.TerminalSession" })
        } finally { activity.finish() }
    }
}
