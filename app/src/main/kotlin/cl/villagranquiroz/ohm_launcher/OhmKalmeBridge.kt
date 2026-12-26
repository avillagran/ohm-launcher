package cl.villagranquiroz.ohm_launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.security.MessageDigest

/**
 * OhmBridge v1 contract constants shared between OhmLauncher (`cl.villagranquiroz.ohm_launcher`)
 * and Kalme (`cl.ggup.kalme`). Strictly zero PII crosses IPC.
 */
object OhmKalmeContract {
    const val OHM_PACKAGE = "cl.villagranquiroz.ohm_launcher"
    const val KALME_PACKAGE = "cl.ggup.kalme"

    // OhmLauncher -> Kalme (live Omarchy theme, non-PII)
    const val OHM_THEME_AUTHORITY = "$OHM_PACKAGE.theme"
    val OHM_THEME_URI: Uri = Uri.parse("content://$OHM_THEME_AUTHORITY/current")
    const val METHOD_GET_THEME = "get_theme"
    const val ACTION_THEME_CHANGED = "$OHM_PACKAGE.ACTION_THEME_CHANGED"
    const val EXTRA_THEME_JSON = "ohm_theme_json"

    // Kalme -> OhmLauncher (aggregated non-PII summary for native widget & menu)
    const val KALME_BRIDGE_AUTHORITY = "$KALME_PACKAGE.ohm_bridge"
    val KALME_SUMMARY_URI: Uri = Uri.parse("content://$KALME_BRIDGE_AUTHORITY/summary")
    const val METHOD_GET_SUMMARY = "get_summary"
    const val ACTION_SUMMARY_CHANGED = "$KALME_PACKAGE.ACTION_OHM_SUMMARY_CHANGED"

    // Deep-link actions (OhmLauncher -> Kalme)
    const val ACTION_OPEN_HOME = "$KALME_PACKAGE.action.OPEN_HOME"
    const val ACTION_LOOKUP_NUMBER = "$KALME_PACKAGE.action.LOOKUP_NUMBER"
    const val ACTION_OPEN_RECENT_BLOCKED = "$KALME_PACKAGE.action.OPEN_RECENT_BLOCKED"
    const val ACTION_OPEN_SETTINGS = "$KALME_PACKAGE.action.OPEN_SETTINGS"

    const val WIDGET_TYPE = "kalme_calls"
}

data class OhmThemeSnapshot(
    val themeJson: String,
    val revision: Long,
    val updatedAtMs: Long,
)

/** Strictly non-PII aggregated summary read from Kalme's OhmBridgeProvider. */
data class KalmeSummary(
    val schemaVersion: Int,
    val screeningActive: Boolean,
    val blockedToday: Int,
    val blockedWeek: Int,
    val dbVersion: String,
    val lastEventCategory: String,
    val lastEventEpochMs: Long,
)

internal object KalmeSummaryParser {
    private const val MAX_JSON_CHARS = 4_096
    private const val MAX_LABEL_CHARS = 64

    fun parse(jsonStr: String?): KalmeSummary? {
        if (jsonStr.isNullOrBlank() || jsonStr.length > MAX_JSON_CHARS) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            val schema = obj.optInt("schemaVersion", 0)
            if (schema != 1) return null
            val screeningActive = obj.optBoolean("screeningActive", false)
            val blockedToday = obj.optInt("blockedToday", 0).coerceIn(0, 999_999)
            val blockedWeek = obj.optInt("blockedWeek", 0).coerceIn(0, 999_999)
            val dbVersion = sanitizeLabel(obj.optString("dbVersion", ""))
            val lastEventCategory = sanitizeLabel(obj.optString("lastEventCategory", ""))
            val lastEventEpochMs = obj.optLong("lastEventEpochMs", 0L).coerceAtLeast(0L)
            KalmeSummary(
                schemaVersion = schema,
                screeningActive = screeningActive,
                blockedToday = blockedToday,
                blockedWeek = blockedWeek,
                dbVersion = dbVersion,
                lastEventCategory = lastEventCategory,
                lastEventEpochMs = lastEventEpochMs,
            )
        }.getOrNull()
    }

    private fun sanitizeLabel(raw: String): String =
        raw.trim().filter { !it.isISOControl() }.take(MAX_LABEL_CHARS)
}

/** Pure in-memory helper for building the OhmLauncher desktop widget node for Kalme. */
internal object KalmeWidgetSpec {
    fun createNode(): JSONObject = JSONObject()
        .put("type", OhmKalmeContract.WIDGET_TYPE)
        .put("x", 0)
        .put("y", 0)
        .put("w", 8)
        .put("h", 2)
}

/**
 * Persists and broadcasts the current Omarchy theme snapshot (non-PII palette JSON only)
 * so companion modules like Kalme render with OhmLauncher's live colors on frame 1.
 */
object OhmThemeBridgeStore {
    private const val PREFS = "ohm_theme_bridge_v1"
    private const val KEY_JSON = "theme_json"
    private const val KEY_REVISION = "revision"
    private const val KEY_UPDATED_AT = "updated_at_ms"

