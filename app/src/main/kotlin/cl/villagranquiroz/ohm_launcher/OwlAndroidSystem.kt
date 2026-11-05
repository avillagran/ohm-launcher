package cl.villagranquiroz.ohm_launcher

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.database.ContentObserver
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Display
import dev.omalauncher.widgets.lang.Bool
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.textOrNull
import java.io.File
import java.util.Locale
import java.util.TimeZone

/** `source v = android.volume` and `volume(...)`. Shapes follow Omalauncher's runtime/Volume.kt (MIT). */
internal class OwlVolumeFeed(context: Context) : OwlAndroidFeed(context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var receiver: BroadcastReceiver? = null
    private var observer: ContentObserver? = null
    private var devices: AudioDeviceCallback? = null

    override fun start() {
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
        }
        receiver = OwlAndroidWorker.register(context, filter) { requestRefresh() }
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = requestRefresh(200)
        }.also { context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, it) }
        devices = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = requestRefresh()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = requestRefresh()
        }.also { audio?.registerAudioDeviceCallback(it, handler) }
    }

    override fun stop() {
        OwlAndroidWorker.unregister(context, receiver)
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        devices?.let { runCatching { audio?.unregisterAudioDeviceCallback(it) } }
        receiver = null; observer = null; devices = null
    }

    override fun compute(): Value {
        val audio = audio ?: return OwlAndroidValues.volume(emptyMap(), "speaker", null)
        val streams = STREAMS.mapValues { (_, stream) ->
            OwlAndroidValues.StreamLevel(audio.getStreamVolume(stream), audio.getStreamMaxVolume(stream), audio.isStreamMute(stream))
        }
        val plugged = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { d -> OUTPUTS[d.type]?.let { it to d } }
        val type = OwlAndroidValues.pickOutput(plugged.map { it.first })
        val device = plugged.firstOrNull { it.first == type }?.second
        var name = device?.productName?.toString()?.takeUnless { it == Build.MODEL }
        if (type == "bluetooth") {
            val route = runCatching {
                context.getSystemService(MediaRouter::class.java)?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            }.getOrNull()
            if (route != null && Build.VERSION.SDK_INT >= 24 && route.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH) {
                name = route.name?.toString() ?: name
            }
        }
        return OwlAndroidValues.volume(streams, type, name)
    }

    companion object {
        val STREAMS = mapOf(
            "media" to AudioManager.STREAM_MUSIC,
            "ring" to AudioManager.STREAM_RING,
            "notification" to AudioManager.STREAM_NOTIFICATION,
            "alarm" to AudioManager.STREAM_ALARM,
        )

        private val OUTPUTS = mapOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "bluetooth",
            AudioDeviceInfo.TYPE_BLE_HEADSET to "bluetooth",
            AudioDeviceInfo.TYPE_BLE_SPEAKER to "bluetooth",
            AudioDeviceInfo.TYPE_HEARING_AID to "bluetooth",
            AudioDeviceInfo.TYPE_WIRED_HEADSET to "wired",
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "wired",
            AudioDeviceInfo.TYPE_USB_HEADSET to "usb",
            AudioDeviceInfo.TYPE_USB_DEVICE to "usb",
            AudioDeviceInfo.TYPE_HDMI to "hdmi",
            AudioDeviceInfo.TYPE_DOCK to "dock",
        )

        /** volume(50) sets the level in percent; "up", "down", "mute", "unmute", "toggle"; [args]`[1]` picks the stream. */
        fun control(context: Context, args: List<Value>): Boolean {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            val stream = STREAMS[args.getOrNull(1).textOrNull() ?: "media"] ?: return true
            val command = OwlAndroidValues.volumeCommand(args.firstOrNull() ?: return false, audio.getStreamMaxVolume(stream)) ?: return true
            // Do Not Disturb refuses ringer changes: a widget tap mustn't crash the launcher over it.
            runCatching {
                when (command) {
                    is OwlAndroidValues.VolumeCommand.Level -> audio.setStreamVolume(stream, command.index, 0)
                    is OwlAndroidValues.VolumeCommand.Adjust -> audio.adjustStreamVolume(
                        stream,
                        when (command.word) {
                            "up" -> AudioManager.ADJUST_RAISE
                            "down" -> AudioManager.ADJUST_LOWER
                            "mute" -> AudioManager.ADJUST_MUTE
                            "unmute" -> AudioManager.ADJUST_UNMUTE
                            else -> AudioManager.ADJUST_TOGGLE_MUTE
                        },
                        0,
                    )
                }
            }
            return true
        }
    }
}

