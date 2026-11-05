package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/** One grouped notification list. Every notification opens o3, never an embedded session. */
internal object OmiJobNotificationsDialog {
    fun create(context: Context, jobs: List<O3JobNotifications.Job>, opacity: Double,
               accessEnabled: Boolean, openO3: () -> Unit, enableAccess: () -> Unit): AlertDialog {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        lateinit var dialog: AlertDialog
        if (jobs.isEmpty()) rows.addView(TextView(context).apply {
            setText(R.string.omi_jobs_empty)
            setPadding(0, dp(12), 0, dp(12))
        })
        for (kind in O3JobNotifications.Kind.entries) {
            val group = jobs.filter { it.kind == kind }
            if (group.isEmpty()) continue
            rows.addView(TextView(context).apply {
                text = "${context.getString(kind.label)} (${group.size})"
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(14), 0, dp(6))
            })
            for (job in group) rows.addView(TextView(context).apply {
                text = listOf(job.title, job.message).filter { it.isNotBlank() }.joinToString("\n")
                maxLines = 3
                setPadding(dp(8), dp(12), dp(8), dp(12))
                isClickable = true
                isFocusable = true
                contentDescription = "${job.title}. ${context.getString(R.string.omi_jobs_open)}"
                setOnClickListener { dialog.dismiss(); openO3() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val builder = OmarchyDialogBuilder(context) { opacity }
            .setTitle(R.string.omi_jobs_title)
            .setView(ScrollView(context).apply { addView(rows) })
            .setPositiveButton(R.string.omi_jobs_open) { _, _ -> openO3() }
            .setNegativeButton(android.R.string.cancel, null)
        if (!accessEnabled) builder.setNeutralButton(R.string.omi_jobs_access) { _, _ -> enableAccess() }
        dialog = builder.create()
        return dialog
    }
}
