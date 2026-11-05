package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.*
import org.junit.Test

class OwlMediaModuleTest {
    private fun List<OwlWidgetRuntime.Node>.flatten(): List<OwlWidgetRuntime.Node> = flatMap { listOf(it) + it.children.flatten() }

    @Test fun parsesImageSources() {
        assertEquals(OwlMediaMath.Source.Remote("https://x.org/a.png"), OwlMediaMath.source("https://x.org/a.png"))
        assertEquals(OwlMediaMath.Source.Remote("http://x.org/a.png"), OwlMediaMath.source(" http://x.org/a.png "))
        assertEquals(OwlMediaMath.Source.Asset("logo"), OwlMediaMath.source("asset:logo"))
        assertEquals(OwlMediaMath.Source.App("com.spotify.music"), OwlMediaMath.source("app:com.spotify.music"))
        assertEquals(OwlMediaMath.Source.None, OwlMediaMath.source("app:not a package"))
        assertEquals(OwlMediaMath.Source.Icon("org.x.app/.Main"), OwlMediaMath.source("icon:org.x.app/.Main"))
        assertEquals("org.x.app", OwlMediaMath.iconPackage("org.x.app/.Main"))
        assertNull(OwlMediaMath.iconPackage("x:3"))
        for (none in listOf(null, "", "media:art", "~/.cache/a.png", "/sdcard/a.png", "file:///a", "asset:")) {
            assertEquals(none, OwlMediaMath.Source.None, OwlMediaMath.source(none))
        }
    }

    @Test fun samplesDownToTheShownSize() {
        assertEquals(1, OwlMediaMath.sampleSize(100, 100, 200, 200))
        assertEquals(4, OwlMediaMath.sampleSize(1600, 1200, 300, 300))
        assertEquals(2, OwlMediaMath.sampleSize(1600, 1200, 300, 600))
        assertEquals(8, OwlMediaMath.sampleSize(8000, 8000, 4000, 4000, maxPixels = 2_000_000L))
        assertTrue(OwlMediaMath.sampleSize(20000, 20000, 20000, 20000) >= 8)
    }

    @Test fun gridSharesTheRowEqually() {
        assertEquals(2, OwlMediaMath.gridColumns(null))
        assertEquals(12, OwlMediaMath.gridColumns(Num(40.0)))
        assertEquals(1, OwlMediaMath.gridColumns(Num(0.0)))
        assertEquals(97, OwlMediaMath.gridCell(300, 3, 4))
        assertEquals(0, OwlMediaMath.gridCell(10, 4, 6))
        val rows = OwlMediaMath.gridRows(listOf(10, 30, 20, 5, 7), 2)
        assertEquals(listOf(30, 20, 7), rows)
        assertEquals(30 + 20 + 7 + 2 * 6, OwlMediaMath.gridHeight(rows, 6))
        assertEquals(0, OwlMediaMath.gridHeight(emptyList(), 6))
    }

    @Test fun flowWrapsAndJustifies() {
        assertEquals(listOf(0..1, 2..2, 3..4), OwlMediaMath.flowLines(listOf(40, 40, 90, 30, 30), 100, 8))
        // An item wider than the line still gets a line of its own.
        assertEquals(listOf(0..0, 1..1), OwlMediaMath.flowLines(listOf(150, 20), 100, 8))
        assertEquals(emptyList<IntRange>(), OwlMediaMath.flowLines(emptyList(), 100, 8))
        assertArrayEquals(intArrayOf(0, 18), OwlMediaMath.justify(listOf(10, 10), 100, 8, null))
        assertArrayEquals(intArrayOf(36, 54), OwlMediaMath.justify(listOf(10, 10), 100, 8, "center"))
        assertArrayEquals(intArrayOf(72, 90), OwlMediaMath.justify(listOf(10, 10), 100, 8, "end"))
        assertArrayEquals(intArrayOf(0, 90), OwlMediaMath.justify(listOf(10, 10), 100, 8, "spaceBetween"))
    }

    @Test fun sparklineScalesWithHeadroom() {
        val points = listOf(0.0, 50.0, 100.0)
        OwlMediaMath.sparkRange(points, null, null).let { (lo, hi) -> assertEquals(0.0, lo, 1e-9); assertEquals(115.0, hi, 1e-9) }
        assertEquals(10.0 to 11.0, OwlMediaMath.sparkRange(listOf(10.0, 10.0), 10.0, null))
        assertEquals(-5.0 to 20.0, OwlMediaMath.sparkRange(points, -5.0, 20.0))
        val xy = OwlMediaMath.sparkPoints(points, 100f, 50f, 0.0, 100.0)
        assertArrayEquals(floatArrayOf(0f, 50f, 50f, 25f, 100f, 0f), xy, 0.001f)
        // Out of range values clamp to the edges; a flat or inverted range does not divide by zero.
        assertArrayEquals(floatArrayOf(0f, 0f, 10f, 10f), OwlMediaMath.sparkPoints(listOf(500.0, -1.0), 10f, 10f, 0.0, 100.0), 0.001f)
        assertEquals(4, OwlMediaMath.sparkPoints(listOf(1.0, 2.0), 10f, 10f, 5.0, 5.0).size)
        assertEquals(0, OwlMediaMath.sparkPoints(listOf(1.0), 10f, 10f, 0.0, 1.0).size)
        assertEquals(listOf(1.0, 2.0, 3.0), OwlMediaMath.sparkValues(Lst(listOf(Num(1.0), Str("2"), Str("x"), Null, Num(3.0)))))
        assertEquals(emptyList<Double>(), OwlMediaMath.sparkValues(Null))
    }

    @Test fun acceptsMediaWidgetsAndExposesAssets() {
        val widget = OwlWidgetProgram.compile(
            """
            widget "Media" {
              meta { owl: 11 }
              asset dot = base64"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII="
              Column {
                Image { src: dot; size: 24; fit: cover; tint: accent; label: "Dot"; clip: true; radius: 4 }
                Image { src: "app:com.example.app"; size: 24 }
                Grid { columns: 3; gap: 4
                  Text { text: "a" }
                  Text { text: "b" }
                }
                Flow { gap: 6; align: center; justify: spaceBetween
                  Text { text: "c" }
                }
                Sparkline { values: [1, 4, 2]; min: 0; max: 5; color: accent; area: true; thickness: 3; height: 32 }
              }
            }
            """.trimIndent(),
        )
        val asset = widget.program.globals.filterIsInstance<Global.Asset>().single()
        assertEquals("dot", asset.name)
        assertTrue(asset.bytes.size > 8)
        val nodes = widget.evaluate(OwlWidgetProgram.Snapshot(1.7e9)) { 0 }.flatten()
        assertEquals("asset:dot", nodes.first { it.kind == "Image" }.props.getValue("src").text())
        assertEquals(OwlMediaMath.Source.Asset("dot"), OwlMediaMath.source(nodes.first { it.kind == "Image" }.props["src"].textOrNull()))
        assertEquals(2, nodes.first { it.kind == "Grid" }.children.size)
        assertTrue(nodes.any { it.kind == "Flow" } && nodes.any { it.kind == "Sparkline" })
    }

    @Test fun rejectsPropsItDoesNotImplement() {
        val error = assertThrows(OwlWidgetCapabilityException::class.java) {
            OwlWidgetProgram.compile("widget \"X\" {\n meta { owl: 11 }\n Grid { columns: 2; lazy: true; reverse: true }\n}")
        }
        assertEquals("propiedad Grid.reverse", error.capability)
    }
}
