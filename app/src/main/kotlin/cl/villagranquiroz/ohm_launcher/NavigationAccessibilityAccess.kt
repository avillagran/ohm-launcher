package cl.villagranquiroz.ohm_launcher

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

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

    fun read(context: Context, playStore: Boolean): State {
        val systemEnabled = systemEnabled(context)
        val navigation = selected(context, OmarchyNavigationService::class.java)
        val nativeConnected = systemEnabled != false && navigation != false && OmarchyNavigationService.instance != null
        if (playStore) return State(navigation, nativeConnected, systemEnabled)
        val gestures = selected(context, OhmGestureAccessibilityService::class.java)
        val enabled = when {
            navigation == true || gestures == true -> true
            navigation == null || gestures == null -> null
            else -> false
        }
        return State(enabled, nativeConnected ||
            (systemEnabled != false && gestures != false && OhmGestureAccessibilityService.instance != null), systemEnabled)
    }
}
