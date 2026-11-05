package cl.villagranquiroz.ohm_launcher

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Owns a bounded transport until both its I/O worker and asynchronous close finish. */
internal class LinkQrManagedConnection<T : AutoCloseable> private constructor(val resource: T) : AutoCloseable {
    private val stateGuard = Any()
    private val closeFinished = CountDownLatch(1)
    private var closeRequested = false
    private var ioStarted = false
    private var ioFinished = true
    private var closeReturned = false
    private var permitReleased = false

    fun isCloseRequested(): Boolean = synchronized(stateGuard) { closeRequested }

    fun completeIfOpen(action: () -> Boolean): Boolean = synchronized(stateGuard) {
        !closeRequested && action()
    }

    fun beginIo(): Boolean = synchronized(stateGuard) {
        if (closeRequested || ioStarted) false else {
            ioStarted = true
            ioFinished = false
            true
        }
    }

    fun finishIo() {
        synchronized(stateGuard) {
            if (ioStarted && !ioFinished) {
                ioFinished = true
                releasePermitIfFinished()
            }
        }
    }

    override fun close() {
        val dispatch = synchronized(stateGuard) {
            if (closeRequested) false else {
                closeRequested = true
                true
            }
        }
        if (dispatch) LinkQrLifecycleDispatcher.close(resource) {
            synchronized(stateGuard) {
                closeReturned = true
                releasePermitIfFinished()
            }
            closeFinished.countDown()
        }
    }

    fun closeAfter(delayMillis: Long): ScheduledFuture<*> =
        LinkQrLifecycleDispatcher.schedule(delayMillis) { close() }

    fun awaitClosed(timeout: Long, unit: TimeUnit): Boolean = closeFinished.await(timeout, unit)

    private fun releasePermitIfFinished() {
        if (closeReturned && ioFinished && !permitReleased) {
            permitReleased = true
            LinkQrLifecycleDispatcher.release()
        }
    }

    companion object {
        fun <T : AutoCloseable> tryAcquire(factory: () -> T): LinkQrManagedConnection<T>? {
            if (!LinkQrLifecycleDispatcher.tryAcquire()) return null
            return try {
                LinkQrManagedConnection(factory())
            } catch (error: Throwable) {
                LinkQrLifecycleDispatcher.release()
                throw error
            }
        }
    }
}

/**
 * Fixed-size executors and bounded admission prevent unbounded cleanup or I/O workers.
 * Interrupts and socket close are cancellation requests, not proof that a native/JVM
 * socket call stopped. An admitted slot and its request bytes remain owned until both
 * the actual I/O worker and close call return; permanently stuck calls therefore retain
 * bounded resources and eventually make new operations fail closed at admission.
 */
internal object LinkQrLifecycleDispatcher {
    const val MAX_ACTIVE_OPERATIONS = 8
    private val permits = Semaphore(MAX_ACTIVE_OPERATIONS)
    private val closeWorkers = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_ACTIVE_OPERATIONS),
        daemonFactory("link-qr-close"), ThreadPoolExecutor.AbortPolicy()
    )
    private val ioWorkers = ThreadPoolExecutor(
        MAX_ACTIVE_OPERATIONS, MAX_ACTIVE_OPERATIONS, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(MAX_ACTIVE_OPERATIONS), daemonFactory("link-qr-io"), ThreadPoolExecutor.AbortPolicy()
    )
    private val deadlineScheduler = ScheduledThreadPoolExecutor(1, daemonFactory("link-qr-deadline")).apply {
        removeOnCancelPolicy = true
        executeExistingDelayedTasksAfterShutdownPolicy = false
    }

    internal fun tryAcquire(): Boolean = permits.tryAcquire()
    internal fun release() { permits.release() }
    internal fun executeIo(task: Runnable): Boolean = try {
        ioWorkers.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    internal fun close(resource: AutoCloseable, finished: () -> Unit) {
        try {
            closeWorkers.execute {
                try { resource.close() } catch (_: Exception) { } finally { finished() }
            }
        } catch (rejected: RejectedExecutionException) {
            // With one permit per live/closing connection, workers + queue cover every admitted close.
            throw IllegalStateException("Link cleanup admission invariant violated", rejected)
        }
    }

    internal fun schedule(delayMillis: Long, action: () -> Unit): ScheduledFuture<*> {
        require(delayMillis >= 0)
        return scheduleNanos(TimeUnit.MILLISECONDS.toNanos(delayMillis), action)
    }

    internal fun scheduleNanos(delayNanos: Long, action: () -> Unit): ScheduledFuture<*> {
        require(delayNanos >= 0)
        return deadlineScheduler.schedule(action, delayNanos, TimeUnit.NANOSECONDS)
    }

    private fun daemonFactory(prefix: String): ThreadFactory {
        val sequence = java.util.concurrent.atomic.AtomicInteger()
        return ThreadFactory { task -> Thread(task, "$prefix-${sequence.incrementAndGet()}").apply { isDaemon = true } }
    }
}

/** Bounded worker for blocking durable cleanup such as local peer deletion. */
internal object LinkQrBlockingIo {
    private const val MAX_PENDING = 8
    private val permits = Semaphore(MAX_PENDING)
    private val workers = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_PENDING - 2),
        ThreadFactory { task -> Thread(task, "link-qr-storage-cleanup").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    fun submit(action: () -> Unit): Boolean {
        if (!permits.tryAcquire()) return false
        return try {
            workers.execute { try { action() } finally { permits.release() } }
            true
        } catch (_: RejectedExecutionException) {
            permits.release()
            false
        }
    }
}

internal data class LinkQrForgetHandle(val deletion: CompletableFuture<Boolean>)