/** The torch: kept for the process once watched, as unregistering would lose what it's doing. From Omalauncher's runtime/Modes.kt (MIT). */
internal object OwlTorch {
    private lateinit var cameras: CameraManager
    private var flash: String? = null
    private var steps = 1
    private var defaultLevel = 1
    @Volatile var on = false
        private set
    @Volatile private var strength = 0
    private var watched = false
    val listeners = mutableSetOf<() -> Unit>()

    val available: Boolean get() = flash != null
    private val dimmable get() = Build.VERSION.SDK_INT >= 33 && steps > 1

    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId != flash) return
            on = enabled
            if (enabled && dimmable) strength = runCatching { cameras.getTorchStrengthLevel(cameraId) }.getOrDefault(0)
            synchronized(listeners) { listeners.toList() }.forEach { it() }
        }

        override fun onTorchStrengthLevelChanged(cameraId: String, newStrengthLevel: Int) {
            if (cameraId != flash) return
            strength = newStrengthLevel
            synchronized(listeners) { listeners.toList() }.forEach { it() }
        }
    }

    /** On the worker: finds the flash (the back one first) and starts following it. */
    fun watch(context: Context) {
        if (watched) return
        watched = true
        cameras = context.getSystemService(CameraManager::class.java) ?: return
        runCatching {
            val ids = cameras.cameraIdList.filter { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            flash = ids.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK } ?: ids.firstOrNull()
        }
        val id = flash ?: return
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            val info = cameras.getCameraCharacteristics(id)
            steps = info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
            defaultLevel = info.get(CameraCharacteristics.FLASH_INFO_STRENGTH_DEFAULT_LEVEL)?.takeIf { it in 1..steps } ?: steps
        }
        runCatching { cameras.registerTorchCallback(callback, OwlAndroidWorker.handler) }
    }

    private fun picked(context: Context) = prefs(context).getInt("torch", 0).takeIf { it in 1..steps } ?: defaultLevel

    /** Percent it shines at while on, or will turn on at; null where it can't be dimmed. */
    fun level(context: Context): Int? =
        if (!dimmable) null else OwlAndroidValues.torchPercent(if (on && strength > 0) strength else picked(context), steps)

    fun control(context: Context, arg: Value) {
        OwlAndroidWorker.handler.post {
            watch(context)
            // After the callback's first call, which registering queued on this looper: toggle needs the state.
            OwlAndroidWorker.handler.post {
                val id = flash ?: return@post
                val request = OwlAndroidValues.torchRequest(arg, on, if (dimmable) steps else 1) ?: return@post
                request.level?.let { prefs(context).edit().putInt("torch", it).apply() }
                runCatching {
                    if (request.on && dimmable) cameras.turnOnTorchWithStrengthLevel(id, picked(context)) else cameras.setTorchMode(id, request.on)
                }
            }
        }
    }

    fun prefs(context: Context) = context.getSharedPreferences("owl_android_modes", Context.MODE_PRIVATE)
}

/** `source m = android.modes`, `dnd(...)` and `torch(...)`. Shapes follow Omalauncher's runtime/Modes.kt (MIT). */
internal class OwlModesFeed(context: Context) : OwlAndroidFeed(context) {
    private var receiver: BroadcastReceiver? = null
    private var observer: ContentObserver? = null
    private val onTorch: () -> Unit = { requestRefresh(50) }

