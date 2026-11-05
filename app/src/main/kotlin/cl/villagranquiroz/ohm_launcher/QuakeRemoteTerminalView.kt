package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Build
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.graphics.withSave
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.KeyHandler
import com.termux.view.TerminalRenderer
import java.math.BigInteger
import java.util.ArrayDeque

/** The transport, not this view, corroborates peer/owner/epoch and confirms each input.
 * Readiness includes the current authoritative viewport. A true send return means
 * channel admission only, never application settlement. Implementations must recheck
 * authority at their actual write boundary and never reconnect or replay input.
 */
internal interface QuakeRemoteInputChannel {
    val isInputReady: Boolean
    fun sendInput(bytes: ByteArray): Boolean
    /** Confirms drawing, not human consent; transport checks exact source/peer/frame. */
    fun confirmRenderedFrame(sequence: BigInteger, wireSha256: String): Boolean = false
    fun close()
}

/**
 * Process-free remote surface using Termux v0.118.3's public emulator/renderer.
 * Termux authors own these Apache-2.0 libraries; see README acknowledgements.
 * This surface grants no authority and does not connect, create a PTY or start a shell.
 */
internal class QuakeRemoteTerminalView(context: Context) : View(context) {
    private var inputChannel: QuakeRemoteInputChannel? = null
    private var inputGeneration = 0L
    private var frameDrawn = false
    private var lastReceivedFrame: BigInteger? = null
    private var pendingFrame: QuakeNativeTerminalRecord.Frame? = null
    private val deferredFrames = ArrayDeque<QuakeNativeTerminalRecord.Frame>()
    private var deferredBytes = 0
    private val renderer = TerminalRenderer((14 * resources.displayMetrics.scaledDensity).toInt(), Typeface.MONOSPACE)
    private val terminalOutput = object : TerminalOutput() {
        // Remote ANSI must never trigger clipboard access or implicit network input.
        override fun write(data: ByteArray, offset: Int, count: Int) = Unit
        override fun titleChanged(oldTitle: String?, newTitle: String?) = Unit
        override fun onCopyTextToClipboard(text: String?) = Unit
        override fun onPasteTextFromClipboard() = Unit
        override fun onBell() = Unit
        override fun onColorsChanged() = invalidate()
    }
    private val client = object : TerminalSessionClient {
        override fun onTextChanged(session: TerminalSession?) = invalidate()
        override fun onTitleChanged(session: TerminalSession?) = Unit
        override fun onSessionFinished(session: TerminalSession?) = Unit
        override fun onCopyTextToClipboard(session: TerminalSession?, text: String?) = Unit
        override fun onPasteTextFromClipboard(session: TerminalSession?) = Unit
        override fun onBell(session: TerminalSession?) = Unit
        override fun onColorsChanged(session: TerminalSession?) = invalidate()
        override fun onTerminalCursorStateChange(state: Boolean) = invalidate()
        override fun getTerminalCursorStyle(): Int? = null
        // Do not persist remote terminal content or parser diagnostics.
        override fun logError(tag: String?, message: String?) = Unit
        override fun logWarn(tag: String?, message: String?) = Unit
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, error: Exception?) = Unit
        override fun logStackTrace(tag: String?, error: Exception?) = Unit
    }
    var emulator = createEmulator()
        private set

    private fun createEmulator() = TerminalEmulator(terminalOutput, 80, 24, 0, 0, 2000, client)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(OmarchyUiTheme.color("background", 0xff1a1b26.toInt()))
    }

    /** Called only with validated output from the bound remote connection, on the UI thread. */
    fun appendRemoteOutput(bytes: ByteArray) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Remote output requires the UI thread" }
        check(inputChannel == null) { "Bound streams require exact framed output" }
        require(bytes.size in 1..LinkQrProtocol.MAX_FRAME_BYTES) { "Invalid remote output size" }
        emulator.append(bytes, bytes.size)
        invalidate()
    }

    /** Accept output only from the current immutable channel; no frame implies authority. */
    fun submitRemoteFrame(channel: QuakeRemoteInputChannel, frame: QuakeNativeTerminalRecord.Frame): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Remote output requires the UI thread" }
        if (inputChannel !== channel) return false
        val previous = lastReceivedFrame
        if (frame.sequence.signum() <= 0 || frame.sequence.bitLength() > 64 ||
            previous != null && frame.sequence <= previous || frame.columns !in 2..500 || frame.rows !in 2..200 ||
            frame.bytes.size > 131_072 || !frame.wireSha256.matches(Regex("[0-9a-f]{64}")) ||
            previous == null && !frame.full || previous != null &&
                (frame.columns != emulator.mColumns || frame.rows != emulator.mRows)) {
            closeInput()
            return false
        }
        val owned = frame.copy(bytes = frame.bytes.copyOf())
        lastReceivedFrame = frame.sequence
        if (pendingFrame != null) {
            if (deferredFrames.size >= 16 || deferredBytes + owned.bytes.size > 1_048_576) {
                closeInput()
                return false
            }
            deferredFrames.addLast(owned)
            deferredBytes += owned.bytes.size
        } else {
            if (previous == null) {
                emulator.resize(owned.columns, owned.rows, 0, 0)
                pendingFrame = owned
            }
            emulator.append(owned.bytes, owned.bytes.size)
            invalidate()
        }
        return true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    /** Bind only the separately authorized transport for the exact Omi selection. */
    fun bindInput(channel: QuakeRemoteInputChannel?) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Remote input requires the UI thread" }
        if (inputChannel === channel) return
        closeInput()
        inputChannel = channel
    }

    fun closeInput() {
        inputGeneration++
        val previous = inputChannel
        inputChannel = null
        frameDrawn = false
        lastReceivedFrame = null
        pendingFrame = null
        deferredFrames.clear()
        deferredBytes = 0
        emulator = createEmulator()
        invalidate()
        previous?.close()
    }

    private fun emitInput(bytes: ByteArray, generation: Long): Boolean {
        if (generation != inputGeneration || !frameDrawn || !isAttachedToWindow || !isShown ||
            windowVisibility != VISIBLE || bytes.isEmpty() || bytes.size > 4096) return false
        val channel = inputChannel ?: return false
        return try {
            if (!channel.isInputReady) false
            else channel.sendInput(bytes).also { if (!it) closeInput() }
        } catch (_: Exception) {
            closeInput()
            false
        }
    }

    private fun terminalKey(keyCode: Int, event: KeyEvent): ByteArray? {
        var modifiers = 0
        if (event.isCtrlPressed) modifiers = modifiers or KeyHandler.KEYMOD_CTRL
        if (event.isAltPressed) modifiers = modifiers or KeyHandler.KEYMOD_ALT
        if (event.isShiftPressed) modifiers = modifiers or KeyHandler.KEYMOD_SHIFT
        KeyHandler.getCode(keyCode, modifiers, emulator.isCursorKeysApplicationMode,
            emulator.isKeypadApplicationMode)?.let { return it.toByteArray(Charsets.UTF_8) }
        var codePoint = event.getUnicodeChar(event.metaState and KeyEvent.META_CTRL_MASK.inv() and KeyEvent.META_ALT_MASK.inv())
        if (codePoint == 0 || codePoint !in 1..0x10ffff || codePoint in 0xd800..0xdfff) return null
        if (event.isCtrlPressed) {
            codePoint = when (codePoint) {
                in 'a'.code..'z'.code -> codePoint - 'a'.code + 1
                in '@'.code..'_'.code -> codePoint and 31
                ' '.code -> 0
                '?'.code -> 127
                else -> return null
            }
        }
        val encoded = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
        return if (event.isAltPressed) byteArrayOf(27) + encoded else encoded
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val bytes = terminalKey(keyCode, event) ?: return super.onKeyDown(keyCode, event)
        return emitInput(bytes, inputGeneration)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        if (Build.VERSION.SDK_INT >= 26) {
            outAttrs.imeOptions = outAttrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val generation = inputGeneration
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val value = text?.toString() ?: return false
                if (!LinkQrUnicode.isWellFormed(value)) return false
                return emitInput(value.toByteArray(Charsets.UTF_8), generation)
            }
            // Never let BaseInputConnection dispatch uncommitted text as synthetic keys.
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = false
            override fun finishComposingText(): Boolean = false
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action != KeyEvent.ACTION_DOWN) return false
                val bytes = terminalKey(event.keyCode, event) ?: return false
                return emitInput(bytes, generation)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Do not reuse phone paint readiness for a new geometry before correlated resize exists.
        if (inputChannel != null && lastReceivedFrame != null && oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) closeInput()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && inputChannel != null) closeInput()
    }

    override fun onDetachedFromWindow() {
        closeInput()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val generation = inputGeneration
        val channel = inputChannel
        val frame = pendingFrame
        canvas.withSave {
            canvas.clipRect(0, 0, width, height)
            renderer.render(emulator, canvas, 0, -1, -1, -1, -1)
        }
        if (channel != null && frame != null && generation == inputGeneration && inputChannel === channel &&
            pendingFrame === frame && isAttachedToWindow && isShown && windowVisibility == VISIBLE && width > 0 && height > 0 &&
            emulator.mColumns * renderer.fontWidth <= width && emulator.mRows * renderer.fontLineSpacing <= height) {
            val confirmed = runCatching { channel.confirmRenderedFrame(frame.sequence, frame.wireSha256) }.getOrDefault(false)
            if (generation != inputGeneration || inputChannel !== channel || pendingFrame !== frame) return
            if (!confirmed) {
                closeInput()
                return
            }
            pendingFrame = null
            frameDrawn = true
            while (deferredFrames.isNotEmpty()) {
                val next = deferredFrames.removeFirst()
                emulator.append(next.bytes, next.bytes.size)
            }
            deferredBytes = 0
            invalidate()
        }
    }
}
