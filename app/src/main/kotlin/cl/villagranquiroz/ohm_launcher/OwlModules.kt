package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.omalauncher.widgets.lang.*

/**
 * Helpers a module needs to build views for an OWL node, provided by OwlWidgetView.
 * All calls happen on the main thread.
 */
internal interface OwlRenderContext {
    val context: Context
    val runtime: OwlWidgetRuntime
    val density: Float
    fun dp(value: Double): Int
    /** Resolves an OWL color value (Col, "#hex", theme name) or the theme [fallback] role. */
    fun color(value: Value?, fallback: String): Int
    fun number(value: Value?, fallback: Double): Double
    /** Builds the view for a child node (any kind, including other modules' kinds). */
    fun childView(node: OwlWidgetRuntime.Node): View
    /** Layout params a Column (vertical=true) or Row would give [node]: size/fill/weight. */
    fun childParams(node: OwlWidgetRuntime.Node, vertical: Boolean): LinearLayout.LayoutParams
    /** Schedules a re-render of the whole tile (coalesced). */
    fun requestRender()
}

/**
 * One slice of OWL support. Each module lives in its own file; [OwlModules.all] lists them.
 * The validator (OwlWidgetProgram.compile), runtime and renderer consult every module, so a
 * widget is accepted only when some module claims each element, handler, source and global.
 */
internal interface OwlModule {
    /** Element kinds this module renders, each with the props it reads beyond the common ones. */
    val elements: Map<String, Set<String>> get() = emptyMap()
    /** Extra props this module adds to elements it does not own (e.g. "animate"-free extras). */
    val extraProps: Map<String, Set<String>> get() = emptyMap()
    /** Handler names (onChange, onDrag…) this module wires up. */
    val handlers: Set<String> get() = emptySet()
    /** Source kinds (android.media, cmd, file…) this module can feed. */
    val sources: Set<String> get() = emptySet()
    /** Global kinds beyond Let/State/Source/Sampled it supports: "Asset". */
    val globals: Set<String> get() = emptySet()
    /** True when this module can run widgets whose program.needsLinux is true. */
    val runsLinux: Boolean get() = false

    /** Extra validation for a node this module owns; return a capability name to reject it. */
    fun validate(node: WNode): String? = null

    /** Builds the Android view for [node] if this module owns its kind; null otherwise. */
    fun createView(node: OwlWidgetRuntime.Node, ctx: OwlRenderContext): View? = null

    /**
     * Starts feeding source [source] (kind in [sources]). Call [update] with each new value; it may
     * be called from any thread (it is posted to the main thread). Returns a stop handle, or null if
     * this module does not handle the kind.
     */
    fun startSource(context: Context, source: Global.Source, sourceArg: () -> Value, update: (Value) -> Unit): (() -> Unit)? = null

    /**
     * Like the four-argument [startSource], plus [report]: an author-visible problem with the source ("no access",
     * "bad argument"…), shown with the widget's other errors. May be called from any thread. Modules that have nothing
     * to report keep overriding the four-argument form; this one calls it. A returned [OwlSourceHandle] can also be
     * refreshed by the widget's refresh().
     */
    fun startSource(
        context: Context,
        source: Global.Source,
        sourceArg: () -> Value,
        update: (Value) -> Unit,
        report: (String) -> Unit,
    ): (() -> Unit)? = startSource(context, source, sourceArg, update)

    /**
     * Performs an action this module owns (e.g. "run", "terminal", "notify"). Return true when it was
     * handled. Called on the main thread from a user tap or (when [fromTrigger]) a timer/trigger.
     */
    fun perform(context: Context, name: String, args: List<Value>, fromTrigger: Boolean): Boolean = false

    /** `x = run("…")`: runs [command] and delivers its output with [deliver]; false if unsupported. */
    fun runInto(context: Context, command: String, deliver: (Value) -> Unit): Boolean = false
}

/**
 * A source's stop handle that the widget's `refresh()` can also wake: return one from [OwlModule.startSource] in place
 * of a plain lambda. Invoking it stops the source, as before.
 */
internal open class OwlSourceHandle(
    private val stop: () -> Unit,
    private val onRefresh: () -> Unit = {},
) : () -> Unit {
    override fun invoke() = stop()

    /** Fetch or poll again now (refresh(), a pulled list). Called on the main thread. */
    open fun refresh() = onRefresh()
}

/**
 * The core renderer's own claims that other modules check against (see [OwlCanvasModule.validate]): pointer handlers
 * on any element, wired by OwlWidgetView. Builds no views and feeds no sources.
 */
internal object OwlCoreModule : OwlModule {
    override val handlers: Set<String> = setOf("onPress", "onRelease", "onDrag", "onDragEnd")
}

internal object OwlModules {
    val all: List<OwlModule> = listOf(OwlMediaModule, OwlCanvasModule, OwlAndroidSourcesModule, OwlLinuxModule, OwlCoreModule)

    val elements: Map<String, Set<String>> by lazy {
        all.flatMap { it.elements.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, v) -> v.flatten().toSet() }
    }
    val extraProps: Map<String, Set<String>> by lazy {
        all.flatMap { it.extraProps.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, v) -> v.flatten().toSet() }
    }
    val handlers: Set<String> by lazy { all.flatMap { it.handlers }.toSet() }
    val sources: Set<String> by lazy { all.flatMap { it.sources }.toSet() }
    val globals: Set<String> by lazy { all.flatMap { it.globals }.toSet() }
    val runsLinux: Boolean get() = all.any { it.runsLinux }
}
