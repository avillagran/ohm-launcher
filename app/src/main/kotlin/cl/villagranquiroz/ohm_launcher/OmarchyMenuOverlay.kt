package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager

import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.appcompat.widget.AppCompatEditText
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors
import kotlin.math.min

internal data class OmarchyMenuEntry(
    val icon: String,
    val label: String,
    val detail: String? = null,
    val children: List<OmarchyMenuEntry> = emptyList(),
    val action: (() -> Unit)? = null,
    val iconKey: String? = null,
    val iconLoader: (() -> Drawable?)? = null,
    /** Memory-only lookup, safe on the UI thread; null means [iconLoader] has to run. */
    val cachedIconLoader: (() -> Drawable?)? = null,
    val trailingIcon: (() -> String)? = null,
    val trailingContentDescription: (() -> String)? = null,
    val trailingAction: (() -> Unit)? = null,
    /** When true, running [action] keeps the menu open (toggles, live refresh). */
    val staysOpen: Boolean = false,
    /** Resolved only when entering (and refreshing) a live submenu. */
    val childrenProvider: (() -> List<OmarchyMenuEntry>)? = null,
) {
    fun resolvedChildren(): List<OmarchyMenuEntry> = childrenProvider?.invoke() ?: children
}

internal object OmarchyMenuSearch {
    fun results(
        roots: List<OmarchyMenuEntry>,
        additionalEntries: List<OmarchyMenuEntry>,
        rawQuery: String,
        mode: OmarchyMenuSearchMode = OmarchyMenuSearchMode.ALL,
    ): List<OmarchyMenuEntry> {
        val query = rawQuery.trim().lowercase()
        if (query.isEmpty()) return emptyList()
        fun flatten(entries: List<OmarchyMenuEntry>, path: String = ""): List<OmarchyMenuEntry> = buildList {
            entries.forEach { entry ->
                add(if (entry.detail == null && path.isNotEmpty()) entry.copy(detail = path) else entry)
                val childPath = listOf(path, entry.label).filter(String::isNotEmpty).joinToString(" › ")
                addAll(flatten(entry.resolvedChildren(), childPath))
            }
        }
        fun matches(entry: OmarchyMenuEntry): Boolean =
            entry.label.lowercase().contains(query) || entry.detail.orEmpty().lowercase().contains(query)
        val additionalKeys = additionalEntries.mapNotNull(OmarchyMenuEntry::iconKey).toSet()
        val menuMatches = if (mode == OmarchyMenuSearchMode.APPS_ONLY) emptyList() else flatten(roots).filterNot { entry ->
            entry.iconKey?.let(additionalKeys::contains) == true || additionalEntries.any { it === entry }
        }.filter(::matches)
        val applicationMatches = additionalEntries.filter(::matches)
        return menuMatches + applicationMatches
    }
}

/** One recycled icon view. [key] identifies the entry it currently shows. */
internal interface OmarchyMenuIconSlot<T : Any> {
    var key: Any?
    fun show(icon: T?)
}

internal object OmarchyMenuIconBinder {
    /**
     * Shows a cached icon in the same frame. On a miss, loads it in the [background] and shows it
     * only if the slot still belongs to [key] by then.
     */
    fun <T : Any> bind(
        slot: OmarchyMenuIconSlot<T>,
        key: Any,
        cached: (() -> T?)?,
        load: () -> T?,
        background: (() -> Unit) -> Unit,
        main: (() -> Unit) -> Unit,
    ) {
        val sameEntry = slot.key == key
        slot.key = key
        val ready = cached?.invoke()
        if (ready != null) {
            slot.show(ready)
            return
        }
        // Rebinding the same entry keeps its previous icon until the fresh one arrives.
        if (!sameEntry) slot.show(null)
        background {
            // Rows recycled while queued (fast scrolling or typing) no longer need this icon.
            if (slot.key == key) {
                val icon = load()
                main { if (slot.key == key) slot.show(icon) }
            }
        }
    }
}

