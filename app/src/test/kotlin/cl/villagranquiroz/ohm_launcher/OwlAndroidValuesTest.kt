package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OwlAndroidValuesTest {
    private fun Value.field(vararg path: String): Value = path.fold(this) { v, k -> (v as Obj).fields[k] ?: error("no $k in $v") }

    @Test fun mediaWithoutAccessIsUpstreamsNotGrantedShape() {
        assertEquals(Obj(mapOf("available" to FALSE, "playing" to FALSE)), OwlAndroidValues.media(false, null))
        assertEquals(Obj(mapOf("available" to TRUE, "playing" to FALSE)), OwlAndroidValues.media(true, null))
    }

    @Test fun mediaShapeFloorsTimesAndBlanksToNull() {
        val v = OwlAndroidValues.media(
            true,
            OwlAndroidValues.MediaInfo(true, "Song", " ", null, "Spotify", "com.spotify.music", 61.9, 180.4, "media:art:1"),
        )
        assertEquals(
            setOf("available", "playing", "title", "artist", "album", "app", "package", "position", "duration", "art"),
            (v as Obj).fields.keys,
        )
        assertEquals(Str("Song"), v.field("title"))
        assertEquals(Null, v.field("artist"))
        assertEquals(Num(61.0), v.field("position"))
        assertEquals(Num(180.0), v.field("duration"))
        assertEquals(Str("media:art:1"), v.field("art"))
        assertEquals(TRUE, v.field("playing"))
    }

    @Test fun mediaPositionDriftsOnlyWhilePlaying() {
        assertEquals(12.0, OwlAndroidValues.mediaPosition(10_000, 1_000, 3_000, 1f, playing = true), 1e-9)
        assertEquals(10.0, OwlAndroidValues.mediaPosition(10_000, 1_000, 3_000, 1f, playing = false), 1e-9)
    }

    private fun note(key: String, time: Long, title: String? = "t", hidden: Boolean = false, profile: String? = null) =
        OwlAndroidValues.NotificationInfo(key, "App", "com.app", profile, title, "body", time, true, hidden,
            listOf(OwlAndroidValues.NotificationAction("Reply", true), OwlAndroidValues.NotificationAction("Mark read", false)))

    @Test fun notificationsHideOngoingAndEmptyAndSortNewestFirst() {
        val v = OwlAndroidValues.notifications(
            true,
            listOf(note("old", 1_000), note("ongoing", 5_000, hidden = true), note("new", 9_999), note("empty", 7_000, title = null).copy(text = "")),
        )
        assertEquals(Num(2.0), v.field("count"))
        val items = (v.field("items") as Lst).items
        assertEquals(listOf(Str("new"), Str("old")), items.map { it.field("key") })
        assertEquals(Num(9.0), items[0].field("time"))
        assertEquals(Str("app:com.app"), items[0].field("icon"))
        assertEquals(Obj(mapOf("title" to Str("Reply"), "reply" to TRUE)), (items[0].field("actions") as Lst).items[0])
    }

    @Test fun notificationsWithoutAccessAreUnavailableAndEmpty() {
        val v = OwlAndroidValues.notifications(false, listOf(note("a", 1)))
        assertEquals(Obj(mapOf("available" to FALSE, "count" to Num(0.0), "items" to Lst(emptyList()))), v)
    }

    @Test fun notificationsFromAnotherProfileCarryItInTheIcon() {
        val v = OwlAndroidValues.notifications(true, listOf(note("w", 1, profile = "work")))
        val item = (v.field("items") as Lst).items.single()
        assertEquals(Str("work"), item.field("profile"))
        assertEquals(Str("app:com.app@work"), item.field("icon"))
    }

    @Test fun notificationsAreCappedAtFifty() {
        val v = OwlAndroidValues.notifications(true, (1..80).map { note("k$it", it.toLong()) })
        assertEquals(Num(80.0), v.field("count"))
        assertEquals(50, (v.field("items") as Lst).items.size)
    }

    @Test fun snoozeIsClampedFromAMinuteToAWeek() {
        assertEquals(60_000L, OwlAndroidValues.snoozeMs(5.0))
        assertEquals(7 * 24 * 3600_000L, OwlAndroidValues.snoozeMs(1e9))
        assertNull(OwlAndroidValues.snoozeMs(0.0))
        assertNull(OwlAndroidValues.snoozeMs(null))
    }

    @Test fun volumeShapeHasMediaAtTopAndOthersByName() {
        val v = OwlAndroidValues.volume(
            mapOf(
                "media" to OwlAndroidValues.StreamLevel(5, 15, false),
                "ring" to OwlAndroidValues.StreamLevel(7, 7, true),
            ),
            "bluetooth", "Buds",
        )
        assertEquals(Num(33.0), v.field("level"))
        assertEquals(Num(15.0), v.field("steps"))
        assertEquals(FALSE, v.field("muted"))
        assertEquals(Obj(mapOf("level" to Num(100.0), "muted" to TRUE, "steps" to Num(7.0))), v.field("ring"))
        assertEquals(Obj(mapOf("type" to Str("bluetooth"), "name" to Str("Buds"))), v.field("output"))
        assertEquals(Null, OwlAndroidValues.volume(emptyMap(), "speaker", "").field("output", "name"))
    }

    @Test fun outputFollowsAndroidsRoutingOrder() {
        assertEquals("speaker", OwlAndroidValues.pickOutput(emptyList()))
        assertEquals("bluetooth", OwlAndroidValues.pickOutput(listOf("usb", "wired", "bluetooth")))
        assertEquals("wired", OwlAndroidValues.pickOutput(listOf("hdmi", "wired")))
    }

    @Test fun volumeCommandsTakePercentOrWords() {
        assertEquals(OwlAndroidValues.VolumeCommand.Level(8), OwlAndroidValues.volumeCommand(Num(50.0), 15))
        assertEquals(OwlAndroidValues.VolumeCommand.Level(15), OwlAndroidValues.volumeCommand(Num(150.0), 15))
        assertEquals(OwlAndroidValues.VolumeCommand.Level(0), OwlAndroidValues.volumeCommand(Str("0"), 15))
        assertEquals(OwlAndroidValues.VolumeCommand.Adjust("toggle"), OwlAndroidValues.volumeCommand(Str("toggle"), 15))
        assertNull(OwlAndroidValues.volumeCommand(Str("loud"), 15))
    }

    @Test fun dndWordsMapToFiltersAndNoneIsNotRemembered() {
        val on = OwlAndroidValues.dndRequest(Str("on"), currentlyOn = false)!!
        assertEquals("priority", OwlAndroidValues.dndFilter(on, null))
        assertEquals("alarms", OwlAndroidValues.dndFilter(on, "alarms"))
        val none = OwlAndroidValues.dndRequest(Str("none"), false)!!
        assertEquals(false, none.remember)
        assertEquals("none", OwlAndroidValues.dndFilter(none, "alarms"))
        val alarms = OwlAndroidValues.dndRequest(Str("alarms"), false)!!
        assertTrue(alarms.remember)
        assertEquals("all", OwlAndroidValues.dndFilter(OwlAndroidValues.dndRequest(Str("toggle"), currentlyOn = true)!!, "alarms"))
        assertEquals("all", OwlAndroidValues.dndFilter(OwlAndroidValues.dndRequest(Str("all"), true)!!, null))
        assertEquals(true, OwlAndroidValues.dndRequest(TRUE, false)!!.on)
        assertNull(OwlAndroidValues.dndRequest(Str("maybe"), false))
    }

    @Test fun torchTakesBoolWordsAndPercent() {
        assertEquals(OwlAndroidValues.TorchRequest(true, null), OwlAndroidValues.torchRequest(TRUE, false, 1))
        assertEquals(OwlAndroidValues.TorchRequest(false, null), OwlAndroidValues.torchRequest(Str("toggle"), true, 1))
        assertEquals(OwlAndroidValues.TorchRequest(true, 2), OwlAndroidValues.torchRequest(Num(40.0), false, 5))
        assertEquals(OwlAndroidValues.TorchRequest(true, null), OwlAndroidValues.torchRequest(Num(40.0), false, 1))
        assertEquals(OwlAndroidValues.TorchRequest(false, null), OwlAndroidValues.torchRequest(Num(0.0), true, 5))
        assertNull(OwlAndroidValues.torchRequest(Str("blink"), false, 1))
        assertEquals(40, OwlAndroidValues.torchPercent(2, 5))
    }

    @Test fun modesShape() {
        val v = OwlAndroidValues.modes(
            OwlAndroidValues.ModesInfo("priority", false, "vibrate", null, null, false, true, false, true, true, true, 50, false),
        )
        assertEquals(TRUE, v.field("dnd"))
        assertEquals(Str("priority"), v.field("dndAllows"))
        assertEquals(Null, v.field("torch"))
        assertEquals(Num(50.0), v.field("brightness"))
        assertEquals(14, (v as Obj).fields.size)
        assertEquals(FALSE, OwlAndroidValues.modes(
            OwlAndroidValues.ModesInfo("all", false, "normal", false, 100, false, false, false, false, false, false, null, true),
        ).field("dnd"))
        assertEquals(50, OwlAndroidValues.brightnessPercent(2047, 4095))
    }

    @Test fun alarmSimDeviceNetwork() {
        assertEquals(Obj(mapOf("set" to FALSE, "time" to Null, "app" to Null)), OwlAndroidValues.alarm(null, null))
        assertEquals(Num(1_700_000_000.0), OwlAndroidValues.alarm(1_700_000_000_999, "com.clock").field("time"))
        val noSim = OwlAndroidValues.sim(true, false, "Carrier", 3, true, true)
        assertEquals(Null, noSim.field("carrier"))
        assertEquals(Null, noSim.field("signal"))
        assertEquals(FALSE, noSim.field("roaming"))
        assertEquals(Str("Xiaomi"), OwlAndroidValues.device("23", "xiaomi", "15", 35, "").field("maker"))
        val net = OwlAndroidValues.network(100, -1, 0, 5, 2_500)
        assertEquals(Null, net.field("tx"))
        assertEquals(Num(2.5), net.field("uptime"))
    }

    @Test fun powerNormalisesUnitsAndSign() {
        assertEquals(-450, OwlAndroidValues.current(450_000, charging = false, onBattery = true))
        assertEquals(1200, OwlAndroidValues.current(-1200, charging = true, onBattery = false))
        val v = OwlAndroidValues.power(-500, null, 4.0, 3_000_000, -1, 3_000_000, 9_000_000)
        assertEquals(Num(-2.0), v.field("watts"))
        assertEquals(Num(3000.0), v.field("charge"))
        assertEquals(Null, v.field("chargeTime"))
        assertEquals(Num(3000.0), v.field("maxCurrent"))
        assertEquals(Num(9.0), v.field("maxVoltage"))
    }

    @Test fun appKeysRoundTripThroughComponents() {
        assertEquals("com.app/.Main", OwlAndroidValues.shortComponent("com.app", "com.app.Main"))
        assertEquals("com.app/org.Other", OwlAndroidValues.shortComponent("com.app", "org.Other"))
        assertEquals("com.app" to "com.app.Main", OwlAndroidValues.componentOf("com.app/.Main"))
        assertEquals("com.app" to "com.app.Main", OwlAndroidValues.componentOf("a:com.app/.Main"))
        assertEquals("com.app" to "org.Other", OwlAndroidValues.componentOf("a:com.app/org.Other@10"))
        assertNull(OwlAndroidValues.componentOf("com.spotify.music"))
        assertNull(OwlAndroidValues.componentOf("Spotify"))
        assertNull(OwlAndroidValues.componentOf("https://example.com/x"))
    }

    @Test fun appsAndDrawerShapes() {
        val list = listOf(OwlAndroidValues.AppInfo("Signal Messenger", "org.thoughtcrime.securesms", "org.thoughtcrime.securesms.RoutingActivity", false))
        val app = (OwlAndroidValues.apps(list) as Lst).items.single()
        assertEquals(Str("org.thoughtcrime.securesms/.RoutingActivity"), app.field("key"))
        assertEquals(Str("app:org.thoughtcrime.securesms"), app.field("icon"))
        val drawer = OwlAndroidValues.drawer(list)
        assertEquals(Str("missing"), drawer.field("linux"))
        val entry = (drawer.field("apps") as Lst).items.single()
        assertEquals(Str("a:org.thoughtcrime.securesms/.RoutingActivity"), entry.field("key"))
        assertEquals(Str("icon:a:org.thoughtcrime.securesms/.RoutingActivity"), entry.field("icon"))
        assertEquals(Str("SM"), entry.field("initials"))
        assertEquals(Lst(listOf(Str("info"))), entry.field("actions"))
        assertEquals(Obj(mapOf("default" to Null, "installed" to Lst(emptyList()))), OwlAndroidValues.agents())
        assertEquals("Sp", OwlAndroidValues.initials("spotify"))
        assertEquals("?", OwlAndroidValues.initials("..."))
    }

    @Test fun moduleClaimsEveryAndroidSourceTheStoreUsesExceptBattery() {
        val kinds = OwlAndroidSourcesModule.sources
        for (k in listOf("system", "media", "device", "notifications", "apps", "volume", "modes", "drawer", "network", "agents", "alarm", "sim", "power")) {
            assertTrue(k, "android.$k" in kinds)
        }
    }

    @Test fun widgetsReadingAndroidSourcesCompile() {
        val w = OwlWidgetProgram.compile(
            """
            widget "t" {
              meta { owl: 4 }
              size: 2x1
              source m = android.media
              source v = android.volume
              Column {
                Text { text: m.title; onTap: media("toggle") }
                Text { text: v.level; onTap: volume("up") }
              }
            }
            """.trimIndent(),
        )
        assertTrue(w.program.globals.any { it is Global.Source && it.kind == "android.media" })
    }
}
