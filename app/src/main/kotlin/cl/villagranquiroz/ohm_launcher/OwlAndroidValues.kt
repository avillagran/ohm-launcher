package cl.villagranquiroz.ohm_launcher

import dev.omalauncher.widgets.lang.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Pure value shapes for OWL's `android.*` sources and the parsing of their actions' words, kept free of
 * Android calls so they run on the JVM in tests. Field names and value shapes follow Omalauncher's
 * runtime (WidgetServices.kt, runtime/Media.kt, Notifications.kt, Volume.kt, Modes.kt, Alarm.kt, Sim.kt;
 * Simon Schubert and contributors, MIT) so store widgets read the same objects in Ohm.
 */
internal object OwlAndroidValues {
    fun num(v: Number?): Value = v?.let { Num(it.toDouble()) } ?: Null

    /** Text, or Null when missing or blank. */
    fun text(v: CharSequence?): Value = v?.toString()?.takeIf { it.isNotBlank() }?.let(::Str) ?: Null

    // ---- android.media ------------------------------------------------------------------------

    data class MediaInfo(
        val playing: Boolean,
        val title: String?,
        val artist: String?,
        val album: String?,
        val app: String,
        val packageName: String,
        /** Seconds, already advanced for the time since the player last reported it. */
        val position: Double?,
        val duration: Double?,
        val art: String?,
    )

    /** `{available, playing, …}`; without notification access only `available: false`, as upstream. */
    fun media(granted: Boolean, info: MediaInfo?): Value {
        if (info == null) return Obj(mapOf("available" to bool(granted), "playing" to FALSE))
        return Obj(
            mapOf(
                "available" to TRUE,
                "playing" to bool(info.playing),
                "title" to text(info.title),
                "artist" to text(info.artist),
                "album" to text(info.album),
                "app" to Str(info.app),
                "package" to Str(info.packageName),
                "position" to (info.position?.let { Num(Math.floor(it.coerceAtLeast(0.0))) } ?: Null),
                "duration" to (info.duration?.takeIf { it > 0 }?.let { Num(Math.floor(it)) } ?: Null),
                "art" to (info.art?.let(::Str) ?: Null),
            ),
        )
    }

    /** Position in seconds from a PlaybackState: [positionMs] plus the drift since [updatedAt] while playing. */
    fun mediaPosition(positionMs: Long, updatedAt: Long, now: Long, speed: Float, playing: Boolean): Double {
        val drift = if (playing && updatedAt > 0) (now - updatedAt) * speed else 0f
        return ((positionMs + drift) / 1000.0).coerceAtLeast(0.0)
    }

    // ---- android.notifications ------------------------------------------------------------------

    data class NotificationAction(val title: String, val reply: Boolean)

    data class NotificationInfo(
        val key: String,
        val app: String,
        val packageName: String,
        /** "work" for another profile, null for Ohm's own. */
        val profile: String?,
        val title: String?,
        val text: String?,
        val postTime: Long,
        val clearable: Boolean,
        /** Ongoing, foreground-service or group-summary: upstream hides these. */
        val hidden: Boolean,
        val actions: List<NotificationAction>,
    )

    const val MAX_NOTIFICATIONS = 50

    /** What a widget lists: not ongoing ones or group headers, and only those with a title or text; newest first. */
    fun shownNotifications(all: List<NotificationInfo>): List<NotificationInfo> =
        all.filter { !it.hidden && (!it.title.isNullOrBlank() || !it.text.isNullOrBlank()) }.sortedByDescending { it.postTime }

