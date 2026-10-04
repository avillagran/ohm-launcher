package cl.villagranquiroz.ohm_launcher

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service that monitors the global system clipboard and pushes new
 * text clips to the connected Omarchy peer PC (PUT /omarchy/clipboard). This
 * lets the user copy text in any other app and have it synced to the desktop
 * without returning to the launcher. A current process-local permit requires
 * an acknowledged HTTP connection plus the user's peer-specific opt-in.
 * An Intent alone cannot authorize monitoring; no current clip is read at start.
 */
@SuppressLint("ForegroundServiceType") // Full manifest declares dataSync; Play removes this service.
class ClipboardMonitorService : Service() {

    private val gate = OmarchyClipboardPermits.gate
    private var listening = false
    private var lastClip: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val permit = gate.permit ?: return@OnPrimaryClipChangedListener
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) return@OnPrimaryClipChangedListener
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip ?: return@OnPrimaryClipChangedListener
        if (clip.itemCount == 0) return@OnPrimaryClipChangedListener
        val text = clip.getItemAt(0).text?.toString() ?: return@OnPrimaryClipChangedListener
        if (!gate.isCurrent(permit) || text == lastClip) return@OnPrimaryClipChangedListener
        lastClip = text
        scope.launch {
            if (gate.isCurrent(permit)) OmarchyPeerClient().sendText(permit.peer, text)
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForeground(NOTIF_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (BuildConfig.PLAY_STORE_DISTRIBUTION || gate.permit == null || intent == null ||
            intent.getBooleanExtra("stop", false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!listening) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.addPrimaryClipChangedListener(clipListener)
            listening = true
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (listening) cm.removePrimaryClipChangedListener(clipListener)
        listening = false
        lastClip = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification {
        val chanId = "ohm_clipboard"
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val chan = NotificationChannel(chanId, "Omarchy Clipboard Sync", NotificationManager.IMPORTANCE_LOW)
            mgr.createNotificationChannel(chan)
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, chanId)
            .setContentTitle("Omarchy Clipboard Sync")
            .setContentText("Copiando al portapapeles del PC")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentIntent(pi!!)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val TAG = "OhmClipboard"
        const val NOTIF_ID = 9001
    }
}
