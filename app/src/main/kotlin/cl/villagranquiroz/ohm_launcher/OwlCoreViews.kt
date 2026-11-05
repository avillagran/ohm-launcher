package cl.villagranquiroz.ohm_launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import dev.omalauncher.widgets.lang.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * Native views for OWL's core nodes that have no stock Android equivalent: Progress/Ring, Slider, Input and the
 * pull-to-refresh list, plus the pointer handlers any node takes. Behaviour follows Omalauncher's render/Render.kt,
 * Inputs.kt and Pull.kt (Simon Schubert and contributors, MIT); the views are Ohm's own.
 */

/** Progress (a bar) or Ring (an arc); every field is rebindable and redraws. */
@SuppressLint("ViewConstructor")
internal class OwlMeterView(context: Context, private val ring: Boolean) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arc = RectF()
    var value = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var max = 1f
        set(v) { if (field != v) { field = v; invalidate() } }
    var color = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    var track = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Ring only, in dp. */
    var thickness = 6f
        set(v) { if (field != v) { field = v; invalidate() } }
    var start = 0f
        set(v) { if (field != v) { field = v; invalidate() } }
    var sweep = 360f
        set(v) { if (field != v) { field = v; invalidate() } }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Unsized: a Ring is 64dp square, a Progress fills the width and is 8dp tall (upstream's defaults).
        val ringSide = (64 * density).roundToInt()
        fun fill(spec: Int, fallback: Int) = when (MeasureSpec.getMode(spec)) {
            MeasureSpec.UNSPECIFIED -> fallback
            else -> MeasureSpec.getSize(spec)
        }
        if (ring) setMeasuredDimension(resolveSize(ringSide, widthMeasureSpec), resolveSize(ringSide, heightMeasureSpec))
        else setMeasuredDimension(fill(widthMeasureSpec, (56 * density).roundToInt()), resolveSize((8 * density).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val f = if (value.isFinite() && max.isFinite()) (value / max.coerceAtLeast(1e-6f)).coerceIn(0f, 1f) else 0f
        val w = (width - paddingLeft - paddingRight).toFloat()
        val h = (height - paddingTop - paddingBottom).toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        if (ring) {
            val t = (thickness.takeIf { it.isFinite() } ?: 6f).coerceIn(0f, 200f) * density
            val d = min(w, h) - t
            if (d > 0f) {
                arc.set((w - d) / 2, (h - d) / 2, (w + d) / 2, (h + d) / 2)
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = t
                paint.color = track
                canvas.drawArc(arc, start - 90f, sweep, false, paint)
                if (f > 0f) {
                    paint.color = color
                    canvas.drawArc(arc, start - 90f, sweep * f, false, paint)
                }
            }
        } else {
            paint.style = Paint.Style.FILL
            paint.color = track
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.color = color
            canvas.drawRect(0f, 0f, w * f, h, paint)
        }
        canvas.restore()
    }
}

/**
 * A horizontal slider (upstream Inputs.kt SliderNode): shows `value` until a finger is on it, then the finger's place;
 * [onChange] gets the value as the finger lifts, or at every step with `live`. It holds what was chosen for 1.5 s, so a
 * source that catches up later doesn't make the thumb jump back first.
 */
internal class OwlSliderView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = RectF()
    var min = 0.0
    var max = 100.0
    var step: Double? = null
    var live = false
    var color = 0
    var track = 0
    var onChange: ((Double) -> Unit)? = null
    var value: Double? = null
        set(v) {
            if (field == v) return
            field = v
            if (!touching) held = null
            invalidate()
        }
    private var held: Double? = null
    private var sent: Double? = null
    private var touching = false
    private val release = Runnable { held = null; invalidate() }

    fun at(x: Float): Double {
        val f = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
        val v = min + f * (max - min)
        val s = step ?: return v
        return (min + ((v - min) / s).roundToLong() * s).coerceIn(min, max)
    }

    private fun send(v: Double) {
        if (sent == v) return
        sent = v
        onChange?.invoke(v)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> (160 * density).roundToInt()
            else -> MeasureSpec.getSize(widthMeasureSpec)
        }
        setMeasuredDimension(w, resolveSize((28 * density).roundToInt(), heightMeasureSpec))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (onChange == null) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                removeCallbacks(release)
                touching = true
                sent = null
                held = at(event.x).also { if (live) send(it) }
            }
            MotionEvent.ACTION_MOVE -> held = at(event.x).also { if (live) send(it) }
            MotionEvent.ACTION_UP -> {
                touching = false
                held?.let(::send)
                postDelayed(release, 1500)
            }
            MotionEvent.ACTION_CANCEL -> { touching = false; postDelayed(release, 1500) }
        }
        invalidate()
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(release)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val range = (max - min).takeIf { it > 0 } ?: 1.0
        val v = held ?: value ?: min
        val f = ((v - min) / range).toFloat().coerceIn(0f, 1f)
        val line = 4 * density
        val thumbW = 10 * density
        val thumbH = min(height.toFloat(), 20 * density)
        val cy = height / 2f
        paint.style = Paint.Style.FILL
        paint.color = track
        canvas.drawRect(0f, cy - line / 2, width.toFloat(), cy + line / 2, paint)
        paint.color = color
        canvas.drawRect(0f, cy - line / 2, width * f, cy + line / 2, paint)
        val x = (width - thumbW) * f
        thumb.set(x, cy - thumbH / 2, x + thumbW, cy + thumbH / 2)
        canvas.drawRoundRect(thumb, 3 * density, 3 * density, paint)
    }
}