internal object OmarchyMenuEmptyStatePolicy {
    fun entries(
        visibleEntries: List<OmarchyMenuEntry>,
        queryIsBlank: Boolean,
        emptyEntry: OmarchyMenuEntry?,
    ): List<OmarchyMenuEntry> =
        if (visibleEntries.isEmpty() && queryIsBlank && emptyEntry != null) listOf(emptyEntry) else visibleEntries
}

/** Enter (hardware or IME) executes the first visible entry, dmenu-style. */
internal object OmarchyMenuEnterPolicy {
    fun firstVisible(visible: List<OmarchyMenuEntry>): OmarchyMenuEntry? = visible.firstOrNull()

    fun shouldOpen(entry: OmarchyMenuEntry): Boolean = entry.childrenProvider != null || entry.children.isNotEmpty()

    fun shouldRun(entry: OmarchyMenuEntry): Boolean = entry.action != null
}

internal enum class OmarchyMenuSearchMode { ALL, APPS_ONLY }

internal enum class OmarchyMenuInputPlacement { TOP, BOTTOM }

internal enum class OmarchyMenuMode(val inputPlacement: OmarchyMenuInputPlacement) {
    FULL(OmarchyMenuInputPlacement.TOP),
    APPS_ONLY(OmarchyMenuInputPlacement.BOTTOM),
}

internal object OmarchyMenuHeightPolicy {
    fun maximumHeight(viewportHeight: Int, mode: OmarchyMenuMode): Int =
        (viewportHeight * if (mode == OmarchyMenuMode.APPS_ONLY) 0.576f else 0.72f).toInt()
}

internal object OmarchyMenuDismissPolicy {
    fun isBackgroundTap(x: Float, y: Float, left: Int, top: Int, right: Int, bottom: Int): Boolean =
        x < left || x >= right || y < top || y >= bottom
}

internal object OmarchyMenuVerticalPlacement {
    fun top(
        viewportHeight: Int,
        cardHeight: Int,
        mode: OmarchyMenuMode,
        searchFocused: Boolean,
        centeredTop: Int,
        statusBar: Int,
        gap: Int,
    ): Int = if (mode == OmarchyMenuMode.APPS_ONLY && searchFocused) {
        (viewportHeight - cardHeight - gap).coerceAtLeast(statusBar + gap)
    } else {
        OmarchyMenuCardPlacement.top(searchFocused, centeredTop, statusBar, gap)
    }
}

internal object OmarchyMenuCardHeightPolicy {
    fun height(dynamicHeight: Int, maximumHeight: Int, mode: OmarchyMenuMode): Int =
        dynamicHeight.coerceAtMost(maximumHeight)
}

internal object OmarchyMenuAvailableHeightPolicy {
    fun bottom(fullHeight: Int, imeBottom: Int, mode: OmarchyMenuMode): Int =
        if (mode == OmarchyMenuMode.APPS_ONLY) (fullHeight - imeBottom).coerceAtLeast(0) else fullHeight
}

internal object OmarchyMenuBottomAnchorPolicy {
    fun anchor(existing: Int?, availableBottom: Int, gap: Int): Int =
        existing ?: (availableBottom - gap).coerceAtLeast(0)

    fun adjustForImeChange(existing: Int, oldImeBottom: Int, newImeBottom: Int): Int =
        existing + (newImeBottom - oldImeBottom)
}

internal enum class OmarchyMenuBackAction { GO_BACK, CLOSE }

internal object OmarchyMenuBackPolicy {
    fun action(levelCount: Int): OmarchyMenuBackAction =
        if (levelCount > 1) OmarchyMenuBackAction.GO_BACK else OmarchyMenuBackAction.CLOSE
}

internal object OmarchyMenuHeaderPolicy {
    fun showBack(levelCount: Int): Boolean = levelCount > 1
}

internal enum class OmarchyMenuOpenTrigger { LONG_PRESS, SWIPE_UP, DOUBLE_TAP, LOGO_TAP }

