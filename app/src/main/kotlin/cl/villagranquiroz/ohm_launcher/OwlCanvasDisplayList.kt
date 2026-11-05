package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import java.util.IdentityHashMap
import kotlin.math.roundToInt

/*
 * Stage D: a Canvas's drawing calls evaluated into plain data (a display list), kept free of
 * android.graphics so it is unit-tested on the JVM; OwlCanvasView replays it on a real Canvas.
 * Semantics follow Omalauncher's render/Canvas.kt (Simon Schubert and contributors, MIT).
 * Every coordinate is in dp; the replay scales by the display density.
 */

/** A fill or stroke: a plain color, or a gradient in the canvas's own (dp) coordinates. */
internal sealed interface OwlBrush {
    data class Solid(val argb: Int) : OwlBrush
    data class Linear(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val colors: List<Int>) : OwlBrush
    data class Radial(val cx: Float, val cy: Float, val radius: Float, val colors: List<Int>) : OwlBrush
}

internal enum class OwlCap { BUTT, ROUND, SQUARE }

/** How a shape is painted: its fill, then its stroke, as present; [alpha] multiplies both. */
internal data class OwlPaintStyle(
    val fill: OwlBrush?,
    val stroke: OwlBrush?,
    val width: Float,
    val cap: OwlCap,
    val alpha: Float,
)

/** One piece of canvas text with what it changes from the call's own style. */
internal data class OwlTextSpan(
    val text: String,
    val color: Int? = null,
    val size: Float? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val font: String? = null,
)

internal sealed interface OwlDrawCmd {
    /** Pairs with [Restore]; transforms, clips and layers are always wrapped in one. */
    data object Save : OwlDrawCmd
    data object Restore : OwlDrawCmd
    data class Translate(val dx: Float, val dy: Float) : OwlDrawCmd
    /** Degrees clockwise around (px, py). */
    data class Rotate(val degrees: Float, val px: Float, val py: Float) : OwlDrawCmd
    data class Scale(val sx: Float, val sy: Float, val px: Float, val py: Float) : OwlDrawCmd
    data class Clip(val x: Float, val y: Float, val w: Float, val h: Float) : OwlDrawCmd
    /** An offscreen layer drawn back at [alpha]; it takes the place of [Save]. */
    data class Layer(val alpha: Float) : OwlDrawCmd
    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float, val radius: Float, val style: OwlPaintStyle) : OwlDrawCmd
    data class Circle(val cx: Float, val cy: Float, val r: Float, val style: OwlPaintStyle) : OwlDrawCmd
    /** [startDegrees] in Android's convention (0 = 3 o'clock); a fill is a pie slice. */
    data class Arc(val cx: Float, val cy: Float, val r: Float, val startDegrees: Float, val sweepDegrees: Float, val style: OwlPaintStyle) : OwlDrawCmd
    data class Line(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val brush: OwlBrush, val width: Float, val cap: OwlCap, val alpha: Float) : OwlDrawCmd
    /** Points as x0,y0,x1,y1…; an unclosed path is only filled when it was asked to be. */
    class Path(val points: FloatArray, val closed: Boolean, val style: OwlPaintStyle) : OwlDrawCmd
    /** Text whose left/center/right edge ([align]) is at [x] and whose middle is at [y]; sizes in sp. */
    data class Text(
        val spans: List<OwlTextSpan>,
        val x: Float,
        val y: Float,
        val align: String,
        val size: Float,
        val color: Int,
        val font: String?,
        val bold: Boolean,
        val italic: Boolean,
        val letterSpacing: Float?,
        val alpha: Float,
    ) : OwlDrawCmd
    data class Image(val src: String, val x: Float, val y: Float, val w: Float, val h: Float, val tint: Int?, val alpha: Float) : OwlDrawCmd
}

/**
 * Walks a Canvas node's drawing (Draw/If/For/Lets/Use) and evaluates every call through the
 * runtime's guarded evaluation. A failing expression reports and reads as null, as elsewhere in
 * Ohm; too many calls stop the frame with a report, like upstream.
 */
