package cl.villagranquiroz.ohm_launcher

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.num
import dev.omalauncher.widgets.lang.textOrNull

/**
 * Notification access through [OhmNotificationListenerService]: Android needs it before an app may see other apps'
 * media sessions, list notifications or switch Do Not Disturb. Play builds use the listener only for o3 jobs
 * ([DistributionPolicy.allowNotificationAccess]), so there widgets always see the "not granted" shapes.
 */
internal object OwlNotificationAccess {
    private val policy = DistributionPolicy(BuildConfig.PLAY_STORE_DISTRIBUTION)
    val allowed: Boolean get() = policy.allowNotificationAccess

    fun component(context: Context) = ComponentName(context, OhmNotificationListenerService::class.java)

    fun granted(context: Context): Boolean {
        if (!allowed) return false
        val component = component(context)
        return runCatching {
            if (Build.VERSION.SDK_INT >= 27) {
                context.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component)
            } else {
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                    .split(':').any { ComponentName.unflattenFromString(it) == component }
            }
        }.getOrDefault(false)
    }

    /** The bound listener, only where widgets may use it. */
    fun listener(context: Context): OhmNotificationListenerService? =
        OhmNotificationListenerService.instance?.takeIf { granted(context) }

    /** The setting that grants access, straight to Ohm's switch where the phone has it. */
    fun openSettings(context: Context) {
        if (!allowed) return
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 30) {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(context).flattenToString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(detail) }.isSuccess) return
        }
        runCatching { context.startActivity(list) }
    }

    /** Sends one of another app's intents from Ohm, in front: since Android 14 the sender has to lend its right to start activities. */
    fun send(context: Context, intent: PendingIntent?, fill: Intent? = null): Boolean {
        intent ?: return false
        val options = if (Build.VERSION.SDK_INT >= 34) {
            val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
            else @Suppress("DEPRECATION") ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
        } else null
        return runCatching { intent.send(context, 0, fill, null, null, null, options) }.isSuccess
    }

    /** Ohm's listener broadcasts this as notifications come and go and as it binds or unbinds. */
    val changed = IntentFilter(O3JobNotifications.ACTION_CHANGED)
}

