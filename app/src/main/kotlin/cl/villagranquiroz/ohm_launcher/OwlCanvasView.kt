package cl.villagranquiroz.ohm_launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import dev.omalauncher.widgets.lang.*
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A native OWL Canvas: evaluates its drawing into a display list ([OwlCanvasPainter]) on each
 * draw and replays it on an android.graphics.Canvas scaled from dp to pixels. Semantics follow
 * Omalauncher's render/Canvas.kt (Simon Schubert and contributors, MIT).
 */
@SuppressLint("ViewConstructor")
internal class OwlCanvasView(
    context: Context,
    private val node: OwlWidgetRuntime.Node,
    private val ctx: OwlRenderContext,
) : View(context) {
    private val sprites = IdentityHashMap<Value, Sprite>()
    private val replay = OwlCanvasReplay(context, ctx.runtime.program)
    private val clipPath = Path()
    private val fallbackPx = (DEFAULT_DP * ctx.density).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Unsized, a Canvas fills what it is given (upstream: fillMaxSize); unbounded, a default square.
        fun size(spec: Int) = when (MeasureSpec.getMode(spec)) {
            MeasureSpec.UNSPECIFIED -> fallbackPx
            else -> MeasureSpec.getSize(spec)
        }
        setMeasuredDimension(size(widthMeasureSpec), size(heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = ctx.density
        val w = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val h = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        val list = OwlCanvasPainter(ctx.runtime, d, ctx.color(null, "foreground"), sprites).paint(node, w / d.toDouble(), h / d.toDouble())
        val count = canvas.save()
        try {
            // clip: true keeps the drawing inside the node's rounded corners (`radius`).
            if (node.props["clip"]?.truthy == true) {
                val r = ctx.number(node.props["radius"], 0.0).toFloat().coerceAtLeast(0f) * d
                clipPath.rewind()
                clipPath.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
                canvas.clipPath(clipPath)
            }
            canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
            canvas.scale(d, d)
            replay.draw(canvas, list, d)
        } catch (error: RuntimeException) {
            ctx.runtime.report("Canvas: ${error.message ?: error.javaClass.simpleName}")
        } finally {
            canvas.restoreToCount(count)
        }
        // An animated widget reads `time` (stage C's frame clock): draw again next frame while visibly active.
        if (ctx.runtime.program.animated && isShown && windowVisibility == VISIBLE && ctx.runtime.timeRead) {
            postInvalidateOnAnimation()
        }
    }

    // ---- onPress / onRelease / onDrag / onDragEnd (coordinates in dp) ---------------------------

    private val press = node.handlers["onPress"]
    private val release = node.handlers["onRelease"]
    private val drag = node.handlers["onDrag"]
    private val dragEnd = node.handlers["onDragEnd"]
    private val dragAxis = node.props["drag"]?.toString()
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMove = 0L
    private var dragging = false
    private var repeats = 0
    private val repeat = object : Runnable {
        override fun run() {
            press?.invoke(listOf(Num((downX / ctx.density).toDouble()), Num((downY / ctx.density).toDouble()), Num((++repeats).toDouble())))
            postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val wantsTouch get() = press != null || release != null || drag != null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!wantsTouch) return super.onTouchEvent(event)
        val d = ctx.density
        fun dp(px: Float) = Num((px / d).toDouble())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; lastX = event.x; lastY = event.y
                dragging = false
                repeats = 0
                if (drag != null) {
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                    // Keep a pager or scroll view around from taking the drag.
                    if (dragAxis == null) parent?.requestDisallowInterceptTouchEvent(true)
                }
                press?.invoke(listOf(dp(event.x), dp(event.y), Num(0.0)))
                if (press != null && node.props["repeats"]?.truthy == true) postDelayed(repeat, REPEAT_DELAY_MS)
                super.onTouchEvent(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (drag != null) {
                    velocity?.addMovement(event)
                    var dx = event.x - lastX
                    var dy = event.y - lastY
                    if (dragAxis == "horizontal") dy = 0f
                    if (dragAxis == "vertical") dx = 0f
                    if (!dragging) {
                        val tx = if (dragAxis == "vertical") 0f else event.x - downX
                        val ty = if (dragAxis == "horizontal") 0f else event.y - downY
                        if (abs(tx) > slop || abs(ty) > slop) {
                            dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            removeCallbacks(repeat)
                            // A drag is not a tap or a long press.
                            val cancel = MotionEvent.obtain(event)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.onTouchEvent(cancel)
                            cancel.recycle()
                        }
                    }
                    if (dragging && (dx != 0f || dy != 0f)) {
                        lastX = event.x; lastY = event.y
                        lastMove = event.eventTime
                        drag.invoke(listOf(dp(dx), dp(dy), dp(event.x), dp(event.y)))
                    } else if (!dragging) super.onTouchEvent(event)
                } else super.onTouchEvent(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(repeat)
                if (dragging) {
                    val tracker = velocity
                    // A finger that stopped before it lifted lets go at rest; a cancelled drag too.
                    val still = event.eventTime - lastMove > STOPPED_MS || event.actionMasked == MotionEvent.ACTION_CANCEL
                    var vx = 0f
                    var vy = 0f
                    if (!still && tracker != null) {
                        tracker.addMovement(event)
                        tracker.computeCurrentVelocity(1000)
                        vx = if (dragAxis == "vertical") 0f else tracker.xVelocity / d
                        vy = if (dragAxis == "horizontal") 0f else tracker.yVelocity / d
                    }
                    dragEnd?.invoke(listOf(Num(vx.toDouble()), Num(vy.toDouble())))
                } else super.onTouchEvent(event)
                velocity?.recycle()
                velocity = null
                dragging = false
                release?.invoke(emptyList())
            }
            else -> super.onTouchEvent(event)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(repeat)
        velocity?.recycle()
        velocity = null
        replay.clearBitmaps()
        super.onDetachedFromWindow()
    }

    companion object {
        const val DEFAULT_DP = 120.0
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 80L
        const val STOPPED_MS = 40L
    }
}

/** Replays an [OwlDrawCmd] list on an android.graphics.Canvas already scaled to dp. */
internal class OwlCanvasReplay(private val context: Context, private val program: Program) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val bitmaps = HashMap<String, Bitmap?>()
    private val nerd: Typeface? by lazy { runCatching { NerdFont.load(context) }.getOrNull() }

    fun draw(canvas: Canvas, list: List<OwlDrawCmd>, density: Float) {
        val base = canvas.saveCount
        for (cmd in list) when (cmd) {
            OwlDrawCmd.Save -> canvas.save()
            OwlDrawCmd.Restore -> if (canvas.saveCount > base) canvas.restore()
            is OwlDrawCmd.Translate -> canvas.translate(cmd.dx, cmd.dy)
            is OwlDrawCmd.Rotate -> canvas.rotate(cmd.degrees, cmd.px, cmd.py)
            is OwlDrawCmd.Scale -> canvas.scale(cmd.sx, cmd.sy, cmd.px, cmd.py)
            is OwlDrawCmd.Clip -> canvas.clipRect(cmd.x, cmd.y, cmd.x + cmd.w, cmd.y + cmd.h)
            is OwlDrawCmd.Layer -> canvas.saveLayerAlpha(null, (cmd.alpha * 255).roundToInt().coerceIn(0, 255))
            is OwlDrawCmd.Rect -> shape(cmd.style) { p ->
                rect.set(cmd.x, cmd.y, cmd.x + cmd.w, cmd.y + cmd.h)
                if (cmd.radius > 0f) canvas.drawRoundRect(rect, cmd.radius, cmd.radius, p) else canvas.drawRect(rect, p)
            }
            is OwlDrawCmd.Circle -> shape(cmd.style) { p -> canvas.drawCircle(cmd.cx, cmd.cy, cmd.r, p) }
            is OwlDrawCmd.Arc -> shape(cmd.style) { p ->
                rect.set(cmd.cx - cmd.r, cmd.cy - cmd.r, cmd.cx + cmd.r, cmd.cy + cmd.r)
                canvas.drawArc(rect, cmd.startDegrees, cmd.sweepDegrees, p === fill, p)
            }
            is OwlDrawCmd.Line -> {
                setup(stroke, cmd.brush, cmd.alpha)
                stroke.strokeWidth = cmd.width
                stroke.strokeCap = cap(cmd.cap)
                canvas.drawLine(cmd.x0, cmd.y0, cmd.x1, cmd.y1, stroke)
            }
            is OwlDrawCmd.Path -> shape(cmd.style) { p ->
                path.rewind()
                val pts = cmd.points
                path.moveTo(pts[0], pts[1])
                var i = 2
                while (i + 1 < pts.size) { path.lineTo(pts[i], pts[i + 1]); i += 2 }
                if (cmd.closed) path.close()
                canvas.drawPath(path, p)
            }
            is OwlDrawCmd.Text -> drawText(canvas, cmd, density)
            is OwlDrawCmd.Image -> drawImage(canvas, cmd)
        }
        canvas.restoreToCount(base)
    }

    private inline fun shape(style: OwlPaintStyle, draw: (Paint) -> Unit) {
        style.fill?.let { setup(fill, it, style.alpha); draw(fill) }
        style.stroke?.let {
            setup(stroke, it, style.alpha)
            stroke.strokeWidth = style.width
            stroke.strokeCap = cap(style.cap)
            draw(stroke)
        }
    }

    private fun cap(cap: OwlCap) = when (cap) {
        OwlCap.ROUND -> Paint.Cap.ROUND
        OwlCap.SQUARE -> Paint.Cap.SQUARE
        OwlCap.BUTT -> Paint.Cap.BUTT
    }

    private fun setup(paint: Paint, brush: OwlBrush, alpha: Float) {
        when (brush) {
            is OwlBrush.Solid -> {
                paint.shader = null
                paint.color = brush.argb
                if (alpha < 1f) paint.alpha = (paint.alpha * alpha).roundToInt().coerceIn(0, 255)
            }
            is OwlBrush.Linear -> {
                paint.color = 0xFF000000.toInt()
                paint.shader = LinearGradient(brush.x0, brush.y0, brush.x1, brush.y1, colors(brush.colors), null, Shader.TileMode.CLAMP)
                paint.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
            }
            is OwlBrush.Radial -> {
                paint.color = 0xFF000000.toInt()
                paint.shader = RadialGradient(brush.cx, brush.cy, brush.radius, colors(brush.colors), null, Shader.TileMode.CLAMP)
                paint.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
            }
        }
    }

    private fun colors(list: List<Int>): IntArray = when (list.size) {
        0 -> intArrayOf(0, 0)
        1 -> intArrayOf(list[0], list[0])
        else -> list.toIntArray()
    }

    private fun typeface(font: String?, bold: Boolean, italic: Boolean): Typeface {
        val base = when (font) {
            "sans" -> Typeface.SANS_SERIF
            "serif" -> Typeface.SERIF
            "icon" -> nerd ?: Typeface.MONOSPACE
            else -> Typeface.MONOSPACE
        }
        val style = when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return if (style == Typeface.NORMAL) base else Typeface.create(base, style)
    }

    /** Text is laid out in pixels, with the dp scale undone, so glyphs stay sharp. */
    private fun drawText(canvas: Canvas, cmd: OwlDrawCmd.Text, density: Float) {
        val fontScale = context.resources.configuration.fontScale
        fun style(span: OwlTextSpan) {
            val size = span.size ?: cmd.size
            text.typeface = typeface(span.font ?: cmd.font, span.bold ?: cmd.bold, span.italic ?: cmd.italic)
            text.textSize = size * fontScale * density
            text.letterSpacing = cmd.letterSpacing?.let { it / size } ?: 0f
            text.color = span.color ?: cmd.color
            if (cmd.alpha < 1f) text.alpha = (text.alpha * cmd.alpha).roundToInt().coerceIn(0, 255)
        }
        // Lines of the spans: a "\n" inside one starts the next line.
        val lines = ArrayList<MutableList<OwlTextSpan>>().apply { add(ArrayList()) }
        for (span in cmd.spans) {
            span.text.split('\n').forEachIndexed { i, piece ->
                if (i > 0) lines.add(ArrayList())
                if (piece.isNotEmpty()) lines.last().add(span.copy(text = piece))
            }
        }
        var lineHeight = 0f
        var ascent = 0f
        val widths = FloatArray(lines.size)
        lines.forEachIndexed { i, line ->
            if (line.isEmpty()) style(OwlTextSpan(""))
            for (span in line) {
                style(span)
                widths[i] += text.measureText(span.text)
            }
            val fm = text.fontMetrics
            lineHeight = maxOf(lineHeight, fm.descent - fm.ascent)
            ascent = maxOf(ascent, -fm.ascent)
        }
        val count = canvas.save()
        canvas.scale(1 / density, 1 / density)
        val x = cmd.x * density
        var top = cmd.y * density - lineHeight * lines.size / 2
        lines.forEachIndexed { i, line ->
            var left = when (cmd.align) {
                "center" -> x - widths[i] / 2
                "end" -> x - widths[i]
                else -> x
            }
            for (span in line) {
                style(span)
                canvas.drawText(span.text, left, top + ascent, text)
                left += text.measureText(span.text)
            }
            top += lineHeight
        }
        canvas.restoreToCount(count)
    }

    /** Images bundled with the widget (`asset:`) only; other sources draw nothing in Ohm yet. */
    private fun drawImage(canvas: Canvas, cmd: OwlDrawCmd.Image) {
        val bitmap = bitmap(cmd.src) ?: return
        rect.set(cmd.x, cmd.y, cmd.x + cmd.w, cmd.y + cmd.h)
        image.alpha = (255 * cmd.alpha).roundToInt().coerceIn(0, 255)
        // An alpha-only image is a shape: color it like one.
        image.colorFilter = if (bitmap.config == Bitmap.Config.ALPHA_8) PorterDuffColorFilter(cmd.tint ?: 0xFFFFFFFF.toInt(), PorterDuff.Mode.SRC_IN) else null
        canvas.drawBitmap(bitmap, null, rect, image)
    }

    fun clearBitmaps() {
        bitmaps.clear()
    }

    private fun bitmap(src: String): Bitmap? {
        if (!src.startsWith("asset:")) return null
        if (src in bitmaps) return bitmaps[src]
        if (bitmaps.size >= MAX_BITMAPS) bitmaps.clear()
        val bytes = program.asset(src.removePrefix("asset:"))
        val decoded = bytes?.takeIf { it.size <= MAX_IMAGE_BYTES }?.let {
            runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull()
        }
        bitmaps[src] = decoded
        return decoded
    }

    companion object {
        const val MAX_BITMAPS = 32
        const val MAX_IMAGE_BYTES = 8 shl 20
    }
}