    /** `{available, count, items}`; `available: false` and no items without notification access. */
    fun notifications(available: Boolean, all: List<NotificationInfo>): Value {
        val shown = if (available) shownNotifications(all) else emptyList()
        val items = shown.take(MAX_NOTIFICATIONS).map { n ->
            Obj(
                mapOf(
                    "key" to Str(n.key),
                    "app" to Str(n.app),
                    "package" to Str(n.packageName),
                    "profile" to (n.profile?.let(::Str) ?: Null),
                    "icon" to Str("app:" + n.packageName + (n.profile?.let { "@$it" } ?: "")),
                    "title" to Str(n.title?.takeIf { it.isNotBlank() }.orEmpty()),
                    "text" to Str(n.text?.takeIf { it.isNotBlank() }.orEmpty()),
                    "time" to Num(Math.floor(n.postTime / 1000.0)),
                    "clearable" to bool(n.clearable),
                    "actions" to Lst(n.actions.map { Obj(mapOf("title" to Str(it.title), "reply" to bool(it.reply))) }),
                ),
            )
        }
        return Obj(mapOf("available" to bool(available), "count" to Num(shown.size.toDouble()), "items" to Lst(items)))
    }

    /** A snooze of [seconds], from a minute to a week, in ms; null for none. */
    fun snoozeMs(seconds: Double?): Long? =
        seconds?.takeIf { it > 0 }?.coerceIn(60.0, 7 * 24 * 3600.0)?.let { (it * 1000).toLong() }

    // ---- android.volume ---------------------------------------------------------------------------

    data class StreamLevel(val now: Int, val max: Int, val muted: Boolean)

    /** The stream words volume(level, name) takes, as owl's VOLUME_STREAMS. */
    val VOLUME_STREAMS = listOf("media", "ring", "notification", "alarm")

    fun streamFields(s: StreamLevel): Map<String, Value> {
        val max = s.max.coerceAtLeast(1)
        return mapOf(
            "level" to Num((s.now * 100.0 / max).roundToInt().toDouble()),
            "muted" to bool(s.muted),
            "steps" to Num(max.toDouble()),
        )
    }

    /** The media stream's fields at the top, the others under their names, and where the sound goes. */
    fun volume(streams: Map<String, StreamLevel>, outputType: String, outputName: String?): Value {
        val media = streams["media"] ?: StreamLevel(0, 1, false)
        val others = streams.filterKeys { it != "media" }.mapValues { (_, s) -> Obj(streamFields(s)) }
        val output = Obj(mapOf("type" to Str(outputType), "name" to text(outputName)))
        return Obj(streamFields(media) + others + ("output" to output))
    }

    /** Output type words by preference, as Android routes media; "speaker" when none is plugged in. */
    val OUTPUT_ORDER = listOf("bluetooth", "wired", "usb", "hdmi", "dock")

