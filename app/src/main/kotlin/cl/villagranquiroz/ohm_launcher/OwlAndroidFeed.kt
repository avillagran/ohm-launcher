package cl.villagranquiroz.ohm_launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import dev.omalauncher.widgets.lang.Value
import java.util.concurrent.ConcurrentHashMap

/** The thread every `android.*` source reads on: binder calls, receivers and callbacks stay off the main thread. */
internal object OwlAndroidWorker {
    val handler: Handler by lazy { Handler(HandlerThread("owl-android").apply { isDaemon = true; start() }.looper) }

    /** A receiver delivered on the worker; system broadcasts reach a not-exported receiver. */
    fun register(context: Context, filter: IntentFilter, onReceive: (Intent) -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onReceive(intent)
        }
        ContextCompat.registerReceiver(context, receiver, filter, null, handler, ContextCompat.RECEIVER_NOT_EXPORTED)
        return receiver
    }

    fun unregister(context: Context, receiver: BroadcastReceiver?) {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
    }
}

/**
 * One `android.*` source shared by every widget that reads it, as upstream shares its flows: it listens while it has
 * subscribers and stops with the last one. Everything here runs on [OwlAndroidWorker]; [compute] builds the value.
 */
internal abstract class OwlAndroidFeed(protected val context: Context) {
    protected val handler: Handler get() = OwlAndroidWorker.handler
    private val subscribers = LinkedHashSet<(Value) -> Unit>()
    private var last: Value? = null
    private val refreshTask = Runnable { refresh() }
    protected val active: Boolean get() = subscribers.isNotEmpty()

    fun subscribe(subscriber: (Value) -> Unit): () -> Unit {
        handler.post {
            val first = subscribers.isEmpty()
            subscribers += subscriber
            if (first) {
                runCatching { start() }
                refresh()
            } else {
                last?.let(subscriber)
            }
        }
        return {
            handler.post {
                if (subscribers.remove(subscriber) && subscribers.isEmpty()) {
                    handler.removeCallbacks(refreshTask)
                    runCatching { stop() }
                    last = null
                }
            }
        }
    }

    /** Recomputes now and tells subscribers when it changed. On the worker. */
    fun refresh() {
        if (subscribers.isEmpty()) return
        val value = runCatching { compute() }.getOrNull() ?: return
        if (value == last) return
        last = value
        subscribers.toList().forEach { runCatching { it(value) } }
    }

    /** Coalesces bursts (a broadcast per stream, an observer per setting) into one recompute after [delayMillis]. */
    fun requestRefresh(delayMillis: Long = 100) {
        handler.removeCallbacks(refreshTask)
        handler.postDelayed(refreshTask, delayMillis)
    }

    protected abstract fun compute(): Value
    protected open fun start() {}
    protected open fun stop() {}
}

/** App labels by package, looked up once each: media updates every second while playing. */
internal object OwlAndroidLabels {
    private val labels = ConcurrentHashMap<String, String>()

    fun of(context: Context, pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
    }

    fun forget() = labels.clear()

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
