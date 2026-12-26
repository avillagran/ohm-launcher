package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OmarchyMenuAppsRefreshTest {
    private class Slot : OmarchyMenuIconSlot<String> {
        override var key: Any? = null
        val shown = mutableListOf<String?>()
        override fun show(icon: String?) {
            shown += icon
        }
    }

    private val background = ArrayDeque<() -> Unit>()
    private val main = ArrayDeque<() -> Unit>()

    private fun bind(slot: Slot, key: String, cached: String? = null, load: () -> String? = { "loaded $key" }) =
        OmarchyMenuIconBinder.bind(slot, key, { cached }, load, { background.addLast(it) }, { main.addLast(it) })

    private fun app(name: String) = OmarchyMenuEntry(
        icon = "app",
        label = name,
        detail = "pkg.${name.lowercase()}",
        iconKey = "pkg.${name.lowercase()}/Main",
    )

    @Test
    fun aCachedIconIsShownAtOnceWithoutBlankOrBackgroundWork() {
        val slot = Slot()
        bind(slot, "a", cached = "icon a")

        assertEquals(listOf<String?>("icon a"), slot.shown)
        assertTrue(background.isEmpty())
    }

    @Test
    fun aMissClearsTheRecycledIconAndThenShowsTheLoadedOne() {
        val slot = Slot()
        bind(slot, "a", cached = "icon a")
        bind(slot, "b")
        background.removeFirst()()
        main.removeFirst()()

        assertEquals(listOf("icon a", null, "loaded b"), slot.shown)
    }

    @Test
    fun anIconThatFinishesAfterItsRowWasRecycledIsDiscarded() {
        val slot = Slot()
        bind(slot, "a")
        background.removeFirst()()
        bind(slot, "b", cached = "icon b")
        main.removeFirst()()

        assertEquals(listOf(null, "icon b"), slot.shown)
    }

    @Test
    fun aRowRecycledWhileQueuedSkipsTheLoad() {
        val slot = Slot()
        var loads = 0
        bind(slot, "a") {
            loads++
            "a"
        }
        bind(slot, "b", cached = "icon b")
        background.removeFirst()()

        assertEquals(0, loads)
        assertTrue(main.isEmpty())
    }

    @Test
    fun rebindingTheSameAppKeepsItsIconUntilTheUpdatedOneLoads() {
        val slot = Slot()
        bind(slot, "a", cached = "old")
        bind(slot, "a") { "new" }
        assertEquals(listOf<String?>("old"), slot.shown)
        background.removeFirst()()
        main.removeFirst()()

        assertEquals(listOf<String?>("old", "new"), slot.shown)
    }

    @Test
    fun aLiveAppsSubmenuFindsInstalledAppsAndForgetsRemovedOnes() {
        var apps = listOf(app("Firefox"))
        val roots = listOf(OmarchyMenuEntry(icon = "apps", label = "Apps", childrenProvider = { apps }))
        fun search(query: String) = OmarchyMenuSearch.results(roots, apps, query).map { it.label }
        assertEquals(emptyList<String>(), search("signal"))

        apps = listOf(app("Signal"))

        assertEquals(listOf("Signal"), search("signal"))
        assertEquals(emptyList<String>(), search("firefox"))
        assertEquals(listOf("Signal"), roots.single().resolvedChildren().map { it.label })
    }

    @Test
    fun rebuildingTheSearchIndexMakesANewAppMatchTheSameQuery() {
        fun index(vararg names: String) =
            AppSearchIndex(names.map { SearchableApp("pkg.$it/Main", it, "pkg.${it.lowercase()}") })

        assertEquals(listOf("Signal"), index("Signal", "Maps").search("sig", 10).map { it.label })
        assertEquals(listOf("Sigma", "Signal"), index("Signal", "Maps", "Sigma").search("sig", 10).map { it.label })
    }
}
