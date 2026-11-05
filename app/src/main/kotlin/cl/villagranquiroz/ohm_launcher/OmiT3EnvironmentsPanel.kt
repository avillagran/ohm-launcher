package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * In-place Omarchy-style manager for the t3 environment list: list, add (QR
 * scan with an embedded camera preview), edit and delete. No new window at any
 * step; content swaps inside this dialog. Data and sync run through the host.
 */
internal class OmiT3EnvironmentsPanel(
    private val activity: Activity,
    private val panelOpacity: () -> Double,
    private val sync: T3EnvSync,
) {
    interface T3EnvSync {
        fun environments(): List<LinkQrT3Environment>
        fun syncState(): SyncState
        fun onSyncNow()
        /** Token-less fields mean "keep current"; used by the edit form. */
        fun onSave(id: String, name: String, baseUrl: String, token: String)
        fun onDelete(id: String)
        fun onScanned(payload: String)
        fun onOpenThreads(environment: LinkQrT3Environment)
    }

    enum class SyncState { SYNCING, SYNCED, OFFLINE }

    private enum class Mode { LIST, EDIT, CAMERA }
    private data class Editing(val id: String, val name: String, val baseUrl: String, val hasToken: Boolean)

    private var dialog: AlertDialog? = null
    private var container: LinearLayout? = null
    private var mode = Mode.LIST
    private var editing: Editing? = null
    private var scanner: LinkQrLiveScannerView? = null
    var onDismissed: (() -> Unit)? = null

    private val nerdFont: Typeface by lazy { NerdFont.load(activity) }

    fun show() {
        if (dialog?.isShowing == true) {
            render()
            return
        }
        mode = Mode.LIST
        editing = null
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(8))
        }
        container = content
        val scroll = ScrollView(activity).apply { addView(content) }
        dialog = OmarchyDialogBuilder(activity, panelOpacity)
            .setTitle(R.string.link_qr_t3_envs_title)
            .setView(scroll)
            .setNegativeButton(R.string.link_qr_t3_env_cancel) { _, _ -> dismiss() }
            .create().also { created ->
                created.setOnDismissListener {
                    stopScanner()
                    if (dialog === created) dialog = null
                    container = null
                    onDismissed?.invoke()
                }
                created.show()
            }
        render()
    }

    fun dismiss() = dialog?.dismiss()

    fun isShowing(): Boolean = dialog?.isShowing == true

    /** Host forwards the camera permission result here. */
    fun onCameraPermissionResult(granted: Boolean) {
        if (granted) scanner?.start() else backToList()
    }

    fun refresh() = render()

    private fun render() {
        val target = container ?: return
        if (dialog?.isShowing != true) return
        // Only the list is refreshable. Rebuilding under the edit form would
        // wipe typed input, and under the camera it would kill the preview.
        if (mode != Mode.LIST) return
        renderList(target)
    }

    private fun renderList(target: LinearLayout) {
        stopScanner()
        target.removeAllViews()
        target.addView(label(syncLabel(), mutedColor()))
        sync.environments().forEach { environment ->
            target.addView(environmentRow(environment))
        }
        if (sync.environments().isEmpty()) target.addView(label(
            activity.getString(R.string.link_qr_t3_envs_empty), mutedColor()))
        target.addView(actionRow(NerdGlyph.CAMERA, activity.getString(R.string.link_qr_t3_envs_add)) {
            openCamera(target)
        })
    }

    private fun environmentRow(environment: LinkQrT3Environment): View {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(4), dp(4))
            minimumHeight = dp(48)
            background = surface(accentColor(), 0.35f)
            isClickable = true
            isFocusable = true
            setOnClickListener { sync.onOpenThreads(environment) }
        }
        val labels = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(label(environment.name, foregroundColor()))
        labels.addView(label(environment.base.base, mutedColor()))
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(iconButton(NerdGlyph.EDIT, activity.getString(R.string.link_qr_t3_env_edit)) {
            editing = Editing(environment.id, environment.name, environment.base.base, hasToken = true)
            mode = Mode.EDIT
            container?.let(::renderEdit)
        })
        row.addView(iconButton(NerdGlyph.TRASH, activity.getString(R.string.link_qr_t3_env_delete)) {
            sync.onDelete(environment.id)
            mode = Mode.LIST
            render()
        })
        return row
    }

    private fun renderEdit(target: LinearLayout) {
        val current = editing
        target.removeAllViews()
        if (current == null) {
            mode = Mode.LIST
            renderList(target)
            return
        }
        val nameInput = EditText(activity).apply {
            setText(current.name)
            hint = activity.getString(R.string.link_qr_t3_env_name_hint)
        }
        val urlInput = EditText(activity).apply {
            setText(current.baseUrl)
            hint = activity.getString(R.string.link_qr_t3_env_url_hint)
        }
        val tokenInput = EditText(activity).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = activity.getString(R.string.link_qr_t3_env_token_hint)
        }
        target.addView(nameInput)
        target.addView(urlInput)
        target.addView(tokenInput)
        target.addView(actionRow(NerdGlyph.CHECK, activity.getString(R.string.link_qr_t3_env_save)) {
            sync.onSave(current.id, nameInput.text.toString().trim(),
                urlInput.text.toString().trim(), tokenInput.text.toString().trim())
            mode = Mode.LIST
            editing = null
            container?.let(::renderList)
        })
        target.addView(actionRow(NerdGlyph.LEFT, activity.getString(R.string.link_qr_t3_env_cancel)) {
            editing = null
            mode = Mode.LIST
            container?.let(::renderList)
        })
    }

    private fun openCamera(target: LinearLayout) {
        mode = Mode.CAMERA
        target.removeAllViews()
        target.addView(label(activity.getString(R.string.link_qr_t3_envs_scan_hint), mutedColor()))
        val view = LinkQrLiveScannerView(activity,
            accepts = { value -> value.startsWith("{") && "\"ohm.t3env.v1\"" in value },
            onResult = { payload ->
                stopScanner()
                mode = Mode.LIST
                sync.onScanned(payload)
                render()
            }).apply {
            onInvalid = { android.widget.Toast.makeText(activity, R.string.link_qr_t3_env_invalid,
                android.widget.Toast.LENGTH_SHORT).show() }
            onCameraFailed = {
                android.widget.Toast.makeText(activity, R.string.camera_unavailable,
                    android.widget.Toast.LENGTH_LONG).show()
                backToList()
            }
        }
        scanner = view
        target.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)))
        target.addView(actionRow(NerdGlyph.LEFT, activity.getString(R.string.link_qr_t3_env_cancel)) { backToList() })
        if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            view.start()
        } else {
            activity.requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION)
        }
    }

    private fun backToList() {
        stopScanner()
        mode = Mode.LIST
        render()
    }

    private fun stopScanner() {
        scanner?.stop()
        scanner = null
    }

    private fun syncLabel(): String = activity.getString(when (sync.syncState()) {
        SyncState.SYNCING -> R.string.link_qr_t3_envs_syncing
        SyncState.SYNCED -> R.string.link_qr_t3_envs_synced
        SyncState.OFFLINE -> R.string.link_qr_t3_envs_offline
    })

    private fun actionRow(icon: String, title: String, action: () -> Unit): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minimumHeight = dp(48)
            isClickable = true
            isFocusable = true
            background = surface(accentColor(), 0.55f)
            setOnClickListener { action() }
            addView(glyph(icon, accentColor(), 18f), LinearLayout.LayoutParams(dp(34), dp(34)))
            addView(label(title, foregroundColor()))
        }

    private fun iconButton(icon: String, description: String, action: () -> Unit): View =
        TextView(activity).apply {
            text = icon
            typeface = nerdFont
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(accentColor())
            contentDescription = description
            setOnClickListener { action() }
        }

    private fun label(text: String, color: Int): TextView = TextView(activity).apply {
        this.text = text
        setTextColor(color)
        textSize = 12f
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(2), dp(2), dp(2), dp(2))
    }

    private fun glyph(value: String, color: Int, size: Float): TextView = TextView(activity).apply {
        text = value
        typeface = nerdFont
        textSize = size
        gravity = Gravity.CENTER
        setTextColor(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun surface(border: Int, borderAlpha: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(OmarchyUiTheme.color("lighter_background", 0xFF151B23.toInt()))
        cornerRadius = OmarchyThemeShapeState.surfaceRadiusPx(dp(14).toFloat(),
            activity.resources.displayMetrics.density)
        val alpha = (borderAlpha.coerceIn(0f, 1f) * 255).toInt()
        setStroke(dp(1).coerceAtLeast(1), (border and 0x00FFFFFF) or (alpha shl 24))
    }

    private fun foregroundColor() = OmarchyUiTheme.color("foreground", 0xFFE8F1F8.toInt())
    private fun mutedColor() = OmarchyUiTheme.color("muted", 0xFF9FB3C8.toInt())
    private fun accentColor() = OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt())
    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()

    private companion object {
        const val CAMERA_PERMISSION = 43
    }
}