    override fun start() {
        val filter = IntentFilter().apply {
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        }
        receiver = OwlAndroidWorker.register(context, filter) { requestRefresh() }
        val resolver = context.contentResolver
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = requestRefresh(150)
        }.also { o ->
            for (name in listOf(Settings.Global.AIRPLANE_MODE_ON, Settings.Global.WIFI_ON, Settings.Global.BLUETOOTH_ON)) {
                resolver.registerContentObserver(Settings.Global.getUriFor(name), false, o)
            }
            for (name in listOf(Settings.System.ACCELEROMETER_ROTATION, Settings.System.SCREEN_BRIGHTNESS, Settings.System.SCREEN_BRIGHTNESS_MODE)) {
                resolver.registerContentObserver(Settings.System.getUriFor(name), false, o)
            }
        }
        synchronized(OwlTorch.listeners) { OwlTorch.listeners += onTorch }
        OwlTorch.watch(context)
    }

    override fun stop() {
        OwlAndroidWorker.unregister(context, receiver)
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        receiver = null; observer = null
        synchronized(OwlTorch.listeners) { OwlTorch.listeners -= onTorch }
    }

    private fun global(name: String) = runCatching { Settings.Global.getInt(context.contentResolver, name) }.getOrNull()
    private fun system(name: String) = runCatching { Settings.System.getInt(context.contentResolver, name) }.getOrNull()

    override fun compute(): Value {
        val audio = context.getSystemService(AudioManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        val location = context.getSystemService(LocationManager::class.java)
        val locationOn = if (Build.VERSION.SDK_INT >= 28) location?.isLocationEnabled == true
        else @Suppress("DEPRECATION") runCatching { Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE) != 0 }.getOrDefault(false)
        return OwlAndroidValues.modes(
            OwlAndroidValues.ModesInfo(
                dndAllows = dndAllows(context),
                saver = power?.isPowerSaveMode == true,
                ringer = when (audio?.ringerMode) {
                    AudioManager.RINGER_MODE_SILENT -> "silent"
                    AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                    else -> "normal"
                },
                torch = if (OwlTorch.available) OwlTorch.on else null,
                torchLevel = OwlTorch.level(context),
                airplane = global(Settings.Global.AIRPLANE_MODE_ON) == 1,
                // 2 is Wi-Fi left on in airplane mode.
                wifi = global(Settings.Global.WIFI_ON).let { it == 1 || it == 2 },
                bluetooth = global(Settings.Global.BLUETOOTH_ON) == 1,
                location = locationOn,
                rotate = system(Settings.System.ACCELEROMETER_ROTATION) == 1,
                // The system's, not Ohm's own themed configuration.
                dark = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES,
                brightness = OwlAndroidValues.brightnessPercent(system(Settings.System.SCREEN_BRIGHTNESS), maxBrightness),
                autoBrightness = system(Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
            ),
        )
    }

    companion object {
        private val maxBrightness: Int by lazy {
            val res = Resources.getSystem()
            @Suppress("DiscouragedApi")
            val id = res.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            (if (id != 0) runCatching { res.getInteger(id) }.getOrNull() else null)?.takeIf { it > 0 } ?: 255
        }

        fun dndAllows(context: Context): String = when (context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "priority"
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> "alarms"
            NotificationManager.INTERRUPTION_FILTER_NONE -> "none"
            else -> "all"
        }

        /**
         * dnd(...) through the notification listener. Without access, opens the setting that grants it (from a tap);
         * granted but not bound yet, Android's own Do Not Disturb setting. False on Play builds.
         */
        fun dnd(context: Context, arg: Value, fromTrigger: Boolean): Boolean {
            if (!OwlNotificationAccess.allowed) return false
            val listener = OwlNotificationAccess.listener(context)
            if (listener == null) {
                if (!fromTrigger) {
                    if (OwlNotificationAccess.granted(context)) OwlAndroidActions.settings(context, "dnd") else OwlNotificationAccess.openSettings(context)
                }
                return true
            }
            val request = OwlAndroidValues.dndRequest(arg, dndAllows(context) != "all") ?: return true
            val prefs = OwlTorch.prefs(context)
            if (request.remember) prefs.edit().putString("dnd", request.level).apply()
            val filter = when (OwlAndroidValues.dndFilter(request, prefs.getString("dnd", null))) {
                "all" -> NotificationListenerService.INTERRUPTION_FILTER_ALL
                "alarms" -> NotificationListenerService.INTERRUPTION_FILTER_ALARMS
                "none" -> NotificationListenerService.INTERRUPTION_FILTER_NONE
                else -> NotificationListenerService.INTERRUPTION_FILTER_PRIORITY
            }
            runCatching { listener.requestInterruptionFilter(filter) }
            // Since Android 15 an app ends only its own Do Not Disturb; one the user set stays: show Android's setting.
            if (!request.on && !fromTrigger) {
                OwlAndroidWorker.handler.postDelayed({ if (dndAllows(context) != "all") OwlAndroidActions.settings(context, "dnd") }, 500)
            }
            return true
        }

        fun torch(context: Context, arg: Value): Boolean {
            if (arg !is Bool && arg.textOrNull() == null) return false
            OwlTorch.control(context, arg)
            return true
        }
    }
}

