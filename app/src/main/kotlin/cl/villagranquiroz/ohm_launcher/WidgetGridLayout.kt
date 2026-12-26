package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class GridPixelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal data class WidgetGridCell(val column: Int, val row: Int)
internal data class WidgetGridRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height

    fun overlaps(other: WidgetGridRect): Boolean =
        x < other.right && other.x < right && y < other.bottom && other.y < bottom
}

internal enum class ResizeCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

internal object WidgetEditModePolicy {
    fun shouldExit(editing: Boolean, tapCount: Int): Boolean = editing && tapCount >= 2
}

internal object WidgetResizeGeometry {
    fun resize(
        rect: WidgetGridRect,
        corner: ResizeCorner,
        deltaColumns: Int,
        deltaRows: Int,
        gridColumns: Int,
        gridRows: Int,
    ): WidgetGridRect {
        require(gridColumns > 0 && gridRows > 0)
        val left = rect.x.coerceIn(0, gridColumns - 1)
        val top = rect.y.coerceIn(0, gridRows - 1)
        val right = (left + rect.width.coerceAtLeast(1)).coerceAtMost(gridColumns)
        val bottom = (top + rect.height.coerceAtLeast(1)).coerceAtMost(gridRows)
        val resizedLeft = if (corner == ResizeCorner.TOP_LEFT || corner == ResizeCorner.BOTTOM_LEFT) {
            (left + deltaColumns).coerceIn(0, right - 1)
        } else left
        val resizedRight = if (corner == ResizeCorner.TOP_RIGHT || corner == ResizeCorner.BOTTOM_RIGHT) {
            (right + deltaColumns).coerceIn(left + 1, gridColumns)
        } else right
        val resizedTop = if (corner == ResizeCorner.TOP_LEFT || corner == ResizeCorner.TOP_RIGHT) {
            (top + deltaRows).coerceIn(0, bottom - 1)
        } else top
        val resizedBottom = if (corner == ResizeCorner.BOTTOM_LEFT || corner == ResizeCorner.BOTTOM_RIGHT) {
            (bottom + deltaRows).coerceIn(top + 1, gridRows)
        } else bottom
        return WidgetGridRect(
            resizedLeft,
            resizedTop,
            resizedRight - resizedLeft,
            resizedBottom - resizedTop,
        )
    }
}

internal object WidgetGridGeometry {
    fun bounds(
        width: Int,
        height: Int,
        columns: Int,
        rows: Int,
        x: Int,
        y: Int,
        cellWidth: Int,
        cellHeight: Int,
    ): GridPixelBounds {
        require(width >= 0 && height >= 0 && columns > 0 && rows > 0)
        val left = (x.coerceIn(0, columns - 1) * width) / columns
        val top = (y.coerceIn(0, rows - 1) * height) / rows
        val rightColumn = (x.coerceIn(0, columns - 1) + cellWidth.coerceAtLeast(1)).coerceAtMost(columns)
        val bottomRow = (y.coerceIn(0, rows - 1) + cellHeight.coerceAtLeast(1)).coerceAtMost(rows)
        val right = ceil(rightColumn * width.toDouble() / columns).toInt()
        val bottom = ceil(bottomRow * height.toDouble() / rows).toInt()
        return GridPixelBounds(left, top, right, bottom)
    }

    fun cellAt(width: Int, height: Int, columns: Int, rows: Int, x: Float, y: Float): WidgetGridCell {
        require(width > 0 && height > 0 && columns > 0 && rows > 0)
        return WidgetGridCell(
            ((x / width) * columns).toInt().coerceIn(0, columns - 1),
            ((y / height) * rows).toInt().coerceIn(0, rows - 1),
        )
    }

    fun movedCell(
        width: Int,
        height: Int,
        columns: Int,
        rows: Int,
        currentLeft: Int,
        currentTop: Int,
        deltaX: Float,
        deltaY: Float,
    ): WidgetGridCell = cellAt(
        width,
        height,
        columns,
        rows,
        currentLeft + deltaX,
        currentTop + deltaY,
    )