/**
 * A text field (upstream Inputs.kt InputNode): `text` replaces what's typed whenever it changes, onChange gets each
 * edit, onSubmit the keyboard's action; `clear` empties it after a submit; an underline unless `underline: false`.
 */
@SuppressLint("AppCompatCustomView")
internal class OwlInputView(context: Context) : EditText(context) {
    private val density = resources.displayMetrics.density
    private val line = Paint()
    var underline = true
        set(v) { if (field != v) { field = v; invalidate() } }
    var accent = 0
    var border = 0
    var onChange: ((String) -> Unit)? = null
    var onSubmit: ((String) -> Unit)? = null
    var clearOnSubmit = false
    private var muted = false
    private var given: String? = null
    private var shape: Triple<Boolean, Int, Boolean>? = null
    private var wantedFocus = false

    init {
        background = null
        val v = (6 * density).roundToInt()
        setPadding(0, v, 0, v)
        typeface = Typeface.MONOSPACE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) { if (!muted) onChange?.invoke(s?.toString().orEmpty()) }
        })
        setOnEditorActionListener { _, action, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (action == EditorInfo.IME_NULL && !enter) return@setOnEditorActionListener false
            if (onSubmit == null && action == EditorInfo.IME_NULL) return@setOnEditorActionListener false
            submit()
            true
        }
    }

    /** What `text` gives: set into the field only when it changed since the last render and differs from what's typed. */
    fun given(value: String?) {
        if (value == given) return
        given = value
        if (value != null && value != text?.toString()) {
            muted = true
            try { setText(value); setSelection(value.length) } finally { muted = false }
        }
    }

    /** Keyboard type, lines and action; set again only when they change, as setInputType resets the field's state. */
    fun shape(password: Boolean, lines: Int, submits: Boolean) {
        val next = Triple(password, lines, submits)
        if (next == shape) return
        shape = next
        inputType = when {
            password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            // With onSubmit, Enter is the action: wrap the text without the multi-line flag.
            lines > 1 && !submits -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else -> InputType.TYPE_CLASS_TEXT
        }
        if (lines > 1 && !password) {
            setHorizontallyScrolling(false)
            maxLines = lines
        } else {
            maxLines = 1
        }
        imeOptions = when {
            submits -> EditorInfo.IME_ACTION_SEND
            lines > 1 -> EditorInfo.IME_ACTION_NONE
            else -> EditorInfo.IME_ACTION_DONE
        } or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }

    /** `focus: true` on a screen the user opened: take the focus and the keyboard as it turns true. */
    fun focus(want: Boolean) {
        if (want && !wantedFocus) post {
            if (requestFocus()) context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
        }
        wantedFocus = want
    }

    private fun submit() {
        onSubmit?.invoke(text?.toString().orEmpty())
        if (clearOnSubmit) setText("")
        clearFocus()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!underline) return
        val w = max(1f, density)
        line.color = if (isFocused) accent else border
        val y = scrollY + height - w
        canvas.drawRect(scrollX.toFloat(), y, scrollX + width.toFloat(), y + w, line)
    }
}

/**
 * A scrolling Column or Grid with onPull (upstream Pull.kt): pulled down past its top by 72dp and let go there, it runs
 * [onPull] and spins a moment. The pull is taken only at the top, so the list scrolls as usual otherwise.
 */
