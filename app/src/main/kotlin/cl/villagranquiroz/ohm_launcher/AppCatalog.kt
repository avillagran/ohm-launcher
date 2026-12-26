package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.collection.LruCache

data class InstalledApp(
    val label: String,
    val packageName: String,
    val activityName: String,
)

/** Bounded cache keyed by `package/activity` that can drop every activity of one package. */
internal class PackageIconCache<V : Any>(maxSize: Int) {
    private val entries = LruCache<String, V>(maxSize)
    private var evictions = 0L

    /** Take this before loading a value and hand it to [put]. */
    @Synchronized
    fun loadToken(): Long = evictions

    @Synchronized
    fun get(key: String): V? = entries.get(key)

    /** Ignored when something was evicted since [token]: the value may belong to the old package. */
    @Synchronized
    fun put(key: String, value: V, token: Long) {
        if (token == evictions) entries.put(key, value)
    }

    @Synchronized
    fun evictPackage(packageName: String) {
        evictions++
        entries.snapshot().keys.filter { it.startsWith("$packageName/") }.forEach { entries.remove(it) }
    }

    @Synchronized
    fun clear() = entries.evictAll()
}

object AppCatalog {
    internal const val ICON_CACHE_SIZE = 256
    private val iconCache = PackageIconCache<Drawable.ConstantState>(ICON_CACHE_SIZE)

    fun query(context: Context): List<InstalledApp> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = if (android.os.Build.VERSION.SDK_INT >= 33) {
            PackageManager.ResolveInfoFlags.of(0)
        } else {
            @Suppress("DEPRECATION")
            0
        }
        val resolved = if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.packageManager.queryIntentActivities(intent, flags as PackageManager.ResolveInfoFlags)
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(intent, flags as Int)
        }
        return normalize(
            resolved.map {
                InstalledApp(
                    label = it.loadLabel(context.packageManager).toString(),
                    packageName = it.activityInfo.packageName,
                    activityName = it.activityInfo.name,
                )
            }.filterNot { it.packageName == context.packageName },
        )
    }

    fun normalize(apps: List<InstalledApp>): List<InstalledApp> =
        apps.distinctBy { "${it.packageName}/${it.activityName}" }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })

    fun launch(context: Context, app: InstalledApp): Boolean {
        val explicit = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app.packageName, app.activityName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (runCatching { context.startActivity(explicit) }.isSuccess) return true
        val fallback = runCatching {
            context.packageManager.getLaunchIntentForPackage(app.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }.getOrNull()
        if (fallback != null && runCatching { context.startActivity(fallback) }.isSuccess) return true
        android.util.Log.w("OhmAppCatalog", "Unable to launch ${app.packageName}/${app.activityName}")
        return false
    }

    fun clearIconCache() {
        iconCache.clear()
    }

    /** Drops the cached icons of an installed, updated or removed package. */
    fun evictPackage(packageName: String) {
        iconCache.evictPackage(packageName)
    }

    fun cachedIcon(context: Context, app: InstalledApp): Drawable? {
        AppNerdIconPolicy.glyphFor(app.packageName)?.let { return AppNerdIconDrawable(context, it) }
        val key = "${app.packageName}/${app.activityName}"
        return iconCache.get(key)?.newDrawable(context.resources)
    }

    fun icon(context: Context, app: InstalledApp): Drawable? {
        cachedIcon(context, app)?.let { return it }
        val key = "${app.packageName}/${app.activityName}"
        val token = iconCache.loadToken()
        val icon = runCatching {
            context.packageManager.getActivityIcon(ComponentName(app.packageName, app.activityName))
        }.recoverCatching {
            context.packageManager.getApplicationIcon(app.packageName)
        }.getOrNull()
        icon?.constantState?.let { iconCache.put(key, it, token) }
        return icon
    }
}
