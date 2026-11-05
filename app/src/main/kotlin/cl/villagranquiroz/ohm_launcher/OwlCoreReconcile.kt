package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*

/**
 * The pure half of OwlWidgetView's reconciling renderer: which old node each new one continues, and whether its view
 * can be updated in place, kept as is, or must be built again. No Android types, so it is tested on the JVM.
 */
internal object OwlReconcile {
    enum class Decision {
        /** A module's view whose inputs are unchanged: keep it (the core still rebinds the common props). */
        KEEP,

        /** A core view of the same kind and shape: rebind its props in place. */
        UPDATE,

        /** Different kind, or a change the existing view cannot take: build a new one. */
        REBUILD,
    }

    /** Kinds OwlWidgetView builds itself and can rebind in place. */
    val CORE_KINDS = setOf("Column", "Row", "Box", "Text", "Button", "Progress", "Ring", "Spacer", "Input", "Slider")

    /**
     * Props the core applies to every view (OwlWidgetView.applyCommon), so a module's view needn't be rebuilt when only
     * these change. Layout props stay out: a module may size its content from them (Image samples to its width).
     */
    val CORE_APPLIED = setOf("opacity", "rotation", "scale", "offset", "background", "border", "borderColor", "padding", "visible", "frost", "ripple")

    fun scrolls(node: OwlWidgetRuntime.Node): Boolean = when (node.kind) {
        "Column" -> node.props["scroll"]?.truthy == true || node.props["lazy"]?.truthy == true
        "Grid" -> node.props["lazy"]?.truthy == true
        else -> false
    }

    /** What decides a core node's view classes (its wrapper, a flowing Row's fixed layout); equal means rebindable. */
    fun shape(node: OwlWidgetRuntime.Node): List<Any?> {
        val p = node.props
        return when (node.kind) {
            "Column" -> listOf(scrolls(node), "onPull" in node.handlers, scrolls(node) && p["reverse"]?.truthy == true)
            "Row" -> if (p["wrap"]?.truthy == true) listOf(true, p["gap"], p["align"], p["justify"]) else listOf(false)
            else -> emptyList()
        }
    }

    fun decide(old: OwlWidgetRuntime.Node, new: OwlWidgetRuntime.Node): Decision = when {
        old.kind != new.kind -> Decision.REBUILD
        new.kind in CORE_KINDS -> if (shape(old) == shape(new)) Decision.UPDATE else Decision.REBUILD
        moduleInputsEqual(old, new) -> Decision.KEEP
        else -> Decision.REBUILD
    }

    /** A module built its view from these; equal, the view would come out the same. */
    fun moduleInputsEqual(old: OwlWidgetRuntime.Node, new: OwlWidgetRuntime.Node): Boolean =
        old.kind == new.kind &&
            old.handlers.keys == new.handlers.keys &&
            old.drawing === new.drawing &&
            old.props.size == new.props.size &&
            old.props.all { (name, value) -> name in CORE_APPLIED || (name in new.props && new.props[name] == value) } &&
            old.props.keys == new.props.keys &&
            sameEnv(old.env, new.env)

    /**
     * Whether two frames hold equal values all the way up (a Canvas evaluates its drawing in its frame, so an equal one
     * draws the same). Lazily evaluated `let` slots are read to compare them; a failure counts as different.
     */
    fun sameEnv(a: Env?, b: Env?): Boolean {
        var x = a
        var y = b
        while (true) {
            if (x === y) return true
            if (x == null || y == null) return false
            if (x.host !== y.host || x.slots.size != y.slots.size) return false
            for (i in x.slots.indices) {
                val left = read(x, i) ?: return false
                val right = read(y, i) ?: return false
                if (left != right) return false
            }
            x = x.parent
            y = y.parent
        }
    }

    private fun read(env: Env, index: Int): Value? = try {
        env.local(0, index)
    } catch (_: RuntimeException) {
        null
    } catch (_: StackOverflowError) {
        null
    }

    /**
     * For each new child, the index of the old child it continues, or -1. Keyed nodes (`for … key`) match by key, the
     * first unmatched old one when keys repeat; the rest by their source element and the how-many-th from it they are,
     * so a branch that appears doesn't shift what comes after onto the wrong views.
     */
    fun match(old: List<OwlWidgetRuntime.Node>, new: List<OwlWidgetRuntime.Node>): IntArray {
        val pool = HashMap<Any, ArrayDeque<Int>>()
        val ordinals = HashMap<Int, Int>()
        fun identity(node: OwlWidgetRuntime.Node, counts: HashMap<Int, Int>): Any {
            node.key?.let { return Keyed(it) }
            val n = counts[node.origin] ?: 0
            counts[node.origin] = n + 1
            return Positional(node.origin, n)
        }
        old.forEachIndexed { i, node -> pool.getOrPut(identity(node, ordinals)) { ArrayDeque() }.addLast(i) }
        val counts = HashMap<Int, Int>()
        return IntArray(new.size) { i ->
            val candidates = pool[identity(new[i], counts)]
            val at = candidates?.removeFirstOrNull() ?: -1
            if (at >= 0 && old[at].kind != new[i].kind) -1 else at
        }
    }

    private data class Keyed(val key: Any)
    private data class Positional(val origin: Int, val ordinal: Int)

    /**
     * Whether [new] can replace [old] without building or moving any view: same children in the same order all the
     * way down, each [Decision.UPDATE] or [Decision.KEEP]. While a finger is on the tile only such renders are applied.
     */
    fun updatesInPlace(old: List<OwlWidgetRuntime.Node>, new: List<OwlWidgetRuntime.Node>): Boolean {
        if (old.size != new.size) return false
        val matched = match(old, new)
        for (i in new.indices) {
            if (matched[i] != i) return false
            when (decide(old[i], new[i])) {
                Decision.REBUILD -> return false
                Decision.KEEP -> if (!moduleChildrenFit(old[i].children, new[i].children)) return false
                Decision.UPDATE -> Unit
            }
            if (!updatesInPlace(old[i].children, new[i].children)) return false
        }
        return true
    }

    /** Props a parent turns into the child's layout params. */
    val LAYOUT = setOf("width", "height", "size", "fill", "weight")

    /**
     * A module laid its children out with params it chose (Grid, Flow): the core can rebind them in place only while
     * there are as many and none changed what their params come from.
     */
    fun moduleChildrenFit(old: List<OwlWidgetRuntime.Node>, new: List<OwlWidgetRuntime.Node>): Boolean =
        old.size == new.size && old.indices.all { i -> LAYOUT.all { old[i].props[it] == new[i].props[it] } }
}
