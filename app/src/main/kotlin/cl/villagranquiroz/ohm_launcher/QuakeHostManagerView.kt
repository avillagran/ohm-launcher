package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Explicit connection choices. Link read catalogs never auto-select SSH or a local runtime. */
class QuakeHostManagerView(
    context: Context,
    private val policy: DistributionPolicy,
    private val store: QuakeHostStore,
    onLink: () -> Unit,
    onDrafts: () -> Unit,
    private val onOpenTarget: (QuakeSessionTarget) -> Unit,
) : ScrollView(context) {
    private val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(12)) }
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val feedback = label(R.string.quake_host_invalid).apply { visibility = View.GONE }
    private val nameInput = field(R.string.quake_host_name, "quake-host-name")
    private val hostInput = field(R.string.quake_host_address, "quake-host-address")
    private val userInput = field(R.string.quake_host_user, "quake-host-user")
    private val portInput = field(R.string.quake_host_port, "quake-host-port").apply { inputType = InputType.TYPE_CLASS_NUMBER; setText("22") }
    private val remoteHerdr = CheckBox(context).apply {
        setText(R.string.quake_host_herdr); setTextColor(foreground()); isChecked = false
    }

    init {
        addView(content)
        setBackgroundColor(OmarchyUiTheme.color("background", 0xFF090D12.toInt()))
        content.addView(label(R.string.quake_hosts_title).apply { textSize = 18f; setTypeface(typeface, Typeface.BOLD) })
        content.addView(label(R.string.quake_hosts_description))
        content.addView(action(R.string.quake_link_connect, "quake-link", onLink))
        content.addView(action(R.string.quake_edit_drafts, "quake-drafts", onDrafts))
        if (policy.allowLocalHerdrRuntime) content.addView(action(R.string.quake_local_herdr, "quake-local-herdr") {
            onOpenTarget(QuakeSessionTarget.LocalHerdr)
        })
        if (policy.allowDirectHostTerminal) {
            content.addView(label(R.string.quake_direct_description))
            content.addView(rows)
            for (input in listOf(nameInput, hostInput, userInput, portInput)) content.addView(input)
            content.addView(remoteHerdr)
            content.addView(action(R.string.quake_save_host, "quake-save-host", ::save))
            reload()
        } else content.addView(label(R.string.quake_play_boundary))
        content.addView(feedback)
    }

    private fun save() {
        if (!policy.allowDirectHostTerminal) return
        try {
            val port = portInput.text.toString()
            require(Regex("[0-9]{1,5}").matches(port))
            store.save(nameInput.text.toString(), QuakeSshHost(hostInput.text.toString(), userInput.text.toString(),
                port.toInt(), if (remoteHerdr.isChecked) QuakeSshMode.HERDR else QuakeSshMode.SHELL))
            feedback.visibility = View.GONE
            reload()
        } catch (_: IllegalArgumentException) { showFeedback(R.string.quake_host_invalid) }
        catch (_: Exception) { showFeedback(R.string.quake_host_store_failed) }
    }

    private fun reload() {
        rows.removeAllViews()
        val saved = try { store.list() } catch (_: Exception) { showFeedback(R.string.quake_host_store_failed); return }
        for (row in saved) {
            rows.addView(Button(context).apply {
                text = row.name + "\n" + context.getString(R.string.quake_host_endpoint, row.endpoint.user,
                    row.endpoint.host, row.endpoint.port, context.getString(if (row.endpoint.mode == QuakeSshMode.HERDR)
                        R.string.quake_host_herdr_mode else R.string.quake_host_shell_mode))
                tag = "quake-host-${row.id}"
                styleButton(this)
                setOnClickListener {
                    if (!policy.allowDirectHostTerminal) return@setOnClickListener
                    try {
                        check(store.list().singleOrNull { it.id == row.id } == row)
                        onOpenTarget(QuakeSessionTarget.Ssh(row.endpoint))
                    } catch (_: Exception) { showFeedback(R.string.quake_host_store_failed) }
                }
            })
            rows.addView(action(R.string.quake_host_delete, "quake-delete-${row.id}") {
                try { store.delete(row.id); reload() }
                catch (_: Exception) { showFeedback(R.string.quake_host_store_failed) }
            })
        }
    }

    private fun showFeedback(resource: Int) { feedback.setText(resource); feedback.visibility = View.VISIBLE }
    private fun foreground() = OmarchyUiTheme.color("foreground", 0xFFE8F1F8.toInt())
    private fun label(resource: Int) = TextView(context).apply {
        setText(resource); setTextColor(foreground()); textSize = 13f; setPadding(0, dp(4), 0, dp(6))
    }
    private fun field(resource: Int, key: String) = EditText(context).apply {
        tag = key; setHint(resource); setSingleLine(true); setTextColor(foreground()); textSize = 14f
        setHintTextColor(OmarchyUiTheme.color("muted", 0xFF9FB3C8.toInt()))
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    private fun action(resource: Int, key: String, click: () -> Unit) = Button(context).apply {
        setText(resource); tag = key; styleButton(this); setOnClickListener { click() }
    }
    private fun styleButton(button: Button) {
        button.isAllCaps = false
        button.setTextColor(OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt()))
        button.textSize = 13f
        button.minHeight = dp(40)
        button.background = GradientDrawable().apply {
            setColor(OmarchyUiTheme.color("lighter_background", 0xFF151D26.toInt()))
            cornerRadius = OmarchyThemeShapeState.surfaceRadiusPx(dp(8).toFloat(), resources.displayMetrics.density)
        }
        button.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4); bottomMargin = dp(4)
        }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
