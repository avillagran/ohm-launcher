package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

internal data class OmiHostDialogRow(
    val peerKey: String,
    val title: String,
    val connected: Boolean,
    val projects: List<OmiProjectDialogRow>,
    val deliveries: List<OmiPendingDialogRow>,
)

internal data class OmiProjectDialogRow(
    val id: String,
    val title: String,
    val color: String,
    val availability: OmiProjectAvailability,
    val agents: List<OmiAgentDialogRow>,
)

internal data class OmiAgentDialogRow(
    val key: String,
    val title: String,
    val status: String,
    val attention: Boolean,
    val activity: String? = null,
    val activityAuthoritative: Boolean = false,
    val lastMessage: String? = null,
    val lastMessageAuthoritative: Boolean = false,
    val detail: String? = null,
    val actionIcon: String? = null,
    val onAction: (() -> Unit)? = null,
    val leadingIcon: String? = null,
    val leadingColor: Int? = null,
    val onSelect: (() -> Boolean)? = null,
)

internal data class OmiPendingDialogRow(
    val delivery: OmiDeliveryRow,
    val onSelect: (() -> Boolean)? = null,
)

/** One flat host/project/agent surface; it never opens nested host or instance menus. */
internal class OmiProjectsDialog(
    private val context: Context,
    private val panelOpacity: () -> Double,
    private val refreshHosts: () -> List<OmiHostDialogRow>,
    private val onConfigureHerdr: () -> Unit,
    private val onDismiss: () -> Unit,
    private val onWindowReady: (android.view.Window) -> Unit = {},
    private val dismissOnSelection: Boolean = true,
) {
    companion object {
        private const val REFRESH_INTERVAL_MILLIS = 5_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val nerdFont: Typeface by lazy { NerdFont.load(context) }
    private var dialog: AlertDialog? = null
    private var hostContainer: LinearLayout? = null
    private var scrollView: ScrollView? = null
    private var sessionMode = false
    private var hiddenForQuake = false
    private var sessionText: TextView? = null
    private var sessionBack: (() -> Unit)? = null
    private var sessionQuake: (() -> Unit)? = null
    private var sessionActionLabel: String? = null
    private var viewToggleButton: TextView? = null
    private var flatMode = false

    /** Host hook: fired with the requested mode when the chrome toggle is tapped. */
    var onViewModeChanged: ((Boolean) -> Unit)? = null

    /** Flat rows provider; when set together with flat mode, content renders bare rows. */
    var flatRows: (() -> List<OmiAgentDialogRow>)? = null

    /** Chrome-level flat list toggle; the host keeps persistence and content. */
    fun setFlatMode(value: Boolean) {
        flatMode = value
        updateViewToggle()
    }
    private var headingTitle: TextView? = null
    private var headingBack: TextView? = null
    private var pendingSessionScroll: ViewTreeObserver.OnGlobalLayoutListener? = null
    private val rowViews = mutableMapOf<List<String>, View>()
    private val retainedKeys = mutableSetOf<List<String>>()

    private val refreshTask = object : Runnable {
        override fun run() {
            val active = dialog?.takeIf { it.isShowing } ?: return
            if (hiddenForQuake) return
            refresh()
            SettingsDialogSurface.apply(active, panelOpacity())
            active.window?.let(onWindowReady)
            handler.postDelayed(this, REFRESH_INTERVAL_MILLIS)
        }
    }

    fun show() {
        if (dialog?.isShowing == true) {
            refresh()
            return
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(8))
        }
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maximumHeight = scrollHeight()
                val availableHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    maximumHeight
                } else {
                    minOf(maximumHeight, MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(
                    widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST),
                )
            }
        }.apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scrollView = scroll
        hostContainer = body
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val back = glyph(NerdGlyph.LEFT, accentColor(), 20f).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.link_qr_back_sessions)
        }
        val heading = TextView(context).apply {
            setText(R.string.omi_projects_title)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(foregroundColor())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val titleBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
            minimumHeight = dp(48)
            addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        headingTitle = heading
        headingBack = back
        val created = OmarchyDialogBuilder(context, panelOpacity)
            .setCustomTitle(titleBar)
            .setView(content)
            .setNeutralButton(NerdGlyph.SETTINGS, null)
            .setPositiveButton("\uf120", null)
            .setNegativeButton(R.string.action_close, null)
            .create()
        dialog = created
        back.setOnClickListener {
            if (dialog === created && created.isShowing && sessionMode) sessionBack?.invoke()
        }
        created.setOnShowListener {
            SettingsDialogSurface.apply(created, panelOpacity())
            created.getButton(AlertDialog.BUTTON_NEUTRAL).apply {
                typeface = nerdFont
                contentDescription = context.getString(R.string.omi_configure_herdr)
                setOnClickListener {
                    if (dialog === created && created.isShowing && !sessionMode && !hiddenForQuake) {
                        created.dismiss()
                        onConfigureHerdr()
                    }
                }
            }
            created.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                typeface = nerdFont
                contentDescription = context.getString(R.string.omi_open_in_quake)
                setOnClickListener {
                    if (dialog === created && created.isShowing && sessionMode && !hiddenForQuake) sessionQuake?.invoke()
                }
            }
            injectViewToggle(created)
            updateSessionActions()
            created.window?.let(onWindowReady)
            refresh()
            handler.removeCallbacks(refreshTask)
            handler.postDelayed(refreshTask, REFRESH_INTERVAL_MILLIS)
        }
        created.setOnKeyListener { _, key, event ->
            if (sessionMode && (key == android.view.KeyEvent.KEYCODE_BACK || key == android.view.KeyEvent.KEYCODE_ESCAPE)) {
                if (event.action == android.view.KeyEvent.ACTION_UP) sessionBack?.invoke()
                true
            } else false
        }
        created.setOnDismissListener {
            clearPendingSessionScroll()
            hiddenForQuake = false
            sessionMode = false; sessionText = null; sessionBack = null; sessionQuake = null
            sessionActionLabel = null
            headingTitle = null; headingBack = null
            viewToggleButton?.let { (it.parent as? ViewGroup)?.removeView(it) }
            viewToggleButton = null
            handler.removeCallbacks(refreshTask)
            if (dialog === created) dialog = null
            hostContainer = null
            scrollView = null
            rowViews.clear()
            onDismiss()
        }
        created.show()
    }

    fun showReadOnlySession(title: String, text: String, onBack: () -> Unit) {
        showReadOnlySession(title, text, onBack, null)
    }

    fun showReadOnlySession(title: String, text: String, onBack: () -> Unit,
        onOpenInQuake: (() -> Unit)?) {
        showReadOnlySession(title, text, onBack, onOpenInQuake, null, null)
    }

    fun showReadOnlySession(title: String, text: String, onBack: () -> Unit,
        onOpenInQuake: (() -> Unit)?, actionLabel: String? = null,
        onOpenAction: (() -> Unit)? = null) {
        if (hiddenForQuake) return
        val owner = dialog?.takeIf { it.isShowing } ?: return
        owner.setTitle(title)
        headingTitle?.text = title
        headingBack?.visibility = View.VISIBLE
        sessionBack = onBack
        sessionQuake = onOpenAction ?: onOpenInQuake
        sessionActionLabel = actionLabel
        if (sessionMode && sessionText != null) {
            sessionText?.text = text
            updateSessionActions()
            scrollView?.let { scroll -> sessionText?.let { settleSessionScroll(scroll, it) } }
            return
        }
        val target = hostContainer ?: return
        sessionMode = true
        updateSessionActions()
        target.removeAllViews()
        val output = TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(foregroundColor())
            setTextIsSelectable(true)
            setHorizontallyScrolling(true)
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }
        sessionText = output
        target.addView(android.widget.HorizontalScrollView(context).apply {
            addView(output, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scrollView?.let { settleSessionScroll(it, output) }
    }

    private fun clearPendingSessionScroll() {
        pendingSessionScroll?.let { listener ->
            scrollView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(listener)
        }
        pendingSessionScroll = null
    }

    private fun settleSessionScroll(scroll: ScrollView, output: TextView) {
        clearPendingSessionScroll()
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (pendingSessionScroll !== this) return
                clearPendingSessionScroll()
                if (!sessionMode || hiddenForQuake || sessionText !== output || scrollView !== scroll || dialog?.isShowing != true) return
                val maximum = (scroll.getChildAt(0).height - scroll.height + scroll.paddingTop + scroll.paddingBottom).coerceAtLeast(0)
                scroll.scrollTo(scroll.scrollX, maximum)
                android.util.Log.i("OhmOmi", "session_tail=${!scroll.canScrollVertically(1)} scroll_y=${scroll.scrollY} maximum=$maximum")
            }
        }
        pendingSessionScroll = listener
        scroll.viewTreeObserver.addOnGlobalLayoutListener(listener)
        scroll.post {
            if (scroll.isLaidOut && !scroll.isLayoutRequested && !output.isLayoutRequested) listener.onGlobalLayout()
        }
    }

    private fun updateSessionActions() {
        dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.visibility = if (sessionMode || hiddenForQuake) View.GONE else View.VISIBLE
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            visibility = if (sessionMode && !hiddenForQuake) View.VISIBLE else View.GONE
            isEnabled = sessionMode && sessionQuake != null && !hiddenForQuake
            val label = sessionActionLabel
            if (label != null && isEnabled) {
                text = label
                typeface = Typeface.DEFAULT
                contentDescription = label
            } else {
                text = "\uf120"
                typeface = nerdFont
                contentDescription = context.getString(R.string.omi_open_in_quake)
            }
        }
        // The chrome toggle shares the gear's visibility rules.
        viewToggleButton?.visibility = dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.visibility ?: View.GONE
        updateViewToggle()
    }

    /**
     * Icon button in the dialog's own button bar, immediately left of the gear.
     * The button panel layout varies by theme/device (it can be a ScrollView
     * wrapping the real button row), so the neutral gear's parent is the only
     * reliable container: insert at the gear's own index.
     */
    private fun injectViewToggle(created: AlertDialog) {
        if (onViewModeChanged == null) return
        val gear = created.getButton(AlertDialog.BUTTON_NEUTRAL) ?: return
        val parent = gear.parent as? ViewGroup ?: return
        val button = TextView(context).apply {
            text = NerdGlyph.MENU
            typeface = nerdFont
            textSize = 16f
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            isClickable = true
            isFocusable = true
            // Touch feedback doubles as a diagnostic: if no ripple shows on tap,
            // the button bar is swallowing touches instead of the toggle.
            val attrs = intArrayOf(android.R.attr.selectableItemBackgroundBorderless)
            val typed = context.theme.obtainStyledAttributes(attrs)
            foreground = typed.getDrawable(0)
            typed.recycle()
            contentDescription = context.getString(R.string.link_qr_flat_toggle)
            setOnClickListener {
                android.util.Log.i("OhmLinkQr", "view_toggle_clicked flatMode=$flatMode")
                if (dialog === created && created.isShowing && !sessionMode && !hiddenForQuake)
                    onViewModeChanged?.invoke(!flatMode)
            }
        }
        parent.addView(button, parent.indexOfChild(gear))
        viewToggleButton = button
        updateViewToggle()
    }

    private fun updateViewToggle() {
        viewToggleButton?.setTextColor(if (flatMode) accentColor() else mutedColor())
    }

    fun hideForQuake() {
        hiddenForQuake = true
        handler.removeCallbacks(refreshTask)
        clearPendingSessionScroll()
        sessionText?.text = ""
        sessionQuake = null
        sessionBack = null
        updateSessionActions()
        dialog?.hide()
    }

    fun restoreAfterQuake() {
        hiddenForQuake = false
        showProjects()
        dialog?.show()
        handler.removeCallbacks(refreshTask)
        handler.postDelayed(refreshTask, REFRESH_INTERVAL_MILLIS)
    }

    fun showProjects() {
        clearPendingSessionScroll()
        sessionMode = false
        sessionText = null
        sessionBack = null
        sessionQuake = null
        updateSessionActions()
        dialog?.setTitle(R.string.omi_projects_title)
        headingTitle?.setText(R.string.omi_projects_title)
        headingBack?.visibility = View.GONE
        refresh()
    }

    fun refresh() {
        val target = hostContainer ?: return
        if (dialog?.isShowing != true || hiddenForQuake) return
        if (flatMode && flatRows != null) {
            // Keep the provider warm during session views too (same as refreshHosts).
            runCatching { flatRows?.invoke() }
            if (!sessionMode) renderFlatRows(target)
            return
        }
        if (sessionMode) {
            runCatching(refreshHosts)
            return
        }
        val hosts = runCatching(refreshHosts).getOrNull() ?: return
        retainedKeys.clear()
        val children = mutableListOf<View>()
        if (hosts.isEmpty()) {
            children += rowLabel(listOf("empty"), context.getString(R.string.omi_no_hosts), mutedColor())
        } else {
            hosts.forEachIndexed { index, host ->
                val key = listOf("host", host.peerKey)
                if (index > 0) children += rowView(key + "gap") { spacer(6) }
                children += renderHost(host, key)
            }
        }
        reconcileChildren(target, children)
        val removed = rowViews.keys.filter { it !in retainedKeys }
        removed.forEach { key ->
            rowViews.remove(key)?.apply { setOnClickListener(null); isClickable = false }
        }
    }

    fun dismiss() {
        handler.removeCallbacks(refreshTask)
        dialog?.dismiss()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : View> rowView(key: List<String>, create: () -> T): T {
        retainedKeys += key
        return rowViews.getOrPut(key) { create() } as T
    }

    private fun rowLabel(key: List<String>, text: String, color: Int, bold: Boolean = false): TextView =
        rowView(key) { message(text, color, bold) }.apply {
            if (this.text.toString() != text) this.text = text
            if (currentTextColor != color) setTextColor(color)
        }

    private fun reconcileChildren(parent: LinearLayout, children: List<View>) {
        children.forEachIndexed { index, child ->
            if (parent.getChildAt(index) !== child) {
                (child.parent as? ViewGroup)?.removeView(child)
                parent.addView(child, index)
            }
        }
        while (parent.childCount > children.size) parent.removeViewAt(parent.childCount - 1)
    }

    /** Flat mode: bare item rows directly in the dialog, no host/instance wrappers. */
    private fun renderFlatRows(target: LinearLayout) {
        val rows = flatRows?.let { runCatching(it).getOrNull() } ?: return
        retainedKeys.clear()
        val children = rows.map { row -> agentRow(row, listOf("flat", row.key)) }
        reconcileChildren(target, children)
        rowViews.keys.filter { it !in retainedKeys }.forEach { key ->
            rowViews.remove(key)?.apply { setOnClickListener(null); isClickable = false }
        }
    }

    private fun renderHost(host: OmiHostDialogRow, key: List<String>): View {
        val section = rowView(key) { LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = roundedSurface(
                OmarchyUiTheme.color("lighter_background", 0xFF151B23.toInt()),
                OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt()),
                0.42f,
            )
        } }
        val header = rowView(key + "header") { LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        } }
        val icon = rowView(key + "icon") { glyph(NerdGlyph.DESKTOP, accentColor(), 18f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
        } }
        val title = rowView(key + "title") { TextView(context).apply {
            textSize = 15f
            setTextColor(foregroundColor())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        } }
        if (title.text.toString() != host.title) title.text = host.title
        val connection = rowLabel(key + "connection",
            context.getString(if (host.connected) R.string.omi_host_connected else R.string.omi_host_offline),
            if (host.connected) OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt()) else mutedColor(),
        )
        reconcileChildren(header, listOf(icon, title, connection))
        val children = mutableListOf<View>(header)

        if (host.projects.isEmpty()) {
            children += rowLabel(key + "empty", context.getString(R.string.omi_no_projects), mutedColor())
        } else {
            host.projects.forEach { project ->
                val card = projectCard(project, key + listOf("project", project.id))
                if (card.layoutParams == null) card.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(2) }
                children += card
            }
        }

        if (host.deliveries.isNotEmpty()) {
            children += rowLabel(key + "pending", context.getString(R.string.omi_pending_deliveries), accentColor(), bold = true)
            host.deliveries.forEach { row -> children += pendingRow(row) }
        }
        reconcileChildren(section, children)
        return section
    }

    private fun projectCard(project: OmiProjectDialogRow, key: List<String>): View {
        val border = parseInstanceColor(project.color)
        val card = rowView(key) { LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = roundedSurface(
                OmarchyUiTheme.color("background", 0xFF0B0F14.toInt()), border, 0.72f,
            )
        } }
        val header = rowView(key + "header") { LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        } }
        val icon = rowView(key + "icon") { glyph(NerdGlyph.BOX, border, 17f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(22))
        } }
        val title = rowView(key + "title") { TextView(context).apply {
            textSize = 14f
            setTextColor(foregroundColor())
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        } }
        if (title.text.toString() != project.title) title.text = project.title
        val availability = rowLabel(key + "availability", projectAvailabilityLabel(project.availability), stateColor(project.availability))
        reconcileChildren(header, listOf(icon, title, availability))
        val children = mutableListOf<View>(header)

        if (project.agents.isEmpty()) {
            children += rowLabel(key + "empty", context.getString(R.string.omi_no_agents), mutedColor())
        } else {
            project.agents.forEach { agent -> children += agentRow(agent, key + listOf("agent", agent.key)) }
        }
        reconcileChildren(card, children)
        return card
    }

    private fun agentRow(agent: OmiAgentDialogRow, key: List<String>): View {
        val icon = agent.leadingIcon ?: when (OmiProjectsDialogPolicy.agentIcon(agent.status, agent.attention)) {
            OmiAgentIcon.ATTENTION -> NerdGlyph.BELL
            OmiAgentIcon.WORKING -> NerdGlyph.RESTART
            OmiAgentIcon.DONE -> NerdGlyph.CHECK
            OmiAgentIcon.IDLE -> NerdGlyph.SQUARE
            OmiAgentIcon.UNKNOWN -> NerdGlyph.DESKTOP
        }
        val row = rowView(key) { LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(dp(4), dp(4), dp(4), dp(4))
            minimumHeight = dp(48)
            isFocusable = true
        } }
        row.isClickable = agent.onSelect != null
        row.isEnabled = agent.onSelect != null
        row.contentDescription = context.getString(R.string.omi_agent_accessibility, agent.title, agentStateLabel(agent.status))
        row.setOnClickListener(null)
        agent.onSelect?.let { action -> installSelectionClick(row, action) }
        val statusIcon = rowView(key + "icon") { glyph(icon, mutedColor(), 15f).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(24))
        } }
        if (statusIcon.text.toString() != icon) statusIcon.text = icon
        statusIcon.setTextColor(agent.leadingColor ?: if (agent.attention) accentColor() else mutedColor())
        val details = rowView(key + "details") { LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        } }
        val labels = mutableListOf<View>(
            rowLabel(key + "title", agent.title, foregroundColor(), bold = true),
            rowLabel(key + "status", agentStateLabel(agent.status), stateColorForAgent(agent.status, agent.attention)),
        )
        val activity = OmiProjectsDialogPolicy.authoritativeText(agent.activity, agent.activityAuthoritative)
        val lastMessage = OmiProjectsDialogPolicy.authoritativeText(agent.lastMessage, agent.lastMessageAuthoritative)
        if (activity != null) labels += rowLabel(key + "activity",
            context.getString(R.string.omi_activity_line, activity),
            mutedColor(),
        )
        if (lastMessage != null) labels += rowLabel(key + "lastMessage",
            context.getString(R.string.omi_last_message_line, lastMessage),
            mutedColor(),
        )
        if (agent.detail != null) labels += rowLabel(key + "detail", agent.detail, mutedColor())
        reconcileChildren(details, labels)
        val trailing = mutableListOf<View>(statusIcon, details)
        if (agent.actionIcon != null) {
            val action = rowView(key + "action") { glyph(agent.actionIcon, accentColor(), 17f).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
                contentDescription = agent.title
            } }
            action.setOnClickListener(null)
            agent.onAction?.let { callback ->
                val owner = dialog
                action.setOnClickListener {
                    if (owner != null && dialog === owner && owner.isShowing && !sessionMode && !hiddenForQuake) callback()
                }
            }
            trailing += action
        }
        reconcileChildren(row, trailing)
        row.alpha = if (agent.onSelect == null) 0.78f else 1f
        return row
    }

    private fun pendingRow(row: OmiPendingDialogRow): View {
        val status = deliveryStatusLabel(row.delivery.status)
        val result = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(5), dp(4), dp(5))
            isFocusable = true
            isClickable = row.onSelect != null
            isEnabled = row.onSelect != null
            contentDescription = context.getString(R.string.omi_pending_accessibility, row.delivery.id, status)
            row.onSelect?.let { action -> installSelectionClick(this, action) }
        }
        result.addView(glyph(NerdGlyph.RESTART, mutedColor(), 14f), LinearLayout.LayoutParams(dp(26), dp(24)))
        result.addView(message(
            context.getString(R.string.omi_pending_delivery_line, row.delivery.id.take(8), status),
            foregroundColor(),
        ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        result.alpha = if (row.onSelect == null) 0.72f else 1f
        return result
    }

    private fun installSelectionClick(view: View, action: () -> Boolean) {
        val owner = dialog ?: return
        view.setOnClickListener {
            if (dialog !== owner || !owner.isShowing || sessionMode) return@setOnClickListener
            if (action()) {
                if (dismissOnSelection) owner.dismiss()
            } else refresh()
        }
    }

    private fun actionRow(icon: String, title: String, description: String, action: () -> Unit, accent: Int): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(6))
            isClickable = true
            isFocusable = true
            background = roundedSurface(
                OmarchyUiTheme.color("lighter_background", 0xFF151B23.toInt()), accent, 0.55f,
            )
            setOnClickListener { action() }
            addView(glyph(icon, accent, 19f), LinearLayout.LayoutParams(dp(32), dp(32)))
            val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            labels.addView(message(title, foregroundColor(), bold = true))
            labels.addView(message(description, mutedColor()))
            addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

    private fun projectAvailabilityLabel(availability: OmiProjectAvailability): String = context.getString(
        when (availability) {
            OmiProjectAvailability.CURRENT -> R.string.omi_project_current
            OmiProjectAvailability.STALE -> R.string.omi_project_stale
            OmiProjectAvailability.OFFLINE -> R.string.omi_project_offline
        },
    )

    private fun agentStateLabel(status: String): String = context.getString(when (status) {
        "working" -> R.string.omi_agent_working
        "blocked" -> R.string.omi_agent_blocked
        "done" -> R.string.omi_agent_done
        "idle" -> R.string.omi_agent_idle
        else -> R.string.omi_agent_unknown
    })

    private fun deliveryStatusLabel(status: String): String = context.getString(when (status) {
        "draft" -> R.string.omi_delivery_draft
        "queued" -> R.string.omi_delivery_queued
        "claimed" -> R.string.omi_delivery_claimed
        "ambiguous" -> R.string.omi_delivery_ambiguous
        else -> R.string.omi_delivery_unconfirmed
    })

    private fun stateColor(availability: OmiProjectAvailability): Int = when (availability) {
        OmiProjectAvailability.CURRENT -> accentColor()
        OmiProjectAvailability.STALE, OmiProjectAvailability.OFFLINE -> mutedColor()
    }

    private fun stateColorForAgent(status: String, attention: Boolean): Int = when {
        attention -> accentColor()
        status == "working" -> accentColor()
        status == "done" -> foregroundColor()
        else -> mutedColor()
    }

    private fun message(text: String, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = if (bold) 12f else 11f
        if (bold) setTypeface(null, Typeface.BOLD)
        includeFontPadding = false
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(2), dp(1), dp(2), dp(1))
    }

    private fun glyph(value: String, color: Int, size: Float): TextView = TextView(context).apply {
        text = value
        typeface = nerdFont
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun roundedSurface(fill: Int, border: Int, borderAlpha: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = OmarchyThemeShapeState.surfaceRadiusPx(dp(14).toFloat(), context.resources.displayMetrics.density)
        val alpha = (borderAlpha.coerceIn(0f, 1f) * 255).toInt()
        setStroke(dp(1).coerceAtLeast(1), (border and 0x00FFFFFF) or (alpha shl 24))
    }

    private fun parseInstanceColor(color: String): Int = runCatching { Color.parseColor(color) }
        .getOrDefault(accentColor())

    private fun foregroundColor() = OmarchyUiTheme.color("foreground", 0xFFE8F1F8.toInt())
    private fun mutedColor() = OmarchyUiTheme.color("muted", 0xFF9FB3C8.toInt())
    private fun accentColor() = OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt())

    private fun spacer(heightDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp))
    }

    private fun scrollHeight(): Int =
        (SettingsDialogSurface.spec(context, panelOpacity()).maxContentHeightPx - dp(76)).coerceAtLeast(dp(160))

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
