package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.PowerManager
import android.util.AttributeSet
import android.view.View
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

internal fun requiresTtfxRestart(previous: TtfxConfig, next: TtfxConfig): Boolean =
    previous.enabled != next.enabled ||
        previous.effect != next.effect ||
        previous.text != next.text ||
        previous.textSize != next.textSize ||
        previous.speed != next.speed ||
        previous.resolution != next.resolution

internal object TtfxRenderGeneration {
    fun isCurrent(token: Int, current: Int): Boolean = token == current
}

internal object TtfxTextLayoutPolicy {
    /** Canvas density comes from the resolution knob for every text, exactly
     *  like the Flutter reference: (160 / sqrt(resolution)).clamp(40, 120). */
    fun canvasColumns(resolution: Int): Int =
        (160.0 / kotlin.math.sqrt(resolution.coerceIn(1, 8).toDouble()))
            .roundToInt().coerceIn(40, 120)

    /** Bigger configured text wraps earlier so each line rasterizes larger
     *  instead of being crushed into a few illegible rows. */
    fun wrapChars(columns: Int, textSize: Int): Int =
        ((columns - 4) / (4 + textSize.coerceIn(1, 12) * 1.5)).toInt().coerceIn(3, 40)

    /** Rows of cell art per source line: (4 + textSize * 3), like Flutter. */
    fun targetRows(textSize: Int, lineCount: Int, canvasRows: Int): Int =
        ((4 + textSize.coerceIn(1, 12) * 3) * lineCount)
            .coerceIn(4, (canvasRows - 4).coerceAtLeast(4))
}

internal object TtfxEffectOptions {
    fun forEffect(effect: String, speed: Double): List<String> = when (effect) {
        "decrypt" -> listOf("--typing-speed", (speed * 30).toInt().coerceIn(12, 150).toString())
        else -> emptyList()
    }
}

internal object TtfxFrameRatePolicy {
    /** Upper bound for parsed and drawn frames per second, whatever the engine emits. */
    const val MAX_DISPLAY_FPS = 20

    fun frameRate(isOmarchy: Boolean, speed: Double): Int =
        if (isOmarchy) (15 * speed).toInt().coerceIn(5, 30)
        else (30 * speed).toInt().coerceIn(30, 120)

    /**
     * TTFX effects advance per engine frame, so the engine keeps its rate (same
     * animation length) and the view decimates: only the newest frame is decoded and
     * drawn at most [MAX_DISPLAY_FPS] times per second.
     */
    fun displayIntervalMillis(engineFps: Int): Long =
        1000L / engineFps.coerceIn(1, MAX_DISPLAY_FPS)
}

