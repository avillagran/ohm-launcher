package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.market.Catalog
import dev.omalauncher.widgets.market.CatalogEntry

internal enum class ExplorerSection { OWL_WIDGETS, PLUGINS }

internal data class ExplorerTab(val id: String, val label: String, val count: Int)

internal data class PluginExplorerRow(
    val id: String,
    val name: String,
    val description: String,
    val author: String,
    val version: String,
    val category: String,
    val installedPlugin: Plugin? = null,
    val enabled: Boolean = false,
    val marketplaceEntry: MarketplaceEntry? = null,
)

/**
 * Pure filtering, tab generation and sorting logic for the unified Omalauncher OWL + Omarchy
 * Plugin explorer. Mirrors upstream StoreScreen's category ordering and search matching.
 */
internal object OwlExplorerFilter {
    const val TAB_ALL = "all"
    const val TAB_NEW = "new"
    const val TAB_LOCAL = "local"
    const val TAB_INSTALLED = "installed"
    const val TAB_STORE = "store"
    const val TAB_OTHER = "other"

    fun owlTabs(
        entries: List<CatalogEntry>,
        installedShas: Set<String>,
        localCount: Int,
    ): List<ExplorerTab> = buildList {
        add(ExplorerTab(TAB_ALL, "Todos", entries.size))
        add(ExplorerTab(TAB_NEW, "Nuevos", entries.count { it.new }))
        if (localCount > 0) add(ExplorerTab(TAB_LOCAL, "Locales", localCount))
        val installedCount = entries.count { it.sha256.lowercase() in installedShas }
        add(ExplorerTab(TAB_INSTALLED, "Instalados", installedCount))
        val knownOrder = { cat: String -> Catalog.CATEGORIES.indexOf(cat).takeIf { it >= 0 } ?: Int.MAX_VALUE }
        entries.mapNotNull { it.category }
            .filter { it != TAB_OTHER }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareBy({ -it.value }, { knownOrder(it.key) }, { it.key }))
            .forEach { (cat, count) -> add(ExplorerTab(cat, categoryLabel(cat), count)) }
        val uncategorized = entries.count { it.category == null }
        if (uncategorized > 0) add(ExplorerTab(TAB_OTHER, categoryLabel(TAB_OTHER), uncategorized))
    }

    fun filterOwlEntries(
        entries: List<CatalogEntry>,
        tab: String,
        query: String,
        installedShas: Set<String>,
    ): List<CatalogEntry> {
        if (tab == TAB_LOCAL) return emptyList()
        val q = query.trim().lowercase()
        val filtered = entries
            .filter { entry ->
                when (tab) {
                    TAB_ALL -> true
                    TAB_NEW -> entry.new
                    TAB_INSTALLED -> entry.sha256.lowercase() in installedShas
                    TAB_OTHER -> entry.category == null
                    else -> entry.category == tab
                }
            }
            .filter { entry ->
                q.isEmpty() || listOf(
                    entry.name,
                    entry.description,
                    entry.author,
                    entry.category.orEmpty(),
                    categoryLabel(entry.category ?: TAB_OTHER),
                ).any { q in it.lowercase() }
            }
        return when (tab) {
            TAB_NEW -> filtered.sortedByDescending { it.added.orEmpty() }
            else -> filtered.sortedBy { entry ->
                when {
                    entry.sha256.lowercase() in installedShas -> 0
                    entry.supported && (!entry.needsLinux || OwlModules.runsLinux) -> 1
                    entry.supported -> 2
                    else -> 3
                }
            }
        }
    }

    fun mergePlugins(
        active: List<Plugin>,
        disabled: List<Plugin>,
        marketplace: List<MarketplaceEntry>,
    ): List<PluginExplorerRow> {
        val byId = LinkedHashMap<String, PluginExplorerRow>()
        val marketById = marketplace.filter { !it.isSuite && it.repoUrl.isNotBlank() }.associateBy { it.id }
        for (plugin in active) {
            val market = marketById[plugin.id]
            byId[plugin.id] = PluginExplorerRow(
                id = plugin.id,
                name = plugin.manifest?.name?.ifBlank { plugin.id } ?: plugin.id,
                description = plugin.manifest?.description.orEmpty().ifBlank { market?.description.orEmpty() },
                author = plugin.manifest?.author.orEmpty().ifBlank { market?.author.orEmpty() },
                version = plugin.manifest?.version.orEmpty().ifBlank { market?.version.orEmpty() },
                category = market?.category?.ifBlank { "Widgets" } ?: "Instalados",
                installedPlugin = plugin,
                enabled = true,
                marketplaceEntry = market,
            )
        }
        for (plugin in disabled) {
            if (plugin.id in byId) continue
            val market = marketById[plugin.id]
            byId[plugin.id] = PluginExplorerRow(
                id = plugin.id,
                name = plugin.manifest?.name?.ifBlank { plugin.id } ?: plugin.id,
                description = plugin.manifest?.description.orEmpty().ifBlank { market?.description.orEmpty() },
                author = plugin.manifest?.author.orEmpty().ifBlank { market?.author.orEmpty() },
                version = plugin.manifest?.version.orEmpty().ifBlank { market?.version.orEmpty() },
                category = market?.category?.ifBlank { "Widgets" } ?: "Instalados",
                installedPlugin = plugin,
                enabled = false,
                marketplaceEntry = market,
            )
        }
        for (entry in marketplace) {
            if (entry.isSuite || entry.repoUrl.isBlank() || entry.id in byId) continue
            byId[entry.id] = PluginExplorerRow(
                id = entry.id,
                name = entry.name,
                description = entry.description,
                author = entry.author,
                version = entry.version,
                category = entry.category.ifBlank { "Widgets" },
                installedPlugin = null,
                enabled = false,
                marketplaceEntry = entry,
            )
        }
        return byId.values.toList()
    }

    fun pluginTabs(rows: List<PluginExplorerRow>): List<ExplorerTab> = buildList {
        add(ExplorerTab(TAB_ALL, "Todos", rows.size))
        add(ExplorerTab(TAB_INSTALLED, "Instalados", rows.count { it.installedPlugin != null }))
        add(ExplorerTab(TAB_STORE, "Marketplace", rows.count { it.marketplaceEntry != null }))
        rows.map { it.category }
            .filter { it.isNotBlank() && it != "Instalados" }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareBy({ -it.value }, { it.key.lowercase() }))
            .forEach { (cat, count) -> add(ExplorerTab(cat, cat, count)) }
    }

    fun filterPlugins(
        rows: List<PluginExplorerRow>,
        tab: String,
        query: String,
    ): List<PluginExplorerRow> {
        val q = query.trim().lowercase()
        return rows.filter { row ->
            when (tab) {
                TAB_ALL -> true
                TAB_INSTALLED -> row.installedPlugin != null
                TAB_STORE -> row.marketplaceEntry != null
                else -> row.category.equals(tab, ignoreCase = true)
            }
        }.filter { row ->
            q.isEmpty() || listOf(row.name, row.id, row.description, row.author, row.category)
                .any { q in it.lowercase() }
        }
    }

    fun categoryLabel(category: String): String = when (category.lowercase()) {
        "news" -> "Noticias"
        "dev" -> "Dev"
        "productivity" -> "Productividad"
        "time" -> "Tiempo"
        "world" -> "Mundo"
        "sport" -> "Deporte"
        "finance" -> "Finanzas"
        "media" -> "Media"
        "games" -> "Juegos"
        "pets" -> "Mascotas"
        "fun" -> "Ocio"
        "home" -> "Hogar"
        "system" -> "Sistema"
        TAB_OTHER -> "Otros"
        else -> category.replaceFirstChar { it.uppercase() }
    }
}