    fun pickOutput(types: List<String>): String = types.minByOrNull { OUTPUT_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } } ?: "speaker"

    sealed interface VolumeCommand {
        data class Level(val index: Int) : VolumeCommand
        data class Adjust(val word: String) : VolumeCommand
    }

    /** volume(50) → a stream index of [max]; "up", "down", "mute", "unmute", "toggle" → an adjustment; else null. */
    fun volumeCommand(arg: Value, max: Int): VolumeCommand? {
        if (arg is Num || (arg is Str && arg.num() != null)) {
            val level = arg.num() ?: return null
            return VolumeCommand.Level((level / 100 * max).roundToInt().coerceIn(0, max))
        }
        val word = arg.toString()
        return if (word in setOf("up", "down", "mute", "unmute", "toggle")) VolumeCommand.Adjust(word) else null
    }

    // ---- android.modes ----------------------------------------------------------------------------

    data class ModesInfo(
        /** "all", "priority", "alarms" or "none". */
        val dndAllows: String,
        val saver: Boolean,
        /** "normal", "vibrate" or "silent". */
        val ringer: String,
        /** Null on a phone without a flash. */
        val torch: Boolean?,
        /** Percent, null when the torch can't be dimmed. */
        val torchLevel: Int?,
        val airplane: Boolean,
        val wifi: Boolean,
        val bluetooth: Boolean,
        val location: Boolean,
        val rotate: Boolean,
        val dark: Boolean,
        val brightness: Int?,
        val autoBrightness: Boolean,
    )

    fun modes(m: ModesInfo): Value = Obj(
        mapOf(
            "dnd" to bool(m.dndAllows != "all"),
            "dndAllows" to Str(m.dndAllows),
            "saver" to bool(m.saver),
            "ringer" to Str(m.ringer),
            "torch" to (m.torch?.let(::bool) ?: Null),
            "torchLevel" to num(m.torchLevel),
            "airplane" to bool(m.airplane),
            "wifi" to bool(m.wifi),
            "bluetooth" to bool(m.bluetooth),
            "location" to bool(m.location),
            "rotate" to bool(m.rotate),
            "dark" to bool(m.dark),
            "brightness" to num(m.brightness),
            "autoBrightness" to bool(m.autoBrightness),
        ),
    )

    /** Settings brightness (0..[max]) in percent. */
    fun brightnessPercent(raw: Int?, max: Int): Int? = raw?.let { (it.coerceIn(0, max) * 100.0 / max.coerceAtLeast(1)).roundToInt() }

    /** What dnd(...) asks for: [on], and the level to keep for next time ([remember]) if it named one. */
    data class DndRequest(val on: Boolean, val level: String?, val remember: Boolean)

    /**
     * dnd(true/false), "on", "off", "toggle", or "priority"/"alarms"/"none" (turn on at that level) and "all" (off).
     * "none" isn't remembered: a later plain "on" mustn't silence alarms. Null for an unknown word.
     */
    fun dndRequest(arg: Value, currentlyOn: Boolean): DndRequest? {
        if (arg is Bool) return DndRequest(arg.v, null, false)
        return when (val word = arg.toString()) {
            "on" -> DndRequest(true, null, false)
            "off", "all" -> DndRequest(false, null, false)
            "toggle" -> DndRequest(!currentlyOn, null, false)
            "priority", "alarms" -> DndRequest(true, word, true)
            "none" -> DndRequest(true, word, false)
            else -> null
        }
    }

    /** The filter word to apply for [request], given the level dnd(...) remembered last. */
    fun dndFilter(request: DndRequest, remembered: String?): String = when {
        !request.on -> "all"
        request.level == "none" -> "none"
        (request.level ?: remembered) == "alarms" -> "alarms"
        else -> "priority"
    }

    /** What torch(...) asks for: on/off, and a strength level (1..steps) to remember when it named a percent. */
    data class TorchRequest(val on: Boolean, val level: Int?)

    fun torchRequest(arg: Value, currentlyOn: Boolean, steps: Int): TorchRequest? {
        if (arg is Bool) return TorchRequest(arg.v, null)
        val percent = arg.num()
        if (percent != null) {
            val level = if (percent > 0 && steps > 1) ceil(percent.coerceAtMost(100.0) / 100 * steps).toInt().coerceIn(1, steps) else null
            return TorchRequest(percent > 0, level)
        }
        return when (arg.toString()) {
            "on" -> TorchRequest(true, null)
            "off" -> TorchRequest(false, null)
            "toggle" -> TorchRequest(!currentlyOn, null)
            else -> null
        }
    }

    fun torchPercent(level: Int, steps: Int): Int = (level * 100.0 / steps.coerceAtLeast(1)).roundToInt()

    // ---- android.alarm, android.sim, android.device, android.system, android.network, android.power --------

    fun alarm(triggerMs: Long?, app: String?): Value = Obj(
        mapOf(
            "set" to bool(triggerMs != null),
            "time" to (triggerMs?.let { Num(Math.floor(it / 1000.0)) } ?: Null),
            "app" to (app?.let(::Str) ?: Null),
        ),
    )

    fun sim(available: Boolean, present: Boolean, carrier: String?, signal: Int?, data: Boolean?, roaming: Boolean): Value = Obj(
        mapOf(
            "available" to bool(available),
            "present" to bool(present),
            "carrier" to (if (present) text(carrier) else Null),
            "signal" to (if (present) num(signal) else Null),
            "data" to (if (present) data?.let(::bool) ?: Null else Null),
            "roaming" to bool(present && roaming),
        ),
    )

    fun device(model: String, maker: String, android: String, sdk: Int, soc: String): Value = Obj(
        mapOf(
            "model" to Str(model),
            "maker" to Str(maker.replaceFirstChar { it.uppercase() }),
            "android" to Str(android),
            "sdk" to Num(sdk.toDouble()),
            "soc" to Str(soc),
        ),
    )

    data class SystemInfo(
        val kernel: String,
        val uptimeSeconds: Long,
        val memTotal: Long,
        val memAvailable: Long,
        val storageTotal: Long,
        val storageFree: Long,
        val soc: String,
        val socMaker: String,
        val hardware: String,
        val cores: Int,
        val abi: String,
        val maxMhz: Long?,
        val width: Int?,
        val height: Int?,
        val hz: Float?,
        val dpi: Int,
        val build: String,
        val codename: String,
        val patch: String,
        val locale: String,
        val timezone: String,
        val launcher: String,
        val theme: String?,
        val apps: Int,
    )

    fun system(s: SystemInfo): Value = Obj(
        mapOf(
            "kernel" to Str(s.kernel),
            "uptime" to num(s.uptimeSeconds),
            "memory" to Obj(mapOf("total" to num(s.memTotal), "used" to num(s.memTotal - s.memAvailable), "available" to num(s.memAvailable))),
            "storage" to Obj(mapOf("total" to num(s.storageTotal), "used" to num(s.storageTotal - s.storageFree), "free" to num(s.storageFree))),
            "cpu" to Obj(
                mapOf(
                    "soc" to Str(s.soc),
                    "maker" to Str(s.socMaker),
                    "hardware" to Str(s.hardware),
                    "cores" to num(s.cores),
                    "abi" to Str(s.abi),
                    "maxMhz" to num(s.maxMhz),
                ),
            ),
            "display" to Obj(
                mapOf(
                    "width" to num(s.width),
                    "height" to num(s.height),
                    "hz" to (s.hz?.let { Num(it.roundToInt().toDouble()) } ?: Null),
                    "dpi" to num(s.dpi),
                ),
            ),
            "build" to Str(s.build),
            "codename" to Str(s.codename),
            "patch" to Str(s.patch),
            "locale" to Str(s.locale),
            "timezone" to Str(s.timezone),
            "launcher" to Str(s.launcher),
            "theme" to (s.theme?.let(::Str) ?: Null),
            "apps" to num(s.apps),
        ),
    )

    /** Byte counters: -1 (TrafficStats.UNSUPPORTED) is null. */
    fun network(rx: Long, tx: Long, mobileRx: Long, mobileTx: Long, uptimeMs: Long): Value {
        fun bytes(v: Long) = if (v < 0) Null else Num(v.toDouble())
        return Obj(
            mapOf(
                "rx" to bytes(rx),
                "tx" to bytes(tx),
                "mobileRx" to bytes(mobileRx),
                "mobileTx" to bytes(mobileTx),
                "uptime" to Num(uptimeMs / 1000.0),
            ),
        )
    }

    /** µA/µAh from most phones, mA/mAh from some: a smaller number than 20 000 is already milli. */
    fun milli(v: Int): Double = if (abs(v) < 20_000) v.toDouble() else v / 1000.0

    /** Into the battery is positive; some phones report the other sign, which the direction it must flow shows. */
    fun current(raw: Int?, charging: Boolean, onBattery: Boolean): Int? =
        raw?.let(::milli)?.let { if ((charging && it < 0) || (onBattery && it > 0)) -it else it }?.roundToInt()

    fun power(
        current: Int?,
        currentAvg: Int?,
        voltage: Double?,
        chargeRaw: Int?,
        chargeTimeMs: Long?,
        maxChargingCurrentUa: Int?,
        maxChargingVoltageUv: Int?,
    ): Value = Obj(
        mapOf(
            "current" to num(current),
            "currentAvg" to num(currentAvg),
            "watts" to num(if (current != null && voltage != null) Math.round(current * voltage / 10.0) / 100.0 else null),
            "charge" to num(chargeRaw?.takeIf { it > 0 }?.let { milli(it).roundToInt() }),
            "chargeTime" to num(chargeTimeMs?.takeIf { it >= 0 }?.let { it / 1000 }),
            "maxCurrent" to num(maxChargingCurrentUa?.takeIf { it > 0 }?.let { (it / 1000.0).roundToInt() }),
            "maxVoltage" to num(maxChargingVoltageUv?.takeIf { it > 0 }?.let { Math.round(it / 100_000.0) / 10.0 }),
        ),
    )

    // ---- android.apps, android.drawer, android.agents ---------------------------------------------

    data class AppInfo(val label: String, val packageName: String, val activity: String, val system: Boolean) {
        /** Upstream's key in Ohm's own profile: the component's short form, `pkg/.Activity`. */
        val key: String get() = shortComponent(packageName, activity)
    }

    /** ComponentName.flattenToShortString without Android. */
    fun shortComponent(pkg: String, cls: String): String =
        if (cls.startsWith("$pkg.") && cls.length > pkg.length + 1) "$pkg/${cls.substring(pkg.length)}" else "$pkg/$cls"

    /** The package and class a key from [shortComponent] (optionally `a:`-prefixed, as the drawer's) names; null otherwise. */
    fun componentOf(key: String): Pair<String, String>? {
        val k = key.removePrefix("a:").substringBefore('@')
        val pkg = k.substringBefore('/', "")
        val cls = k.substringAfter('/', "")
        if (!JAVA_NAME.matches(pkg) || !JAVA_NAME.matches(cls.removePrefix(".").removePrefix("$"))) return null
        return pkg to (if (cls.startsWith(".")) pkg + cls else cls)
    }

    /** A dotted Java name (package or class): what a component key holds, unlike a URL or a label. */
    private val JAVA_NAME = Regex("[A-Za-z_][A-Za-z0-9_$]*(\\.[A-Za-z_][A-Za-z0-9_$]*)*")

    fun apps(list: List<AppInfo>): Value = Lst(
        list.take(MAX_LIST).map { app ->
            Obj(
                mapOf(
                    "key" to Str(app.key),
                    "name" to Str(app.label),
                    "package" to Str(app.packageName),
                    "component" to Str(app.key),
                    "profile" to Null,
                    "system" to bool(app.system),
                    "icon" to Str("app:${app.packageName}"),
                    "score" to Num(0.0),
                    "last" to Null,
                ),
            )
        },
    )

    /**
     * The words appAction(word, key) does for an Android app in Ohm: its info screen. Ohm can't pin from a widget,
     * and uninstalling directly would need a permission it doesn't hold (the info screen offers it instead).
     */
    @Suppress("UNUSED_PARAMETER")
    fun appActions(app: AppInfo): List<String> = listOf("info")

    fun drawer(list: List<AppInfo>): Value = Obj(
        mapOf(
            "apps" to Lst(
                list.take(MAX_LIST).map { app ->
                    val key = "a:" + app.key
                    Obj(
                        mapOf(
                            "key" to Str(key),
                            "kind" to Str("android"),
                            "name" to Str(app.label),
                            "label" to Str(app.label),
                            "icon" to Str("icon:$key"),
                            "hasIcon" to TRUE,
                            "initials" to Str(initials(app.label)),
                            "profile" to Null,
                            "alias" to Null,
                            "paused" to FALSE,
                            "actions" to Lst(appActions(app).map(::Str)),
                            "score" to Num(0.0),
                            "last" to Null,
                        ),
                    )
                },
            ),
            // Ohm has no Linux guest of its own.
            "linux" to Str("missing"),
            "monochrome" to FALSE,
            "work" to Null,
            "updates" to Num(0.0),
        ),
    )

    /** Ohm installs no Linux coding agents: none is the default and none is installed. */
    fun agents(): Value = Obj(mapOf("default" to Null, "installed" to Lst(emptyList())))

    private val NON_ALNUM = Regex("[^A-Za-z0-9]+")

    fun initials(name: String): String {
        val words = name.split(NON_ALNUM).filter { it.isNotEmpty() }
        return when {
            words.size >= 2 -> "${words[0][0]}${words[1][0]}".uppercase()
            words.isNotEmpty() -> words[0].take(2).replaceFirstChar(Char::uppercase)
            else -> "?"
        }
    }

    const val MAX_LIST = 1000
}