internal object TtfxTextRasterizer {
    /** Converts arbitrary Unicode text to centered terminal-cell artwork,
     *  porting the Flutter reference: word-wrap first so long input grows
     *  instead of crushing into a few rows, rasterize at 96 px, then
     *  downsample with terminal-cell aspect compensation (0.62 width). */
    fun render(text: String, columns: Int, rows: Int, textSize: Int): String {
        val value = text.ifBlank { "OHM" }
        val wrappedLines = wrapLines(value, TtfxTextLayoutPolicy.wrapChars(columns, textSize))
        val wrapped = wrappedLines.joinToString("\n")
        val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            this.textSize = 96f
        }
        val width = wrappedLines.maxOf { paint.measureText(it) }
            .let { kotlin.math.ceil(it).toInt().coerceIn(1, 2048) }
        val layout = android.text.StaticLayout.Builder
            .obtain(wrapped, 0, wrapped.length, paint, width)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.05f)
            .setIncludePad(false)
            .build()
        val height = layout.height.coerceIn(1, 2048)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.TRANSPARENT)
        layout.draw(canvas)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val maxRows = (rows - 4).coerceAtLeast(4)
        val maxCols = (columns - 4).coerceAtLeast(4)
        var targetRows = TtfxTextLayoutPolicy.targetRows(textSize, wrappedLines.size, rows)
        var targetCols = (targetRows * width.toDouble() / height / .62)
            .roundToInt().coerceIn(4, maxCols)
        if (targetCols >= maxCols) {
            targetRows = (maxCols * height.toDouble() * .62 / width)
                .roundToInt().coerceIn(4, maxRows)
            targetCols = (columns - 4).coerceIn(4, columns)
        }
        val art = downsample(pixels, width, height, targetRows, targetCols)
        bitmap.recycle()
        return trimCellArt(art)
    }

    private fun wrapLines(input: String, maxChars: Int): List<String> {
        val lines = mutableListOf<String>()
        for (sourceLine in input.split('\n')) {
            var remaining = sourceLine
            while (remaining.length > maxChars) {
                var cut = remaining.lastIndexOf(' ', maxChars)
                if (cut < maxChars / 2) cut = maxChars
                lines += remaining.substring(0, cut).trimEnd()
                remaining = remaining.substring(cut).trimStart()
            }
            lines += remaining
        }
        return lines
    }

    private fun downsample(
        pixels: IntArray,
        width: Int,
        height: Int,
        targetRows: Int,
        targetCols: Int,
    ): String = buildString(targetRows * (targetCols + 1)) {
        for (row in 0 until targetRows) {
            val y0 = row * height / targetRows
            val y1 = max(y0 + 1, (row + 1) * height / targetRows)
            for (col in 0 until targetCols) {
                val x0 = col * width / targetCols
                val x1 = max(x0 + 1, (col + 1) * width / targetCols)
                var alpha = 0L
                var samples = 0
                for (y in y0 until y1) {
                    val offset = y * width
                    for (x in x0 until x1) {
                        alpha += Color.alpha(pixels[offset + x])
                        samples++
                    }
                }
                val coverage = if (samples == 0) 0.0 else alpha.toDouble() / (samples * 255)
                // Binary output, like the Omarchy wordmark: only full blocks or
                // empty cells. Half-density ▓/░ cells read as a smoothing filter
                // at these block sizes and make custom text look pixelated.
                append(if (coverage > .30) '█' else ' ')
            }
            if (row + 1 < targetRows) append('\n')
        }
    }

    private fun trimCellArt(art: String): String {
        val lines = art.split('\n').toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        if (lines.isEmpty()) return art
        val leftTrim = lines.filter { it.isNotBlank() }
            .minOf { it.length - it.trimStart().length }
        return lines.joinToString("\n") { it.substring(kotlin.math.min(leftTrim, it.length)) }
    }
}

internal fun drainTtfxErrors(input: java.io.InputStream) {
    runCatching { input.bufferedReader().use { it.readText() } }
}

