package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.market.CatalogEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OwlExplorerModelTest {
    private fun entry(
        id: String,
        name: String,
        category: String? = "time",
        sha: String = "a".repeat(64),
        isNew: Boolean = false,
        added: String? = "2026-10-01",
    ) = CatalogEntry(
        id = id,
        name = name,
        author = id.substringBefore('/'),
        version = "1.0.0",
        description = "Widget $name",
        license = "MIT",
        path = "$id/widget.owl",
        sha256 = sha,
        size = 4 to 2,
        requires = emptyMap(),
        commands = emptyList(),
        preview = "$id/preview.png",
        owl = 1,
        category = category,
        added = added,
        new = isNew,
    )

    @Test fun owlTabsOrderCategoriesByCountAndTrackInstalledAndNew() {
        val entries = listOf(
            entry("a/clock", "Clock", category = "time", sha = "1".repeat(64), isNew = true, added = "2026-10-10"),
            entry("a/timer", "Timer", category = "time", sha = "2".repeat(64)),
            entry("b/stocks", "Stocks", category = "finance", sha = "3".repeat(64)),
            entry("c/misc", "Misc", category = null, sha = "4".repeat(64)),
        )
        val tabs = OwlExplorerFilter.owlTabs(entries, installedShas = setOf("2".repeat(64)), localCount = 2)
        assertEquals(listOf("all", "new", "local", "installed", "time", "finance", "other"), tabs.map { it.id })
        assertEquals(4, tabs.first { it.id == "all" }.count)
        assertEquals(1, tabs.first { it.id == "new" }.count)
        assertEquals(2, tabs.first { it.id == "local" }.count)
        assertEquals(1, tabs.first { it.id == "installed" }.count)
        assertEquals(2, tabs.first { it.id == "time" }.count)
    }

    @Test fun filterOwlEntriesMatchesQueryCategoryAndInstalled() {
        val entries = listOf(
            entry("alice/clock", "World Clock", category = "time", sha = "1".repeat(64), isNew = true, added = "2026-10-02"),
            entry("bob/btc", "Bitcoin Ticker", category = "finance", sha = "2".repeat(64), isNew = true, added = "2026-10-05"),
            entry("carol/notes", "Quick Notes", category = "productivity", sha = "3".repeat(64)),
        )
        val installed = setOf("2".repeat(64))
        assertEquals(listOf("bob/btc"), OwlExplorerFilter.filterOwlEntries(entries, "installed", "", installed).map { it.id })
        assertEquals(listOf("bob/btc", "alice/clock"), OwlExplorerFilter.filterOwlEntries(entries, "new", "", installed).map { it.id })
        assertEquals(listOf("alice/clock"), OwlExplorerFilter.filterOwlEntries(entries, "all", "tiempo", installed).map { it.id })
        assertTrue(OwlExplorerFilter.filterOwlEntries(entries, "local", "", installed).isEmpty())
    }

    @Test fun mergeAndFilterPluginsDeduplicatesInstalledAndMarketplace() {
        val manifest = PluginManifest(
            schemaVersion = 1,
            id = "demo.weather",
            name = "Weather",
            version = "1.2",
            author = "dev",
            license = "MIT",
            description = "Local weather",
            kinds = listOf("bar-widget"),
            entryPoints = mapOf("barWidget" to "Widget.qml"),
        )
        val active = listOf(Plugin("demo.weather", File("/nonexistent/demo.weather"), manifest, emptyList()))
        val market = listOf(
            MarketplaceEntry("demo.weather", "Weather", "Store weather", "dev", "1.2", "Widgets", emptyList(), "https://example.com/r", "", "", false),
            MarketplaceEntry("demo.cpu", "CPU Monitor", "Shows CPU", "dev", "0.9", "System", emptyList(), "https://example.com/cpu", "", "", false),
            MarketplaceEntry("suite.all", "Suite", "Skip suite", "dev", "1.0", "Desktop", emptyList(), "https://example.com/s", "", "", true),
        )
        val merged = OwlExplorerFilter.mergePlugins(active, emptyList(), market)
        assertEquals(listOf("demo.weather", "demo.cpu"), merged.map { it.id })
        assertEquals(true, merged.first().enabled)
        assertEquals(listOf("demo.weather"), OwlExplorerFilter.filterPlugins(merged, "installed", "").map { it.id })
        assertEquals(listOf("demo.cpu"), OwlExplorerFilter.filterPlugins(merged, "all", "cpu").map { it.id })
    }
}
