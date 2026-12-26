package cl.villagranquiroz.ohm_launcher

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs

/**
 * Draws lightweight transparent edge overlays (TYPE_ACCESSIBILITY_OVERLAY) so
 * global navigation gestures (Back, Home, Recents) work reliably on devices
 * like Xiaomi MIUI/HyperOS that disable system gestures for third-party launchers.
 *
 * Uses only AccessibilityService.performGlobalAction (BACK / HOME / RECENTS);
 * requires no extra manifest permissions, no window content inspection, and no
 * gesture injection.
 */
internal class EdgeNavigationOverlayController(
    private val service: AccessibilityService,
    private val isEnabled: () -> Boolean,
) {
    private val overlayViews = mutableListOf<View>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recentsVisible = false

    fun syncForCurrentState() {
        if (!shouldShowOverlays()) {
            removeOverlays()
            recentsVisible = false
            return
        }
        if (!recentsVisible && overlayViews.isEmpty()) {
            recreateOverlays()
        }
    }

    fun recreateIfActive() {
        if (!shouldShowOverlays() || recentsVisible) {
            removeOverlays()
            return
        }
        recreateOverlays()
    }

    fun onWindowStateChanged(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString().orEmpty()
        // Ignore events emitted by our own transparent overlays.
        if (pkg == service.packageName && cls != "${service.packageName}.MainActivity") return
        if (!shouldShowOverlays()) {
            if (overlayViews.isNotEmpty()) removeOverlays()
            recentsVisible = false
            return
        }
        val inMiuiRecents = pkg == RECENTS_PACKAGE
        if (inMiuiRecents) {
            if (overlayViews.isNotEmpty()) {
                Log.d(TAG, "recents foreground ($pkg), temporarily hiding edge overlays")
                removeOverlays()
            }
            recentsVisible = true
        } else {
            if (recentsVisible || overlayViews.isEmpty()) {
                recentsVisible = false
                recreateOverlays()
            }
        }
    }

    fun removeOverlays() {
        if (overlayViews.isEmpty()) return
        val wm = runCatching {
            service.getSystemService(AccessibilityService.WINDOW_SERVICE) as? WindowManager
        }.getOrNull() ?: return
        overlayViews.forEach { view ->
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
        }
        overlayViews.clear()
    }

    private fun shouldShowOverlays(): Boolean = isEnabled() || systemNavigationMode() == 2

    private fun systemNavigationMode(): Int = runCatching {
        Settings.Secure.getInt(service.contentResolver, "navigation_mode", 0)
    }.getOrDefault(0)

    private fun displaySize(wm: WindowManager): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun recreateOverlays() {
        removeOverlays()
        val wm = runCatching {
            service.getSystemService(AccessibilityService.WINDOW_SERVICE) as? WindowManager
        }.getOrNull() ?: return

        val (screenW, screenH) = displaySize(wm)
        if (screenW <= 0 || screenH <= 0) return

        val density = service.resources.displayMetrics.density
        val systemGestures = systemNavigationMode() == 2
        val edgeX = (EDGE_X_DP * density).toInt().coerceAtLeast(16)
        val topMargin = (screenH * SIDE_TOP_FRACTION).toInt()
        val bottomReserve = ((if (systemGestures) 36f else 56f) * density).toInt()
        val sideHeight = (screenH - topMargin - bottomReserve).coerceAtLeast((120 * density).toInt())

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        val backThreshold = BACK_SWIPE_THRESHOLD_DP * density
        val verticalThreshold = SIDE_UP_THRESHOLD_DP * density

        // Left edge: swipe inward = Back, swipe up = Home.
        addEdgeOverlay(
            wm = wm,
            type = type,
            flags = flags,
            width = edgeX,
            height = sideHeight,
            gravity = Gravity.TOP or Gravity.START,
            yOffset = topMargin,
            onRelease = { dx, dy ->
                when {
                    dy > verticalThreshold && dy > abs(dx) -> performHome()
                    dx > backThreshold && abs(dx) > abs(dy) -> performBack()
                }
            },
        )

        // Right edge: swipe inward = Back, swipe up = Recents.
        addEdgeOverlay(
            wm = wm,
            type = type,
            flags = flags,
            width = edgeX,
            height = sideHeight,
            gravity = Gravity.TOP or Gravity.END,
            yOffset = topMargin,
            onRelease = { dx, dy ->
                when {
                    dy > verticalThreshold && dy > abs(dx) -> performRecents()
                    dx < -backThreshold && abs(dx) > abs(dy) -> performBack()
                }
            },
        )

        // Bottom bezel strip: quick swipe up = Home, swipe up and hold = Recents.
        // In 3-button mode (HyperOS forced nav_mode=0), keep it slim and centered at the
        // very bottom bezel so swiping up feels like native Android gestures while leaving
        // corner/upper button areas reachable.
        val bottomWidth = if (systemGestures) screenW else (screenW * 0.64f).toInt()
        val bottomHeight = ((if (systemGestures) 34f else 20f) * density).toInt().coerceAtLeast(16)
        addBottomOverlay(
            wm = wm,
            type = type,
            flags = flags,
            width = bottomWidth,
            height = bottomHeight,
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        )
    }

    private fun addBottomOverlay(
        wm: WindowManager,
        type: Int,
        flags: Int,
        width: Int,
        height: Int,
        gravity: Int,
    ) {
        var startY = 0f
        var lastY = 0f
        var lastMoveTime = 0L
        var triggered = false
        val density = service.resources.displayMetrics.density
        val homeThreshold = HOME_THRESHOLD_DP * density
        val recentsThreshold = RECENTS_THRESHOLD_DP * density
        val stillSlop = 4f * density
        var holdRunnable: Runnable? = null

        val view = View(service).apply {
            setBackgroundColor(0x00000000)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startY = event.rawY
                        lastY = event.rawY
                        lastMoveTime = System.currentTimeMillis()
                        triggered = false
                        holdRunnable?.let(mainHandler::removeCallbacks)
                        holdRunnable = object : Runnable {
                            override fun run() {
                                if (triggered) return
                                val dy = startY - lastY
                                if (dy <= recentsThreshold) return
                                val stillFor = System.currentTimeMillis() - lastMoveTime
                                if (stillFor >= STILL_DURATION_MS) {
                                    triggered = true
                                    performRecents()
                                } else {
                                    mainHandler.postDelayed(this, 70)
                                }
                            }
                        }.also { mainHandler.postDelayed(it, RECENTS_HOLD_DURATION_MS) }
                        return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(event.rawY - lastY) > stillSlop) {
                            lastY = event.rawY
                            lastMoveTime = System.currentTimeMillis()
                        }
                    }
                    MotionEvent.ACTION_UP -> {
                        holdRunnable?.let(mainHandler::removeCallbacks)
                        if (!triggered) {
                            val dy = startY - event.rawY
                            if (dy > homeThreshold) performHome()
                        }
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        holdRunnable?.let(mainHandler::removeCallbacks)
                    }
                }
                true
            }
        }

        val params = WindowManager.LayoutParams(
            width,
            height,
            type,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.gravity = gravity
            x = 0
            y = 0
        }

        runCatching {
            wm.addView(view, params)
            overlayViews.add(view)
        }.onFailure { Log.w(TAG, "addBottomOverlay failed", it) }
    }

    private fun addEdgeOverlay(
        wm: WindowManager,
        type: Int,
        flags: Int,
        width: Int,
        height: Int,
        gravity: Int,
        yOffset: Int,
        onRelease: (dx: Float, dy: Float) -> Unit,
    ) {
        var startX = 0f
        var startY = 0f

        val view = View(service).apply {
            setBackgroundColor(0x00000000)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = event.rawX
                        startY = event.rawY
                        return@setOnTouchListener true
                    }
                    MotionEvent.ACTION_UP -> {
                        onRelease(event.rawX - startX, startY - event.rawY)
                    }
                    else -> Unit
                }
                true
            }
        }

        val params = WindowManager.LayoutParams(
            width,
            height,
            type,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.gravity = gravity
            x = 0
            y = yOffset
        }

        runCatching {
            wm.addView(view, params)
            overlayViews.add(view)
        }.onFailure { Log.w(TAG, "addEdgeOverlay failed", it) }
    }

    private fun performBack() {
        runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
    }

    private fun performHome() {
        runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
    }

    private fun performRecents() {
        runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }
    }

    companion object {
        private const val TAG = "OhmEdgeNav"
        private const val EDGE_X_DP = 20f
        private const val SIDE_TOP_FRACTION = 0.22f
        private const val BACK_SWIPE_THRESHOLD_DP = 28f
        private const val SIDE_UP_THRESHOLD_DP = 48f
        private const val HOME_THRESHOLD_DP = 24f
        private const val RECENTS_THRESHOLD_DP = 44f
        private const val RECENTS_HOLD_DURATION_MS = 200L
        private const val STILL_DURATION_MS = 90L
        private const val RECENTS_PACKAGE = "com.miui.home"
    }
}