/** `source a = android.alarm`: the next alarm any clock app set. Shapes follow Omalauncher's runtime/Alarm.kt (MIT). */
internal class OwlAlarmFeed(context: Context) : OwlAndroidFeed(context) {
    private var receiver: BroadcastReceiver? = null

    override fun start() {
        receiver = OwlAndroidWorker.register(context, IntentFilter(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)) { requestRefresh() }
    }

    override fun stop() {
        OwlAndroidWorker.unregister(context, receiver)
        receiver = null
    }

    override fun compute(): Value {
        val next = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock
        return OwlAndroidValues.alarm(next?.triggerTime, next?.showIntent?.creatorPackage)
    }
}

/** `source s = android.sim`: SIM, carrier, signal and mobile data, all of it readable without the phone permission. From Omalauncher's runtime/Sim.kt (MIT). */
internal class OwlSimFeed(context: Context) : OwlAndroidFeed(context) {
    private val telephony: TelephonyManager? = context.takeIf { it.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) }
        ?.getSystemService(TelephonyManager::class.java)
    @Volatile private var signal: Int? = null
    private var unregister: (() -> Unit)? = null
    private var observer: ContentObserver? = null

    override fun start() {
        val t = telephony ?: return
        unregister = runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                val callback = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
                    override fun onSignalStrengthsChanged(s: SignalStrength) { signal = s.level; requestRefresh() }
                    override fun onServiceStateChanged(s: ServiceState) = requestRefresh()
                }
                t.registerTelephonyCallback({ handler.post(it) }, callback)
                ({ t.unregisterTelephonyCallback(callback) })
            } else {
                // Created here, on the worker's looper, which it calls back on.
                @Suppress("DEPRECATION")
                val listener = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onSignalStrengthsChanged(s: SignalStrength) { if (Build.VERSION.SDK_INT >= 23) signal = s.level; requestRefresh() }
                    @Deprecated("Deprecated in Java")
                    override fun onServiceStateChanged(s: ServiceState?) = requestRefresh()
                }
                @Suppress("DEPRECATION")
                t.listen(listener, PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or PhoneStateListener.LISTEN_SERVICE_STATE)
                @Suppress("DEPRECATION")
                ({ t.listen(listener, PhoneStateListener.LISTEN_NONE) })
            }
        }.getOrNull()
        observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = requestRefresh()
        }.also { context.contentResolver.registerContentObserver(Settings.Global.getUriFor(MOBILE_DATA), true, it) }
    }

    override fun stop() {
        unregister?.let { runCatching(it) }
        observer?.let { context.contentResolver.unregisterContentObserver(it) }
        unregister = null; observer = null
    }

    override fun compute(): Value {
        val t = telephony
        val present = t != null && runCatching { t.simState == TelephonyManager.SIM_STATE_READY }.getOrDefault(false)
        val carrier = if (t != null && present) runCatching { t.networkOperatorName.ifBlank { t.simOperatorName } }.getOrNull() else null
        val level = if (t != null && present) signal ?: (if (Build.VERSION.SDK_INT >= 28) runCatching { t.signalStrength?.level }.getOrNull() else null) else null
        val data = runCatching { Settings.Global.getInt(context.contentResolver, MOBILE_DATA) == 1 }.getOrNull()
        val roaming = t != null && runCatching { t.isNetworkRoaming }.getOrDefault(false)
        return OwlAndroidValues.sim(t != null, present, carrier, level, data, roaming)
    }

    private companion object {
        const val MOBILE_DATA = "mobile_data"
    }
}