internal class OwlPullScrollView(context: Context) : ScrollView(context) {
    private val density = resources.displayMetrics.density
    private val threshold = 72 * density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()
    var onPull: (() -> Unit)? = null
    var accent = 0
    var muted = 0
    var surface = 0
    private var startY = 0f
    private var pulling = false
    private var distance = 0f
    private var refreshingUntil = 0L
    private var settle: ValueAnimator? = null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) { startY = ev.y; pulling = false }
        return super.dispatchTouchEvent(ev)
    }

    private fun startsPull(ev: MotionEvent): Boolean =
        onPull != null && SystemClock.uptimeMillis() >= refreshingUntil && !canScrollVertically(-1) && ev.y - startY > slop

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_MOVE && !pulling && startsPull(ev)) {
            pulling = true
            settle?.cancel()
            parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!pulling && ev.actionMasked == MotionEvent.ACTION_MOVE && startsPull(ev)) {
            pulling = true
            settle?.cancel()
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if (!pulling) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                distance = ((ev.y - startY - slop) / 2).coerceIn(0f, threshold * 1.5f)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pulling = false
                if (ev.actionMasked == MotionEvent.ACTION_UP && distance >= threshold) {
                    refreshingUntil = SystemClock.uptimeMillis() + SPIN_MS
                    runCatching { onPull?.invoke() }
                    settleTo(threshold * 0.75f, 150)
                    postDelayed({ settleTo(0f, 200) }, SPIN_MS)
                    postInvalidateOnAnimation()
                } else settleTo(0f, 200)
            }
        }
        return true
    }

    private fun settleTo(to: Float, millis: Long) {
        settle?.cancel()
        settle = ValueAnimator.ofFloat(distance, to).apply {
            duration = millis
            addUpdateListener { distance = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val d = distance
        if (d <= 0f) return
        val disc = 36 * density
        val progress = (d / threshold).coerceAtMost(1f)
        val spinning = SystemClock.uptimeMillis() < refreshingUntil
        val cx = width / 2f
        val cy = scrollY + d - disc / 2
        paint.style = Paint.Style.FILL
        paint.color = surface
        paint.alpha = (255 * progress).roundToInt()
        canvas.drawCircle(cx, cy, disc / 2, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (spinning || d >= threshold) accent else muted
        val r = disc / 4
        oval.set(cx - r, cy - r, cx + r, cy + r)
        val angle = if (spinning) (SystemClock.uptimeMillis() % 900) / 900f * 360f else progress * 270f
        canvas.drawArc(oval, angle - 90f, 270f * progress, false, paint)
        if (spinning) postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        settle?.cancel()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val SPIN_MS = 600L
    }
}

/**
 * onPress / onRelease / onDrag / onDragEnd on any node but a Canvas (which wires its own): coordinates and speeds in dp,
 * as upstream's Render.kt handlers(). Reads the node's current handlers through [node], so a rebind needn't replace it.
 */
internal class OwlPointerTouch(
    context: Context,
    private val node: () -> OwlWidgetRuntime.Node,
    /** True while this node's own drag holds the finger: an animated offset follows it rather than easing. */
    private val held: (Boolean) -> Unit,
) : View.OnTouchListener {
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMove = 0L
    private var dragging = false
    private var repeats = 0
    private var target: View? = null
    private val repeat = object : Runnable {
        override fun run() {
            node().handlers["onPress"]?.invoke(listOf(dp(downX), dp(downY), Num((++repeats).toDouble())))
            target?.postDelayed(this, OwlCanvasView.REPEAT_INTERVAL_MS)
        }
    }

    private fun dp(px: Float) = Num((px / density).toDouble())

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        val n = node()
        val drag = n.handlers["onDrag"]
        val axis = n.props["drag"]?.toString()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                target = view
                downX = event.x; downY = event.y; lastX = event.x; lastY = event.y
                dragging = false
                repeats = 0
                if (drag != null) {
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                    if (axis == null) view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                n.handlers["onPress"]?.let { press ->
                    press(listOf(dp(event.x), dp(event.y), Num(0.0)))
                    if (n.props["repeats"]?.truthy == true) view.postDelayed(repeat, OwlCanvasView.REPEAT_DELAY_MS)
                }
                // A tappable view takes the gesture itself; we still see the rest of it through this listener.
                return !view.isClickable && !view.isLongClickable
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag == null) return false
                velocity?.addMovement(event)
                var dx = event.x - lastX
                var dy = event.y - lastY
                if (axis == "horizontal") dy = 0f
                if (axis == "vertical") dx = 0f
                if (!dragging) {
                    val tx = if (axis == "vertical") 0f else event.x - downX
                    val ty = if (axis == "horizontal") 0f else event.y - downY
                    if (abs(tx) <= slop && abs(ty) <= slop) return false
                    dragging = true
                    held(true)
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    view.removeCallbacks(repeat)
                    // A drag is not a tap or a long press.
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    view.onTouchEvent(cancel)
                    cancel.recycle()
                }
                if (dx != 0f || dy != 0f) {
                    lastX = event.x; lastY = event.y
                    lastMove = event.eventTime
                    drag(listOf(dp(dx), dp(dy), dp(event.x), dp(event.y)))
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                view.removeCallbacks(repeat)
                val wasDragging = dragging
                if (dragging) {
                    dragging = false
                    held(false)
                    val tracker = velocity
                    val still = event.eventTime - lastMove > OwlCanvasView.STOPPED_MS || event.actionMasked == MotionEvent.ACTION_CANCEL
                    var vx = 0f
                    var vy = 0f
                    if (!still && tracker != null) {
                        tracker.addMovement(event)
                        tracker.computeCurrentVelocity(1000)
                        vx = if (axis == "vertical") 0f else tracker.xVelocity / density
                        vy = if (axis == "horizontal") 0f else tracker.yVelocity / density
                    }
                    n.handlers["onDragEnd"]?.invoke(listOf(Num(vx.toDouble()), Num(vy.toDouble())))
                }
                velocity?.recycle()
                velocity = null
                n.handlers["onRelease"]?.invoke(emptyList())
                target = null
                return wasDragging
            }
        }
        return false
    }
}

