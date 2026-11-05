package cl.villagranquiroz.ohm_launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.max
import kotlin.math.min

/*
 * Native views behind OwlMediaModule. Semantics follow Omalauncher's render/Render.kt
 * (Grid, Flow/FlowRow and Sparkline; Simon Schubert and contributors, MIT); the code is Ohm's own.
 */

/** Child measure spec along one axis from a LinearLayout-style size (exact px, MATCH_PARENT or WRAP_CONTENT). */
private fun childSpec(size: Int, available: Int, availableKnown: Boolean): Int = when {
    size >= 0 -> View.MeasureSpec.makeMeasureSpec(if (availableKnown) min(size, available) else size, View.MeasureSpec.EXACTLY)
    !availableKnown -> View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    size == ViewGroup.LayoutParams.MATCH_PARENT -> View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.EXACTLY)
    else -> View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST)
}

private fun ViewGroup.paramsOf(child: View): LinearLayout.LayoutParams =
    child.layoutParams as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

/** `Grid`: [columns] equal-width cells per row, [gap] px between cells and rows; always as wide as allowed. */
@SuppressLint("ViewConstructor")
internal class OwlMediaGridView(context: Context, private val columns: Int, private val gap: Int) : ViewGroup(context) {
    private var cell = 0
    private var rowHeights: List<Int> = emptyList()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val shown = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }
        val horizontalPadding = paddingLeft + paddingRight
        val widthKnown = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        val unknownCell = { shown.maxOfOrNull { c -> c.measure(childSpec(paramsOf(c).width, 0, false), childSpec(-2, 0, false)); c.measuredWidth } ?: 0 }
        cell = if (widthKnown) OwlMediaMath.gridCell(MeasureSpec.getSize(widthMeasureSpec) - horizontalPadding, columns, gap) else unknownCell()
        val heights = shown.map { child ->
            val lp = paramsOf(child)
            val height = if (lp.height == 0 && lp.weight > 0) ViewGroup.LayoutParams.WRAP_CONTENT else lp.height
            child.measure(childSpec(lp.width, cell, true), childSpec(if (height >= 0) height else ViewGroup.LayoutParams.WRAP_CONTENT, 0, false))
            child.measuredHeight
        }
        rowHeights = OwlMediaMath.gridRows(heights, columns)
        // A child that fills its height stretches to its row's height.
        shown.forEachIndexed { i, child ->
            val lp = paramsOf(child)
            val row = rowHeights[i / columns]
            if (lp.height == ViewGroup.LayoutParams.MATCH_PARENT && child.measuredHeight != row) {
                child.measure(MeasureSpec.makeMeasureSpec(child.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(row, MeasureSpec.EXACTLY))
            }
        }
        val contentWidth = cell * columns + gap * (columns - 1)
        val width = if (widthKnown) MeasureSpec.getSize(widthMeasureSpec) else contentWidth + horizontalPadding
        val height = OwlMediaMath.gridHeight(rowHeights, gap) + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(max(height, suggestedMinimumHeight), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var index = 0
        var y = paddingTop
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val row = index / columns
            val column = index % columns
            if (column == 0 && row > 0) y += rowHeights[row - 1] + gap
            val x = paddingLeft + column * (cell + gap)
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            index++
        }
    }
}

/** `Flow`: a row whose children wrap onto new lines; [gap] px between items and lines. */
@SuppressLint("ViewConstructor")
internal class OwlMediaFlowView(
    context: Context,
    private val gap: Int,
    private val align: String?,
    private val justify: String?,
) : ViewGroup(context) {
    private var lines: List<IntRange> = emptyList()
    private var shown: List<View> = emptyList()
    private var lineWidth = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        shown = (0 until childCount).map(::getChildAt).filter { it.visibility != GONE }
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthKnown = widthMode != MeasureSpec.UNSPECIFIED
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        shown.forEach { child ->
            val lp = paramsOf(child)
            val height = if (lp.height == 0 && lp.weight > 0) ViewGroup.LayoutParams.WRAP_CONTENT else lp.height
            val width = if (lp.width == 0 && lp.weight > 0) ViewGroup.LayoutParams.WRAP_CONTENT else lp.width
            child.measure(childSpec(width, available, widthKnown), childSpec(if (height >= 0) height else ViewGroup.LayoutParams.WRAP_CONTENT, 0, false))
        }
        val widths = shown.map { it.measuredWidth }
        lines = OwlMediaMath.flowLines(widths, if (widthKnown) available else Int.MAX_VALUE, gap)
        val content = lines.maxOfOrNull { line -> line.sumOf { widths[it] } + gap * (line.count() - 1) } ?: 0
        lineWidth = if (widthMode == MeasureSpec.EXACTLY) available else content
        val heights = lines.map { line -> line.maxOf { shown[it].measuredHeight } }
        val width = when (widthMode) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            MeasureSpec.AT_MOST -> min(content + paddingLeft + paddingRight, MeasureSpec.getSize(widthMeasureSpec))
            else -> content + paddingLeft + paddingRight
        }
        val height = heights.sum() + gap * (heights.size - 1).coerceAtLeast(0) + paddingTop + paddingBottom
        setMeasuredDimension(max(width, suggestedMinimumWidth), resolveSize(max(height, suggestedMinimumHeight), heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val available = if (lineWidth > 0) min(lineWidth, r - l - paddingLeft - paddingRight) else r - l - paddingLeft - paddingRight
        var y = paddingTop
        for (line in lines) {
            val items = line.map { shown[it] }
            val height = items.maxOf { it.measuredHeight }
            val xs = OwlMediaMath.justify(items.map { it.measuredWidth }, available, gap, justify)
            items.forEachIndexed { i, child ->
                val top = y + when (align) {
                    "top", "start" -> 0
                    "bottom", "end" -> height - child.measuredHeight
                    else -> (height - child.measuredHeight) / 2
                }
                val x = paddingLeft + xs[i]
                child.layout(x, top, x + child.measuredWidth, top + child.measuredHeight)
            }
            y += height + gap
        }
    }
}

/** `Sparkline`: a line through [values], optionally filled below; full width × 48dp unless sized. */
@SuppressLint("ViewConstructor")
internal class OwlMediaSparklineView(
    context: Context,
    private val values: List<Double>,
    private val min: Double?,
    private val max: Double?,
    private val color: Int,
    private val areaColor: Int?,
    private val thickness: Float,
    private val defaultHeight: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val line = Path()
    private val area = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) suggestedMinimumWidth else MeasureSpec.getSize(widthMeasureSpec)
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> min(defaultHeight, MeasureSpec.getSize(heightMeasureSpec))
            else -> defaultHeight
        }
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (width - paddingLeft - paddingRight).toFloat()
        val h = (height - paddingTop - paddingBottom).toFloat()
        if (w <= 0f || h <= 0f) return
        val (lo, hi) = OwlMediaMath.sparkRange(values, min, max)
        val points = OwlMediaMath.sparkPoints(values, w, h, lo, hi)
        if (points.isEmpty()) return
        line.reset()
        for (i in points.indices step 2) {
            val x = paddingLeft + points[i]
            val y = paddingTop + points[i + 1]
            if (i == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        if (areaColor != null) {
            area.reset()
            area.addPath(line)
            area.lineTo(paddingLeft + w, paddingTop + h)
            area.lineTo(paddingLeft.toFloat(), paddingTop + h)
            area.close()
            paint.style = Paint.Style.FILL
            paint.color = areaColor
            canvas.drawPath(area, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = thickness
        paint.color = color
        canvas.drawPath(line, paint)
    }
}