    /** Smoothly snaps a dragged widget's top-left corner to the nearest grid cell (rounding to cell centers). */
    fun snappedMovedCell(
        width: Int,
        height: Int,
        columns: Int,
        rows: Int,
        currentLeft: Int,
        currentTop: Int,
        deltaX: Float,
        deltaY: Float,
        widgetColumns: Int,
        widgetRows: Int,
    ): WidgetGridCell {
        require(width > 0 && height > 0 && columns > 0 && rows > 0)
        val w = widgetColumns.coerceIn(1, columns)
        val h = widgetRows.coerceIn(1, rows)
        val col = (((currentLeft + deltaX) / width) * columns).roundToInt().coerceIn(0, columns - w)
        val row = (((currentTop + deltaY) / height) * rows).roundToInt().coerceIn(0, rows - h)
        return WidgetGridCell(col, row)
    }
}

/**
 * Pure non-overlapping grid placement, move (with swap & reflow push) and resize solver.
 * Guarantees two widgets never land on top of each other after dragging or resizing.
 */
internal object WidgetGridCollision {
    data class MoveResolution(
        val targetRect: WidgetGridRect,
        val layout: Map<Int, WidgetGridRect>,
        val valid: Boolean,
    )

    fun clamp(rect: WidgetGridRect, columns: Int, rows: Int): WidgetGridRect {
        require(columns > 0 && rows > 0)
        val w = rect.width.coerceIn(1, columns)
        val h = rect.height.coerceIn(1, rows)
        val x = rect.x.coerceIn(0, columns - w)
        val y = rect.y.coerceIn(0, rows - h)
        return WidgetGridRect(x, y, w, h)
    }

    fun firstFreeRect(
        width: Int,
        height: Int,
        occupied: List<WidgetGridRect>,
        columns: Int,
        rows: Int,
    ): WidgetGridRect? {
        val w = width.coerceIn(1, columns)
        val h = height.coerceIn(1, rows)
        for (y in 0..rows - h) {
            for (x in 0..columns - w) {
                val candidate = WidgetGridRect(x, y, w, h)
                if (occupied.none { it.overlaps(candidate) }) return candidate
            }
        }
        return null
    }

    fun nearestFreeRect(
        preferredX: Int,
        preferredY: Int,
        width: Int,
        height: Int,
        occupied: List<WidgetGridRect>,
        columns: Int,
        rows: Int,
    ): WidgetGridRect? {
        val w = width.coerceIn(1, columns)
        val h = height.coerceIn(1, rows)
        var best: WidgetGridRect? = null
        var bestScore = Int.MAX_VALUE
        for (y in 0..rows - h) {
            for (x in 0..columns - w) {
                val candidate = WidgetGridRect(x, y, w, h)
                if (occupied.any { it.overlaps(candidate) }) continue
                val dist = abs(x - preferredX) + abs(y - preferredY)
                if (dist < bestScore) {
                    bestScore = dist
                    best = candidate
                }
            }
        }
        return best
    }

