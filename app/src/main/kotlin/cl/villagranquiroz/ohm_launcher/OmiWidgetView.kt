package cl.villagranquiroz.ohm_launcher

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.sin

/** Draggable Omi desktop widget with bounded inertia and badge-driven personality. */
internal class OmiWidgetView(
    context: Context,
    private val tint: () -> Int,
    private val surface: () -> Int,
    private val foreground: () -> Int,
    private val urgent: () -> Int,
    private val onOpen: () -> Unit,
    private val onDragEnd: (Double, Double) -> Unit,
) : FrameLayout(context) {

    private val avatar: OmiAvatarView
    private val balloon: TextView
    private val dot: View
    private var badgeStyle = OmiBadgePolicy.STYLE_BALLOON
    private var pending = 0
    private var badgeAnimator: ValueAnimator? = null
    private var attentionSinceMs = 0L
    private var attentionActive = false
    private val density = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private var interactionRevision = 0L
    private val placementRestoreFence = OmiPlacementRestoreFence()
    private var localPlacementPending = false
    private var lastPlacementFx = 0.5
    private var lastPlacementFy = 0.5

    private var gestureInProgress = false
    private var gestureCancelled = false
    private var dragging = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downHostX = 0.0
    private var downHostY = 0.0
    private var lastHostX = 0.0
    private var lastHostY = 0.0
    private var lastMovementAtMs = 0L
    private var velocityTracker: VelocityTracker? = null

    private var flightActive = false
    private var flightState = OmiMotionState(0.0, 0.0, 0.0, 0.0)
    private var lastFlightFrameAtMs = 0L
    private var idleTimerScheduled = false
    private var idleExcursionActive = false
    private var idleAnchorX = 0.0
    private var idleAnchorY = 0.0
    private var idleOffsetX = 0.0
    private var idleOffsetY = 0.0
    private var idleStartedAtMs = 0L
    private val idleDurationMs = 760L
    private var observedParent: ViewGroup? = null

    private val flightFrame = Runnable { advanceFlightFrame() }
    private val idleFrame = Runnable { advanceIdleFrame() }
    private val idleTimer = Runnable {
        idleTimerScheduled = false
        beginIdleExcursion()
    }
    private val personalityTimer = Runnable { updatePersonality() }
    private var personalityTimerScheduled = false

    private val parentLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        onHostBoundsChanged()
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    init {
        isClickable = true
        avatar = OmiAvatarView(context, tint(), foreground(), urgent())
        addView(avatar, LayoutParams(dp(52), dp(52), Gravity.CENTER))
        balloon = TextView(context).apply {
            visibility = GONE
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            minWidth = dp(22)
            minimumHeight = dp(22)
            setPadding(dp(5), 0, dp(5), 0)
        }
        addView(balloon, LayoutParams(LayoutParams.WRAP_CONTENT, dp(22), Gravity.TOP or Gravity.END))
        dot = View(context).apply { visibility = GONE }
        addView(dot, LayoutParams(dp(12), dp(12), Gravity.TOP or Gravity.END))
        applyBadgePalette()
    }

    private fun animatorsEnabled(): Boolean =
        Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    private fun applyBadgePalette() {
        val color = urgent()
        val radius = OmarchyThemeShapeState.surfaceRadiusPx(11f * density, density)
        balloon.background = GradientDrawable().apply {
            cornerRadius = radius
            setColor(color)
            setStroke(dp(1).coerceAtLeast(1), surface())
        }
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(1).coerceAtLeast(1), surface())
        }
    }

    /** Submit only the authoritative badge style and pending count. */
    fun submit(badgeStyle: String, pendingCount: Int) {
        val normalized = OmiBadgePolicy.normalize(badgeStyle)
        val safePending = pendingCount.coerceAtLeast(0)
        val wasVisible = OmiBadgePolicy.visible(this.badgeStyle, pending)
        this.badgeStyle = normalized
        pending = safePending
        avatar.setTint(tint())
        avatar.setForeground(foreground())
        avatar.setUrgent(urgent())
        applyBadgePalette()

        val showBalloon = normalized == OmiBadgePolicy.STYLE_BALLOON && OmiBadgePolicy.visible(normalized, safePending)
        val showDot = normalized == OmiBadgePolicy.STYLE_DOT && OmiBadgePolicy.visible(normalized, safePending)
        balloon.text = OmiBadgePolicy.text(normalized, safePending)
        balloon.visibility = if (showBalloon) VISIBLE else GONE
        dot.visibility = if (showDot) VISIBLE else GONE
        val badge = if (showBalloon) balloon else dot
        val nowVisible = showBalloon || showDot
        if (nowVisible && !wasVisible) popBadge(badge)

        val nowActive = nowVisible
        if (nowActive && !attentionActive) attentionSinceMs = SystemClock.uptimeMillis()
        attentionActive = nowActive
        if (!nowActive) {
            personalityTimerScheduled = false
            handler.removeCallbacks(personalityTimer)
            avatar.setMood(OmiMood.NEUTRAL)
        } else {
            updatePersonality()
        }
        contentDescription = "Omi · o3 · ${context.getString(R.string.notification_badge, safePending)}"
    }

    private fun popBadge(badge: View) {
        badgeAnimator?.cancel()
        if (!animatorsEnabled() || !isSurfaceActive()) {
            badge.scaleX = 1f; badge.scaleY = 1f
            return
        }
        badgeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener {
                val scale = it.animatedValue as Float
                badge.scaleX = scale; badge.scaleY = scale
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (badgeAnimator === animation) badgeAnimator = null
                }
            })
            start()
        }
    }

    private fun updatePersonality() {
        handler.removeCallbacks(personalityTimer)
        personalityTimerScheduled = false
        if (!isSurfaceActive() || !attentionActive || !animatorsEnabled()) {
            avatar.setMood(OmiMood.NEUTRAL)
            return
        }
        val now = SystemClock.uptimeMillis()
        avatar.setMood(OmiPersonalityPolicy.stateAt(now, attentionSinceMs, badgeStyle, pending))
        val next = OmiPersonalityPolicy.nextTransitionAt(now, attentionSinceMs, badgeStyle, pending) ?: return
        val delay = (next - now).coerceAtLeast(1L)
        personalityTimerScheduled = true
        handler.postDelayed(personalityTimer, delay)
    }

    private fun isSurfaceActive(): Boolean =
        isAttachedToWindow && isShown && windowVisibility == VISIBLE

    private fun currentBounds(parent: ViewGroup): OmiMotionBounds =
        OmiMotionPolicy.bounds(parent.width, parent.height, width, height)

    private fun currentAvatarWidth(): Double =
        avatar.width.takeIf { it > 0 }?.toDouble() ?: dp(52).toDouble()

    fun requestPlacementRestore(): OmiPlacementRestoreToken =
        placementRestoreFence.issue(interactionRevision)

    fun requestDurablePlacementRestore(): OmiPlacementRestoreToken =
        placementRestoreFence.issueDurable(interactionRevision)

    fun rejectPlacementRestore(request: OmiPlacementRestoreToken) {
        placementRestoreFence.reject(request, interactionRevision)
    }

    /** Places a settings snapshot only when no newer durable restoration owns placement. */
    fun placeFraction(
        parentWidth: Int,
        parentHeight: Int,
        fx: Double,
        fy: Double,
        request: OmiPlacementRestoreToken,
    ) = applyFraction(parentWidth, parentHeight, fx, fy, request, OmiPlacementRestoreSource.SNAPSHOT)

    /** Applies a current-owner disk result even when it differs from local optimistic motion. */
    fun restoreFraction(
        parentWidth: Int,
        parentHeight: Int,
        fx: Double,
        fy: Double,
        request: OmiPlacementRestoreToken,
    ) = applyFraction(parentWidth, parentHeight, fx, fy, request, OmiPlacementRestoreSource.DURABLE)

    private fun applyFraction(
        parentWidth: Int,
        parentHeight: Int,
        fx: Double,
        fy: Double,
        request: OmiPlacementRestoreToken,
        expectedSource: OmiPlacementRestoreSource,
    ) {
        if (request.source != expectedSource || !placementRestoreFence.accepts(request, interactionRevision) ||
            parentWidth <= 0 || parentHeight <= 0 || width <= 0 || height <= 0
        ) {
            placementRestoreFence.reject(request, interactionRevision)
            return
        }
        if (gestureInProgress || dragging || flightActive) {
            placementRestoreFence.reject(request, interactionRevision)
            return
        }
        val authoritative = request.source == OmiPlacementRestoreSource.DURABLE
        val interruptedIdle = idleExcursionActive
        if (interruptedIdle) {
            if (!authoritative) {
                placementRestoreFence.reject(request, interactionRevision)
                return
            }
            stopIdleExcursion(restore = false)
        }
        val targetX = OmiMotionPolicy.positionFromFraction(parentWidth, width, fx)
        val targetY = OmiMotionPolicy.positionFromFraction(parentHeight, height, fy)
        val safeFx = OmiDragPolicy.clampX(fx)
        val safeFy = OmiDragPolicy.clampY(fy)
        if (localPlacementPending && !authoritative) {
            if (kotlin.math.abs(safeFx - lastPlacementFx) > 1e-5 || kotlin.math.abs(safeFy - lastPlacementFy) > 1e-5) {
                placementRestoreFence.reject(request, interactionRevision)
                return
            }
        }
        localPlacementPending = false
        x = targetX.toFloat(); y = targetY.toFloat()
        lastPlacementFx = safeFx; lastPlacementFy = safeFy
        idleAnchorX = targetX; idleAnchorY = targetY
        placementRestoreFence.complete(request)
        if (interruptedIdle) scheduleIdleExcursion()
    }

    private fun positionFractions(): Pair<Double, Double> {
        val host = parent as? ViewGroup
        if (host == null || host.width <= 0 || host.height <= 0) return lastPlacementFx to lastPlacementFy
        return OmiMotionPolicy.fractionFromPosition(host.width, width, x.toDouble()) to
            OmiDragPolicy.clampY((y + height / 2.0) / host.height)
    }

    private fun persistCurrentPlacement() {
        val (fx, fy) = positionFractions()
        lastPlacementFx = fx; lastPlacementFy = fy
        localPlacementPending = true
        interactionRevision++
        placementRestoreFence.interactionChanged(interactionRevision)
        onDragEnd(fx, fy)
    }

    private fun scheduleIdleExcursion() {
        if (!isSurfaceActive() || gestureInProgress || dragging || flightActive || idleExcursionActive || idleTimerScheduled) return
        if (!animatorsEnabled()) return
        idleTimerScheduled = true
        handler.postDelayed(idleTimer, 4_500L + (Math.random() * 2_500L).toLong())
    }

    private fun beginIdleExcursion() {
        if (!isSurfaceActive() || gestureInProgress || dragging || flightActive || !animatorsEnabled()) return
        val host = parent as? ViewGroup ?: return
        val bounds = currentBounds(host)
        idleAnchorX = x.toDouble().coerceIn(bounds.minX, bounds.maxX)
        idleAnchorY = y.toDouble().coerceIn(bounds.minY, bounds.maxY)
        val maxOffset = dp(4).toDouble()
        val angle = Math.random() * Math.PI * 2.0
        val radius = Math.random() * maxOffset
        idleOffsetX = (kotlin.math.cos(angle) * radius).coerceIn(bounds.minX - idleAnchorX, bounds.maxX - idleAnchorX)
        idleOffsetY = (kotlin.math.sin(angle) * radius).coerceIn(bounds.minY - idleAnchorY, bounds.maxY - idleAnchorY)
        idleStartedAtMs = SystemClock.uptimeMillis()
        idleExcursionActive = true
        postOnAnimation(idleFrame)
    }

    private fun advanceIdleFrame() {
        if (!idleExcursionActive) return
        if (!isSurfaceActive() || !animatorsEnabled()) {
            finishIdleExcursion(restore = true)
            return
        }
        val progress = ((SystemClock.uptimeMillis() - idleStartedAtMs).toDouble() / idleDurationMs).coerceIn(0.0, 1.0)
        val offset = sin(Math.PI * progress)
        val host = parent as? ViewGroup
        if (host != null) {
            val bounds = currentBounds(host)
            x = (idleAnchorX + idleOffsetX * offset).coerceIn(bounds.minX, bounds.maxX).toFloat()
            y = (idleAnchorY + idleOffsetY * offset).coerceIn(bounds.minY, bounds.maxY).toFloat()
        }
        if (progress >= 1.0) finishIdleExcursion(restore = true) else postOnAnimation(idleFrame)
    }

    private fun finishIdleExcursion(restore: Boolean) {
        removeCallbacks(idleFrame)
        idleExcursionActive = false
        if (restore) { x = idleAnchorX.toFloat(); y = idleAnchorY.toFloat() }
        scheduleIdleExcursion()
    }

    private fun stopIdleExcursion(restore: Boolean) {
        if (idleTimerScheduled) handler.removeCallbacks(idleTimer)
        idleTimerScheduled = false
        if (idleExcursionActive) {
            removeCallbacks(idleFrame)
            idleExcursionActive = false
            if (restore) { x = idleAnchorX.toFloat(); y = idleAnchorY.toFloat() }
        }
    }

    private fun startFlight(vx: Double, vy: Double) {
        val host = parent as? ViewGroup ?: run { persistCurrentPlacement(); return }
        val bounds = currentBounds(host)
        val velocity = OmiMotionPolicy.capVelocity(vx, vy, currentAvatarWidth())
        val restSpeed = OmiMotionPolicy.REST_SPEED_AVATAR_WIDTHS_PER_SECOND * currentAvatarWidth()
        if (!animatorsEnabled() || hypot(velocity.x, velocity.y) < restSpeed || (bounds.x.max == bounds.x.min && bounds.y.max == bounds.y.min)) {
            persistCurrentPlacement()
            animateAvatarScale(1f)
            scheduleIdleExcursion()
            return
        }
        flightState = OmiMotionPolicy.clampPosition(
            OmiMotionState(x.toDouble(), y.toDouble(), velocity.x, velocity.y), bounds,
        )
        if (bounds.x.max == bounds.x.min || bounds.y.max == bounds.y.min) {
            flightState = flightState.copy(
                velocityX = if (bounds.x.max == bounds.x.min) 0.0 else flightState.velocityX,
                velocityY = if (bounds.y.max == bounds.y.min) 0.0 else flightState.velocityY,
            )
        }
        if (hypot(flightState.velocityX, flightState.velocityY) < restSpeed) {
            persistCurrentPlacement()
            animateAvatarScale(1f)
            scheduleIdleExcursion()
            return
        }
        flightActive = true
        lastFlightFrameAtMs = SystemClock.uptimeMillis()
        avatar.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
        postOnAnimation(flightFrame)
    }

    private fun advanceFlightFrame() {
        if (!flightActive) return
        if (!isSurfaceActive()) {
            finishFlight(persist = true)
            return
        }
        val host = parent as? ViewGroup
        if (host == null || host.width <= 0 || host.height <= 0) {
            finishFlight(persist = true)
            return
        }
        val bounds = currentBounds(host)
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFlightFrameAtMs).coerceAtLeast(0L)) / 1_000.0
        lastFlightFrameAtMs = now
        val current = OmiMotionPolicy.clampPosition(flightState, bounds)
        val sample = OmiMotionPolicy.advance(current, bounds, dt, currentAvatarWidth())
        flightState = sample.state
        x = sample.state.x.toFloat(); y = sample.state.y.toFloat()
        if (sample.moving) postOnAnimation(flightFrame) else finishFlight(persist = true)
    }

    private fun finishFlight(persist: Boolean) {
        if (!flightActive) return
        flightActive = false
        removeCallbacks(flightFrame)
        x = flightState.x.toFloat(); y = flightState.y.toFloat()
        animateAvatarScale(1f)
        if (persist) persistCurrentPlacement()
        scheduleIdleExcursion()
    }

    private fun cancelFlightAndPersist() {
        if (flightActive) finishFlight(persist = true)
    }

    private fun animateAvatarScale(scale: Float) {
        avatar.animate().cancel()
        if (!animatorsEnabled() || !isSurfaceActive()) {
            avatar.scaleX = scale; avatar.scaleY = scale
        } else {
            avatar.animate().scaleX(scale).scaleY(scale).setDuration(130L).start()
        }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun addMovement(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation(x, y)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun cancelGesture(persist: Boolean) {
        if (!gestureInProgress) return
        val wasDragging = dragging
        gestureInProgress = false
        dragging = false
        gestureCancelled = true
        activePointerId = MotionEvent.INVALID_POINTER_ID
        (parent as? ViewGroup)?.requestDisallowInterceptTouchEvent(false)
        recycleVelocityTracker()
        animateAvatarScale(1f)
        if (persist && wasDragging) persistCurrentPlacement()
    }

    private fun onHostBoundsChanged() {
        val host = parent as? ViewGroup ?: return
        if (host.width <= 0 || host.height <= 0 || width <= 0 || height <= 0) return
        val bounds = currentBounds(host)
        if (flightActive) {
            flightState = OmiMotionPolicy.clampPosition(flightState, bounds)
            x = flightState.x.toFloat(); y = flightState.y.toFloat()
            return
        }
        if (gestureInProgress || dragging) {
            gestureCancelled = true
            x = x.toDouble().coerceIn(bounds.minX, bounds.maxX).toFloat()
            y = y.toDouble().coerceIn(bounds.minY, bounds.maxY).toFloat()
            return
        }
        if (idleExcursionActive) stopIdleExcursion(restore = true)
        if (!localPlacementPending) {
            x = OmiMotionPolicy.positionFromFraction(host.width, width, lastPlacementFx).toFloat()
            y = OmiMotionPolicy.positionFromFraction(host.height, height, lastPlacementFy).toFloat()
        } else {
            x = OmiMotionPolicy.positionFromFraction(host.width, width, lastPlacementFx).toFloat()
            y = OmiMotionPolicy.positionFromFraction(host.height, height, lastPlacementFy).toFloat()
        }
        idleAnchorX = x.toDouble(); idleAnchorY = y.toDouble()
        scheduleIdleExcursion()
    }

    private fun stopSurfaceWork(persistInterruptedMotion: Boolean) {
        handler.removeCallbacks(idleTimer)
        handler.removeCallbacks(personalityTimer)
        idleTimerScheduled = false
        personalityTimerScheduled = false
        stopIdleExcursion(restore = true)
        if (gestureInProgress) cancelGesture(persistInterruptedMotion)
        if (flightActive) finishFlight(persist = persistInterruptedMotion)
        badgeAnimator?.cancel(); badgeAnimator = null
        balloon.scaleX = 1f; balloon.scaleY = 1f; dot.scaleX = 1f; dot.scaleY = 1f
        avatar.animate().cancel()
        avatar.setMood(OmiMood.NEUTRAL)
    }

    internal fun prepareForOwnerRelease() {
        placementRestoreFence.invalidateAll()
        stopSurfaceWork(persistInterruptedMotion = true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
            if (gestureInProgress) gestureCancelled = true
            onHostBoundsChanged()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (parent as? ViewGroup)?.let {
            observedParent = it
            it.addOnLayoutChangeListener(parentLayoutListener)
            onHostBoundsChanged()
        }
        updatePersonality()
        scheduleIdleExcursion()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isSurfaceActive()) {
            updatePersonality()
            scheduleIdleExcursion()
        } else {
            stopSurfaceWork(persistInterruptedMotion = true)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isSurfaceActive()) {
            updatePersonality()
            scheduleIdleExcursion()
        } else {
            stopSurfaceWork(persistInterruptedMotion = true)
        }
    }

    override fun onDetachedFromWindow() {
        stopSurfaceWork(persistInterruptedMotion = true)
        placementRestoreFence.invalidateAll()
        observedParent?.removeOnLayoutChangeListener(parentLayoutListener)
        observedParent = null
        handler.removeCallbacksAndMessages(null)
        idleTimerScheduled = false
        personalityTimerScheduled = false
        removeCallbacks(flightFrame); removeCallbacks(idleFrame)
        super.onDetachedFromWindow()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val host = parent as? ViewGroup ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pointerIndex = event.actionIndex
                val hostXBeforeIdle = event.getX(pointerIndex) + x
                val hostYBeforeIdle = event.getY(pointerIndex) + y
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addMovement(event)
                val caughtFlight = flightActive
                stopIdleExcursion(restore = true)
                if (idleTimerScheduled) handler.removeCallbacks(idleTimer)
                idleTimerScheduled = false
                cancelFlightAndPersist()
                interactionRevision++
                placementRestoreFence.interactionChanged(interactionRevision)
                gestureCancelled = caughtFlight
                gestureInProgress = true
                dragging = false
                activePointerId = event.getPointerId(pointerIndex)
                downHostX = hostXBeforeIdle.toDouble(); downHostY = hostYBeforeIdle.toDouble()
                lastHostX = downHostX; lastHostY = downHostY
                lastMovementAtMs = event.eventTime
                host.requestDisallowInterceptTouchEvent(true)
                animateAvatarScale(1.08f)
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                if (gestureInProgress) cancelGesture(persist = true)
                gestureCancelled = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureInProgress) return true
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) {
                    cancelGesture(persist = true)
                    return true
                }
                addMovement(event)
                val pointerX = (event.getX(index) + x).toDouble()
                val pointerY = (event.getY(index) + y).toDouble()
                val fromDown = hypot(pointerX - downHostX, pointerY - downHostY)
                if (!dragging && fromDown >= ViewConfiguration.get(context).scaledTouchSlop) dragging = true
                if (dragging) {
                    val dx = pointerX - lastHostX
                    val dy = pointerY - lastHostY
                    val bounds = currentBounds(host)
                    x = (x + dx).coerceIn(bounds.minX, bounds.maxX).toFloat()
                    y = (y + dy).coerceIn(bounds.minY, bounds.maxY).toFloat()
                    if (hypot(dx, dy) > 0.5) lastMovementAtMs = event.eventTime
                    animateAvatarScale(1.08f)
                }
                lastHostX = pointerX; lastHostY = pointerY
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!gestureInProgress) {
                    host.requestDisallowInterceptTouchEvent(false)
                    return true
                }
                addMovement(event)
                val wasDragging = dragging
                val shouldClick = !wasDragging && !gestureCancelled
                var releaseVelocity: OmiMotionVelocity? = null
                if (wasDragging) {
                    velocityTracker?.computeCurrentVelocity(1_000)
                    releaseVelocity = OmiMotionPolicy.releaseVelocity(
                        velocityTracker?.getXVelocity(activePointerId)?.toDouble() ?: 0.0,
                        velocityTracker?.getYVelocity(activePointerId)?.toDouble() ?: 0.0,
                        currentAvatarWidth(),
                        (event.eventTime - lastMovementAtMs).coerceAtLeast(0L),
                        animatorsEnabled(),
                    )
                }
                gestureInProgress = false
                dragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                host.requestDisallowInterceptTouchEvent(false)
                recycleVelocityTracker()
                if (wasDragging) {
                    if (releaseVelocity != null) {
                        startFlight(releaseVelocity.x, releaseVelocity.y)
                    } else {
                        animateAvatarScale(1f)
                        persistCurrentPlacement()
                        scheduleIdleExcursion()
                    }
                } else if (shouldClick) {
                    animateAvatarScale(1f)
                    performClick()
                } else {
                    animateAvatarScale(1f)
                }
                gestureCancelled = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelGesture(persist = true)
                host.requestDisallowInterceptTouchEvent(false)
                gestureCancelled = false
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        animateAvatarScale(1f)
        onOpen()
        return true
    }
}
