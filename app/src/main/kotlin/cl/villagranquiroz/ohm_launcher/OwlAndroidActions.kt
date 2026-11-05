package cl.villagranquiroz.ohm_launcher

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/** settings(...) and notify(...), as Omalauncher's runtime/SystemPanels.kt and WidgetServices.notify do them (MIT). */
internal object OwlAndroidActions {
    /** Keyed by owl's SETTINGS_PAGES: Android's panel (a sheet over home) where it has one, else its settings screen. */
    val PAGES: Map<String, List<String>> = mapOf(
        "internet" to listOf(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIRELESS_SETTINGS),
        "wifi" to listOf(Settings.Panel.ACTION_WIFI, Settings.ACTION_WIFI_SETTINGS),
        "bluetooth" to listOf(Settings.ACTION_BLUETOOTH_SETTINGS),
        "airplane" to listOf(Settings.ACTION_AIRPLANE_MODE_SETTINGS),
        "data" to listOf(Settings.ACTION_DATA_USAGE_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS),
        "location" to listOf(Settings.ACTION_LOCATION_SOURCE_SETTINGS),
        "cast" to listOf(Settings.ACTION_CAST_SETTINGS),
        "nfc" to listOf(Settings.Panel.ACTION_NFC, Settings.ACTION_NFC_SETTINGS),
        "volume" to listOf(Settings.Panel.ACTION_VOLUME, Settings.ACTION_SOUND_SETTINGS),
        "output" to listOf(Settings.ACTION_BLUETOOTH_SETTINGS),
        "sound" to listOf(Settings.ACTION_SOUND_SETTINGS),
        "dnd" to listOf("android.settings.ZEN_MODE_SETTINGS", Settings.ACTION_SOUND_SETTINGS),
        "display" to listOf(Settings.ACTION_DISPLAY_SETTINGS),
        "dark" to listOf("android.settings.DARK_THEME_SETTINGS", Settings.ACTION_DISPLAY_SETTINGS),
        "battery" to listOf(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        "notifications" to listOf("android.settings.NOTIFICATION_SETTINGS", Settings.ACTION_SETTINGS),
    )

    private const val SYSTEM_UI = "com.android.systemui"

    /** settings(page): the first screen the phone has; "output" opens System UI's output switcher where it exists. False for an unknown page. */
    fun settings(context: Context, page: String): Boolean {
        val actions = PAGES[page] ?: return false
        if (page == "output" && outputSwitcher(context)) return true
        for (action in actions) {
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: RuntimeException) {
                continue
            }
        }
        return true
    }

    /** System UI's media output sheet (not public API, so only where System UI says it has it). */
    private fun outputSwitcher(context: Context): Boolean {
        val playing = OwlMediaFeed.playingPackage(context)
        val intent = (if (playing != null) Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG").putExtra("package_name", playing)
        else Intent("com.android.systemui.action.LAUNCH_SYSTEM_MEDIA_OUTPUT_DIALOG")).setPackage(SYSTEM_UI)
        @Suppress("DEPRECATION")
        if (runCatching { context.packageManager.queryBroadcastReceivers(intent, 0) }.getOrNull().isNullOrEmpty()) return false
        return runCatching { context.sendBroadcast(intent) }.isSuccess
    }

    private const val CHANNEL = "owl_widgets"
    private var nextId = 41_000

    /**
     * notify(title, text): a notification that opens Ohm. Needs POST_NOTIFICATIONS granted (Android 13+) and the app's
     * notifications on; Play builds don't declare the permission, so there it quietly does nothing. A null title skips it.
     */
    fun notify(context: Context, title: String?, text: String?): Boolean {
        if (title.isNullOrBlank()) return true
        if (Build.VERSION.SDK_INT >= 33 && !OwlAndroidLabels.granted(context, Manifest.permission.POST_NOTIFICATIONS)) return true
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        if (!nm.areNotificationsEnabled()) return true
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "OWL widgets", NotificationManager.IMPORTANCE_DEFAULT))
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title.take(200))
            .setContentText(text?.take(1000))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(synchronized(this) { nextId++ }, notification) }
        return true
    }
}
