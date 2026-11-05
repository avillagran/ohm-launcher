package cl.villagranquiroz.ohm_launcher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.core.graphics.PathParser
import kotlin.math.cos
import kotlin.math.sin

/** Omi's Omarchy vector, adapted from task-manager 491245e2 (BarWidget.qml).
 * Original mascot idea: tahayvr; brand geometry: Omarchy, David Heinemeier
 * Hansson. Attribution and MIT notice: assets/omi-attribution.txt.
 *
 * Eye geometry and the sparse blink cycle follow the authorized task-manager
 * asset. Attention behavior is supplied only by the host's visible badge. */
internal class OmiAvatarView(
    context: Context,
    tint: Int,
    foreground: Int,
    urgent: Int,
) : View(context) {
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val featurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blushPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var tintColor = tint
    private var foregroundColor = foreground
    private var urgentColor = urgent

    private val path = checkNotNull(PathParser.createPathFromPathData("m1200 1200h-480v-80h400v-1040h-479.996v160h-400v720h720v-720h-80v-80h159.996v880h-400v160h-640v-1200h1200zm-1120-80h480v-80h-400l.004-400h-80.004zm0-560h80.004v-400h400v-80h-480.004z"))
        .apply { fillType = android.graphics.Path.FillType.EVEN_ODD }

    private val eyeW = 73f
    private val eyeTop = 450f
    private val eyeH = 161f
    private val eyeLx = 400f
    private val eyeRx = 715f
    private val rollR = 26.4f
    private var eyeOpenL = 1f
    private var eyeOpenR = 1f
    private var rollAng = 0f
    private var gazeX = 0f
    private var gazeY = 0f
    private var blushAmount = 0f
    private var mood = OmiMood.NEUTRAL
    private var blinkStep = 0

    private val handler = Handler(Looper.getMainLooper())
    private val activeAnimators = mutableSetOf<Animator>()
    private var moodAnimator: ValueAnimator? = null
    private var blinkScheduled = false
    private var visibleForAnimation = false

    private val blinkRunnable = Runnable {
        blinkScheduled = false
        if (!animationAllowed()) return@Runnable
        when (blinkStep++ % 4) {
            0 -> { blink(left = true); blink(left = false) }
            1 -> { blink(left = true); handler.postDelayed({ if (animationAllowed()) blink(left = false) }, 90L) }
            2 -> { blink(left = false); handler.postDelayed({ if (animationAllowed()) blink(left = true) }, 90L) }
            else -> roll()
        }
        scheduleBlink(3_000L + (Math.random() * 4_500L).toLong())
    }

    fun setTint(value: Int) {
        if (tintColor != value) { tintColor = value; invalidate() }
    }

    fun setForeground(value: Int) {
        if (foregroundColor != value) { foregroundColor = value; invalidate() }
    }

    fun setUrgent(value: Int) {
        if (urgentColor != value) { urgentColor = value; invalidate() }
    }

    fun setMood(value: OmiMood) {
        if (mood == value) return
        mood = value
        val targetX = if (value == OmiMood.GLANCE) 25f else 0f
        val targetY = if (value == OmiMood.GLANCE) -13f else 0f
        val targetBlush = if (value == OmiMood.BLUSH) 1f else 0f
        if (!animationAllowed()) {
            moodAnimator?.cancel(); moodAnimator = null
            gazeX = targetX; gazeY = targetY; blushAmount = targetBlush
            invalidate()
            return
        }
        moodAnimator?.cancel()
        val startX = gazeX; val startY = gazeY; val startBlush = blushAmount
        moodAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                gazeX = startX + (targetX - startX) * t
                gazeY = startY + (targetY - startY) * t
                blushAmount = startBlush + (targetBlush - startBlush) * t
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (moodAnimator === animation) moodAnimator = null
                }
            })
        }
        startTracked(moodAnimator!!)
    }

    private fun animationAllowed(): Boolean =
        isShown && windowVisibility == VISIBLE && animatorsEnabled()

    private fun animatorsEnabled(): Boolean =
        Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    private fun startTracked(animator: Animator) {
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { activeAnimators.remove(animation) }
            override fun onAnimationCancel(animation: Animator) { activeAnimators.remove(animation) }
        })
        activeAnimators += animator
        animator.start()
    }

    private fun scheduleBlink(delayMs: Long) {
        if (!animationAllowed() || blinkScheduled) return
        blinkScheduled = true
        handler.postDelayed(blinkRunnable, delayMs)
    }

    private fun blink(left: Boolean) {
        if (!animationAllowed()) return
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 110L
            interpolator = AccelerateInterpolator()
            addUpdateListener {
                if (left) eyeOpenL = it.animatedValue as Float else eyeOpenR = it.animatedValue as Float
                invalidate()
            }
            startTracked(this)
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 150L
            startDelay = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                if (left) eyeOpenL = it.animatedValue as Float else eyeOpenR = it.animatedValue as Float
                invalidate()
            }
            startTracked(this)
        }
    }

    private fun roll() {
        if (!animationAllowed()) return
        ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 850L
            interpolator = LinearInterpolator()
            addUpdateListener { rollAng = it.animatedValue as Float; invalidate() }
            startTracked(this)
        }
    }

    private fun updateVisibilityLifecycle() {
        val shouldRun = isAttachedToWindow && isShown && windowVisibility == VISIBLE && animatorsEnabled()
        if (visibleForAnimation == shouldRun) return
        visibleForAnimation = shouldRun
        if (shouldRun) {
            scheduleBlink(3_000L + (Math.random() * 4_500L).toLong())
        } else {
            handler.removeCallbacksAndMessages(null)
            blinkScheduled = false
            activeAnimators.toList().forEach(Animator::cancel)
            activeAnimators.clear()
            moodAnimator = null
            eyeOpenL = 1f; eyeOpenR = 1f; rollAng = 0f
            gazeX = 0f; gazeY = 0f; blushAmount = 0f
            mood = OmiMood.NEUTRAL
            invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateVisibilityLifecycle()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateVisibilityLifecycle()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateVisibilityLifecycle()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        blinkScheduled = false
        activeAnimators.toList().forEach(Animator::cancel)
        activeAnimators.clear()
        moodAnimator = null
        visibleForAnimation = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        canvas.scale(size / 1200f, size / 1200f)
        bodyPaint.color = tintColor
        canvas.drawPath(path, bodyPaint)
        featurePaint.color = foregroundColor
        val rad = Math.toRadians(rollAng.toDouble())
        val dx = (cos(rad) * rollR).toFloat() + gazeX
        val dy = (sin(rad) * rollR).toFloat() + gazeY
        drawEye(canvas, eyeLx + dx, dy, eyeOpenL)
        drawEye(canvas, eyeRx + dx, dy, eyeOpenR)
        if (blushAmount > 0f) {
            blushPaint.color = Color.argb(
                (150 * blushAmount).toInt().coerceIn(0, 150),
                Color.red(urgentColor), Color.green(urgentColor), Color.blue(urgentColor),
            )
            canvas.drawCircle(350f, 690f, 68f, blushPaint)
            canvas.drawCircle(780f, 690f, 68f, blushPaint)
        }
        canvas.restore()
    }

    private fun drawEye(canvas: Canvas, x: Float, dy: Float, open: Float) {
        val h = maxOf(4f, eyeH * open)
        val top = eyeTop + (eyeH - h) / 2f + dy
        canvas.drawRect(x, top, x + eyeW, top + h, featurePaint)
    }
}