    /**
     * Resolves moving [movingIndex] to [desiredCell]:
     * 1. Free spot -> place directly.
     * 2. Single overlapping neighbor -> swap if neighbor fits in moving widget's original spot.
     * 3. Reflow/push colliding neighbors to nearest free cells.
     * 4. Nearest free spot to [desiredCell] without moving neighbors.
     * 5. Blocked -> keep original layout with `valid = false`.
     */
    fun resolveMove(
        movingIndex: Int,
        desiredCell: WidgetGridCell,
        widgets: List<WidgetGridRect>,
        columns: Int,
        rows: Int,
    ): MoveResolution {
        val original = clamp(widgets[movingIndex], columns, rows)
        val clamped = widgets.map { clamp(it, columns, rows) }
        val desired = clamp(WidgetGridRect(desiredCell.column, desiredCell.row, original.width, original.height), columns, rows)
        val others = clamped.indices.filter { it != movingIndex }
        val colliding = others.filter { clamped[it].overlaps(desired) }

        if (colliding.isEmpty()) {
            return MoveResolution(desired, mapOf(movingIndex to desired), valid = true)
        }

        // 2. Clean swap when dropping onto a single sibling.
        if (colliding.size == 1) {
            val otherIdx = colliding.first()
            val otherRect = clamped[otherIdx]
            val swappedOther = clamp(WidgetGridRect(original.x, original.y, otherRect.width, otherRect.height), columns, rows)
            val restOccupied = others.filter { it != otherIdx }.map { clamped[it] } + desired
            if (restOccupied.none { it.overlaps(swappedOther) }) {
                return MoveResolution(
                    desired,
                    mapOf(movingIndex to desired, otherIdx to swappedOther),
                    valid = true,
                )
            }
        }

        // 3. Push/reflow colliding neighbors to their nearest available slots.
        val placed = HashMap<Int, WidgetGridRect>()
        placed[movingIndex] = desired
        others.filter { it !in colliding }.forEach { placed[it] = clamped[it] }
        var allPushed = true
        for (idx in colliding) {
            val rect = clamped[idx]
            val spot = nearestFreeRect(rect.x, rect.y, rect.width, rect.height, placed.values.toList(), columns, rows)
            if (spot == null) {
                allPushed = false
                break
            }
            placed[idx] = spot
        }
        if (allPushed) {
            val changed = placed.filter { (idx, rect) -> rect != clamped[idx] }
            return MoveResolution(desired, changed.ifEmpty { mapOf(movingIndex to desired) }, valid = true)
        }

        // 4. Nearest free spot for the moving widget without disturbing neighbors.
        val staticOthers = others.map { clamped[it] }
        val fallback = nearestFreeRect(desired.x, desired.y, original.width, original.height, staticOthers, columns, rows)
        if (fallback != null && fallback != original) {
            return MoveResolution(fallback, mapOf(movingIndex to fallback), valid = true)
        }

        return MoveResolution(original, emptyMap(), valid = false)
    }

    /**
     * Resolves resizing [index] toward [proposed] without ever overlapping another widget.
     * Steps back toward [original] if the proposed rect collides with any sibling.
     */
    fun resolveResize(
        index: Int,
        original: WidgetGridRect,
        proposed: WidgetGridRect,
        widgets: List<WidgetGridRect>,
        columns: Int,
        rows: Int,
    ): WidgetGridRect {
        val clampedOriginal = clamp(original, columns, rows)
        val clampedProposed = clamp(proposed, columns, rows)
        val others = widgets.indices.filter { it != index }.map { clamp(widgets[it], columns, rows) }
        if (others.none { it.overlaps(clampedProposed) }) return clampedProposed

        // Try axis-by-axis partial resize so dragging a corner slides smoothly along a neighbor's edge.
        val horizontalOnly = clamp(
            WidgetGridRect(clampedProposed.x, clampedOriginal.y, clampedProposed.width, clampedOriginal.height),
            columns,
            rows,
        )
        val verticalOnly = clamp(
            WidgetGridRect(clampedOriginal.x, clampedProposed.y, clampedOriginal.width, clampedProposed.height),
            columns,
            rows,
        )
        val horizontalFree = horizontalOnly != clampedOriginal && others.none { it.overlaps(horizontalOnly) }
        val verticalFree = verticalOnly != clampedOriginal && others.none { it.overlaps(verticalOnly) }
        return when {
            horizontalFree && verticalFree -> {
                val hDelta = abs(horizontalOnly.width - clampedOriginal.width)
                val vDelta = abs(verticalOnly.height - clampedOriginal.height)
                if (hDelta >= vDelta) horizontalOnly else verticalOnly
            }
            horizontalFree -> horizontalOnly
            verticalFree -> verticalOnly
            else -> clampedOriginal
        }
    }
}

