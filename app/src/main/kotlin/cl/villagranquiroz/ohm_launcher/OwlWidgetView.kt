package cl.villagranquiroz.ohm_launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.isEmpty
import dev.omalauncher.widgets.lang.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Native Android-view host for OWL widgets; the language belongs to Omalauncher (see OwlWidgetProgram).
 *
 * Rendering reconciles: each render's node tree is matched against the views already shown ([OwlReconcile]) and
 * their props are rebound in place; only subtrees whose structure changed are built again, and never while a finger
 * is on the tile (that render waits for the finger to lift). Animated widgets (`time`) get a frame clock of at most
 * 60 ticks a second that runs only while the tile is shown and something reads `time`; `animate prop: …` eases a
 * node's opacity, rotation, scale, offset, value, color or background with a ValueAnimator.
 */
internal class OwlWidgetView(
    context: Context,
    private val id: String,
    private val columns: Int,
    private val rows: Int,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
    private val palette: (String) -> Int?,
) : FrameLayout(context) {
    constructor(context: Context) : this(context, "clock", 10, 3, palette = { 0xFFFFFFFF.toInt() })

    private val main = Handler(Looper.getMainLooper())
    private val widget = runCatching { OwlWidgetProgram.compile(OwlWidgetCatalog.loadSource(context, id)) }.getOrNull()
    private val runtime: OwlWidgetRuntime? = widget?.let { OwlWidgetRuntime(it.program, Platform()) }
    private val usesBattery = widget?.program?.globals?.any { it is Global.Source && it.kind == "android.battery" } == true
    private val animated = widget?.program?.animated == true
    private var active = false
    private var registered = false
    private var batteryLevel: Int? = null
    private var renderPosted = false
    private val renderTask = Runnable { renderPosted = false; if (active) render() }
    private var shownUnavailable = false
    private var screenDialog: AlertDialog? = null
    private val tile = Surface(inScreen = false)
    private var screen: Surface? = null
    /** Children a module builds through [OwlRenderContext.childView] while its createView runs. */
    private var collecting: ArrayList<Mounted>? = null
    private var mountingInScreen = false
    private var rootBackground: Any? = Unset
    private val renderContext = object : OwlRenderContext {
        override val context: Context get() = this@OwlWidgetView.context
        override val runtime: OwlWidgetRuntime get() = checkNotNull(this@OwlWidgetView.runtime)
        override val density: Float get() = resources.displayMetrics.density
        override fun dp(value: Double): Int = this@OwlWidgetView.dp(value)
        override fun color(value: Value?, fallback: String): Int = this@OwlWidgetView.color(value, fallback)
        override fun number(value: Value?, fallback: Double): Double = this@OwlWidgetView.number(value, fallback)
        override fun childView(node: OwlWidgetRuntime.Node): View {
            val sink = collecting
            collecting = null
            val mounted = try { mount(node, mountingInScreen) } finally { collecting = sink }
            sink?.add(mounted)
            return mounted.outer
        }
        override fun childParams(node: OwlWidgetRuntime.Node, vertical: Boolean): LinearLayout.LayoutParams = params(node, vertical)
        override fun requestRender() = this@OwlWidgetView.requestRender()
    }
    private var touchX = 0f
    private var touchY = 0f

    // ---- frame clock (animated widgets) ------------------------------------------------------------------------

    private var clockPosted = false
    private var clockPaused = false
    private var clockStart = 0L
    private var clockDue = 0L
    private var unreadTicks = 0
    private var animTime = 0.0
    private val frame = Choreographer.FrameCallback { now -> tick(now) }

    private fun startClock() {
        if (!animated || !active || clockPosted) return
        clockPaused = false
        clockPosted = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun stopClock() {
        if (clockPosted) Choreographer.getInstance().removeFrameCallback(frame)
        clockPosted = false
        clockStart = 0L
    }

    /** Upstream's FrameClock: a tick per 60 Hz frame (a frame up to a quarter tick early takes it); idle when unread. */
    private fun tick(now: Long) {
        clockPosted = false
        val r = runtime ?: return
        if (!active) return
        if (clockStart == 0L) { clockStart = now; clockDue = now }
        if (now >= clockDue - TICK_NANOS / 4) {
            clockDue = if (now - clockDue > TICK_NANOS) now + TICK_NANOS else clockDue + TICK_NANOS
            unreadTicks = if (r.timeRead) 0 else unreadTicks + 1
            r.timeRead = false
            animTime = (now - clockStart) / 1e9
            render()
        }
        // Nothing read `time` for three ticks: pause until something does (see Platform.animationTime).
        if (unreadTicks >= 3 && !r.timeRead) { clockPaused = true; unreadTicks = 0; return }
        if (!clockPosted) {
            clockPosted = true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    // ---- lifecycle ------------------------------------------------------------------------------------------------

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (active && intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                readBattery(intent)
                runtime?.batteryChanged()
            }
        }
    }

    init {
        contentDescription = "OWL · Omalauncher · $id"
        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (active && (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)) requestRender()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateActivity()
    }

    override fun onDetachedFromWindow() {
        stop()
        screenDialog?.dismiss()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateActivity()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) updateActivity() else stop()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { touchX = event.rawX; touchY = event.rawY }
        return super.onInterceptTouchEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        tile.track(event)
        val handled = super.dispatchTouchEvent(event)
        tile.afterTouch(event)
        return handled
    }

    private fun updateActivity() {
        if (!isAttachedToWindow || windowVisibility != VISIBLE || !isShown) {
            stop()
            return
        }
        if (active) return
        active = true
        if (usesBattery) {
            registered = true
            try {
                ContextCompat.registerReceiver(context, battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
                    ?.let(::readBattery)
            } catch (_: RuntimeException) {
                registered = false
                batteryLevel = null
            }
        }
        if (runtime == null) render() else runtime.start()
        startClock()
    }

    private fun stop() {
        if (!active) return
        active = false
        stopClock()
        runtime?.stop()
        tile.finishAnimations()
        screen?.finishAnimations()
        if (registered) {
            registered = false
            runCatching { context.unregisterReceiver(battery) }
        }
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        batteryLevel = if (scale > 0 && level in 0..scale) (100.0 * level / scale).roundToInt() else null
    }

    private fun requestRender() {
        if (renderPosted) return
        renderPosted = true
        main.post(renderTask)
    }

    // ---- rendering ---------------------------------------------------------------------------------------------

    private fun render() {
        if (renderPosted) { renderPosted = false; main.removeCallbacks(renderTask) }
        val tree = runtime?.let { runCatching { it.render() }.getOrNull() }
        if (tree == null) {
            if (!shownUnavailable || isEmpty()) {
                tile.clear()
                removeAllViews()
                addView(TextView(context).apply {
                    text = context.getString(R.string.owl_widget_unavailable)
                    setTextColor(palette("foreground") ?: 0xFFFFFFFF.toInt())
                })
                shownUnavailable = true
            }
            return
        }
        if (shownUnavailable) { removeAllViews(); shownUnavailable = false }
        val root = tile.group ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(widget?.program?.padding ?: 12.0)
            setPadding(pad, pad, pad, pad)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            if (widget?.program?.onTap != null) setOnClickListener { runtime.tapTile() }
            tile.group = this
            rootBackground = Unset
        }
        if (root.parent !== this) { removeAllViews(); addView(root, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        val tileRadius = dp(12.0).toFloat()
        val bgExpr = widget?.program?.background
        if (bgExpr != null) {
            val value = runCatching { val r = checkNotNull(runtime); r.eval(bgExpr, r.root, "background") }.getOrNull()
            if (value != rootBackground) {
                rootBackground = value
                root.background = backgroundDrawable(value, tileRadius) ?: defaultTileCardDrawable(tileRadius)
                root.invalidateOutline()
            }
        } else if (rootBackground !== DefaultTileCard) {
            rootBackground = DefaultTileCard
            root.background = defaultTileCardDrawable(tileRadius)
            root.invalidateOutline()
        }
        try {
            tile.show(tree)
        } catch (error: RuntimeException) {
            // A view that can't take the new props: report it and build the tile afresh once.
            runtime?.report("render: ${error.message ?: error.javaClass.simpleName}")
            tile.clear()
            tile.group = root
            runCatching { tile.show(tree) }
        }
        screen?.let { runCatching { fillScreen(it) } }
    }

    private fun fillScreen(surface: Surface) {
        val nodes = runtime?.let { runCatching { it.renderScreen() }.getOrNull() } ?: return
        surface.show(nodes)
    }

    private fun defaultTileCardDrawable(radius: Float): GradientDrawable {
        val bg = palette("background") ?: 0xFF1A1B26.toInt()
        val border = palette("border") ?: 0xFF414868.toInt()
        val effectiveRadius = if (OmarchyUiTheme.currentPalette?.hasSquareCorners == true) 0f else radius
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor((bg and 0x00FFFFFF) or (0xDC shl 24))
            cornerRadius = effectiveRadius
            setStroke(dp(1.0).coerceAtLeast(1), (border and 0x00FFFFFF) or (0x99 shl 24))
        }
    }

    private fun showScreen(open: Boolean) {
        if (!open) { screenDialog?.dismiss(); return }
        if (screenDialog?.isShowing == true) return
        val bg = palette("background") ?: 0xFF1A1B26.toInt()
        val fg = palette("foreground") ?: 0xFFC0CAF5.toInt()
        val accent = palette("accent") ?: 0xFF7AA2F7.toInt()
        val border = palette("border") ?: 0xFF414868.toInt()
        val surface = Surface(inScreen = true)
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16.0)
            setPadding(pad, pad, pad, pad)
        }
        surface.group = column
        val body = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) { touchX = event.rawX; touchY = event.rawY }
                surface.track(event)
                val handled = super.dispatchTouchEvent(event)
                surface.afterTouch(event)
                return handled
            }
        }
        body.addView(column)
        screen = surface
        fillScreen(surface)

        val dialogRoot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val corner = if (OmarchyUiTheme.currentPalette?.hasSquareCorners == true) 0f else dp(14.0).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor((bg and 0x00FFFFFF) or (0xF2 shl 24))
                cornerRadius = corner
                setStroke(dp(1.0).coerceAtLeast(1), (border and 0x00FFFFFF) or (0xBB shl 24))
            }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16.0), dp(14.0), dp(12.0), dp(10.0))
        }
        val titleView = TextView(context).apply {
            text = runtime?.screenTitle() ?: this@OwlWidgetView.id
            typeface = Typeface.MONOSPACE
            textSize = 15f
            setTextColor(fg)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            typeface = Typeface.MONOSPACE
            textSize = 16f
            setTextColor(accent)
            gravity = Gravity.CENTER
            setPadding(dp(10.0), dp(4.0), dp(10.0), dp(4.0))
            setOnClickListener { screenDialog?.dismiss() }
        }
        header.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(closeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val divider = View(context).apply {
            setBackgroundColor((border and 0x00FFFFFF) or (0x66 shl 24))
        }
        val scroller = ScrollView(context).apply {
            isFillViewport = true
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialogRoot.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialogRoot.addView(divider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1.0).coerceAtLeast(1)))
        dialogRoot.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        screenDialog = AlertDialog.Builder(context)
            .setView(dialogRoot)
            .setOnDismissListener {
                surface.clear()
                screen = null
                screenDialog = null
                runtime?.act("close", emptyList())
            }
            .create().also { dialog ->
                dialog.show()
                dialog.window?.apply {
                    setBackgroundDrawableResource(android.R.color.transparent)
                    val metrics = resources.displayMetrics
                    val w = (metrics.widthPixels * 0.90f).roundToInt()
                    val maxH = (metrics.heightPixels * 0.78f).roundToInt()
                    setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
                    dialogRoot.post {
                        if (dialogRoot.height > maxH) {
                            setLayout(w, maxH)
                        }
                    }
                }
            }
    }

    /** One place nodes are shown (the tile or its screen): the views mounted there and whether a finger is down. */
    private inner class Surface(val inScreen: Boolean) {
        var group: LinearLayout? = null
        val children = ArrayList<Mounted>()
        private var touching = false
        private var pending = false

        fun track(event: MotionEvent) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touching = true
        }

        fun afterTouch(event: MotionEvent) {
            val action = event.actionMasked
            if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return
            touching = false
            if (pending) { pending = false; requestRender() }
        }

        fun show(nodes: List<OwlWidgetRuntime.Node>) {
            val root = group ?: return
            if (touching && !OwlReconcile.updatesInPlace(children.map { it.node }, nodes)) {
                // A rebuild now would take the view from under the finger: wait for it to lift, but redraw (a Canvas
                // being dragged paints from the state its handlers just changed).
                pending = true
                children.forEach(::invalidateAll)
                return
            }
            mountingInScreen = inScreen
            reconcileChildren(root, children, nodes) { node, _ -> params(node, true) }
        }

        fun finishAnimations() = children.forEach(::finish)

        fun clear() {
            children.forEach(::dispose)
            children.clear()
            group?.removeAllViews()
            group = null
            pending = false
        }
    }

    /** A node as shown: its views (the content, and the scrolling wrapper or the same view) and its children's. */
    private inner class Mounted(var node: OwlWidgetRuntime.Node, val view: View, val outer: View, val inScreen: Boolean) {
        val children = ArrayList<Mounted>()
        val channels = HashMap<String, Channel>()
        /** Its own onDrag holds the finger: an animated offset follows it rather than easing. */
        var held = false
        var drawable: GradientDrawable? = null
        var tapWired = false
        var longWired = false
        var pointerWired = false
    }

    /** One animated property: what is shown now, where it is going, and the animator taking it there. */
    private class Channel(var shown: FloatArray, var target: FloatArray) {
        var animator: ValueAnimator? = null
    }

    private fun mount(node: OwlWidgetRuntime.Node, inScreen: Boolean): Mounted {
        val vertical = node.kind == "Column"
        val content: View
        var built: List<Mounted> = emptyList()
        when (node.kind) {
            "Column", "Row" -> content = if (node.kind == "Row" && node.props["wrap"]?.truthy == true) {
                OwlMediaFlowView(context, dp(number(node.props["gap"], 8.0)), node.props["align"]?.textOrNull(), node.props["justify"]?.textOrNull())
            } else LinearLayout(context).apply { orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL }
            "Box" -> content = FrameLayout(context)
            "Text" -> content = TextView(context).apply { ellipsize = TextUtils.TruncateAt.END }
            "Button" -> content = TextView(context).apply {
                textSize = 13f
                typeface = Typeface.MONOSPACE
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(dp(10.0), dp(6.0), dp(10.0), dp(6.0))
            }
            "Ring", "Progress" -> content = OwlMeterView(context, node.kind == "Ring")
            "Spacer" -> content = View(context)
            "Input" -> content = OwlInputView(context)
            "Slider" -> content = OwlSliderView(context)
            else -> {
                val sink = ArrayList<Mounted>()
                val saved = collecting
                collecting = sink
                val made = try {
                    OwlModules.all.firstNotNullOfOrNull { module -> runCatching { module.createView(node, renderContext) }.getOrNull() }
                } finally { collecting = saved }
                content = made ?: View(context)
                built = sink
                mediaArt(node, content)
            }
        }
        val outer = if (OwlReconcile.scrolls(node)) {
            val scroll = if ("onPull" in node.handlers) OwlPullScrollView(context) else ScrollView(context)
            scroll.apply {
                isVerticalScrollBarEnabled = false
                isFillViewport = node.kind == "Column" && node.props["reverse"]?.truthy == true
                addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        } else content
        val m = Mounted(node, content, outer, inScreen)
        m.children += built
        bind(m, null)
        return m
    }

    /** `media:art:N` (android.media's artwork) on an Image: the media module doesn't resolve it yet, so the core does. */
    private fun mediaArt(node: OwlWidgetRuntime.Node, view: View) {
        if (node.kind != "Image" || view !is ImageView) return
        val src = node.props["src"]?.textOrNull() ?: return
        if (!src.startsWith("media:")) return
        runCatching { OwlAndroidSourcesModule.mediaArt(src) }.getOrNull()?.let(view::setImageBitmap)
    }

    /** Carries [m] over to [node] in place; null when it has to be built again (it is then disposed). */
    private fun update(m: Mounted, node: OwlWidgetRuntime.Node): Mounted? {
        when (OwlReconcile.decide(m.node, node)) {
            OwlReconcile.Decision.REBUILD -> { dispose(m); return null }
            OwlReconcile.Decision.UPDATE -> {
                val old = m.node
                m.node = node
                bind(m, old)
            }
            OwlReconcile.Decision.KEEP -> {
                val olds = m.node.children
                if (m.children.size != olds.size || !OwlReconcile.moduleChildrenFit(olds, node.children) ||
                    !OwlReconcile.updatesInPlace(olds, node.children)) { dispose(m); return null }
                for (i in node.children.indices) update(m.children[i], node.children[i]) ?: run { dispose(m); return null }
                val old = m.node
                m.node = node
                applyCommon(m, old)
                wireHandlers(m)
                m.view.invalidate()
            }
        }
        return m
    }

    /**
     * Brings [group]'s children in line with [nodes]: matched views are rebound and moved into place, the rest built;
     * views no node continues are removed. [params] gives each child's layout params, set only when they differ.
     */
    private fun reconcileChildren(
        group: ViewGroup,
        list: MutableList<Mounted>,
        nodes: List<OwlWidgetRuntime.Node>,
        params: (OwlWidgetRuntime.Node, Int) -> ViewGroup.LayoutParams,
    ) {
        val old = list.toList()
        val matched = OwlReconcile.match(old.map { it.node }, nodes)
        val used = BooleanArray(old.size)
        val next = ArrayList<Mounted>(nodes.size)
        nodes.forEachIndexed { i, node ->
            val j = matched[i]
            val reused = if (j >= 0) { used[j] = true; update(old[j], node) } else null
            next += reused ?: mount(node, mountingInScreen)
        }
        old.forEachIndexed { j, m -> if (!used[j]) dispose(m) }
        next.forEachIndexed { i, m ->
            val layout = params(m.node, i)
            if (group.getChildAt(i) !== m.outer) {
                (m.outer.parent as? ViewGroup)?.removeView(m.outer)
                group.addView(m.outer, i, layout)
            } else if (!sameParams(m.outer.layoutParams, layout)) m.outer.layoutParams = layout
        }
        while (group.childCount > next.size) group.removeViewAt(group.childCount - 1)
        list.clear()
        list.addAll(next)
    }

    private fun sameParams(a: ViewGroup.LayoutParams?, b: ViewGroup.LayoutParams): Boolean {
        if (a == null || a.javaClass != b.javaClass || a.width != b.width || a.height != b.height) return false
        if (a is ViewGroup.MarginLayoutParams && b is ViewGroup.MarginLayoutParams &&
            (a.leftMargin != b.leftMargin || a.topMargin != b.topMargin || a.rightMargin != b.rightMargin || a.bottomMargin != b.bottomMargin)) return false
        return when {
            a is LinearLayout.LayoutParams && b is LinearLayout.LayoutParams -> a.weight == b.weight && a.gravity == b.gravity
            a is FrameLayout.LayoutParams && b is FrameLayout.LayoutParams -> a.gravity == b.gravity
            else -> true
        }
    }

    private fun dispose(m: Mounted) = endAnimations(m, cancel = true)

    private fun finish(m: Mounted) = endAnimations(m, cancel = false)

    private fun endAnimations(m: Mounted, cancel: Boolean) {
        m.channels.values.forEach { channel ->
            channel.animator?.let { if (cancel) it.cancel() else it.end() }
            channel.animator = null
        }
        m.children.forEach { endAnimations(it, cancel) }
    }

    private fun invalidateAll(m: Mounted) {
        m.view.invalidate()
        m.children.forEach(::invalidateAll)
    }

    // ---- binding props ---------------------------------------------------------------------------------------------

    /** Sets [m]'s view from its node; [old] is the node it showed before (null when new), to skip what didn't change. */
    private fun bind(m: Mounted, old: OwlWidgetRuntime.Node?) {
        val node = m.node
        val p = node.props
        fun changed(vararg names: String) = old == null || names.any { old.props[it] != p[it] }
        if (node.kind in OwlReconcile.CORE_KINDS) when (val view = m.view) {
            is OwlMediaFlowView -> reconcileChildren(view, m.children, node.children) { child, _ -> params(child, false) }
            is LinearLayout -> {
                val vertical = node.kind == "Column"
                view.gravity = linearGravity(vertical, p["align"]?.text(), p["justify"]?.text()).let {
                    if (vertical && OwlReconcile.scrolls(node) && p["reverse"]?.truthy == true) (it and Gravity.VERTICAL_GRAVITY_MASK.inv()) or Gravity.BOTTOM else it
                }
                val gap = dp(number(p["gap"], if (vertical) 4.0 else 8.0))
                val reverse = vertical && OwlReconcile.scrolls(node) && p["reverse"]?.truthy == true
                val children = if (reverse) node.children.asReversed() else node.children
                reconcileChildren(view, m.children, children) { child, index ->
                    params(child, vertical).also { if (index > 0) { if (vertical) it.topMargin = gap else it.leftMargin = gap } }
                }
                if (reverse && old == null) (m.outer as? ScrollView)?.let { scroll -> scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } }
            }
            is FrameLayout -> if (node.kind == "Box") {
                val align = boxGravity(p["align"]?.text())
                reconcileChildren(view, m.children, node.children) { child, _ ->
                    val base = params(child, true)
                    FrameLayout.LayoutParams(base.width, base.height, align)
                }
            }
            is OwlMeterView -> {
                val ring = node.kind == "Ring"
                view.max = number(p["max"], if (ring) 1.0 else 100.0).toFloat()
                view.track = color(p["track"], "surface")
                view.thickness = number(p["thickness"], 6.0).toFloat()
                view.start = number(p["start"], 0.0).toFloat()
                view.sweep = number(p["sweep"], 360.0).toFloat()
                channel(m, "value", floatArrayOf(number(p["value"], 0.0).toFloat())) { view.value = it[0] }
                colorChannel(m, "color", color(p["color"], "accent")) { view.color = it }
            }
            is OwlSliderView -> {
                view.min = number(p["min"], 0.0)
                view.max = number(p["max"], 100.0).let { if (it <= view.min) view.min + 1 else it }
                view.step = p["step"]?.num()?.takeIf { it > 0 && it.isFinite() }
                view.live = p["live"]?.truthy == true
                view.track = color(p["track"], "surface")
                view.onChange = { v -> m.node.handlers["onChange"]?.invoke(listOf(Num(v))) }
                val value = p["value"]?.num()?.takeIf { it.isFinite() }
                if (value == null) { m.channels.remove("value")?.animator?.cancel(); view.value = null }
                else channel(m, "value", floatArrayOf(value.toFloat())) { view.value = it[0].toDouble() }
                colorChannel(m, "color", color(p["color"], "accent")) { view.color = it; view.invalidate() }
            }
            is OwlInputView -> {
                view.given(p["text"]?.textOrNull())
                if (changed("placeholder")) view.hint = p["placeholder"]?.text().orEmpty()
                if (old == null) view.setHintTextColor(color(null, "muted"))
                if (changed("fontSize")) view.textSize = number(p["fontSize"], 14.0).coerceIn(6.0, 96.0).toFloat()
                view.clearOnSubmit = p["clear"]?.truthy == true
                view.underline = p["underline"]?.truthy != false
                view.accent = color(null, "accent")
                view.border = color(null, "border")
                val password = p["password"]?.truthy == true
                view.shape(password, if (password) 1 else number(p["lines"], 1.0).toInt().coerceIn(1, 100), "onSubmit" in node.handlers)
                view.onChange = { text -> m.node.handlers["onChange"]?.invoke(listOf(Str(text))) }
                view.onSubmit = { text -> m.node.handlers["onSubmit"]?.invoke(listOf(Str(text))) }
                view.focus(m.inScreen && p["focus"]?.truthy == true)
                colorChannel(m, "color", color(p["color"], "foreground")) { view.setTextColor(it) }
            }
            is TextView -> if (node.kind == "Button") bindButton(m, view, old) else bindText(m, view, old)
        }
        (m.outer as? OwlPullScrollView)?.let { pull ->
            pull.onPull = { m.node.handlers["onPull"]?.invoke(emptyList()) }
            pull.accent = color(null, "accent")
            pull.muted = color(null, "muted")
            pull.surface = color(null, "surface")
        }
        applyCommon(m, old)
        wireHandlers(m)
    }

    private val textProps = arrayOf("text", "spans", "style", "fontSize", "bold", "italic", "font", "fontWeight", "align", "maxLines", "minLines", "letterSpacing")

    private fun bindText(m: Mounted, view: TextView, old: OwlWidgetRuntime.Node?) {
        val p = m.node.props
        val style = p["style"]?.text()
        if (old == null || textProps.any { old.props[it] != p[it] }) {
            val spans = p["spans"]
            view.text = if (spans != null && spans != Null) owlSpans(spans, { color(it, "foreground") }, resources.displayMetrics.scaledDensity)
            else p["text"]?.text().orEmpty().take(4096)
            val size = when (style) { "huge" -> 48.0; "title" -> 22.0; "small", "muted", "label" -> 12.0; else -> 16.0 }
            view.textSize = number(p["fontSize"], size).coerceIn(8.0, 96.0).toFloat()
            view.gravity = gravity(p["align"]?.text())
            val base = when (p["font"]?.text()) { "icon" -> NerdFont.load(context); "sans" -> Typeface.DEFAULT; "serif" -> Typeface.SERIF; else -> Typeface.MONOSPACE }
            val weight = p["fontWeight"]?.num()?.takeIf { it.isFinite() }?.toInt()
            view.typeface = owlWeighted(base, weight, p["bold"]?.truthy == true, p["italic"]?.truthy == true)
            val maxLines = number(p["maxLines"], if (style == "huge" || style == "title") 1.0 else 8.0).toInt().coerceIn(1, 32)
            view.maxLines = maxLines
            view.minLines = number(p["minLines"], 1.0).toInt().coerceIn(1, maxLines)
            view.letterSpacing = p["letterSpacing"]?.num()?.let { (it / view.textSize * resources.displayMetrics.scaledDensity).toFloat().coerceIn(-0.5f, 2f) } ?: 0f
        }
        colorChannel(m, "color", color(p["color"], if (style == "muted" || style == "label") "muted" else "foreground")) { view.setTextColor(it) }
    }

    private fun bindButton(m: Mounted, view: TextView, old: OwlWidgetRuntime.Node?) {
        val p = m.node.props
        if (old == null || old.props["text"] != p["text"]) view.text = p["text"]?.text().orEmpty().take(256)
        val frame = m.drawable ?: GradientDrawable().also { m.drawable = it; view.background = it }
        frame.cornerRadius = dp(number(p["radius"], 8.0)).toFloat()
        colorChannel(m, "color", color(p["color"], "accent")) { accent ->
            view.setTextColor(accent)
            frame.setStroke(dp(1.0).coerceAtLeast(1), accent)
        }
    }

    /** Applies [target] now, or eases to it with the node's `animate name:` spec once the view has been shown. */
    private fun channel(m: Mounted, name: String, target: FloatArray, apply: (FloatArray) -> Unit) {
        val spec = m.node.animations[name]
        val existing = m.channels[name]
        if (spec == null || existing == null || existing.shown.size != target.size || (name == "offset" && m.held)) {
            val snap = existing?.takeIf { it.shown.size == target.size } ?: Channel(target.copyOf(), target.copyOf()).also { m.channels[name] = it }
            snap.animator?.cancel()
            snap.animator = null
            target.copyInto(snap.shown)
            target.copyInto(snap.target)
            apply(snap.shown)
            return
        }
        if (existing.target.contentEquals(target)) {
            if (existing.animator == null) apply(existing.shown)
            return
        }
        existing.animator?.cancel()
        val from = existing.shown.copyOf()
        existing.target = target.copyOf()
        val curve = OwlAnimSpec.parse(spec)
        existing.animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = curve.durationMillis
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                val f = curve.at(animator.animatedFraction)
                for (i in from.indices) existing.shown[i] = OwlAnimSpec.lerp(from[i], target[i], f)
                apply(existing.shown)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (existing.animator === animation) existing.animator = null
                }
            })
            start()
        }
    }

    /** A color through [channel], interpolated per ARGB channel and clamped (a spring overshoots). */
    private fun colorChannel(m: Mounted, name: String, argb: Int, apply: (Int) -> Unit) {
        val target = floatArrayOf((argb ushr 24).toFloat(), ((argb shr 16) and 0xFF).toFloat(), ((argb shr 8) and 0xFF).toFloat(), (argb and 0xFF).toFloat())
        channel(m, name, target) { c ->
            fun ch(i: Int) = c[i].roundToInt().coerceIn(0, 255)
            apply((ch(0) shl 24) or (ch(1) shl 16) or (ch(2) shl 8) or ch(3))
        }
    }

    // ---- common props --------------------------------------------------------------------------------------------

    private val backgroundProps = arrayOf("background", "border", "borderColor", "radius")

    private fun applyCommon(m: Mounted, old: OwlWidgetRuntime.Node?) {
        val node = m.node
        val p = node.props
        val view = m.outer
        val padding = when (val value = p["padding"]) {
            is Lst -> value.items.map { dp(number(it, 0.0)) }
            null -> emptyList()
            else -> List(4) { dp(number(value, 0.0)) }
        }
        when (padding.size) {
            2 -> setPaddingIfChanged(view, padding[0], padding[1], padding[0], padding[1])
            4 -> setPaddingIfChanged(view, padding[0], padding[1], padding[2], padding[3])
            else -> if (old?.props?.get("padding") != null) setPaddingIfChanged(view, 0, 0, 0, 0)
        }
        if (node.kind != "Button") bindBackground(m, view, old)
        channel(m, "opacity", floatArrayOf(number(p["opacity"], 1.0).toFloat())) { view.alpha = it[0].coerceIn(0f, 1f) }
        channel(m, "rotation", floatArrayOf(number(p["rotation"], 0.0).toFloat())) { view.rotation = it[0] }
        channel(m, "scale", floatArrayOf(number(p["scale"], 1.0).toFloat())) { view.scaleX = it[0]; view.scaleY = it[0] }
        val offset = p["offset"] as? Lst
        val density = resources.displayMetrics.density
        channel(m, "offset", floatArrayOf(
            number(offset?.items?.getOrNull(0), 0.0).toFloat(),
            number(offset?.items?.getOrNull(1), 0.0).toFloat(),
        )) { view.translationX = it[0].coerceIn(-4000f, 4000f) * density; view.translationY = it[1].coerceIn(-4000f, 4000f) * density }
        // clip: inside its rounded corners (`radius`); Image and Canvas clip themselves.
        if (node.kind != "Image" && node.kind != "Canvas" && (old == null || old.props["clip"] != p["clip"] || old.props["radius"] != p["radius"])) {
            if (p["clip"]?.truthy == true) {
                val radius = dp(number(p["radius"], 0.0)).toFloat()
                view.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, radius)
                }
                view.clipToOutline = true
            } else if (view.clipToOutline) {
                view.clipToOutline = false
                view.outlineProvider = ViewOutlineProvider.BACKGROUND
            }
        }
    }

    private fun setPaddingIfChanged(view: View, l: Int, t: Int, r: Int, b: Int) {
        if (view.paddingLeft != l || view.paddingTop != t || view.paddingRight != r || view.paddingBottom != b) view.setPadding(l, t, r, b)
    }

    private fun bindBackground(m: Mounted, view: View, old: OwlWidgetRuntime.Node?) {
        val p = m.node.props
        val animatedBackground = "background" in m.node.animations
        val background = p["background"]
        val border = number(p["border"], 0.0)
        val wants = background is Col || background is Str || background is Gradient || border > 0
        val shapeChanged = old == null || backgroundProps.any { name ->
            // An animated solid background changes color through its channel, not by a new drawable.
            if (name == "background" && animatedBackground && old.props[name] !is Gradient && background !is Gradient) false
            else old.props[name] != p[name]
        } || (m.drawable == null) == wants
        if (shapeChanged) {
            if (!wants) {
                if (m.drawable != null || old != null) view.background = null
                m.drawable = null
                m.channels.remove("background")?.animator?.cancel()
            } else {
                val radius = dp(number(p["radius"], if (border > 0) 8.0 else 0.0)).toFloat()
                val drawable = (if (background is Gradient) backgroundDrawable(background, radius) else null) ?: GradientDrawable()
                drawable.cornerRadius = radius
                if (border > 0) drawable.setStroke(dp(border).coerceAtLeast(1), color(p["borderColor"] ?: p["border"].takeIf { it is Col }, "border"))
                m.drawable = drawable
                view.background = drawable
            }
        }
        val drawable = m.drawable ?: return
        if (background is Col || background is Str) colorChannel(m, "background", color(background, "surface")) { drawable.setColor(it) }
        else if (background == null || background == Null) drawable.setColor(0)
    }

    // ---- handlers --------------------------------------------------------------------------------------------------

    /** Listeners read the node's current handlers when they fire, so they are set once and only removed when gone. */
    private fun wireHandlers(m: Mounted) {
        val handlers = m.node.handlers
        val view = m.view
        val tap = "onTap" in handlers
        if (tap != m.tapWired) {
            m.tapWired = tap
            if (tap) view.setOnClickListener { v -> m.node.handlers["onTap"]?.invoke(touchArgs(v)) }
            else { view.setOnClickListener(null); view.isClickable = false }
        }
        val long = "onLongPress" in handlers
        if (long != m.longWired) {
            m.longWired = long
            if (long) view.setOnLongClickListener { v -> m.node.handlers["onLongPress"]?.invoke(touchArgs(v)); true }
            else { view.setOnLongClickListener(null); view.isLongClickable = false }
        }
        // Canvas wires onPress/onRelease/onDrag/onDragEnd itself (OwlCanvasView).
        val pointer = m.node.kind != "Canvas" && POINTER_HANDLERS.any { it in handlers }
        if (pointer != m.pointerWired) {
            m.pointerWired = pointer
            // While held, an animated offset snaps to the finger; let go, the next render eases it (OwlPointerTouch
            // reports the release before onDragEnd runs, as upstream).
            view.setOnTouchListener(if (pointer) OwlPointerTouch(context, { m.node }) { holding -> m.held = holding } else null)
        }
    }

    private fun touchArgs(view: View): List<Value> {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val density = resources.displayMetrics.density
        return listOf(Num(((touchX - location[0]) / density).toDouble()), Num(((touchY - location[1]) / density).toDouble()))
    }

    // ---- layout helpers ------------------------------------------------------------------------------------------

    /** Column/Row: `align` on the cross axis, `justify` (start/center/end/space*) on the main axis. */
    private fun linearGravity(vertical: Boolean, align: String?, justify: String?): Int {
        val main = when (justify) {
            "center", "spaceAround", "spaceEvenly" -> if (vertical) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
            "end" -> if (vertical) Gravity.BOTTOM else Gravity.END
            else -> if (vertical) Gravity.TOP else Gravity.START
        }
        val cross = when (align) {
            "center" -> if (vertical) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
            "end", "bottom" -> if (vertical) Gravity.END else Gravity.BOTTOM
            "start", "top" -> if (vertical) Gravity.START else Gravity.TOP
            null -> if (vertical) Gravity.START else Gravity.CENTER_VERTICAL
            else -> return gravity(align)
        }
        return main or cross
    }

    private fun backgroundDrawable(value: Value?, radius: Float): GradientDrawable? = when (value) {
        is Gradient -> GradientDrawable().apply {
            colors = value.colors.map { color(it, "surface") }.toIntArray().takeIf { it.size >= 2 }
                ?: intArrayOf(color(value.colors.firstOrNull(), "surface"), color(value.colors.firstOrNull(), "surface"))
            gradientType = if (value.radial) GradientDrawable.RADIAL_GRADIENT else GradientDrawable.LINEAR_GRADIENT
            if (value.radial) gradientRadius = dp(value.coords.getOrNull(2)?.toDouble() ?: 200.0).toFloat()
            cornerRadius = radius
        }
        is Col, is Str -> GradientDrawable().apply { setColor(color(value, "surface")); cornerRadius = radius }
        else -> null
    }

    private fun params(node: OwlWidgetRuntime.Node, vertical: Boolean): LinearLayout.LayoutParams {
        val p = node.props
        fun dimension(name: String, fallback: Int): Int = (p[name] ?: p["size"])?.let { dp(number(it, 0.0)) } ?: fallback
        val weight = number(p["weight"], 0.0).coerceIn(0.0, 100.0).toFloat()
        val fill = p["fill"]
        val fillWidth = fill?.text() == "width" || fill == TRUE
        val fillHeight = fill?.text() == "height" || fill == TRUE
        val width = if (fillWidth) ViewGroup.LayoutParams.MATCH_PARENT else dimension("width", ViewGroup.LayoutParams.WRAP_CONTENT)
        val height = if (fillHeight) ViewGroup.LayoutParams.MATCH_PARENT else dimension("height", ViewGroup.LayoutParams.WRAP_CONTENT)
        return LinearLayout.LayoutParams(if (!vertical && weight > 0) 0 else width, if (vertical && weight > 0) 0 else height, weight)
    }

    private fun gravity(value: String?): Int = when (value) {
        "center" -> Gravity.CENTER
        "end" -> Gravity.END or Gravity.CENTER_VERTICAL
        "bottom" -> Gravity.BOTTOM
        "top" -> Gravity.TOP
        "topStart" -> Gravity.TOP or Gravity.START
        "topEnd" -> Gravity.TOP or Gravity.END
        "bottomStart" -> Gravity.BOTTOM or Gravity.START
        "bottomEnd" -> Gravity.BOTTOM or Gravity.END
        else -> Gravity.START or Gravity.CENTER_VERTICAL
    }

    private fun boxGravity(value: String?): Int = when (value) {
        "top", "topCenter" -> Gravity.TOP or Gravity.CENTER_HORIZONTAL
        "topEnd" -> Gravity.TOP or Gravity.END
        "start", "centerStart" -> Gravity.CENTER_VERTICAL or Gravity.START
        "center" -> Gravity.CENTER
        "end", "centerEnd" -> Gravity.CENTER_VERTICAL or Gravity.END
        "bottomStart" -> Gravity.BOTTOM or Gravity.START
        "bottom", "bottomCenter" -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        "bottomEnd" -> Gravity.BOTTOM or Gravity.END
        else -> Gravity.TOP or Gravity.START
    }

    private fun number(value: Value?, fallback: Double): Double = value?.num()?.takeIf { it.isFinite() } ?: fallback
    private fun dp(value: Double): Int = (value.coerceIn(0.0, 4000.0) * resources.displayMetrics.density).roundToInt()
    private fun color(value: Value?, fallback: String): Int {
        val argb = when (value) {
            is Col -> {
                val base = value.theme?.let(palette) ?: value.argb
                return (base and 0x00FFFFFF) or (((base ushr 24) * value.alpha.coerceIn(0f, 1f)).roundToInt() shl 24)
            }
            is Str -> value.v.let { name ->
                if (name.startsWith("#")) runCatching { android.graphics.Color.parseColor(name) }.getOrNull() else palette(name)
            }
            else -> null
        }
        return argb ?: palette(fallback) ?: 0xFFFFFFFF.toInt()
    }

    /** Android side of [OwlWidgetRuntime]: main-thread timers, background HTTP and user-started intents. */
    private inner class Platform : OwlRuntimePlatform {
        private val stateFile = File(context.filesDir, "owl/state/" + id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json")

        override fun nowMillis(): Long = wallClockMillis()
        override fun theme(name: String): Int? = palette(name)
        override fun tile(name: String): Value {
            val density = resources.displayMetrics.density.toDouble()
            return when (name) {
                "cols" -> Num(columns.toDouble())
                "rows" -> Num(rows.toDouble())
                "tileWidth" -> Num((width / density).roundToInt().toDouble())
                "tileHeight" -> Num((height / density).roundToInt().toDouble())
                "screenWidth" -> Num((resources.displayMetrics.widthPixels / density).roundToInt().toDouble())
                "screenHeight" -> Num((resources.displayMetrics.heightPixels / density).roundToInt().toDouble())
                else -> Null
            }
        }
        override fun battery(): Value = Obj(mapOf(
            "level" to (batteryLevel?.let { Num(it.toDouble()) } ?: Null),
            "label" to Str(batteryLevel?.let { context.getString(R.string.battery_percent, it) } ?: "…"),
        ))
        override fun post(task: () -> Unit) { main.post(task) }
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any {
            val runnable = Runnable(task)
            main.postDelayed(runnable, delayMillis.coerceAtLeast(0))
            return runnable
        }
        override fun cancel(token: Any) { (token as? Runnable)?.let(main::removeCallbacks) }
        override fun background(task: () -> Unit) { network.execute(task) }
        override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int): OwlHttpResult = owlHttpGet(url, headers, timeoutMillis)
        override fun loadPersisted(): String? = runCatching { stateFile.takeIf { it.isFile }?.readText() }.getOrNull()
        override fun savePersisted(text: String) {
            runCatching {
                stateFile.parentFile?.mkdirs()
                val temporary = File(stateFile.parentFile, stateFile.name + ".tmp")
                temporary.writeText(text)
                temporary.renameTo(stateFile)
            }
        }
        override fun invalidate() = requestRender()
        override fun animationTime(): Double {
            // Something reads `time` again after the clock paused: tick again.
            if (clockPaused && active) startClock()
            return animTime
        }
        override fun showScreen(open: Boolean) = this@OwlWidgetView.showScreen(open)

        override fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit): (() -> Unit)? =
            startSource(source, arg, update) {}

        override fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit, report: (String) -> Unit): (() -> Unit)? =
            OwlModules.all.firstNotNullOfOrNull { module ->
                if (source.kind !in module.sources) null
                else module.startSource(context, source, arg, { value -> main.post { update(value) } }, report)
            }

        override fun runInto(command: String, deliver: (Value) -> Unit): Boolean =
            OwlModules.all.any { it.runInto(context, command) { value -> main.post { deliver(value) } } }

        override fun perform(name: String, args: List<Value>, fromTrigger: Boolean): Boolean {
            if (OwlModules.all.any { runCatching { it.perform(context, name, args, fromTrigger) }.getOrDefault(false) }) return true
            val arg = args.firstOrNull()?.text().orEmpty()
            return when (name) {
                "url" -> startSafely(Intent(Intent.ACTION_VIEW, Uri.parse(arg)))
                "androidApp", "open" -> context.packageManager.getLaunchIntentForPackage(arg)?.let(::startSafely)
                    ?: launchByLabel(arg)
                "copy" -> {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("OWL", arg))
                    true
                }
                "share" -> startSafely(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, arg), null))
                "haptic" -> { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); true }
                "media" -> media(arg)
                "settings" -> startSafely(Intent(when (arg) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
                    "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
                    "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
                    "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }))
                else -> false
            }
        }

        private fun startSafely(intent: Intent): Boolean = try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, intent.dataString ?: intent.action.orEmpty(), Toast.LENGTH_SHORT).show()
            true
        } catch (_: SecurityException) {
            false
        }

        private fun launchByLabel(label: String): Boolean {
            val pm = context.packageManager
            val match = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .firstOrNull { it.loadLabel(pm).toString().equals(label, ignoreCase = true) } ?: return false
            return startSafely(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(match.activityInfo.packageName, match.activityInfo.name))
        }

        private fun media(command: String): Boolean {
            val code = when (command) {
                "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> return false
            }
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            val time = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0))
            return true
        }
    }

    /** No value yet (distinct from a null one). */
    private object Unset

    /** Sentinel marking that the default Omalauncher framed glass card is applied. */
    private object DefaultTileCard

    private companion object {
        const val TICK_NANOS = 1_000_000_000L / 60
        val POINTER_HANDLERS = arrayOf("onPress", "onRelease", "onDrag", "onDragEnd")
        val network = Executors.newFixedThreadPool(2) { task -> Thread(task, "owl-http").apply { isDaemon = true } }
    }
}

