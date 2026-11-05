package cl.villagranquiroz.ohm_launcher

import android.app.Notification
import android.service.notification.StatusBarNotification

/** Local, current o3 notifications only. No notification bodies are persisted or sent to a PC. */
internal object O3JobNotifications {
    const val PACKAGE = "dev.avillagran.ot3android"
    const val ACTION_CHANGED = "cl.villagranquiroz.ohm_launcher.O3_JOBS_CHANGED"
    enum class Kind(val label: Int) {
        ATTENTION(R.string.omi_jobs_attention),
        FINISHED(R.string.omi_jobs_finished),
        ACTIVITY(R.string.omi_jobs_activity),
    }
    data class Job(val key: String, val kind: Kind, val title: String, val message: String,
                   val postedAt: Long, val expiresAt: Long?)
    @Volatile private var current: List<Job> = emptyList()

    @Synchronized
    fun snapshot(now: Long = System.currentTimeMillis()): List<Job> {
        current = current.filter { it.expiresAt == null || it.expiresAt > now }
        return current.toList()
    }

    @Synchronized
    fun replace(active: List<StatusBarNotification>, now: Long = System.currentTimeMillis()) {
        current = active.asSequence().filter { it.packageName == PACKAGE }
            .mapNotNull { notification -> runCatching { decode(notification, now) }.getOrNull() }
            .distinctBy { it.key }.sortedByDescending { it.postedAt }.take(50).toList()
    }

    private fun decode(notification: StatusBarNotification, now: Long): Job? {
        val n = notification.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        // These are o3's declared notification groups, never phases inferred from its text.
        val kind = when (n.group) {
            "ot3-attention" -> Kind.ATTENTION
            "ot3-finished" -> Kind.FINISHED
            else -> if (notification.tag == "ot3-activity") Kind.ACTIVITY else return null
        }
        val extras = n.extras ?: return null
        val expires = if (extras.containsKey("ot3.expiresAt")) {
            (extras.get("ot3.expiresAt") as? Long)?.takeIf { it > 0 } ?: return null
        } else null
        if (expires != null && expires <= now) return null
        fun text(key: String) = extras.getCharSequence(key)?.toString().orEmpty().take(500)
        return Job(notification.key, kind, text(Notification.EXTRA_TITLE).ifBlank { "o3" },
            text(Notification.EXTRA_TEXT), notification.postTime, expires)
    }
}