/** Fixed launcher grid that lays out native widget views from persisted cell geometry. */
class WidgetGridLayout @JvmOverloads constructor(
    context: Context,
    attributes: AttributeSet? = null,
) : ViewGroup(context, attributes) {
    internal var columns: Int = DEFAULT_COLUMNS
        private set
    internal var rows: Int = DEFAULT_ROWS
        private set

    private var gridOverlayVisible = false
    private var ghostRect: WidgetGridRect? = null
    private var ghostValid = true

    private val gridLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1f
    }
    private val ghostFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ghostStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 2f
    }
    private val ghostDrawRect = RectF()
    private var accentColor = 0xFF66E0FF.toInt()
    private var errorColor = 0xFFF7768E.toInt()

    private class GridParams(
        var column: Int,
        var row: Int,
        var columns: Int,
        var rows: Int,
        val centered: Boolean,
        var widgetIndex: Int = -1,
    ) : LayoutParams(WRAP_CONTENT, WRAP_CONTENT)

    fun addWidget(view: View, node: WidgetNode, widgetIndex: Int = -1) {
        val width = if (node.raw.has("w")) node.width else node.span ?: node.width
        addView(view, GridParams(node.x, node.y, width, node.height, false, widgetIndex))
    }

    fun addCentered(view: View) {
        addView(view, GridParams(0, 0, columns, rows, true))
    }

    fun configureGrid(columns: Int, rows: Int) {
        if (this.columns == columns.coerceIn(1, 64) && this.rows == rows.coerceIn(1, 64)) return
        this.columns = columns.coerceIn(1, 64)
        this.rows = rows.coerceIn(1, 64)
        requestLayout()
    }

    internal fun setGridOverlayVisible(
        visible: Boolean,
        lineColor: Int,
        accent: Int,
        error: Int,
    ) {
        gridOverlayVisible = visible
        gridLinePaint.color = lineColor
        accentColor = accent
        errorColor = error
        if (!visible) ghostRect = null
        setWillNotDraw(!visible && ghostRect == null)
        invalidate()
    }

    internal fun setDropGhost(rect: WidgetGridRect?, valid: Boolean = true) {
        if (ghostRect == rect && ghostValid == valid) return
        ghostRect = rect
        ghostValid = valid
        setWillNotDraw(!gridOverlayVisible && ghostRect == null)
        invalidate()
    }

    internal fun cellAt(x: Float, y: Float): WidgetGridCell = WidgetGridGeometry.cellAt(
        (width - paddingLeft - paddingRight).coerceAtLeast(1),
        (height - paddingTop - paddingBottom).coerceAtLeast(1),
        columns,
        rows,
        x - paddingLeft,
        y - paddingTop,
    )

    internal fun movedCell(view: View, deltaX: Float, deltaY: Float): WidgetGridCell =
        WidgetGridGeometry.movedCell(
            width = (width - paddingLeft - paddingRight).coerceAtLeast(1),
            height = (height - paddingTop - paddingBottom).coerceAtLeast(1),
            columns = columns,
            rows = rows,
            currentLeft = view.left - paddingLeft,
            currentTop = view.top - paddingTop,
            deltaX = deltaX,
            deltaY = deltaY,
        )

    internal fun snappedMovedCell(
        view: View,
        deltaX: Float,
        deltaY: Float,
        widgetColumns: Int,
        widgetRows: Int,
    ): WidgetGridCell = WidgetGridGeometry.snappedMovedCell(
        width = (width - paddingLeft - paddingRight).coerceAtLeast(1),
        height = (height - paddingTop - paddingBottom).coerceAtLeast(1),
        columns = columns,
        rows = rows,
        currentLeft = view.left - paddingLeft,
        currentTop = view.top - paddingTop,
        deltaX = deltaX,
        deltaY = deltaY,
        widgetColumns = widgetColumns,
        widgetRows = widgetRows,
    )

    internal fun previewWidget(view: View, rect: WidgetGridRect) {
        val params = view.layoutParams as? GridParams ?: return
        if (params.column == rect.x && params.row == rect.y && params.columns == rect.width && params.rows == rect.height) {
            return
        }
        params.column = rect.x
        params.row = rect.y
        params.columns = rect.width
        params.rows = rect.height
        requestLayout()
    }

    internal fun previewWidgetIndices(rects: Map<Int, WidgetGridRect>, excludeIndex: Int = -1) {
        var changed = false
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val params = child.layoutParams as? GridParams ?: continue
            if (params.widgetIndex < 0 || params.widgetIndex == excludeIndex) continue
            val target = rects[params.widgetIndex] ?: continue
            if (params.column != target.x || params.row != target.y ||
                params.columns != target.width || params.rows != target.height
            ) {
                params.column = target.x
                params.row = target.y
                params.columns = target.width
                params.rows = target.height
                changed = true
            }
        }
        if (changed) requestLayout()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val availableWidth = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val availableHeight = (height - paddingTop - paddingBottom).coerceAtLeast(0)
        if (availableWidth <= 0 || availableHeight <= 0) return

        if (gridOverlayVisible) {
            val left = paddingLeft.toFloat()
            val top = paddingTop.toFloat()
            val right = (paddingLeft + availableWidth).toFloat()
            val bottom = (paddingTop + availableHeight).toFloat()
            for (c in 0..columns) {
                val x = left + (c * availableWidth.toFloat() / columns)
                canvas.drawLine(x, top, x, bottom, gridLinePaint)
            }
            for (r in 0..rows) {
                val y = top + (r * availableHeight.toFloat() / rows)
                canvas.drawLine(left, y, right, y, gridLinePaint)
            }
        }

        ghostRect?.let { rect ->
            val bounds = WidgetGridGeometry.bounds(
                availableWidth, availableHeight, columns, rows,
                rect.x, rect.y, rect.width, rect.height,
            )
            val inset = resources.displayMetrics.density * 2f
            val radius = resources.displayMetrics.density * 10f
            ghostDrawRect.set(
                paddingLeft + bounds.left + inset,
                paddingTop + bounds.top + inset,
                paddingLeft + bounds.right - inset,
                paddingTop + bounds.bottom - inset,
            )
            val color = if (ghostValid) accentColor else errorColor
            ghostFillPaint.color = (color and 0x00FFFFFF) or 0x33000000
            ghostStrokePaint.color = (color and 0x00FFFFFF) or 0xDD000000.toInt()
            canvas.drawRoundRect(ghostDrawRect, radius, radius, ghostFillPaint)
            canvas.drawRoundRect(ghostDrawRect, radius, radius, ghostStrokePaint)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val measuredHeight = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(measuredWidth, measuredHeight)
        val availableWidth = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
        val availableHeight = (measuredHeight - paddingTop - paddingBottom).coerceAtLeast(0)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val params = child.layoutParams as GridParams
            if (params.centered) {
                child.measure(
                    MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST),
                )
            } else {
                val bounds = WidgetGridGeometry.bounds(
                    availableWidth, availableHeight, columns, rows,
                    params.column, params.row, params.columns, params.rows,
                )
                child.measure(
                    MeasureSpec.makeMeasureSpec((bounds.right - bounds.left).coerceAtLeast(1), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec((bounds.bottom - bounds.top).coerceAtLeast(1), MeasureSpec.EXACTLY),
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val availableWidth = (right - left - paddingLeft - paddingRight).coerceAtLeast(0)
        val availableHeight = (bottom - top - paddingTop - paddingBottom).coerceAtLeast(0)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val params = child.layoutParams as GridParams
            if (params.centered) {
                val childLeft = paddingLeft + (availableWidth - child.measuredWidth) / 2
                val childTop = paddingTop + (availableHeight - child.measuredHeight) / 2
                child.layout(childLeft, childTop, childLeft + child.measuredWidth, childTop + child.measuredHeight)
            } else {
                val bounds = WidgetGridGeometry.bounds(
                    availableWidth, availableHeight, columns, rows,
                    params.column, params.row, params.columns, params.rows,
                )
                child.layout(
                    paddingLeft + bounds.left,
                    paddingTop + bounds.top,
                    paddingLeft + bounds.right,
                    paddingTop + bounds.bottom,
                )
            }
        }
    }

    companion object {
        const val DEFAULT_COLUMNS = 14
        const val DEFAULT_ROWS = 10
    }
}
