package cl.villagranquiroz.ohm_launcher

import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Keeps [NotificationBadgeStore] in sync with the status bar notification set
 * so app icons in favorites, edge boxes and search results can render their
 * pending-count badges. Requires the user to grant "Notification access".
 */
class OhmNotificationListenerService : NotificationListenerService() {
    companion object {
        @Volatile var instance: OhmNotificationListenerService? = null
            private set
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        publish()
    }

    override fun onListenerDisconnected() {
        releaseInstance()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        releaseInstance()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        publish()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        publish()
    }

    private fun publish() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        O3JobNotifications.replace(active.toList())
        sendBroadcast(Intent(O3JobNotifications.ACTION_CHANGED).setPackage(packageName))
        // Play's listener is exclusively the local o3 job feature, not broad app badges or mirroring.
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) return
        val counts = HashMap<String, Int>()
        for (sbn in active) {
            if (sbn.packageName == packageName) continue
            counts[sbn.packageName] = (counts[sbn.packageName] ?: 0) + 1
        }
        NotificationBadgeStore.updateAll(counts)
    }

    private fun releaseInstance() {
        if (instance !== this) return
        instance = null
        O3JobNotifications.replace(emptyList())
        sendBroadcast(Intent(O3JobNotifications.ACTION_CHANGED).setPackage(packageName))
    }
}