internal class OwlCanvasPainter(
    private val runtime: OwlWidgetRuntime,
    /** Device pixels per dp, for snapping sprite pixels to whole device pixels. */
    private val density: Float,
    /** The theme's foreground, the color of a shape or text given none. */
    private val foreground: Int,
    /** Parsed sprite art by its rows value, kept by the view between frames. */
    private val sprites: MutableMap<Value, Sprite> = IdentityHashMap(),
) {
    private val out = ArrayList<OwlDrawCmd>()
    private var ops = 0
    private var alpha = 1f

    private class TooMany : RuntimeException()

    /** The display list of [node] (kind Canvas) at [widthDp] x [heightDp]. */
    fun paint(node: OwlWidgetRuntime.Node, widthDp: Double, heightDp: Double): List<OwlDrawCmd> {
        val base = node.env ?: return emptyList()
        // As upstream's compiler scopes a Canvas: width and height are its first locals.
        val env = base.child(Num(widthDp), Num(heightDp))
        try {
            walk(node.drawing, env)
        } catch (_: TooMany) {
            runtime.report("Canvas: más de $MAX_OPS llamadas de dibujo en un cuadro")
        } catch (_: StackOverflowError) {
            runtime.report("Canvas: anidado demasiado profundo")
        }
        return out
    }

    private fun eval(ev: Ev, env: Env): Value = runtime.eval(ev, env, "Canvas")

    private fun num(ev: Ev, env: Env): Float = eval(ev, env).let { if (it is Num) it.v.toFloat() else it.num()?.toFloat() ?: 0f }

    private fun walk(nodes: List<WNode>, env: Env) {
        for (n in nodes) when (n) {
            is WNode.Draw -> draw(n, env)
            is WNode.If -> walk(if (eval(n.cond, env).truthy) n.then else n.orElse, env)
            is WNode.For -> {
                val list = Builtins.iterable(eval(n.list, env)).take(OwlWidgetRuntime.MAX_LIST)
                for (i in list.indices) walk(n.body, env.child(list[i], Num(i.toDouble())))
            }
            is WNode.Lets -> walk(n.children, env.lets(n.values))
            is WNode.Use -> {
                val args = Array<Any?>(n.args.size) { i -> eval(n.args[i], env) }
                walk(n.body, Env(runtime, runtime.root, args))
            }
            else -> Unit
        }
    }

    private fun color(v: Value?): Int? = v?.let { Builtins.argb(it, runtime) }

    private fun brush(v: Value?): OwlBrush? = when (v) {
        null -> null
        // Its coordinates are already the shape's own: canvas dp.
        is Gradient -> {
            val colors = v.colors.map { Builtins.argb(it, runtime) ?: 0 }
            val c = v.coords
            if (v.radial) OwlBrush.Radial(c.getOrElse(0) { 0f }, c.getOrElse(1) { 0f }, c.getOrElse(2) { 0f }.coerceAtLeast(0.01f), colors)
            else OwlBrush.Linear(c.getOrElse(0) { 0f }, c.getOrElse(1) { 0f }, c.getOrElse(2) { 0f }, c.getOrElse(3) { 0f }, colors)
        }
        else -> color(v)?.let(OwlBrush::Solid)
    }

    private fun draw(n: WNode.Draw, env: Env) {
        if (++ops > MAX_OPS) throw TooMany()
        val valueFirst = n.op == "path" || n.op == "text" || n.op == "image" || n.op == "sprite"
        val first = if (valueFirst) eval(n.args[0], env) else Null
        val v = FloatArray(n.args.size) { i -> if (valueFirst && i == 0) 0f else num(n.args[i], env) }
        fun opt(i: Int) = v.getOrElse(i) { 0f }
        val children = n.children.orEmpty()
        when (n.op) {
            "translate" -> return group(OwlDrawCmd.Translate(opt(0), opt(1)), children, env)
            "rotate" -> return group(OwlDrawCmd.Rotate(opt(0), opt(1), opt(2)), children, env)
            "scale" -> return group(OwlDrawCmd.Scale(opt(0), if (v.size > 1) v[1] else opt(0), opt(2), opt(3)), children, env)
            "clip" -> return group(OwlDrawCmd.Clip(opt(0), opt(1), opt(2), opt(3)), children, env)
            "layer" -> return layer(opt(0), children, env)
        }
        val named = n.named
        fun arg(key: String): Value? = named[key]?.let { eval(it, env) }
        val width = arg("width")?.num()?.toFloat()?.takeIf { it.isFinite() } ?: 1f
        val cap = when (arg("cap")?.toString()) { "round" -> OwlCap.ROUND; "square" -> OwlCap.SQUARE; else -> OwlCap.BUTT }
        val fillValue = arg("fill")
        val stroke = brush(arg("stroke"))
        val fill = brush(fillValue) ?: if (stroke == null) brush(arg("color")) ?: OwlBrush.Solid(foreground) else null
        val style = OwlPaintStyle(fill, stroke, width, cap, alpha)
        when (n.op) {
            "rect" -> out += OwlDrawCmd.Rect(v[0], v[1], v[2], v[3], arg("radius")?.num()?.toFloat() ?: 0f, style)
            "circle" -> out += OwlDrawCmd.Circle(v[0], v[1], v[2], style)
            // 0 degrees is 12 o'clock, clockwise, like a clock or a gauge.
            "arc" -> out += OwlDrawCmd.Arc(v[0], v[1], v[2], v[3] - 90f, v[4], style)
            "line" -> out += OwlDrawCmd.Line(v[0], v[1], v[2], v[3], stroke ?: fill!!, width, cap, alpha)
            "path" -> {
                val points = points(first) ?: return
                // An unclosed path is a line: only fill it when asked to.
                val pathStyle = if (fillValue == null) style.copy(fill = null) else style
                if (pathStyle.fill == null && pathStyle.stroke == null) return
                out += OwlDrawCmd.Path(points, arg("closed")?.truthy == true, pathStyle)
            }
            "text" -> text(first, v, ::arg)
            "image" -> {
                // A src still loading draws nothing yet.
                if (first == Null) return
                out += OwlDrawCmd.Image(first.toString(), v[1], v[2], v[3], v[4], color(arg("color")), alpha)
            }
            "sprite" -> sprite(first, v[1], v[2], v[3], fill, arg("palette") as? Obj)
        }
    }

    private fun group(transform: OwlDrawCmd, children: List<WNode>, env: Env) {
        out += OwlDrawCmd.Save
        out += transform
        try { walk(children, env) } finally { out += OwlDrawCmd.Restore }
    }

    private fun layer(value: Float, children: List<WNode>, env: Env) {
        val a = if (value.isNaN()) 0f else value.coerceIn(0f, 1f)
        // Fully opaque, a layer looks the same as none; fully clear, nothing inside shows.
        if (a >= 1f) return walk(children, env)
        if (a <= 0f) return
        // One op that paints each pixel once looks the same drawn at the layer's alpha: no buffer needed.
        val only = children.singleOrNull() as? WNode.Draw
        if (only != null && fadesAlone(only)) {
            val before = alpha
            alpha = before * a
            try { draw(only, env) } finally { alpha = before }
            return
        }
        out += OwlDrawCmd.Layer(a * alpha)
        val before = alpha
        alpha = 1f
        try { walk(children, env) } finally { alpha = before; out += OwlDrawCmd.Restore }
    }

    private fun fadesAlone(n: WNode.Draw) = n.children == null && when (n.op) {
        "sprite", "line" -> true
        "rect", "circle", "arc", "path" -> !("fill" in n.named && "stroke" in n.named)
        else -> false
    }

    private fun points(v: Value): FloatArray? {
        val items = Builtins.iterable(v)
        val xy = FloatArray(items.size * 2)
        var count = 0
        for (item in items) {
            val (x, y) = when (item) {
                is Lst -> if (item.items.size >= 2) item.items[0] to item.items[1] else continue
                is Obj -> (item.fields["x"] ?: continue) to (item.fields["y"] ?: continue)
                else -> continue
            }
            xy[count++] = x.num()?.toFloat() ?: 0f
            xy[count++] = y.num()?.toFloat() ?: 0f
        }
        return if (count >= 4) xy.copyOf(count) else null
    }

    private fun text(first: Value, v: FloatArray, arg: (String) -> Value?) {
        val color = color(arg("color") ?: arg("fill") ?: Num(0.0)) ?: foreground
        // Since owl 10 styled like a Text: its font, weight, slant and spacing, and a list is spans.
        val styled = runtime.program.level >= 10
        val weight = if (styled) arg("fontWeight")?.num()?.takeIf { it.isFinite() } else null
        val spans = if (styled && first is Lst) spans(first) else listOf(OwlTextSpan(first.text()))
        out += OwlDrawCmd.Text(
            spans = spans,
            x = v[1],
            y = v[2],
            align = arg("align")?.toString() ?: "start",
            size = (arg("size")?.num()?.takeIf { it.isFinite() } ?: 13.0).coerceIn(1.0, 1000.0).toFloat(),
            color = color,
            font = if (styled) arg("font")?.toString() else null,
            bold = if (weight != null) weight >= 600 else arg("bold")?.truthy == true,
            italic = styled && arg("italic")?.truthy == true,
            letterSpacing = if (styled) arg("letterSpacing")?.num()?.takeIf { it.isFinite() }?.coerceIn(-1000.0, 1000.0)?.toFloat() else null,
            alpha = alpha,
        )
    }

    private fun spans(list: Lst): List<OwlTextSpan> = Builtins.iterable(list).map { piece ->
        val f = (piece as? Obj)?.fields ?: return@map OwlTextSpan(if (piece is Str) piece.v else piece.text())
        val weight = f["fontWeight"]?.num()?.takeIf { it.isFinite() }
        OwlTextSpan(
            text = f["text"]?.let { if (it is Str) it.v else it.text() }.orEmpty(),
            color = f["color"]?.let(::color),
            size = f["fontSize"]?.num()?.takeIf { it.isFinite() }?.coerceIn(1.0, 1000.0)?.toFloat(),
            bold = if (weight != null) weight >= 600 else f["bold"]?.truthy,
            italic = f["italic"]?.truthy,
            font = f["font"]?.toString(),
        )
    }

    private fun sprite(rows: Value, x: Float, y: Float, px: Float, fill: OwlBrush?, paletteObj: Obj?) {
        val sprite = sprites[rows] ?: Sprite.parse(rows).also {
            // Art built anew each frame would otherwise pile up.
            if (sprites.size >= MAX_SPRITES) sprites.clear()
            sprites[rows] = it
        }
        ops += sprite.size - 1
        if (ops > MAX_OPS) throw TooMany()
        // Without a palette every letter takes the fill; with one, letters it doesn't name aren't drawn.
        val palette = paletteObj?.fields
        val brushes = HashMap<Char, OwlBrush?>()
        for (i in 0 until sprite.size) {
            val letter = sprite.letters[i]
            val b = if (palette == null) fill else brushes.getOrPut(letter) { brush(palette[letter.toString()]) }
            if (b == null) continue
            val col = sprite.runs[3 * i]
            val row = sprite.runs[3 * i + 1]
            // Edges on whole device pixels: neighbouring runs meet exactly, with no seam and no overlap.
            val left = snap(x + col * px)
            val top = snap(y + row * px)
            val right = snap(x + (col + sprite.runs[3 * i + 2]) * px)
            val bottom = snap(y + (row + 1) * px)
            out += OwlDrawCmd.Rect(left, top, right - left, bottom - top, 0f, OwlPaintStyle(b, null, 1f, OwlCap.BUTT, alpha))
        }
    }

    private fun snap(v: Float) = if (density > 0f) (v * density).roundToInt() / density else v

    companion object {
        /** Drawing calls per frame; beyond this a Canvas stops and reports. */
        const val MAX_OPS = 2000
        const val MAX_SPRITES = 64
    }
}