/**
 * GET for OWL `http` sources, as upstream does: up to 5 redirects followed by hand, headers only
 * to the original origin, a 1 MB body limit and the source's timeout.
 */
internal fun owlHttpGet(url: String, headers: Map<String, String>, timeoutMillis: Int): OwlHttpResult {
    val origin = URI(url)
    var target = origin
    repeat(6) {
        val scheme = target.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return OwlHttpResult(-1, "", "unsupported scheme")
        val connection = target.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.setRequestProperty("User-Agent", "OhmLauncher-OWL")
            if (target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port) {
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: return OwlHttpResult(code, "", "redirect without location")
                target = target.resolve(location)
                return@repeat
            }
            if (connection.contentLengthLong > OWL_HTTP_MAX) return OwlHttpResult(-1, "", OwlWidgetRuntime.HTTP_TOO_BIG)
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val output = ByteArrayOutputStream()
            stream?.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > OWL_HTTP_MAX) return OwlHttpResult(-1, "", OwlWidgetRuntime.HTTP_TOO_BIG)
                    output.write(buffer, 0, count)
                }
            }
            return OwlHttpResult(code, output.toString(Charsets.UTF_8.name()), if (code in 200..299) null else "HTTP $code")
        } finally {
            connection.disconnect()
        }
    }
    return OwlHttpResult(-1, "", "too many redirects")
}

private const val OWL_HTTP_MAX = 1 shl 20