/**
 * A Text's `spans` (owl 10): each piece text, or a map of its text and how it differs (color, fontSize, bold,
 * fontWeight, italic, font). Per-piece letterSpacing has no Android span and is left out.
 */
internal fun owlSpans(value: Value, color: (Value) -> Int?, scaledDensity: Float): CharSequence {
    val out = SpannableStringBuilder()
    for (piece in Builtins.iterable(value).take(OwlWidgetRuntime.MAX_LIST)) {
        val fields = (piece as? Obj)?.fields
        if (fields == null) {
            out.append(if (piece is Str) piece.v else piece.text())
            continue
        }
        val text = fields["text"]?.let { if (it is Str) it.v else it.text() }.orEmpty()
        val start = out.length
        out.append(text)
        val end = out.length
        if (start == end) continue
        fun span(what: Any) = out.setSpan(what, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        fields["color"]?.let(color)?.let { span(ForegroundColorSpan(it)) }
        fields["fontSize"]?.num()?.takeIf { it.isFinite() }?.let { span(AbsoluteSizeSpan((it.coerceIn(1.0, 1000.0) * scaledDensity).roundToInt())) }
        val weight = fields["fontWeight"]?.num()?.takeIf { it.isFinite() }?.toInt()
        val bold = weight?.let { it >= 600 } ?: (fields["bold"]?.truthy == true)
        val italic = fields["italic"]?.truthy == true
        if (bold || italic) span(StyleSpan(when { bold && italic -> Typeface.BOLD_ITALIC; bold -> Typeface.BOLD; else -> Typeface.ITALIC }))
        when (fields["font"]?.textOrNull()) {
            "sans" -> span(TypefaceSpan("sans-serif"))
            "serif" -> span(TypefaceSpan("serif"))
            "mono" -> span(TypefaceSpan("monospace"))
        }
    }
    return out
}

/** A typeface of [base] at CSS [weight] (100–900) where Android can (API 28+), else bold from 600 up. */
internal fun owlWeighted(base: Typeface, weight: Int?, bold: Boolean, italic: Boolean): Typeface {
    if (weight != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return Typeface.create(base, weight.coerceIn(1, 1000), italic)
    }
    val strong = weight?.let { it >= 600 } ?: bold
    val style = when { strong && italic -> Typeface.BOLD_ITALIC; strong -> Typeface.BOLD; italic -> Typeface.ITALIC; else -> Typeface.NORMAL }
    return if (style == Typeface.NORMAL) base else Typeface.create(base, style)
}
