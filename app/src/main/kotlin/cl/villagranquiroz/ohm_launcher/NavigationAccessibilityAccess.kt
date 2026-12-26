package cl.villagranquiroz.ohm_launcher

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

/** Android owns authorization; a missing in-process instance is only a connection state. */
internal object NavigationAccessibilityAccess {
    data class State(val enabled: Boolean?, val connected: Boolean, val systemEnabled: Boolean? = null) {
        val needsPermission: Boolean get() = enabled == false && !connected
    }

    /** A selected service may be marked crashed while Android reports accessibility inactive. */
    fun systemEnabled(context: Context): Boolean? = runCatching {
        Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED) != 0
    }.getOrNull()

    fun selected(context: Context, service: Class<*>): Boolean? = runCatching {
        val expected = ComponentName(context, service)
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == expected }
    }.getOrNull()

    /**
     * Checks live binding both in-process and across isolated service processes (`:nav`).
     * Android's AccessibilityManager only reports currently bound (non-crashed) services.
     */
    fun isBound(context: Context, service: Class<*>, localConnected: Boolean): Boolean {
        if (localConnected) return true
        val expected = ComponentName(context, service)
        val manager = runCatching {
            context.getSystemService(AccessibilityManager::class.java)
        }.getOrNull() ?: return false
        return runCatching {
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { info ->
                    val id = info.id ?: return@any false
                    ComponentName.unflattenFromString(id) == expected
                }
        }.getOrDefault(false)
    }

    fun read(context: Context, playStore: Boolean): State {
        val systemEnabled = systemEnabled(context)
        val navigation = selected(context, OmarchyNavigationService::class.java)
        val nativeConnected = systemEnabled != false && navigation != false &&
            isBound(context, OmarchyNavigationService::class.java, OmarchyNavigationService.instance != null)
        if (playStore) return State(navigation, nativeConnected, systemEnabled)
        val gestures = selected(context, OhmGestureAccessibilityService::class.java)
        val enabled = when {
            navigation == true || gestures == true -> true
            navigation == null || gestures == null -> null
            else -> false
        }
        val gesturesConnected = systemEnabled != false && gestures != false &&
            isBound(context, OhmGestureAccessibilityService::class.java, OhmGestureAccessibilityService.instance != null)
        return State(enabled, nativeConnected || gesturesConnected, systemEnabled)
    }
}
