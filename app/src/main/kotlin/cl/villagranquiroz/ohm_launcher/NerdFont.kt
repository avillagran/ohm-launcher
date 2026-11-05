package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Typeface

/** Shared icon font for native widgets and launcher controls. */
internal object NerdFont {
    fun load(context: Context): Typeface =
        Typeface.createFromAsset(context.assets, "fonts/SymbolsNerdFontMono-Regular.ttf")
}
