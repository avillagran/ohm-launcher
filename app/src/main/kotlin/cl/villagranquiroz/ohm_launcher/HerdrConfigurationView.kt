package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Local-only editor for Herdr display drafts; no Link, transport, or runtime instance operations. */
class HerdrConfigurationView(context: Context, private val store: HerdrConfigurationDraftStore) : LinearLayout(context) {
    private val textColorMain = OmarchyUiTheme.color("foreground", 0xFFE8F1F8.toInt())
    private val muted = OmarchyUiTheme.color("muted", 0xFF9FB3C8.toInt())
    private val accent = OmarchyUiTheme.color("accent", 0xFF66E0FF.toInt())
    private val backgroundColor = OmarchyUiTheme.color("background", 0xFF090D12.toInt())
    private val surface = OmarchyUiTheme.color("lighter_background", 0xFF151D26.toInt())
    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private val form = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(10)); background = panel(); visibility = GONE }
    private val nameInput = field(R.string.herdr_config_name_hint)
    private val colorInput = field(R.string.herdr_config_color_hint)
    private val feedback = TextView(context).apply { setTextColor(muted); textSize = 13f; visibility = GONE }
    private var selectedId: String? = null
    private var editingId: String? = null

    init {
        orientation = VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        setBackgroundColor(backgroundColor)
        addView(label(R.string.herdr_config_title, 20f, textColorMain, true), wrap())
        addView(label(R.string.herdr_config_description, 13f, muted), margins(top = 4, bottom = 8))
        addView(label(R.string.herdr_config_local_unsynced, 13f, accent, true).apply { setPadding(dp(10), dp(8), dp(10), dp(8)); background = panel() }, margins(bottom = 10))
        val actions = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        actions.addView(action(R.string.herdr_config_add) { beginAdd() }, weighted())
        actions.addView(action(R.string.herdr_config_edit) { beginEdit() }, weighted())
        actions.addView(action(R.string.herdr_config_delete) { deleteSelected() }, weighted())
        addView(actions, margins(bottom = 6))
        val list = ScrollView(context).apply { addView(rows, android.widget.FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        form.addView(label(R.string.herdr_config_name, 12f, muted, true), wrap())
        form.addView(nameInput, margins(top = 3, bottom = 7))
        form.addView(label(R.string.herdr_config_color, 12f, muted, true), wrap())
        form.addView(colorInput, margins(top = 3, bottom = 7))
        val formActions = LinearLayout(context).apply { orientation = HORIZONTAL }
        formActions.addView(action(R.string.herdr_config_save) { save() }, weighted())
        formActions.addView(action(R.string.herdr_config_cancel) { cancelEdit() }, weighted())
        form.addView(formActions, wrap())
        addView(form, margins(top = 8))
        addView(feedback, margins(top = 4))
        reload()
    }

    private fun beginAdd() { editingId = null; nameInput.setText(""); colorInput.setText(""); feedback.visibility = GONE; form.visibility = VISIBLE; nameInput.requestFocus() }
    private fun beginEdit() {
        val id = selectedId ?: return showFeedback(R.string.herdr_config_select_first)
        val draft = store.listDrafts().firstOrNull { it.draftId == id } ?: run { selectedId = null; reload(); return showFeedback(R.string.herdr_config_select_first) }
        editingId = draft.draftId; nameInput.setText(draft.name); colorInput.setText(draft.color); feedback.visibility = GONE; form.visibility = VISIBLE; nameInput.requestFocus()
    }
    private fun save() {
        try {
            store.saveDraft(editingId, nameInput.text.toString(), colorInput.text.toString())
            editingId = null; form.visibility = GONE; reload(); showFeedback(R.string.herdr_config_saved)
        } catch (_: IllegalArgumentException) { showFeedback(R.string.herdr_config_validation_error) }
        catch (_: IllegalStateException) { showFeedback(R.string.herdr_config_validation_error) }
        catch (_: java.io.IOException) { showFeedback(R.string.herdr_config_validation_error) }
    }
    private fun cancelEdit() { editingId = null; form.visibility = GONE; feedback.visibility = GONE }
    private fun deleteSelected() {
        val id = selectedId ?: return showFeedback(R.string.herdr_config_select_first)
        try { store.deleteDraft(id); selectedId = null; form.visibility = GONE; reload(); showFeedback(R.string.herdr_config_deleted) }
        catch (_: IllegalArgumentException) { selectedId = null; reload(); showFeedback(R.string.herdr_config_select_first) }
    }
    private fun reload() {
        rows.removeAllViews()
        val drafts = try { store.listDrafts() } catch (_: Exception) {
            showFeedback(R.string.herdr_config_validation_error)
            return
        }
        if (drafts.isEmpty()) rows.addView(label(R.string.herdr_config_empty, 13f, muted).apply { setPadding(dp(10), dp(12), dp(10), dp(12)) }, wrap())
        drafts.forEach { draft ->
            val item = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(11), dp(8), dp(11), dp(8)); background = panel(if (draft.draftId == selectedId) accent else muted) }
            item.addView(Button(context).apply {
                text = draft.name; gravity = Gravity.START or Gravity.CENTER_VERTICAL; setTextColor(textColorMain); textSize = 15f; isAllCaps = false; minHeight = dp(36); setPadding(dp(4), 0, dp(4), 0); background = transparentButton()
                setOnClickListener { selectedId = draft.draftId; reload() }
            }, wrap())
            val details = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            details.addView(View(context).apply { setBackground(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(runCatching { Color.parseColor(draft.color) }.getOrDefault(accent)) }) }, LayoutParams(dp(12), dp(12)))
            details.addView(TextView(context).apply { text = draft.color; setTextColor(muted); textSize = 12f; setPadding(dp(6), 0, 0, 0) }, wrap())
            details.addView(TextView(context).apply { setText(R.string.herdr_config_local_unsynced); setTextColor(accent); textSize = 11f; setPadding(dp(10), 0, 0, 0) }, wrap())
            item.addView(details, margins(top = 2)); rows.addView(item, margins(bottom = 6))
        }
    }
    private fun showFeedback(resource: Int) { feedback.setText(resource); feedback.visibility = VISIBLE }
    private fun field(hint: Int) = EditText(context).apply {
        setSingleLine(true); setHint(hint); setTextColor(textColorMain); setHintTextColor(muted); textSize = 15f
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setPadding(dp(10), dp(7), dp(10), dp(7)); background = panel(muted)
    }
    private fun action(title: Int, click: () -> Unit) = Button(context).apply {
        setText(title); isAllCaps = false; textSize = 13f; setTextColor(accent); minHeight = dp(40); setPadding(dp(5), dp(4), dp(5), dp(4)); background = panel(accent); setOnClickListener { click() }
    }
    private fun label(resource: Int, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply { setText(resource); textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD) }
    private fun panel(stroke: Int = 0xFF33404D.toInt()) = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; cornerRadius = OmarchyThemeShapeState.surfaceRadiusPx(dp(9).toFloat(), resources.displayMetrics.density); setColor(surface); setStroke(dp(1), stroke) }
    private fun transparentButton() = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE; setColor(Color.TRANSPARENT) }
    private fun wrap() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    private fun weighted() = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
    private fun margins(top: Int = 0, bottom: Int = 0) = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
