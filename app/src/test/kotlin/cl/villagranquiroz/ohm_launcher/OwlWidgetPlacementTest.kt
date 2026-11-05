package cl.villagranquiroz.ohm_launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OwlWidgetPlacementTest {
    @Test fun importedDimensionsAndMinimumSizeAreUsedWithoutOverlappingExistingTiles() {
        val source = """{"desktops":[{"gridColumns":6,"gridRows":6,"widgets":[{"type":"text","x":0,"y":0,"w":6,"h":2}]}]}"""
        val entry = OwlWidgetStore.Entry("imported-" + "a".repeat(64), "Imported", 8 to 3, 2 to 2)
        val root = JSONObject(DesktopConfigEditor.appendOwlWidget(source, 0, entry, "no space"))
        val added = root.getJSONArray("desktops").getJSONObject(0).getJSONArray("widgets").getJSONObject(1)
        assertEquals(entry.id, added.getString("widgetId"))
        assertEquals(6, added.getInt("w")); assertEquals(3, added.getInt("h"))
        assertEquals(0, added.getInt("x")); assertEquals(2, added.getInt("y"))
        assertThrows(IllegalStateException::class.java) {
            DesktopConfigEditor.appendOwlWidget("""{"desktops":[{"gridColumns":1,"gridRows":6}]}""", 0, entry, "no space")
        }
    }

    @Test fun appendUsesFreeCellsAndPreservesOtherConfiguration() {
        val source = """{"custom":"preserved","desktops":[{"background":"#123456","widgets":[{"type":"herdr","x":0,"y":0,"w":14,"h":2}]},{"name":"untouched","widgets":[]}]}"""
        val root = JSONObject(DesktopConfigEditor.appendOwlWidget(source, 0, "clock", "no space"))
        assertEquals("preserved", root.getString("custom"))
        val desktop = root.getJSONArray("desktops").getJSONObject(0)
        assertEquals("#123456", desktop.getString("background"))
        assertEquals("herdr", desktop.getJSONArray("widgets").getJSONObject(0).getString("type"))
        val added = desktop.getJSONArray("widgets").getJSONObject(1)
        assertEquals("owl_widget", added.getString("type"))
        assertEquals("clock", added.getString("widgetId"))
        assertEquals(0, added.getInt("x")); assertEquals(2, added.getInt("y"))
        assertEquals("untouched", root.getJSONArray("desktops").getJSONObject(1).getString("name"))
    }

    @Test fun fullGridRejectsWithoutReplacingAnyWidget() {
        val source = """{"desktops":[{"widgets":[{"type":"clock","w":14,"h":10}]}]}"""
        val failure = assertThrows(IllegalStateException::class.java) { DesktopConfigEditor.appendOwlWidget(source, 0, "battery", "no space") }
        assertEquals("no space", failure.message)
        assertEquals(1, JSONObject(source).getJSONArray("desktops").getJSONObject(0).getJSONArray("widgets").length())
    }

    @Test fun smallCustomGridIsRespected() {
        val source = """{"desktops":[{"gridColumns":6,"gridRows":2,"widgets":[]}]}"""
        val widget = JSONObject(DesktopConfigEditor.appendOwlWidget(source, 0, "battery", "no space"))
            .getJSONArray("desktops").getJSONObject(0).getJSONArray("widgets").getJSONObject(0)
        assertEquals(6, widget.getInt("w")); assertEquals(2, widget.getInt("h"))
        assertThrows(IllegalStateException::class.java) {
            DesktopConfigEditor.appendOwlWidget("""{"desktops":[{"gridColumns":2,"gridRows":1}]}""", 0, "clock", "no space")
        }
    }

    @Test fun malformedIdsAndDesktopIndicesAreRejected() {
        val source = """{"desktops":[{"widgets":[]}]}"""
        assertThrows(IllegalArgumentException::class.java) { DesktopConfigEditor.appendOwlWidget(source, 0, "../clock", "no space") }
        assertThrows(IllegalArgumentException::class.java) { DesktopConfigEditor.appendOwlWidget(source, 1, "clock", "no space") }
    }

    @Test fun hugeExistingDimensionsCannotWrapAndCreateFalseFreeCells() {
        val source = """{"desktops":[{"widgets":[{"type":"text","w":2147483647,"h":2147483647}]}]}"""
        assertThrows(IllegalStateException::class.java) { DesktopConfigEditor.appendOwlWidget(source, 0, "clock", "no space") }
    }
}
