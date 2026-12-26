package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import kotlin.math.min

/**
 * The launcher menu card for the pairing steps. Same surface, header and rows as
 * [OmarchyMenuOverlay], plus wrapped text, a large code, toggles and an embedded view.
 */
internal class LinkQrMenuPanel(context: Context) : FrameLayout(context) {
    /** Header arrow. */
    var onBack: () -> Unit = {}
    /** Tap outside the card; null while a step would be lost by an accidental tap. */
    var onOutsideTap: (() -> Unit)? = null

    private val colors = OmarchyMenuStyle.themeColors()
    private val style = OmarchyMenuStyle(context, colors)
    private val nerdFont = NerdFont.load(context)
    private val title = TextView(context)
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val card = object : LinearLayout(context) {
        override fun onMeasure(width: Int, height: Int) {
            val available = MeasureSpec.getSize(height)
            super.onMeasure(width, MeasureSpec.makeMeasureSpec((available * MAX_HEIGHT).toInt(), MeasureSpec.AT_MOST))
        }
    }

    init {
        setBackgroundColor(colors.scrim)
        setOnClickListener { onOutsideTap?.invoke() }
        card.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            background = style.panelBackground()
            elevation = dp(20).toFloat()
            isClickable = true
        }
        val back = TextView(context).apply {
            text = NerdGlyph.LEFT
            textSize = 24f
            typeface = nerdFont
            gravity = Gravity.CENTER
            setTextColor(colors.foreground)
            contentDescription = context.getString(R.string.menu_back)
            tag = "link-back"
            setOnClickListener { onBack() }
        }
        title.apply {
            textSize = 17f
            typeface = nerdFont
            gravity = Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(OmarchyMenuStyle.withAlpha(colors.foreground, 0x94))
            ViewCompat.setAccessibilityHeading(this, true)
        }
        card.addView(LinearLayout(context).apply {
            addView(back, LinearLayout.LayoutParams(dp(44), MATCH))
            addView(title, LinearLayout.LayoutParams(0, MATCH, 1f))
        }, LinearLayout.LayoutParams(MATCH, dp(44)))
        card.addView(ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(rows)
        }, LinearLayout.LayoutParams(MATCH, WRAP))
        addView(card, LayoutParams(MATCH, WRAP, Gravity.CENTER))
        clear()
    }

    /** Empties and hides the panel. */
    fun clear() {
        rows.removeAllViews()
        visibility = GONE
    }

    fun begin(text: String) {
        rows.removeAllViews()
        title.text = "$text…"
        visibility = VISIBLE
    }

    fun note(text: String, prominent: Boolean = false) = rows.addView(TextView(context).apply {
        this.text = text
        textSize = if (prominent) 15f else 12f
        typeface = Typeface.MONOSPACE
        setTextColor(if (prominent) colors.foreground else OmarchyUiTheme.readableMuted(colors.background, colors.foreground))
        setPadding(dp(12), dp(6), dp(12), dp(6))
    })

    fun code(text: String) = rows.addView(TextView(context).apply {
        this.text = text
        textSize = 30f
        typeface = Typeface.MONOSPACE
        gravity = Gravity.CENTER
        setTextColor(colors.selectedText)
        setPadding(0, dp(12), 0, dp(12))
    })

    fun embed(view: View, heightDp: Int) =
        rows.addView(view, LinearLayout.LayoutParams(MATCH, dp(heightDp)).apply { topMargin = dp(8) })

    fun row(icon: String, label: String, action: () -> Unit): View = menuRow(icon, label).also { row ->
        row.setOnClickListener { action() }
    }

    /** Starts off; returns a reader of the current state. */
    fun toggle(label: String): () -> Boolean {
        var on = false
        val row = menuRow(NerdGlyph.SQUARE_EMPTY, label)
        fun announce() = ViewCompat.setStateDescription(row,
            context.getString(if (on) R.string.link_qr_on else R.string.link_qr_off))
        announce()
        row.setOnClickListener {
            on = !on
            (row.getChildAt(0) as TextView).text = if (on) NerdGlyph.CHECK_SQUARE else NerdGlyph.SQUARE_EMPTY
            announce()
        }
        return { on }
    }

    private fun menuRow(icon: String, label: String) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(50)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        background = style.rowBackground()
        isClickable = true
        isFocusable = true
        contentDescription = label
        addView(TextView(context).apply {
            text = icon
            textSize = 20f
            typeface = nerdFont
            gravity = Gravity.CENTER
            setTextColor(style.rowTextColors())
            isDuplicateParentStateEnabled = true
        }, LinearLayout.LayoutParams(dp(30), WRAP))
        addView(TextView(context).apply {
            text = label
            textSize = 15f
            typeface = Typeface.MONOSPACE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(style.rowTextColors())
            isDuplicateParentStateEnabled = true
        }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(12) })
        rows.addView(this, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        card.layoutParams.width = min(dp(420), (width - dp(32)).coerceAtLeast(dp(280)))
        super.onMeasure(widthSpec, heightSpec)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val MAX_HEIGHT = 0.8f
    }
}