    @Volatile
    private var cached: OhmThemeSnapshot? = null

    fun publish(context: Context, palette: OmarchyThemePalette?, nowMs: Long = System.currentTimeMillis()) {
        val json = palette?.toJson()?.toString() ?: return
        val app = context.applicationContext
        val previous = readSnapshot(app)
        if (previous != null && previous.themeJson == json) return
        val next = OhmThemeSnapshot(
            themeJson = json,
            revision = (previous?.revision ?: 0L) + 1L,
            updatedAtMs = nowMs,
        )
        cached = next
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_JSON, next.themeJson)
                .putLong(KEY_REVISION, next.revision)
                .putLong(KEY_UPDATED_AT, next.updatedAtMs)
                .apply()
        }
        notifyKalmeThemeChanged(app, next.themeJson)
    }

    fun readSnapshot(context: Context): OhmThemeSnapshot? {
        cached?.let { return it }
        return runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_JSON, null)?.takeIf { it.isNotBlank() }
                ?: OmarchyUiTheme.currentPalette?.toJson()?.toString()
                ?: return null
            val rev = prefs.getLong(KEY_REVISION, 1L).coerceAtLeast(1L)
            val updated = prefs.getLong(KEY_UPDATED_AT, System.currentTimeMillis())
            OhmThemeSnapshot(json, rev, updated).also { cached = it }
        }.getOrNull()
    }

    private fun notifyKalmeThemeChanged(context: Context, themeJson: String) {
        if (!KalmeBridgeClient.isInstalled(context)) return
        runCatching {
            val intent = Intent(OhmKalmeContract.ACTION_THEME_CHANGED).apply {
                setPackage(OhmKalmeContract.KALME_PACKAGE)
                putExtra(OhmKalmeContract.EXTRA_THEME_JSON, themeJson)
            }
            context.sendBroadcast(intent)
        }
    }
}

/**
 * Exported read-only ContentProvider exposing OhmLauncher's active Omarchy palette JSON.
 * Authority: cl.villagranquiroz.ohm_launcher.theme
 * Supports `call("get_theme")` and `query(content://cl.villagranquiroz.ohm_launcher.theme/current)`.
 * Contains ZERO PII — only theme name, mode, color hex values and corner radius.
 */
class OmarchyThemeProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val ctx = context ?: return null
        if (uri.lastPathSegment != "current") return null
        val snapshot = OhmThemeBridgeStore.readSnapshot(ctx) ?: return MatrixCursor(COLUMNS, 0)
        return MatrixCursor(COLUMNS, 1).apply {
            addRow(arrayOf<Any>(snapshot.themeJson, snapshot.revision, snapshot.updatedAtMs))
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        if (method != OhmKalmeContract.METHOD_GET_THEME) return null
        val snapshot = OhmThemeBridgeStore.readSnapshot(ctx) ?: return Bundle()
        return Bundle().apply {
            putString("theme_json", snapshot.themeJson)
            putLong("revision", snapshot.revision)
            putLong("updated_at_ms", snapshot.updatedAtMs)
        }
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.cl.villagranquiroz.ohm_theme"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private val COLUMNS = arrayOf("theme_json", "revision", "updated_at_ms")
    }
}

/**
 * Client for communicating with the optional companion app Kalme (`cl.ggup.kalme`).
 * Zero permissions required; degrades cleanly when Kalme is not installed.
 */
object KalmeBridgeClient {
    // Populate with Kalme's upload + Play App Signing SHA-256 fingerprints when publishing.
    // Empty allowlist permits dev/local builds while strictly checking exact package name.
    private val ALLOWED_KALME_CERT_SHA256: Set<String> = emptySet()

