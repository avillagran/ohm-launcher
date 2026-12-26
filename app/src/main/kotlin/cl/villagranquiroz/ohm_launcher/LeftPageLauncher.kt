package cl.villagranquiroz.ohm_launcher

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import java.net.URLEncoder
import kotlin.math.abs

enum class LeftPageAction { NONE, OPEN_FEED, OPEN_GOOGLE_APP }

/** Pure routing for the page to the left of the first desktop. */
object LeftPagePolicy {
    private const val HORIZONTAL_DOMINANCE = 1.4f
    private const val CLOSE_FRACTION = 0.25f

    /** [blocked] covers widget editing, the drawer, menus, and touches owned by another control. */
    fun onSwipe(dx: Float, desktopIndex: Int, mode: LeftPageMode, blocked: Boolean): LeftPageAction = when {
        blocked || dx <= 0f || desktopIndex != 0 -> LeftPageAction.NONE
        mode == LeftPageMode.OHM_FEED -> LeftPageAction.OPEN_FEED
        mode == LeftPageMode.GOOGLE_APP -> LeftPageAction.OPEN_GOOGLE_APP
        else -> LeftPageAction.NONE
    }

    fun startsClosingDrag(dx: Float, dy: Float, touchSlop: Float): Boolean =
        dx < -touchSlop && abs(dx) > abs(dy) * HORIZONTAL_DOMINANCE

    /** A fling decides by direction; a slow release decides by distance. */
    fun closesOnRelease(dx: Float, velocityX: Float, width: Int, minFlingVelocity: Float): Boolean = when {
        velocityX <= -minFlingVelocity -> dx < 0f
        velocityX >= minFlingVelocity -> false
        else -> dx < -width * CLOSE_FRACTION
    }
}

/** Every hand-off from the `-1` page to Google or a browser. Failures return false, never throw. */
object LeftPageLauncher {
    const val GOOGLE_PACKAGE = "com.google.android.googlequicksearchbox"
    private const val GOOGLE_HOME = "https://www.google.com"

    fun searchUrl(query: String): String = "$GOOGLE_HOME/search?q=" + URLEncoder.encode(query, "UTF-8")

    fun openGoogleApp(context: Context): Boolean {
        val app = runCatching { context.packageManager.getLaunchIntentForPackage(GOOGLE_PACKAGE) }.getOrNull()
        return (app != null && start(context, app)) ||
            start(context, Intent(Intent.ACTION_WEB_SEARCH)) ||
            openWeb(context, GOOGLE_HOME)
    }

    fun search(context: Context, query: String): Boolean {
        val intent = Intent(Intent.ACTION_WEB_SEARCH)
            .setPackage(GOOGLE_PACKAGE)
            .putExtra(SearchManager.QUERY, query)
        return start(context, intent) || openWeb(context, searchUrl(query))
    }

    fun openWeb(context: Context, url: String): Boolean =
        GoogleNewsFeed.isWebLink(url) &&
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))

    /** Null when nothing on the device handles voice search. */
    fun voiceIntent(context: Context): Intent? {
        val intent = Intent(RecognizerIntent.ACTION_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        return Intent(intent).setPackage(GOOGLE_PACKAGE).takeIf { resolves(context, it) }
            ?: intent.takeIf { resolves(context, it) }
    }

    /** Null when the Google app is missing or does not ship Lens. */
    fun lensIntent(context: Context): Intent? =
        Intent(Intent.ACTION_VIEW, Uri.parse("google://lens")).setPackage(GOOGLE_PACKAGE)
            .takeIf { resolves(context, it) }

    fun start(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    private fun resolves(context: Context, intent: Intent): Boolean =
        runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)
}
