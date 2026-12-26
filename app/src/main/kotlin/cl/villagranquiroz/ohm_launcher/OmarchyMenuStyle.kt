package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable

/** Card and row look shared by every launcher menu surface. */
internal class OmarchyMenuStyle(context: Context, private val palette: OmarchyMenuOverlay.Colors) {
    private val density = context.resources.displayMetrics.density

    fun panelBackground() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(palette.background)
        cornerRadius = OmarchyThemeShapeState.surfaceRadiusPx(dp(16).toFloat(), density)
        setStroke(dp(1), palette.border)
    }

    fun rowBackground() = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
            setColor(palette.selectedBackground)
            cornerRadius = 0f
            setStroke(dp(1), palette.border)
        })
        addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
    }

    fun rowTextColors() = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_pressed), intArrayOf()),
        intArrayOf(palette.selectedText, palette.foreground),
    )

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

        fun themeColors(): OmarchyMenuOverlay.Colors {
            val foreground = OmarchyUiTheme.color("foreground", 0xFFC0CAF5.toInt())
            return OmarchyMenuOverlay.Colors(
                background = OmarchyUiTheme.color("background", 0xFF1A1B26.toInt()),
                foreground = foreground,
                border = withAlpha(foreground, 0x66),
                scrim = withAlpha(OmarchyUiTheme.color("dark_background", 0xFF16161E.toInt()), 0xB0),
                selectedBackground = OmarchyUiTheme.color("lighter_background", 0xFF24283B.toInt()),
                selectedText = OmarchyUiTheme.color("accent", 0xFF7AA2F7.toInt()),
                muted = OmarchyUiTheme.color("muted", 0xFF565F89.toInt()),
            )
        }
    }
}