    fun isInstalled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                OhmKalmeContract.KALME_PACKAGE,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(OhmKalmeContract.KALME_PACKAGE, 0)
        }
        true
    }.getOrDefault(false)

    fun isAllowedKalmeCertificate(context: Context): Boolean {
        if (!isInstalled(context)) return false
        if (ALLOWED_KALME_CERT_SHA256.isEmpty()) return true
        return getPackageCertSha256(context, OhmKalmeContract.KALME_PACKAGE).any { it in ALLOWED_KALME_CERT_SHA256 }
    }

    fun getPackageCertSha256(context: Context, packageName: String): Set<String> = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty()
        }
        val md = MessageDigest.getInstance("SHA-256")
        sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString(":") { "%02X".format(it) }
        }.toSet()
    }.getOrDefault(emptySet())

    fun fetchSummary(context: Context): KalmeSummary? {
        if (!isAllowedKalmeCertificate(context)) return null
        // 1. Fast ContentResolver.call("get_summary")
        runCatching {
            val bundle = context.contentResolver.call(
                OhmKalmeContract.KALME_SUMMARY_URI,
                OhmKalmeContract.METHOD_GET_SUMMARY,
                null,
                null,
            )
            val json = bundle?.getString("summary_json")
            KalmeSummaryParser.parse(json)?.let { return it }
        }
        // 2. Fallback ContentResolver.query()
        runCatching {
            context.contentResolver.query(OhmKalmeContract.KALME_SUMMARY_URI, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex("summary_json")
                    if (idx >= 0) {
                        KalmeSummaryParser.parse(cursor.getString(idx))?.let { return it }
                    }
                }
            }
        }
        return null
    }

    fun launchAction(context: Context, action: String): Boolean {
        if (!isInstalled(context)) return false
        val themeJson = OhmThemeBridgeStore.readSnapshot(context)?.themeJson
            ?: OmarchyUiTheme.currentPalette?.toJson()?.toString()
        val intent = Intent(action).apply {
            setPackage(OhmKalmeContract.KALME_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!themeJson.isNullOrBlank()) {
                putExtra(OhmKalmeContract.EXTRA_THEME_JSON, themeJson)
            }
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            // Fallback to default launch intent if action filter wasn't matched on older Kalme build
            runCatching {
                val fallback = context.packageManager.getLaunchIntentForPackage(OhmKalmeContract.KALME_PACKAGE)
                    ?: return false
                fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!themeJson.isNullOrBlank()) {
                    fallback.putExtra(OhmKalmeContract.EXTRA_THEME_JSON, themeJson)
                }
                context.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }
}

/**
 * Native Omarchy-styled desktop widget for Kalme (`type = "kalme_calls"`).
 * Renders zero-PII call screening status & blocked counters with quick actions.
 */
internal class KalmeDesktopWidgetView(
    context: Context,
    private val installed: Boolean,
    private val summary: KalmeSummary?,
    private val onAction: (String) -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).toInt()
    private fun dpF(value: Float): Float = value * density

    init {
        orientation = VERTICAL
        val bg = OmarchyUiTheme.color("background", 0xFF1A1B26.toInt())
        val fg = OmarchyUiTheme.color("foreground", 0xFFC0CAF5.toInt())
        val muted = OmarchyUiTheme.readableMuted(bg, fg)
        val border = OmarchyUiTheme.borderColor(bg, fg)
        val accent = OmarchyUiTheme.owlColor("accent")
        val green = OmarchyUiTheme.owlColor("green")
        val yellow = OmarchyUiTheme.owlColor("yellow")
        val square = OmarchyUiTheme.currentPalette?.hasSquareCorners == true
        val radius = if (square) 0f else dpF(12f)

        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor((bg and 0x00FFFFFF) or (0xDC shl 24))
            setStroke(dp(1).coerceAtLeast(1), border)
        }
        clipToOutline = true
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        setPadding(dp(12), dp(10), dp(12), dp(10))

        // Header row: Kalme + status badge
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "Kalme · Escudo"
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val statusColor = when {
            !installed -> muted
            summary?.screeningActive == true -> green
            else -> yellow
        }
        val statusLabel = when {
            !installed -> "No instalada"
            summary?.screeningActive == true -> "Activo"
            else -> "Activar"
        }
        val pill = TextView(context).apply {
            text = statusLabel
            setTextColor(statusColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(dp(7), dp(2), dp(7), dp(2))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = if (square) 0f else dpF(8f)
                setColor((statusColor and 0x00FFFFFF) or (0x24 shl 24))
                setStroke(dp(1).coerceAtLeast(1), (statusColor and 0x00FFFFFF) or (0x66 shl 24))
            }
        }
        header.addView(title)
        header.addView(pill)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Body metrics row (strictly non-PII)
        val metrics = TextView(context).apply {
            text = when {
                !installed -> "Instala Kalme para filtrar spam e identificar llamadas"
                summary == null -> "Toca para sincronizar estado con Kalme"
                else -> buildString {
                    append("Hoy: ${summary.blockedToday}  ·  Semana: ${summary.blockedWeek}")
                    if (summary.lastEventCategory.isNotBlank()) {
                        append("  ·  ${summary.lastEventCategory}")
                    }
                }
            }
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(5), 0, dp(6))
        }
        addView(metrics, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Quick action chips when Kalme is installed
        if (installed) {
            val actions = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun chip(label: String, action: String, highlight: Boolean): View = TextView(context).apply {
                text = label
                setTextColor(if (highlight) accent else fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = if (square) 0f else dpF(8f)
                    val base = if (highlight) accent else fg
                    setColor((base and 0x00FFFFFF) or (0x1C shl 24))
                    setStroke(dp(1).coerceAtLeast(1), (base and 0x00FFFFFF) or (0x4D shl 24))
                }
                setOnClickListener { onAction(action) }
            }
            actions.addView(
                chip("Buscar número", OhmKalmeContract.ACTION_LOOKUP_NUMBER, highlight = true),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                },
            )
            actions.addView(
                chip("Bloqueadas", OhmKalmeContract.ACTION_OPEN_RECENT_BLOCKED, highlight = false),
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
            )
            addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setOnClickListener { onAction(OhmKalmeContract.ACTION_OPEN_HOME) }
        }
    }
}
