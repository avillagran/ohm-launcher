package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.graphics.Bitmap
import dev.omalauncher.widgets.lang.*

/**
 * Stage E: OWL's `android.*` sources (media, notifications, volume, modes, alarm, sim, device, system, network, power,
 * apps, drawer, agents) and the actions that go with them (media, volume, notification, dnd, torch, notify, settings,
 * open/androidApp/appAction for app keys). Value shapes follow Omalauncher's runtime (MIT); see [OwlAndroidValues].
 *
 * Only Ohm's existing permissions are used. Media, notifications and Do Not Disturb need notification access, which
 * the user grants in Android's settings (never on Play builds): until then they deliver upstream's "not granted" shapes
 * (`available: false`). Push sources are shared between widgets and listen only while some widget reads them.
 */
internal object OwlAndroidSourcesModule : OwlModule {
    private val pushed = setOf(
        "android.media", "android.notifications", "android.volume", "android.modes", "android.alarm", "android.sim",
        "android.apps", "android.drawer",
    )

    override val sources: Set<String> = pushed + OwlAndroidPolled.kinds + "android.agents"

    private val feeds = HashMap<String, OwlAndroidFeed>()

    private fun feed(context: Context, kind: String): OwlAndroidFeed? = synchronized(feeds) {
        feeds[kind] ?: when (kind) {
            "android.media" -> OwlMediaFeed(context)
            "android.notifications" -> OwlNotificationsFeed(context)
            "android.volume" -> OwlVolumeFeed(context)
            "android.modes" -> OwlModesFeed(context)
            "android.alarm" -> OwlAlarmFeed(context)
            "android.sim" -> OwlSimFeed(context)
            "android.apps" -> OwlAndroidApps.Feed(context, drawer = false)
            "android.drawer" -> OwlAndroidApps.Feed(context, drawer = true)
            else -> null
        }?.also { feeds[kind] = it }
    }

    override fun startSource(context: Context, source: Global.Source, sourceArg: () -> Value, update: (Value) -> Unit): (() -> Unit)? {
        val app = context.applicationContext ?: context
        return when (source.kind) {
            in pushed -> feed(app, source.kind)?.subscribe(update)
            in OwlAndroidPolled.kinds -> OwlAndroidPolled.start(app, source.kind, source.every, update)
            "android.agents" -> {
                update(OwlAndroidValues.agents())
                return {}
            }
            else -> null
        }
    }

    /**
     * Actions this module owns. Called on the main thread; [fromTrigger] means a timer or trigger, which never opens an
     * activity (and never the access settings). Returning false hands the action to the next module or the core.
     */
    override fun perform(context: Context, name: String, args: List<Value>, fromTrigger: Boolean): Boolean {
        val first = args.firstOrNull()
        val arg = first.textOrNull()
        // The activity context opens screens in Ohm's task; system services and receivers want the application's.
        val app = context.applicationContext ?: context
        return when (name) {
            "media" -> arg != null && OwlMediaFeed.control(context, arg, fromTrigger)
            "notification" -> OwlNotificationsFeed.control(context, args, fromTrigger)
            "volume" -> first != null && OwlVolumeFeed.control(app, args)
            "torch" -> first != null && OwlModesFeed.torch(app, first)
            "dnd" -> first != null && OwlModesFeed.dnd(context, first, fromTrigger)
            "notify" -> OwlAndroidActions.notify(app, arg, args.getOrNull(1).textOrNull())
            // Never from a trigger (the runtime refuses it too); an unknown page is the core's.
            "settings" -> arg != null && (fromTrigger || OwlAndroidActions.settings(context, arg))
            "open", "androidApp" -> arg != null && OwlAndroidApps.open(context, arg, fromTrigger)
            "appAction" -> {
                val key = args.getOrNull(1).textOrNull()
                arg != null && key != null && OwlAndroidApps.appAction(context, arg, key, fromTrigger)
            }
            else -> false
        }
    }

    /** Hook for the image module: the bitmap behind a `media:art:N` src that `android.media`'s `art` names, null if stale. */
    fun mediaArt(src: String): Bitmap? = OwlMediaFeed.art(src)
}
