package cl.villagranquiroz.ohm_launcher

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

/**
 * Isolated navigation bridge (runs in `:nav` so launcher UI restarts/kills never
 * crash or disconnect AccessibilityService). Supports Recents button presses and
 * opt-in edge navigation gestures (Back / Home / Recents) for devices such as
 * Xiaomi HyperOS that disable system gestures on third-party launchers.
 */
class OmarchyNavigationService : AccessibilityService() {
    private var overlays: EdgeNavigationOverlayController? = null
    private var receiversRegistered = false

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PERFORM_RECENTS -> openRecents()
                ACTION_GESTURE_CONFIG_CHANGED -> {
                    val enabled = intent.getBooleanExtra(EXTRA_GESTURES_ENABLED, false)
                    saveGesturesEnabled(enabled)
                    overlays?.recreateIfActive()
                }
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_CONFIGURATION_CHANGED -> overlays?.recreateIfActive()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlays = EdgeNavigationOverlayController(this, ::gesturesEnabled)
        registerReceivers()
        overlays?.syncForCurrentState()
        logState("connected")
        announceStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        overlays?.onWindowStateChanged(event)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        logState("unbind")
        teardown()
        releaseInstance()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        logState("destroy")
        teardown()
        releaseInstance()
        super.onDestroy()
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        receiversRegistered = true
        runCatching {
            ContextCompat.registerReceiver(
                this,
                commandReceiver,
                IntentFilter().apply {
                    addAction(ACTION_PERFORM_RECENTS)
                    addAction(ACTION_GESTURE_CONFIG_CHANGED)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_CONFIGURATION_CHANGED)
                },
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }

    private fun teardown() {
        overlays?.removeOverlays()
        overlays = null
        if (!receiversRegistered) return
        receiversRegistered = false
        runCatching { unregisterReceiver(commandReceiver) }
        runCatching { unregisterReceiver(screenReceiver) }
    }

    private fun releaseInstance() {
        if (instance !== this) return
        instance = null
        announceStateChanged()
    }

    private fun gesturesEnabled(): Boolean = runCatching {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(KEY_GESTURES_ENABLED, false)
    }.getOrDefault(false)

    private fun saveGesturesEnabled(enabled: Boolean) {
        runCatching {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_GESTURES_ENABLED, enabled)
                .apply()
        }
    }

    fun openRecents(): Boolean = runCatching {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
    }.getOrDefault(false)

    private fun logState(event: String) {
        Log.i(
            "OhmNavigation",
            "$event selected=${NavigationAccessibilityAccess.selected(this, javaClass)} " +
                "systemEnabled=${NavigationAccessibilityAccess.systemEnabled(this)} " +
                "gestures=${gesturesEnabled()} owner=${instance === this}",
        )
    }

    private fun announceStateChanged() {
        runCatching { sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName)) }
    }

    companion object {
        const val ACTION_STATE_CHANGED = "cl.villagranquiroz.ohm_launcher.OMARCHY_NAVIGATION_STATE_CHANGED"
        const val ACTION_PERFORM_RECENTS = "cl.villagranquiroz.ohm_launcher.OMARCHY_NAVIGATION_PERFORM_RECENTS"
        const val ACTION_GESTURE_CONFIG_CHANGED = "cl.villagranquiroz.ohm_launcher.OMARCHY_NAVIGATION_GESTURE_CONFIG"
        const val EXTRA_GESTURES_ENABLED = "gestures_enabled"
        private const val PREFS_NAME = "ohm_nav_service_prefs"
        private const val KEY_GESTURES_ENABLED = "gestures_enabled"

        @Volatile
        var instance: OmarchyNavigationService? = null
            private set

        fun requestRecents(context: Context): Boolean {
            instance?.let { return it.openRecents() }
            if (!NavigationAccessibilityAccess.isBound(context, OmarchyNavigationService::class.java, false)) {
                return false
            }
            return runCatching {
                context.sendBroadcast(Intent(ACTION_PERFORM_RECENTS).setPackage(context.packageName))
                true
            }.getOrDefault(false)
        }

        fun syncGestureNavigation(context: Context, enabled: Boolean) {
            runCatching {
                context.sendBroadcast(
                    Intent(ACTION_GESTURE_CONFIG_CHANGED)
                        .setPackage(context.packageName)
                        .putExtra(EXTRA_GESTURES_ENABLED, enabled),
                )
            }
        }
    }
}
