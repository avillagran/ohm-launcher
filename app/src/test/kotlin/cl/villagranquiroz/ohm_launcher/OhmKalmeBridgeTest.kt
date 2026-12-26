package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OhmKalmeBridgeTest {
    @Test
    fun summaryParserAcceptsValidNonPiiSchemaV1AndClampsCounts() {
        val json = """
            {
              "schemaVersion": 1,
              "screeningActive": true,
              "blockedToday": 4,
              "blockedWeek": 19,
              "dbVersion": "2026-12-21",
              "lastEventCategory": "Spam bloqueado",
              "lastEventEpochMs": 1766301200000
            }
        """.trimIndent()
        val parsed = KalmeSummaryParser.parse(json)
        assertNotNull(parsed)
        assertEquals(1, parsed?.schemaVersion)
        assertTrue(parsed?.screeningActive == true)
        assertEquals(4, parsed?.blockedToday)
        assertEquals(19, parsed?.blockedWeek)
        assertEquals("2026-12-21", parsed?.dbVersion)
        assertEquals("Spam bloqueado", parsed?.lastEventCategory)
        assertEquals(1766301200000L, parsed?.lastEventEpochMs)
    }

    @Test
    fun summaryParserRejectsUnsupportedSchemaAndSanitizesControls() {
        assertNull(KalmeSummaryParser.parse(null))
        assertNull(KalmeSummaryParser.parse(""))
        assertNull(KalmeSummaryParser.parse("{not-json"))
        assertNull(KalmeSummaryParser.parse("""{"schemaVersion":2,"screeningActive":true}"""))

        val clamped = KalmeSummaryParser.parse(
            """{"schemaVersion":1,"screeningActive":false,"blockedToday":-5,"blockedWeek":9999999,"dbVersion":"2026\n12","lastEventCategory":"Spam\u0007"}""",
        )
        assertNotNull(clamped)
        assertFalse(clamped?.screeningActive == true)
        assertEquals(0, clamped?.blockedToday)
        assertEquals(999_999, clamped?.blockedWeek)
        assertEquals("202612", clamped?.dbVersion)
        assertEquals("Spam", clamped?.lastEventCategory)
    }

    @Test
    fun themePaletteJsonMatchesOhmBridgeV1KeysAndGeometry() {
        val palette = OmarchyThemePalette(
            name = "Matte Black",
            mode = OmarchyThemeMode.DARK,
            colors = mapOf(
                "background" to "#121212",
                "foreground" to "#eaeaea",
                "accent" to "#e68e0d",
                "muted" to "#282828",
                "dark_foreground" to "#9e9e9e",
            ),
            geometry = OmarchyThemeGeometry(cornerRadius = 0f),
        )
        val json = palette.toJson()
        assertEquals("Matte Black", json.getString("name"))
        assertEquals("dark", json.getString("mode"))
        assertEquals("omarchy", json.getString("source"))
        assertEquals("#121212", json.getJSONObject("colors").getString("background"))
        assertEquals("#e68e0d", json.getJSONObject("colors").getString("accent"))
        assertEquals(0.0, json.getJSONObject("geometry").getDouble("cornerRadius"), 0.001)
    }

    @Test
    fun kalmeWidgetSpecAppendsInFreeGridSpotWithoutOverlap() {
        val base = """
            {
              "desktops": [
                {
                  "gridColumns": 12,
                  "gridRows": 12,
                  "widgets": [
                    { "type": "clock", "x": 0, "y": 0, "w": 12, "h": 2 }
                  ]
                }
              ]
            }
        """.trimIndent()
        val updated = DesktopConfigEditor.appendWidgetInFreeSpot(base, 0, KalmeWidgetSpec.createNode())
        val config = DesktopConfig.parse(org.json.JSONObject(updated).getJSONArray("desktops").getJSONObject(0), 0)
        assertEquals(2, config.widgets.size)
        val kalme = config.widgets[1]
        assertEquals(OhmKalmeContract.WIDGET_TYPE, kalme.type)
        assertEquals(8, kalme.width)
        assertEquals(2, kalme.height)
        assertTrue("Kalme widget must not overlap existing clock widget", kalme.y >= 2)
    }
}