/** The polled sources: device (once), system, network and power (every `every` seconds). From Omalauncher's WidgetServices.kt (MIT). */
internal object OwlAndroidPolled {
    val kinds = setOf("android.device", "android.system", "android.network", "android.power")

    fun start(context: Context, kind: String, everySeconds: Double, update: (Value) -> Unit): () -> Unit {
        val handler = OwlAndroidWorker.handler
        var stopped = false
        var last: Value? = null
        val task = object : Runnable {
            override fun run() {
                if (stopped) return
                runCatching { read(context, kind) }.getOrNull()?.let { if (it != last) { last = it; update(it) } }
                if (kind != "android.device") handler.postDelayed(this, (everySeconds.coerceAtLeast(1.0) * 1000).toLong())
            }
        }
        handler.post(task)
        return { handler.post { stopped = true; handler.removeCallbacks(task) } }
    }

    fun read(context: Context, kind: String): Value? = when (kind) {
        "android.device" -> OwlAndroidValues.device(Build.MODEL, Build.MANUFACTURER, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, soc())
        "android.system" -> system(context)
        "android.network" -> OwlAndroidValues.network(
            TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes(),
            TrafficStats.getMobileRxBytes(), TrafficStats.getMobileTxBytes(), SystemClock.elapsedRealtime(),
        )
        "android.power" -> power(context)
        else -> null
    }

    private fun soc() = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeUnless { it == Build.UNKNOWN }.orEmpty() else ""

    private val maxFreq: Long? by lazy {
        (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
            runCatching { File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }.maxOrNull()
    }

    private fun system(context: Context): Value {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }
        val data = StatFs(Environment.getDataDirectory().path)
        val mode = runCatching { context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.mode }.getOrNull()
        return OwlAndroidValues.system(
            OwlAndroidValues.SystemInfo(
                kernel = System.getProperty("os.version").orEmpty(),
                uptimeSeconds = SystemClock.elapsedRealtime() / 1000,
                memTotal = memory.totalMem,
                memAvailable = memory.availMem,
                storageTotal = data.totalBytes,
                storageFree = data.availableBytes,
                soc = soc(),
                socMaker = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.takeUnless { it == Build.UNKNOWN }.orEmpty() else "",
                hardware = Build.HARDWARE,
                cores = Runtime.getRuntime().availableProcessors(),
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
                maxMhz = maxFreq?.let { it / 1000 },
                width = mode?.physicalWidth,
                height = mode?.physicalHeight,
                hz = mode?.refreshRate,
                dpi = context.resources.displayMetrics.densityDpi,
                build = Build.DISPLAY,
                codename = Build.DEVICE,
                patch = if (Build.VERSION.SDK_INT >= 23) Build.VERSION.SECURITY_PATCH else "",
                locale = Locale.getDefault().toLanguageTag(),
                timezone = TimeZone.getDefault().id,
                launcher = BuildConfig.VERSION_NAME,
                theme = null,
                apps = OwlAndroidApps.count(context),
            ),
        )
    }

    private fun power(context: Context): Value {
        val manager = context.getSystemService(BatteryManager::class.java)
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val charging = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING
        val onBattery = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) == 0
        fun property(id: Int) = manager?.getIntProperty(id)?.takeIf { it != Int.MIN_VALUE }
        fun charger(name: String) = intent?.getIntExtra(name, 0)?.takeIf { it > 0 && !onBattery }
        return OwlAndroidValues.power(
            current = OwlAndroidValues.current(property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW), charging, onBattery),
            currentAvg = OwlAndroidValues.current(property(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE), charging, onBattery),
            voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)?.takeIf { it > 0 }?.let { it / 1000.0 },
            chargeRaw = property(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
            chargeTimeMs = if (Build.VERSION.SDK_INT >= 28) manager?.computeChargeTimeRemaining() else null,
            maxChargingCurrentUa = charger("max_charging_current"),
            maxChargingVoltageUv = charger("max_charging_voltage"),
        )
    }
}