class NativeTtfxView @JvmOverloads constructor(
    context: Context,
    attributes: AttributeSet? = null,
    private val launchProcess: (List<String>, File) -> Process = { command, directory ->
        ProcessBuilder(command).directory(directory).redirectErrorStream(false).start()
    },
) : View(context, attributes) {
    private var executor = Executors.newSingleThreadExecutor()
    private var displayExecutor = newDisplayExecutor()
    private val generation = AtomicInteger()
    private val processLock = Any()
    private var released = false
    private var manualRenderActive = false
    private var screenReceiverRegistered = false
    private var screenInteractive = true
    @Volatile private var rendering = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            screenInteractive = intent?.action == Intent.ACTION_SCREEN_ON
            updateRendering()
        }
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.LEFT
    }
    private val blockPaint = Paint()
    private val tintHsv = FloatArray(3)
    @Volatile private var process: Process? = null
    @Volatile private var frame: TtfxFrame? = null
    @Volatile private var error: String? = null
    @Volatile private var spectrum = AudioSpectrum.SILENCE
    @Volatile private var themeAccent: Int? = null
    private var config = TtfxConfig.parse(org.json.JSONObject())
    /** Engines that draw the view manually (live wallpaper) get every new frame here. */
    var onNewFrame: (() -> Unit)? = null
    private val audioController = AudioSpectrumController(context) {
        spectrum = it
        postInvalidateOnAnimation()
    }

    fun submit(value: TtfxConfig) {
        if (config == value) return
        val mustRestart = requiresTtfxRestart(config, value)
        config = value
        contentDescription = context.getString(
            R.string.ttfx_accessibility,
            value.effect,
            value.textSize,
            value.resolution,
            value.speed,
        )
        updateRendering(restartIfActive = mustRestart)
        if (!mustRestart) invalidate()
    }

    fun refreshAudioCapture() {
        if (config.audio && rendering && isAttachedToWindow) audioController.start()
    }

    fun submitTheme(palette: OmarchyThemePalette?) {
        val defaultColor = palette
            ?.let { OmarchyDesktopTextPolicy.preferredColor(it.colors) }
            ?.let { runCatching { Color.parseColor(it) }.getOrNull() }
        themeAccent = OmarchyUiTheme.widgetTextColor(defaultColor ?: Color.WHITE).takeIf { palette != null }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!released && executor.isShutdown) executor = Executors.newSingleThreadExecutor()
        if (!released && displayExecutor.isShutdown) displayExecutor = newDisplayExecutor()
        registerScreenReceiver()
        updateRendering()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibilityLifecycleReady) updateRendering()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        // View constructors may dispatch this before subclass fields exist.
        if (visibilityLifecycleReady) updateRendering()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (visibilityLifecycleReady) updateRendering()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width > 0 && height > 0 && (width != oldWidth || height != oldHeight)) restart()
    }

    override fun onDetachedFromWindow() {
        rendering = false
        generation.incrementAndGet()
        stopProcess()
        audioController.stop()
        unregisterScreenReceiver()
        executor.shutdownNow()
        displayExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }

    /** Detiene o reanuda el render sin cambiar la config (visibilidad del wallpaper). */
    fun setRenderActive(active: Boolean) {
        manualRenderActive = active
        if (active) registerScreenReceiver() else if (!isAttachedToWindow) unregisterScreenReceiver()
        updateRendering()
    }

    /** Libera proceso y executor; obligatorio en vistas que nunca se adjuntan (wallpaper). */
    fun release() {
        released = true
        rendering = false
        generation.incrementAndGet()
        stopProcess()
        audioController.stop()
        unregisterScreenReceiver()
        executor.shutdownNow()
        displayExecutor.shutdownNow()
    }

    private fun newDisplayExecutor(): ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "ttfx-display").apply { isDaemon = true } }

    private val visibilityLifecycleReady = true

    private fun registerScreenReceiver() {
        if (released || screenReceiverRegistered) return
        screenInteractive = context.getSystemService(PowerManager::class.java)?.isInteractive != false
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            // Both actions are protected system broadcasts; no app-private permission is needed.
            @Suppress("DEPRECATION")
            context.registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        context.unregisterReceiver(screenReceiver)
    }

    private fun updateRendering(restartIfActive: Boolean = false) {
        val next = !released && config.enabled && screenInteractive &&
            (manualRenderActive || (isAttachedToWindow && isShown && windowVisibility == VISIBLE))
        val changed = next != rendering
        rendering = next
        // While the effect runs, cache it in a GPU layer: sibling animations (the
        // seconds particle clock) then composite one texture instead of replaying
        // thousands of glyph ops per vsync. Dropped when idle to free the memory.
        val layer = if (next && !manualRenderActive) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (layerType != layer) setLayerType(layer, null)
        if (next) {
            if (changed || restartIfActive) restart()
        } else if (changed || process != null) {
            generation.incrementAndGet()
            stopProcess()
        }
        if (next && config.audio && isAttachedToWindow) audioController.start() else audioController.stop()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!config.enabled) return
        val current = frame
        if (current == null) {
            error?.let {
                glyphPaint.color = 0xFFFF6B7A.toInt()
                glyphPaint.textSize = 12f * resources.displayMetrics.density * resources.configuration.fontScale
                canvas.drawText("TTFX: $it", 16f, height / 2f, glyphPaint)
            }
            return
        }
        val cellWidth = width.toFloat() / current.columns.coerceAtLeast(1)
        val cellHeight = height.toFloat() / current.rows.coerceAtLeast(1)
        val offsetX = (config.textX.toFloat() - .5f) * width
        val offsetY = (config.textY.toFloat() - .5f) * height
        canvas.save()
        canvas.translate(offsetX, offsetY)
        glyphPaint.textSize = cellHeight * .88f
        val metrics = glyphPaint.fontMetrics
        val baselineOffset = (cellHeight - metrics.bottom - metrics.top) / 2f
        val columns = current.columns
        for (row in 0 until current.rows) {
            val top = (row * cellHeight).roundToInt().toFloat()
            val bottom = ((row + 1) * cellHeight).roundToInt().toFloat()
            val rowStart = row * columns
            var column = 0
            while (column < columns) {
                val symbol = current.symbolAt(rowStart + column)
                if (symbol == null) {
                    column++
                    continue
                }
                // Snap every cell to integer pixel boundaries: fractional bounds
                // antialias against each neighbor and make the pattern look like
                // it was scaled with a smoothing filter.
                val left = (column * cellWidth).roundToInt().toFloat()
                val color = applyAudioTint(current.colorAt(rowStart + column), column, columns)
                val alpha = blockAlpha(symbol)
                if (alpha >= 0) {
                    // Snapped neighbors abut exactly, so one rect per run of equal
                    // blocks paints the same pixels with far fewer draw operations.
                    var runEnd = column + 1
                    while (runEnd < columns) {
                        val next = current.symbolAt(rowStart + runEnd)
                        if (next == null || blockAlpha(next) != alpha ||
                            applyAudioTint(current.colorAt(rowStart + runEnd), runEnd, columns) != color
                        ) break
                        runEnd++
                    }
                    blockPaint.color = color
                    blockPaint.alpha = alpha
                    val right = (runEnd * cellWidth).roundToInt().toFloat()
                    canvas.drawRect(left, top, right, bottom, blockPaint)
                    column = runEnd
                } else {
                    glyphPaint.color = color
                    canvas.drawText(symbol, left, top + baselineOffset, glyphPaint)
                    column++
                }
            }
        }
        canvas.restore()
    }

    /** Alpha for the shaded block glyphs drawn as rects, or -1 for text glyphs. */
    private fun blockAlpha(symbol: String): Int = when (symbol) {
        "█" -> 255
        "▓" -> 190
        "░" -> 105
        else -> -1
    }

    private fun applyAudioTint(source: Int, column: Int, columns: Int): Int {
        val raw = if (source == Color.TRANSPARENT) Color.WHITE else source
        val base = themeAccent?.let { OmarchyThemeColor.tint(raw, it) } ?: raw
        if (!config.audio || spectrum.volume <= 0f) return base
        val bands = spectrum.bands
        val band = bands[((column.toFloat() / columns.coerceAtLeast(1)) * bands.size)
            .toInt().coerceIn(0, bands.lastIndex)]
        val response = (config.reactivity / 5f).coerceIn(0f, 1f)
        val amount = ((spectrum.volume * .35f + band * .65f) *
            (config.intensity / 10f) * (0.35f + response * .65f)).coerceIn(0f, 1f)
        val hsv = tintHsv
        Color.colorToHSV(base, hsv)
        hsv[0] = (hsv[0] + amount * if (spectrum.beat) 24f else 10f) % 360f
        hsv[1] = (hsv[1] + amount * .2f).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] + amount * .25f).coerceIn(0f, 1f)
        return Color.HSVToColor(Color.alpha(base), hsv)
    }

    private fun restart() {
        val token = generation.incrementAndGet()
        stopProcess()
        frame = null
        error = null
        invalidate()
        if (!rendering || width <= 0 || height <= 0 || executor.isShutdown) return
        executor.execute { renderLoop(token, config) }
    }

    private fun renderLoop(token: Int, snapshot: TtfxConfig) {
        if (!rendering || !TtfxRenderGeneration.isCurrent(token, generation.get())) return
        var ownedChild: Process? = null
        try {
            val directory = File(context.filesDir, "ttfx-native").apply { mkdirs() }
            val binary = extractBinary(directory)
            val isOmarchy = snapshot.text.trim().equals("omarchy", ignoreCase = true)
            val columns = if (isOmarchy) {
                OmarchyWordmark.canvasColumns(snapshot.resolution, snapshot.textSize)
            } else {
                TtfxTextLayoutPolicy.canvasColumns(snapshot.resolution)
            }
            val cellWidth = width.toDouble() / columns
            val rows = (height / (cellWidth / .62 * 1.05)).toInt().coerceIn(12, 160)
            val inputText = if (isOmarchy) {
                OmarchyWordmark.render(columns, rows, snapshot.textSize)
            } else {
                TtfxTextRasterizer.render(snapshot.text, columns, rows, snapshot.textSize)
            }
            val input = File(directory, "input.txt").apply { writeText("$inputText\n") }
            val fps = TtfxFrameRatePolicy.frameRate(isOmarchy, snapshot.speed)
            while (generation.get() == token && !Thread.currentThread().isInterrupted) {
                if (!rendering || !TtfxRenderGeneration.isCurrent(token, generation.get())) return
                val effect = engineEffect(snapshot.effect)
                val command = buildList {
                    add("/system/bin/linker64")
                    add(binary.absolutePath)
                    addAll(listOf("--input-file", input.absolutePath))
                    addAll(listOf("--frame-rate", fps.toString()))
                    addAll(listOf("--canvas-width", columns.toString()))
                    addAll(listOf("--canvas-height", rows.toString()))
                    add("--ignore-terminal-dimensions")
                    add("--final-text-bands")
                    addAll(listOf("--anchor-canvas", "c"))
                    addAll(listOf("--anchor-text", "c"))
                    add("--parity-dump")
                    add("--pace-dump")
                    add("--reuse-canvas")
                    add("--hold-last-frame")
                    add(effect)
                    addAll(TtfxEffectOptions.forEffect(effect, snapshot.speed))
                }
                val child = launchProcess(command, directory)
                ownedChild = child
                val admitted = synchronized(processLock) {
                    if (rendering && TtfxRenderGeneration.isCurrent(token, generation.get())) {
                        process = child
                        true
                    } else false
                }
                if (!admitted) {
                    child.destroy()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && child.isAlive) child.destroyForcibly()
                    return
                }
                val stderr = Thread { drainTtfxErrors(child.errorStream) }.apply { start() }
                val reader = TtfxFrameReader(child.inputStream)
                val display = TtfxFrameDecimator(token)
                val ticker = displayExecutor.scheduleAtFixedRate(
                    { display.flush() },
                    0L,
                    TtfxFrameRatePolicy.displayIntervalMillis(fps),
                    TimeUnit.MILLISECONDS,
                )
                try {
                    while (generation.get() == token) {
                        display.offer(reader.next() ?: break)
                    }
                } finally {
                    ticker.cancel(false)
                }
                // The engine deduplicates frames, so the final one is not repeated: show it now.
                display.flush()
                val exit = child.waitFor()
                stderr.join(500)
                if (generation.get() != token) return
                if (exit != 0) error("TTFX exited with $exit")
                if (!isOmarchy) return
            }
        } catch (throwable: Throwable) {
            if (generation.get() == token) {
                error = throwable.message ?: throwable.javaClass.simpleName
                postInvalidate()
            }
        } finally {
            synchronized(processLock) { if (process === ownedChild) process = null }
        }
    }

    /** Keeps only the newest engine frame and decodes it on the display tick. */
    private inner class TtfxFrameDecimator(private val token: Int) {
        private val latest = AtomicReference<String?>(null)
        private var shown: String? = null

        fun offer(raw: String) = latest.set(raw)

        @Synchronized
        fun flush() {
            if (generation.get() != token) return
            val raw = latest.getAndSet(null) ?: return
            if (raw == shown) return
            shown = raw
            try {
                frame = TtfxFrameParser.parse(raw)
            } catch (throwable: Throwable) {
                error = throwable.message ?: throwable.javaClass.simpleName
                postInvalidate()
                return
            }
            onNewFrame?.invoke()
            postInvalidateOnAnimation()
        }
    }

    private fun extractBinary(directory: File): File {
        val asset = if (Build.SUPPORTED_ABIS.any { it == "x86_64" }) {
            "bin/ttfx-x86_64"
        } else {
            "bin/ttfx-aarch64"
        }
        val target = File(directory, "ttfx")
        val bytes = context.assets.open(asset).use { it.readBytes() }
        if (!target.exists() || target.length() != bytes.size.toLong()) target.writeBytes(bytes)
        target.setReadable(true, true)
        return target
    }

    private fun engineEffect(effect: String): String = when (effect) {
        "ttfx-matrix" -> "matrix"
        "ttfx-rain" -> "rain"
        else -> effect
    }

    private fun stopProcess() {
        val child = synchronized(processLock) { process.also { process = null } } ?: return
        child.destroy()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && child.isAlive) child.destroyForcibly()
    }
}
