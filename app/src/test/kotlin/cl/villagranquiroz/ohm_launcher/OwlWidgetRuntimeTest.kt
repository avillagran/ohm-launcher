package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import org.junit.Assert.*
import org.junit.Test

class OwlWidgetRuntimeTest {
    private class FakePlatform(var now: Long = 1_700_000_000_000L) : OwlRuntimePlatform {
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        val performed = mutableListOf<Pair<String, List<Value>>>()
        val requests = mutableListOf<String>()
        var response = OwlHttpResult(200, """{"items":[{"t":"a"},{"t":"b"}]}""")
        var saved: String? = null
        var invalidations = 0
        override fun nowMillis() = now
        override fun theme(name: String): Int? = 0xFF112233.toInt()
        override fun post(task: () -> Unit) = task()
        override fun postDelayed(delayMillis: Long, task: () -> Unit): Any = (delayMillis to task).also { timers += it }
        override fun cancel(token: Any) { timers.remove(token) }
        override fun background(task: () -> Unit) = task()
        override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int): OwlHttpResult { requests += url; return response }
        override fun perform(name: String, args: List<Value>, fromTrigger: Boolean): Boolean { performed += name to args; return name == "url" }
        override fun loadPersisted() = saved
        override fun savePersisted(text: String) { saved = text }
        override fun invalidate() { invalidations++ }
        fun runTimers(maxDelay: Long) {
            val due = timers.filter { it.first <= maxDelay }
            timers.removeAll(due)
            due.forEach { it.second() }
        }
    }

    private fun runtime(source: String, platform: FakePlatform = FakePlatform()) =
        OwlWidgetRuntime(OwlWidgetProgram.compile(source).program, platform)

    private fun List<OwlWidgetRuntime.Node>.flatten(): List<OwlWidgetRuntime.Node> = flatMap { listOf(it) + it.children.flatten() }
    private fun texts(nodes: List<OwlWidgetRuntime.Node>) = nodes.flatten().filter { it.kind == "Text" }.map { it.props.getValue("text").text() }

    @Test fun tapHandlersWriteStateAndRerender() {
        val r = runtime("""
            widget "counter" {
              state n = 0
              Column {
                Text { text: "n=${'$'}{n}" }
                Button { text: "+"; onTap: n = n + 1 }
              }
            }
        """.trimIndent())
        r.start()
        val button = r.render().flatten().first { it.kind == "Button" }
        button.handlers.getValue("onTap")(listOf(Num(1.0), Num(2.0)))
        button.handlers.getValue("onTap")(emptyList())
        assertEquals(listOf("n=2"), texts(r.render()))
    }

    @Test fun httpJsonSourceFeedsForListsAndRefreshesOnSchedule() {
        val platform = FakePlatform()
        val r = runtime("""
            widget "feed" {
              source feed = http("https://example.test/feed") every 15m json
              Column { for item in feed.items ?? [] { Text { text: item.t } } }
            }
        """.trimIndent(), platform)
        assertEquals(emptyList<String>(), texts(r.render()))
        r.start()
        assertEquals(listOf("a", "b"), texts(r.render()))
        assertEquals(listOf("https://example.test/feed"), platform.requests)
        assertTrue(platform.timers.any { it.first == 15 * 60 * 1000L })
    }

    @Test fun failedRequestsKeepTheLastValueAndRetrySooner() {
        val platform = FakePlatform()
        val r = runtime("""
            widget "feed" {
              source feed = http("https://example.test/feed") every 1h json
              Text { text: feed.items[0].t ?? "…" }
            }
        """.trimIndent(), platform)
        r.start()
        platform.response = OwlHttpResult(500, "", "HTTP 500")
        platform.runTimers(Long.MAX_VALUE)
        assertEquals(listOf("a"), texts(r.render()))
        assertTrue(platform.timers.any { it.first == 30_000L })
    }

    @Test fun actionsFromTriggersCannotOpenActivitiesButTapsCan() {
        val platform = FakePlatform()
        val r = runtime("""
            widget "t" {
              meta { owl: 4 }
              every 2s { url("https://example.test/auto") }
              onTap: url("https://example.test/tap")
              Text { text: "x" }
            }
        """.trimIndent(), platform)
        r.start()
        platform.runTimers(2_000L)
        assertTrue(platform.performed.isEmpty())
        r.tapTile()
        assertEquals("https://example.test/tap", platform.performed.single().second.single().text())
    }

    @Test fun persistedStateSurvivesAnotherInstance() {
        val platform = FakePlatform()
        val source = """
            widget "p" {
              state hits = 0 persist
              Button { text: "${'$'}{hits}"; onTap: hits = hits + 1 }
            }
        """.trimIndent()
        val first = runtime(source, platform)
        first.start()
        first.render().single().handlers.getValue("onTap")(emptyList())
        first.stop()
        val second = runtime(source, platform)
        assertEquals("1", second.render().single().props.getValue("text").text())
    }

    @Test fun componentsReceiveArgumentsAndLinuxActionsAreReportedNotRun() {
        val platform = FakePlatform()
        val r = runtime("""
            widget "c" {
              component Label(t) { Text { text: "<${'$'}{t}>" } }
              Column {
                Label { t: "hi" }
                Button { text: "go"; onTap: copy("x") }
              }
            }
        """.trimIndent(), platform)
        r.start()
        assertEquals(listOf("<hi>"), texts(r.render()))
        r.render().flatten().first { it.kind == "Button" }.handlers.getValue("onTap")(emptyList())
        assertEquals("copy", platform.performed.single().first)
        assertTrue(r.reports.any { it.contains("copy") })
    }

    @Test fun refreshWakesModuleSourcesAndModulesReportErrors() {
        var refreshed = 0
        var stopped = 0
        val platform = object : OwlRuntimePlatform by FakePlatform() {
            override fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit, report: (String) -> Unit): (() -> Unit)? {
                report("no access yet")
                update(Obj(mapOf("level" to Num(3.0))))
                return OwlSourceHandle({ stopped++ }) { refreshed++ }
            }
        }
        val r = OwlWidgetRuntime(OwlWidgetProgram.compile("""
            widget "v" {
              meta { owl: 13 }
              source v = android.volume
              Button { text: "${'$'}{v.level}"; onTap: refresh() }
            }
        """.trimIndent()).program, platform)
        r.start()
        assertEquals("3", r.render().single().props.getValue("text").text())
        r.render().single().handlers.getValue("onTap")(emptyList())
        assertEquals(1, refreshed)
        assertTrue(r.reports.contains("no access yet"))
        r.stop()
        assertEquals(1, stopped)
    }

    @Test fun modulesWithoutReportStillStartThroughTheOldSignature() {
        var started = false
        val platform = object : OwlRuntimePlatform by FakePlatform() {
            override fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit): (() -> Unit)? {
                started = true
                return {}
            }
            override fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit, report: (String) -> Unit) =
                startSource(source, arg, update)
        }
        OwlWidgetRuntime(OwlWidgetProgram.compile("widget { meta { owl: 13 }; source v = android.volume; Text { text: \"x\" } }").program, platform).start()
        assertTrue(started)
    }

    @Test fun tileLinuxFollowsTheLinuxModule() {
        val r = runtime("widget { meta { owl: 5 }; Text { text: linux ? \"yes\" : \"no\" } }")
        assertEquals(if (OwlModules.runsLinux) "yes" else "no", r.render().single().props.getValue("text").text())
    }

    @Test fun keyedForNodesCarryTheirKeyAndSourcePosition() {
        val r = runtime("""
            widget "k" {
              state items = [{id: "a"}, {id: "b"}]
              Column { for item in items key item.id { Text { text: item.id }; Spacer { } } }
            }
        """.trimIndent())
        val children = r.render().single().children
        assertEquals(4, children.size)
        val keys = children.map { it.key as OwlWidgetRuntime.ForKey }
        assertEquals(listOf("a", "a", "b", "b"), keys.map { it.key.text() })
        assertEquals(listOf(0, 1, 0, 1), keys.map { it.part })
        assertTrue(children.all { it.origin >= 0 })
        assertNull(runtime("widget { Column { for n in [1, 2] { Text { text: n } } } }").render().single().children.first().key)
    }
}