/** `source m = android.media` and `media(...)`: what's playing, through the active media sessions. Shapes follow Omalauncher's runtime/Media.kt (MIT). */
internal class OwlMediaFeed(context: Context) : OwlAndroidFeed(context) {
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val component = OwlNotificationAccess.component(context)
    private var current: MediaController? = null
    private var listening = false
    private var wasGranted = false

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = requestRefresh(50)
        override fun onMetadataChanged(metadata: MediaMetadata?) = requestRefresh(50)
        override fun onSessionDestroyed() = requestRefresh(50)
    }
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener {
        rebind(controller())
        requestRefresh(50)
    }
    private val ticker = object : Runnable {
        override fun run() {
            val granted = OwlNotificationAccess.granted(context)
            if (granted != wasGranted) {
                wasGranted = granted
                listen()
            }
            if (listening) rebind(controller())
            refresh()
            // Every second while playing, for the position; else only to notice access or a session starting.
            handler.postDelayed(this, if (playing(current)) 1000 else 5000)
        }
    }

    override fun start() {
        wasGranted = OwlNotificationAccess.granted(context)
        listen()
        handler.postDelayed(ticker, 1000)
    }

    override fun stop() {
        handler.removeCallbacks(ticker)
        current?.let { runCatching { it.unregisterCallback(callback) } }
        current = null
        if (listening) runCatching { sessions?.removeOnActiveSessionsChangedListener(sessionsChanged) }
        listening = false
    }

    private fun listen() {
        if (listening || !wasGranted || sessions == null) return
        listening = runCatching { sessions.addOnActiveSessionsChangedListener(sessionsChanged, component, handler) }.isSuccess
        rebind(controller())
    }

    private fun rebind(next: MediaController?) {
        if (next?.sessionToken == current?.sessionToken) return
        current?.let { runCatching { it.unregisterCallback(callback) } }
        current = next
        next?.let { runCatching { it.registerCallback(callback, handler) } }
    }

    private fun controller(prefer: MediaSession.Token? = null): MediaController? = Companion.controller(context, prefer)

    override fun compute(): Value {
        val granted = OwlNotificationAccess.granted(context)
        val c = if (granted) controller() else null
        shown = c?.sessionToken
        if (c == null) return OwlAndroidValues.media(granted, null)
        val m = c.metadata
        val s = c.playbackState
        val playing = playing(c)
        val position = s?.let { OwlAndroidValues.mediaPosition(it.position, it.lastPositionUpdateTime, SystemClock.elapsedRealtime(), it.playbackSpeed, playing) }
        val duration = m?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 }?.let { it / 1000.0 }
        fun text(key: String) = m?.getString(key)?.takeIf { it.isNotBlank() }
        val bitmap = m?.let {
            it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }
        // A fresh Bitmap each read: keep the id while the track and the art's size stay, so the image doesn't flicker.
        val artKey = bitmap?.let { b ->
            listOf(c.packageName, text(MediaMetadata.METADATA_KEY_MEDIA_ID), text(MediaMetadata.METADATA_KEY_TITLE),
                text(MediaMetadata.METADATA_KEY_ARTIST), text(MediaMetadata.METADATA_KEY_ALBUM), b.width, b.height)
        }
        if (artKey != artTrack) {
            artTrack = artKey
            art = bitmap?.let { "media:art:${++artSerial}" to it }
        }
        return OwlAndroidValues.media(
            true,
            OwlAndroidValues.MediaInfo(
                playing = playing,
                title = text(MediaMetadata.METADATA_KEY_TITLE) ?: text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
                artist = text(MediaMetadata.METADATA_KEY_ARTIST) ?: text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                album = text(MediaMetadata.METADATA_KEY_ALBUM),
                app = OwlAndroidLabels.of(context, c.packageName),
                packageName = c.packageName,
                position = position,
                duration = duration,
                art = art?.first,
            ),
        )
    }

    companion object {
        /** The session widgets were last shown, which media(...) controls while it's still active. */
        @Volatile private var shown: MediaSession.Token? = null

        /** The current track's art by the id widgets see in `art`. */
        @Volatile private var art: Pair<String, Bitmap>? = null
        private var artTrack: List<Any?>? = null
        private var artSerial = 0

        fun art(src: String): Bitmap? = art?.takeIf { it.first == src }?.second

        fun clearArtCache() {
            art = null
            artTrack = null
        }

        private fun playing(c: MediaController?) = c?.playbackState?.state == PlaybackState.STATE_PLAYING

        /** [prefer] while it's active, else the one playing, else the most recent; null without access. */
        fun controller(context: Context, prefer: MediaSession.Token? = null): MediaController? {
            if (!OwlNotificationAccess.granted(context)) return null
            val sessions = context.getSystemService(MediaSessionManager::class.java) ?: return null
            val all = runCatching { sessions.getActiveSessions(OwlNotificationAccess.component(context)) }.getOrNull().orEmpty()
            return prefer?.let { t -> all.firstOrNull { it.sessionToken == t } }
                ?: all.firstOrNull { playing(it) } ?: all.firstOrNull()
        }

        /** The app whose sound settings("output") moves, null without one. */
        fun playingPackage(context: Context): String? = controller(context)?.packageName

        private val starting = setOf(
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS, PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        )

        /**
         * media("toggle"/"play"/"pause"/"next"/"previous"/"open") on the session the tile shows. Without access, "open"
         * opens the setting that grants it and the rest return false, so the core falls back to media keys. Nothing
         * opens an app from a trigger.
         */
        fun control(context: Context, word: String, fromTrigger: Boolean): Boolean {
            if (word !in setOf("toggle", "play", "pause", "next", "previous", "open")) return false
            if (!OwlNotificationAccess.granted(context)) {
                if (word != "open" || !OwlNotificationAccess.allowed) return false
                if (!fromTrigger) OwlNotificationAccess.openSettings(context)
                return true
            }
            // No session: the core's media keys may still wake the last player.
            val c = controller(context, shown) ?: return word == "open"
            val t = c.transportControls
            val s = c.playbackState
            // A session in error or offering no play (YouTube without Premium in the background) ignores play(): open it instead.
            val canPlay = s?.state != PlaybackState.STATE_ERROR &&
                (s == null || s.actions and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE) != 0L)
            when (word) {
                "play" -> if (canPlay) play(context, c, fromTrigger) else if (!fromTrigger) open(context, c)
                "pause" -> t.pause()
                "toggle" -> if (playing(c)) t.pause() else if (canPlay) play(context, c, fromTrigger) else if (!fromTrigger) open(context, c)
                "next" -> t.skipToNext()
                "previous" -> t.skipToPrevious()
                "open" -> if (!fromTrigger) open(context, c)
            }
            return true
        }

        // A player frozen after a long pause waits for something to thaw it: if it hasn't started shortly after, open it.
        private fun play(context: Context, c: MediaController, fromTrigger: Boolean) {
            c.transportControls.play()
            if (fromTrigger) return
            OwlAndroidWorker.handler.postDelayed({
                if (c.playbackState?.state !in starting) open(context, c)
            }, 2000)
        }

        /** The player's own screen: the session's activity, else its media notification's tap, else its launch screen. */
        private fun open(context: Context, c: MediaController) {
            if (OwlNotificationAccess.send(context, c.sessionActivity) || OwlNotificationAccess.send(context, notificationIntent(context, c))) return
            context.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }

        private fun notificationIntent(context: Context, c: MediaController): PendingIntent? {
            val posted = OwlNotificationAccess.listener(context)?.let { runCatching { it.activeNotifications }.getOrNull() } ?: return null
            return posted.firstOrNull { sessionOf(it.notification) == c.sessionToken }?.notification?.contentIntent
        }

        private fun sessionOf(n: Notification): MediaSession.Token? = runCatching {
            if (Build.VERSION.SDK_INT >= 33) n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
            else @Suppress("DEPRECATION") n.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
        }.getOrNull()
    }
}

