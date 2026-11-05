package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import kotlin.math.floor
import kotlin.math.max

/** Result of a widget HTTP request; [code] is -1 when the request itself failed. */
internal data class OwlHttpResult(val code: Int, val body: String, val error: String? = null)

/**
 * What a running OWL widget needs from Ohm. The Android implementation lives in OwlWidgetView;
 * tests use a synchronous fake. [post]/[postDelayed] run on the thread that owns the runtime.
 */
internal interface OwlRuntimePlatform {
    fun nowMillis(): Long
    fun theme(name: String): Int?
    fun tile(name: String): Value = Null
    fun battery(): Value = Null
    fun post(task: () -> Unit)
    fun postDelayed(delayMillis: Long, task: () -> Unit): Any
    fun cancel(token: Any)
    fun background(task: () -> Unit)
    fun http(url: String, headers: Map<String, String>, timeoutMillis: Int): OwlHttpResult
    /** Runs an Android side effect; false when Ohm does not offer it. */
    fun perform(name: String, args: List<Value>, fromTrigger: Boolean): Boolean
    /** Feeds a source kind handled by an [OwlModule]; returns a stop handle or null if unsupported. */
    fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit): (() -> Unit)? = null
    /** [startSource] with an author-visible [report] callback (any thread); defaults to the form without it. */
    fun startSource(source: Global.Source, arg: () -> Value, update: (Value) -> Unit, report: (String) -> Unit): (() -> Unit)? =
        startSource(source, arg, update)
    /** `x = run("…")` through the Linux module; false when unavailable. */
    fun runInto(command: String, deliver: (Value) -> Unit): Boolean = false
    /** Seconds since the widget's animation clock started; 0 while not animating. */
    fun animationTime(): Double = 0.0
    fun loadPersisted(): String? = null
    fun savePersisted(text: String) {}
    fun invalidate()
    fun showScreen(open: Boolean) {}
}

/**
 * Ohm's native host for one OWL widget instance: upstream's [Host] contract (Omalauncher,
 * Simon Schubert and contributors, MIT; semantics from its WidgetInstance) without Compose or
 * Linux. State, clock/http/battery sources, history, triggers, handlers, lists and components.
 */
