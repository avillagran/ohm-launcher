package cl.villagranquiroz.ohm_launcher

/** Owns the bounded poll loop of one interactive native session. The loop never
 * reconnects or replays; any session end stops the thread, and close joins the
 * worker before releasing so no late record can touch a closed view. */
internal class QuakeNativeControlRunner(
    private val session: QuakeNativeControlSession,
    pollMillis: Long = 25,
    spawn: (Runnable) -> Thread = { Thread(it, "quake-native-control").apply { isDaemon = true } }
) : AutoCloseable {
    @Volatile private var running = true
    private val thread = spawn(Runnable { loop() })
    private val interval = pollMillis

    init {
        require(pollMillis in 1..1_000) { "Invalid native poll interval" }
        thread.start()
    }

    private fun loop() {
        while (running && !session.isEnded) {
            if (!session.pollOnce()) return
            try {
                Thread.sleep(interval)
            } catch (_: InterruptedException) {
                if (!running) return
            }
        }
    }

    override fun close() {
        running = false
        thread.interrupt()
        if (Thread.currentThread() !== thread) thread.join(1_000)
        session.close()
    }
}
