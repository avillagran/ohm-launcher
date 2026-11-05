package cl.villagranquiroz.ohm_launcher

import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import dev.omalauncher.widgets.lang.*

/**
 * Stage B: Image, Grid, Flow, Sparkline and embedded assets (`asset name = base64"…"`).
 * Semantics follow Omalauncher's render/Render.kt and runtime/WidgetImages.kt (MIT); views are Ohm's own.
 */
internal object OwlMediaModule : OwlModule {
    override val elements: Map<String, Set<String>> = mapOf(
        "Image" to setOf("src", "fit", "tint", "label", "clip"),
        // `lazy` grids are built eagerly: the runtime already caps a tile's nodes.
        "Grid" to setOf("columns", "gap", "lazy"),
        "Flow" to setOf("gap", "align", "justify"),
        "Sparkline" to setOf("values", "min", "max", "color", "area", "thickness"),
    )

    override val globals: Set<String> = setOf("Asset")

    override fun createView(node: OwlWidgetRuntime.Node, ctx: OwlRenderContext): View? = when (node.kind) {
        "Image" -> image(node, ctx)
        "Grid" -> OwlMediaGridView(
            ctx.context,
            OwlMediaMath.gridColumns(node.props["columns"]),
            ctx.dp(ctx.number(node.props["gap"], 6.0)),
        ).apply { node.children.forEach { addView(ctx.childView(it), ctx.childParams(it, true)) } }
        "Flow" -> OwlMediaFlowView(
            ctx.context,
            ctx.dp(ctx.number(node.props["gap"], 8.0)),
            node.props["align"]?.textOrNull(),
            node.props["justify"]?.textOrNull(),
        ).apply { node.children.forEach { addView(ctx.childView(it), ctx.childParams(it, false)) } }
        "Sparkline" -> sparkline(node, ctx)
        else -> null
    }

    private fun sparkline(node: OwlWidgetRuntime.Node, ctx: OwlRenderContext): View {
        val p = node.props
        val color = ctx.color(p["color"], "accent")
        val area = p["area"]
        val areaColor = when {
            area == null || !area.truthy -> null
            area is Col || area is Str -> ctx.color(area, "accent")
            else -> (color and 0x00FFFFFF) or (((color ushr 24) * 0.2f).toInt() shl 24)
        }
        return OwlMediaSparklineView(
            ctx.context,
            OwlMediaMath.sparkValues(p["values"]),
            p["min"]?.num(),
            p["max"]?.num(),
            color,
            areaColor,
            ctx.dp(ctx.number(p["thickness"], 2.0).coerceIn(0.0, 64.0)).toFloat().coerceAtLeast(1f),
            ctx.dp(48.0),
        )
    }

    private fun image(node: OwlWidgetRuntime.Node, ctx: OwlRenderContext): View {
        val p = node.props
        val view = ImageView(ctx.context)
        view.scaleType = when (p["fit"]?.textOrNull()) {
            "cover" -> ImageView.ScaleType.CENTER_CROP
            "fill" -> ImageView.ScaleType.FIT_XY
            else -> ImageView.ScaleType.FIT_CENTER
        }
        view.adjustViewBounds = p["fit"]?.textOrNull().let { it == null || it == "contain" }
        p["label"]?.textOrNull()?.let { view.contentDescription = it.take(256) }
        p["tint"]?.takeIf { it != Null }?.let { view.colorFilter = PorterDuffColorFilter(ctx.color(it, "foreground"), PorterDuff.Mode.SRC_IN) }
        if (p["clip"]?.truthy == true) {
            val radius = ctx.dp(ctx.number(p["radius"], 0.0)).toFloat()
            view.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, radius)
            }
            view.clipToOutline = true
        }
        // Sample to the size shown; an unsized or filling image may be as wide as the screen.
        val screen = ctx.context.resources.displayMetrics.widthPixels.coerceIn(64, 1440)
        fun side(name: String) = (p[name] ?: p["size"])?.num()?.takeIf { it.isFinite() && it > 0 }?.let(ctx::dp)
        val targetW = side("width") ?: screen
        val targetH = side("height") ?: screen
        when (val source = OwlMediaMath.source(p["src"]?.textOrNull())) {
            is OwlMediaMath.Source.Remote -> load(view, "${source.url}@${targetW}x$targetH") {
                OwlMediaImages.download(source.url)?.let { OwlMediaImages.decode(it, targetW, targetH) }
            }
            is OwlMediaMath.Source.Asset -> {
                val bytes = (ctx.runtime.program.globals.firstOrNull { it is Global.Asset && it.name == source.name } as? Global.Asset)?.bytes
                if (bytes != null) {
                    load(view, "asset:${System.identityHashCode(bytes)}:${source.name}@${targetW}x$targetH") {
                        OwlMediaImages.decode(bytes, targetW, targetH)
                    }
                }
            }
            is OwlMediaMath.Source.App -> OwlMediaImages.appIcon(ctx.context, source.packageName)?.let(view::setImageDrawable)
            is OwlMediaMath.Source.Icon -> OwlMediaMath.iconPackage(source.key)
                ?.let { OwlMediaImages.appIcon(ctx.context, it) }?.let(view::setImageDrawable)
            OwlMediaMath.Source.None -> Unit
        }
        return view
    }

    private fun load(view: ImageView, key: String, produce: () -> android.graphics.Bitmap?) {
        OwlMediaImages.bitmap(key, produce) { bitmap -> view.setImageBitmap(bitmap) }?.let(view::setImageBitmap)
    }
}