internal class OwlWidgetRuntime(
    val program: Program,
    private val platform: OwlRuntimePlatform,
) : Host {
    data class Node(
        val kind: String,
        val props: Map<String, Value>,
        val children: List<Node>,
        val handlers: Map<String, (List<Value>) -> Unit> = emptyMap(),
        /** Canvas only: its raw draw nodes and the frame to evaluate them in (see OwlCanvasModule). */
        val drawing: List<WNode> = emptyList(),
        val env: Env? = null,
        /**
         * Identity across renders for the renderer's reconciliation: set on the nodes a keyed `for … key k` produces
         * ([ForKey]); null nodes match by position and kind.
         */
        val key: Any? = null,
        /** `animate prop: tween(…)/spring(…)`: each animated prop's evaluated spec (see [OwlAnimSpec]). */
        val animations: Map<String, Value> = emptyMap(),
        /** Source position of the element (or component wrapper) this node came from; -1 when built by hand. */
        val origin: Int = -1,
    )

    /** The key of a node from a keyed `for` at source position [at]: [part] is its place in the item's body. */
    data class ForKey(val at: Int, val key: Value, val part: Int, val inner: Any?)

    override val budget = Budget()
    val root: Env = Env.root(this)
    private val values = arrayOfNulls<Value>(program.globals.size)
    private val letCache = HashMap<Int, Value>()
    private val timers = mutableListOf<Any>()
    private val sourceStops = mutableListOf<() -> Unit>()
    private val mainReport: (String) -> Unit = { message -> platform.post { report(message) } }
    private val http = HashMap<Int, HttpSlot>()
    private val lastSampled = HashMap<Int, Value>()
    private val triggerLast = HashMap<Int, Value>()
    private val triggerRuns = HashMap<Int, ArrayDeque<Long>>()
    private val reported = LinkedHashSet<String>()
    private var active = false
    private var inTrigger = false
    private var persistToken: Any? = null
    private var screenOpen = false

    /** Set whenever an expression reads `time`; the host's frame clock pauses while nothing does. */
    var timeRead = false

    val reports: List<String> get() = reported.toList()

    private class HttpSlot {
        var url: String? = null
        var fetchedAt = 0L
        var inFlight = false
        var timer: Any? = null
    }

    init {
        program.globals.forEachIndexed { i, global ->
            values[i] = when (global) {
                is Global.Source -> when (global.kind) {
                    "clock" -> clockNow(global)
                    "android.battery" -> platform.battery()
                    else -> Null
                }
                is Global.Sampled -> if (global.prev) Null else Lst(emptyList())
                is Global.Asset -> Str("asset:${global.name}")
                else -> null
            }
        }
        program.globals.forEachIndexed { i, global ->
            if (global is Global.State) values[i] = guarded("state ${global.name}") { budget.eval(global.init, root) }
        }
        platform.loadPersisted()?.let { text ->
            runCatching { PersistedValues.decode(program, text, platform.nowMillis() / 1000.0) }
                .getOrNull()?.forEach { (slot, value) -> values[slot] = value }
        }
    }

    // ---- Host -----------------------------------------------------------------------------

    override fun read(slot: Int): Value = when (val global = program.globals[slot]) {
        is Global.Let -> letCache[slot] ?: guarded("let ${global.name}") { budget.eval(global.value, root) }
            .also { letCache[slot] = it }
        else -> values[slot] ?: Null
    }

    override fun write(slot: Int, value: Value) {
        if (values[slot] == value) return
        values[slot] = value
        changed()
        if (program.globals[slot].let { it is Global.State && it.persist }) schedulePersist()
    }

    override fun theme(name: String): Int? = platform.theme(name)

    override fun time(): Double {
        timeRead = true
        return platform.animationTime()
    }

    override fun tile(name: String): Value = when (name) {
        "linux" -> Bool(OwlModules.runsLinux)
        else -> platform.tile(name)
    }

    override fun act(name: String, args: List<Value>) {
        when (name) {
            "refresh" -> refreshSources()
            "screen" -> if (program.screen != null) { screenOpen = true; platform.showScreen(true) }
            "close" -> if (screenOpen) { screenOpen = false; platform.showScreen(false) }
            else -> {
                if (args.firstOrNull() == Null) return
                if (inTrigger && name in FOREGROUND_ONLY) return report("$name() no se ejecuta desde un disparador")
                if (inTrigger && name in KEYBOARD_ACTIONS) return report("$name() no se ejecuta desde un disparador")
                if (!runCatching { platform.perform(name, args, inTrigger) }.getOrDefault(false)) {
                    report(if (name in LINUX_ACTIONS) "$name() necesita el entorno Linux" else "$name() aún no está disponible en Ohm")
                }
            }
        }
    }

    override fun runInto(command: String, slot: Int) {
        val accepted = runCatching { platform.runInto(command) { value -> platform.post { write(slot, value) } } }.getOrDefault(false)
        if (!accepted) report("run() necesita el entorno Linux")
    }

    /** Guarded evaluation for modules (Canvas draw ops, etc.). */
    fun eval(ev: Ev, env: Env, where: String): Value = guarded(where) { budget.eval(ev, env) }

    /** Runs a handler action for modules (onChange, onDrag…), then re-renders. */
    fun runAction(action: Action, env: Env, args: List<Value>) = run(action, env, args)

    override fun report(message: String) {
        if (reported.size < 50) reported += message.take(200)
    }

    // ---- lifecycle --------------------------------------------------------------------------

    fun start() {
        if (active) return
        active = true
        program.globals.forEachIndexed { i, global ->
            if (global is Global.Source) when (global.kind) {
                // Refresh at once: a clock resumed after being hidden must not show the stale time until the next tick.
                "clock" -> { values[i] = clockNow(global); scheduleClock(i, global) }
                "http" -> fetch(i, global, force = true)
                "android.battery" -> values[i] = platform.battery()
                else -> platform.startSource(
                    global,
                    { global.arg?.let { eval(it, root, "source ${global.name}") } ?: Null },
                    { value -> if (active) { values[i] = value; sourceUpdated() } },
                    mainReport,
                )?.let(sourceStops::add) ?: report("fuente ${global.kind} no disponible")
            }
        }
        program.triggers.forEachIndexed { i, trigger ->
            when (trigger.kind) {
                TriggerKind.EVERY -> scheduleEvery(i, trigger)
                TriggerKind.AT -> scheduleAt(i, trigger)
                else -> Unit
            }
        }
        checkTriggers(initial = true)
        changed()
    }

    fun stop() {
        if (!active) return
        active = false
        timers.forEach(platform::cancel)
        timers.clear()
        sourceStops.forEach { runCatching(it) }
        sourceStops.clear()
        http.values.forEach { slot -> slot.timer = null; slot.inFlight = false }
        persistToken?.let(platform::cancel)
        persistToken = null
        persistNow()
    }

    /** New battery reading or tile geometry from the host. */
    fun batteryChanged() {
        program.globals.forEachIndexed { i, global ->
            if (global is Global.Source && global.kind == "android.battery") values[i] = platform.battery()
        }
        sourceUpdated()
    }

    fun tapTile() {
        program.onTap?.let { run(it, root, emptyList()) }
    }

    // ---- rendering ----------------------------------------------------------------------------

    fun render(): List<Node> = expand(program.root, MAX_TILE_NODES)

    fun renderScreen(): List<Node> = expand(program.screen.orEmpty(), MAX_SCREEN_NODES)

    fun screenTitle(): String = program.screenTitle?.let { guarded("screen title") { budget.eval(it, root) }.text() }
        ?.takeIf { it.isNotBlank() } ?: program.name

    private fun expand(nodes: List<WNode>, limit: Int): List<Node> {
        letCache.clear()
        var count = 0
        fun walk(items: List<WNode>, env: Env): List<Node> = buildList {
            for (item in items) when (item) {
                is WNode.Element -> {
                    if (++count > limit) { report("demasiados elementos"); return@buildList }
                    val props = item.props.mapValues { (name, ev) -> guarded("${item.kind}.$name") { budget.eval(ev, env) } }
                    if (props["visible"]?.truthy == false) continue
                    val handlers = item.handlers.mapValues { (_, action) -> { args: List<Value> -> run(action, env, args) } }
                    val animations = if (item.animations.isEmpty()) emptyMap() else
                        item.animations.mapValues { (name, ev) -> guarded("animate $name") { budget.eval(ev, env) } }
                    if (item.kind == "Canvas") add(Node(item.kind, props, emptyList(), handlers, item.children, env, animations = animations, origin = item.pos))
                    else add(Node(item.kind, props, walk(item.children, env), handlers, animations = animations, origin = item.pos))
                }
                is WNode.If -> addAll(walk(if (guarded("if") { budget.eval(item.cond, env) }.truthy) item.then else item.orElse, env))
                is WNode.Lets -> addAll(walk(item.children, env.lets(item.values)))
                is WNode.For -> {
                    val list = Builtins.iterable(guarded("for") { budget.eval(item.list, env) }).take(MAX_LIST)
                    list.forEachIndexed { index, value ->
                        val frame = env.child(value, Num(index.toDouble()))
                        val body = walk(item.body, frame)
                        val key = item.key?.let { guarded("for key") { budget.eval(it, frame) } }
                        if (key == null) addAll(body)
                        else body.forEachIndexed { part, node -> add(node.copy(key = ForKey(item.pos, key, part, node.key))) }
                    }
                }
                is WNode.Use -> {
                    val args = Array<Any?>(item.args.size) { i -> guarded("${item.component} parameter") { budget.eval(item.args[i], env) } }
                    val inner = Env(this@OwlWidgetRuntime, root, args)
                    val body = walk(item.body, inner)
                    if (item.wrapper.isEmpty()) addAll(body) else {
                        val props = item.wrapper.mapValues { (name, ev) -> guarded("${item.component}.$name") { budget.eval(ev, env) } }
                        add(Node("Box", props, body, origin = item.pos))
                    }
                }
                else -> report("${item.javaClass.simpleName} no está disponible en Ohm")
            }
        }
        return walk(nodes, root)
    }

    // ---- actions ------------------------------------------------------------------------------

    private fun run(action: Action, env: Env, args: List<Value>) {
        val padded = List(action.params.size) { args.getOrNull(it) ?: Null }
        guarded("acción") { budget.run { action.run(env, padded) }; Null }
        changed()
    }

    // ---- sources ------------------------------------------------------------------------------

    private fun clockNow(source: Global.Source): Value = Num(floor(platform.nowMillis() / 1000.0))

    private fun scheduleClock(slot: Int, source: Global.Source) {
        if (!active) return
        val every = (max(source.every, 0.1) * 1000).toLong()
        val now = platform.nowMillis()
        val delay = every - now % every
        timers += platform.postDelayed(delay) {
            if (!active) return@postDelayed
            values[slot] = clockNow(source)
            sourceUpdated()
            scheduleClock(slot, source)
        }
    }

    private fun fetch(slot: Int, source: Global.Source, force: Boolean) {
        if (!active) return
        val state = http.getOrPut(slot) { HttpSlot() }
        val url = guarded("http url") { source.arg?.let { budget.eval(it, root) } ?: Null }
        if (url == Null) return // paused: keep the last value
        val target = url.text()
        if (!target.startsWith("https://") && !target.startsWith("http://")) return report("http: sólo URLs http(s)")
        if (source.pin != null) return report("http con certificado fijado aún no está disponible en Ohm")
        val now = platform.nowMillis()
        if (state.inFlight || (!force && target == state.url && now - state.fetchedAt < 1000)) return
        val headers = (source.headers?.let { guarded("http headers") { budget.eval(it, root) } } as? Obj)
            ?.fields.orEmpty().mapValues { it.value.text() }
        state.url = target
        state.fetchedAt = now
        state.inFlight = true
        state.timer?.let(platform::cancel)
        val timeout = source.timeout.coerceIn(1, 300) * 1000
        platform.background {
            val result = runCatching { platform.http(target, headers, timeout) }
                .getOrElse { OwlHttpResult(-1, "", it.message ?: it.javaClass.simpleName) }
            platform.post {
                state.inFlight = false
                if (!active) return@post
                val ok = result.code in 200..299
                val value: Value = when {
                    source.status -> Obj(mapOf(
                        "out" to Str(result.body), "err" to Str(result.error.orEmpty()),
                        "code" to Num(result.code.toDouble()), "ok" to Bool(ok),
                    ))
                    !ok -> values[slot] ?: Null
                    source.json -> Json.parseOrText(result.body)
                    else -> Str(result.body)
                }
                if (!ok && !source.status) report("http ${result.code}: ${result.error.orEmpty()}")
                values[slot] = value
                sourceUpdated()
                val next = if (ok || result.error == HTTP_TOO_BIG) max(source.every, 5.0) * 1000 else 30_000.0
                state.timer = platform.postDelayed(next.toLong()) { fetch(slot, source, force = true) }.also { timers += it }
            }
        }
    }

    private fun refreshSources() {
        program.globals.forEachIndexed { i, global ->
            if (global is Global.Source && global.kind == "http") fetch(i, global, force = true)
        }
        // Module sources whose handle can refresh (android.* polls, Linux commands…).
        sourceStops.toList().forEach { stop -> (stop as? OwlSourceHandle)?.let { runCatching { it.refresh() } } }
    }

    private fun sourceUpdated() {
        sample()
        changed()
    }

    private fun sample() = program.globals.forEachIndexed { i, global ->
        if (global !is Global.Sampled) return@forEachIndexed
        letCache.clear()
        val value = guarded("history") { budget.eval(global.of, root) }
        if (value == Null) return@forEachIndexed
        if (global.prev) {
            val last = lastSampled[i]
            if (last != value) { if (last != null) values[i] = last; lastSampled[i] = value }
        } else {
            val items = ((values[i] as? Lst)?.items.orEmpty() + value).takeLast(global.keep.coerceIn(2, 1000))
            values[i] = Lst(items)
        }
    }

    // ---- triggers -----------------------------------------------------------------------------

    private fun scheduleEvery(index: Int, trigger: Trigger) {
        val seconds = guarded("every") { budget.eval(trigger.expr, root) }.num() ?: return
        val delay = (max(seconds, 1.0) * 1000).toLong()
        timers += platform.postDelayed(delay) {
            if (!active) return@postDelayed
            fire(index, trigger, emptyList())
            scheduleEvery(index, trigger)
        }
    }

    private fun scheduleAt(index: Int, trigger: Trigger) {
        val at = guarded("at") { budget.eval(trigger.expr, root) }.num() ?: return
        val wait = (at * 1000).toLong() - platform.nowMillis()
        if (wait <= 0) return
        timers += platform.postDelayed(minOf(wait, 30_000L)) {
            if (!active) return@postDelayed
            if (platform.nowMillis() >= (at * 1000).toLong()) fire(index, trigger, emptyList()) else scheduleAt(index, trigger)
        }
    }

    private fun checkTriggers(initial: Boolean = false) {
        program.triggers.forEachIndexed { i, trigger ->
            when (trigger.kind) {
                TriggerKind.WHEN -> {
                    val now = Bool(guarded("when") { budget.eval(trigger.expr, root) }.truthy)
                    val before = triggerLast.put(i, now)
                    if (!initial && before == FALSE && now == TRUE) fire(i, trigger, emptyList())
                }
                TriggerKind.ON -> {
                    val now = guarded("on") { budget.eval(trigger.expr, root) }
                    if (now == Null) return@forEachIndexed
                    val before = triggerLast[i]
                    if (before == now) return@forEachIndexed
                    triggerLast[i] = now
                    if (before != null || trigger.first) fire(i, trigger, listOf(now, before ?: Null))
                }
                else -> Unit
            }
        }
    }

    private fun fire(index: Int, trigger: Trigger, args: List<Value>) {
        val now = platform.nowMillis()
        val runs = triggerRuns.getOrPut(index) { ArrayDeque() }
        while (runs.isNotEmpty() && now - runs.first() >= 1000) runs.removeFirst()
        if (runs.size >= 10) return
        runs.addLast(now)
        inTrigger = true
        try { run(trigger.action, root, args) } finally { inTrigger = false }
    }

    // ---- bookkeeping --------------------------------------------------------------------------

    private var changing = false

    private fun changed() {
        letCache.clear()
        if (!active || changing) { if (!changing) platform.invalidate(); return }
        changing = true
        try {
            checkTriggers()
            program.globals.forEachIndexed { i, global ->
                if (global is Global.Source && global.kind == "http") fetch(i, global, force = false)
            }
        } finally { changing = false }
        platform.invalidate()
    }

    private fun schedulePersist() {
        if (persistToken != null || PersistedValues.slots(program).isEmpty()) return
        persistToken = platform.postDelayed(5_000L) { persistToken = null; persistNow() }
    }

    private fun persistNow() {
        val slots = PersistedValues.slots(program)
        if (slots.isEmpty()) return
        runCatching {
            platform.savePersisted(PersistedValues.encode(program, slots.map { values[it] ?: Null }, platform.nowMillis() / 1000))
        }
    }

    private inline fun guarded(where: String, block: () -> Value): Value = try {
        block()
    } catch (error: WidgetError) {
        report("$where: ${error.message}"); Null
    } catch (error: RuntimeException) {
        report("$where: ${error.message ?: error.javaClass.simpleName}"); Null
    } catch (_: StackOverflowError) {
        report("$where: recursión demasiado profunda"); Null
    }

    companion object {
        const val MAX_TILE_NODES = 500
        const val MAX_SCREEN_NODES = 1000
        const val MAX_LIST = 1000
        const val HTTP_TOO_BIG = "response too big"
        /** Actions that start activities: not from a trigger, only from the user's own tap. */
        val FOREGROUND_ONLY = setOf("url", "open", "androidApp", "share", "settings", "ask", "sound", "web", "terminal", "app")
        val KEYBOARD_ACTIONS = setOf("pressKey", "typeText", "latch", "pickImages")
        val LINUX_ACTIONS = setOf("run", "terminal", "app", "ask", "pressKey", "typeText", "latch", "pickImages")
    }
}