internal object OmarchyMenuInputPolicy {
    fun focusInput(trigger: OmarchyMenuOpenTrigger): Boolean =
        trigger == OmarchyMenuOpenTrigger.DOUBLE_TAP || trigger == OmarchyMenuOpenTrigger.SWIPE_UP
}

internal object OmarchyMenuFocusPolicy {
    fun shouldClearFocus(inputFocused: Boolean, imeWasVisible: Boolean, imeVisible: Boolean): Boolean =
        inputFocused && imeWasVisible && !imeVisible

    fun shouldDismiss(
        mode: OmarchyMenuMode,
        inputFocused: Boolean,
        imeWasVisible: Boolean,
        imeVisible: Boolean,
    ): Boolean =
        mode == OmarchyMenuMode.APPS_ONLY &&
            inputFocused &&
            imeWasVisible &&
            !imeVisible
}

internal class OmarchyMenuDismissGuard {
    private var started = false

    fun begin(): Boolean {
        if (started) return false
        started = true
        return true
    }
}

internal object OmarchySystemMenuPolicy {
    @Suppress("UNUSED_PARAMETER")
    fun showDefaultLauncherShortcut(alreadyDefault: Boolean): Boolean = true

    @Suppress("UNUSED_PARAMETER")
    fun showNotificationAccessShortcut(alreadyEnabled: Boolean): Boolean = true
}

private class MenuSearchEditText(context: Context) : AppCompatEditText(context) {
    var onImeBack: (() -> Unit)? = null

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) onImeBack?.invoke()
        return super.onKeyPreIme(keyCode, event)
    }
}

internal object OmarchyMenuCardPlacement {
    fun top(searchFocused: Boolean, centeredTop: Int, statusBar: Int, gap: Int): Int =
        if (searchFocused) statusBar.coerceAtLeast(0) + gap.coerceAtLeast(0) else centeredTop.coerceAtLeast(0)
}

