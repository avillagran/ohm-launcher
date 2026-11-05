package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnLayout

/** Native Quake renderer for one explicit remote target, never a local PTY or input channel. */
internal class QuakeHerdrSessionView(context: Context) : LinearLayout(context) {
    private val heading = TextView(context)
    private val source = TextView(context)
    private val output = TextView(context)
    private val scroll = ScrollView(context)
    private var renderGeneration = 0L
    private var firstSnapshot = true
    var onClose: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(OmarchyUiTheme.color("background", 0xff1a1b26.toInt()))
        val foreground = OmarchyUiTheme.color("foreground", 0xffc0caf5.toInt())
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(OmarchyUiTheme.color("dark_background", 0xff16161e.toInt()))
            setPadding(dp(10), dp(5), dp(6), dp(5))
        }
        val labels = LinearLayout(context).apply { orientation = VERTICAL }
        heading.apply { textSize = 14f; setTextColor(foreground); maxLines = 2 }
        source.apply { textSize = 11f; setTextColor(foreground); maxLines = 2 }
        labels.addView(heading)
        labels.addView(source)
        header.addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(TextView(context).apply {
            setText(R.string.omi_quake_read_only)
            textSize = 11f
            setTextColor(foreground)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        output.apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(foreground)
            setTextIsSelectable(true)
            setHorizontallyScrolling(true)
            setPadding(dp(10), dp(8), dp(10), dp(12))
        }
        scroll.isFillViewport = true
        scroll.addView(HorizontalScrollView(context).apply {
            addView(output, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        })
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun submitPreview(sourceName: String, preview: LinkQrHerdrPreview) {
        heading.text = preview.title
        source.text = sourceName
        val text = preview.text.ifEmpty { context.getString(R.string.link_qr_session_empty) } +
            if (preview.truncated) "\n\n" + context.getString(R.string.link_qr_session_truncated) else ""
        firstSnapshot = false
        val generation = ++renderGeneration
        output.text = text
        output.doOnLayout {
            scroll.post {
                if (renderGeneration == generation) {
                    val maximum = maximumScroll()
                    scroll.scrollTo(scroll.scrollX, maximum)
                    android.util.Log.i("OhmOmi", "quake_tail=${!scroll.canScrollVertically(1)} scroll_y=${scroll.scrollY} maximum=$maximum")
                }
            }
        }
    }

    fun showUnavailable(sourceName: String, title: String) {
        renderGeneration++
        firstSnapshot = true
        heading.text = title
        source.text = sourceName
        output.setText(R.string.link_qr_session_unavailable)
    }

    fun showLoading(sourceName: String, title: String) {
        renderGeneration++
        firstSnapshot = true
        heading.text = title
        source.text = sourceName
        output.setText(R.string.link_qr_session_loading)
    }

    fun clearSession() {
        renderGeneration++
        firstSnapshot = true
        heading.text = ""
        source.text = ""
        output.text = ""
    }

    override fun onDetachedFromWindow() {
        clearSession()
        super.onDetachedFromWindow()
    }

    private fun maximumScroll(): Int =
        (scroll.getChildAt(0).height - scroll.height + scroll.paddingTop + scroll.paddingBottom).coerceAtLeast(0)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
