package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.*
import org.junit.Test

class OwlCoreReconcileTest {
    private class Platform : OwlRuntimePlatform {
        override fun nowMillis() = 1_700_000_000_000L
        override fun theme(name: String): Int? = 0xFF112233.toInt()
        override fun post(task: () -> Unit) = task()
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any = Unit
        override fun cancel(token: Any) = Unit
        override fun background(task: () -> Unit) = Unit
        override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int) = OwlHttpResult(-1, "", "offline")
        override fun perform(name: String, args: List<Value>, fromTrigger: Boolean) = false
        override fun invalidate() = Unit
    }

    private fun runtime(source: String) = OwlWidgetRuntime(OwlWidgetProgram.compile(source).program, Platform()).also { it.start() }

    private fun node(kind: String, vararg props: Pair<String, Value>, origin: Int = 0, key: Any? = null, children: List<OwlWidgetRuntime.Node> = emptyList()) =
        OwlWidgetRuntime.Node(kind, props.toMap(), children, key = key, origin = origin)

    @Test fun keyedForItemsFollowTheirKeyWhenTheListReorders() {
        val r = runtime("""
            widget "k" {
              state items = [{id: "a"}, {id: "b"}, {id: "c"}]
              Column {
                for item in items key item.id { Text { text: item.id } }
                Button { text: "rev"; onTap: items = reverse(items) }
              }
            }
        """.trimIndent())
        val before = r.render().single().children
        before.last().handlers.getValue("onTap")(emptyList())
        val after = r.render().single().children
        assertEquals(listOf("c", "b", "a"), after.take(3).map { it.props.getValue("text").text() })
        // c (new 0) continues old 2, b stays at 1, a (new 2) continues old 0; the Button keeps its place.
        assertArrayEquals(intArrayOf(2, 1, 0, 3), OwlReconcile.match(before, after))
        assertFalse("a reorder moves views", OwlReconcile.updatesInPlace(listOf(r.render().single().copy(children = before)), r.render()))
    }

    @Test fun unkeyedNodesMatchBySourceElementSoABranchDoesNotShiftTheRest() {
        val r = runtime("""
            widget "b" {
              state open = false
              Column {
                if open { Text { text: "banner" } }
                Text { text: "body" }
                Button { text: "toggle"; onTap: open = !open }
              }
            }
        """.trimIndent())
        val closed = r.render().single().children
        closed.last().handlers.getValue("onTap")(emptyList())
        val opened = r.render().single().children
        assertEquals(3, opened.size)
        assertArrayEquals(intArrayOf(-1, 0, 1), OwlReconcile.match(closed, opened))
    }

    @Test fun repeatedKeysMatchInOrderAndAKindChangeIsNotAMatch() {
        val old = listOf(node("Text", key = "x"), node("Text", key = "x"), node("Text", origin = 5))
        val new = listOf(node("Text", key = "x"), node("Ring", origin = 5), node("Text", key = "x"))
        assertArrayEquals(intArrayOf(0, -1, 1), OwlReconcile.match(old, new))
    }

    @Test fun coreKindsUpdateInPlaceUnlessTheirWrapperChanges() {
        val text = node("Text", "text" to Str("a"))
        assertEquals(OwlReconcile.Decision.UPDATE, OwlReconcile.decide(text, node("Text", "text" to Str("b"), "rotation" to Num(4.0))))
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(text, node("Button", "text" to Str("a"))))
        val column = node("Column", "gap" to Num(2.0))
        assertEquals(OwlReconcile.Decision.UPDATE, OwlReconcile.decide(column, node("Column", "gap" to Num(9.0))))
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(column, node("Column", "scroll" to TRUE)))
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(node("Row"), node("Row", "wrap" to TRUE)))
        assertEquals(OwlReconcile.Decision.UPDATE, OwlReconcile.decide(node("Column", "lazy" to TRUE), node("Column", "scroll" to TRUE)))
    }

    @Test fun moduleViewsAreKeptWhenOnlyCommonPropsChange() {
        val image = node("Image", "src" to Str("https://example.test/a.png"), "opacity" to Num(1.0))
        assertEquals(OwlReconcile.Decision.KEEP, OwlReconcile.decide(image, node("Image", "src" to Str("https://example.test/a.png"), "opacity" to Num(0.2))))
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(image, node("Image", "src" to Str("https://example.test/b.png"), "opacity" to Num(1.0))))
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(image, node("Image", "src" to Str("https://example.test/a.png"))))
    }

    @Test fun aCanvasIsKeptWhileItsFrameIsEqualSoADragIsNotInterrupted() {
        val r = runtime("""
            widget "d" {
              meta { owl: 13 }
              state x = 0
              Canvas { height: 80; onDrag: x = x + dx; circle(x, 40, 10) }
            }
        """.trimIndent())
        val before = r.render()
        before.single().handlers.getValue("onDrag")(listOf(Num(5.0), Num(0.0), Num(5.0), Num(0.0)))
        val after = r.render()
        assertEquals(OwlReconcile.Decision.KEEP, OwlReconcile.decide(before.single(), after.single()))
        assertTrue(OwlReconcile.updatesInPlace(before, after))
    }

    @Test fun canvasesInAListAreRebuiltWhenTheirItemChanges() {
        val r = runtime("""
            widget "l" {
              state items = [1, 2]
              Column {
                for n in items { Canvas { height: 20; circle(n, 5, 5) } }
                Button { text: "+"; onTap: items = [3, 2] }
              }
            }
        """.trimIndent())
        val before = r.render().single().children
        before.last().handlers.getValue("onTap")(emptyList())
        val after = r.render().single().children
        assertEquals(OwlReconcile.Decision.REBUILD, OwlReconcile.decide(before[0], after[0]))
        assertEquals(OwlReconcile.Decision.KEEP, OwlReconcile.decide(before[1], after[1]))
    }

    @Test fun inPlaceNeedsTheSameShapeAllTheWayDown() {
        val a = listOf(node("Column", children = listOf(node("Text", "text" to Str("1")), node("Ring", origin = 1))))
        val b = listOf(node("Column", children = listOf(node("Text", "text" to Str("2")), node("Ring", "value" to Num(3.0), origin = 1))))
        val c = listOf(node("Column", children = listOf(node("Text", "text" to Str("2")))))
        assertTrue(OwlReconcile.updatesInPlace(a, b))
        assertFalse(OwlReconcile.updatesInPlace(a, c))
        // A module container (Grid) keeps its children only while their layout params stay the same.
        val grid = listOf(node("Grid", children = listOf(node("Text", "text" to Str("1")))))
        val sized = listOf(node("Grid", children = listOf(node("Text", "text" to Str("1"), "width" to Num(40.0)))))
        assertFalse(OwlReconcile.updatesInPlace(grid, sized))
        assertTrue(OwlReconcile.updatesInPlace(grid, listOf(node("Grid", children = listOf(node("Text", "text" to Str("9")))))))
    }
}
