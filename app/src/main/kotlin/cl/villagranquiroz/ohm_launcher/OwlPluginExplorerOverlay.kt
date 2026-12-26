package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.omalauncher.widgets.market.CatalogEntry
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Full Omalauncher-style visual explorer for OWL widgets (`SimonSchubert/omarchy-widgets` + local
 * bundled/imported `.owl`) and Omarchy plugins (installed QML plugins + `omarchyplugins.com`).
 * Uses Omarchy live theme colors and native Android views with async downsampled previews.
 */
internal class OwlPluginExplorerOverlay(
    context: Context,
    private val initialSection: ExplorerSection,
    private val themeSlug: String?,
    private val panelOpacity: Double,
    private val callbacks: Callbacks,
) : FrameLayout(context) {

    interface Callbacks {
        fun loadLocalOwlEntries(): List<OwlWidgetStore.Entry>
        fun isOwlShaInstalled(sha256: String): Boolean
        fun linuxInstallLabel(): String?
        fun onLinuxInstallTapped()
        fun onAddLocalOwl(entry: OwlWidgetStore.Entry)
        fun onImportOwlFile()
        fun onInstallStoreOwl(entry: CatalogEntry, onDone: (Result<OwlWidgetStore.Entry>) -> Unit)
        fun onRemoveStoreOwl(entry: CatalogEntry, onDone: (Boolean) -> Unit)
        fun loadInstalledPlugins(): Pair<List<Plugin>, List<Plugin>>
        fun onAddPluginToDesktop(plugin: Plugin)
        fun onTogglePluginEnabled(plugin: Plugin, currentlyEnabled: Boolean, onDone: () -> Unit)
        fun onDeletePlugin(plugin: Plugin, onDone: () -> Unit)
        fun onInstallMarketplacePlugin(entry: MarketplaceEntry, onDone: (String) -> Unit)
        fun onDismissed()
    }

    private val storeClient = OwlStoreClient(context.cacheDir)
    private val nerdFont: Typeface = NerdFont.load(context)
    private val monoFont: Typeface = Typeface.MONOSPACE

    private val bgColor = OmarchyUiTheme.color("background", 0xFF1A1B26.toInt())
    private val surfaceColor = OmarchyUiTheme.surfaceColor(0xFF24283B.toInt())
    private val darkSurface = OmarchyUiTheme.color("dark_background", 0xFF16161E.toInt())
    private val fgColor = OmarchyUiTheme.color("foreground", 0xFFC0CAF5.toInt())
    private val mutedColor = OmarchyUiTheme.readableMuted(bgColor, fgColor)
    private val accentColor = OmarchyUiTheme.color("accent", 0xFF7AA2F7.toInt())
    private val greenColor = OmarchyUiTheme.color("green", 0xFF9ECE6A.toInt())
    private val redColor = OmarchyUiTheme.color("urgent", 0xFFF7768E.toInt())
    private val borderColor = OmarchyUiTheme.borderColor(bgColor, fgColor)

    private var section = initialSection
    private var owlTab = OwlExplorerFilter.TAB_ALL
    private var pluginTab = OwlExplorerFilter.TAB_ALL
    private var owlQuery = ""
    private var pluginQuery = ""

    private var owlLoading = false
    private var owlError: String? = null
    private var owlEntries: List<CatalogEntry> = emptyList()
    private var localOwlEntries: List<OwlWidgetStore.Entry> = emptyList()
    private var installedOwlShas: Set<String> = emptySet()

    private var pluginsLoading = false
    private var pluginsError: String? = null
    private var pluginRows: List<PluginExplorerRow> = emptyList()

    private var detailOwl: CatalogEntry? = null
    private var detailPlugin: PluginExplorerRow? = null
    private var detailStatus: OwlStoreClient.Status? = null
    private var detailChecking = false
    private var detailBusyMessage: String? = null
    private var detailErrorMessage: String? = null
    private var detailGeneration = 0
    private var loadGeneration = 0
    private var closed = false

    private val card = LinearLayout(context)
    private val backButton = TextView(context)
    private val titleView = TextView(context)
    private val segmentBar = LinearLayout(context)
    private val segmentOwl = TextView(context)
    private val segmentPlugins = TextView(context)
    private val refreshButton = TextView(context)
    private val closeButton = TextView(context)

    private val browseContainer = LinearLayout(context)
    private val searchInput = EditText(context)
    private val chipRow = LinearLayout(context)
    private val localStripScroll = HorizontalScrollView(context)
    private val localStrip = LinearLayout(context)
    private val statusLine = TextView(context)
    private val recycler = RecyclerView(context)

    private val detailScroll = ScrollView(context)
    private val detailBody = LinearLayout(context)

    private val owlAdapter = OwlGridAdapter()
    private val pluginAdapter = PluginListAdapter()

    private var backDispatcher: OnBackInvokedDispatcher? = null
    private val backCallback = OnBackInvokedCallback { handleBack() }

    init {
        isClickable = true
        isFocusable = true
        setBackgroundColor(withAlpha(darkSurface, 0xCC))
        setOnClickListener { close() }

        val panelAlpha = (panelOpacity.coerceIn(0.65, 1.0) * 255).roundToInt().coerceIn(165, 255)
        card.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = panelDrawable(withAlpha(bgColor, panelAlpha), borderColor, 14f)
            elevation = dp(20).toFloat()
        }

        buildHeader()
        buildBrowseView()
        buildDetailView()

        card.addView(browseContainer, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        card.addView(detailScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        detailScroll.visibility = GONE

        addView(
            card,
            LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER).apply {
                setMargins(dp(12), dp(42), dp(12), dp(28))
            },
        )

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val lp = card.layoutParams as LayoutParams
            lp.topMargin = maxOf(dp(24), bars.top + dp(10))
            lp.bottomMargin = maxOf(dp(20), maxOf(bars.bottom, ime) + dp(10))
            card.layoutParams = lp
            insets
        }

        applySectionUi()
        loadSectionData(forceRefresh = false)
    }

    private fun buildHeader() {
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton.apply {
            text = NerdGlyph.LEFT
            typeface = nerdFont
            textSize = 20f
            setTextColor(fgColor)
            gravity = Gravity.CENTER
            visibility = GONE
            setOnClickListener { handleBack() }
        }
        titleView.apply {
            text = "Explorador"
            typeface = monoFont
            textSize = 15f
            setTextColor(fgColor)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        refreshButton.apply {
            text = "↻"
            typeface = monoFont
            textSize = 18f
            setTextColor(mutedColor)
            gravity = Gravity.CENTER
            contentDescription = "Actualizar"
            setOnClickListener { loadSectionData(forceRefresh = true) }
        }
        closeButton.apply {
            text = "✕"
            typeface = monoFont
            textSize = 16f
            setTextColor(mutedColor)
            gravity = Gravity.CENTER
            contentDescription = "Cerrar"
            setOnClickListener { close() }
        }
        topRow.addView(backButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        topRow.addView(titleView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(8) })
        topRow.addView(refreshButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        topRow.addView(closeButton, LinearLayout.LayoutParams(dp(36), dp(36)))
        card.addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        segmentBar.apply {
            orientation = LinearLayout.HORIZONTAL
            background = panelDrawable(Color.TRANSPARENT, borderColor, 10f)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        fun styleSegment(view: TextView, label: String, target: ExplorerSection) {
            view.apply {
                text = label
                typeface = monoFont
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(7), dp(10), dp(7))
                setOnClickListener {
                    if (section != target) {
                        section = target
                        detailOwl = null
                        detailPlugin = null
                        applySectionUi()
                        loadSectionData(forceRefresh = false)
                    }
                }
            }
        }
        styleSegment(segmentOwl, "Widgets OmaLauncher", ExplorerSection.OWL_WIDGETS)
        styleSegment(segmentPlugins, "Plugins Omarchy", ExplorerSection.PLUGINS)
        segmentBar.addView(segmentOwl, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        segmentBar.addView(segmentPlugins, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        card.addView(
            segmentBar,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(10)
            },
        )
    }

    private fun buildBrowseView() {
        browseContainer.orientation = LinearLayout.VERTICAL

        searchInput.apply {
            setSingleLine(true)
            typeface = monoFont
            textSize = 13f
            setTextColor(fgColor)
            setHintTextColor(mutedColor)
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = panelDrawable(surfaceColor, borderColor, 10f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val value = s?.toString().orEmpty()
                    if (section == ExplorerSection.OWL_WIDGETS) owlQuery = value else pluginQuery = value
                    renderBrowseContent()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        browseContainer.addView(searchInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val chipScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
        }
        chipRow.orientation = LinearLayout.HORIZONTAL
        chipScroll.addView(chipRow, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        browseContainer.addView(
            chipScroll,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            },
        )

        localStripScroll.isHorizontalScrollBarEnabled = false
        localStrip.orientation = LinearLayout.HORIZONTAL
        localStripScroll.addView(localStrip, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        browseContainer.addView(
            localStripScroll,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) },
        )

        statusLine.apply {
            typeface = monoFont
            textSize = 11.5f
            setTextColor(mutedColor)
            setPadding(dp(2), dp(2), dp(2), dp(6))
        }
        browseContainer.addView(statusLine, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        recycler.clipToPadding = false
        recycler.setPadding(0, dp(2), 0, dp(8))
        browseContainer.addView(recycler, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun buildDetailView() {
        detailBody.orientation = LinearLayout.VERTICAL
        detailBody.setPadding(dp(2), dp(4), dp(2), dp(16))
        detailScroll.addView(detailBody, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ViewCompat.requestApplyInsets(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backDispatcher = findOnBackInvokedDispatcher()?.also {
                it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCallback)
            }
        }
    }

    override fun onDetachedFromWindow() {
        loadGeneration++
        detailGeneration++
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backDispatcher?.unregisterOnBackInvokedCallback(backCallback)
            backDispatcher = null
        }
        super.onDetachedFromWindow()
    }

    fun handleBack(): Boolean {
        if (detailOwl != null || detailPlugin != null) {
            detailOwl = null
            detailPlugin = null
            detailStatus = null
            detailBusyMessage = null
            detailErrorMessage = null
            detailGeneration++
            applySectionUi()
            renderBrowseContent()
            return true
        }
        close()
        return true
    }

    fun close() {
        if (closed) return
        closed = true
        hideKeyboard()
        (parent as? ViewGroup)?.removeView(this)
        callbacks.onDismissed()
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun applySectionUi() {
        val inDetail = detailOwl != null || detailPlugin != null
        backButton.visibility = if (inDetail) VISIBLE else GONE
        segmentBar.visibility = if (inDetail) GONE else VISIBLE
        refreshButton.visibility = if (inDetail) GONE else VISIBLE
        browseContainer.visibility = if (inDetail) GONE else VISIBLE
        detailScroll.visibility = if (inDetail) VISIBLE else GONE

        titleView.text = when {
            detailOwl != null -> detailOwl!!.name
            detailPlugin != null -> detailPlugin!!.name
            section == ExplorerSection.OWL_WIDGETS -> "Widgets OmaLauncher"
            else -> "Plugins Omarchy"
        }

        val owlSelected = section == ExplorerSection.OWL_WIDGETS
        segmentOwl.setTextColor(if (owlSelected) accentColor else mutedColor)
        segmentOwl.background = if (owlSelected) panelDrawable(withAlpha(accentColor, 0x26), accentColor, 8f) else null
        segmentPlugins.setTextColor(if (!owlSelected) accentColor else mutedColor)
        segmentPlugins.background = if (!owlSelected) panelDrawable(withAlpha(accentColor, 0x26), accentColor, 8f) else null

        if (!inDetail) {
            val desiredQuery = if (owlSelected) owlQuery else pluginQuery
            if (searchInput.text?.toString() != desiredQuery) {
                searchInput.setText(desiredQuery)
                searchInput.setSelection(desiredQuery.length)
            }
            searchInput.hint = if (owlSelected) {
                "Buscar widgets de OmaLauncher (${owlEntries.size})…"
            } else {
                "Buscar plugins instalados o en Marketplace…"
            }
            if (owlSelected) {
                val columns = if (resources.displayMetrics.widthPixels >= dp(640)) 3 else 2
                if (recycler.layoutManager !is GridLayoutManager || (recycler.layoutManager as GridLayoutManager).spanCount != columns) {
                    recycler.layoutManager = GridLayoutManager(context, columns)
                }
                if (recycler.adapter !== owlAdapter) recycler.adapter = owlAdapter
            } else {
                if (recycler.layoutManager !is LinearLayoutManager || recycler.layoutManager is GridLayoutManager) {
                    recycler.layoutManager = LinearLayoutManager(context)
                }
                if (recycler.adapter !== pluginAdapter) recycler.adapter = pluginAdapter
            }
        }
    }

    private fun loadSectionData(forceRefresh: Boolean) {
        val gen = ++loadGeneration
        if (section == ExplorerSection.OWL_WIDGETS) {
            if (!forceRefresh && owlEntries.isNotEmpty() && !owlLoading) {
                refreshInstalledOwlSnapshot(gen)
                return
            }
            owlLoading = true
            owlError = null
            renderBrowseContent()
            ioExecutor.execute {
                val locals = runCatching { callbacks.loadLocalOwlEntries() }.getOrDefault(emptyList())
                val catalogResult = runCatching {
                    storeClient.catalog(maxAgeMillis = if (forceRefresh) 0L else 60 * 60 * 1000L)
                }
                val installed = catalogResult.getOrNull().orEmpty()
                    .filter { callbacks.isOwlShaInstalled(it.sha256) }
                    .mapTo(HashSet()) { it.sha256.lowercase() }
                post {
                    if (closed || gen != loadGeneration) return@post
                    owlLoading = false
                    localOwlEntries = locals
                    installedOwlShas = installed
                    catalogResult.onSuccess {
                        owlEntries = it
                        owlError = null
                    }.onFailure { err ->
                        owlError = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                    }
                    applySectionUi()
                    renderBrowseContent()
                }
            }
        } else {
            if (!forceRefresh && pluginRows.isNotEmpty() && !pluginsLoading) {
                renderBrowseContent()
                return
            }
            pluginsLoading = true
            pluginsError = null
            renderBrowseContent()
            ioExecutor.execute {
                val (active, disabled) = runCatching { callbacks.loadInstalledPlugins() }
                    .getOrDefault(emptyList<Plugin>() to emptyList())
                val marketResult = runCatching { MarketplaceCatalog(UrlConnectionHttpFetcher()).fetch() }
                val merged = OwlExplorerFilter.mergePlugins(active, disabled, marketResult.getOrDefault(emptyList()))
                post {
                    if (closed || gen != loadGeneration) return@post
                    pluginsLoading = false
                    pluginRows = merged
                    pluginsError = marketResult.exceptionOrNull()?.message
                    applySectionUi()
                    renderBrowseContent()
                }
            }
        }
    }

    private fun refreshInstalledOwlSnapshot(gen: Int) {
        ioExecutor.execute {
            val locals = runCatching { callbacks.loadLocalOwlEntries() }.getOrDefault(emptyList())
            val installed = owlEntries
                .filter { callbacks.isOwlShaInstalled(it.sha256) }
                .mapTo(HashSet()) { it.sha256.lowercase() }
            post {
                if (closed || gen != loadGeneration) return@post
                localOwlEntries = locals
                installedOwlShas = installed
                renderBrowseContent()
            }
        }
    }

    private fun renderBrowseContent() {
        if (detailOwl != null || detailPlugin != null) return
        if (section == ExplorerSection.OWL_WIDGETS) renderOwlBrowse() else renderPluginBrowse()
    }

    private fun renderOwlBrowse() {
        val tabs = OwlExplorerFilter.owlTabs(owlEntries, installedOwlShas, localOwlEntries.size)
        if (tabs.none { it.id == owlTab }) owlTab = OwlExplorerFilter.TAB_ALL
        renderChips(tabs, owlTab) { picked ->
            owlTab = picked
            renderOwlBrowse()
        }

        val showLocalStrip = (owlTab == OwlExplorerFilter.TAB_ALL || owlTab == OwlExplorerFilter.TAB_LOCAL) && owlQuery.isBlank()
        localStripScroll.visibility = if (showLocalStrip) VISIBLE else GONE
        if (showLocalStrip) {
            localStrip.removeAllViews()
            localOwlEntries.forEach { entry ->
                localStrip.addView(buildLocalOwlChipCard(entry))
            }
            localStrip.addView(
                buildQuickActionCard(
                    title = "+ Importar .owl",
                    subtitle = "Desde archivo",
                    accent = true,
                ) {
                    close()
                    callbacks.onImportOwlFile()
                },
            )
            callbacks.linuxInstallLabel()?.let { label ->
                localStrip.addView(
                    buildQuickActionCard(
                        title = "Linux (OWL)",
                        subtitle = label,
                        accent = false,
                    ) {
                        close()
                        callbacks.onLinuxInstallTapped()
                    },
                )
            }
        }

        val shown = OwlExplorerFilter.filterOwlEntries(owlEntries, owlTab, owlQuery, installedOwlShas)
        statusLine.text = when {
            owlLoading && owlEntries.isEmpty() -> "Cargando catálogo de ${OwlStoreClient.REPO}…"
            owlError != null && owlEntries.isEmpty() -> "Sin conexión al catálogo: $owlError"
            owlTab == OwlExplorerFilter.TAB_LOCAL -> "${localOwlEntries.size} widgets OWL locales / importados"
            shown.isEmpty() && owlQuery.isNotBlank() -> "Sin resultados para «${owlQuery.trim()}»"
            shown.isEmpty() && owlTab == OwlExplorerFilter.TAB_INSTALLED -> "Aún no has instalado widgets de la tienda"
            shown.isEmpty() && owlTab == OwlExplorerFilter.TAB_NEW -> "No hay widgets nuevos recientes"
            else -> "${shown.size} widgets · ${OwlStoreClient.REPO}"
        }
        statusLine.setTextColor(if (owlError != null && owlEntries.isEmpty()) redColor else mutedColor)
        owlAdapter.submit(shown)
    }

    private fun renderPluginBrowse() {
        localStripScroll.visibility = GONE
        val tabs = OwlExplorerFilter.pluginTabs(pluginRows)
        if (tabs.none { it.id == pluginTab }) pluginTab = OwlExplorerFilter.TAB_ALL
        renderChips(tabs, pluginTab) { picked ->
            pluginTab = picked
            renderPluginBrowse()
        }
        val shown = OwlExplorerFilter.filterPlugins(pluginRows, pluginTab, pluginQuery)
        statusLine.text = when {
            pluginsLoading && pluginRows.isEmpty() -> "Cargando plugins instalados y Marketplace…"
            pluginsError != null -> "${shown.size} plugins (Marketplace no disponible: ${pluginsError!!.take(80)})"
            shown.isEmpty() && pluginQuery.isNotBlank() -> "Sin resultados para «${pluginQuery.trim()}»"
            shown.isEmpty() -> "No hay plugins en esta categoría"
            else -> "${shown.size} plugins (${pluginRows.count { it.installedPlugin != null }} instalados)"
        }
        statusLine.setTextColor(if (pluginsError != null && pluginRows.isEmpty()) redColor else mutedColor)
        pluginAdapter.submit(shown)
    }

    private fun renderChips(tabs: List<ExplorerTab>, selectedId: String, onSelect: (String) -> Unit) {
        chipRow.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val selected = tab.id == selectedId
            val chip = TextView(context).apply {
                text = "${tab.label} (${tab.count})"
                typeface = monoFont
                textSize = 11.5f
                setTextColor(if (selected) accentColor else fgColor)
                setPadding(dp(11), dp(6), dp(11), dp(6))
                background = panelDrawable(
                    if (selected) withAlpha(accentColor, 0x26) else Color.TRANSPARENT,
                    if (selected) accentColor else borderColor,
                    12f,
                )
                setOnClickListener { onSelect(tab.id) }
            }
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    if (index > 0) marginStart = dp(6)
                },
            )
        }
    }

    private fun buildLocalOwlChipCard(entry: OwlWidgetStore.Entry): View {
        val label = when (entry.id) {
            "clock" -> context.getString(R.string.owl_clock)
            "battery" -> context.getString(R.string.owl_battery)
            else -> entry.name
        }
        val sizeText = entry.size?.let { "${it.first}×${it.second}" } ?: "${entry.minSize.first}×${entry.minSize.second}"
        return buildQuickActionCard(
            title = label,
            subtitle = "Local · $sizeText",
            accent = false,
        ) {
            close()
            callbacks.onAddLocalOwl(entry)
        }
    }

    private fun buildQuickActionCard(title: String, subtitle: String, accent: Boolean, onClick: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = panelDrawable(
                if (accent) withAlpha(accentColor, 0x22) else surfaceColor,
                if (accent) accentColor else borderColor,
                10f,
            )
            setOnClickListener { onClick() }
            addView(TextView(context).apply {
                text = title
                typeface = monoFont
                textSize = 12f
                setTextColor(if (accent) accentColor else fgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(context).apply {
                text = subtitle
                typeface = monoFont
                textSize = 10.5f
                setTextColor(mutedColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            layoutParams = LinearLayout.LayoutParams(dp(148), WRAP_CONTENT).apply { marginEnd = dp(8) }
        }

    // ---- Detail screen (OWL widget) -------------------------------------------------------------

    private fun openOwlDetail(entry: CatalogEntry) {
        hideKeyboard()
        detailOwl = entry
        detailPlugin = null
        detailBusyMessage = null
        detailErrorMessage = null
        detailStatus = storeClient.quickStatus(entry)
        detailChecking = detailStatus == null
        val gen = ++detailGeneration
        applySectionUi()
        renderOwlDetail()
        if (detailChecking) {
            ioExecutor.execute {
                val resolved = runCatching { storeClient.status(entry) }
                    .getOrElse { OwlStoreClient.Status.Failed(it.message.orEmpty().take(140)) }
                post {
                    if (closed || gen != detailGeneration || detailOwl?.id != entry.id) return@post
                    detailStatus = resolved
                    detailChecking = false
                    renderOwlDetail()
                }
            }
        }
    }

    private fun renderOwlDetail() {
        val entry = detailOwl ?: return
        detailBody.removeAllViews()
        detailScroll.scrollTo(0, 0)

        val previewPath = entry.previewFor(themeSlug)
        if (previewPath != null) {
            val previewFrame = FrameLayout(context).apply {
                background = panelDrawable(surfaceColor, borderColor, 10f)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            val img = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }
            previewFrame.addView(img, LayoutParams(MATCH_PARENT, dp(190)))
            detailBody.addView(previewFrame, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })
            bindPreview(img, previewPath, dp(360), dp(220))
        }

        val meta = buildList {
            add(OwlExplorerFilter.categoryLabel(entry.category ?: OwlExplorerFilter.TAB_OTHER))
            add(entry.author)
            add("v${entry.version}")
            if (entry.license.isNotBlank()) add(entry.license)
            entry.size?.let { add("${it.first}×${it.second}") }
        }.joinToString(" · ")
        detailBody.addView(TextView(context).apply {
            text = meta
            typeface = monoFont
            textSize = 11.5f
            setTextColor(mutedColor)
        })

        if (entry.description.isNotBlank()) {
            detailBody.addView(TextView(context).apply {
                text = entry.description
                typeface = monoFont
                textSize = 13f
                setTextColor(fgColor)
                setLineSpacing(dp(3).toFloat(), 1f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        val installed = entry.sha256.lowercase() in installedOwlShas
        val status = detailStatus
        val statusText: String
        val statusColor: Int
        when {
            detailBusyMessage != null -> { statusText = detailBusyMessage!!; statusColor = accentColor }
            detailChecking -> { statusText = "Verificando compatibilidad en Ohm…"; statusColor = mutedColor }
            status is OwlStoreClient.Status.Compatible && installed -> { statusText = "✓ Instalado y compatible con Ohm"; statusColor = greenColor }
            status is OwlStoreClient.Status.Compatible -> { statusText = "✓ Compatible con Ohm"; statusColor = greenColor }
            status is OwlStoreClient.Status.NeedsLinux -> { statusText = context.getString(R.string.owl_store_needs_linux); statusColor = mutedColor }
            status is OwlStoreClient.Status.NeedsNewerLauncher -> { statusText = context.getString(R.string.owl_store_needs_level, status.level, OwlStoreClient.languageLevel); statusColor = redColor }
            status is OwlStoreClient.Status.Unsupported -> { statusText = context.getString(R.string.owl_store_unsupported, status.capability); statusColor = redColor }
            status is OwlStoreClient.Status.Failed -> { statusText = context.getString(R.string.owl_store_item_failed, status.reason); statusColor = redColor }
            else -> { statusText = "Disponible"; statusColor = mutedColor }
        }
        detailBody.addView(TextView(context).apply {
            text = statusText
            typeface = monoFont
            textSize = 12f
            setTextColor(statusColor)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        detailErrorMessage?.let { err ->
            detailBody.addView(TextView(context).apply {
                text = err
                typeface = monoFont
                textSize = 11.5f
                setTextColor(redColor)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START
        }
        val canInstall = detailBusyMessage == null && !detailChecking && status == OwlStoreClient.Status.Compatible
        if (canInstall) {
            actionsRow.addView(
                actionButton(
                    if (installed) "[ Agregar al escritorio ]" else "[ Instalar y agregar ]",
                    accentColor,
                ) {
                    detailBusyMessage = "Instalando ${entry.name}…"
                    detailErrorMessage = null
                    renderOwlDetail()
                    callbacks.onInstallStoreOwl(entry) { result ->
                        post {
                            if (closed) return@post
                            result.onSuccess {
                                installedOwlShas = installedOwlShas + entry.sha256.lowercase()
                                close()
                            }.onFailure { err ->
                                detailBusyMessage = null
                                detailErrorMessage = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                                renderOwlDetail()
                            }
                        }
                    }
                },
            )
        }
        if (installed && detailBusyMessage == null) {
            val leftMargin = if (actionsRow.childCount > 0) dp(8) else 0
            actionsRow.addView(
                actionButton("[ Quitar ]", redColor) {
                    detailBusyMessage = "Eliminando…"
                    renderOwlDetail()
                    callbacks.onRemoveStoreOwl(entry) { removed ->
                        post {
                            if (closed) return@post
                            detailBusyMessage = null
                            if (removed) installedOwlShas = installedOwlShas - entry.sha256.lowercase()
                            renderOwlDetail()
                        }
                    }
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = leftMargin },
            )
        }
        if (actionsRow.childCount > 0) {
            detailBody.addView(actionsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }

        // Transparency disclosure (upstream InstallDisclosure)
        val packages = entry.requires.entries.joinToString("; ") { (mgr, pkgs) -> "$mgr: ${pkgs.joinToString(", ")}" }
            .ifBlank { "Ninguno" }
        detailBody.addView(TextView(context).apply {
            text = "Paquetes requeridos: $packages"
            typeface = monoFont
            textSize = 11f
            setTextColor(mutedColor)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        detailBody.addView(TextView(context).apply {
            text = if (entry.commands.isEmpty()) "Comandos: ninguno" else "Comandos que ejecuta:"
            typeface = monoFont
            textSize = 11f
            setTextColor(mutedColor)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        entry.commands.forEach { cmd ->
            detailBody.addView(TextView(context).apply {
                text = cmd.trimEnd()
                typeface = monoFont
                textSize = 10.5f
                setTextColor(fgColor)
                setPadding(dp(8), dp(6), dp(8), dp(6))
                background = panelDrawable(surfaceColor, borderColor, 6f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        }
    }

    // ---- Detail screen (Omarchy plugin) ---------------------------------------------------------

    private fun openPluginDetail(row: PluginExplorerRow) {
        hideKeyboard()
        detailOwl = null
        detailPlugin = row
        detailBusyMessage = null
        detailErrorMessage = null
        applySectionUi()
        renderPluginDetail()
    }

    private fun renderPluginDetail() {
        val row = detailPlugin ?: return
        detailBody.removeAllViews()
        detailScroll.scrollTo(0, 0)

        val meta = listOfNotNull(
            row.category.takeIf { it.isNotBlank() },
            row.author.takeIf { it.isNotBlank() },
            row.version.takeIf { it.isNotBlank() }?.let { "v$it" },
            row.id,
        ).joinToString(" · ")
        detailBody.addView(TextView(context).apply {
            text = meta
            typeface = monoFont
            textSize = 11.5f
            setTextColor(mutedColor)
        })

        if (row.description.isNotBlank()) {
            detailBody.addView(TextView(context).apply {
                text = row.description
                typeface = monoFont
                textSize = 13f
                setTextColor(fgColor)
                setLineSpacing(dp(3).toFloat(), 1f)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
        }

        val installed = row.installedPlugin
        val statusText = when {
            detailBusyMessage != null -> detailBusyMessage!!
            installed != null && !installed.isValid -> "⚠ Inválido: ${installed.validationErrors.joinToString("; ")}"
            installed != null && row.enabled -> "✓ Instalado y activo"
            installed != null -> "○ Instalado (desactivado)"
            else -> "Disponible en Omarchy Marketplace"
        }
        val statusColor = when {
            detailBusyMessage != null -> accentColor
            installed != null && !installed.isValid -> redColor
            installed != null && row.enabled -> greenColor
            else -> mutedColor
        }
        detailBody.addView(TextView(context).apply {
            text = statusText
            typeface = monoFont
            textSize = 12f
            setTextColor(statusColor)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        detailErrorMessage?.let { msg ->
            detailBody.addView(TextView(context).apply {
                text = msg
                typeface = monoFont
                textSize = 11.5f
                setTextColor(fgColor)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        }

        if (detailBusyMessage == null) {
            val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            if (installed != null) {
                if (installed.isValid && row.enabled && "bar-widget" in installed.kinds) {
                    actions.addView(actionButton("[ Agregar al escritorio ]", accentColor) {
                        close()
                        callbacks.onAddPluginToDesktop(installed)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10) })
                }
                actions.addView(
                    actionButton(if (row.enabled) "[ Desactivar ]" else "[ Activar ]", fgColor) {
                        detailBusyMessage = "Actualizando estado…"
                        renderPluginDetail()
                        callbacks.onTogglePluginEnabled(installed, row.enabled) {
                            post {
                                if (closed) return@post
                                detailPlugin = null
                                detailBusyMessage = null
                                applySectionUi()
                                loadSectionData(forceRefresh = false)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) },
                )
                actions.addView(
                    actionButton("[ Eliminar plugin ]", redColor) {
                        detailBusyMessage = "Eliminando…"
                        renderPluginDetail()
                        callbacks.onDeletePlugin(installed) {
                            post {
                                if (closed) return@post
                                detailPlugin = null
                                detailBusyMessage = null
                                applySectionUi()
                                loadSectionData(forceRefresh = false)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(8) },
                )
            } else if (row.marketplaceEntry != null) {
                actions.addView(actionButton("[ Instalar desde Marketplace ]", accentColor) {
                    detailBusyMessage = "Descargando ${row.name}…"
                    detailErrorMessage = null
                    renderPluginDetail()
                    callbacks.onInstallMarketplacePlugin(row.marketplaceEntry) { message ->
                        post {
                            if (closed) return@post
                            detailBusyMessage = null
                            detailErrorMessage = message
                            detailPlugin = null
                            applySectionUi()
                            loadSectionData(forceRefresh = false)
                        }
                    }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(10) })
            }
            detailBody.addView(actions)
        }
    }

    private fun actionButton(label: String, color: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        typeface = monoFont
        textSize = 12.5f
        setTextColor(color)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = panelDrawable(withAlpha(color, 0x1E), color, 8f)
        setOnClickListener { onClick() }
    }

    private fun bindPreview(view: ImageView, path: String, targetW: Int, targetH: Int) {
        view.tag = path
        view.setImageDrawable(null)
        previewExecutor.execute {
            val bitmap = storeClient.previewBitmap(path, targetW, targetH)
            view.post {
                if (!closed && view.tag == path && bitmap != null) {
                    view.setImageBitmap(bitmap)
                }
            }
        }
    }

    // ---- Adapters -------------------------------------------------------------------------------

    private inner class OwlGridAdapter : RecyclerView.Adapter<OwlGridAdapter.Holder>() {
        private var items: List<CatalogEntry> = emptyList()

        fun submit(next: List<CatalogEntry>) {
            items = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = panelDrawable(surfaceColor, borderColor, 10f)
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
            }
            val previewFrame = FrameLayout(context).apply {
                background = panelDrawable(darkSurface, withAlpha(fgColor, 0x22), 8f)
            }
            val placeholder = TextView(context).apply {
                typeface = monoFont
                textSize = 11f
                setTextColor(mutedColor)
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            previewFrame.addView(placeholder, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            previewFrame.addView(image, LayoutParams(MATCH_PARENT, MATCH_PARENT))
            container.addView(previewFrame, LinearLayout.LayoutParams(MATCH_PARENT, dp(96)))

            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val name = TextView(context).apply {
                typeface = monoFont
                textSize = 12.5f
                setTextColor(fgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val badge = TextView(context).apply {
                text = "NUEVO"
                typeface = monoFont
                textSize = 9f
                setTextColor(accentColor)
                setPadding(dp(4), dp(1), dp(4), dp(1))
                background = panelDrawable(withAlpha(accentColor, 0x22), accentColor, 4f)
                visibility = GONE
            }
            titleRow.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            titleRow.addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4) })
            container.addView(titleRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

            val status = TextView(context).apply {
                typeface = monoFont
                textSize = 10.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            container.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
            return Holder(container, placeholder, image, name, badge, status)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            holder.name.text = entry.name
            holder.placeholder.text = entry.name
            holder.badge.visibility = if (entry.new) VISIBLE else GONE

            val installed = entry.sha256.lowercase() in installedOwlShas
            val (statusText, statusColor) = when {
                installed -> "✓ Instalado" to greenColor
                !entry.supported -> "Requiere OWL v${entry.owl}" to redColor
                entry.needsLinux && !OwlModules.runsLinux -> "Requiere Linux" to mutedColor
                else -> {
                    val cat = OwlExplorerFilter.categoryLabel(entry.category ?: OwlExplorerFilter.TAB_OTHER)
                    val dim = entry.size?.let { " · ${it.first}×${it.second}" }.orEmpty()
                    "$cat$dim" to mutedColor
                }
            }
            holder.status.text = statusText
            holder.status.setTextColor(statusColor)

            val previewPath = entry.previewFor(themeSlug)
            if (previewPath != null) {
                bindPreview(holder.image, previewPath, dp(180), dp(110))
            } else {
                holder.image.tag = null
                holder.image.setImageDrawable(null)
            }
            holder.itemView.setOnClickListener { openOwlDetail(entry) }
        }

        override fun getItemCount(): Int = items.size

        inner class Holder(
            view: View,
            val placeholder: TextView,
            val image: ImageView,
            val name: TextView,
            val badge: TextView,
            val status: TextView,
        ) : RecyclerView.ViewHolder(view)
    }

    private inner class PluginListAdapter : RecyclerView.Adapter<PluginListAdapter.Holder>() {
        private var items: List<PluginExplorerRow> = emptyList()

        fun submit(next: List<PluginExplorerRow>) {
            items = next
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = panelDrawable(surfaceColor, borderColor, 10f)
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            val top = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val name = TextView(context).apply {
                typeface = monoFont
                textSize = 13f
                setTextColor(fgColor)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val status = TextView(context).apply {
                typeface = monoFont
                textSize = 10.5f
            }
            top.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            top.addView(status, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
            container.addView(top)

            val desc = TextView(context).apply {
                typeface = monoFont
                textSize = 11.5f
                setTextColor(mutedColor)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            container.addView(desc, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(3) })
            return Holder(container, name, status, desc)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = items[position]
            holder.name.text = row.name
            val installed = row.installedPlugin
            val (stateLabel, stateColor) = when {
                installed != null && !installed.isValid -> "⚠ Inválido" to redColor
                installed != null && row.enabled -> "✓ Activo" to greenColor
                installed != null -> "○ Desactivado" to mutedColor
                else -> "Instalar" to accentColor
            }
            holder.status.text = stateLabel
            holder.status.setTextColor(stateColor)
            val subtitle = row.description.ifBlank { "${row.category} · ${row.id}" }
            holder.desc.text = subtitle
            holder.itemView.setOnClickListener { openPluginDetail(row) }
        }

        override fun getItemCount(): Int = items.size

        inner class Holder(
            view: View,
            val name: TextView,
            val status: TextView,
            val desc: TextView,
        ) : RecyclerView.ViewHolder(view)
    }

    private fun panelDrawable(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = dp(radiusDp.roundToInt()).toFloat()
        setStroke(dp(1), stroke)
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha shl 24)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private val ioExecutor = ThreadPoolExecutor(
            2,
            2,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { task ->
            Thread(task, "ohm-explorer-io").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        private val previewExecutor = ThreadPoolExecutor(
            3,
            3,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
        ) { task ->
            Thread(task, "ohm-explorer-preview").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }.apply { allowCoreThreadTimeOut(true) }
    }
}
