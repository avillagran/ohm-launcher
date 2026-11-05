package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import android.content.Context
import java.io.File

internal class OwlWidgetCapabilityException(val capability: String) : IllegalArgumentException(
    "Este widget necesita una función todavía no integrada: $capability",
)

/**
 * Ohm's display-only host for Omalauncher's OWL language compiler, compiled from the
 * pinned upstream submodule (Simon Schubert and contributors, MIT). See
 * third_party/omalauncher/provenance.json.
 * Runs through [OwlWidgetRuntime]: no Linux, shell or file access; HTTP sources and a small set
 * of user-initiated Android actions only.
 */
internal class OwlWidgetProgram private constructor(val program: Program) {
    data class Snapshot(
        val seconds: Double,
        val batteryLevel: Int? = null,
        val batteryLabel: String = "…",
        val columns: Int = 1,
        val rows: Int = 1,
        val widthDp: Double = 0.0,
        val heightDp: Double = 0.0,
    )

    val refreshMillis: Long = program.globals.filterIsInstance<Global.Source>()
        .filter { it.kind == "clock" }
        .minOfOrNull { (it.every * 1000).toLong().coerceAtLeast(1000) } ?: 60_000L

    /** One-shot, side-effect-free evaluation of the tile (tests and previews). */
    fun evaluate(snapshot: Snapshot, palette: (String) -> Int?): List<OwlWidgetRuntime.Node> {
        val platform = object : OwlRuntimePlatform {
            override fun nowMillis() = (snapshot.seconds * 1000).toLong()
            override fun theme(name: String) = palette(name)
            override fun tile(name: String): Value = when (name) {
                "cols" -> Num(snapshot.columns.toDouble())
                "rows" -> Num(snapshot.rows.toDouble())
                "tileWidth" -> Num(snapshot.widthDp)
                "tileHeight" -> Num(snapshot.heightDp)
                else -> Null
            }
            override fun battery(): Value = Obj(mapOf(
                "level" to (snapshot.batteryLevel?.let { Num(it.toDouble()) } ?: Null),
                "label" to Str(snapshot.batteryLabel),
            ))
            override fun post(task: () -> Unit) = Unit
            override fun postDelayed(delayMillis: Long, task: () -> Unit): Any = Unit
            override fun cancel(token: Any) = Unit
            override fun background(task: () -> Unit) = Unit
            override fun http(url: String, headers: Map<String, String>, timeoutMillis: Int) = OwlHttpResult(-1, "", "offline")
            override fun perform(name: String, args: List<Value>, fromTrigger: Boolean) = false
            override fun invalidate() = Unit
        }
        return OwlWidgetRuntime(program, platform).render()
    }

