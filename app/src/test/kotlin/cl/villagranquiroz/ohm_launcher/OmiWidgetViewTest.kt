package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.shadows.ShadowPausedMessageQueue
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class OmiWidgetViewTest {
    private class Fixture {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val host = FrameLayout(activity)
        var opens = 0
        val placements = mutableListOf<Pair<Double, Double>>()
        val widget = OmiWidgetView(activity, { 0xFF16161E.toInt() }, { 0xFF1A1B26.toInt() },
            { 0xFFC0CAF5.toInt() }, { 0xFFF7768E.toInt() }, { opens++ }, { x, y -> placements += x to y })

        init {
            activity.setContentView(host)
            host.addView(widget, FrameLayout.LayoutParams(76, 76))
            host.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 640, 480)
            // SDK 28's headless window fixture needs an explicit app-visible
            // notification; do not weaken the production window-visibility gate.
            val viewRoot = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Unit>(viewRoot, "dispatchAppVisibility",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, true))
            // Drain the framework's initial decor relayout before anchoring.
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(widget.isAttachedToWindow && widget.isShown)
            assertEquals(View.VISIBLE, widget.windowVisibility)
            assertTrue(android.animation.ValueAnimator.areAnimatorsEnabled())
            // Pace motion after the headless window is attached and visible.
            // Otherwise the default shadow advances the whole flight in one call.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            widget.placeFraction(host.width, host.height, .5, .5, widget.requestPlacementRestore())
        }

        private var downTime = 0L

        fun touch(action: Int, hostX: Float, hostY: Float) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, hostX - widget.x, hostY - widget.y, 0)
            try { assertTrue(widget.onTouchEvent(event)) } finally { event.recycle() }
        }

        fun call(name: String) {
            widget.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(widget)
        }

        fun fly() {
            widget.javaClass.getDeclaredMethod("startFlight", Double::class.javaPrimitiveType,
                Double::class.javaPrimitiveType).apply { isAccessible = true }.invoke(widget, 1400.0, 400.0)
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "flightActive"))
        }

        fun close() { controller.pause().stop().destroy() }
    }

    @Test fun fastPointerReleaseCoastsThenPersistsOneSettledPosition() {
        val f = Fixture()
        try {
            val x = f.widget.x + 38f; val y = f.widget.y + 38f
            f.touch(MotionEvent.ACTION_DOWN, x, y)
            for (step in 1..3) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                f.touch(MotionEvent.ACTION_MOVE, x + step * 25f, y)
            }
            f.touch(MotionEvent.ACTION_UP, x + 75f, y)
            val releaseX = f.widget.x
            assertTrue("actual moving release must launch", ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertTrue(f.placements.isEmpty())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            assertTrue("actual frame must move after release: release=$releaseX, current=${f.widget.x}, " +
                "state=${ReflectionHelpers.getField<Any>(f.widget, "flightState")}, " +
                "lastFrame=${ReflectionHelpers.getField<Long>(f.widget, "lastFlightFrameAtMs")}, " +
                "now=${SystemClock.uptimeMillis()}, host=${f.host.width}x${f.host.height}, " +
                "visible=${f.widget.windowVisibility}", f.widget.x > releaseX)
            // A paused vsync source needs discrete clock ticks, not one jump.
            repeat(400) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertFalse("paced flight must settle: " +
                ReflectionHelpers.getField<Any>(f.widget, "flightState"),
                ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertEquals(1, f.placements.size)
            assertEquals(0, f.opens)
        } finally { f.close() }
    }

    @Test fun catchingFlightStopsWithoutOpeningHerdr() {
        val f = Fixture()
        try {
            f.fly()
            val x = f.widget.x + 38f; val y = f.widget.y + 38f
            f.touch(MotionEvent.ACTION_DOWN, x, y)
            f.touch(MotionEvent.ACTION_UP, x, y)
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertEquals("catching is not activation", 0, f.opens)
            assertEquals("caught placement is written once", 1, f.placements.size)
        } finally { f.close() }
    }

    @Test fun tappingAfterDragDoesNotJumpToOldIdleAnchor() {
        val f = Fixture()
        try {
            val x = f.widget.x + 38f; val y = f.widget.y + 38f
            f.touch(MotionEvent.ACTION_DOWN, x, y)
            f.touch(MotionEvent.ACTION_MOVE, x + 90f, y + 30f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            f.touch(MotionEvent.ACTION_UP, x + 90f, y + 30f)
            val settledX = f.widget.x; val settledY = f.widget.y
            f.touch(MotionEvent.ACTION_DOWN, settledX + 38f, settledY + 38f)
            assertEquals("idle cleanup must not reset a settled drag", settledX, f.widget.x, .001f)
            assertEquals(settledY, f.widget.y, .001f)
            f.touch(MotionEvent.ACTION_UP, settledX + 38f, settledY + 38f)
            assertEquals(1, f.opens)
        } finally { f.close() }
    }

    @Test fun repeatedBadgeRefreshKeepsOneSparsePersonalityCallback() {
        val f = Fixture()
        try {
            f.widget.submit("balloon", 2)
            assertTrue(ReflectionHelpers.getField<Boolean>(f.widget, "personalityTimerScheduled"))
            val queue = shadowOf(Looper.getMainLooper().queue) as ShadowPausedMessageQueue
            val initialCount = queue.internalGetSize()
            repeat(12) { f.widget.submit("balloon", 2) }
            assertEquals("badge refresh must not multiply timers", initialCount, queue.internalGetSize())
        } finally { f.close() }
    }

    @Test fun accessibleBadgeUsesTheExistingLocalizedNotificationCount() {
        val f = Fixture()
        try {
            f.widget.submit("balloon", 2)
            assertTrue(f.widget.contentDescription.toString().contains(
                f.activity.getString(R.string.notification_badge, 2)))
        } finally { f.close() }
    }

    @Test fun idleExcursionReturnsExactlyWithoutPersisting() {
        val f = Fixture()
        try {
            val x = f.widget.x; val y = f.widget.y
            f.call("beginIdleExcursion")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))
            assertEquals(x, f.widget.x, .001f)
            assertEquals(y, f.widget.y, .001f)
            assertTrue(f.placements.isEmpty())
        } finally { f.close() }
    }

    @Test fun newestQueuedRestoreWinsWhenFractionsChangeBeforeDelivery() {
        val f = Fixture()
        try {
            val oldRequest = f.widget.requestPlacementRestore()
            f.widget.post {
                f.widget.placeFraction(f.host.width, f.host.height, .25, .25, oldRequest)
            }
            val latestRequest = f.widget.requestPlacementRestore()
            f.widget.post {
                f.widget.placeFraction(f.host.width, f.host.height, .75, .75, latestRequest)
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("older delivery must not reject the latest restore",
                OmiMotionPolicy.positionFromFraction(f.host.width, f.widget.width, .75).toFloat(),
                f.widget.x, .001f)
            assertEquals(OmiMotionPolicy.positionFromFraction(f.host.height, f.widget.height, .75).toFloat(),
                f.widget.y, .001f)
            assertTrue(f.placements.isEmpty())
        } finally { f.close() }
    }

    @Test fun detachedViewCancelsMotionAndOwnedCallbacks() {
        val f = Fixture()
        try {
            f.widget.submit("balloon", 1)
            f.fly()
            f.host.removeView(f.widget)
            val x = f.widget.x; val y = f.widget.y
            assertFalse(f.widget.isAttachedToWindow)
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "personalityTimerScheduled"))
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "idleTimerScheduled"))
            repeat(440) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertEquals(x, f.widget.x, .001f)
            assertEquals(y, f.widget.y, .001f)
            assertEquals(1, f.placements.size)
        } finally { f.close() }
    }

    @Test fun windowHiddenCancelsMotionAndOwnedCallbacks() {
        val f = Fixture()
        try {
            f.widget.submit("balloon", 1)
            f.fly()
            val viewRoot = ReflectionHelpers.callInstanceMethod<Any>(f.activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Unit>(viewRoot, "dispatchAppVisibility",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, false))
            repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertEquals(View.GONE, f.widget.windowVisibility)
            val x = f.widget.x; val y = f.widget.y
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "personalityTimerScheduled"))
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "idleTimerScheduled"))
            repeat(440) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertEquals(x, f.widget.x, .001f)
            assertEquals(y, f.widget.y, .001f)
            assertEquals(1, f.placements.size)
        } finally { f.close() }
    }

    @Test fun stalePlacementCallbackCannotResetCurrentFlight() {
        val f = Fixture()
        try {
            val request = f.widget.requestPlacementRestore()
            f.fly()
            val x = f.widget.x; val y = f.widget.y
            f.widget.placeFraction(640, 480, .06, .06, request)
            assertEquals(x, f.widget.x, .001f)
            assertEquals(y, f.widget.y, .001f)
            assertTrue(f.placements.isEmpty())
        } finally { f.close() }
    }

    @Test fun hidingCancelsFlightAndCuesThenKeepsPositionStable() {
        val f = Fixture()
        try {
            f.widget.submit("balloon", 1)
            f.fly()
            f.widget.visibility = View.GONE
            val x = f.widget.x; val y = f.widget.y
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "flightActive"))
            assertFalse(ReflectionHelpers.getField<Boolean>(f.widget, "personalityTimerScheduled"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7))
            assertEquals(x, f.widget.x, .001f)
            assertEquals(y, f.widget.y, .001f)
            assertEquals(1, f.placements.size)
        } finally { f.close() }
    }
}
