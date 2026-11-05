package cl.villagranquiroz.ohm_launcher

/** Drives one remote surface from the exact authorized native control connection.
 * The session never reconnects, replays input, synthesizes output, or substitutes a
 * local shell. Receipts remain syscall acknowledgments; they are intentionally not
 * surfaced as settlement. Ending the session closes the view's input exactly once;
 * a normal close attempts one release, while source-closed and failed paths never do.
 */
internal class QuakeNativeControlSession(
    private val transport: QuakeNativeControlTransport,
    private val view: QuakeRemoteTerminalView,
    private val postToUi: (Runnable) -> Unit,
    private val onEnded: (EndReason) -> Unit = {}
) : AutoCloseable {
    enum class EndReason { RELEASED, SOURCE_CLOSED, TRANSPORT_FAILED }
    private val guard = Any()
    private var ended = false
    private var boundToView = false

    val isEnded: Boolean get() = synchronized(guard) { ended }

    /** Binds input and submits the authoritative first full frame; refusal ends the session. */
    fun begin(first: QuakeNativeTerminalRecord.Frame): Boolean {
        synchronized(guard) { if (ended) return false }
        var accepted = false
        postToUi(Runnable {
            if (isEnded) return@Runnable
            view.bindInput(transport)
            synchronized(guard) { if (!ended) boundToView = true }
            accepted = view.submitRemoteFrame(transport, first)
        })
        if (!accepted) { end(EndReason.TRANSPORT_FAILED, sendRelease = false); return false }
        return true
    }

    /** One bounded poll step on the caller's I/O thread; false means the session ended. */
    fun pollOnce(): Boolean {
        synchronized(guard) { if (ended) return false }
        val polled = try {
            transport.poll()
        } catch (_: Throwable) {
            end(EndReason.TRANSPORT_FAILED, sendRelease = false)
            return false
        }
        return when (polled) {
            QuakeNativePoll.Idle -> true
            is QuakeNativePoll.Record -> deliver(polled.raw)
        }
    }

    private fun deliver(raw: ByteArray): Boolean {
        val record = try {
            QuakeNativeTerminalCodec.decode(raw)
        } catch (_: Throwable) {
            end(EndReason.TRANSPORT_FAILED, sendRelease = false)
            return false
        }
        return when (record) {
            is QuakeNativeTerminalRecord.Frame -> {
                var accepted = false
                postToUi(Runnable { if (!isEnded) accepted = view.submitRemoteFrame(transport, record) })
                if (!accepted) { end(EndReason.TRANSPORT_FAILED, sendRelease = false); false } else true
            }
            is QuakeNativeTerminalRecord.Receipt -> true
            is QuakeNativeTerminalRecord.Closed -> { end(EndReason.SOURCE_CLOSED, sendRelease = false); false }
        }
    }

    /** Normal owner close: one release attempt, then socket close. Uncertain release stays fenced. */
    override fun close() { end(EndReason.RELEASED, sendRelease = true) }

    private fun end(reason: EndReason, sendRelease: Boolean) {
        synchronized(guard) { if (ended) return; ended = true }
        if (sendRelease) runCatching { transport.release() }
        postToUi(Runnable { view.closeInput() })
        // The bound view closes the channel exactly once; an unbound session owns that duty.
        if (!boundToView) runCatching { transport.close() }
        onEnded(reason)
    }
}
