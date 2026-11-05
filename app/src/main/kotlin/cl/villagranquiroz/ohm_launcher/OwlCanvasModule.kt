package cl.villagranquiroz.ohm_launcher

import android.view.View
import dev.omalauncher.widgets.lang.*

/**
 * Stage D: the `Canvas` element and its drawing calls (rect, circle, arc, line, path, text,
 * image, sprite, translate, rotate, scale, clip, layer). Evaluation into a display list lives in
 * [OwlCanvasPainter]; [OwlCanvasView] replays it natively. Semantics follow Omalauncher's
 * render/Canvas.kt (Simon Schubert and contributors, MIT).
 */
internal object OwlCanvasModule : OwlModule {
    /** Every drawing call upstream's Schema defines (DRAW), all rendered natively. */
    val drawOps = setOf("rect", "circle", "arc", "line", "path", "text", "image", "translate", "rotate", "scale", "clip", "layer", "sprite")

    override val elements: Map<String, Set<String>> = mapOf("Canvas" to setOf("drag", "repeats", "clip"))

    /** Wired inside [OwlCanvasView] only: on other kinds they are rejected unless another module wires them. */
    override val handlers: Set<String> = setOf("onPress", "onRelease", "onDrag", "onDragEnd")

    override fun validate(node: WNode): String? = when (node) {
        is WNode.Draw -> if (node.op !in drawOps) "dibujo ${node.op}" else null
        is WNode.Element -> if (node.kind == "Canvas") null else node.handlers.keys.firstOrNull { name ->
            name in handlers && OwlModules.all.none { it !== this && name in it.handlers }
        }?.let { "evento ${node.kind}.$it" }
        else -> null
    }

    override fun createView(node: OwlWidgetRuntime.Node, ctx: OwlRenderContext): View? =
        if (node.kind == "Canvas") OwlCanvasView(ctx.context, node, ctx) else null
}