    companion object {
        private val kinds = setOf("Column", "Row", "Text", "Spacer", "Progress", "Ring", "Box", "Button", "Input", "Slider")
        /**
         * Upstream's common props (Schema.kt COMMON). `frost` (blur behind) and `ripple` (none on a tile anyway) are
         * accepted and drawn without the blur or ripple; `repeats` and `drag` go with onPress and onDrag.
         */
        private val common = setOf(
            "width", "height", "size", "fill", "weight", "padding", "background", "radius", "visible",
            "border", "borderColor", "opacity", "rotation", "scale", "offset", "clip", "frost", "repeats", "drag", "ripple",
        )
        private val props = mapOf(
            // `lazy` lists are built whole (a tile holds at most 500 nodes) and scroll.
            "Column" to setOf("gap", "align", "justify", "scroll", "lazy", "reverse"),
            "Row" to setOf("gap", "align", "justify", "wrap"),
            "Box" to setOf("align"),
            "Text" to setOf("text", "style", "color", "fontSize", "bold", "italic", "font", "align", "maxLines", "minLines", "spans", "fontWeight", "letterSpacing"),
            "Button" to setOf("text", "color"),
            "Spacer" to emptySet(),
            "Progress" to setOf("value", "max", "color", "track"),
            "Ring" to setOf("value", "max", "color", "track", "thickness", "start", "sweep"),
            "Input" to setOf("text", "placeholder", "color", "fontSize", "clear", "focus", "underline", "password", "lines"),
            "Slider" to setOf("value", "min", "max", "step", "color", "track", "live"),
        )
        private val handlers = setOf(
            "onTap", "onLongPress", "onPress", "onRelease", "onDrag", "onDragEnd", "onPull", "onChange", "onSubmit",
        )
        private val sources = setOf("clock", "android.battery", "http")

        /** Check unsupported features even in currently hidden branches; never partially execute a widget. */
        fun compile(source: String): OwlWidgetProgram {
            require(source.toByteArray(Charsets.UTF_8).size <= OwlWidgetStore.MAX_BYTES) { "OWL source is too large" }
            val program = Compiler.compile(source)
            fun unsupported(capability: String): Nothing = throw OwlWidgetCapabilityException(capability)
            for (global in program.globals) when (global) {
                is Global.Let, is Global.Sampled -> Unit
                is Global.Source -> when {
                    global.kind !in sources && global.kind !in OwlModules.sources -> unsupported("fuente ${global.kind}")
                    global.pin != null -> unsupported("certificado fijado")
                }
                is Global.State -> if (global.secret) unsupported("estado secreto")
                is Global.Asset -> if ("Asset" !in OwlModules.globals) unsupported("recursos incrustados")
            }
            if (program.needsLinux && !OwlModules.runsLinux) unsupported("Linux/comandos")
            fun validate(nodes: List<WNode>) {
                for (node in nodes) when (node) {
                    is WNode.Element -> {
                        if (node.kind !in kinds && node.kind !in OwlModules.elements) unsupported("componente ${node.kind}")
                        node.handlers.keys.firstOrNull { it !in handlers && it !in OwlModules.handlers }
                            ?.let { unsupported("evento ${node.kind}.$it") }
                        node.animations.keys.firstOrNull { it !in OwlAnimSpec.ANIMATABLE }?.let { unsupported("animación de ${node.kind}.$it") }
                        val known = props[node.kind].orEmpty() + OwlModules.elements[node.kind].orEmpty() +
                            OwlModules.extraProps[node.kind].orEmpty()
                        node.props.keys.firstOrNull { it !in common && it !in known }
                            ?.let { unsupported("propiedad ${node.kind}.$it") }
                        OwlModules.all.firstNotNullOfOrNull { it.validate(node) }?.let(::unsupported)
                        validate(node.children)
                    }
                    is WNode.If -> { validate(node.then); validate(node.orElse) }
                    is WNode.Lets -> validate(node.children)
                    is WNode.For -> validate(node.body)
                    is WNode.Use -> {
                        node.wrapper.keys.firstOrNull { it !in common && it != "align" }
                            ?.let { unsupported("propiedad ${node.component}.$it") }
                        validate(node.body)
                    }
                    else -> {
                        if ("Canvas" !in OwlModules.elements) unsupported("dibujo Canvas")
                        OwlModules.all.firstNotNullOfOrNull { it.validate(node) }?.let(::unsupported)
                    }
                }
            }
            validate(program.root)
            program.screen?.let(::validate)
            return OwlWidgetProgram(program)
        }
    }
}

/** Only packaged, reviewed widgets may be loaded. A config value is not a path or execution grant. */
internal object OwlWidgetCatalog {
    val ids = listOf("clock", "battery")
    fun assetPath(id: String): String {
        require(id in ids) { "Unknown packaged OWL widget" }
        return "owl/$id.owl"
    }
    fun loadSource(context: Context, id: String): String = if (id in ids)
        context.assets.open(assetPath(id)).bufferedReader().use { it.readText() }
    else OwlWidgetStore(File(context.filesDir, "owl/imported")).load(id)

    fun entries(context: Context): List<OwlWidgetStore.Entry> = ids.map { id ->
        OwlWidgetStore.entry(id, OwlWidgetProgram.compile(loadSource(context, id)).program)
    } + OwlWidgetStore(File(context.filesDir, "owl/imported")).entries()
}
