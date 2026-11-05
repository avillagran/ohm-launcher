package cl.villagranquiroz.ohm_launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent

/** Play-safe navigation bridge: a direct user press can only open Recents. */
class OmarchyNavigationService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        logState("connected")
        announceStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        logState("unbind")
        releaseInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        logState("destroy")
        releaseInstance()
        super.onDestroy()
    }

    private fun releaseInstance() {
        if (instance !== this) return
        instance = null
        announceStateChanged()
    }

    fun openRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    private fun logState(event: String) {
        Log.i("OhmNavigation", "$event selected=${NavigationAccessibilityAccess.selected(this, javaClass)} " +
            "systemEnabled=${NavigationAccessibilityAccess.systemEnabled(this)} owner=${instance === this}")
    }

    private fun announceStateChanged() {
        sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
    }

    companion object {
        const val ACTION_STATE_CHANGED = "cl.villagranquiroz.ohm_launcher.OMARCHY_NAVIGATION_STATE_CHANGED"

        @Volatile
        var instance: OmarchyNavigationService? = null
            private set
    }
}
