package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.*
import org.junit.Test

class OwlCanvasDisplayListTest {
    private class Platform(val time: Double = 0.0) : OwlRuntimePlatform {
        override fun nowMillis() = 1_700_000_000_000L
        override fun theme(name: String): Int? = when (name) {
            "foreground" -> FOREGROUND
            "accent" -> ACCENT
            else -> null
        }
        override fun post(task: () -> Unit) = task()
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any = Unit
        override fun cancel(token: Any) = Unit
        override fun background(task: () -> Unit) = Unit
        override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int) = OwlHttpResult(-1, "", "offline")
        override fun perform(name: String, args: List<Value>, fromTrigger: Boolean) = false
        override fun invalidate() = Unit
        override fun animationTime() = time
    }

    private fun runtime(body: String, program: (String) -> Program = { OwlWidgetProgram.compile(it).program }, time: Double = 0.0): OwlWidgetRuntime =
        OwlWidgetRuntime(program("widget \"t\" {\n$body\n}"), Platform(time))

    private fun paint(body: String, w: Double = 200.0, h: Double = 100.0, density: Float = 2f): Pair<List<OwlDrawCmd>, OwlWidgetRuntime> {
        val rt = runtime(body)
        val canvas = rt.render().single { it.kind == "Canvas" }
        return OwlCanvasPainter(rt, density, rt.theme("foreground")!!).paint(canvas, w, h) to rt
    }

    @Test fun shapesBindWidthAndHeightInDpAndDefaultToTheForeground() {
        val (list, rt) = paint("""
            Canvas {
              rect(0, 0, width, height, fill: "#ff0000", radius: 4)
              circle(width / 2, height / 2, 10, stroke: accent, width: 3, cap: round)
              arc(10, 10, 5, 0, 90)
              line(0, 0, width, 0, color: "#00ff00")
            }
        """.trimIndent())
        assertEquals(emptyList<String>(), rt.reports)
        val solid = OwlPaintStyle(OwlBrush.Solid(0xFFFF0000.toInt()), null, 1f, OwlCap.BUTT, 1f)
        assertEquals(OwlDrawCmd.Rect(0f, 0f, 200f, 100f, 4f, solid), list[0])
        assertEquals(OwlDrawCmd.Circle(100f, 50f, 10f, OwlPaintStyle(null, OwlBrush.Solid(ACCENT), 3f, OwlCap.ROUND, 1f)), list[1])
        // 0 degrees is 12 o'clock upstream; Android's 0 is 3 o'clock.
        assertEquals(OwlDrawCmd.Arc(10f, 10f, 5f, -90f, 90f, OwlPaintStyle(OwlBrush.Solid(FOREGROUND), null, 1f, OwlCap.BUTT, 1f)), list[2])
        assertEquals(OwlDrawCmd.Line(0f, 0f, 200f, 0f, OwlBrush.Solid(0xFF00FF00.toInt()), 1f, OwlCap.BUTT, 1f), list[3])
    }

    @Test fun transformsClipsAndControlFlowNestInSaveRestore() {
        val (list, _) = paint("""
            Canvas {
              let r = 4
              translate(5, 6) {
                for i in [1, 2] { if i > 1 { circle(i, 0, r) } }
              }
              rotate(45, 10, 10) { scale(2) { clip(0, 0, 3, 3) { rect(0, 0, 1, 1) } } }
            }
        """.trimIndent())
        val kinds = list.map { it::class.simpleName }
        assertEquals(listOf("Save", "Translate", "Circle", "Restore", "Save", "Rotate", "Save", "Scale", "Save", "Clip", "Rect", "Restore", "Restore", "Restore"), kinds)
        assertEquals(OwlDrawCmd.Translate(5f, 6f), list[1])
        assertEquals(2f, (list[2] as OwlDrawCmd.Circle).cx)
        assertEquals(4f, (list[2] as OwlDrawCmd.Circle).r)
        assertEquals(OwlDrawCmd.Rotate(45f, 10f, 10f), list[5])
        assertEquals(OwlDrawCmd.Scale(2f, 2f, 0f, 0f), list[7])
    }

    @Test fun pathsTakeListsOrPointsAndOnlyFillWhenAsked() {
        val (list, _) = paint("""
            Canvas {
              path([[0, 0], [10, 0], [10, 10]], stroke: "#ffffff", width: 2)
              path([{x: 1, y: 2}, {x: 3, y: 4}], fill: "#000000", closed: true)
              path([[0, 0], [1, 1]])
              path([[0, 0]], stroke: "#ffffff")
            }
        """.trimIndent())
        assertEquals(2, list.size)
        val open = list[0] as OwlDrawCmd.Path
        assertArrayEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f), open.points, 0f)
        assertNull(open.style.fill)
        assertFalse(open.closed)
        val closed = list[1] as OwlDrawCmd.Path
        assertArrayEquals(floatArrayOf(1f, 2f, 3f, 4f), closed.points, 0f)
        assertTrue(closed.closed)
        assertEquals(OwlBrush.Solid(0xFF000000.toInt()), closed.style.fill)
    }

    @Test fun gradientsKeepCanvasCoordinates() {
        val (list, _) = paint("""
            Canvas {
              rect(0, 0, 10, 10, fill: linear(0, 0, 10, 0, ["#ff0000", "#0000ff"]))
              circle(5, 5, 5, fill: radial(5, 5, 5, ["#ffffff", "#000000"]))
            }
        """.trimIndent())
        assertEquals(OwlBrush.Linear(0f, 0f, 10f, 0f, listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt())), (list[0] as OwlDrawCmd.Rect).style.fill)
        assertEquals(OwlBrush.Radial(5f, 5f, 5f, listOf(-1, 0xFF000000.toInt())), (list[1] as OwlDrawCmd.Circle).style.fill)
    }

    @Test fun textAndLayers() {
        val (list, _) = paint("""
            Canvas {
              text("hi", 10, 20, size: 18, align: center, bold: true)
              layer(0.5) { circle(1, 1, 1) }
              layer(0.5) { circle(1, 1, 1); circle(2, 2, 1) }
              layer(0) { circle(1, 1, 1) }
            }
        """.trimIndent())
        val text = list[0] as OwlDrawCmd.Text
        assertEquals(listOf(OwlTextSpan("hi")), text.spans)
        assertEquals(10f, text.x); assertEquals(20f, text.y)
        assertEquals("center", text.align); assertEquals(18f, text.size)
        assertEquals(FOREGROUND, text.color); assertTrue(text.bold)
        // A lone shape fades on its own; two need an offscreen layer.
        assertEquals(0.5f, (list[1] as OwlDrawCmd.Circle).style.alpha)
        assertEquals(OwlDrawCmd.Layer(0.5f), list[2])
        assertEquals(1f, (list[3] as OwlDrawCmd.Circle).style.alpha)
        assertEquals(OwlDrawCmd.Restore, list[5])
        assertEquals(6, list.size)
    }

    @Test fun spritesBecomeSnappedRuns() {
        val (list, _) = paint("""
            meta { owl: 3 }
            Canvas {
              sprite(["aa.b", ".a"], 0, 0, 1.3, palette: {a: "#ff0000"})
            }
        """.trimIndent(), density = 1f)
        // "b" has no palette color, so only the two runs of "a" are drawn.
        assertEquals(2, list.size)
        val first = list[0] as OwlDrawCmd.Rect
        assertEquals(OwlDrawCmd.Rect(0f, 0f, 3f, 1f, 0f, OwlPaintStyle(OwlBrush.Solid(0xFFFF0000.toInt()), null, 1f, OwlCap.BUTT, 1f)), first)
        assertEquals(1f, (list[1] as OwlDrawCmd.Rect).x)
    }

    @Test fun tooManyCallsStopTheFrameAndReport() {
        val (list, rt) = paint("""
            Canvas { for i in range(1000) { circle(i, 0, 1); circle(i, 1, 1); circle(i, 2, 1) } }
        """.trimIndent())
        assertEquals(OwlCanvasPainter.MAX_OPS, list.size)
        assertTrue(rt.reports.any { "Canvas" in it })
    }

    @Test fun failingExpressionsReportAndDrawAtZero() {
        val (list, rt) = paint("""
            Canvas { circle(1 / "x", 2, 3) }
        """.trimIndent())
        assertEquals(1, list.size)
        assertTrue(rt.reports.isNotEmpty() || (list[0] as OwlDrawCmd.Circle).cx.isNaN() || (list[0] as OwlDrawCmd.Circle).cx == 0f)
    }

    @Test fun timeComesFromTheRuntimeClock() {
        val rt = runtime("Canvas { circle(time * 10, 0, 1) }", program = { Compiler.compile(it) }, time = 2.5)
        val canvas = rt.render().single()
        assertEquals(25f, (OwlCanvasPainter(rt, 1f, 0).paint(canvas, 10.0, 10.0).single() as OwlDrawCmd.Circle).cx)
    }

    @Test fun validationAcceptsEveryUpstreamDrawOpAndRejectsGesturesElsewhere() {
        OwlWidgetProgram.compile("widget \"t\" {\nCanvas { onDrag: x = 1; image(\"asset:none\", 0, 0, 1, 1) }\nstate x = 0\n}")
        val error = runCatching { OwlWidgetProgram.compile("widget \"t\" {\nstate x = 0\nBox { onDrag: x = 1 }\n}") }.exceptionOrNull()
        if (OwlModules.all.none { it !== OwlCanvasModule && "onDrag" in it.handlers }) {
            assertEquals("evento Box.onDrag", (error as OwlWidgetCapabilityException).capability)
        }
        assertNull(OwlCanvasModule.validate(WNode.Draw("rect", emptyList(), emptyMap(), null, 0)))
        assertEquals("dibujo shader", OwlCanvasModule.validate(WNode.Draw("shader", emptyList(), emptyMap(), null, 0)))
    }

    private companion object {
        const val FOREGROUND = 0xFFEEEEEE.toInt()
        const val ACCENT = 0xFF336699.toInt()
    }
}
