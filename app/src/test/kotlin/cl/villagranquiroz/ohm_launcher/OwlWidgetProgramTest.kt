package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.Col
import dev.omalauncher.widgets.lang.text
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.TimeZone

class OwlWidgetProgramTest {
    private fun source(id: String) = File("src/main/assets", OwlWidgetCatalog.assetPath(id)).readText()
    private fun List<OwlWidgetRuntime.Node>.flatten(): List<OwlWidgetRuntime.Node> = flatMap { listOf(it) + it.children.flatten() }

    @Test fun packagedClockUpdatesFromTheHostWithoutLinux() {
        val old = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val widget = OwlWidgetProgram.compile(source("clock"))
            assertFalse(widget.program.needsLinux)
            assertEquals(1000L, widget.refreshMillis)
            val snapshot = OwlWidgetProgram.Snapshot(Instant.parse("2026-10-12T23:45:12Z").epochSecond.toDouble())
            val first = widget.evaluate(snapshot) { 0xFF7AA2F7.toInt() }.flatten()
            val next = widget.evaluate(snapshot.copy(seconds = snapshot.seconds + 1)) { 0xFF7AA2F7.toInt() }.flatten()
            assertEquals("23:45:12", first.first { it.kind == "Text" }.props.getValue("text").text())
            assertEquals("23:45:13", next.first { it.kind == "Text" }.props.getValue("text").text())
            assertEquals("accent", (first.first { it.kind == "Text" }.props.getValue("color") as Col).theme)
        } finally { TimeZone.setDefault(old) }
    }

    @Test fun batteryUsesActualHostDataAndLocalizedLabel() {
        val widget = OwlWidgetProgram.compile(source("battery"))
        val nodes = widget.evaluate(OwlWidgetProgram.Snapshot(0.0, 17, "Batería 17%")) { 0 }.flatten()
        assertEquals("17", nodes.first { it.kind == "Ring" }.props.getValue("value").text())
        assertEquals("red", (nodes.first { it.kind == "Ring" }.props.getValue("color") as Col).theme)
        assertEquals("Batería 17%", nodes.first { it.kind == "Text" }.props.getValue("text").text())
    }

    @Test fun unavailableBatteryDoesNotInventAZeroPercentReading() {
        val nodes = OwlWidgetProgram.compile(source("battery")).evaluate(OwlWidgetProgram.Snapshot(0.0)) { 0 }.flatten()
        assertTrue(nodes.none { it.kind == "Ring" })
        assertEquals("…", nodes.first { it.kind == "Text" }.props.getValue("text").text())
    }

    @Test fun shellAndFileSourcesNeedTheLinuxGuest() {
        for (s in listOf(
            "source x = cmd(\"printf synthetic\")",
            "meta { owl: 4 }; source x = file(\"~/synthetic\")",
        )) assertThrows(RuntimeException::class.java) { OwlWidgetProgram.compile("widget { $s; Text { text: x } }") }
        // Upstream semantics: an optional command source reads null until a Linux guest is ready.
        OwlWidgetProgram.compile("widget { meta { owl: 5 }; source x = cmd(\"printf synthetic\") optional; Text { text: x ?? \"-\" } }")
    }

    @Test fun hiddenTerminalIsRejectedButAnimationIsNative() {
        assertThrows(RuntimeException::class.java) {
            OwlWidgetProgram.compile("widget { meta { owl: 2 }; if false { Terminal { command: \"printf synthetic\" } } }")
        }
        val animated = OwlWidgetProgram.compile("widget { Text { text: \"t ${'$'}{time}\"; rotation: 90; animate opacity: spring() } }")
        assertTrue(animated.program.animated)
    }

    @Test fun unsupportedPropertiesAreNotSilentlyIgnored() {
        assertThrows(RuntimeException::class.java) {
            OwlWidgetProgram.compile("widget { meta { owl: 11 }; Grid { lazy: true; reverse: true; Text { text: \"x\" } } }")
        }
    }

    @Test fun configIdsCannotBecomePathsOrCommands() {
        for (id in listOf("../clock", "clock.owl", "/clock", "clock;echo", "", "weather")) {
            assertThrows(IllegalArgumentException::class.java) { OwlWidgetCatalog.assetPath(id) }
        }
        assertEquals("owl/clock.owl", OwlWidgetCatalog.assetPath("clock"))
    }

    @Test fun oversizedSourceIsRejectedBeforeParsing() {
        assertThrows(IllegalArgumentException::class.java) { OwlWidgetProgram.compile(" ".repeat(OwlWidgetStore.MAX_BYTES + 1)) }
    }
}
