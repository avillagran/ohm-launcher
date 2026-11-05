package cl.villagranquiroz.ohm_launcher

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import dev.omalauncher.widgets.lang.Value

/**
 * Ohm's launchable apps for `android.apps` and `android.drawer` (Omalauncher's shapes, WidgetServices.kt, MIT), read
 * from the package manager on the worker and again as packages come and go; plus open/androidApp/appAction for the
 * keys they hand out.
 */
internal object OwlAndroidApps {
    @Volatile private var cached: Pair<Long, List<OwlAndroidValues.AppInfo>>? = null

    /** The launcher activities in Ohm's own profile, sorted by label; cached for [maxAgeMillis]. */
    fun list(context: Context, maxAgeMillis: Long = 60_000): List<OwlAndroidValues.AppInfo> {
        val now = SystemClock.elapsedRealtime()
        cached?.takeIf { now - it.first < maxAgeMillis }?.let { return it.second }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = runCatching { pm.queryIntentActivities(intent, 0) }.getOrNull().orEmpty()
        val apps = resolved.asSequence()
            .filter { it.activityInfo.packageName != context.packageName }
            .map {
                val info = it.activityInfo
                OwlAndroidValues.AppInfo(
                    label = it.loadLabel(pm).toString(),
                    packageName = info.packageName,
                    activity = info.name,
                    system = info.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                )
            }
            .distinctBy { it.key }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
            .toList()
        cached = now to apps
        return apps
    }

    fun count(context: Context): Int = list(context, 5 * 60_000).size

    fun invalidate() {
        cached = null
        OwlAndroidLabels.forget()
    }

    private fun installed(context: Context, key: String): OwlAndroidValues.AppInfo? {
        val (pkg, cls) = OwlAndroidValues.componentOf(key) ?: return null
        return list(context, 5 * 60_000).firstOrNull { it.packageName == pkg && it.activity == cls }
    }

    /** open(key) / androidApp(key) for an `android.apps` or `android.drawer` key; false for anything else (the core's turn). */
    fun open(context: Context, key: String, fromTrigger: Boolean): Boolean {
        val (pkg, cls) = OwlAndroidValues.componentOf(key) ?: return false
        if (fromTrigger) return true
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(pkg, cls))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
        // The activity went away (an update renamed it): the package's own launch screen.
        context.packageManager.getLaunchIntentForPackage(pkg)?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        return true
    }

    /** appAction("info", key): the app's info screen, where it can also be uninstalled. */
    fun appAction(context: Context, word: String, key: String, fromTrigger: Boolean): Boolean {
        if (fromTrigger) return true
        val app = installed(context, key) ?: return true
        if (word !in OwlAndroidValues.appActions(app)) return true
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        return true
    }

    /** android.apps (a list) or android.drawer (the drawer object), sharing the app list and its package receiver. */
    class Feed(context: Context, private val drawer: Boolean) : OwlAndroidFeed(context) {
        private var receiver: BroadcastReceiver? = null

        override fun start() {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            receiver = OwlAndroidWorker.register(context, filter) {
                invalidate()
                requestRefresh(1000)
            }
        }

        override fun stop() {
            OwlAndroidWorker.unregister(context, receiver)
            receiver = null
        }

        override fun compute(): Value {
            val apps = list(context)
            return if (drawer) OwlAndroidValues.drawer(apps) else OwlAndroidValues.apps(apps)
        }
    }
}
