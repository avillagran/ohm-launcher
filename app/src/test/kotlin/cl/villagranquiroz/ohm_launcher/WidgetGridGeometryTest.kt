package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetGridGeometryTest {
    @Test
    fun mapsGridCellsToPixelBoundsAndClampsOverflow() {
        assertEquals(GridPixelBounds(100, 200, 300, 400), WidgetGridGeometry.bounds(1000, 1000, 10, 5, 1, 1, 2, 1))
        assertEquals(GridPixelBounds(800, 800, 1000, 1000), WidgetGridGeometry.bounds(1000, 1000, 10, 5, 8, 4, 9, 9))
    }

    @Test
    fun mapsPixelsBackToGridCells() {
        assertEquals(WidgetGridCell(5, 2), WidgetGridGeometry.cellAt(1000, 1000, 10, 5, 550f, 450f))
        assertEquals(WidgetGridCell(9, 4), WidgetGridGeometry.cellAt(1000, 1000, 10, 5, 2000f, 2000f))
    }

    @Test
    fun mapsDirectEditDragFromTheWidgetsTopLeftToANewCell() {
        assertEquals(
            WidgetGridCell(4, 3),
            WidgetGridGeometry.movedCell(
                width = 1000,
                height = 1000,
                columns = 10,
                rows = 5,
                currentLeft = 100,
                currentTop = 200,
                deltaX = 350f,
                deltaY = 450f,
            ),
        )
    }

    @Test
    fun resizesFromEveryCornerWhileKeepingTheOppositeCornerFixed() {
        val original = WidgetGridRect(x = 2, y = 3, width = 4, height = 3)

        assertEquals(
            WidgetGridRect(2, 3, 7, 5),
            WidgetResizeGeometry.resize(original, ResizeCorner.BOTTOM_RIGHT, 3, 2, 14, 10),
        )
        assertEquals(
            WidgetGridRect(4, 4, 2, 2),
            WidgetResizeGeometry.resize(original, ResizeCorner.TOP_LEFT, 2, 1, 14, 10),
        )
        assertEquals(
            WidgetGridRect(2, 4, 6, 2),
            WidgetResizeGeometry.resize(original, ResizeCorner.TOP_RIGHT, 2, 1, 14, 10),
        )
        assertEquals(
            WidgetGridRect(1, 3, 5, 5),
            WidgetResizeGeometry.resize(original, ResizeCorner.BOTTOM_LEFT, -1, 2, 14, 10),
        )
    }

    @Test
    fun resizeClampsToTheGridAndOneCellMinimum() {
        val original = WidgetGridRect(x = 2, y = 3, width = 4, height = 3)

        assertEquals(
            WidgetGridRect(0, 0, 6, 6),
            WidgetResizeGeometry.resize(original, ResizeCorner.TOP_LEFT, -99, -99, 14, 10),
        )
        assertEquals(
            WidgetGridRect(2, 3, 1, 1),
            WidgetResizeGeometry.resize(original, ResizeCorner.BOTTOM_RIGHT, -99, -99, 14, 10),
        )
    }

    @Test
    fun backgroundDoubleTapExitsOnlyWhileEditing() {
        assertEquals(true, WidgetEditModePolicy.shouldExit(editing = true, tapCount = 2))
        assertEquals(false, WidgetEditModePolicy.shouldExit(editing = true, tapCount = 1))
        assertEquals(false, WidgetEditModePolicy.shouldExit(editing = false, tapCount = 2))
    }

    @Test
    fun resolveMoveSwapsWithSingleOverlappingWidgetWithoutOverlap() {
        val widgets = listOf(
            WidgetGridRect(0, 0, 4, 2),
            WidgetGridRect(4, 0, 4, 2),
        )
        val result = WidgetGridCollision.resolveMove(0, WidgetGridCell(4, 0), widgets, 14, 10)
        assertEquals(true, result.valid)
        assertEquals(WidgetGridRect(4, 0, 4, 2), result.layout[0])
        assertEquals(WidgetGridRect(0, 0, 4, 2), result.layout[1])
        assertEquals(false, result.layout[0]!!.overlaps(result.layout[1]!!))
    }

    @Test
    fun resolveMoveReflowsCollidingNeighborsAndNeverOverlaps() {
        val widgets = listOf(
            WidgetGridRect(0, 0, 6, 2),
            WidgetGridRect(0, 2, 3, 2),
            WidgetGridRect(3, 2, 3, 2),
        )
        val result = WidgetGridCollision.resolveMove(0, WidgetGridCell(0, 2), widgets, 14, 10)
        assertEquals(true, result.valid)
        val finalRects = widgets.indices.map { result.layout[it] ?: widgets[it] }
        for (i in finalRects.indices) {
            for (j in i + 1 until finalRects.size) {
                assertEquals(false, finalRects[i].overlaps(finalRects[j]))
            }
        }
    }

    @Test
    fun resolveMoveClampsWidgetWidthInsideGridBounds() {
        val widgets = listOf(WidgetGridRect(0, 0, 6, 3))
        val result = WidgetGridCollision.resolveMove(0, WidgetGridCell(13, 9), widgets, 14, 10)
        assertEquals(true, result.valid)
        assertEquals(WidgetGridRect(8, 7, 6, 3), result.targetRect)
    }

    @Test
    fun resolveResizePreventsOverlappingNeighborAndSlidesAlongFreeAxis() {
        val widgets = listOf(
            WidgetGridRect(0, 0, 4, 2),
            WidgetGridRect(4, 0, 4, 2),
        )
        // Trying to grow right into neighbor AND down into free space: should allow down, block right.
        val proposed = WidgetGridRect(0, 0, 6, 4)
        val resolved = WidgetGridCollision.resolveResize(0, widgets[0], proposed, widgets, 14, 10)
        assertEquals(WidgetGridRect(0, 0, 4, 4), resolved)
        assertEquals(false, resolved.overlaps(widgets[1]))
    }

    @Test
    fun snappedMovedCellRoundsToNearestCellCenterAndClamps() {
        val cell = WidgetGridGeometry.snappedMovedCell(
            width = 1400,
            height = 1000,
            columns = 14,
            rows = 10,
            currentLeft = 0,
            currentTop = 0,
            deltaX = 160f, // 1.6 cells -> snaps to col 2
            deltaY = 240f, // 2.4 cells -> snaps to row 2
            widgetColumns = 4,
            widgetRows = 2,
        )
        assertEquals(WidgetGridCell(2, 2), cell)
    }
}