/** `source n = android.notifications` and `notification(...)`. Shapes follow Omalauncher's runtime/Notifications.kt (MIT). */
internal class OwlNotificationsFeed(context: Context) : OwlAndroidFeed(context) {
    private var receiver: android.content.BroadcastReceiver? = null

    override fun start() {
        receiver = OwlAndroidWorker.register(context, OwlNotificationAccess.changed) { requestRefresh(250) }
    }

    override fun stop() {
        OwlAndroidWorker.unregister(context, receiver)
        receiver = null
    }

    override fun compute(): Value {
        val listener = OwlNotificationAccess.listener(context)
        val all = listener?.let { runCatching { it.activeNotifications }.getOrNull() }.orEmpty().map { info(context, it) }
        return OwlAndroidValues.notifications(listener != null, all)
    }

    companion object {
        private const val HIDDEN = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY

        private fun title(sbn: StatusBarNotification) = sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        private fun text(sbn: StatusBarNotification) = sbn.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        private fun replies(a: Notification.Action) = a.remoteInputs.orEmpty().any { it.allowFreeFormInput }

        fun info(context: Context, sbn: StatusBarNotification) = OwlAndroidValues.NotificationInfo(
            key = sbn.key,
            app = OwlAndroidLabels.of(context, sbn.packageName),
            packageName = sbn.packageName,
            profile = if (sbn.user != Process.myUserHandle()) "work" else null,
            title = runCatching { title(sbn) }.getOrNull(),
            text = runCatching { text(sbn) }.getOrNull(),
            postTime = sbn.postTime,
            clearable = sbn.isClearable,
            hidden = sbn.notification.flags and HIDDEN != 0,
            actions = sbn.notification.actions.orEmpty().map { OwlAndroidValues.NotificationAction(it.title?.toString().orEmpty(), replies(it)) },
        )

        private fun shown(context: Context, listener: OhmNotificationListenerService): List<StatusBarNotification> {
            val all = runCatching { listener.activeNotifications }.getOrNull().orEmpty()
            val keep = OwlAndroidValues.shownNotifications(all.map { info(context, it) }).map { it.key }.toSet()
            return all.filter { it.key in keep }
        }

        /**
         * notification("open"|"dismiss"|"clear"|"action"|"reply"|"snooze"|"snoozeAll"|"unsnooze"|"unsnoozeAll", …).
         * Without access, opens the setting that grants it (from a tap). From a trigger nothing that starts an app runs.
         */
        fun control(context: Context, args: List<Value>, fromTrigger: Boolean): Boolean {
            val command = args.firstOrNull().textOrNull() ?: return false
            val key = args.getOrNull(1).textOrNull()
            val arg = args.getOrNull(2)
            val listener = OwlNotificationAccess.listener(context)
            if (listener == null) {
                if (!OwlNotificationAccess.allowed) return false
                if (!fromTrigger) OwlNotificationAccess.openSettings(context)
                return true
            }
            runCatching {
                when (command) {
                    "clear" -> listener.cancelAllNotifications()
                    "snoozeAll" -> if (Build.VERSION.SDK_INT >= 26) {
                        val ms = OwlAndroidValues.snoozeMs(key?.toDoubleOrNull()) ?: return true
                        for (sbn in shown(context, listener)) if (sbn.isClearable) runCatching { listener.snoozeNotification(sbn.key, ms) }
                    }
                    // Android has no unsnooze for apps; snoozing again for a moment replaces the time.
                    "unsnooze", "unsnoozeAll" -> if (Build.VERSION.SDK_INT >= 26) {
                        val snoozed = runCatching { listener.snoozedNotifications }.getOrNull().orEmpty()
                        for (sbn in snoozed) if (command == "unsnoozeAll" || sbn.key == key) runCatching { listener.snoozeNotification(sbn.key, 1000L) }
                    }
                    else -> {
                        val sbn = key?.let { runCatching { listener.getActiveNotifications(arrayOf(it)) }.getOrNull()?.firstOrNull() } ?: return true
                        val actions = sbn.notification.actions.orEmpty()
                        when (command) {
                            "open" -> if (!fromTrigger && OwlNotificationAccess.send(context, sbn.notification.contentIntent) &&
                                sbn.notification.flags and Notification.FLAG_AUTO_CANCEL != 0
                            ) listener.cancelNotification(sbn.key)
                            "dismiss" -> listener.cancelNotification(sbn.key)
                            "snooze" -> if (Build.VERSION.SDK_INT >= 26 && sbn.isClearable) {
                                OwlAndroidValues.snoozeMs(arg?.num())?.let { listener.snoozeNotification(sbn.key, it) }
                            }
                            "action" -> if (!fromTrigger) {
                                val action = arg?.num()?.toInt()?.let { actions.getOrNull(it) }
                                // Pressed bare, a reply button would send no text: that's "reply".
                                if (action != null && !replies(action)) OwlNotificationAccess.send(context, action.actionIntent)
                            }
                            "reply" -> if (!fromTrigger) reply(context, actions, arg.textOrNull())
                        }
                    }
                }
            }
            return true
        }

        private fun reply(context: Context, actions: Array<out Notification.Action>, text: String?) {
            if (text.isNullOrBlank()) return
            val action = actions.firstOrNull(::replies) ?: return
            val inputs = action.remoteInputs.filter { it.allowFreeFormInput }.toTypedArray()
            val fill = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            RemoteInput.addResultsToIntent(inputs, fill, Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } })
            if (Build.VERSION.SDK_INT >= 28) RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
            OwlNotificationAccess.send(context, action.actionIntent, fill)
        }
    }
}
