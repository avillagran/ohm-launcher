package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout

// Structured workspace container; lifecycle and transport remain owned by its caller.
enum class QuakeWorkspace { SHELL, HERDR }

class QuakeCommandCenterView(context: Context, shellView: View, herdrView: View, shellTitle: String, herdrTitle: String) : FrameLayout(context) {
    val shellContent: View = shellView
    val herdrContent: View = herdrView
    private val shellDescription = shellTitle
    private val herdrDescription = herdrTitle
    private var workspace = QuakeWorkspace.SHELL
    val currentWorkspace: QuakeWorkspace get() = workspace
    var onWorkspaceSelected: ((QuakeWorkspace) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    init {

        setBackgroundColor(resolveColor(android.R.attr.colorBackground, Color.BLACK))
        shellContent.visibility = View.VISIBLE; herdrContent.visibility = View.GONE
        addView(shellContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(herdrContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        updateTabTheme()
    }
    fun requestWorkspaceSelection(workspace: QuakeWorkspace) {
        if (this.workspace == workspace) { onWorkspaceSelected?.invoke(workspace); return }
        selectWorkspace(workspace)
    }
    fun selectWorkspace(workspace: QuakeWorkspace) {
        if (this.workspace == workspace) return
        this.workspace = workspace
        shellContent.visibility = if (workspace == QuakeWorkspace.SHELL) View.VISIBLE else View.GONE
        herdrContent.visibility = if (workspace == QuakeWorkspace.HERDR) View.VISIBLE else View.GONE
        updateTabTheme(); onWorkspaceSelected?.invoke(workspace)
    }
    fun submitTheme() = updateTabTheme()
    fun close() { onClose?.invoke() }
    private fun updateTabTheme() {
        contentDescription = if (workspace == QuakeWorkspace.SHELL) shellDescription else herdrDescription
        setBackgroundColor(resolveColor(android.R.attr.colorBackground, Color.BLACK))
    }
    private fun resolveColor(attribute:Int,fallback:Int):Int {
        val value=android.util.TypedValue()
        return if(context.theme.resolveAttribute(attribute,value,true)) { if(value.resourceId!=0) runCatching { context.getColor(value.resourceId) }.getOrDefault(value.data) else value.data } else fallback
    }
}