/** Touch adaptation of Omarchy's centered Menu.qml surface. */
internal class OmarchyMenuOverlay(
    context: Context,
    private val rootEntries: List<OmarchyMenuEntry>,
    private var searchEntries: List<OmarchyMenuEntry> = emptyList(),
    private val rootTitle: String? = null,
    private val mode: OmarchyMenuMode = OmarchyMenuMode.FULL,
    private val emptyEntry: OmarchyMenuEntry? = null,
    /**
     * Optional asynchronous search provider. When set, typing no longer filters
     * local entries: the handler receives the query and posts matching entries
     * back (e.g. network-backed city suggestions).
     */
    private val asyncSearch: ((String, (List<OmarchyMenuEntry>) -> Unit) -> Unit)? = null,
    private val colors: Colors,
    private val onEntriesReordered: ((List<OmarchyMenuEntry>) -> Unit)? = null,
    private val onDismissed: () -> Unit,
) : FrameLayout(context) {
    data class Colors(
        val background: Int,
        val foreground: Int,
        val border: Int,
        val scrim: Int,
        val selectedBackground: Int,
        val selectedText: Int,
        val muted: Int,
    )

    private data class Level(val title: String, val entries: List<OmarchyMenuEntry>,
                             val provider: (() -> List<OmarchyMenuEntry>)? = null)

    private val style = OmarchyMenuStyle(context, colors)
    private val levels = mutableListOf(Level("", rootEntries))
    private val card = LinearLayout(context)
    private val headerRow = LinearLayout(context)
    private val backButton = TextView(context)
    private val header = MenuSearchEditText(context)
    private val rows = RecyclerView(context)
    private val rowAdapter = MenuRowAdapter()
    private var rowsMoved = false
    private var dragActive = false
    private var pendingAppEntries: (() -> List<OmarchyMenuEntry>)? = null
    private val nerdFont: Typeface = NerdFont.load(context)
    private val dismissGuard = OmarchyMenuDismissGuard()
    private var imeWasVisible = false
    private var imeBottomInset = 0
    private var visibleEntries: List<OmarchyMenuEntry> = emptyList()
    private var appsOnlyInputBottomOnScreen: Int? = null
    private val asyncHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var asyncGeneration = 0
    private var asyncResults: List<OmarchyMenuEntry>? = null
    private var asyncQuery: String = ""
    private var backDispatcher: OnBackInvokedDispatcher? = null
    private val backCallback = OnBackInvokedCallback {
        if (header.hasFocus()) {
            val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.hideSoftInputFromWindow(windowToken, 0)
            handleImeDismissal()
        } else {
            handleBack()
        }
    }
    private fun syncImeInsets(insets: WindowInsetsCompat?) {
        insets ?: return
        updateImeVisibility(
            insets.isVisible(WindowInsetsCompat.Type.ime()),
            insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
        )
    }
    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(colors.scrim)
        setOnClickListener { dismiss() }
        // Enter runs the first visible entry even when the search input is not focused
        // (the menu often opens without the keyboard, focus on the overlay root).
        setOnKeyListener { _, keyCode, event ->
            val enter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (enter && event?.action == KeyEvent.ACTION_DOWN) {
                executeFirstVisible()
                true
            } else false
        }
        card.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            background = style.panelBackground()
            elevation = dp(20).toFloat()
            isClickable = true
        }

        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        backButton.apply {
            text = NerdGlyph.LEFT
            textSize = 24f
            typeface = nerdFont
            gravity = Gravity.CENTER
            setTextColor(colors.foreground)
            contentDescription = context.getString(R.string.menu_back)
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { goBack() }
        }
        headerRow.addView(backButton, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))

        header.apply {
            onImeBack = ::handleImeDismissal
            setSingleLine(true)
            textSize = 17f
            typeface = nerdFont
            setTextColor(colors.foreground)
            setHintTextColor(OmarchyMenuStyle.withAlpha(colors.foreground, 0x94))
            background = null
            setPadding(0, 0, 0, 0)
            hint = rootTitle ?: context.getString(R.string.menu_go)
            setOnKeyListener { _, keyCode, event ->
                val enter = keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (enter && event?.action == KeyEvent.ACTION_DOWN) {
                    executeFirstVisible()
                    true
                } else false
            }
            setOnEditorActionListener { _, actionId, event ->
                val enterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER ||
                    event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                val submitAction = actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEARCH ||
                    actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_UNSPECIFIED
                if (enterKey || submitAction) {
                    executeFirstVisible()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) {
                    val query = value?.toString().orEmpty()
                    if (asyncSearch != null) {
                        scheduleAsyncSearch(query)
                    } else {
                        renderRows(query)
                    }
                    post(::updateCardLayout)
                }
                override fun afterTextChanged(value: Editable?) = Unit
            })
            onFocusChangeListener = OnFocusChangeListener { _, _ -> updateCardLayout() }
            setOnLongClickListener {
                if (levels.size > 1) goBack() else false
            }
        }
        headerRow.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        if (mode.inputPlacement == OmarchyMenuInputPlacement.TOP) {
            card.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        }

        rows.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = rowAdapter
            itemAnimator = null
            // A full refresh recycles every visible row; the default pool keeps only five.
            recycledViewPool.setMaxRecycledViews(VIEW_TYPE_ENTRY, MAX_RECYCLED_ROWS)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        if (onEntriesReordered != null) {
            ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
                override fun isLongPressDragEnabled(): Boolean =
                    levels.size == 1 && header.text.isNullOrBlank() && rowAdapter.reorderableItemCount > 1

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder,
                ): Boolean {
                    if (!isLongPressDragEnabled()) return false
                    val moved = rowAdapter.move(viewHolder.adapterPosition, target.adapterPosition)
                    if (moved) {
                        rowsMoved = true
                        visibleEntries = rowAdapter.snapshot()
                    }
                    return moved
                }

                override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) dragActive = true
                }

                override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                    super.clearView(recyclerView, viewHolder)
                    dragActive = false
                    if (rowsMoved) {
                        rowsMoved = false
                        onEntriesReordered?.invoke(rowAdapter.snapshot())
                    }
                    pendingAppEntries?.let { provider ->
                        pendingAppEntries = null
                        post { refreshAppEntries(provider) }
                    }
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
            }).attachToRecyclerView(rows)
        }
        card.addView(rows, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (mode.inputPlacement == OmarchyMenuInputPlacement.BOTTOM) {
            card.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        }
        addView(card, LayoutParams(dp(320), dp(420), Gravity.CENTER))
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            syncImeInsets(insets)
            insets
        }
        renderRows("")
        post(::updateCardLayout)
    }

    override fun onDetachedFromWindow() {
        asyncHandler.removeCallbacksAndMessages(ASYNC_SEARCH_TOKEN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backDispatcher?.unregisterOnBackInvokedCallback(backCallback)
            backDispatcher = null
        }
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val backgroundTap = OmarchyMenuDismissPolicy.isBackgroundTap(
            event.x,
            event.y,
            card.left,
            card.top,
            card.right,
            card.bottom,
        )
        if (backgroundTap) {
            if (event.actionMasked == MotionEvent.ACTION_UP) dismiss()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncImeInsets(ViewCompat.getRootWindowInsets(this))
        ViewCompat.requestApplyInsets(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backDispatcher = findOnBackInvokedDispatcher()?.also {
                it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, backCallback)
            }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        post(::updateCardLayout)
    }

    private fun updateCardLayout() {
        if (width <= 0 || height <= 0) return
        val cardWidth = min(dp(420), (width - dp(32)).coerceAtLeast(dp(280)))
        val query = header.text?.toString().orEmpty()
        // Height derives from the rows renderRows() last submitted, so async
        // search results resize the card exactly like local filtering does.
        val fixedHeight = dp(12 + 44 + 16)
        val maximumHeight = OmarchyMenuHeightPolicy.maximumHeight(height, mode)
        var visibleRowsHeight = 0
        visibleEntries.forEach { entry ->
            val rowHeight = dp(if (entry.detail == null) 54 else 62)
            if (fixedHeight + visibleRowsHeight + rowHeight <= maximumHeight) visibleRowsHeight += rowHeight
        }
        if (visibleEntries.isEmpty()) visibleRowsHeight = dp(50)
        val dynamicHeight = (fixedHeight + visibleRowsHeight).coerceAtLeast(dp(120))
        val cardHeight = OmarchyMenuCardHeightPolicy.height(dynamicHeight, maximumHeight, mode)
        val availableBottom = OmarchyMenuAvailableHeightPolicy.bottom(height, imeBottomInset, mode)
        val centeredTop = (availableBottom - cardHeight) / 2
        val statusBar = ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.statusBars())
            ?.top
            ?.coerceAtLeast(dp(24)) ?: dp(24)
        card.layoutParams = LayoutParams(cardWidth, cardHeight, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = OmarchyMenuVerticalPlacement.top(
                viewportHeight = availableBottom,
                cardHeight = cardHeight,
                mode = mode,
                searchFocused = header.hasFocus(),
                centeredTop = centeredTop,
                statusBar = statusBar,
                gap = dp(16),
            )
        }
        if (mode == OmarchyMenuMode.APPS_ONLY && imeBottomInset > 0) {
            postDelayed(::stabilizeAppsOnlyInputBottom, 120)
        }
    }

    private fun stabilizeAppsOnlyInputBottom() {
        if (mode != OmarchyMenuMode.APPS_ONLY || imeBottomInset <= 0 || header.height <= 0) return
        val location = IntArray(2)
        header.getLocationOnScreen(location)
        val currentBottom = location[1] + header.height
        val targetBottom = appsOnlyInputBottomOnScreen
        if (targetBottom == null) {
            appsOnlyInputBottomOnScreen = currentBottom
        } else {
            card.translationY += (targetBottom - currentBottom).toFloat()
        }
    }

    private fun updateImeVisibility(imeVisible: Boolean, imeBottom: Int = if (imeVisible) 1 else 0) {
        val actuallyVisible = imeVisible && imeBottom > 0
        val nextInset = if (actuallyVisible) imeBottom else 0
        if (!actuallyVisible) {
            appsOnlyInputBottomOnScreen = null
            card.translationY = 0f
        }
        if (imeBottomInset != nextInset) {
            imeBottomInset = nextInset
            post(::updateCardLayout)
        }
        if (OmarchyMenuFocusPolicy.shouldDismiss(mode, header.hasFocus(), imeWasVisible, actuallyVisible)) {
            dismiss()
            return
        }
        if (OmarchyMenuFocusPolicy.shouldClearFocus(header.hasFocus(), imeWasVisible, actuallyVisible)) {
            exitInputMode()
        }
        imeWasVisible = header.hasFocus() && actuallyVisible
    }

    private fun handleImeDismissal() {
        if (mode == OmarchyMenuMode.APPS_ONLY) dismiss() else exitInputMode()
    }

    private fun exitInputMode() {
        header.clearFocus()
        requestFocus()
        post(::updateCardLayout)
    }

    fun close() = dismiss()

    /** True while the overlay is attached (shown or dismissing). */
    val isOpen: Boolean get() = parent != null

    fun focusInput() {
        header.requestFocus()
        header.setSelection(header.text?.length ?: 0)
        post {
            val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.showSoftInput(header, InputMethodManager.SHOW_IMPLICIT)
            updateCardLayout()
        }
    }


    fun handleBack(): Boolean {
        when (OmarchyMenuBackPolicy.action(levels.size)) {
            OmarchyMenuBackAction.GO_BACK -> goBack()
            OmarchyMenuBackAction.CLOSE -> dismiss()
        }
        return true
    }

    private fun renderRows(query: String) {
        val normalized = query.trim().lowercase()
        val matchingEntries = if (asyncSearch != null) {
            // Async mode: root entries stay visible until results arrive;
            // an explicit empty list means "searched, nothing found".
            if (normalized.isEmpty()) levels.last().entries else asyncResults ?: levels.last().entries
        } else if (normalized.isEmpty()) {
            levels.last().entries
        } else {
            OmarchyMenuSearch.results(levels.first().entries, searchEntries, normalized, searchMode())
        }
        val visible = OmarchyMenuEmptyStatePolicy.entries(matchingEntries, normalized.isEmpty(), emptyEntry)
        visibleEntries = visible
        rowAdapter.submit(visible)
    }

    private fun scheduleAsyncSearch(query: String) {
        val normalized = query.trim()
        asyncQuery = normalized
        if (normalized.isEmpty()) {
            asyncGeneration++
            asyncResults = null
            renderRows("")
            return
        }
        val generation = ++asyncGeneration
        asyncHandler.removeCallbacksAndMessages(ASYNC_SEARCH_TOKEN)
        asyncHandler.postAtTime({
            if (generation != asyncGeneration) return@postAtTime
            asyncSearch?.invoke(normalized) { results ->
                post {
                    if (generation != asyncGeneration) return@post
                    asyncResults = results
                    renderRows(asyncQuery)
                    updateCardLayout()
                }
            }
        }, ASYNC_SEARCH_TOKEN, android.os.SystemClock.uptimeMillis() + ASYNC_SEARCH_DEBOUNCE_MS)
    }

    /** Re-renders the root level from [newEntries], keeping the current query/level state. */
    fun updateRootEntries(newEntries: List<OmarchyMenuEntry>) {
        if (levels.isEmpty()) return
        levels[0] = Level("", newEntries)
        renderRows(header.text?.toString().orEmpty())
        post(::updateCardLayout)
    }

    /** Refreshes the visible live level without navigating away or changing its query. */
    fun refreshDynamicEntries() {
        val level = levels.lastOrNull() ?: return
        val provider = level.provider ?: return
        levels[levels.lastIndex] = level.copy(entries = provider())
        renderRows(header.text?.toString().orEmpty())
        post(::updateCardLayout)
    }

    /**
     * Replaces the application entries in place, keeping the query and the open level. The provider
     * is read again after a drag, because refreshing the rows would cancel it.
     */
    fun refreshAppEntries(provider: () -> List<OmarchyMenuEntry>) {
        if (dragActive) {
            pendingAppEntries = provider
            return
        }
        val entries = provider()
        searchEntries = entries
        if (mode == OmarchyMenuMode.APPS_ONLY) levels[0] = levels[0].copy(entries = entries)
        levels.last().let { level ->
            level.provider?.let { levels[levels.lastIndex] = level.copy(entries = it()) }
        }
        renderRows(header.text?.toString().orEmpty())
        post(::updateCardLayout)
    }

    /** Enter runs the first visible entry (dmenu-style): submenus open, actions execute. */
    private fun executeFirstVisible() {
        val entry = OmarchyMenuEnterPolicy.firstVisible(visibleEntries) ?: return
        when {
            OmarchyMenuEnterPolicy.shouldOpen(entry) -> open(entry)
            OmarchyMenuEnterPolicy.shouldRun(entry) -> entry.action?.let {
                if (entry.staysOpen) it.invoke() else dismiss(it)
            }
        }
    }

    private fun searchMode(): OmarchyMenuSearchMode = when (mode) {
        OmarchyMenuMode.FULL -> OmarchyMenuSearchMode.ALL
        OmarchyMenuMode.APPS_ONLY -> OmarchyMenuSearchMode.APPS_ONLY
    }

    private fun activate(entry: OmarchyMenuEntry) {
        when {
            OmarchyMenuEnterPolicy.shouldOpen(entry) -> open(entry)
            entry.action != null && entry.staysOpen -> entry.action.invoke()
            entry.action != null -> dismiss(entry.action)
        }
    }

    private inner class EmptyRowHolder : RecyclerView.ViewHolder(
        TextView(context).apply {
            text = context.getString(R.string.no_results)
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setTextColor(colors.muted)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50))
        },
    )

    /** Builds the row views once; [bind] only updates their content. */
    private inner class MenuRowHolder(private val row: LinearLayout) :
        RecyclerView.ViewHolder(row), OmarchyMenuIconSlot<Drawable> {
        private val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }
        private val glyphView = TextView(context).apply {
            textSize = 20f
            typeface = nerdFont
            gravity = Gravity.CENTER
            setTextColor(style.rowTextColors())
        }
        private val labelView = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setTextColor(style.rowTextColors())
            maxLines = 1
        }
        private val detailView = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(colors.muted)
            maxLines = 1
        }
        private val chevronView = TextView(context).apply {
            text = "›"
            textSize = 21f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setTextColor(colors.muted)
        }
        private val trailingView = TextView(context).apply {
            textSize = 20f
            typeface = nerdFont
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = false
            elevation = dp(4).toFloat()
        }
        private var entry: OmarchyMenuEntry? = null

        override var key: Any?
            get() = iconView.tag
            set(value) { iconView.tag = value }

        override fun show(icon: Drawable?) = iconView.setImageDrawable(icon)

        init {
            row.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), 0, dp(12), 0)
                background = style.rowBackground()
                isClickable = true
                isFocusable = true
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50))
                    .apply { bottomMargin = dp(4) }
                addView(iconView, LinearLayout.LayoutParams(dp(34), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(glyphView, LinearLayout.LayoutParams(dp(30), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(labelView)
                    addView(detailView)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = dp(12) })
                addView(chevronView, LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(trailingView, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))
                setOnClickListener { entry?.let(::activate) }
            }
            trailingView.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) entry?.let { current ->
                    current.trailingAction?.invoke()
                    bindTrailing(current)
                    trailingView.setTextColor(colors.selectedText)
                }
                true
            }
        }

        fun bind(entry: OmarchyMenuEntry) {
            this.entry = entry
            row.contentDescription = entry.label
            labelView.text = entry.label
            detailView.text = entry.detail
            detailView.visibility = visibleIf(entry.detail != null)
            chevronView.visibility = visibleIf(OmarchyMenuEnterPolicy.shouldOpen(entry))
            bindIcon(entry)
            val hasTrailing = entry.trailingIcon != null && entry.trailingAction != null
            trailingView.visibility = visibleIf(hasTrailing)
            if (hasTrailing) {
                bindTrailing(entry)
                trailingView.setTextColor(colors.muted)
            }
            val height = dp(if (entry.detail == null) 50 else 58)
            if (row.layoutParams.height != height) {
                row.layoutParams = row.layoutParams.apply { this.height = height }
            }
        }

        private fun bindIcon(entry: OmarchyMenuEntry) {
            val loader = entry.iconLoader
            iconView.visibility = visibleIf(loader != null)
            glyphView.visibility = visibleIf(loader == null)
            if (loader == null) {
                key = null
                show(null)
                glyphView.text = entry.icon
                return
            }
            OmarchyMenuIconBinder.bind(
                slot = this,
                key = entry.iconKey ?: entry,
                cached = entry.cachedIconLoader,
                load = loader,
                background = { task -> iconExecutor.execute(task) },
                main = { task -> this@OmarchyMenuOverlay.post(task) },
            )
        }

        private fun bindTrailing(entry: OmarchyMenuEntry) {
            trailingView.text = entry.trailingIcon?.invoke()
            trailingView.contentDescription = entry.trailingContentDescription?.invoke()
        }

        private fun visibleIf(visible: Boolean): Int = if (visible) View.VISIBLE else View.GONE
    }

    private inner class MenuRowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var entries: List<OmarchyMenuEntry> = emptyList()
        val reorderableItemCount: Int get() = entries.size

        fun submit(newEntries: List<OmarchyMenuEntry>) {
            entries = newEntries
            notifyDataSetChanged()
        }

        fun move(from: Int, to: Int): Boolean {
            if (from !in entries.indices || to !in entries.indices || from == to) return false
            entries = entries.toMutableList().apply { add(to, removeAt(from)) }
            notifyItemMoved(from, to)
            return true
        }

        fun snapshot(): List<OmarchyMenuEntry> = entries.toList()

        override fun getItemCount(): Int = entries.size.coerceAtLeast(1)

        override fun getItemViewType(position: Int): Int =
            if (entries.isEmpty()) VIEW_TYPE_EMPTY else VIEW_TYPE_ENTRY

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == VIEW_TYPE_EMPTY) EmptyRowHolder() else MenuRowHolder(LinearLayout(context))

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is MenuRowHolder) holder.bind(entries[position])
        }
    }

    private fun open(entry: OmarchyMenuEntry) {
        levels += Level(entry.label, entry.resolvedChildren(), entry.childrenProvider)
        header.text?.clear()
        updateHeader()
        renderRows("")
        post(::updateCardLayout)
    }

    private fun goBack(): Boolean {
        if (levels.size <= 1) return false
        levels.removeAt(levels.lastIndex)
        header.text?.clear()
        updateHeader()
        renderRows("")
        post(::updateCardLayout)
        return true
    }

    private fun updateHeader() {
        backButton.visibility = if (OmarchyMenuHeaderPolicy.showBack(levels.size)) View.VISIBLE else View.GONE
        header.hint = if (levels.size == 1) rootTitle ?: context.getString(R.string.menu_go) else "${levels.last().title}…"
    }

    private fun dismiss(after: (() -> Unit)? = null) {
        if (!dismissGuard.begin()) return
        val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        keyboard.hideSoftInputFromWindow(windowToken, 0)
        animate().alpha(0f).setDuration(120).withEndAction {
            (parent as? ViewGroup)?.removeView(this)
            onDismissed()
            after?.invoke()
        }.start()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        private const val ASYNC_SEARCH_DEBOUNCE_MS = 300L
        private val ASYNC_SEARCH_TOKEN = Any()
        private const val VIEW_TYPE_EMPTY = 0
        private const val VIEW_TYPE_ENTRY = 1
        private const val MAX_RECYCLED_ROWS = 16

        val iconExecutor = Executors.newFixedThreadPool(2) { task ->
            Thread(task, "ohm-menu-icons").apply { priority = Thread.MIN_PRIORITY }
        }
    }
}
