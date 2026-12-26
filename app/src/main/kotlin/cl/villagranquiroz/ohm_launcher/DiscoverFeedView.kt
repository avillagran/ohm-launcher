package cl.villagranquiroz.ohm_launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The `-1` page: Google search on top, news cards from several publishers below. It touches the network only
 * while open, and only for the category on screen.
 */
@SuppressLint("ViewConstructor")
internal class DiscoverFeedView(
    context: Context,
    private val onOpenChanged: (Boolean) -> Unit,
) : FrameLayout(context) {
    private class Palette {
        val background = OmarchyUiTheme.color("background", 0xFF1A1B26.toInt()) or OPAQUE
        val surface = OmarchyUiTheme.surfaceColor()
        val foreground = OmarchyUiTheme.color("foreground", 0xFFC0CAF5.toInt())
        val muted = OmarchyUiTheme.readableMuted(background, foreground)
        val border = OmarchyUiTheme.borderColor(background, foreground)
        val accent = OmarchyUiTheme.color("accent", 0xFF7AA2F7.toInt())
        val onAccent = listOf(background, foreground)
            .maxByOrNull { OmarchyUiTheme.contrastRatio(it, accent) } ?: background
        val square = OmarchyUiTheme.currentPalette?.hasSquareCorners == true
    }

    private var palette = Palette()
    private var paletteVersion = 0
    private val nerdFont = NerdFont.load(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4f

    private val column = LinearLayout(context)
    private val searchPill = LinearLayout(context)
    private val searchIcon = glyph(NerdGlyph.SEARCH)
    private val searchInput = EditText(context)
    private val voiceButton = glyph(GLYPH_MICROPHONE)
    private val lensButton = glyph(NerdGlyph.CAMERA)
    private val googleButton = glyph(GLYPH_GOOGLE)
    private val refreshButton = glyph(NerdGlyph.SYNC)
    private val chipScroll = HorizontalScrollView(context)
    private val chips = LinkedHashMap<NewsCategory, TextView>()
    private val list = RecyclerView(context)
    private val spinner = ProgressBar(context)
    private val messagePanel = LinearLayout(context)
    private val messageText = TextView(context)
    private val retryButton = TextView(context)
    private val adapter = NewsAdapter()

    private var category = NewsCategory.TOP
    private var items: List<NewsItem> = emptyList()
    private var loading = false
    private var failed = false
    private var request: NewsRequest? = null

    private var downX = 0f
    private var downY = 0f
    private var chipOwnsTouch = false
    private var dragging = false
    private var velocity: VelocityTracker? = null

    var isOpen = false
        private set

    init {
        visibility = GONE
        // Owns every touch so nothing reaches the desktop underneath.
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        column.orientation = LinearLayout.VERTICAL
        addView(column, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        buildHeader()
        buildChips()
        buildContent()
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            column.setPadding(bars.left, bars.top + dp(10), bars.right, maxOf(bars.bottom, ime))
            insets
        }
        applyTheme()
    }

    fun open() {
        if (isOpen) return
        isOpen = true
        animate().cancel()
        if (visibility != VISIBLE) {
            translationX = -pageWidth()
            visibility = VISIBLE
        }
        ViewCompat.requestApplyInsets(this)
        requestFocus()
        slideTo(0f)
        onOpenChanged(true)
        load(force = false)
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        dragging = false
        cancelRequest()
        hideKeyboard()
        slideTo(-pageWidth()) { if (!isOpen) visibility = GONE }
        onOpenChanged(false)
    }

    /** Recolors the existing views, so a theme change keeps the scroll position and the typed query. */
    fun applyTheme() {
        palette = Palette()
        paletteVersion++
        val colors = palette
        setBackgroundColor(colors.background)
        searchPill.background = box(colors.surface, colors.border, 24)
        searchInput.setTextColor(colors.foreground)
        searchInput.setHintTextColor(colors.muted)
        searchIcon.setTextColor(colors.muted)
        for (button in listOf(voiceButton, lensButton, googleButton, refreshButton)) button.setTextColor(colors.accent)
        spinner.indeterminateTintList = ColorStateList.valueOf(colors.accent)
        messageText.setTextColor(colors.muted)
        retryButton.setTextColor(colors.onAccent)
        retryButton.background = pressable(box(colors.accent, colors.accent, 18))
        styleChips()
        adapter.notifyDataSetChanged()
    }

    private fun buildHeader() {
        searchInput.apply {
            background = null
            hint = context.getString(R.string.discover_search_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            textSize = 15f
            setPadding(0, 0, 0, 0)
            setOnEditorActionListener { _, _, _ ->
                submitSearch()
                true
            }
        }
        searchIcon.setOnClickListener { submitSearch() }
        searchIcon.contentDescription = context.getString(R.string.discover_search_hint)
        voiceButton.contentDescription = context.getString(R.string.discover_voice)
        lensButton.contentDescription = "Google Lens"
        googleButton.contentDescription = context.getString(R.string.left_page_google_app)
        refreshButton.contentDescription = context.getString(R.string.discover_refresh)
        voiceButton.setOnClickListener {
            launchOrExplain { LeftPageLauncher.voiceIntent(context)?.let { LeftPageLauncher.start(context, it) } == true }
        }
        lensButton.setOnClickListener {
            launchOrExplain { LeftPageLauncher.lensIntent(context)?.let { LeftPageLauncher.start(context, it) } == true }
        }
        googleButton.setOnClickListener { launchOrExplain { LeftPageLauncher.openGoogleApp(context) } }
        refreshButton.setOnClickListener { load(force = true) }
        voiceButton.visibility = if (LeftPageLauncher.voiceIntent(context) != null) VISIBLE else GONE
        lensButton.visibility = if (LeftPageLauncher.lensIntent(context) != null) VISIBLE else GONE

        searchPill.gravity = Gravity.CENTER_VERTICAL
        searchPill.addView(searchIcon, LinearLayout.LayoutParams(dp(42), MATCH_PARENT))
        searchPill.addView(searchInput, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        searchPill.addView(voiceButton, LinearLayout.LayoutParams(dp(40), MATCH_PARENT))
        searchPill.addView(lensButton, LinearLayout.LayoutParams(dp(42), MATCH_PARENT))
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(6), 0)
            addView(searchPill, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(googleButton, LinearLayout.LayoutParams(dp(44), dp(48)))
            addView(refreshButton, LinearLayout.LayoutParams(dp(44), dp(48)))
        }
        column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun buildChips() {
        val row = LinearLayout(context).apply { setPadding(dp(16), dp(12), dp(8), dp(10)) }
        for (value in NewsCategory.entries) {
            val chip = TextView(context).apply {
                text = context.getString(value.label())
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(14), 0, dp(14), 0)
                setOnClickListener { select(value) }
            }
            chips[value] = chip
            row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36)).apply { marginEnd = dp(8) })
        }
        chipScroll.isHorizontalScrollBarEnabled = false
        chipScroll.addView(row)
        column.addView(chipScroll, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun buildContent() {
        val content = FrameLayout(context)
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.itemAnimator = null
        list.setHasFixedSize(true)
        list.clipToPadding = false
        list.setPadding(dp(16), 0, dp(16), dp(16))
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(view: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard()
            }
        })
        content.addView(list, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        content.addView(spinner, LayoutParams(dp(36), dp(36), Gravity.CENTER))

        messageText.gravity = Gravity.CENTER
        messageText.textSize = 14f
        retryButton.apply {
            text = context.getString(R.string.discover_retry)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(22), 0, dp(22), 0)
            setOnClickListener { load(force = true) }
        }
        messagePanel.orientation = LinearLayout.VERTICAL
        messagePanel.gravity = Gravity.CENTER_HORIZONTAL
        messagePanel.setPadding(dp(32), 0, dp(32), 0)
        messagePanel.addView(messageText)
        messagePanel.addView(
            retryButton,
            LinearLayout.LayoutParams(WRAP_CONTENT, dp(42)).apply { topMargin = dp(16) },
        )
        content.addView(messagePanel, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        column.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun select(value: NewsCategory) {
        if (value == category) {
            list.smoothScrollToPosition(0)
            return
        }
        category = value
        items = emptyList()
        styleChips()
        chips[value]?.let { chip -> chipScroll.smoothScrollTo((chip.left - dp(48)).coerceAtLeast(0), 0) }
        load(force = false)
    }

    private fun load(force: Boolean) {
        cancelRequest()
        val requested = category
        val locale = NewsRegion.localize(Locale.getDefault(), TimeZone.getDefault().id)
        val cacheKey = requested to locale.toLanguageTag()
        if (!force) {
            CACHE.get(cacheKey)?.let { cached ->
                val unchanged = cached == items
                show(cached, resetScroll = !unchanged)
                return
            }
        }
        val next = NewsRequest(NewsSources.plan(requested, locale), FEEDS, FETCHERS, refresh = force)
        request = next
        loading = true
        failed = false
        renderState()
        EXECUTOR.execute {
            if (next.isCancelled) return@execute
            val result = runCatching { next.execute() }
            val problems = result.fold({ it.failures.joinToString() }, { it.message ?: it.javaClass.simpleName })
            if (problems.isNotEmpty() && !next.isCancelled) android.util.Log.w("OhmDiscover", "News unavailable: $problems")
            MAIN.post {
                if (request !== next || next.isCancelled) return@post
                request = null
                loading = false
                result.onSuccess { fresh ->
                    // An incomplete page is not cached, so the next visit retries the missing feeds.
                    if (fresh.failures.isEmpty() && fresh.items.isNotEmpty()) CACHE.put(cacheKey, fresh.items)
                    show(fresh.items, resetScroll = force || fresh.items != items)
                }.onFailure {
                    failed = true
                    renderState()
                    // Headlines already on screen stay useful; just say the refresh failed.
                    if (items.isNotEmpty()) toast(R.string.discover_error)
                }
            }
        }
    }

    private fun show(value: List<NewsItem>, resetScroll: Boolean) {
        items = value
        failed = false
        renderState()
        if (resetScroll) list.scrollToPosition(0)
    }

    private fun renderState() {
        adapter.notifyDataSetChanged()
        val empty = items.isEmpty()
        list.visibility = if (empty) INVISIBLE else VISIBLE
        spinner.visibility = if (loading && empty) VISIBLE else GONE
        refreshButton.alpha = if (loading) .4f else 1f
        messagePanel.visibility = if (!loading && empty) VISIBLE else GONE
        messageText.setText(if (failed) R.string.discover_error else R.string.discover_empty)
    }

    private fun cancelRequest() {
        request?.cancel()
        request = null
        loading = false
        refreshButton.alpha = 1f
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) {
            cancelRequest()
        } else if (isOpen && items.isEmpty() && !loading) {
            load(force = false)
        }
    }

    override fun onDetachedFromWindow() {
        cancelRequest()
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }

    private fun submitSearch() {
        val query = searchInput.text.toString().trim()
        if (query.isEmpty()) {
            searchInput.requestFocus()
            keyboard()?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
            return
        }
        hideKeyboard()
        launchOrExplain { LeftPageLauncher.search(context, query) }
    }

    private inline fun launchOrExplain(launch: () -> Boolean) {
        if (!launch()) toast(R.string.discover_no_app)
    }

    private fun toast(message: Int) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private fun hideKeyboard() {
        if (!searchInput.hasFocus()) return
        requestFocus()
        keyboard()?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun keyboard() = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    // region Swipe left to return. Raw coordinates, because the page moves under the finger.

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> beginTouch(event)
            MotionEvent.ACTION_MOVE -> {
                trackVelocity(event)
                if (mayStartDrag(event)) startDrag()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endTouch()
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            // Also reached without interception when no child wanted the touch.
            MotionEvent.ACTION_MOVE -> {
                trackVelocity(event)
                if (!dragging && mayStartDrag(event)) startDrag()
                if (dragging) translationX = (event.rawX - downX + touchSlop).coerceAtMost(0f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    trackVelocity(event)
                    velocity?.computeCurrentVelocity(1_000)
                    val closes = event.actionMasked == MotionEvent.ACTION_UP && LeftPagePolicy.closesOnRelease(
                        dx = event.rawX - downX,
                        velocityX = velocity?.xVelocity ?: 0f,
                        width = width,
                        minFlingVelocity = minFling,
                    )
                    if (closes) close() else slideTo(0f)
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    hideKeyboard()
                }
                endTouch()
            }
        }
        return true
    }

    private fun beginTouch(event: MotionEvent) {
        endTouch()
        downX = event.rawX
        downY = event.rawY
        // The chip row keeps leftward swipes only while it still has chips to reveal.
        chipOwnsTouch = chipScroll.canScrollHorizontally(1) && event.y >= chipTop() && event.y < chipTop() + chipScroll.height
        velocity = VelocityTracker.obtain()
        trackVelocity(event)
    }

    private fun chipTop(): Int = column.top + chipScroll.top

    private fun mayStartDrag(event: MotionEvent): Boolean = isOpen && !chipOwnsTouch &&
        LeftPagePolicy.startsClosingDrag(event.rawX - downX, event.rawY - downY, touchSlop)

    private fun startDrag() {
        dragging = true
        animate().cancel()
        hideKeyboard()
    }

    private fun trackVelocity(event: MotionEvent) {
        val tracker = velocity ?: return
        val raw = MotionEvent.obtain(event)
        raw.setLocation(event.rawX, event.rawY)
        tracker.addMovement(raw)
        raw.recycle()
    }

    private fun endTouch() {
        dragging = false
        velocity?.recycle()
        velocity = null
    }

    // endregion

    private fun slideTo(target: Float, onEnd: () -> Unit = {}) {
        animate().cancel()
        animate().translationX(target).setDuration(SLIDE_MILLIS)
            .setInterpolator(DecelerateInterpolator(1.6f)).withEndAction(onEnd).start()
    }

    private fun pageWidth(): Float =
        (width.takeIf { it > 0 } ?: (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels)
            .toFloat()

    private fun styleChips() {
        val colors = palette
        for ((value, chip) in chips) {
            val active = value == category
            chip.isSelected = active
            chip.setTextColor(if (active) colors.onAccent else colors.foreground)
            chip.background = pressable(
                if (active) box(colors.accent, colors.accent, 18) else box(colors.surface, colors.border, 18),
            )
        }
    }

    private fun glyph(value: String) = TextView(context).apply {
        text = value
        typeface = nerdFont
        textSize = 18f
        gravity = Gravity.CENTER
    }

    private fun box(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1), stroke)
        cornerRadius = if (palette.square) 0f
        else OmarchyThemeShapeState.surfaceRadiusPx(dp(radius).toFloat(), resources.displayMetrics.density)
    }

    private fun pressable(content: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf((palette.foreground and 0x00FFFFFF) or 0x33000000), content, null)

    private fun NewsCategory.label(): Int = when (this) {
        NewsCategory.TOP -> R.string.discover_top
        NewsCategory.LOCAL -> R.string.discover_local
        NewsCategory.TECH -> R.string.discover_tech
        NewsCategory.BUSINESS -> R.string.discover_business
        NewsCategory.WORLD -> R.string.discover_world
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class NewsAdapter : RecyclerView.Adapter<NewsHolder>() {
        private val labels = NewsTimeLabels(
            justNow = context.getString(R.string.discover_just_now),
            minutes = context.getString(R.string.discover_minutes_ago),
            hours = context.getString(R.string.discover_hours_ago),
            yesterday = context.getString(R.string.discover_yesterday),
            days = context.getString(R.string.discover_days_ago),
        )

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = NewsHolder(LinearLayout(context))

        override fun onBindViewHolder(holder: NewsHolder, position: Int) = holder.bind(items[position], labels)

        override fun onViewRecycled(holder: NewsHolder) = holder.recycle()
    }

    /** Builds its views once; binding only swaps text, plus colors after a theme change. */
    private inner class NewsHolder(private val card: LinearLayout) : RecyclerView.ViewHolder(card) {
        private val photo = ImageView(context)
        private val source = TextView(context)
        private val time = TextView(context)
        private val headline = TextView(context)
        private val summary = TextView(context)
        private var link: String? = null
        private var styledVersion = -1

        init {
            card.orientation = LinearLayout.VERTICAL
            // The photo reaches the card's edges, so the background outline has to clip it.
            card.outlineProvider = ViewOutlineProvider.BACKGROUND
            card.clipToOutline = true
            card.layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) }
            card.setOnClickListener {
                link?.let { url -> launchOrExplain { LeftPageLauncher.openWeb(context, url) } }
            }
            photo.scaleType = ImageView.ScaleType.CENTER_CROP
            photo.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            card.addView(photo, LinearLayout.LayoutParams(MATCH_PARENT, dp(176)))
            source.apply {
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            time.textSize = 12f
            time.maxLines = 1
            headline.apply {
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.1f)
            }
            summary.apply {
                textSize = 13.5f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 1.1f)
            }
            val meta = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(source, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(10) })
                addView(time)
            }
            val body = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(13), dp(16), dp(14))
                addView(meta, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                for (text in listOf(headline, summary)) {
                    addView(text, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
                }
            }
            card.addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        fun bind(item: NewsItem, labels: NewsTimeLabels) {
            if (styledVersion != paletteVersion) {
                styledVersion = paletteVersion
                card.background = pressable(box(palette.surface, palette.border, 14))
                source.setTextColor(palette.accent)
                time.setTextColor(palette.muted)
                headline.setTextColor(palette.foreground)
                summary.setTextColor(palette.muted)
                photo.setBackgroundColor(palette.surface)
            }
            link = item.link
            source.text = item.source
            time.text = NewsTime.relative(item.publishedAt, System.currentTimeMillis(), labels)
            headline.text = item.headline
            summary.text = item.summary
            summary.visibility = if (item.summary == null) GONE else VISIBLE
            NewsThumbnailLoader.bind(photo, item.imageUrl)
        }

        fun recycle() = NewsThumbnailLoader.release(photo)
    }

    companion object {
        private const val OPAQUE = 0xFF shl 24
        private const val SLIDE_MILLIS = 230L
        private const val GLYPH_MICROPHONE = "\uF130"
        private const val GLYPH_GOOGLE = "\uF1A0"
        private val MAIN = android.os.Handler(android.os.Looper.getMainLooper())
        private val CACHE = NewsCache<Pair<NewsCategory, String>>()
        private val FEEDS = NewsCache<String>(maxEntries = 8)

        // Two threads, so a cancelled request still unwinding never delays the next category.
        private val EXECUTOR = ThreadPoolExecutor(2, 2, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "ohm-discover").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        // Separate from EXECUTOR, whose threads wait for these.
        private val FETCHERS = ThreadPoolExecutor(4, 4, 15L, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "ohm-news-feeds").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        fun clearCache() {
            CACHE.clear()
            FEEDS.clear()
            NewsThumbnailLoader.clearCache()
        }
    }
}
