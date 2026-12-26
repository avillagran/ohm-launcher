package cl.villagranquiroz.ohm_launcher

import android.content.ClipData
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.animation.ObjectAnimator
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.DragEvent
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import cl.villagranquiroz.ohm_launcher.qml.QmlViewRenderer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

class NativeLauncherView(context: Context) : FrameLayout(context) {
    private data class WidgetDrag(val widgetIndex: Int)
    private data class EdgeBoxDrag(val id: String, val source: View)
    private data class EdgeItemDrag(val boxId: String, val itemKey: String, val source: View)
    private data class EdgeItemViewTag(val itemIndex: Int)
    private data class EdgeBoxViewTag(val id: String)
    private data class OmiLogicalInputs(
        val visible: Boolean,
        val badgeStyle: String,
        val position: ControlPosition,
    )

    var onQuakeRequested: (() -> Unit)? = null
    var onQuakeCloseRequested: (() -> Unit)? = null
    var appWidgetHostController: AndroidAppWidgetHostController? = null
    private val desktopLayer = FrameLayout(context)
    private val wallpaper = ImageView(context)
    private var videoWallpaper: VideoView? = null
    private var loadedWallpaperKey: String? = null
    private var wallpaperDecodeGeneration = 0
    private val wallpaperDecoder = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ohm-wallpaper-decode").apply { isDaemon = true }
    }
    private val ttfx = NativeTtfxView(context)
    private val ttfxMini = TtfxMiniControlsView(context)
    private val content = WidgetGridLayout(context)
    private val favorites = LinearLayout(context)
    private val favoritesScroll = HorizontalScrollView(context)
    private val edgeLayer = FrameLayout(context)
    private val commandContainer = FrameLayout(context)
    private val commandBar = LinearLayout(context)
    private val commandInput = EditText(context)
    private val commandMenu = ImageView(context)
    private val commandApps = LinearLayout(context)
    private val commandAppsIcon = TextView(context)
    private val commandAppsLabel = TextView(context)
    private val commandToggle = TextView(context)
    private val commandToggleSlot = Space(context)
    private val commandFavApps = TextView(context)
    private val commandSpacer = Space(context)
    private val commandRecents = TextView(context)
    private var lastNavigationBottomInset: Int? = null
    private var animateNextNavigationInset = false
    private var edgeModeAnimationGeneration = 0
    private var edgeModeAnimationRunning = false
    var onOmarchyBarModeChanged: ((Boolean) -> Unit)? = null
    var onCompactNavigationRequested: ((String) -> Unit)? = null
    private val commandResults = LinearLayout(context)
    private val drawer = FrameLayout(context)
    private val drawerApps = RecyclerView(context)
    private val drawerSearch = EditText(context)
    private val drawerPickerActions = LinearLayout(context)
    private val drawerPickerConfirm = TextView(context)
    private val drawerPickerCancel = TextView(context)
    private val title = TextView(context)
    private val clockHandler = Handler(Looper.getMainLooper())
    private var config = LauncherConfig.parse(ConfigStorage.DEFAULT_CONFIG)
    private var settings = LauncherSettings.parse("{}")
    private var omiLogicalInputs = OmiLogicalInputs(settings.omiVisible, settings.omiBadgeStyle, settings.omiPos)
    private var omarchyTheme: OmarchyThemePalette? = null
    private var themeTransitionTarget: OmarchyThemePalette? = null
    private var pendingThemeSettings: LauncherSettings? = null
    private var themeTransitionGeneration = 0
    private var apps: List<InstalledApp> = emptyList()
    private var appSearchIndex = AppSearchIndex(emptyList())
    private var appsBySearchKey: Map<String, InstalledApp> = emptyMap()
    private var plugins: Map<String, Plugin> = emptyMap()
    private var pluginsSignature: String = ""
    private var pluginsVersion = 0
    private var appsVersion = 0
    private var notificationsVersion = 0
    private var kalmeInstalled = false
    private var kalmeSummary: KalmeSummary? = null
    private var kalmeVersion = 0
    private var runtimeWidgets: List<org.json.JSONObject> = emptyList()
    private var runtimeWidgetsSignature: List<String> = emptyList()
    private var omarchyNotifications: List<OmarchyNotification> = emptyList()
    private var lastDesktopWidgetSignature: String? = null
    private val clockViews = mutableListOf<Pair<TextView, String>>()
    private val clockFormatters = HashMap<String, SimpleDateFormat>()
    private var favoriteKeys: List<String> = emptyList()
    private var desktopIndex = 0
    private var drawerVisible = false
    private var edgeBoxAppSelection: EdgeBoxAppSelection? = null
    private var edgeBoxPickerApps: List<InstalledApp> = emptyList()
    private var onEdgeBoxAppsConfirmed: ((List<InstalledApp>) -> Unit)? = null
    private var quakeVisible = false
    private var widgetEditing = false
    private var commandCollapsed = false
    private var drawerDragStartX = 0f
    private var drawerDragStartY = 0f
    private var drawerDragging = false
    private var drawerGestureConsumed = false
    private var edgeBoxDragging = false
    private var launcherBarDragKind: LauncherBarKind? = null
    private var launcherBarDragState: LauncherBarDragState? = null
    private var launcherBarDragView: View? = null
    private var launcherBarGhost: View? = null
    private var launcherBarDownRawX = 0f
    private var launcherBarDownRawY = 0f
    private val edgeBoxExpandedOverrides = mutableMapOf<String, Boolean>()
    private val edgeDropIndicators = mutableMapOf<EdgePosition, View>()
    private val edgeGroups = mutableMapOf<EdgePosition, View>()
    private var trashDropTarget: TextView? = null
    private var dragGlowAccent: Int = 0xFF66E0FF.toInt()
    private var dragSourceEdge: EdgePosition? = null
    private var orbitalMenu: OrbitalActionMenu? = null
    private var omarchyMenu: OmarchyMenuOverlay? = null
    /** Rebuilds the application entries of the open [omarchyMenu]; null for menus without apps. */
    private var omarchyMenuApps: (() -> List<OmarchyMenuEntry>)? = null
    private var weatherPicker: OmarchyMenuOverlay? = null
    private var weatherMap: WeatherMapOverlay? = null
    private var clockMap: ClockMapOverlay? = null
    private val weatherController: WeatherWidgetController by lazy { WeatherWidgetController(context) }
    private val weatherMapController: WeatherMapController by lazy { WeatherMapController(context) }
    private val clockMapController: ClockMapController by lazy { ClockMapController(context) }
    private var weatherMapRequestGeneration = 0
    private var themeSelector: OmarchyThemeSelectorOverlay? = null
    private var pluginExplorer: OwlPluginExplorerOverlay? = null
    private var widgetEditBanner: LinearLayout? = null
    private var edgeBoxSettingsMenuId: String? = null

    private val favoritesWriter = Executors.newSingleThreadExecutor()
    private val appAdapter = AppAdapter(
        context = context,
        onClick = {
            if (!drawerGestureConsumed) {
                AppCatalog.launch(context, it)
                showDrawer(false)
            }
        },
        onLongClick = ::showAppMenu,
    )
    private val edgeBoxPickerAdapter = EdgeBoxAppPickerAdapter(context, ::updatePickerConfirmState)
    private val clockTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || windowVisibility != VISIBLE || clockViews.isEmpty()) return
            updateClocks()
            scheduleNextClockTick()
        }
    }

    /** True while any menu or map overlay is up; flings
     *  on their scrims still reach this view's detector, so actions behind an
     *  open overlay (e.g. the console) must be gated on this. */
    private fun overlayMenuOpen(): Boolean =
        omarchyMenu?.isOpen == true || weatherPicker?.isOpen == true ||
            weatherMap?.parent != null || clockMap?.parent != null || pluginExplorer != null

    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true

            override fun onFling(
                first: MotionEvent?,
                second: MotionEvent,
                velocityX: Float,
                velocityY: Float,
            ): Boolean {
                if (first == null) return false
                val dx = second.x - first.x
                val dy = second.y - first.y
                if (edgeBoxDragging) return true
                if (quakeVisible) {
                    val action = LauncherGesturePolicy.verticalAction(
                        quakeVisible = true,
                        drawerVisible = false,
                        deltaY = dy,
                        startedInLowerHalf = first.y > height * .45f,
                    )
                    if (action == LauncherVerticalAction.CLOSE_QUAKE) {
                        onQuakeCloseRequested?.invoke()
                        return true
                    }
                    return false
                }
                if (abs(dx) > abs(dy) && abs(dx) > 80f) {
                    if (dx > 0 && desktopIndex == 0) {
                        openLeftPage(dx, first)
                        return true
                    }
                    showDesktop(desktopIndex + if (dx < 0) 1 else -1)
                    return true
                }
                if (abs(dy) > abs(dx) && abs(dy) > 100f) {
                    return when (
                        LauncherGesturePolicy.verticalAction(
                            quakeVisible = quakeVisible,
                            drawerVisible = drawerVisible,
                            deltaY = dy,
                            startedInLowerHalf = first.y > height * .45f,
                        )
                    ) {
                        LauncherVerticalAction.OPEN_FAVORITE_APPS -> true.also {
                            showFavoriteAppsMenu(focusInput = false)
                        }
                        LauncherVerticalAction.CLOSE_DRAWER -> true.also { showDrawer(false) }
                        // A fling on the menu scrim passes through to this detector;
                        // never open the console while a menu overlay is up.
                        LauncherVerticalAction.OPEN_QUAKE ->
                            if (overlayMenuOpen()) true else true.also { onQuakeRequested?.invoke() }
                        LauncherVerticalAction.CLOSE_QUAKE, LauncherVerticalAction.NONE -> false
                    }
                }
                return false
            }
        },
    )
    private val backgroundGestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: MotionEvent): Boolean = true

            override fun onDoubleTap(event: MotionEvent): Boolean {
                when (BackgroundTapPolicy.onDoubleTap(widgetEditing)) {
                    BackgroundTapAction.NONE -> Unit
                    BackgroundTapAction.OPEN_OMARCHY_MENU ->
                        showOmarchyLauncherMenu(OmarchyMenuOpenTrigger.DOUBLE_TAP)
                    BackgroundTapAction.EXIT_EDIT_AND_OPEN_OMARCHY_MENU -> {
                        setWidgetEditing(false)
                        showOmarchyLauncherMenu(OmarchyMenuOpenTrigger.DOUBLE_TAP)
                    }
                }
                return true
            }

            override fun onLongPress(event: MotionEvent) {
                when (BackgroundTapPolicy.onLongPress(widgetEditing)) {
                    BackgroundTapAction.NONE -> Unit
                    BackgroundTapAction.OPEN_OMARCHY_MENU ->
                        showOmarchyLauncherMenu(OmarchyMenuOpenTrigger.LONG_PRESS)
                    BackgroundTapAction.EXIT_EDIT_AND_OPEN_OMARCHY_MENU -> {
                        setWidgetEditing(false)
                        showOmarchyLauncherMenu(OmarchyMenuOpenTrigger.LONG_PRESS)
                    }
                }
            }
        },
    )

    init {
        clipChildren = false
        clipToPadding = false
        addView(desktopLayer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        wallpaper.scaleType = ImageView.ScaleType.CENTER_CROP
        desktopLayer.addView(wallpaper, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        desktopLayer.addView(ttfx, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        content.setPadding(dp(18), dp(52), dp(18), dp(110))
        content.setOnDragListener { _, event -> handleWidgetDrag(event) }
        content.setOnTouchListener { _, event ->
            if (CommandBarFocusPolicy.shouldDismiss(commandInput.hasFocus(), event.actionMasked == MotionEvent.ACTION_DOWN)) {
                dismissCommandInput()
            }
            backgroundGestures.onTouchEvent(event)
        }
        desktopLayer.addView(content, LayoutParams(MATCH_PARENT, MATCH_PARENT))

        title.setTextColor(Color.WHITE)
        title.textSize = 12f
        title.gravity = Gravity.CENTER
        title.setPadding(dp(12), dp(8), dp(12), dp(8))
        val titleParams = LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        titleParams.topMargin = dp(32)
        desktopLayer.addView(title, titleParams)

        favorites.orientation = LinearLayout.HORIZONTAL
        favorites.gravity = Gravity.CENTER_VERTICAL
        edgeLayer.visibility = GONE
        edgeLayer.setOnDragListener { _, event -> handleEdgeBoxDrag(event) }
        desktopLayer.addView(edgeLayer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ttfxMini.apply {
            onPreview = { ttfx.submit(it) }
            onCommit = { (context as? MainActivity)?.saveDesktopTtfx(desktopIndex, it) }
        }
        desktopLayer.addView(
            ttfxMini,
            LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(10)
                bottomMargin = dp(94)
            },
        )
        buildCommandBar()
        commandResults.apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            elevation = dp(18).toFloat()
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        desktopLayer.addView(commandResults)
        desktopLayer.addView(commandContainer)

        buildDrawer()
        addView(drawer, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        drawer.visibility = GONE
        drawer.alpha = 0f

        setOnLongClickListener {
            showOmarchyLauncherMenu(OmarchyMenuOpenTrigger.LONG_PRESS)
            true
        }
        isLongClickable = true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val omi = omiWidget
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            omiTouchSequence = omi != null && pointInside(omi, event.rawX, event.rawY)
            leftPageTouchSequence = leftPage?.isOpen == true
        }
        val routeLauncherGestures = LauncherGestureGate.routeToDesktop(
            widgetEditing = widgetEditing,
            selectorVisible = themeSelector != null || pluginExplorer != null || leftPageTouchSequence,
            modalInputVisible = (0 until childCount).any { getChildAt(it) is FluxTouchpadView },
        )
        // Touches that start on Omi belong to the widget (drag or tap), never
        // to the desktop swipe/pager gestures.
        if (routeLauncherGestures && !omiTouchSequence) {
            if (!quakeVisible && (drawerVisible || edgeBoxAppSelection != null)) updateDrawerDrag(event)
            gestures.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL)
            omiTouchSequence = false
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP && orbitalMenu?.awaitsCloseRelease == true) {
            orbitalMenu?.revealCloseAtAnchor()
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            post { drawerGestureConsumed = false }
        }
        return handled
    }

    private fun updateLauncherBarDrag(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val candidate = when {
                    pointInside(commandContainer, event.rawX, event.rawY) -> LauncherBarKind.SEARCH to commandContainer
                    else -> null
                }
                launcherBarDragKind = candidate?.first
                launcherBarDragView = candidate?.second
                launcherBarDragState = candidate?.let { LauncherBarDragState() }
                launcherBarDownRawX = event.rawX
                launcherBarDownRawY = event.rawY
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val state = launcherBarDragState ?: return false
                val displacement = kotlin.math.hypot(
                    (event.rawX - launcherBarDownRawX).toDouble(),
                    (event.rawY - launcherBarDownRawY).toDouble(),
                ).toFloat()
                val wasDragging = edgeBoxDragging
                if (!state.update(displacement)) return false
                if (!wasDragging) {
                    edgeBoxDragging = true
                    dragGlowAccent = themeColor("accent", 0xFF66E0FF.toInt())
                    dragSourceEdge = null
                    launcherBarDragView?.animate()?.alpha(.35f)?.scaleX(.94f)?.scaleY(.94f)?.setDuration(90)?.start()
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
                showEdgeDropTargets(launcherBarDropTarget(event.rawX, event.rawY))
                updateLauncherBarGhost(launcherBarDropTarget(event.rawX, event.rawY))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val state = launcherBarDragState ?: return false
                val dragging = state.update(0f)
                if (dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                    val kind = launcherBarDragKind
                    val target = launcherBarDropTarget(event.rawX, event.rawY)
                    if (kind != null && target != null) (context as? MainActivity)?.moveLauncherBar(kind, target)
                }
                if (dragging) {
                    clearEdgeDropTargets()
                    removeLauncherBarGhost()
                    launcherBarDragView?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(120)?.start()
                    edgeBoxDragging = false
                    dragSourceEdge = null
                }
                launcherBarDragKind = null
                launcherBarDragState = null
                launcherBarDragView = null
                return dragging
            }
        }
        return launcherBarDragState?.update(0f) == true
    }

    private fun launcherBarDropTarget(rawX: Float, rawY: Float): EdgePosition? {
        val location = IntArray(2)
        edgeLayer.getLocationOnScreen(location)
        return EdgeDropTarget.target(
            edgeLayer.width,
            edgeLayer.height,
            rawX - location[0],
            rawY - location[1],
            dp(120).toFloat(),
        )
    }

    /** Fantasma que ocupa el borde destino como una caja mientras se arrastra una barra. */
    private fun updateLauncherBarGhost(target: EdgePosition?) {
        val kind = launcherBarDragKind
        if (target == null || kind == null) {
            removeLauncherBarGhost()
            return
        }
        val accent = themeColor("accent", 0xFF66E0FF.toInt())
        val ghost = launcherBarGhost ?: View(context).apply {
            elevation = dp(26).toFloat()
            alpha = 0f
            desktopLayer.addView(this, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            animate().alpha(1f).setDuration(120).start()
        }.also { launcherBarGhost = it }
        ghost.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(alphaColor(accent, 0x1F))
            cornerRadius = surfaceRadius(dp(settings.barRadius.toInt()).toFloat())
            setStroke(dp(2), alphaColor(accent, 0xCC))
        }
        val edge = LauncherEdge.entries.first { EdgePosition.parse(it.wireValue) == target }
        ghost.layoutParams = when (kind) {
            LauncherBarKind.FAVORITES -> {
                val vertical = settings.effectiveFavoritesBarMode in setOf(FavoritesBarMode.VERTICAL, FavoritesBarMode.LIST)
                LayoutParams(
                    if (vertical) dp(66) else WRAP_CONTENT,
                    if (vertical) WRAP_CONTENT else dp(66),
                    when (edge) {
                        LauncherEdge.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        LauncherEdge.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        LauncherEdge.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                        LauncherEdge.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
                    },
                ).apply {
                    val margin = dp(22)
                    setMargins(margin, margin, margin, margin)
                }
            }
            LauncherBarKind.SEARCH -> {
                val vertical = edge == LauncherEdge.LEFT || edge == LauncherEdge.RIGHT
                val targetEdge = EdgePosition.parse(edge.wireValue)
                val sharesEdge = config.edgeBoxes.any { it.visible && it.edge == targetEdge } ||
                    (settings.favoritesBarVisible && settings.favoritesBarPosition == edge)
                LayoutParams(
                    if (vertical) dp(190) else if (sharesEdge) (resources.displayMetrics.widthPixels * .48f).toInt() else MATCH_PARENT,
                    if (vertical) WRAP_CONTENT else dp(58),
                    when (edge) {
                        LauncherEdge.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                        LauncherEdge.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        LauncherEdge.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                        LauncherEdge.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
                    },
                ).apply { setMargins(dp(14), dp(64), dp(14), dp(28)) }
            }
        }
    }

    private fun removeLauncherBarGhost() {
        launcherBarGhost?.let { desktopLayer.removeView(it) }
        launcherBarGhost = null
    }

    private fun pointInside(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != VISIBLE || view.width <= 0 || view.height <= 0) return false
        val bounds = Rect()
        return view.getGlobalVisibleRect(bounds) && bounds.contains(rawX.toInt(), rawY.toInt())
    }

    private fun updateDrawerDrag(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drawerGestureConsumed = false
                drawerDragStartX = event.x
                drawerDragStartY = event.y
                drawerDragging = drawerVisible || event.y > height * .45f
            }
            MotionEvent.ACTION_MOVE -> {
                if (!drawerDragging) return
                val dx = event.x - drawerDragStartX
                val dy = event.y - drawerDragStartY
                if (abs(dy) <= abs(dx) + dp(12)) return
                if (!DrawerTapPolicy.mayLaunchApp(dy, ViewConfiguration.get(context).scaledTouchSlop.toFloat())) {
                    drawerGestureConsumed = true
                    drawerApps.stopScroll()
                }
                val openingDistance = if (drawerVisible) height - dy.coerceAtLeast(0f) else (-dy * 2.5f).coerceAtLeast(0f)
                if (openingDistance <= 0f) return
                if (drawer.visibility != VISIBLE) drawer.visibility = VISIBLE
                val progress = (openingDistance / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                drawer.translationY = height * (1f - progress)
                drawer.alpha = progress
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!drawerDragging) return
                val dy = event.y - drawerDragStartY
                val progress = if (drawerVisible) 1f - (dy / height.coerceAtLeast(1))
                    else (-dy * 2.5f / height.coerceAtLeast(1))
                showDrawer(progress > if (drawerVisible) .85f else .15f)
                drawerDragging = false
            }
        }
    }

    fun submitConfig(value: LauncherConfig, preserveFavorites: Boolean = false) {
        val resolvedFavorites = FavoriteConfigMergePolicy.resolve(value.favorites, favoriteKeys, preserveFavorites)
        config = value.copy(favorites = resolvedFavorites)
        favoriteKeys = resolvedFavorites
        desktopIndex = desktopIndex.coerceIn(0, value.desktops.lastIndex.coerceAtLeast(0))
        submitDrawerApps()
        renderFavorites()
        renderEdgeBoxes()
        renderDesktop()
        edgeBoxSettingsMenuId?.let { id -> post { refreshEdgeBoxSettingsMenu(id) } }
    }

    fun submitSettings(value: LauncherSettings, animateTheme: Boolean = true) {
        omiLogicalInputs = OmiLogicalInputs(value.omiVisible, value.omiBadgeStyle, value.omiPos)
        val previousTheme = omarchyTheme
        val nextTheme = OmarchyThemePalette.fromSettings(value.raw)
        if (OmarchyThemeTransitionPolicy.shouldQueueForActiveTransition(themeTransitionTarget, nextTheme)) {
            pendingThemeSettings = value
            return
        }
        if (animateTheme && OmarchyThemeTransitionPolicy.shouldAnimate(previousTheme, nextTheme, width, height)) {
            startThemeTransition(value, nextTheme)
            return
        }
        applySettingsNow(value, nextTheme)
    }

    private fun applySettingsNow(value: LauncherSettings, theme: OmarchyThemePalette?) {
        val barModeChanged = settings.omarchyBarMode != value.omarchyBarMode
        if (
            OmarchyBarAnimationPolicy.ignoreDuplicateSubmission(
                animationRunning = edgeModeAnimationRunning,
                modeChanged = barModeChanged,
                sameSettings = settings.toJson().toString() == value.toJson().toString(),
            )
        ) return
        settings = value
        omarchyTheme = theme
        OmarchyUiTheme.apply(value)
        OmarchyThemeShapeState.apply(theme)
        ttfx.submitTheme(omarchyTheme)
        ttfxMini.submitTheme()
        applyThemeChrome()
        leftPage?.applyTheme()
        if (value.leftPageMode != LeftPageMode.OHM_FEED) closeLeftPage()
        applyFavoriteBarSettings()
        applyCommandBarSettings(forceFromSetting = true)
        renderFavorites(updateVisibility = !barModeChanged)
        renderEdgeBoxes()
        applyOmarchyBarMode(animate = barModeChanged)
        renderDesktop()
        if (theme?.hasSquareCorners == true) post { enforceSquareCorners(this) }
    }

    private fun enforceSquareCorners(view: View) {
        (view.background?.current as? GradientDrawable)?.cornerRadius = 0f
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) enforceSquareCorners(view.getChildAt(index))
        }
    }

    /** [changedPackages] were installed, updated or removed, so their visible icons are stale. */
    fun submitApps(value: List<InstalledApp>, changedPackages: Set<String> = emptySet()) {
        val iconsChanged = value.any { it.packageName in changedPackages }
        if (value == apps && !iconsChanged) return
        apps = value
        appsVersion++
        val searchable = value.map { app ->
            SearchableApp(
                key = "${app.packageName}/${app.activityName}",
                label = app.label,
                packageName = app.packageName,
            )
        }
        appSearchIndex = AppSearchIndex(searchable)
        appsBySearchKey = value.associateBy { "${it.packageName}/${it.activityName}" }
        submitDrawerApps(iconsChanged)
        if (commandResults.visibility == VISIBLE && commandInput.text.isNotBlank()) {
            updateCommandSearch(commandInput.text.toString())
        }
        omarchyMenuApps?.let { entries -> omarchyMenu?.refreshAppEntries(entries) }
        renderFavorites()
        renderEdgeBoxes()
        if (currentDesktopHasWidgetType("apps_grid")) renderDesktop()
    }

    fun submitPlugins(value: List<Plugin>) {
        val signature = value.joinToString("\u0000") {
            "${it.id}|${it.folder.absolutePath}|${it.isValid}|${it.kinds.joinToString(",")}|${it.manifest?.version.orEmpty()}"
        }
        if (signature == pluginsSignature && plugins.isNotEmpty() == value.isNotEmpty()) return
        pluginsSignature = signature
        pluginsVersion++
        plugins = value.associateBy(Plugin::id)
        renderEdgeBoxes()
        if (currentDesktopHasWidgetType("plugin_widget")) renderDesktop()
    }

    fun submitRuntimeWidgets(value: List<org.json.JSONObject>) {
        val signature = value.map(org.json.JSONObject::toString)
        if (signature == runtimeWidgetsSignature) return
        runtimeWidgetsSignature = signature
        runtimeWidgets = value
        renderDesktop()
    }

    fun submitNotifications(value: List<OmarchyNotification>) {
        if (value == omarchyNotifications) return
        omarchyNotifications = value
        notificationsVersion++
        if (currentDesktopHasWidgetType("omarchy_notify")) renderDesktop()
    }

    fun submitKalmeState(installed: Boolean, summary: KalmeSummary?) {
        if (installed == kalmeInstalled && summary == kalmeSummary) return
        kalmeInstalled = installed
        kalmeSummary = summary
        kalmeVersion++
        if (currentDesktopHasWidgetType(OhmKalmeContract.WIDGET_TYPE)) renderDesktop()
    }

    private fun currentDesktopHasWidgetType(type: String): Boolean {
        val desktop = config.desktops.getOrNull(desktopIndex) ?: return false
        return desktop.widgets.any { it.type == type } ||
            runtimeWidgets.any { it.optString("type") == type }
    }

    private var omiWidget: OmiWidgetView? = null
    private var omiPending = 0
    private var omiTouchSequence = false
    private var leftPage: DiscoverFeedView? = null
    /** Latched on ACTION_DOWN: the swipe that closes the page must not also reach the desktop pager. */
    private var leftPageTouchSequence = false

    /** Mounts Omi once; badge visibility/count update in place. Omi is the
     * in-launcher entry for o3 work notifications: present unless disabled, freely
     * draggable without edit mode, position persisted as a screen fraction. */
    internal fun restoreOmiPosition(position: OmiPosition) {
        val widget = omiWidget ?: return
        val placementRequest = widget.requestDurablePlacementRestore()
        widget.post {
            if (omiWidget !== widget || !widget.isAttachedToWindow) {
                widget.rejectPlacementRestore(placementRequest)
                return@post
            }
            val host = widget.parent as? View
            if (host == null) {
                widget.rejectPlacementRestore(placementRequest)
                return@post
            }
            widget.restoreFraction(host.width, host.height, position.dx, position.dy, placementRequest)
        }
    }

    internal fun prepareOmiMotionForOwnerRelease() {
        omiWidget?.prepareForOwnerRelease()
    }

    internal fun submitHerdrAttention(visible: Boolean, count: Int) {
        omiPending = count
        val omiNow = omiLogicalInputs
        if (!visible || !omiNow.visible) {
            omiWidget?.let(::removeView)
            omiWidget = null
            return
        }
        val widget = omiWidget ?: OmiWidgetView(
            context,
            tint = { themeColor("dark_background", 0xFF16161E.toInt()) },
            surface = { themeColor("background", 0xFF1A1B26.toInt()) },
            foreground = { themeColor("foreground", 0xFFC0CAF5.toInt()) },
            urgent = { themeColor("urgent", 0xFFF7768E.toInt()) },
            onOpen = { (context as? MainActivity)?.showOmiNotifications() },
            onDragEnd = { fx, fy -> (context as? MainActivity)?.setOmiPosition(fx, fy) },
        ).also { created ->
            omiWidget = created
            addView(created, LayoutParams(dp(76), dp(76)))
            if (leftPage?.isOpen == true) created.visibility = INVISIBLE
        }
        widget.submit(omiNow.badgeStyle, count.coerceAtLeast(0))
        val placementRequest = widget.requestPlacementRestore()
        widget.post {
            if (omiWidget !== widget || !widget.isAttachedToWindow) {
                widget.rejectPlacementRestore(placementRequest)
                return@post
            }
            val host = widget.parent as? View
            if (host == null) {
                widget.rejectPlacementRestore(placementRequest)
                return@post
            }
            widget.placeFraction(
                host.width,
                host.height,
                omiNow.position.dx,
                omiNow.position.dy,
                placementRequest,
            )
        }
    }

    fun refreshAudioCapture() = ttfx.refreshAudioCapture()


    fun previewTtfx(desktop: Int, value: TtfxConfig) {
        if (desktop == desktopIndex) {
            ttfx.submit(value)
            ttfxMini.submit(value)
        }
    }

    fun activeDesktopIndex(): Int = desktopIndex

    fun setQuakeVisible(visible: Boolean) {
        quakeVisible = visible
        if (visible) showDrawer(false)
    }

    fun showConfigError(message: String) {
        Toast.makeText(context, context.getString(R.string.invalid_config, message), Toast.LENGTH_LONG).show()
    }

    fun showPeerUri(uri: Uri) {
        Toast.makeText(context, "Omarchy: ${uri.host}:${uri.port}", Toast.LENGTH_LONG).show()
    }

    private fun setWidgetEditing(enabled: Boolean) {
        if (widgetEditing == enabled) return
        widgetEditing = enabled
        val lineColor = alphaColor(themeColor("foreground", Color.WHITE), 0x24)
        val accent = themeColor("accent", 0xFF66E0FF.toInt())
        val error = themeColor("urgent", 0xFFF7768E.toInt())
        content.setGridOverlayVisible(enabled, lineColor, accent, error)
        if (enabled) {
            showWidgetEditBanner()
            title.visibility = GONE
            edgeLayer.visibility = GONE
            ttfxMini.visibility = GONE
            favorites.visibility = GONE
            commandContainer.visibility = GONE
        } else {
            hideWidgetEditBanner()
            edgeLayer.visibility = GONE
            ttfxMini.submit(config.desktops[desktopIndex].ttfx)
            commandContainer.visibility = VISIBLE
            applyFavoriteBarSettings()
            applyCommandBarSettings()
            applyOmarchyBarMode()
        }
        renderDesktop()
    }

    private fun showWidgetEditBanner() {
        hideWidgetEditBanner()
        val accent = themeColor("accent", 0xFF66E0FF.toInt())
        val fg = themeColor("foreground", Color.WHITE)
        val bg = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xE6)
        val banner = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(10), dp(8))
            elevation = dp(20).toFloat()
            background = rounded(bg, dp(12).toFloat(), alphaColor(accent, 0xCC))
            addView(
                TextView(context).apply {
                    text = "Arrastra o redimensiona"
                    typeface = Typeface.MONOSPACE
                    textSize = 12f
                    setTextColor(fg)
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(12) },
            )
            addView(
                TextView(context).apply {
                    text = "Listo"
                    typeface = Typeface.MONOSPACE
                    textSize = 12f
                    setTextColor(accent)
                    setPadding(dp(12), dp(5), dp(12), dp(5))
                    background = rounded(alphaColor(accent, 0x26), dp(8).toFloat(), accent)
                    setOnClickListener { setWidgetEditing(false) }
                },
            )
        }
        widgetEditBanner = banner
        desktopLayer.addView(
            banner,
            LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(38)
            },
        )
    }

    private fun hideWidgetEditBanner() {
        widgetEditBanner?.let { desktopLayer.removeView(it) }
        widgetEditBanner = null
    }

    private fun showDesktop(index: Int) {
        if (drawerVisible || config.desktops.isEmpty()) return
        val next = index.coerceIn(0, config.desktops.lastIndex)
        if (next == desktopIndex) return
        val previous = desktopIndex
        val entryDirection = DesktopTransitionPolicy.entryDirection(previous, next)
        content.animate().cancel()
        title.animate().cancel()
        content.animate()
            .translationX(-entryDirection * width * .22f)
            .alpha(0f)
            .setDuration(95)
            .withEndAction {
                desktopIndex = next
                renderDesktop()
                content.translationX = entryDirection * width * .22f
                title.translationX = entryDirection * width * .12f
                content.animate().translationX(0f).alpha(1f).setDuration(190).start()
                title.animate().translationX(0f).alpha(1f).setDuration(190).start()
            }
            .start()
        title.animate().translationX(-entryDirection * width * .12f).alpha(0f).setDuration(95).start()
    }

    private fun renderDesktop(forceWidgets: Boolean = false) {
        if (config.desktops.isEmpty()) return
        val desktop = config.desktops[desktopIndex]
        desktopLayer.setBackgroundColor(
            themeColor("background", parseColor(desktop.background, 0xFF0B0F14.toInt())),
        )
        updateWallpaper(desktop.backgroundImage)
        ttfx.submit(desktop.ttfx)
        ttfxMini.submit(desktop.ttfx)
        val desktopTitle = DesktopTitlePolicy.text(desktop.name, desktopIndex, config.desktops.size)
        val desiredTitle = desktopTitle.orEmpty()
        if (title.text?.toString() != desiredTitle) title.text = desiredTitle
        val desiredTitleVisibility = if (desktopTitle == null || widgetEditing) GONE else VISIBLE
        if (title.visibility != desiredTitleVisibility) title.visibility = desiredTitleVisibility

        val signature = desktopWidgetsSignature(desktop)
        if (!forceWidgets && signature == lastDesktopWidgetSignature) return
        lastDesktopWidgetSignature = signature

        content.configureGrid(desktop.gridColumns, desktop.gridRows)
        clockViews.clear()
        content.removeAllViews()
        desktop.widgets.forEachIndexed { index, node -> content.addWidget(renderEditableWidget(node, index), node, index) }
        runtimeWidgets.forEach { raw ->
            content.addCentered(renderWidget(WidgetNode(raw.optString("type", "container"), raw)))
        }
        if (desktop.widgets.isEmpty() && runtimeWidgets.isEmpty()) {
            val desktopText = widgetTextColor(themeColor("desktop_text", themeColor("accent", 0xFFBDEFFF.toInt())))
            content.addCentered(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(clockView("HH:mm", 58f, desktopText))
                addView(label(context.getString(R.string.swipe_for_apps), 13f, alphaColor(desktopText, 0xAA)))
            })
        }
        scheduleNextClockTick()
    }

    private fun desktopWidgetsSignature(desktop: DesktopConfig): String {
        val hasPlugin = desktop.widgets.any { it.type == "plugin_widget" } ||
            runtimeWidgets.any { it.optString("type") == "plugin_widget" }
        val hasNotify = desktop.widgets.any { it.type == "omarchy_notify" } ||
            runtimeWidgets.any { it.optString("type") == "omarchy_notify" }
        val hasApps = desktop.widgets.any { it.type == "apps_grid" } ||
            runtimeWidgets.any { it.optString("type") == "apps_grid" }
        val hasKalme = desktop.widgets.any { it.type == OhmKalmeContract.WIDGET_TYPE } ||
            runtimeWidgets.any { it.optString("type") == OhmKalmeContract.WIDGET_TYPE }
        return buildString {
            append(desktopIndex).append('|')
            append(desktop.gridColumns).append('x').append(desktop.gridRows).append('|')
            append(widgetEditing).append('|').append(settings.showTapBoxes).append('|')
            append(widgetTextColor(themeColor("desktop_text", themeColor("accent", 0xFFBDEFFF.toInt())))).append('|')
            append(themeColor("accent", 0xFF66E0FF.toInt())).append('|')
            append(themeColor("foreground", Color.WHITE)).append('|')
            append(themeColor("muted", 0xFF74869A.toInt())).append('|')
            append(themeColor("lighter_background", 0xFF151D26.toInt())).append('|')
            append(themeColor("background", 0xFF0B0F14.toInt())).append('|')
            append(themeColor("dark_background", 0xFF141B22.toInt())).append('|')
            append(themeColor("surface", 0xFF151D26.toInt())).append('|')
            append(themeColor("red", 0xFFF7768E.toInt())).append('|')
            append(themeColor("green", 0xFF9ECE6A.toInt())).append('|')
            append(themeColor("urgent", 0xFFF7768E.toInt())).append('|')
            append(omarchyTheme?.hasSquareCorners == true).append('|')
            if (hasPlugin) append("p=").append(pluginsVersion).append('|')
            if (hasNotify) append("n=").append(notificationsVersion).append('|')
            if (hasApps) append("a=").append(appsVersion).append('|')
            if (hasKalme) append("k=").append(kalmeVersion).append('|')
            desktop.widgets.forEach { append(it.raw.toString()).append('\u001E') }
            append('\u001D')
            runtimeWidgets.forEach { append(it.toString()).append('\u001E') }
        }
    }

    private fun ensureVideoWallpaper(): VideoView {
        videoWallpaper?.let { return it }
        val created = VideoView(context)
        val insertIndex = (desktopLayer.indexOfChild(wallpaper) + 1).coerceAtLeast(0)
        desktopLayer.addView(created, insertIndex, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        videoWallpaper = created
        return created
    }

    private fun releaseVideoWallpaper() {
        val current = videoWallpaper ?: return
        runCatching { current.stopPlayback() }
        current.tag = null
        desktopLayer.removeView(current)
        videoWallpaper = null
    }

    private fun updateWallpaper(backgroundImage: String) {
        if (backgroundImage.isBlank()) {
            loadedWallpaperKey = null
            wallpaperDecodeGeneration++
            wallpaper.visibility = GONE
            wallpaper.setImageDrawable(null)
            releaseVideoWallpaper()
            return
        }
        val uri = Uri.parse(backgroundImage).let { parsed ->
            if (parsed.scheme == null) Uri.fromFile(java.io.File(backgroundImage)) else parsed
        }
        val extension = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        if (extension in VIDEO_BACKGROUND_EXTENSIONS) {
            loadedWallpaperKey = null
            wallpaperDecodeGeneration++
            wallpaper.visibility = GONE
            wallpaper.setImageDrawable(null)
            val playerView = ensureVideoWallpaper()
            if (playerView.tag != uri.toString()) {
                playerView.tag = uri.toString()
                playerView.setVideoURI(uri)
                playerView.setOnPreparedListener { player ->
                    player.isLooping = true
                    if (windowVisibility == VISIBLE) playerView.start()
                }
            } else if (windowVisibility == VISIBLE && !playerView.isPlaying) {
                playerView.start()
            }
            playerView.visibility = VISIBLE
            return
        }
        releaseVideoWallpaper()
        val key = uri.toString()
        if (loadedWallpaperKey == key && wallpaper.visibility == VISIBLE && wallpaper.drawable != null) {
            return
        }
        loadedWallpaperKey = key
        val generation = ++wallpaperDecodeGeneration
        val targetW = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).coerceAtLeast(1)
        val targetH = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).coerceAtLeast(1)
        wallpaper.visibility = VISIBLE
        if (wallpaperDecoder.isShutdown) return
        wallpaperDecoder.execute {
            val bitmap = decodeWallpaperSampled(uri, targetW, targetH)
            post {
                if (generation != wallpaperDecodeGeneration || loadedWallpaperKey != key || !isAttachedToWindow) {
                    bitmap?.recycle()
                    return@post
                }
                if (bitmap != null) {
                    wallpaper.setImageBitmap(bitmap)
                } else {
                    wallpaper.setImageURI(uri)
                }
                wallpaper.visibility = VISIBLE
            }
        }
    }

    private fun decodeWallpaperSampled(uri: Uri, targetW: Int, targetH: Int): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val isFile = uri.scheme == "file" && !uri.path.isNullOrBlank()
        if (isFile) {
            android.graphics.BitmapFactory.decodeFile(uri.path, bounds)
        } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream, null, bounds)
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val options = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        if (isFile) {
            android.graphics.BitmapFactory.decodeFile(uri.path, options)
        } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream, null, options)
            }
        }
    }.getOrNull()

    private fun renderWidget(node: WidgetNode): View = when (node.type) {
        "clock" -> {
            val format = node.raw.optString("format", "HH:mm")
            val size = node.raw.optDouble("fontSize", node.raw.optDouble("size", 58.0)).toFloat()
            val color = widgetTextColor(themeColor("desktop_text", themeColor("accent", parseColor(node.raw.optString("color"), 0xFFBDEFFF.toInt()))))
            if (ClockStylePolicy.isParticle(node.raw.optString("style"))) {
                ParticleClockView(
                    context = context,
                    format = format,
                    color = color,
                    configuredTextSize = size,
                    samplingDensity = node.raw.optDouble("density", 3.0).toFloat().coerceIn(1.5f, 8f),
                    particleSize = node.raw.optDouble("particleSize", 1.6).toFloat().coerceIn(.4f, 5f),
                    wobble = node.raw.optDouble("wobble", 1.0).toFloat().coerceIn(0f, 5f),
                )
            } else {
                clockView(format, size, color)
            }
        }
        "text" -> label(
            node.raw.optString("text", node.raw.optString("value", "")),
            node.raw.optDouble("fontSize", node.raw.optDouble("size", 18.0)).toFloat(),
            widgetTextColor(parseColor(node.raw.optString("color"), Color.WHITE)),
        )
        "container" -> renderContainer(node.raw)
        "tiling_layout" -> renderTiling(node.raw)
        "spacer" -> Space(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                dp(node.raw.optInt("width", 0)),
                dp(node.raw.optInt("height", node.raw.optInt("size", 8))),
            )
        }
        "battery" -> {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            label(
                context.getString(
                    R.string.battery_percent,
                    manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                ),
                16f,
                widgetTextColor(themeColor("desktop_text", themeColor("accent", 0xFF66E0FF.toInt()))),
            )
        }
        "apps_grid" -> appStrip(apps.take(node.raw.optInt("limit", 8)))
        "plugin_widget" -> renderPlugin(node.raw.optString("pluginId"))
        "owl_widget" -> OwlWidgetView(context, node.raw.optString("widgetId"), node.width, node.height) { role ->
            OmarchyUiTheme.owlColor(role)
        }
        "system_widget" -> renderSystemWidget(node.raw)
        OhmKalmeContract.WIDGET_TYPE -> KalmeDesktopWidgetView(
            context = context,
            installed = kalmeInstalled,
            summary = kalmeSummary,
            onAction = { action -> (context as? MainActivity)?.openKalme(action) },
        )
        "herdr" -> if (!OmiFeaturePolicy.ENABLED) {
            Space(context)
        } else {
            OmiAvatarView(
                context,
                themeColor("accent", 0xFF66E0FF.toInt()),
                themeColor("foreground", 0xFFC0CAF5.toInt()),
                themeColor("urgent", 0xFFF7768E.toInt()),
            ).apply {
                minimumWidth = dp(52); minimumHeight = dp(52)
                contentDescription = "Omi · o3"
                setOnClickListener { (context as? MainActivity)?.showOmiNotifications() }
            }
        }
        "omarchy_notify" -> OmarchyNotifyView(
            context = context,
            messages = omarchyNotifications,
            maxMessages = node.raw.optInt("maxMessages", 5),
            accent = themeColor("accent", 0xFF66E0FF.toInt()),
            surface = themeColor("lighter_background", 0xFF151D26.toInt()),
            foreground = themeColor("foreground", Color.WHITE),
            muted = themeColor("muted", 0xFF74869A.toInt()),
        ).apply {
            minimumWidth = dp(280)
            minimumHeight = dp(210)
        }
        "qml" -> QmlViewRenderer(context).render(node.raw.optString("source"))
        else -> label(node.raw.optString("text", node.type), 14f, 0xFF9FB3C8.toInt())
    }

    private fun currentDesktopWidgetRects(): List<WidgetGridRect> =
        config.desktops.getOrNull(desktopIndex)?.widgets.orEmpty().map { node ->
            val w = if (node.raw.has("w")) node.width else node.span ?: node.width
            WidgetGridRect(node.x, node.y, w.coerceAtLeast(1), node.height.coerceAtLeast(1))
        }

    private fun renderEditableWidget(node: WidgetNode, index: Int): View {
        val wrapper: FrameLayout = if (widgetEditing) {
            FrameLayout(context)
        } else {
            WidgetLongPressHost(context) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                setWidgetEditing(true)
            }
        }
        val child = renderWidget(node)
        val dimension = if (node.type in setOf("owl_widget", "system_widget")) MATCH_PARENT else WRAP_CONTENT
        wrapper.addView(child, LayoutParams(dimension, dimension, Gravity.CENTER))
        val enterEditMode = View.OnLongClickListener {
            wrapper.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            setWidgetEditing(true)
            true
        }
        if (widgetEditing) {
            val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
            var downRawX = 0f
            var downRawY = 0f
            var dragging = false
            var originalRects: List<WidgetGridRect> = emptyList()
            var lastResolution: WidgetGridCollision.MoveResolution? = null
            var lastGhost: WidgetGridRect? = null
            val widgetW = (if (node.raw.has("w")) node.width else node.span ?: node.width).coerceAtLeast(1)
            val widgetH = node.height.coerceAtLeast(1)
            val overlay = View(context).apply {
                contentDescription = context.getString(R.string.move_widget)
                isClickable = true
                background = rounded(
                    alphaColor(themeColor("lighter_background", 0xFF151D26.toInt()), 0x26),
                    dp(8).toFloat(),
                    themeColor("accent", 0xFF66E0FF.toInt()),
                )
                setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downRawX = event.rawX
                            downRawY = event.rawY
                            dragging = false
                            originalRects = currentDesktopWidgetRects()
                            lastResolution = null
                            lastGhost = null
                            wrapper.bringToFront()
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val deltaX = event.rawX - downRawX
                            val deltaY = event.rawY - downRawY
                            if (!dragging && kotlin.math.hypot(deltaX.toDouble(), deltaY.toDouble()) >= touchSlop) {
                                dragging = true
                                wrapper.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                wrapper.animate().scaleX(1.03f).scaleY(1.03f).alpha(0.92f).setDuration(90).start()
                                wrapper.elevation = dp(12).toFloat()
                            }
                            if (dragging && index in originalRects.indices) {
                                val minTx = (content.paddingLeft - wrapper.left).toFloat()
                                val maxTx = (content.width - content.paddingRight - wrapper.right).toFloat()
                                val minTy = (content.paddingTop - wrapper.top).toFloat()
                                val maxTy = (content.height - content.paddingBottom - wrapper.bottom).toFloat()
                                val tx = deltaX.coerceIn(minOf(minTx, maxTx), maxOf(minTx, maxTx))
                                val ty = deltaY.coerceIn(minOf(minTy, maxTy), maxOf(minTy, maxTy))
                                wrapper.translationX = tx
                                wrapper.translationY = ty
                                val desiredCell = content.snappedMovedCell(wrapper, tx, ty, widgetW, widgetH)
                                val resolution = WidgetGridCollision.resolveMove(
                                    movingIndex = index,
                                    desiredCell = desiredCell,
                                    widgets = originalRects,
                                    columns = content.columns,
                                    rows = content.rows,
                                )
                                lastResolution = resolution
                                if (resolution.targetRect != lastGhost) {
                                    if (lastGhost != null) {
                                        wrapper.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    lastGhost = resolution.targetRect
                                }
                                content.setDropGhost(resolution.targetRect, resolution.valid)
                                val previewMap = originalRects.indices.associateWith { i ->
                                    resolution.layout[i] ?: originalRects[i]
                                }
                                content.previewWidgetIndices(previewMap, excludeIndex = index)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            wrapper.animate().cancel()
                            wrapper.scaleX = 1f
                            wrapper.scaleY = 1f
                            wrapper.alpha = 1f
                            wrapper.elevation = 0f
                            wrapper.translationX = 0f
                            wrapper.translationY = 0f
                            content.setDropGhost(null)
                            if (dragging) {
                                val resolution = lastResolution
                                if (resolution != null && resolution.valid && resolution.layout.isNotEmpty()) {
                                    (context as? MainActivity)?.applyDesktopWidgetLayout(
                                        desktopIndex,
                                        resolution.layout,
                                    )
                                } else if (originalRects.isNotEmpty()) {
                                    content.previewWidgetIndices(originalRects.indices.associateWith { originalRects[it] })
                                }
                            } else {
                                (context as? MainActivity)?.showWidgetMenu(desktopIndex, index)
                            }
                            dragging = false
                            lastResolution = null
                            lastGhost = null
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            wrapper.animate().cancel()
                            wrapper.scaleX = 1f
                            wrapper.scaleY = 1f
                            wrapper.alpha = 1f
                            wrapper.elevation = 0f
                            wrapper.translationX = 0f
                            wrapper.translationY = 0f
                            content.setDropGhost(null)
                            if (originalRects.isNotEmpty()) {
                                content.previewWidgetIndices(originalRects.indices.associateWith { originalRects[it] })
                            }
                            dragging = false
                            lastResolution = null
                            lastGhost = null
                            true
                        }
                        else -> true
                    }
                }
            }
            wrapper.addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addResizeHandle(wrapper, node, index, ResizeCorner.TOP_LEFT, Gravity.TOP or Gravity.START)
            addResizeHandle(wrapper, node, index, ResizeCorner.TOP_RIGHT, Gravity.TOP or Gravity.END)
            addResizeHandle(wrapper, node, index, ResizeCorner.BOTTOM_LEFT, Gravity.BOTTOM or Gravity.START)
            addResizeHandle(wrapper, node, index, ResizeCorner.BOTTOM_RIGHT, Gravity.BOTTOM or Gravity.END)
        } else {
            wrapper.setOnLongClickListener(enterEditMode)
            child.setOnLongClickListener(enterEditMode)
            if (node.raw.optString("pluginId") == WEATHER_PLUGIN_ID) {
                // GestureDetector handles fast double-taps and long-press drag;
                // a manual second-chance window covers slower human double-taps
                // and defers the single-tap map until the double window expires.
                val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                    private var lastTapUpAt = 0L
                    private var lastTapUpX = 0f
                    private var lastTapUpY = 0f
                    private var pendingMap: Runnable? = null

                    private fun cancelPendingMap() {
                        pendingMap?.let(wrapper::removeCallbacks)
                        pendingMap = null
                    }

                    override fun onDown(e: MotionEvent): Boolean {
                        cancelPendingMap()
                        return true
                    }

                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        lastTapUpAt = 0L
                        showWeatherCityPicker()
                        return true
                    }

                    override fun onSingleTapUp(e: MotionEvent): Boolean {
                        val now = e.eventTime
                        val withinWindow = lastTapUpAt != 0L &&
                            now - lastTapUpAt <= WEATHER_DOUBLE_TAP_WINDOW_MS &&
                            abs(e.x - lastTapUpX) <= dp(48) &&
                            abs(e.y - lastTapUpY) <= dp(48)
                        if (withinWindow) {
                            lastTapUpAt = 0L
                            showWeatherCityPicker()
                        } else {
                            lastTapUpAt = now
                            lastTapUpX = e.x
                            lastTapUpY = e.y
                            val openMap = Runnable {
                                pendingMap = null
                                lastTapUpAt = 0L
                                showWeatherMap()
                            }
                            pendingMap = openMap
                            wrapper.postDelayed(openMap, WEATHER_DOUBLE_TAP_WINDOW_MS + 50L)
                        }
                        return true
                    }

                    override fun onLongPress(e: MotionEvent) {
                        wrapper.performLongClick()
                    }
                })
                wrapper.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
                child.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
            } else if (node.type == "clock" || node.raw.optString("pluginId") == CLOCK_PLUGIN_ID) {
                val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                    override fun onDown(event: MotionEvent): Boolean = true

                    override fun onSingleTapUp(event: MotionEvent): Boolean {
                        showClockMap()
                        return true
                    }

                    override fun onLongPress(event: MotionEvent) {
                        wrapper.performLongClick()
                    }
                })
                wrapper.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
                child.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
            }
        }
        if (settings.showTapBoxes && !widgetEditing) {
            wrapper.background = rounded(Color.TRANSPARENT, dp(8).toFloat(), 0x8866E0FF.toInt())
        }
        return wrapper
    }

    private fun addResizeHandle(
        wrapper: FrameLayout,
        node: WidgetNode,
        index: Int,
        corner: ResizeCorner,
        gravity: Int,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        val widgetW = (if (node.raw.has("w")) node.width else node.span ?: node.width).coerceAtLeast(1)
        val original = WidgetGridRect(node.x, node.y, widgetW, node.height.coerceAtLeast(1))
        var preview = original
        var allRects: List<WidgetGridRect> = emptyList()
        val label = when (corner) {
            ResizeCorner.TOP_LEFT -> "Redimensionar arriba izquierda"
            ResizeCorner.TOP_RIGHT -> "Redimensionar arriba derecha"
            ResizeCorner.BOTTOM_LEFT -> "Redimensionar abajo izquierda"
            ResizeCorner.BOTTOM_RIGHT -> "Redimensionar abajo derecha"
        }
        val handle = FrameLayout(context).apply {
            contentDescription = label
            isClickable = true
            val dot = View(context).apply {
                background = rounded(
                    themeColor("accent", 0xFF66E0FF.toInt()),
                    dp(9).toFloat(),
                    themeColor("bright_foreground", Color.WHITE),
                )
            }
            addView(dot, LayoutParams(dp(18), dp(18), Gravity.CENTER))
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        preview = original
                        allRects = currentDesktopWidgetRects()
                        wrapper.bringToFront()
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val cellWidth = ((content.width - content.paddingLeft - content.paddingRight).toFloat() /
                            content.columns).coerceAtLeast(1f)
                        val cellHeight = ((content.height - content.paddingTop - content.paddingBottom).toFloat() /
                            content.rows).coerceAtLeast(1f)
                        val proposed = WidgetResizeGeometry.resize(
                            original,
                            corner,
                            ((event.rawX - downRawX) / cellWidth).roundToInt(),
                            ((event.rawY - downRawY) / cellHeight).roundToInt(),
                            content.columns,
                            content.rows,
                        )
                        val resolved = if (index in allRects.indices) {
                            WidgetGridCollision.resolveResize(
                                index = index,
                                original = original,
                                proposed = proposed,
                                widgets = allRects,
                                columns = content.columns,
                                rows = content.rows,
                            )
                        } else {
                            proposed
                        }
                        if (resolved != preview) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            preview = resolved
                            content.previewWidget(wrapper, preview)
                        }
                        content.setDropGhost(preview, valid = resolved == proposed)
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        content.setDropGhost(null)
                        if (preview != original) {
                            (context as? MainActivity)?.resizeDesktopWidget(desktopIndex, index, preview)
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        content.setDropGhost(null)
                        content.previewWidget(wrapper, original)
                        preview = original
                        true
                    }
                    else -> true
                }
            }
        }
        wrapper.addView(handle, LayoutParams(dp(36), dp(36), gravity))
    }

    private fun handleWidgetDrag(event: DragEvent): Boolean {
        val drag = event.localState as? WidgetDrag ?: return false
        if (event.action != DragEvent.ACTION_DROP) return true
        val cell = content.cellAt(event.x, event.y)
        val activity = context as? MainActivity ?: return true
        val rects = currentDesktopWidgetRects()
        val widget = config.desktops.getOrNull(desktopIndex)?.widgets?.getOrNull(drag.widgetIndex)
        if (widget?.x == cell.column && widget.y == cell.row) {
            activity.showWidgetMenu(desktopIndex, drag.widgetIndex)
        } else if (drag.widgetIndex in rects.indices) {
            val resolution = WidgetGridCollision.resolveMove(
                movingIndex = drag.widgetIndex,
                desiredCell = cell,
                widgets = rects,
                columns = content.columns,
                rows = content.rows,
            )
            if (resolution.valid && resolution.layout.isNotEmpty()) {
                activity.applyDesktopWidgetLayout(desktopIndex, resolution.layout)
            }
        }
        return true
    }

    private fun renderPlugin(id: String): View {
        val plugin = plugins[id]
            ?: return label(context.getString(R.string.plugin_error, id), 14f, 0xFFFFB86C.toInt())
        val entry = plugin.entryFileForKind("bar-widget")
            ?: return label(context.getString(R.string.plugin_error, id), 12f, 0xFFFF6B7A.toInt())
        return runCatching {
            if (entry.extension.equals("json", ignoreCase = true)) {
                val raw = org.json.JSONObject(entry.readText())
                renderWidget(WidgetNode(raw.optString("type", "container"), raw))
            } else {
                val bindings = if (id == WEATHER_PLUGIN_ID) {
                    weatherController.bindings().toMutableMap().also { values ->
                        values["Color"] = mapOf(
                            "foreground" to qmlColor(widgetTextColor(themeColor("foreground", Color.WHITE))),
                            "muted" to qmlColor(
                                OmarchyUiTheme.readableMuted(
                                    themeColor("background", Color.BLACK),
                                    widgetTextColor(themeColor("foreground", Color.WHITE)),
                                ),
                            ),
                            "accent" to qmlColor(widgetTextColor(themeColor("accent", 0xFF66E0FF.toInt()))),
                            "surface" to qmlColor(OmarchyUiTheme.surfaceColor(Color.BLACK)),
                        )
                        weatherController.refreshIfStale { post { renderDesktop(forceWidgets = true) } }
                    }
                } else {
                    emptyMap()
                }
                QmlViewRenderer(context).render(entry.readText(), plugin.folder, bindings)
            }
        }
            .getOrElse { label(context.getString(R.string.plugin_error, id), 12f, 0xFFFF6B7A.toInt()) }
    }

    private fun qmlColor(color: Int): String = String.format(Locale.ROOT, "#%08X", color)

    private fun renderSystemWidget(raw: org.json.JSONObject): View {
        val appWidgetId = raw.optInt("appWidgetId", -1)
        val width = raw.optInt("minWidth", dp(220)).coerceAtLeast(dp(80))
        val height = raw.optInt("minHeight", dp(120)).coerceAtLeast(dp(60))
        return appWidgetHostController?.createHostView(
            context,
            appWidgetId,
            mapOf("width" to width, "height" to height),
        ) ?: label(context.getString(R.string.android_widget_label, raw.optString("label", raw.optString("provider"))), 13f, 0xFFFFB86C.toInt())
    }

    private fun renderContainer(raw: org.json.JSONObject): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(
            parseColor(raw.optString("color"), 0x22151D26),
            dp(raw.optInt("borderRadius", 0)).toFloat(),
            parseColor(raw.optString("borderColor"), Color.TRANSPARENT),
        )
        val padding = raw.opt("padding")
        if (padding is org.json.JSONObject) {
            setPadding(
                dp(padding.optInt("left", 0)),
                dp(padding.optInt("top", 0)),
                dp(padding.optInt("right", 0)),
                dp(padding.optInt("bottom", 0)),
            )
        } else {
            val all = dp((padding as? Number)?.toInt() ?: 0)
            setPadding(all, all, all, all)
        }
        addChildren(this, raw.optJSONArray("children"), 0)
    }

    private fun renderTiling(raw: org.json.JSONObject): View = LinearLayout(context).apply {
        orientation = if (raw.optString("orientation") == "row") LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addChildren(this, raw.optJSONArray("children"), raw.optInt("spacing", 0))
    }

    private fun addChildren(parent: LinearLayout, children: org.json.JSONArray?, spacing: Int) {
        if (children == null) return
        for (index in 0 until children.length()) {
            val raw = children.optJSONObject(index) ?: continue
            val child = renderWidget(WidgetNode(raw.optString("type", "container"), raw))
            val params = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            if (index > 0) {
                if (parent.orientation == LinearLayout.HORIZONTAL) params.leftMargin = dp(spacing)
                else params.topMargin = dp(spacing)
            }
            parent.addView(child, params)
        }
    }

    private data class ClockViewTag(val format: String)

    private fun clockView(
        format: String,
        size: Float = 58f,
        color: Int = 0xFFBDEFFF.toInt(),
    ): TextView = label("", size, color).also { view ->
        view.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        view.tag = ClockViewTag(format)
        view.text = formatClock(format)
        clockViews.add(view to format)
    }

    private fun updateClocks() {
        val now = Date()
        clockViews.forEach { (view, pattern) ->
            val formatted = formatClock(pattern, now)
            if (view.text?.toString() != formatted) {
                view.text = formatted
            }
        }
    }

    private fun updateClocks(group: ViewGroup) {
        val now = Date()
        for (index in 0 until group.childCount) {
            when (val child = group.getChildAt(index)) {
                is TextView -> (child.tag as? ClockViewTag)?.let {
                    val formatted = formatClock(it.format, now)
                    if (child.text?.toString() != formatted) child.text = formatted
                }
                is ViewGroup -> updateClocks(child)
            }
        }
    }

    private fun scheduleNextClockTick() {
        clockHandler.removeCallbacks(clockTick)
        if (!isAttachedToWindow || windowVisibility != VISIBLE || clockViews.isEmpty()) return
        val showsSeconds = clockViews.any { (_, pattern) ->
            pattern.indexOf('s') >= 0 || pattern.indexOf('S') >= 0
        }
        val now = System.currentTimeMillis()
        val delay = if (showsSeconds) {
            (1000L - now % 1000L).coerceAtLeast(16L)
        } else {
            (60_000L - now % 60_000L).coerceAtLeast(16L)
        }
        clockHandler.postDelayed(clockTick, delay)
    }

    private fun formatClock(pattern: String, date: Date = Date()): String {
        val locale = Locale.getDefault()
        val key = "$pattern|${locale.toLanguageTag()}"
        val formatter = clockFormatters.getOrPut(key) {
            runCatching { SimpleDateFormat(pattern, locale) }
                .getOrElse { SimpleDateFormat("HH:mm", locale) }
        }
        return formatter.format(date)
    }

    private fun renderFavorites(updateVisibility: Boolean = true) {
        favorites.removeAllViews()
        val resolved = FavoritesConfigEditor.resolve(favoriteKeys, apps)
        val availableWidth = commandContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val fixedButtonsWidth = dp(146)
        val iconSize = UnifiedLauncherBarPolicy.favoriteIconSize(availableWidth, fixedButtonsWidth, resolved.size)
        resolved.forEach { app ->
            val icon = ImageView(context).apply {
                setImageDrawable(AppCatalog.icon(context, app))
                val padding = (iconSize * .14f).roundToInt()
                setPadding(padding, padding, padding, padding)
                contentDescription = app.label
                setOnClickListener { AppCatalog.launch(context, app) }
                setOnLongClickListener { showAppMenu(app, this) }
            }
            val badged = AppIconWithBadge.wrap(context, icon, app.packageName, iconSizeDp = iconSize)
            favorites.addView(badged.root, LinearLayout.LayoutParams(dp(iconSize), dp(iconSize)))
        }
        favoritesScroll.isFillViewport = !UnifiedLauncherBarPolicy.favoritesScrollable(
            availableWidth,
            fixedButtonsWidth,
            resolved.size,
        )
        if (updateVisibility) {
            favoritesScroll.visibility = if (
                favorites.childCount > 0 && OmarchyBarModePolicy.favoritesInBar()
            ) VISIBLE else GONE
        }
    }

    private fun applyFavoriteBarSettings() {
        favorites.orientation = LinearLayout.HORIZONTAL
    }

    private fun renderEdgeBoxes() {
        edgeLayer.visibility = GONE
        edgeLayer.removeAllViews()
        trashDropTarget = null
        edgeGroups.clear()
        if (!OmarchyBarModePolicy.shouldRenderEdgeBoxes(
                hasConfiguredBoxes = config.edgeBoxes.any { it.visible },
                omarchyBarMode = OmarchyBarModePolicy.ALWAYS_OMARCHY_MODE,
                widgetEditing = widgetEditing,
            )
        ) return
        EdgePosition.entries.forEach { edge ->
            val boxes = config.edgeBoxes.filter { it.visible && it.edge == edge }
            if (boxes.isEmpty()) return@forEach
            val horizontalEdge = edge == EdgePosition.TOP || edge == EdgePosition.BOTTOM
            val group = LinearLayout(context).apply {
                orientation = if (horizontalEdge) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                clipChildren = false
            }
            boxes.forEachIndexed { index, box ->
                val params = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                if (index > 0) {
                    if (horizontalEdge) params.leftMargin = dp((settings.boxSpacing * 8).toInt())
                    else params.topMargin = dp((settings.boxSpacing * 8).toInt())
                }
                group.addView(renderEdgeBox(box), params)
            }
            edgeLayer.addView(
                group,
                LayoutParams(WRAP_CONTENT, WRAP_CONTENT, when (edge) {
                    EdgePosition.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    EdgePosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    EdgePosition.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                    EdgePosition.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
                }).apply {
                    val margin = dp(12)
                    setMargins(margin, dp(64), margin, dp(38))
                },
            )
            edgeGroups[edge] = group
        }
        applyCommandBarSettings()
        post(::arrangeSharedEdgeItems)
    }

    private fun arrangeSharedEdgeItems() {
        if (edgeModeAnimationRunning) return
        val all = edgeGroups.values
        all.forEach { it.translationX = 0f; it.translationY = 0f }
        EdgePosition.entries.forEach { edge ->
            val items = buildList {
                edgeGroups[edge]?.takeIf { it.visibility == VISIBLE }?.let(::add)
            }
            if (items.size < 2) return@forEach
            val verticalEdge = edge == EdgePosition.LEFT || edge == EdgePosition.RIGHT
            val sizes = items.map { if (verticalEdge) it.height else it.width }
            if (sizes.any { it <= 0 }) {
                post(::arrangeSharedEdgeItems)
                return@forEach
            }
            val offsets = SharedEdgeLayout.centerOffsets(sizes, dp(8))
            items.zip(offsets).forEach { (view, offset) ->
                if (verticalEdge) view.translationY = offset else view.translationX = offset
            }
        }
    }

    private fun renderEdgeBox(box: EdgeBoxConfig): View = LinearLayout(context).apply {
        tag = EdgeBoxViewTag(box.id)
        val vertical = box.direction in setOf(EdgeDirection.VERTICAL, EdgeDirection.LIST)
        orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(7), dp(5), dp(7), dp(5))
        val boxColor = themeColor("accent", parseColor(box.color, 0xFF66E0FF.toInt()))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(alphaColor(themeColor("dark_background", 0xFF141B22.toInt()), 0xD9))
            cornerRadius = surfaceRadius(dp(settings.boxRadius.toInt()).toFloat())
            if (settings.boxBorderVisible) {
                setStroke(dp(settings.boxBorderWidth.toInt().coerceIn(1, 8)), boxColor)
            } else {
                setStroke(0, boxColor)
            }
        }
        if (box.showTitle) {
            addView(label(box.name, 10f, themeColor("accent", parseColor(box.color, 0xFF66E0FF.toInt()))))
        }
        val expanded = edgeBoxExpandedOverrides[box.id] ?: !box.compact
        val visibleItems = if (expanded) {
            box.items.withIndex().toList()
        } else {
            box.items.getOrNull(box.compactItem)?.let { listOf(IndexedValue(box.compactItem, it)) }.orEmpty()
        }
        val draggableItems = mutableListOf<Pair<View, Int>>()
        val itemSize = dp(settings.boxItemSize.toInt())
        visibleItems.forEach { indexed ->
            val item = indexed.value
            val fixedIcon = item.type == EdgeItemType.APP
            val itemView = renderEdgeItem(item).apply { tag = EdgeItemViewTag(indexed.index) }
            addView(
                itemView,
                LinearLayout.LayoutParams(
                    if (fixedIcon) itemSize else WRAP_CONTENT,
                    if (fixedIcon) itemSize else WRAP_CONTENT,
                ),
            )
            if (fixedIcon) draggableItems += itemView to indexed.index
        }
        if (box.showExpandButton && box.items.size > 1) {
            addView(label(if (expanded) "−" else "+", 16f, themeColor("accent", 0xFF66E0FF.toInt())).apply {
                contentDescription = if (expanded) "Compactar ${box.name}" else "Expandir ${box.name}"
                background = rounded(
                    alphaColor(themeColor("lighter_background", 0xFF151D26.toInt()), 0x99),
                    dp(12).toFloat(),
                    alphaColor(themeColor("accent", 0xFF66E0FF.toInt()), 0x66),
                )
                setOnClickListener {
                    edgeBoxExpandedOverrides[box.id] = !expanded
                    renderEdgeBoxes()
                }
            })
        }
        installEdgeBoxGesture(this, box)
        setOnDragListener { target, event -> handleEdgeItemDrag(target as ViewGroup, box, event) }
        draggableItems.forEach { (view, itemIndex) ->
            installEdgeItemGesture(view, this, box, itemIndex, box.items[itemIndex].dragKey())
        }
    }

    private fun dropTarget(rawX: Float, rawY: Float): EdgePosition? {
        val location = IntArray(2)
        edgeLayer.getLocationOnScreen(location)
        return EdgeDropTarget.target(
            edgeLayer.width,
            edgeLayer.height,
            rawX - location[0],
            rawY - location[1],
            dp(120).toFloat(),
        )
    }

    private fun installEdgeItemGesture(
        source: View,
        boxView: View,
        box: EdgeBoxConfig,
        itemIndex: Int,
        itemKey: String,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var itemArmed = false
        var boxArmed = false
        var dragStarted = false
        var draggingBox = false
        var cancelledBeforeArm = false
        var menuOpened = false
        val armItem = Runnable {
            itemArmed = true
            source.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showTrashDropTarget()
            ObjectAnimator.ofFloat(source, View.ROTATION, 0f, -5f, 5f, -4f, 4f, 0f).apply {
                duration = 420
                start()
            }
        }
        val armBox = Runnable {
            if (!dragStarted && !cancelledBeforeArm) {
                itemArmed = false
                boxArmed = true
                source.rotation = 0f
                hideTrashDropTarget()
                dragSourceEdge = box.edge
                boxView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                showEdgeDropTargets(box.edge)
            }
        }
        val openSettings = Runnable {
            if (!dragStarted && !cancelledBeforeArm) {
                menuOpened = true
                itemArmed = false
                boxArmed = false
                source.rotation = 0f
                hideTrashDropTarget()
                clearEdgeDropTargets()
                dragSourceEdge = null
                (context as? MainActivity)?.showEdgeBoxMenu(box.id)
            }
        }
        val listener = OnTouchListener { touched, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    itemArmed = false
                    boxArmed = false
                    dragStarted = false
                    draggingBox = false
                    cancelledBeforeArm = false
                    menuOpened = false
                    clockHandler.postDelayed(armItem, EdgeBoxInteractionState.ITEM_ACCEPT_MILLIS)
                    clockHandler.postDelayed(armBox, EdgeBoxInteractionState.BOX_ACCEPT_MILLIS)
                    clockHandler.postDelayed(openSettings, EdgeBoxInteractionState.SETTINGS_MILLIS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val displacement = kotlin.math.hypot(
                        (event.rawX - downRawX).toDouble(),
                        (event.rawY - downRawY).toDouble(),
                    ).toFloat()
                    if (!itemArmed && !boxArmed && !dragStarted &&
                        displacement > EdgeBoxInteractionState.PREARM_SLOP_PX
                    ) {
                        cancelledBeforeArm = true
                        clockHandler.removeCallbacks(armItem)
                        clockHandler.removeCallbacks(armBox)
                        clockHandler.removeCallbacks(openSettings)
                    }
                    if (!dragStarted && displacement > EdgeBoxInteractionState.STILLNESS_SLOP_PX) {
                        when {
                            boxArmed -> {
                                clockHandler.removeCallbacks(openSettings)
                                dragStarted = true
                                draggingBox = true
                                edgeBoxDragging = true
                                showTrashDropTarget()
                                boxView.animate().alpha(.25f).scaleX(1.06f).scaleY(1.06f).setDuration(120).start()
                            }
                            itemArmed -> {
                                clockHandler.removeCallbacks(armBox)
                                clockHandler.removeCallbacks(openSettings)
                                dragStarted = source.startDragAndDrop(
                                    ClipData.newPlainText("ohm-edge-item", "$itemIndex"),
                                    View.DragShadowBuilder(source),
                                    EdgeItemDrag(box.id, itemKey, source),
                                    0,
                                )
                                if (dragStarted) source.alpha = .25f
                            }
                        }
                    }
                    if (draggingBox) showEdgeDropTargets(dropTarget(event.rawX, event.rawY))
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    clockHandler.removeCallbacks(armItem)
                    clockHandler.removeCallbacks(armBox)
                    clockHandler.removeCallbacks(openSettings)
                    source.rotation = 0f
                    if (draggingBox) {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            val delete = trashDropTarget?.let { pointInside(it, event.rawX, event.rawY) } == true
                            if (delete) {
                                (context as? MainActivity)?.confirmRemoveEdgeBox(box.id, box.name)
                            } else {
                                dropTarget(event.rawX, event.rawY)?.let { target ->
                                    (context as? MainActivity)?.moveEdgeBox(
                                        box.id,
                                        target,
                                        edgeBoxInsertionIndex(target, box.id, event.rawX, event.rawY),
                                    )
                                }
                            }
                        }
                        hideTrashDropTarget()
                        clearEdgeDropTargets()
                        boxView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start()
                        edgeBoxDragging = false
                        dragSourceEdge = null
                    } else if (!dragStarted) {
                        hideTrashDropTarget()
                        clearEdgeDropTargets()
                        dragSourceEdge = null
                    }
                    if (!itemArmed && !boxArmed && !dragStarted && !cancelledBeforeArm && !menuOpened &&
                        event.actionMasked == MotionEvent.ACTION_UP
                    ) {
                        touched.performClick()
                    }
                    true
                }
                else -> true
            }
        }
        fun attach(view: View) {
            view.setOnTouchListener(listener)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) attach(view.getChildAt(index))
            }
        }
        attach(source)
    }

    private fun handleEdgeItemDrag(target: ViewGroup, box: EdgeBoxConfig, event: DragEvent): Boolean {
        val drag = event.localState as? EdgeItemDrag ?: return false
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> true
            DragEvent.ACTION_DRAG_ENTERED -> true.also {
                target.animate().scaleX(1.05f).scaleY(1.05f).setDuration(90).start()
            }
            DragEvent.ACTION_DRAG_EXITED -> true.also {
                target.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
            }
            DragEvent.ACTION_DROP -> {
                val vertical = box.direction in setOf(EdgeDirection.VERTICAL, EdgeDirection.LIST)
                val coordinate = if (vertical) event.y else event.x
                val tagged = (0 until target.childCount)
                    .map { target.getChildAt(it) }
                    .mapNotNull { child -> (child.tag as? EdgeItemViewTag)?.let { child to it.itemIndex } }
                var insertion = box.items.size
                for ((child, index) in tagged) {
                    val center = if (vertical) child.top + child.height / 2f else child.left + child.width / 2f
                    if (coordinate < center) {
                        insertion = index
                        break
                    }
                    insertion = index + 1
                }
                (context as? MainActivity)?.moveEdgeBoxItem(drag.boxId, drag.itemKey, box.id, insertion)
                true
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                drag.source.alpha = 1f
                target.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                hideTrashDropTarget()
                true
            }
            else -> true
        }
    }

    private fun installEdgeBoxGesture(source: View, box: EdgeBoxConfig) {
        var downRawX = 0f
        var downRawY = 0f
        var armed = false
        var dragging = false
        var cancelledBeforeArm = false
        var menuOpened = false
        fun dropTarget(rawX: Float, rawY: Float): EdgePosition? {
            val location = IntArray(2)
            edgeLayer.getLocationOnScreen(location)
            return EdgeDropTarget.target(
                edgeLayer.width,
                edgeLayer.height,
                rawX - location[0],
                rawY - location[1],
                dp(120).toFloat(),
            )
        }
        val arm = Runnable {
            armed = true
            source.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            dragGlowAccent = runCatching { Color.parseColor(box.color) }.getOrNull()
                ?: themeColor("accent", 0xFF66E0FF.toInt())
            dragSourceEdge = box.edge
            showTrashDropTarget()
            showEdgeDropTargets(box.edge)
        }
        val openSettings = Runnable {
            if (!dragging && !cancelledBeforeArm) {
                menuOpened = true
                armed = false
                clearEdgeDropTargets()
                hideTrashDropTarget()
                dragSourceEdge = null
                (context as? MainActivity)?.showEdgeBoxMenu(box.id)
            }
        }
        val listener = OnTouchListener { touched, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    armed = false
                    dragging = false
                    cancelledBeforeArm = false
                    menuOpened = false
                    clockHandler.removeCallbacks(arm)
                    clockHandler.removeCallbacks(openSettings)
                    clockHandler.postDelayed(arm, EdgeBoxInteractionState.BOX_ACCEPT_MILLIS)
                    clockHandler.postDelayed(openSettings, EdgeBoxInteractionState.SETTINGS_MILLIS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val displacement = kotlin.math.hypot(
                        (event.rawX - downRawX).toDouble(),
                        (event.rawY - downRawY).toDouble(),
                    ).toFloat()
                    if (!armed && !menuOpened && displacement > EdgeBoxInteractionState.PREARM_SLOP_PX) {
                        cancelledBeforeArm = true
                        clockHandler.removeCallbacks(arm)
                        clockHandler.removeCallbacks(openSettings)
                    }
                    if (armed && !dragging && displacement > EdgeBoxInteractionState.STILLNESS_SLOP_PX) {
                        clockHandler.removeCallbacks(openSettings)
                        dragging = true
                        edgeBoxDragging = true
                        source.animate().alpha(.25f).scaleX(.92f).scaleY(.92f).setDuration(90).start()
                        showEdgeDropTargets(dropTarget(event.rawX, event.rawY))
                    }
                    if (dragging) showEdgeDropTargets(dropTarget(event.rawX, event.rawY))
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    clockHandler.removeCallbacks(arm)
                    clockHandler.removeCallbacks(openSettings)
                    if (dragging) {
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            val delete = trashDropTarget?.let { pointInside(it, event.rawX, event.rawY) } == true
                            if (delete) {
                                (context as? MainActivity)?.confirmRemoveEdgeBox(box.id, box.name)
                            } else {
                                dropTarget(event.rawX, event.rawY)?.let { target ->
                                    (context as? MainActivity)?.moveEdgeBox(
                                        box.id,
                                        target,
                                        edgeBoxInsertionIndex(target, box.id, event.rawX, event.rawY),
                                    )
                                }
                            }
                        }
                        clearEdgeDropTargets()
                        hideTrashDropTarget()
                        source.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120).start()
                        edgeBoxDragging = false
                        dragSourceEdge = null
                    } else {
                        clearEdgeDropTargets()
                        hideTrashDropTarget()
                    }
                    if (event.actionMasked == MotionEvent.ACTION_UP && !armed && !cancelledBeforeArm && !menuOpened) {
                        touched.performClick()
                    }
                    true
                }
                else -> true
            }
        }
        fun attach(view: View) {
            view.setOnTouchListener(listener)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) attach(view.getChildAt(index))
            }
        }
        source.isClickable = true
        attach(source)
    }

    private fun edgeBoxInsertionIndex(
        edge: EdgePosition,
        draggedId: String,
        rawX: Float,
        rawY: Float,
    ): Int {
        val group = edgeGroups[edge] as? ViewGroup ?: return 0
        val location = IntArray(2)
        group.getLocationOnScreen(location)
        val coordinate = if (edge == EdgePosition.LEFT || edge == EdgePosition.RIGHT) {
            rawY - location[1]
        } else {
            rawX - location[0]
        }
        val candidates = (0 until group.childCount)
            .map(group::getChildAt)
            .filter { (it.tag as? EdgeBoxViewTag)?.id != draggedId }
        candidates.forEachIndexed { index, view ->
            val center = if (edge == EdgePosition.LEFT || edge == EdgePosition.RIGHT) {
                view.top + view.translationY + view.height / 2f
            } else {
                view.left + view.translationX + view.width / 2f
            }
            if (coordinate < center) return index
        }
        return candidates.size
    }

    private fun handleEdgeBoxDrag(event: DragEvent): Boolean {
        val drag = event.localState as? EdgeBoxDrag ?: return false
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                showEdgeDropTargets(null)
                true
            }
            DragEvent.ACTION_DRAG_LOCATION -> {
                showEdgeDropTargets(
                    EdgeDropTarget.target(
                        edgeLayer.width,
                        edgeLayer.height,
                        event.x,
                        event.y,
                        dp(120).toFloat(),
                    ),
                )
                true
            }
            DragEvent.ACTION_DROP -> {
                val target = EdgeDropTarget.target(
                    edgeLayer.width,
                    edgeLayer.height,
                    event.x,
                    event.y,
                    dp(120).toFloat(),
                )
                if (target != null) {
                    val location = IntArray(2)
                    edgeLayer.getLocationOnScreen(location)
                    val rawX = location[0] + event.x
                    val rawY = location[1] + event.y
                    (context as? MainActivity)?.moveEdgeBox(
                        drag.id,
                        target,
                        edgeBoxInsertionIndex(target, drag.id, rawX, rawY),
                    )
                }
                target != null
            }
            DragEvent.ACTION_DRAG_ENDED -> {
                clearEdgeDropTargets()
                hideTrashDropTarget()
                dragSourceEdge = null
                drag.source.animate().alpha(1f).setDuration(120).start()
                true
            }
            else -> true
        }
    }

    private fun showEdgeDropTargets(active: EdgePosition?) {
        if (edgeDropIndicators.isEmpty()) {
            val band = dp(90)
            EdgePosition.entries.forEach { edge ->
                val horizontal = edge == EdgePosition.TOP || edge == EdgePosition.BOTTOM
                val glow = EdgePoleGlowView(context, edge).apply {
                    contentDescription = context.getString(R.string.edge_target, edgeLabel(edge))
                }
                edgeDropIndicators[edge] = glow
                edgeLayer.addView(
                    glow,
                    LayoutParams(
                        if (horizontal) MATCH_PARENT else band,
                        if (horizontal) band else MATCH_PARENT,
                        when (edge) {
                            EdgePosition.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                            EdgePosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                            EdgePosition.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                            EdgePosition.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
                        },
                    ),
                )
            }
        }
        edgeDropIndicators.forEach { (edge, view) ->
            val glow = view as? EdgePoleGlowView ?: return@forEach
            val state = when {
                edge == active -> EdgePoleGlowView.GlowState.DEST
                edge == dragSourceEdge -> EdgePoleGlowView.GlowState.SOURCE
                else -> EdgePoleGlowView.GlowState.IDLE
            }
            glow.contentDescription = context.getString(
                if (state == EdgePoleGlowView.GlowState.DEST) R.string.edge_target_active else R.string.edge_target,
                edgeLabel(edge),
            )
            glow.setGlow(state, dragGlowAccent)
        }
    }

    private fun clearEdgeDropTargets() {
        edgeDropIndicators.values.forEach(edgeLayer::removeView)
        edgeDropIndicators.clear()
    }

    private fun showTrashDropTarget() {
        if (trashDropTarget != null) return
        val trash = label(NerdGlyph.TRASH, 30f, Color.WHITE).apply {
            contentDescription = context.getString(R.string.trash_target)
            gravity = Gravity.CENTER
            typeface = NerdFont.load(context)
            background = rounded(0xE6A82424.toInt(), dp(28).toFloat(), 0xFFFF7777.toInt())
            elevation = dp(24).toFloat()
            setOnDragListener { view, event ->
                val drag = event.localState as? EdgeItemDrag ?: return@setOnDragListener false
                when (event.action) {
                    DragEvent.ACTION_DRAG_STARTED -> true
                    DragEvent.ACTION_DRAG_ENTERED -> true.also {
                        view.animate().scaleX(1.18f).scaleY(1.18f).setDuration(90).start()
                    }
                    DragEvent.ACTION_DRAG_EXITED -> true.also {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
                    }
                    DragEvent.ACTION_DROP -> true.also {
                        val sourceBox = config.edgeBoxes.firstOrNull { it.id == drag.boxId }
                        val itemIndex = sourceBox?.items?.indexOfFirst { it.dragKey() == drag.itemKey } ?: -1
                        val item = sourceBox?.items?.getOrNull(itemIndex)
                        (context as? MainActivity)?.confirmRemoveEdgeBoxItem(
                            drag.boxId,
                            itemIndex,
                            item?.label.orEmpty(),
                        )
                    }
                    DragEvent.ACTION_DRAG_ENDED -> true.also { hideTrashDropTarget() }
                    else -> true
                }
            }
        }
        trashDropTarget = trash
        edgeLayer.addView(trash, LayoutParams(dp(96), dp(96), Gravity.CENTER))
        trash.alpha = 0f
        trash.scaleX = .6f
        trash.scaleY = .6f
        trash.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140).start()
    }

    private fun hideTrashDropTarget() {
        val trash = trashDropTarget ?: return
        trashDropTarget = null
        trash.animate().alpha(0f).scaleX(.6f).scaleY(.6f).setDuration(100).withEndAction {
            edgeLayer.removeView(trash)
        }.start()
    }

    private fun renderEdgeItem(item: EdgeItemConfig): View = when (item.type) {
        EdgeItemType.APP -> {
            val app = apps.firstOrNull {
                it.packageName == item.packageName && (item.activity.isBlank() || it.activityName == item.activity)
            }
            if (app == null) label(item.label.ifBlank { item.packageName }, 9f, 0xFF9FB3C8.toInt())
            else {
                val iconSize = settings.boxItemSize.toInt()
                val iconPad = (iconSize + 9) / 10
                val icon = ImageView(context).apply {
                    setImageDrawable(AppCatalog.icon(context, app))
                    contentDescription = app.label
                    setPadding(dp(iconPad), dp(iconPad), dp(iconPad), dp(iconPad))
                    setOnClickListener { AppCatalog.launch(context, app) }
                }
                AppIconWithBadge.wrap(context, icon, app.packageName, iconSizeDp = iconSize).root
            }
        }
        EdgeItemType.SYSTEM_WIDGET -> renderSystemWidget(item.raw)
        EdgeItemType.PLUGIN -> renderPlugin(item.pluginId)
        EdgeItemType.UNKNOWN -> label(item.label.ifBlank { item.raw.optString("type") }, 9f, 0xFF9FB3C8.toInt())
    }

    private fun showAppMenu(app: InstalledApp, anchor: View): Boolean {
        val key = "${app.packageName}/${app.activityName}"
        val menu = android.widget.PopupMenu(context, anchor)
        val label = if (favoriteKeys.contains(key)) R.string.favorite_remove else R.string.favorite_add
        menu.menu.add(label).setOnMenuItemClickListener {
            toggleFavorite(key)
            true
        }
        menu.show()
        return true
    }

    private fun appStrip(items: List<InstalledApp>): View {
        val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
        items.forEach { app ->
            val icon = ImageView(context).apply {
                setImageDrawable(AppCatalog.icon(context, app))
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { AppCatalog.launch(context, app) }
            }
            row.addView(AppIconWithBadge.wrap(context, icon, app.packageName, iconSizeDp = 54).root, LinearLayout.LayoutParams(dp(54), dp(54)))
        }
        return row
    }

    private fun buildCommandBar() {
        commandContainer.setBackgroundColor(0xF21A1B26.toInt())
        commandBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            background = rounded(0xF21A1B26.toInt(), 0f, 0x331A1B26)
        }
        commandMenu.apply {
            setImageResource(R.drawable.omarchy_logo)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            contentDescription = context.getString(R.string.menu_omarchy_launcher)
            setOnClickListener { showOmarchyLauncherMenu() }
        }
        commandApps.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.search_apps)
            setOnClickListener { showAppsSearchMenu() }
        }
        commandAppsIcon.apply {
            text = NerdGlyph.SEARCH
            typeface = NerdFont.load(context)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        commandAppsLabel.apply {
            text = context.getString(R.string.menu_apps)
            textSize = 11f
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
        }
        commandApps.addView(commandAppsIcon, LinearLayout.LayoutParams(dp(28), MATCH_PARENT))
        commandApps.addView(commandAppsLabel, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        commandFavApps.apply {
            text = NerdGlyph.APPS
            typeface = NerdFont.load(context)
            textSize = 18f
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.bar_fav_apps)
            setOnClickListener { showFavoriteAppsMenu(focusInput = false) }
            setOnLongClickListener {
                showFavoriteAppsMenu(focusInput = true)
                true
            }
        }
        commandToggle.apply {
            typeface = NerdFont.load(context)
            textSize = 18f
            gravity = Gravity.CENTER
            // This is only an accessibility setup shortcut; changing its state
            // never changes the always-Omarchy launcher layout.
            setOnClickListener {
                if (!gestureServiceConnected()) {
                    (context as? MainActivity)?.requestAccessibilityForOmarchyBar()
                }
            }
        }
        commandRecents.apply {
            text = NerdGlyph.SQUARE
            typeface = NerdFont.load(context)
            textSize = 16f
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.bar_recents)
            setOnClickListener { onCompactNavigationRequested?.invoke("recents") }
        }
        favoritesScroll.apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(favorites, ViewGroup.LayoutParams(WRAP_CONTENT, MATCH_PARENT))
        }
        commandBar.addView(commandMenu, LinearLayout.LayoutParams(dp(46), dp(46)))
        commandBar.addView(commandFavApps, LinearLayout.LayoutParams(dp(46), dp(46)))
        commandBar.addView(favoritesScroll, LinearLayout.LayoutParams(0, dp(50), 1f))
        commandBar.addView(commandSpacer, LinearLayout.LayoutParams(0, dp(46), 1f))
        commandBar.addView(commandApps, LinearLayout.LayoutParams(dp(100), dp(46)))
        commandBar.addView(commandToggleSlot, LinearLayout.LayoutParams(dp(46), dp(46)))
        commandContainer.addView(commandBar, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        commandContainer.addView(
            commandToggle,
            LayoutParams(dp(46), dp(46), Gravity.END or Gravity.CENTER_VERTICAL),
        )
        commandContainer.addView(
            commandRecents,
            LayoutParams(dp(46), dp(46), Gravity.CENTER),
        )
        commandContainer.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) renderFavorites()
        }
        ViewCompat.setOnApplyWindowInsetsListener(commandContainer) { view, insets ->
            val navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(0, 0, 0, navigationBottom)
            view.layoutParams = LayoutParams(MATCH_PARENT, dp(52) + navigationBottom, Gravity.BOTTOM)
            val previousBottom = lastNavigationBottomInset
            lastNavigationBottomInset = navigationBottom
            if (animateNextNavigationInset && previousBottom != null && previousBottom != navigationBottom) {
                animateNextNavigationInset = false
                val distance = kotlin.math.abs(previousBottom - navigationBottom).toFloat()
                view.translationY = if (effectiveOmarchyBarMode()) -distance else distance
                view.animate()
                    .translationY(0f)
                    .setDuration(220)
                    .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
                    .start()
            }
            insets
        }
        applyCommandBarSettings(forceFromSetting = true)
    }

    private fun firstCommandApp(query: String): InstalledApp? = appSearchIndex.search(query, 1)
        .firstOrNull()
        ?.let { appsBySearchKey[it.key] }

    private fun updateCommandSearch(rawQuery: String) {
        val query = rawQuery.trim()
        commandResults.removeAllViews()
        if (query.isEmpty()) {
            commandResults.visibility = GONE
            return
        }
        val accent = themeColor("accent", 0xFF66E0FF.toInt())
        val foreground = themeColor("foreground", Color.WHITE)
        val actions = buildList<Pair<String, () -> Unit>> {
            if ("terminal".startsWith(query, ignoreCase = true)) add("Terminal" to { onQuakeRequested?.invoke() })
            if ("plugins".startsWith(query, ignoreCase = true)) add("Plugins" to { (context as? MainActivity)?.showPluginManager() })
        }
        actions.forEach { (name, action) ->
            commandResults.addView(label("⌘  $name", 13f, accent).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener {
                    action()
                    commandInput.text.clear()
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)))
        }
        appSearchIndex.search(query, 6 - actions.size).forEach { result ->
            val app = appsBySearchKey[result.key] ?: return@forEach
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnClickListener {
                    AppCatalog.launch(context, app)
                    commandInput.text.clear()
                }
            }
            val rowIcon = ImageView(context)
            DrawerIconLoader.bind(context, rowIcon, app)
            row.addView(
                AppIconWithBadge.wrap(context, rowIcon, app.packageName, iconSizeDp = 36).root,
                LinearLayout.LayoutParams(dp(36), dp(36)),
            )
            row.addView(label(app.label, 13f, foreground).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
            commandResults.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        }
        if (commandResults.childCount == 0) {
            commandResults.addView(label(context.getString(R.string.no_results), 12f, themeColor("muted", 0xFF74869A.toInt())))
        }
        commandResults.background = rounded(
            alphaColor(themeColor("dark_background", 0xFF141B22.toInt()), 0xF2),
            dp(18).toFloat(),
            alphaColor(accent, 0x66),
        )
        positionCommandResults()
        commandResults.visibility = VISIBLE
    }

    private fun dismissCommandInput() {
        commandInput.clearFocus()
        isFocusableInTouchMode = true
        requestFocus()
        commandResults.visibility = GONE
        val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        keyboard.hideSoftInputFromWindow(windowToken, 0)
        (context as? MainActivity)?.window?.let { window ->
            WindowInsetsControllerCompat(window, this).hide(WindowInsetsCompat.Type.ime())
        }
    }

    private fun positionCommandResults() {
        val edge = settings.bottomBarPosition
        val vertical = edge == LauncherEdge.LEFT || edge == LauncherEdge.RIGHT
        commandResults.layoutParams = LayoutParams(
            if (vertical) dp(300) else MATCH_PARENT,
            WRAP_CONTENT,
            when (edge) {
                LauncherEdge.TOP -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
                LauncherEdge.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                LauncherEdge.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                LauncherEdge.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
            },
        ).apply {
            val side = dp(14)
            setMargins(
                if (edge == LauncherEdge.LEFT) dp(210) else side,
                if (edge == LauncherEdge.TOP) dp(126) else side,
                if (edge == LauncherEdge.RIGHT) dp(210) else side,
                if (edge == LauncherEdge.BOTTOM) dp(96) else side,
            )
        }
    }

    private fun gestureServiceConnected(): Boolean =
        NavigationAccessibilityAccess.read(context, BuildConfig.PLAY_STORE_DISTRIBUTION).connected

    private fun effectiveOmarchyBarMode(): Boolean =
        OmarchyBarModePolicy.ALWAYS_OMARCHY_MODE

    /** Right-side shortcut: only visible while the gesture service is off. */
    private fun refreshAccessibilityShortcut() {
        val visible = NavigationAccessibilityAccess.read(context, BuildConfig.PLAY_STORE_DISTRIBUTION).needsPermission
        commandToggle.visibility = if (visible) VISIBLE else GONE
        commandToggleSlot.visibility = if (visible) VISIBLE else GONE
        commandToggle.text = NerdGlyph.HAND
        commandToggle.contentDescription = context.getString(R.string.menu_gestures)
    }

    /** Re-applies the bar after the gesture service connects/disconnects. */
    fun refreshGestureServiceState() {
        refreshAccessibilityShortcut()
        applyCommandBarSettings()
        applyOmarchyBarMode()
    }

    private fun applyCommandBarSettings(forceFromSetting: Boolean = false) {
        commandCollapsed = false
        refreshAccessibilityShortcut()
        commandBar.visibility = VISIBLE
        commandBar.orientation = LinearLayout.HORIZONTAL
        commandMenu.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        commandFavApps.visibility = if (OmarchyBarModePolicy.favAppsButtonVisible()) VISIBLE else GONE
        favoritesScroll.visibility = if (OmarchyBarModePolicy.favoritesInBar()) VISIBLE else GONE
        commandSpacer.visibility = if (OmarchyBarModePolicy.spacerVisible()) VISIBLE else GONE
        commandAppsLabel.visibility = if (OmarchyBarModePolicy.appsLabelVisible()) VISIBLE else GONE
        commandApps.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        commandContainer.layoutParams = LayoutParams(MATCH_PARENT, dp(52) + commandContainer.paddingBottom, Gravity.BOTTOM)
        commandContainer.visibility = VISIBLE
        ViewCompat.requestApplyInsets(commandContainer)
        if (forceFromSetting) post { renderFavorites(updateVisibility = !edgeModeAnimationRunning) }
    }

    /** Omarchy mode is always compact, independent of accessibility state. */
    private fun applyOmarchyBarMode(animate: Boolean = false) {
        val mode = OmarchyBarModePolicy.ALWAYS_OMARCHY_MODE
        if (animate) animateNextNavigationInset = true
        // The settings file observer can submit the same mode while its visual
        // transition is still running. Do not snap the edge groups to their end state.
        if (!animate && edgeModeAnimationRunning) return
        val edgeAnimationGeneration = ++edgeModeAnimationGeneration
        val edgesVisible = OmarchyBarModePolicy.edgeBoxesVisible(mode, widgetEditing)
        if (animate && !widgetEditing) {
            edgeModeAnimationRunning = true
            TransitionManager.beginDelayedTransition(commandBar, AutoTransition().apply { duration = 180 })
            if (edgesVisible) {
                edgeLayer.alpha = 1f
                edgeGroups.forEach { (edge, group) ->
                    group.animate().cancel()
                    group.visibility = INVISIBLE
                    group.alpha = 0f
                    group.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            view: View,
                            left: Int,
                            top: Int,
                            right: Int,
                            bottom: Int,
                            oldLeft: Int,
                            oldTop: Int,
                            oldRight: Int,
                            oldBottom: Int,
                        ) {
                            if (right <= left || bottom <= top) return
                            view.removeOnLayoutChangeListener(this)
                            if (edgeModeAnimationGeneration != edgeAnimationGeneration) return
                            setEdgeGroupOutsideTranslation(edge, group)
                            group.visibility = VISIBLE
                            group.postOnAnimation {
                                if (edgeModeAnimationGeneration != edgeAnimationGeneration) return@postOnAnimation
                                group.animate()
                                    .translationX(0f)
                                    .translationY(0f)
                                    .alpha(1f)
                                    .setDuration(320)
                                    .setInterpolator(android.view.animation.AccelerateInterpolator())
                                    .start()
                            }
                        }
                    })
                }
                edgeLayer.visibility = VISIBLE
                edgeLayer.requestLayout()
                edgeLayer.postDelayed({
                    if (edgeModeAnimationGeneration == edgeAnimationGeneration) {
                        edgeModeAnimationRunning = false
                    }
                }, 360)
            } else {
                edgeGroups.forEach { (edge, group) ->
                    group.animate().cancel()
                    val (targetX, targetY) = edgeGroupOutsideTranslation(edge, group)
                    group.animate()
                        .translationX(targetX)
                        .translationY(targetY)
                        .alpha(0f)
                        .setDuration(320)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                }
                edgeLayer.postDelayed({
                    if (edgeModeAnimationGeneration == edgeAnimationGeneration && effectiveOmarchyBarMode()) {
                        edgeLayer.visibility = GONE
                        edgeModeAnimationRunning = false
                    }
                }, 320)
            }
        } else {
            edgeModeAnimationRunning = false
            edgeLayer.alpha = 1f
            edgeLayer.visibility = if (edgesVisible) VISIBLE else GONE
            edgeGroups.forEach { (_, group) ->
                group.animate().cancel()
                group.translationX = 0f
                group.translationY = 0f
                group.alpha = 1f
            }
        }
        commandFavApps.visibility = if (OmarchyBarModePolicy.favAppsButtonVisible()) VISIBLE else GONE
        commandSpacer.visibility = if (OmarchyBarModePolicy.spacerVisible()) VISIBLE else GONE
        commandRecents.visibility =
            if (OmarchyBarModePolicy.recentsButtonVisible(gestureServiceConnected())) VISIBLE else GONE
        commandAppsLabel.visibility = if (OmarchyBarModePolicy.appsLabelVisible()) VISIBLE else GONE
        commandApps.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        val favoritesVisible = favorites.childCount > 0 && OmarchyBarModePolicy.favoritesInBar()
        if (animate && favorites.childCount > 0) {
            animateFavoriteBar(favoritesVisible, edgeAnimationGeneration)
        } else {
            favoritesScroll.animate().cancel()
            favoritesScroll.visibility = if (favoritesVisible) VISIBLE else GONE
            for (index in 0 until favorites.childCount) {
                favorites.getChildAt(index).apply {
                    animate().cancel()
                    alpha = 1f
                    translationY = 0f
                }
            }
        }
        refreshAccessibilityShortcut()
    }

    private fun animateFavoriteBar(show: Boolean, generation: Int) {
        val travel = dp(10).toFloat()
        favoritesScroll.animate().cancel()
        if (show) {
            favoritesScroll.visibility = VISIBLE
            for (index in 0 until favorites.childCount) {
                favorites.getChildAt(index).apply {
                    animate().cancel()
                    alpha = 0f
                    translationY = travel
                    animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setStartDelay(index * 28L)
                        .setDuration(240)
                        .setInterpolator(android.view.animation.AccelerateInterpolator())
                        .start()
                }
            }
            return
        }

        for (index in 0 until favorites.childCount) {
            favorites.getChildAt(index).apply {
                animate().cancel()
                animate()
                    .alpha(0f)
                    .translationY(travel)
                    .setStartDelay((favorites.childCount - index - 1) * 24L)
                    .setDuration(220)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            }
        }
        favoritesScroll.postDelayed({
            if (edgeModeAnimationGeneration != generation || !effectiveOmarchyBarMode()) return@postDelayed
            favoritesScroll.visibility = GONE
            for (index in 0 until favorites.childCount) {
                favorites.getChildAt(index).apply {
                    alpha = 1f
                    translationY = 0f
                }
            }
        }, 220L + (favorites.childCount - 1).coerceAtLeast(0) * 24L)
    }

    private fun edgeGroupOutsideTranslation(edge: EdgePosition, group: View): Pair<Float, Float> {
        val horizontalDistance = (group.width.takeIf { it > 0 } ?: dp(96)) + dp(16)
        val verticalDistance = (group.height.takeIf { it > 0 } ?: dp(96)) + dp(16)
        return when (edge) {
            EdgePosition.LEFT -> -horizontalDistance.toFloat() to 0f
            EdgePosition.RIGHT -> horizontalDistance.toFloat() to 0f
            EdgePosition.TOP -> 0f to -verticalDistance.toFloat()
            EdgePosition.BOTTOM -> 0f to verticalDistance.toFloat()
        }
    }

    private fun setEdgeGroupOutsideTranslation(edge: EdgePosition, group: View) {
        val (translationX, translationY) = edgeGroupOutsideTranslation(edge, group)
        group.translationX = translationX
        group.translationY = translationY
    }

    private fun applyThemeChrome() {
        val accent = themeColor("accent", 0xFF66E0FF.toInt())
        val desktopText = themeColor("desktop_text", accent)
        val foreground = themeColor("foreground", Color.WHITE)
        val muted = themeColor("muted", 0xFF74869A.toInt())
        val surface = themeColor("lighter_background", 0xFF151D26.toInt())
        val dark = themeColor("dark_background", 0xFF0B0F14.toInt())
        title.setTextColor(widgetTextColor(desktopText))
        commandBar.background = rounded(dark, 0f, dark)
        commandContainer.setBackgroundColor(dark)
        commandInput.setTextColor(foreground)
        commandInput.setHintTextColor(muted)
        commandAppsIcon.setTextColor(foreground)
        commandAppsLabel.setTextColor(foreground)
        commandToggle.setTextColor(accent)
        commandToggle.background = null
        for (index in 1 until commandBar.childCount) {
            (commandBar.getChildAt(index) as? TextView)?.apply {
                setTextColor(foreground)
                background = null
            }
        }
        drawer.setBackgroundColor(alphaColor(dark, 0xF2))
        drawerSearch.setTextColor(foreground)
        drawerSearch.setHintTextColor(muted)
        drawerSearch.background = rounded(surface, dp(20).toFloat(), alphaColor(accent, 0x44))
        drawerPickerConfirm.setTextColor(accent)
        drawerPickerCancel.setTextColor(themeColor("urgent", 0xFFFF6B7A.toInt()))
        appAdapter.notifyDataSetChanged()
        edgeBoxPickerAdapter.notifyDataSetChanged()
    }

    private fun commandButton(title: String, action: () -> Unit): TextView = label(title, 11f, Color.WHITE).apply {
        background = rounded(0x44151D26, dp(12).toFloat(), 0x4466E0FF)
        setOnClickListener { action() }
    }

    fun showEdgeBoxAppPicker(available: List<InstalledApp>, onConfirm: (List<InstalledApp>) -> Unit) {
        edgeBoxPickerApps = available
        edgeBoxAppSelection = EdgeBoxAppSelection(available)
        onEdgeBoxAppsConfirmed = onConfirm
        drawerSearch.setText("")
        drawerSearch.hint = context.getString(R.string.select_apps)
        drawerSearch.setPadding(dp(18), 0, dp(108), 0)
        drawerPickerActions.visibility = VISIBLE
        drawerApps.layoutManager = LinearLayoutManager(context)
        drawerApps.adapter = edgeBoxPickerAdapter
        edgeBoxPickerAdapter.submit(available, requireNotNull(edgeBoxAppSelection))
        updatePickerConfirmState()
        showDrawer(true)
        drawerSearch.requestFocus()
        postDelayed({
            val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.showSoftInput(drawerSearch, InputMethodManager.SHOW_IMPLICIT)
        }, 180)
    }

    fun handleBackPressed(): Boolean {
        pluginExplorer?.let { return it.handleBack() }
        if (WidgetEditExitPolicy.consumeBack(widgetEditing)) {
            orbitalMenu?.close()
            setWidgetEditing(false)
            return true
        }
        themeSelector?.let {
            it.close()
            return true
        }
        clockMap?.let {
            it.close()
            return true
        }
        weatherMap?.let {
            it.close()
            return true
        }
        weatherPicker?.let {
            it.close()
            return true
        }
        omarchyMenu?.let { return it.handleBack() }
        orbitalMenu?.let {
            it.close()
            return true
        }
        if (drawerVisible) {
            showDrawer(false)
            return true
        }
        return closeLeftPage()
    }

    /** Handles a rightward fling on the first desktop, which has no desktop to its left. */
    private fun openLeftPage(dx: Float, down: MotionEvent) {
        val blocked = widgetEditing || drawerVisible || edgeBoxAppSelection != null || orbitalMenu != null ||
            omarchyMenu != null || overlayMenuOpen() ||
            // Horizontal drags that scroll or adjust one of the launcher's own controls.
            pointInside(commandContainer, down.rawX, down.rawY) || pointInside(ttfxMini, down.rawX, down.rawY)
        when (LeftPagePolicy.onSwipe(dx, desktopIndex, settings.leftPageMode, blocked)) {
            LeftPageAction.NONE -> Unit
            LeftPageAction.OPEN_GOOGLE_APP ->
                if (!LeftPageLauncher.openGoogleApp(context)) {
                    Toast.makeText(context, R.string.discover_no_app, Toast.LENGTH_SHORT).show()
                }
            LeftPageAction.OPEN_FEED -> {
                dismissCommandInput()
                val page = leftPage ?: DiscoverFeedView(context, ::onLeftPageOpenChanged).also { created ->
                    leftPage = created
                    addView(created, indexOfChild(desktopLayer) + 1, LayoutParams(MATCH_PARENT, MATCH_PARENT))
                }
                page.open()
            }
        }
    }

    /** Returns true when the page was open. */
    fun closeLeftPage(): Boolean {
        val page = leftPage?.takeIf { it.isOpen } ?: return false
        page.close()
        return true
    }

    private fun onLeftPageOpenChanged(open: Boolean) {
        // Omi floats above every page, and screen readers must not wander into the covered desktop.
        omiWidget?.visibility = if (open) INVISIBLE else VISIBLE
        desktopLayer.importantForAccessibility =
            if (open) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun updatePickerConfirmState() {
        val hasSelection = edgeBoxAppSelection?.selectedApps()?.isNotEmpty() == true
        drawerPickerConfirm.isEnabled = hasSelection
        drawerPickerConfirm.alpha = if (hasSelection) 1f else .35f
    }

    private fun finishEdgeBoxAppPicker(confirm: Boolean) {
        val selected = if (confirm) edgeBoxAppSelection?.selectedApps().orEmpty() else emptyList()
        val callback = onEdgeBoxAppsConfirmed
        edgeBoxAppSelection = null
        edgeBoxPickerApps = emptyList()
        onEdgeBoxAppsConfirmed = null
        drawerPickerActions.visibility = GONE
        drawerSearch.text.clear()
        drawerSearch.hint = context.getString(R.string.search_apps)
        drawerSearch.setPadding(dp(18), 0, dp(18), 0)
        drawerApps.layoutManager = GridLayoutManager(context, 4)
        drawerApps.adapter = appAdapter
        submitDrawerApps()
        showDrawer(false)
        if (confirm && selected.isNotEmpty()) callback?.invoke(selected)
    }

    /** Shows the installed apps in the drawer, keeping the search the user already typed. */
    private fun submitDrawerApps(iconsChanged: Boolean = false) {
        // While the edge box picker is open, the drawer search belongs to the picker.
        val query = if (edgeBoxAppSelection == null) drawerSearch.text.toString() else ""
        val filtered = if (query.isBlank()) apps else {
            appSearchIndex.search(query, apps.size).mapNotNull { appsBySearchKey[it.key] }
        }
        appAdapter.submit(filtered, favoriteKeys, iconsChanged)
    }

    private fun updateDrawerFilter(query: String) {
        val selection = edgeBoxAppSelection
        if (selection == null) {
            submitDrawerApps()
            return
        }
        val availableKeys = edgeBoxPickerApps
            .associateBy { "${it.packageName}/${it.activityName}" }
        val filtered = if (query.isBlank()) edgeBoxPickerApps else {
            appSearchIndex.search(query, apps.size).mapNotNull { availableKeys[it.key] }
        }
        edgeBoxPickerAdapter.submit(filtered, selection)
    }

    private fun buildDrawer() {
        drawer.setBackgroundColor(0xF20B0F14.toInt())
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(48), dp(16), dp(20))
        }
        drawerSearch.apply {
            hint = context.getString(R.string.search_apps)
            setHintTextColor(0xFF74869A.toInt())
            setTextColor(Color.WHITE)
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = rounded(0xFF151D26.toInt(), dp(20).toFloat(), 0x4466E0FF)
            setPadding(dp(18), 0, dp(18), 0)
            addTextChangedListener(SimpleTextWatcher(::updateDrawerFilter))
        }
        drawerPickerActions.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = GONE
        }
        drawerPickerConfirm.apply {
            text = NerdGlyph.CHECK
            typeface = NerdFont.load(context)
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFF66E0FF.toInt())
            contentDescription = context.getString(R.string.confirm_selection)
            setOnClickListener { if (isEnabled) finishEdgeBoxAppPicker(confirm = true) }
        }
        drawerPickerCancel.apply {
            text = NerdGlyph.CLOSE
            typeface = NerdFont.load(context)
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(0xFFFF6B7A.toInt())
            contentDescription = context.getString(R.string.cancel_selection)
            setOnClickListener { finishEdgeBoxAppPicker(confirm = false) }
        }
        drawerPickerActions.addView(drawerPickerConfirm, LinearLayout.LayoutParams(dp(48), dp(48)))
        drawerPickerActions.addView(drawerPickerCancel, LinearLayout.LayoutParams(dp(48), dp(48)))
        val searchContainer = FrameLayout(context).apply {
            addView(drawerSearch, LayoutParams(MATCH_PARENT, dp(50)))
            addView(drawerPickerActions, LayoutParams(dp(100), dp(50), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        column.addView(searchContainer, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)))
        drawerApps.layoutManager = GridLayoutManager(context, 4)
        drawerApps.adapter = appAdapter
        val appsParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        appsParams.topMargin = dp(14)
        column.addView(drawerApps, appsParams)
        drawer.addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun showDrawer(show: Boolean) {
        if (!show && edgeBoxAppSelection != null) {
            finishEdgeBoxAppPicker(confirm = false)
            return
        }
        drawerVisible = show
        if (show) {
            drawer.visibility = VISIBLE
            drawer.animate().alpha(1f).translationY(0f).setDuration(180).start()
        } else {
            drawer.animate().alpha(0f).translationY(height.toFloat()).setDuration(160).withEndAction {
                drawer.visibility = GONE
                drawer.translationY = 0f
            }.start()
        }
    }

    fun showEdgeBoxSettingsMenu(id: String) {
        if (orbitalMenu != null || omarchyMenu != null) return
        val box = config.edgeBoxes.firstOrNull { it.id == id } ?: return
        val activity = context as? MainActivity ?: return
        dismissCommandInput()
        edgeBoxSettingsMenuId = id
        val entries = EdgeBoxMenuPolicy.actions(box).map { action ->
            when (action) {
                EdgeBoxMenuAction.MOVE_TOP -> OmarchyMenuEntry(NerdGlyph.UP, context.getString(R.string.move_to, edgeLabel(EdgePosition.TOP)), action = { activity.moveEdgeBox(id, EdgePosition.TOP) })
                EdgeBoxMenuAction.MOVE_BOTTOM -> OmarchyMenuEntry(NerdGlyph.DOWN, context.getString(R.string.move_to, edgeLabel(EdgePosition.BOTTOM)), action = { activity.moveEdgeBox(id, EdgePosition.BOTTOM) })
                EdgeBoxMenuAction.MOVE_LEFT -> OmarchyMenuEntry(NerdGlyph.LEFT, context.getString(R.string.move_to, edgeLabel(EdgePosition.LEFT)), action = { activity.moveEdgeBox(id, EdgePosition.LEFT) })
                EdgeBoxMenuAction.MOVE_RIGHT -> OmarchyMenuEntry(NerdGlyph.RIGHT, context.getString(R.string.move_to, edgeLabel(EdgePosition.RIGHT)), action = { activity.moveEdgeBox(id, EdgePosition.RIGHT) })
                EdgeBoxMenuAction.ADD_APPLICATION -> OmarchyMenuEntry(NerdGlyph.ADD, context.getString(R.string.add_application), action = { activity.showEdgeBoxAppPicker(id) })
                EdgeBoxMenuAction.EXPAND -> OmarchyMenuEntry(NerdGlyph.EXPAND, context.getString(R.string.expand), action = { activity.toggleEdgeBoxCompact(id) })
                EdgeBoxMenuAction.COLLAPSE -> OmarchyMenuEntry(NerdGlyph.COMPRESS, context.getString(R.string.collapse), action = { activity.toggleEdgeBoxCompact(id) })
                EdgeBoxMenuAction.SHOW_TITLE -> OmarchyMenuEntry(NerdGlyph.EYE, context.getString(R.string.show_title), action = { activity.toggleEdgeBoxTitle(id) })
                EdgeBoxMenuAction.HIDE_TITLE -> OmarchyMenuEntry(NerdGlyph.EYE_SLASH, context.getString(R.string.hide_title), action = { activity.toggleEdgeBoxTitle(id) })
                EdgeBoxMenuAction.SHOW_EXPAND_BUTTON -> OmarchyMenuEntry(NerdGlyph.EYE, context.getString(R.string.show_expand_button), action = { activity.toggleEdgeBoxExpandButton(id) })
                EdgeBoxMenuAction.HIDE_EXPAND_BUTTON -> OmarchyMenuEntry(NerdGlyph.EYE_SLASH, context.getString(R.string.hide_expand_button), action = { activity.toggleEdgeBoxExpandButton(id) })
                EdgeBoxMenuAction.REMOVE -> OmarchyMenuEntry(NerdGlyph.TRASH, context.getString(R.string.remove_box), action = { activity.confirmRemoveEdgeBox(id, box.name) })
            }
        }
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        lateinit var overlay: OmarchyMenuOverlay
        overlay = OmarchyMenuOverlay(
            context = context,
            rootEntries = entries,
            rootTitle = box.name,
            colors = OmarchyMenuOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = themeColor("lighter_background", 0xFF24283B.toInt()),
                selectedText = themeColor("accent", 0xFF7AA2F7.toInt()),
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            onDismissed = {
                if (omarchyMenu === overlay) omarchyMenu = null
                if (edgeBoxSettingsMenuId == id) edgeBoxSettingsMenuId = null
            },
        )
        omarchyMenu = overlay
        addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun refreshEdgeBoxSettingsMenu(id: String) {
        if (edgeBoxSettingsMenuId != id) return
        if (config.edgeBoxes.none { it.id == id }) {
            omarchyMenu?.close()
            return
        }
    }


    private val WEATHER_PLUGIN_ID = "io.github.ohm.demo.weather"
    private val CLOCK_PLUGIN_ID = "io.github.ohm.demo.clock"
    private val WEATHER_DOUBLE_TAP_WINDOW_MS = 400L

    private fun weatherPickerEntries(): List<OmarchyMenuEntry> {
        val snapshot = weatherController.currentState()
        fun unitEntry(unit: String, labelRes: Int) = OmarchyMenuEntry(
            icon = if (snapshot.unit == unit) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
            label = context.getString(labelRes),
            detail = snapshot.temperatureC
                ?.let { "${WeatherApi.displayTemperature(it, unit)}°" },
            action = {
                weatherController.setUnit(unit) { renderDesktop() }
                weatherPicker?.updateRootEntries(weatherPickerEntries())
            },
            staysOpen = true,
        )
        return listOf(
            OmarchyMenuEntry(
                icon = NerdGlyph.HOME,
                label = snapshot.city,
                action = {
                    weatherController.refresh { renderDesktop() }
                    weatherPicker?.updateRootEntries(weatherPickerEntries())
                },
                staysOpen = true,
            ),
            unitEntry("C", R.string.weather_unit_celsius),
            unitEntry("F", R.string.weather_unit_fahrenheit),
        )
    }

    private fun showWeatherCityPicker() {
        if (widgetEditing) setWidgetEditing(false)
        if (orbitalMenu != null || omarchyMenu != null || weatherPicker != null || weatherMap != null || clockMap != null) return
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        val accent = themeColor("accent", 0xFF7AA2F7.toInt())
        val overlay = OmarchyMenuOverlay(
            context = context,
            rootEntries = weatherPickerEntries(),
            rootTitle = context.getString(R.string.weather_picker_title),
            asyncSearch = { query, onResults ->
                weatherController.searchCities(query) { candidates ->
                    onResults(
                        candidates.map { candidate ->
                            OmarchyMenuEntry(
                                icon = NerdGlyph.SEARCH,
                                label = candidate.name,
                                detail = listOf(candidate.admin1, candidate.country)
                                    .filter(String::isNotBlank)
                                    .joinToString(", "),
                                action = {
                                    weatherController.applyCandidate(
                                        candidate,
                                        weatherController.currentState().unit,
                                    ) { renderDesktop() }
                                },
                            )
                        },
                    )
                }
            },
            colors = OmarchyMenuOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = themeColor("lighter_background", 0xFF24283B.toInt()),
                selectedText = accent,
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            onDismissed = { weatherPicker = null },
        ).also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        weatherPicker = overlay
        overlay.focusInput()
    }

    private fun showWeatherMap() {
        if (widgetEditing) setWidgetEditing(false)
        if (orbitalMenu != null || omarchyMenu != null || weatherPicker != null || weatherMap != null || clockMap != null) return
        val state = weatherController.currentState()
        val view = weatherMapController.viewSettings()
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        lateinit var overlay: WeatherMapOverlay
        overlay = WeatherMapOverlay(
            context = context,
            colors = WeatherMapOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                accent = themeColor("accent", 0xFF7AA2F7.toInt()),
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            shapePalette = omarchyTheme,
            cityName = state.city,
            cityInfo = weatherMapCityInfo(state),
            cityMetrics = weatherMapCityMetrics(state),
            initialLayer = view.layer,
            initialZoom = view.zoom,
            onViewChanged = { layer, zoom ->
                loadWeatherMap(overlay, state.latitude, state.longitude, layer, zoom)
            },
            onDismissed = { weatherMap = null },
        ).also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        weatherMap = overlay
        if (!WeatherMapController.isSupported) {
            overlay.showError(context.getString(R.string.weather_map_unsupported))
            return
        }
        loadWeatherMap(overlay, state.latitude, state.longitude, view.layer, view.zoom)
        weatherController.refreshIfStale {
            if (weatherMap === overlay && overlay.parent != null) {
                val refreshed = weatherController.currentState()
                overlay.updateCityInfo(
                    refreshed.city,
                    weatherMapCityInfo(refreshed),
                    weatherMapCityMetrics(refreshed),
                )
                renderDesktop()
            }
        }
    }

    private fun weatherMapCityInfo(state: WeatherWidgetState): String {
        val temperature = state.temperatureC?.let {
            "${WeatherApi.displayTemperature(it, state.unit)}°${state.unit}"
        }.orEmpty()
        val condition = state.conditionKey?.let {
            context.getString(WeatherWidgetController.conditionKeyToStringRes(it))
        }.orEmpty()
        if (temperature.isBlank() && condition.isBlank()) return ""
        return context.getString(R.string.weather_map_city_info, temperature, condition)
    }

    private fun weatherMapCityMetrics(state: WeatherWidgetState): String = buildList {
        state.apparentTemperatureC?.let {
            add("${context.getString(R.string.weather_map_feels)} ${WeatherApi.displayTemperature(it, state.unit)}°${state.unit}")
        }
        state.windSpeedKmh?.let {
            add("${context.getString(R.string.weather_map_layer_wind)} ${it.toInt()} km/h")
        }
        state.humidityPercent?.let {
            add("${context.getString(R.string.weather_map_layer_humidity)} $it%")
        }
    }.joinToString(" · ")

    private fun loadWeatherMap(
        overlay: WeatherMapOverlay,
        latitude: Double,
        longitude: Double,
        layer: String,
        zoom: Int,
    ) {
        if (weatherMap !== overlay || overlay.parent == null) return
        val requestGeneration = ++weatherMapRequestGeneration
        weatherMapController.renderMap(
            latitude,
            longitude,
            layer,
            zoom,
            onCacheMiss = {
                if (weatherMap === overlay && overlay.parent != null && requestGeneration == weatherMapRequestGeneration) {
                    overlay.showLoading()
                }
            },
        ) { result ->
            if (weatherMap !== overlay || overlay.parent == null || requestGeneration != weatherMapRequestGeneration) return@renderMap
            when (result) {
                is WeatherMapController.Result.Success -> overlay.showChart(result.chart)
                is WeatherMapController.Result.Failure ->
                    overlay.showError(context.getString(R.string.weather_map_error, result.message))
                WeatherMapController.Result.Unsupported ->
                    overlay.showError(context.getString(R.string.weather_map_unsupported))
            }
        }
    }

    private fun showClockMap() {
        if (widgetEditing) setWidgetEditing(false)
        if (orbitalMenu != null || omarchyMenu != null || weatherPicker != null || weatherMap != null || clockMap != null) return
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        lateinit var overlay: ClockMapOverlay
        overlay = ClockMapOverlay(
            context = context,
            colors = ClockMapOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                accent = themeColor("accent", 0xFF7AA2F7.toInt()),
                urgent = themeColor("urgent", 0xFFF7768E.toInt()),
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            shapePalette = omarchyTheme,
            controller = clockMapController,
            onDismissed = { clockMap = null },
            onRefreshRequested = { refreshClockMap(overlay) },
        ).also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        clockMap = overlay
        if (!ClockMapController.isSupported) {
            overlay.showError(context.getString(R.string.world_clock_map_unsupported))
        } else {
            refreshClockMap(overlay)
        }
    }

    private fun refreshClockMap(overlay: ClockMapOverlay) {
        if (clockMap !== overlay || overlay.parent == null) return
        overlay.showLoading()
        clockMapController.refresh { result ->
            if (clockMap !== overlay || overlay.parent == null) return@refresh
            when (result) {
                is ClockMapController.Result.Success -> overlay.showClocks(result.clocks)
                is ClockMapController.Result.ZoneOptions -> Unit
                is ClockMapController.Result.Failure -> overlay.showError(
                    context.getString(R.string.world_clock_map_error, result.message),
                )
                ClockMapController.Result.Unsupported -> overlay.showError(
                    context.getString(R.string.world_clock_map_unsupported),
                )
            }
        }
    }

    private var fluxMediaOverlay: OmarchyMenuOverlay? = null

    internal fun updateFluxMediaEntries(entries: List<OmarchyMenuEntry>) {
        fluxMediaOverlay?.updateRootEntries(entries)
    }

    internal fun closeFluxMediaMenu() { fluxMediaOverlay?.close() }

    internal fun showFluxActionMenu(title: String, entries: List<OmarchyMenuEntry>, mediaView: Boolean = false,
                                    onCancelled: () -> Unit): Boolean {
        if (omarchyMenu != null || orbitalMenu != null) return false
        dismissCommandInput()
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        var chosen = false
        lateinit var overlay: OmarchyMenuOverlay
        overlay = OmarchyMenuOverlay(
            context = context,
            rootEntries = entries.map { entry -> entry.copy(action = {
                if (!mediaView) chosen = true
                entry.action?.invoke()
            }) },
            rootTitle = title,
            colors = OmarchyMenuOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = themeColor("lighter_background", 0xFF24283B.toInt()),
                selectedText = themeColor("accent", 0xFF7AA2F7.toInt()),
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            onDismissed = {
                if (omarchyMenu === overlay) omarchyMenu = null
                if (fluxMediaOverlay === overlay) fluxMediaOverlay = null
                // The overlay runs the chosen action after its dismissal callback.
                post { if (mediaView || !chosen) onCancelled() }
            },
        )
        omarchyMenu = overlay
        if (mediaView) fluxMediaOverlay = overlay
        addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.post { overlay.requestFocus() }
        return true
    }

    internal fun showPluginExplorer(
        section: ExplorerSection,
        callbacks: OwlPluginExplorerOverlay.Callbacks,
    ) {
        if (widgetEditing) setWidgetEditing(false)
        dismissCommandInput()
        pluginExplorer?.close()
        val themeSlug = omarchyTheme?.name?.trim()?.lowercase()?.replace(Regex("\\s+"), "-")
        val wrapped = object : OwlPluginExplorerOverlay.Callbacks by callbacks {
            override fun onDismissed() {
                pluginExplorer = null
                callbacks.onDismissed()
            }
        }
        val overlay = OwlPluginExplorerOverlay(
            context = context,
            initialSection = section,
            themeSlug = themeSlug,
            panelOpacity = settings.settingsPanelOpacity,
            callbacks = wrapped,
        )
        pluginExplorer = overlay
        addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay.post { overlay.requestFocus() }
    }

    internal fun refreshFluxMenu() {
        omarchyMenu?.refreshDynamicEntries()
    }

    private fun showOmarchyLauncherMenu(trigger: OmarchyMenuOpenTrigger = OmarchyMenuOpenTrigger.LOGO_TAP) {
        if (widgetEditing) setWidgetEditing(false)
        if (orbitalMenu != null || omarchyMenu != null) return
        dismissCommandInput()
        val activity = context as? MainActivity ?: return
        var appEntries = apps.ifEmpty { AppCatalog.query(context) }.map { appMenuEntry(it) }
        val syncedTheme = omarchyTheme
        val notSynced = context.getString(R.string.menu_not_synced)
        val omarchyChildren: () -> List<OmarchyMenuEntry> = { buildList {
            val securePeer = activity.secureLinkPeer
            val peer = settings.omarchyPeer
            if (securePeer != null) {
                val canReadThemes = "themes.read" in securePeer.grants
                add(OmarchyMenuEntry(
                    NerdGlyph.LINK,
                    "${securePeer.desktopName} (${securePeer.host})",
                    detail = if (canReadThemes) "mTLS · temas" else "mTLS",
                    action = activity::openSecureLink,
                ))
                if (canReadThemes) {
                    add(OmarchyMenuEntry(NerdGlyph.SYNC, context.getString(R.string.menu_sync_style), action = activity::syncStyleFromSecureLink))
                    add(OmarchyMenuEntry(NerdGlyph.THEME, "Temas de Omarchy PC", action = activity::showSecureOmarchyThemes))
                }
            }
            if (peer != null) {
                val spanish = resources.configuration.locales[0].language == "es"
                add(OmarchyMenuEntry(NerdGlyph.LINK, "Omarchy Link (${peer.host})", detail = activity.httpLinkStatusText(), action = activity::retryOmarchyLink))
                if (securePeer == null || "themes.read" !in securePeer.grants) {
                    add(OmarchyMenuEntry(NerdGlyph.SYNC, context.getString(R.string.menu_sync_style), action = activity::syncStyleFromOmarchy))
                }
                if (!BuildConfig.PLAY_STORE_DISTRIBUTION) add(OmarchyMenuEntry(NerdGlyph.SYNC,
                    if (spanish) "Sincronizar portapapeles" else "Synchronize clipboard",
                    detail = if (settings.omarchyClipboardSyncEnabled) {
                        if (spanish) "Activado" else "Enabled"
                    } else if (spanish) "Desactivado" else "Disabled", action = activity::showOmarchyClipboardConsent))
            }
            if (activity.hasLinkedOmarchyPeer() && PeerActionPolicy.supports(
                    PeerTransport.OMARCHY_LINK, PeerAction.SEND_TEXT, BuildConfig.PLAY_STORE_DISTRIBUTION)) {
                add(OmarchyMenuEntry(NerdGlyph.LINK, context.getString(R.string.peer_share_title), action = activity::shareTextWithPeer))
            }
            if (securePeer == null) {
                add(OmarchyMenuEntry(NerdGlyph.LINK, context.getString(R.string.link_qr_title), action = activity::openSecureLink))
            }
            if (!BuildConfig.PLAY_STORE_DISTRIBUTION || securePeer == null) {
                add(OmarchyMenuEntry(NerdGlyph.CAMERA, if (BuildConfig.PLAY_STORE_DISTRIBUTION) "Conectar enlace HTTP manual" else context.getString(R.string.menu_read_qr), action = { activity.readOmarchyQr() }))
            }
            addAll(activity.fluxMenuEntries())
            if (peer != null) {
                add(OmarchyMenuEntry(NerdGlyph.TRASH, "Desconectar enlace HTTP", action = activity::disconnectOmarchyPeer))
            }
            add(OmarchyMenuEntry(NerdGlyph.DOWN, context.getString(R.string.menu_install_omarchy_link), action = { activity.openOmarchyLinkInstallationPage() }))
            if (!BuildConfig.PLAY_STORE_DISTRIBUTION) {
                add(OmarchyMenuEntry(NerdGlyph.BLUETOOTH, context.getString(R.string.menu_bluetooth), action = { activity.scanOmarchyBluetooth() }))
                add(OmarchyMenuEntry(NerdGlyph.QR, context.getString(R.string.menu_show_qr), action = { activity.showOmarchyQr() }))
            }
        } }
        fun buildEntries(): List<OmarchyMenuEntry> = listOf(
            OmarchyMenuEntry(NerdGlyph.APPS, context.getString(R.string.menu_apps), childrenProvider = { appEntries }),
            OmarchyMenuEntry(
                NerdGlyph.STYLE,
                context.getString(R.string.menu_style),
                children = listOf(
                    OmarchyMenuEntry(
                        NerdGlyph.THEME,
                        context.getString(R.string.menu_theme),
                        detail = syncedTheme?.name ?: notSynced,
                        action = activity::showOmarchyThemeSelector,
                    ),
                    OmarchyMenuEntry(
                        NerdGlyph.IMAGE,
                        context.getString(R.string.menu_background),
                        detail = syncedTheme?.desktopBackground?.path ?: syncedTheme?.background?.name ?: notSynced,
                        action = activity::showOmarchyBackgroundSelector,
                    ),
                    OmarchyMenuEntry(
                        NerdGlyph.TUNE,
                        context.getString(R.string.menu_theme_background_color),
                        detail = settings.widgetTextColorRole ?: context.getString(R.string.menu_theme_background_reset),
                        action = activity::showWidgetTextColorPicker,
                    ),
                    OmarchyMenuEntry(
                        NerdGlyph.SYNC,
                        context.getString(R.string.menu_sync_style),
                        action = activity::syncStyleFromOmarchy,
                    ),
                ),
            ),
            OmarchyMenuEntry(
                NerdGlyph.TUNE,
                context.getString(R.string.menu_personalize),
                children = listOf(
                    OmarchyMenuEntry(
                        NerdGlyph.EDIT,
                        context.getString(if (widgetEditing) R.string.menu_exit_edit else R.string.menu_edit_widgets),
                        action = { setWidgetEditing(!widgetEditing) },
                    ),
                    OmarchyMenuEntry(NerdGlyph.DESKTOP, context.getString(R.string.menu_desktop), action = { activity.showDesktopSettings(desktopIndex) }),
                    OmarchyMenuEntry(
                        NerdGlyph.DESKTOP,
                        context.getString(R.string.menu_desktops),
                        children = buildList {
                            add(OmarchyMenuEntry(NerdGlyph.LEFT, context.getString(R.string.menu_add_left), action = { activity.addDesktop(desktopIndex, desktopIndex) }))
                            add(OmarchyMenuEntry(NerdGlyph.RIGHT, context.getString(R.string.menu_add_right), action = { activity.addDesktop(desktopIndex + 1, desktopIndex) }))
                            add(OmarchyMenuEntry(NerdGlyph.TUNE, context.getString(R.string.menu_adjust), action = { activity.showDesktopSettings(desktopIndex) }))
                            if (config.desktops.size > 1) add(OmarchyMenuEntry(NerdGlyph.TRASH, context.getString(R.string.menu_delete), action = { activity.deleteDesktop(desktopIndex) }))
                        },
                    ),
                    OmarchyMenuEntry(
                        NerdGlyph.LEFT,
                        context.getString(R.string.left_page_title),
                        detail = leftPageLabel(settings.leftPageMode),
                        children = LeftPageMode.entries.map { mode ->
                            OmarchyMenuEntry(
                                if (settings.leftPageMode == mode) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
                                leftPageLabel(mode),
                                action = { activity.setLeftPageMode(mode) },
                            )
                        },
                    ),
                    OmarchyMenuEntry(NerdGlyph.SETTINGS, context.getString(R.string.menu_launcher), action = { activity.showLauncherSettings() }),
                    *(if (OmiFeaturePolicy.ENABLED) arrayOf(
                        OmarchyMenuEntry(
                            NerdGlyph.SMILE,
                            context.getString(R.string.menu_omi),
                            childrenProvider = {
                                listOf(
                                    OmarchyMenuEntry(
                                        if (settings.omiVisible) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
                                        context.getString(R.string.omi_show_widget),
                                        action = {
                                            activity.setOmiVisible(!settings.omiVisible)
                                        },
                                        staysOpen = true,
                                    ),
                                    OmarchyMenuEntry(
                                        NerdGlyph.BELL,
                                        context.getString(R.string.omi_badge_style),
                                        detail = when (settings.omiBadgeStyle) {
                                            OmiBadgePolicy.STYLE_DOT -> context.getString(R.string.omi_badge_dot)
                                            OmiBadgePolicy.STYLE_NONE -> context.getString(R.string.omi_badge_none)
                                            else -> context.getString(R.string.omi_badge_balloon)
                                        },
                                        childrenProvider = {
                                            listOf(
                                                OmarchyMenuEntry(
                                                    if (settings.omiBadgeStyle == OmiBadgePolicy.STYLE_BALLOON) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
                                                    context.getString(R.string.omi_badge_balloon),
                                                    action = { activity.setOmiBadgeStyle(OmiBadgePolicy.STYLE_BALLOON) },
                                                    staysOpen = true,
                                                ),
                                                OmarchyMenuEntry(
                                                    if (settings.omiBadgeStyle == OmiBadgePolicy.STYLE_DOT) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
                                                    context.getString(R.string.omi_badge_dot),
                                                    action = { activity.setOmiBadgeStyle(OmiBadgePolicy.STYLE_DOT) },
                                                    staysOpen = true,
                                                ),
                                                OmarchyMenuEntry(
                                                    if (settings.omiBadgeStyle == OmiBadgePolicy.STYLE_NONE) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE,
                                                    context.getString(R.string.omi_badge_none),
                                                    action = { activity.setOmiBadgeStyle(OmiBadgePolicy.STYLE_NONE) },
                                                    staysOpen = true,
                                                ),
                                            )
                                        },
                                    ),
                                )
                            },
                        ),
                    ) else emptyArray()),
                ),
            ),

            OmarchyMenuEntry(
                NerdGlyph.ADD,
                context.getString(R.string.menu_add),
                children = buildList {
                    add(OmarchyMenuEntry(NerdGlyph.WIDGETS, context.getString(R.string.menu_android_widget), action = { activity.showSystemWidgetPicker(desktopIndex) }))
                    add(OmarchyMenuEntry(NerdGlyph.WIDGETS, context.getString(R.string.menu_owl_widgets), action = { activity.showOwlWidgetPicker(desktopIndex) }))
                    add(OmarchyMenuEntry(NerdGlyph.PUZZLE, context.getString(R.string.menu_plugin), action = { activity.showPluginPicker(desktopIndex) }))
                    add(OmarchyMenuEntry(NerdGlyph.BELL, context.getString(R.string.omarchy_notify), action = { activity.addOmarchyNotifyWidget(desktopIndex) }))
                    if (kalmeInstalled) {
                        add(OmarchyMenuEntry(NerdGlyph.BELL, "Kalme · Escudo de llamadas", action = { activity.addKalmeWidget(desktopIndex) }))
                    }
                    if (!BuildConfig.PLAY_STORE_DISTRIBUTION)
                        add(OmarchyMenuEntry(NerdGlyph.DESKTOP, "Omi · Herdr", action = { activity.addHerdrWidget(desktopIndex) }))
                },
            ),
            *(if (kalmeInstalled) arrayOf(
                OmarchyMenuEntry(
                    NerdGlyph.BELL,
                    "Kalme",
                    detail = kalmeSummary?.let { s ->
                        if (s.screeningActive) "Activo · ${s.blockedToday} hoy" else "Inactivo"
                    } ?: "Llamadas",
                    childrenProvider = {
                        listOf(
                            OmarchyMenuEntry(
                                NerdGlyph.BELL,
                                "Abrir Kalme",
                                detail = kalmeSummary?.let { s ->
                                    if (s.screeningActive) "Escudo activo (${s.blockedToday} hoy)" else "Escudo inactivo"
                                },
                                action = { activity.openKalme(OhmKalmeContract.ACTION_OPEN_HOME) },
                            ),
                            OmarchyMenuEntry(
                                NerdGlyph.SEARCH,
                                "Buscar número",
                                action = { activity.openKalme(OhmKalmeContract.ACTION_LOOKUP_NUMBER) },
                            ),
                            OmarchyMenuEntry(
                                NerdGlyph.TRASH,
                                "Llamadas bloqueadas",
                                detail = kalmeSummary?.let { "${it.blockedWeek} esta semana" },
                                action = { activity.openKalme(OhmKalmeContract.ACTION_OPEN_RECENT_BLOCKED) },
                            ),
                            OmarchyMenuEntry(
                                NerdGlyph.TUNE,
                                "Ajustes de filtro",
                                action = { activity.openKalme(OhmKalmeContract.ACTION_OPEN_SETTINGS) },
                            ),
                            OmarchyMenuEntry(
                                NerdGlyph.WIDGETS,
                                "Agregar widget al escritorio",
                                action = { activity.addKalmeWidget(desktopIndex) },
                            ),
                        )
                    },
                ),
            ) else emptyArray()),
            OmarchyMenuEntry(
                NerdGlyph.LINK,
                context.getString(R.string.menu_omarchy),
                children = omarchyChildren(),
                childrenProvider = omarchyChildren,
            ),
            OmarchyMenuEntry(
                NerdGlyph.SETTINGS,
                context.getString(R.string.menu_system),
                children = buildList {
                    add(OmarchyMenuEntry(NerdGlyph.PUZZLE, context.getString(R.string.menu_plugins), action = { activity.showPluginManager() }))
                    if (OmarchySystemMenuPolicy.showDefaultLauncherShortcut(activity.isDefaultLauncher())) {
                        add(OmarchyMenuEntry(NerdGlyph.HOME, context.getString(R.string.menu_home_launcher), action = { activity.requestDefaultLauncher() }))
                    }
                    if (!BuildConfig.PLAY_STORE_DISTRIBUTION && OmarchySystemMenuPolicy.showNotificationAccessShortcut(notificationListenerEnabled())) {
                        add(OmarchyMenuEntry(NerdGlyph.BELL, context.getString(R.string.menu_notification_access), action = { activity.openNotificationAccessSettings() }))
                    }
                    if (!BuildConfig.PLAY_STORE_DISTRIBUTION) {
                        add(OmarchyMenuEntry(NerdGlyph.HAND, context.getString(R.string.menu_gestures), action = { activity.openAccessibilitySettings() }))
                        add(OmarchyMenuEntry(NerdGlyph.STORAGE, context.getString(R.string.menu_storage), action = { activity.requestPublicStorageAccess() }))
                    }
                },
            ),
        )
        val entries = buildEntries()
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        val muted = themeColor("muted", 0xFF565F89.toInt())
        val accent = themeColor("accent", 0xFF7AA2F7.toInt())
        val overlay = OmarchyMenuOverlay(
            context = context,
            rootEntries = entries,
            searchEntries = appEntries,
            colors = OmarchyMenuOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = themeColor("lighter_background", 0xFF24283B.toInt()),
                selectedText = accent,
                muted = muted,
            ),
            onDismissed = {
                omarchyMenu = null
                omarchyMenuApps = null
            },
        ).also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        omarchyMenu = overlay
        omarchyMenuApps = {
            // The Apps submenu reads the same list through its childrenProvider.
            appEntries = apps.map { appMenuEntry(it) }
            appEntries
        }
        activity.refreshAppsNow()
        if (OmarchyMenuInputPolicy.focusInput(trigger)) overlay.focusInput()
        else overlay.post { overlay.requestFocus() }
    }

    private fun leftPageLabel(mode: LeftPageMode): String = context.getString(
        when (mode) {
            LeftPageMode.OHM_FEED -> R.string.left_page_feed
            LeftPageMode.GOOGLE_APP -> R.string.left_page_google_app
            LeftPageMode.DISABLED -> R.string.left_page_disabled
        },
    )

    private fun showAppsSearchMenu() {
        showAppListMenu(
            rootTitle = context.getString(R.string.search_apps),
            entries = { apps.ifEmpty { AppCatalog.query(context) } },
            focusInput = true,
            showFavoriteToggle = true,
        )
    }

    private fun showFavoriteAppsMenu(focusInput: Boolean) {
        showAppListMenu(
            rootTitle = context.getString(R.string.bar_fav_apps),
            entries = { FavoritesConfigEditor.resolve(favoriteKeys, apps.ifEmpty { AppCatalog.query(context) }) },
            focusInput = focusInput,
            showFavoriteToggle = false,
            allowReorder = true,
            emptyEntry = OmarchyMenuEntry(
                icon = NerdGlyph.APPS,
                label = context.getString(R.string.favorites_empty_action),
                action = ::showAppsSearchMenu,
            ),
        )
    }

    private fun appMenuEntry(app: InstalledApp, showFavoriteToggle: Boolean = false): OmarchyMenuEntry {
        val key = "${app.packageName}/${app.activityName}"
        return OmarchyMenuEntry(
            icon = NerdGlyph.APPS,
            label = app.label,
            detail = app.packageName,
            action = { AppCatalog.launch(context, app) },
            iconKey = key,
            iconLoader = { AppCatalog.icon(context, app) },
            cachedIconLoader = { AppCatalog.cachedIcon(context, app) },
            trailingIcon = if (showFavoriteToggle) ({
                if (favoriteKeys.contains(key)) NerdGlyph.STAR else NerdGlyph.STAR_EMPTY
            }) else null,
            trailingContentDescription = if (showFavoriteToggle) ({
                context.getString(
                    if (favoriteKeys.contains(key)) R.string.favorite_remove else R.string.favorite_add,
                )
            }) else null,
            trailingAction = if (showFavoriteToggle) ({ toggleFavorite(key) }) else null,
        )
    }

    private fun showAppListMenu(
        rootTitle: String,
        entries: () -> List<InstalledApp>,
        focusInput: Boolean,
        showFavoriteToggle: Boolean,
        allowReorder: Boolean = false,
        emptyEntry: OmarchyMenuEntry? = null,
    ) {
        if (widgetEditing) setWidgetEditing(false)
        if (orbitalMenu != null || omarchyMenu != null) return
        dismissCommandInput()
        val menuEntries = { entries().map { appMenuEntry(it, showFavoriteToggle) } }
        val appEntries = menuEntries()
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        val activity = context as? MainActivity ?: return
        val originalSoftInputMode = activity.window.attributes.softInputMode
        activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        lateinit var overlay: OmarchyMenuOverlay
        overlay = OmarchyMenuOverlay(
            context = context,
            rootEntries = appEntries,
            searchEntries = appEntries,
            rootTitle = rootTitle,
            mode = OmarchyMenuMode.APPS_ONLY,
            emptyEntry = emptyEntry,
            colors = OmarchyMenuOverlay.Colors(
                background = themeColor("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = alphaColor(foreground, 0x66),
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = themeColor("lighter_background", 0xFF24283B.toInt()),
                selectedText = themeColor("accent", 0xFF7AA2F7.toInt()),
                muted = themeColor("muted", 0xFF565F89.toInt()),
            ),
            onEntriesReordered = if (allowReorder) ({ reordered ->
                reorderFavorites(reordered.mapNotNull(OmarchyMenuEntry::iconKey))
            }) else null,
            onDismissed = {
                activity.window.setSoftInputMode(originalSoftInputMode)
                if (omarchyMenu === overlay) {
                    omarchyMenu = null
                    omarchyMenuApps = null
                }
            },
        )
        omarchyMenu = overlay
        omarchyMenuApps = menuEntries
        activity.refreshAppsNow()
        addView(overlay, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (focusInput) overlay.focusInput()
        else overlay.post { overlay.requestFocus() }
    }

    private fun toggleFavorite(key: String) {
        favoriteKeys = FavoritesConfigEditor.toggle(favoriteKeys, key)
        submitDrawerApps()
        renderFavorites()
        val snapshot = favoriteKeys
        favoritesWriter.execute {
            runCatching { ConfigStorage.writeActiveFavorites(snapshot) }
                .onFailure { error -> post { showConfigError(error.message.orEmpty()) } }
        }
    }

    private fun reorderFavorites(visibleOrder: List<String>) {
        favoriteKeys = FavoritesConfigEditor.reorderVisible(favoriteKeys, visibleOrder)
        submitDrawerApps()
        renderFavorites()
        val snapshot = favoriteKeys
        favoritesWriter.execute {
            runCatching { ConfigStorage.writeActiveFavorites(snapshot) }
                .onFailure { error -> post { showConfigError(error.message.orEmpty()) } }
        }
    }

    fun showOmarchyThemeSelector(
        catalog: OmarchyThemeCatalog,
        previewLoader: (OmarchyThemeChoice) -> ByteArray?,
        onApply: (OmarchyThemeChoice) -> Unit,
    ) {
        themeSelector?.close()
        val foreground = themeColor("foreground", 0xFFC0CAF5.toInt())
        val background = themeColor("background", 0xFF1A1B26.toInt())
        lateinit var selector: OmarchyThemeSelectorOverlay
        selector = OmarchyThemeSelectorOverlay(
            context = context,
            catalog = catalog,
            colors = OmarchyThemeSelectorOverlay.Colors(
                foreground = foreground,
                background = background,
                scrim = alphaColor(themeColor("dark_background", 0xFF16161E.toInt()), 0xD9),
                selectedBorder = themeColor("accent", 0xFF7AA2F7.toInt()),
                unselectedBorder = alphaColor(foreground, 0x47),
            ),
            previewLoader = previewLoader,
            onApply = { choice ->
                selector.close()
                onApply(choice)
            },
            onDismissed = { if (themeSelector === selector) themeSelector = null },
        )
        themeSelector = selector
        addView(selector, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun notificationListenerEnabled(): Boolean {
        val enabled = android.provider.Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        val component = "${context.packageName}/${context.packageName}.OhmNotificationListenerService"
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    private fun showOrbital(
        actions: List<OrbitalAction>,
        backgroundAlpha: Int = 0xD9,
        dismissOnBackgroundTap: Boolean = true,
        edgeBoxMenuId: String? = null,
        anchorX: Float? = null,
        anchorY: Float? = null,
        closeAtRelease: Boolean = false,
    ) {
        if (orbitalMenu != null || omarchyMenu != null) return
        orbitalMenu = OrbitalActionMenu(
            context = context,
            actions = actions,
            accent = themeColor("accent", 0xFF66E0FF.toInt()),
            backgroundAlpha = backgroundAlpha,
            dismissOnBackgroundTap = dismissOnBackgroundTap,
            anchorX = anchorX,
            anchorY = anchorY,
            closeAtRelease = closeAtRelease,
            onDismissed = {
                orbitalMenu = null
                if (edgeBoxSettingsMenuId == edgeBoxMenuId) edgeBoxSettingsMenuId = null
            },
        ).also { addView(it, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
    }

    private fun label(text: String, size: Float, color: Int) = TextView(context).apply {
        this.text = text
        textSize = (size * settings.textScale).toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(5), dp(8), dp(5))
    }

    private fun rounded(fill: Int, radius: Float, stroke: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = surfaceRadius(radius)
        setStroke(dp(1), stroke)
    }

    private fun surfaceRadius(requestedPx: Float): Float =
        OmarchyThemeShapeState.surfaceRadiusPx(requestedPx, resources.displayMetrics.density)

    private fun themeColor(role: String, fallback: Int): Int = OmarchyUiTheme.color(role, fallback)

    private fun widgetTextColor(fallback: Int): Int = OmarchyUiTheme.widgetTextColor(fallback)

    private fun alphaColor(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    private fun startThemeTransition(value: LauncherSettings, target: OmarchyThemePalette?) {
        clearThemeTransition()
        val generation = ++themeTransitionGeneration
        themeTransitionTarget = target
        pendingThemeSettings = value
        animate()
            .alpha(THEME_TRANSITION_MID_ALPHA)
            .setDuration(THEME_TRANSITION_OUT_MILLIS)
            .withEndAction {
                if (generation != themeTransitionGeneration) return@withEndAction
                val pending = pendingThemeSettings ?: value
                applySettingsNow(pending, target)
                animate()
                    .alpha(1f)
                    .setDuration(THEME_TRANSITION_IN_MILLIS)
                    .withEndAction {
                        if (generation == themeTransitionGeneration) {
                            themeTransitionTarget = null
                            pendingThemeSettings = null
                        }
                    }
                    .start()
            }
            .start()
    }

    private fun clearThemeTransition() {
        themeTransitionGeneration++
        animate().cancel()
        alpha = 1f
        themeTransitionTarget = null
        pendingThemeSettings = null
    }

    private fun parseColor(value: String, fallback: Int): Int =
        runCatching { Color.parseColor(value) }.getOrDefault(fallback)

    private fun edgeLabel(edge: EdgePosition): String = context.getString(
        when (edge) {
            EdgePosition.TOP -> R.string.edge_top
            EdgePosition.BOTTOM -> R.string.edge_bottom
            EdgePosition.LEFT -> R.string.edge_left
            EdgePosition.RIGHT -> R.string.edge_right
        },
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == VISIBLE) {
            updateClocks()
            scheduleNextClockTick()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            updateClocks()
            scheduleNextClockTick()
            videoWallpaper?.takeIf { it.visibility == VISIBLE && !it.isPlaying }?.start()
        } else {
            clockHandler.removeCallbacks(clockTick)
            videoWallpaper?.takeIf { it.isPlaying }?.pause()
        }
    }

    override fun onDetachedFromWindow() {
        clearThemeTransition()
        clockHandler.removeCallbacks(clockTick)
        releaseVideoWallpaper()
        favoritesWriter.shutdownNow()
        wallpaperDecoder.shutdownNow()
        super.onDetachedFromWindow()
    }

    private companion object {
        val VIDEO_BACKGROUND_EXTENSIONS = setOf("mp4", "webm", "mkv", "m4v", "mov", "avi")
        const val THEME_TRANSITION_OUT_MILLIS = 90L
        const val THEME_TRANSITION_IN_MILLIS = 170L
        const val THEME_TRANSITION_MID_ALPHA = 0.65f
    }
}

/**
 * Wraps any desktop widget so holding a stationary finger triggers edit mode even when an inner
 * child view (e.g. an OWL widget's clickable root, Button, Canvas, or AppWidgetHostView) consumes
 * ACTION_DOWN. Moving past touchSlop cancels the timer so taps, drags, and scrolls inside the
 * widget keep working untouched.
 */
private class WidgetLongPressHost(
    context: Context,
    private val onLongPress: () -> Unit,
) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val timeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var fired = false
    private val trigger = Runnable {
        if (!tracking) return@Runnable
        fired = true
        tracking = false
        val now = android.os.SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        onLongPress()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                fired = false
                tracking = true
                downX = ev.x
                downY = ev.y
                removeCallbacks(trigger)
                postDelayed(trigger, timeoutMs)
            }
            MotionEvent.ACTION_MOVE -> {
                if (tracking && kotlin.math.hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > touchSlop) {
                    tracking = false
                    removeCallbacks(trigger)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                tracking = false
                removeCallbacks(trigger)
                if (fired) {
                    fired = false
                    return true
                }
            }
        }
        return if (fired) true else super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        tracking = false
        fired = false
        removeCallbacks(trigger)
        super.onDetachedFromWindow()
    }
}

private object DrawerIconLoader {
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        2,
        2,
        30L,
        java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
    ) { task ->
        Thread(task, "ohm-drawer-icons").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.apply { allowCoreThreadTimeOut(true) }

    fun bind(context: Context, imageView: ImageView, app: InstalledApp) {
        val key = "${app.packageName}/${app.activityName}"
        imageView.tag = key
        val cached = AppCatalog.cachedIcon(context, app)
        if (cached != null) {
            imageView.setImageDrawable(cached)
            return
        }
        imageView.setImageDrawable(null)
        val appContext = context.applicationContext
        executor.execute {
            val loaded = AppCatalog.icon(appContext, app)
            imageView.post {
                if (imageView.tag == key) {
                    imageView.setImageDrawable(loaded)
                }
            }
        }
    }
}

private class AppAdapter(
    private val context: Context,
    private val onClick: (InstalledApp) -> Unit,
    private val onLongClick: (InstalledApp, View) -> Boolean,
) : RecyclerView.Adapter<AppAdapter.Holder>() {
    private var apps: List<InstalledApp> = emptyList()
    private var favorites: Set<String> = emptySet()

    fun submit(value: List<InstalledApp>, favoriteKeys: List<String>, iconsChanged: Boolean = false) {
        val nextFavorites = favoriteKeys.toSet()
        if (apps == value && favorites == nextFavorites && !iconsChanged) return
        apps = value
        favorites = nextFavorites
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(4, 10, 4, 10)
        }
        val icon = ImageView(context)
        val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
            maxLines = 2
        }
        column.addView(icon, LinearLayout.LayoutParams(58.dp(context), 58.dp(context)))
        column.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return Holder(column, icon, label)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps[position]
        holder.label.setTextColor(OmarchyUiTheme.color("foreground", Color.WHITE))
        holder.label.text = app.label
        holder.itemView.isSelected = favorites.contains("${app.packageName}/${app.activityName}")
        DrawerIconLoader.bind(context, holder.icon, app)
        holder.itemView.setOnClickListener { onClick(app) }
        holder.itemView.setOnLongClickListener { onLongClick(app, holder.itemView) }
    }

    override fun getItemCount(): Int = apps.size

    class Holder(view: View, val icon: ImageView, val label: TextView) : RecyclerView.ViewHolder(view)
}

private class EdgeBoxAppPickerAdapter(
    private val context: Context,
    private val onSelectionChanged: () -> Unit,
) : RecyclerView.Adapter<EdgeBoxAppPickerAdapter.Holder>() {
    private var apps: List<InstalledApp> = emptyList()
    private var selection = EdgeBoxAppSelection(emptyList())

    fun submit(value: List<InstalledApp>, selection: EdgeBoxAppSelection) {
        apps = value
        this.selection = selection
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12.dp(context), 6.dp(context), 8.dp(context), 6.dp(context))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 64.dp(context))
        }
        val icon = ImageView(context).apply { setPadding(4.dp(context), 4.dp(context), 4.dp(context), 4.dp(context)) }
        val label = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
        }
        val check = TextView(context).apply {
            typeface = NerdFont.load(context)
            textSize = 22f
            gravity = Gravity.CENTER
            contentDescription = context.getString(R.string.confirm_selection)
        }
        row.addView(icon, LinearLayout.LayoutParams(52.dp(context), 52.dp(context)))
        row.addView(label, LinearLayout.LayoutParams(0, 58.dp(context), 1f))
        row.addView(check, LinearLayout.LayoutParams(52.dp(context), 52.dp(context)))
        return Holder(row, icon, label, check)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps[position]
        val selected = selection.isSelected(app)
        holder.label.setTextColor(OmarchyUiTheme.color("foreground", Color.WHITE))
        holder.label.text = app.label
        DrawerIconLoader.bind(context, holder.icon, app)
        holder.check.text = if (selected) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE
        val accent = OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt())
        holder.check.setTextColor(if (selected) accent else OmarchyUiTheme.color("muted", 0xFF74869A.toInt()))
        holder.itemView.setBackgroundColor(if (selected) (accent and 0x00FFFFFF) or 0x33000000 else Color.TRANSPARENT)
        holder.itemView.setOnClickListener {
            val changedPosition = holder.adapterPosition
            if (changedPosition == RecyclerView.NO_POSITION) return@setOnClickListener
            selection.toggle(app)
            notifyItemChanged(changedPosition)
            onSelectionChanged()
        }
    }

    override fun getItemCount(): Int = apps.size

    class Holder(view: View, val icon: ImageView, val label: TextView, val check: TextView) :
        RecyclerView.ViewHolder(view)
}

private class SimpleTextWatcher(private val changed: (String) -> Unit) : android.text.TextWatcher {
    override fun beforeTextChanged(source: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(source: CharSequence?, start: Int, before: Int, count: Int) = changed(source?.toString().orEmpty())
    override fun afterTextChanged(editable: android.text.Editable?) = Unit
}

private fun Int.dp(context: Context): Int = (this * context.resources.displayMetrics.density).toInt()
