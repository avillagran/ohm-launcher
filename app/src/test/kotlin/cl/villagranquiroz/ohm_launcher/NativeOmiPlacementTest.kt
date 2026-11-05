package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class NativeOmiPlacementTest {
    private class Fixture(initial: ControlPosition = ControlPosition(.25, .40)) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val root = NativeLauncherView(activity)
        val initialSettings = LauncherSettings.parse(
            JSONObject().put("omiPos", JSONObject().put("dx", initial.dx).put("dy", initial.dy)),
        )
        val widget: OmiWidgetView
            get() = checkNotNull(ReflectionHelpers.getField(root, "omiWidget"))
        private var downTime = 0L

        init {
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            activity.setContentView(root)
            layoutRoot()
            val viewRoot = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
            ReflectionHelpers.callInstanceMethod<Unit>(viewRoot, "dispatchAppVisibility",
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType!!, true))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            root.submitSettings(initialSettings, animateTheme = false)
            root.submitHerdrAttention(true, 0)
            layoutRoot()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue("mounted Native Omi must be attached and visible", widget.isAttachedToWindow && widget.isShown)
            assertEquals(View.VISIBLE, widget.windowVisibility)
        }

        private fun layoutRoot() {
            root.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 640, 480)
        }

        fun touch(action: Int, hostX: Float, hostY: Float) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, hostX - widget.x, hostY - widget.y, 0)
            try {
                assertTrue(widget.onTouchEvent(event))
            } finally {
                event.recycle()
            }
        }

        fun dragBy(dx: Float, dy: Float) {
            val startX = widget.x + widget.width / 2f
            val startY = widget.y + widget.height / 2f
            touch(MotionEvent.ACTION_DOWN, startX, startY)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            touch(MotionEvent.ACTION_MOVE, startX + dx, startY + dy)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            touch(MotionEvent.ACTION_UP, startX + dx, startY + dy)
        }

        fun submitPosition(position: OmiPosition) {
            root.submitSettings(
                initialSettings.copy(omiPos = ControlPosition(position.dx, position.dy)),
                animateTheme = false,
            )
            root.restoreOmiPosition(position)
        }

        fun close() {
            controller.pause().stop().destroy()
        }
    }

    @Test fun failedScopedWriteRestoresMountedNativeWidgetToDurablePosition() {
        val fixture = Fixture()
        try {
            val widget = fixture.widget
            val durableX = OmiMotionPolicy.positionFromFraction(fixture.root.width, widget.width, .25).toFloat()
            val durableY = OmiMotionPolicy.positionFromFraction(fixture.root.height, widget.height, .40).toFloat()
            assertEquals(durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)

            fixture.dragBy(110f, 70f)
            assertTrue("the test must create local optimistic placement", ReflectionHelpers.getField(widget, "localPlacementPending"))
            assertTrue(widget.x > durableX)
            assertTrue(widget.y > durableY)

            val coordinator = OmiPositionCoordinator()
            val failures = mutableListOf<Throwable>()
            val owner = coordinator.registerOwner("root-a", OmiPosition(.25, .40), { position ->
                fixture.submitPosition(position)
            }, failures::add)
            val write = checkNotNull(coordinator.beginWrite(owner, OmiPosition(.80, .70)))
            coordinator.fail(write, IllegalStateException("disk full"))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            val state = "fx=${ReflectionHelpers.getField<Double>(widget, "lastPlacementFx")}, " +
                "local=${ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending")}, " +
                "gesture=${ReflectionHelpers.getField<Boolean>(widget, "gestureInProgress")}, " +
                "flight=${ReflectionHelpers.getField<Boolean>(widget, "flightActive")}, " +
                "idle=${ReflectionHelpers.getField<Boolean>(widget, "idleExcursionActive")}, " +
                "attached=${widget.isAttachedToWindow}, parent=${fixture.root.width}x${fixture.root.height}, " +
                "widget=${widget.width}x${widget.height}"
            assertEquals("mounted failure rollback must apply; $state", durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)
            assertEquals("the scoped failure must still be reported", "disk full", failures.single().message)
        } finally {
            fixture.close()
        }
    }

    @Test fun failedWriteDuringCosmeticIdleRestoresTheDurableAnchor() {
        val fixture = Fixture()
        try {
            val widget = fixture.widget
            val durable = OmiPosition(.25, .40)
            val durableX = OmiMotionPolicy.positionFromFraction(fixture.root.width, widget.width, durable.dx).toFloat()
            val durableY = OmiMotionPolicy.positionFromFraction(fixture.root.height, widget.height, durable.dy).toFloat()
            val coordinator = OmiPositionCoordinator()
            val failures = mutableListOf<Throwable>()
            var request: OmiPositionCoordinator.WriteRequest? = null
            var writeCount = 0
            val owner = coordinator.registerOwner("root-idle-rollback", durable, fixture::submitPosition, failures::add)
            val onDragEnd: (Double, Double) -> Unit = { x, y ->
                writeCount++
                request = coordinator.beginWrite(owner, OmiPosition(x, y))
            }
            ReflectionHelpers.setField(widget, "onDragEnd", onDragEnd)

            fixture.dragBy(110f, 70f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertNotNull("the mounted pointer drag must start the scoped write", request)
            assertTrue("the optimistic pointer position must remain pending",
                ReflectionHelpers.getField(widget, "localPlacementPending"))

            // Exercise the real duplicate-settings guard: rollback must not depend
            // on an unrelated relayout to interrupt this cosmetic excursion.
            ReflectionHelpers.setField(fixture.root, "edgeModeAnimationRunning", true)
            widget.javaClass.getDeclaredMethod("beginIdleExcursion")
                .apply { isAccessible = true }.invoke(widget)
            assertTrue("the failure must arrive during an active cosmetic excursion",
                ReflectionHelpers.getField<Boolean>(widget, "idleExcursionActive"))

            coordinator.fail(checkNotNull(request), IllegalStateException("synthetic disk full"))
            assertTrue("delivery is queued before the mounted root applies the restore",
                ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))

            assertEquals("idle cleanup must not lose the authoritative failure rollback", durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))
            assertEquals("idle rollback must not issue a second position write", 1, writeCount)
            assertEquals("synthetic disk full", failures.single().message)
        } finally {
            fixture.close()
        }
    }

    @Test fun attentionRefreshCannotDiscardQueuedDurableRollbackDuringCosmeticIdle() {
        val fixture = Fixture()
        try {
            val widget = fixture.widget
            val durable = OmiPosition(.25, .40)
            val durableX = OmiMotionPolicy.positionFromFraction(fixture.root.width, widget.width, durable.dx).toFloat()
            val durableY = OmiMotionPolicy.positionFromFraction(fixture.root.height, widget.height, durable.dy).toFloat()
            val coordinator = OmiPositionCoordinator()
            val failures = mutableListOf<Throwable>()
            val owner = coordinator.registerOwner("root-attention-rollback", durable, fixture::submitPosition, failures::add)
            var request: OmiPositionCoordinator.WriteRequest? = null
            var writeCount = 0
            val callback: (Double, Double) -> Unit = { x, y ->
                writeCount++
                request = coordinator.beginWrite(owner, OmiPosition(x, y))
            }
            ReflectionHelpers.setField(widget, "onDragEnd", callback)

            fixture.dragBy(110f, 70f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertNotNull("the mounted pointer drag must start the scoped write", request)
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))

            // Test-only transition injection prevents duplicate settings from
            // masking the queued restore with an incidental edge-mode relayout.
            ReflectionHelpers.setField(fixture.root, "edgeModeAnimationRunning", true)
            widget.javaClass.getDeclaredMethod("beginIdleExcursion")
                .apply { isAccessible = true }.invoke(widget)
            assertTrue("the failure must arrive during an active cosmetic excursion",
                ReflectionHelpers.getField<Boolean>(widget, "idleExcursionActive"))

            coordinator.fail(checkNotNull(request), IllegalStateException("synthetic disk full"))
            // Use the real attention/model refresh caller before draining the UI queue.
            fixture.root.submitHerdrAttention(true, 0)
            assertTrue("the refresh must not hide the race through incidental layout",
                ReflectionHelpers.getField<Boolean>(widget, "idleExcursionActive"))
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))

            assertEquals("attention must not supersede a queued durable rollback it cannot apply",
                durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))
            assertEquals("cosmetic attention must not persist another position", 1, writeCount)
            assertEquals("synthetic disk full", failures.single().message)
        } finally {
            fixture.close()
        }
    }

    @Test fun newerDurableRestoreWinsOverAnOlderQueuedSettingsSnapshot() {
        val fixture = Fixture()
        try {
            val snapshot = OmiPosition(.76, .68)
            val durable = OmiPosition(.43, .57)
            fixture.root.submitSettings(
                fixture.initialSettings.copy(omiPos = ControlPosition(snapshot.dx, snapshot.dy)),
                animateTheme = false,
            )
            fixture.root.submitHerdrAttention(true, 0)
            fixture.root.restoreOmiPosition(durable)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.width, fixture.widget.width, durable.dx).toFloat(),
                fixture.widget.x,
                .001f,
            )
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.height, fixture.widget.height, durable.dy).toFloat(),
                fixture.widget.y,
                .001f,
            )
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "localPlacementPending"))
        } finally {
            fixture.close()
        }
    }

    @Test fun newerDurableRestoreSupersedesAnOlderDurableRequest() {
        val fixture = Fixture()
        try {
            val older = OmiPosition(.32, .36)
            val newest = OmiPosition(.69, .74)
            fixture.root.restoreOmiPosition(older)
            fixture.root.restoreOmiPosition(newest)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.width, fixture.widget.width, newest.dx).toFloat(),
                fixture.widget.x,
                .001f,
            )
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.height, fixture.widget.height, newest.dy).toFloat(),
                fixture.widget.y,
                .001f,
            )
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "localPlacementPending"))
        } finally {
            fixture.close()
        }
    }

    @Test fun pointerMotionAfterDurableIssuanceKeepsOwnershipAndPosition() {
        val fixture = Fixture()
        try {
            fixture.root.restoreOmiPosition(OmiPosition(.84, .78))
            val widget = fixture.widget
            val startX = widget.x + widget.width / 2f
            val startY = widget.y + widget.height / 2f
            fixture.touch(MotionEvent.ACTION_DOWN, startX, startY)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            fixture.touch(MotionEvent.ACTION_MOVE, startX + 48f, startY + 32f)
            val draggedX = widget.x
            val draggedY = widget.y
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "gestureInProgress"))
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "dragging"))

            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertEquals("a durable callback must not cancel a newer pointer gesture", draggedX, widget.x, .001f)
            assertEquals(draggedY, widget.y, .001f)
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "gestureInProgress"))
            assertTrue(ReflectionHelpers.getField<Boolean>(widget, "dragging"))
            assertFalse(ReflectionHelpers.getField<Boolean>(widget, "flightActive"))

            fixture.touch(MotionEvent.ACTION_CANCEL, startX + 48f, startY + 32f)
            assertTrue("the user's released placement remains pending",
                ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))
            assertEquals(draggedX, widget.x, .001f)
            assertEquals(draggedY, widget.y, .001f)
        } finally {
            fixture.close()
        }
    }

    @Test fun snapshotIssuedDuringDurableRestoreCannotReplayAfterIdleSettles() {
        val fixture = Fixture()
        try {
            val durable = OmiPosition(.46, .56)
            val staleSnapshot = OmiPosition(.82, .76)
            fixture.root.restoreOmiPosition(durable)
            val staleRequest = fixture.widget.requestPlacementRestore()
            fixture.widget.javaClass.getDeclaredMethod("beginIdleExcursion")
                .apply { isAccessible = true }.invoke(fixture.widget)
            assertTrue(ReflectionHelpers.getField<Boolean>(fixture.widget, "idleExcursionActive"))

            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val durableX = OmiMotionPolicy.positionFromFraction(fixture.root.width, fixture.widget.width, durable.dx).toFloat()
            val durableY = OmiMotionPolicy.positionFromFraction(fixture.root.height, fixture.widget.height, durable.dy).toFloat()
            assertEquals(durableX, fixture.widget.x, .001f)
            assertEquals(durableY, fixture.widget.y, .001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "localPlacementPending"))
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "idleExcursionActive"))

            fixture.widget.javaClass.getDeclaredMethod("beginIdleExcursion")
                .apply { isAccessible = true }.invoke(fixture.widget)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "idleExcursionActive"))
            assertEquals(durableX, fixture.widget.x, .001f)
            assertEquals(durableY, fixture.widget.y, .001f)

            fixture.widget.placeFraction(
                fixture.root.width,
                fixture.root.height,
                staleSnapshot.dx,
                staleSnapshot.dy,
                staleRequest,
            )
            assertEquals("a queued low-priority snapshot must remain stale after authority completes",
                durableX, fixture.widget.x, .001f)
            assertEquals(durableY, fixture.widget.y, .001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(fixture.widget, "localPlacementPending"))
        } finally {
            fixture.close()
        }
    }

    @Test fun queuedDurableRestoreCannotReachAReplacementWidget() {
        val fixture = Fixture()
        try {
            val obsolete = fixture.widget
            fixture.root.restoreOmiPosition(OmiPosition(.88, .83))
            fixture.root.submitHerdrAttention(false, 0)
            fixture.root.submitHerdrAttention(true, 0)
            fixture.root.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            fixture.root.layout(0, 0, 640, 480)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            val current = fixture.widget
            assertTrue("remount must create a new widget owner", obsolete !== current)
            assertTrue(current.isAttachedToWindow)
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.width, current.width, .25).toFloat(),
                current.x,
                .001f,
            )
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.height, current.height, .40).toFloat(),
                current.y,
                .001f,
            )
            assertFalse(ReflectionHelpers.getField<Boolean>(current, "localPlacementPending"))
        } finally {
            fixture.close()
        }
    }

    @Test fun queuedNativeRestoreCannotOverrideARealPointerDragAfterIssuance() {
        val fixture = Fixture()
        try {
            val firstTarget = OmiPosition(.55, .60)
            fixture.submitPosition(firstTarget)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.width, fixture.widget.width, firstTarget.dx).toFloat(),
                fixture.widget.x,
                .001f,
            )

            val queuedTarget = OmiPosition(.82, .72)
            fixture.submitPosition(queuedTarget)
            fixture.dragBy(90f, 55f)
            val draggedX = fixture.widget.x
            val draggedY = fixture.widget.y
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("a drag after issuance must fence the queued restore", draggedX, fixture.widget.x, .001f)
            assertEquals(draggedY, fixture.widget.y, .001f)
            assertTrue(ReflectionHelpers.getField(fixture.widget, "localPlacementPending"))
        } finally {
            fixture.close()
        }
    }

    @Test fun interruptedFlightPersistsBeforeOwnerReleaseAndDetachIsIdempotent() {
        val fixture = Fixture()
        try {
            val coordinator = OmiPositionCoordinator()
            var owner: OmiPositionCoordinator.Owner? = null
            val requests = mutableListOf<OmiPositionCoordinator.WriteRequest?>()
            var callbackCount = 0
            owner = coordinator.registerOwner("root-a", OmiPosition(.25, .40), {}) {}
            val positionCallback: (Double, Double) -> Unit = { x, y ->
                callbackCount++
                requests += coordinator.beginWrite(checkNotNull(owner), OmiPosition(x, y))
            }
            ReflectionHelpers.setField(fixture.widget, "onDragEnd", positionCallback)
            fixture.widget.javaClass.getDeclaredMethod(
                "startFlight", Double::class.javaPrimitiveType, Double::class.javaPrimitiveType,
            ).apply { isAccessible = true }.invoke(fixture.widget, 1400.0, 400.0)
            assertTrue(ReflectionHelpers.getField(fixture.widget, "flightActive"))

            fixture.root.prepareOmiMotionForOwnerRelease()
            assertEquals("interrupted flight must enqueue before ownership is released", 1, callbackCount)
            assertNotNull(requests.single())
            assertFalse(ReflectionHelpers.getField(fixture.widget, "flightActive"))

            coordinator.releaseOwner(checkNotNull(owner))
            fixture.activity.setContentView(FrameLayout(fixture.activity))
            assertEquals("detach after explicit teardown must not persist a second time", 1, callbackCount)
            assertNull("the release must fence further writes", coordinator.beginWrite(checkNotNull(owner), OmiPosition(.9, .9)))
        } finally {
            fixture.close()
        }
    }

    @Test fun newestNormalOmiSettingsDuringThemeDeferralDriveAttention() {
        val fixture = Fixture()
        try {
            val appliedPosition = OmiPosition(.38, .43)
            val latestPosition = OmiPosition(.63, .57)
            fun settingsAt(position: OmiPosition, themeName: String): LauncherSettings = LauncherSettings.parse(
                JSONObject(fixture.initialSettings.toJson().toString())
                    .put("omiPos", JSONObject().put("dx", position.dx).put("dy", position.dy))
                    .put("omarchyTheme", JSONObject().put("name", themeName).put("mode", "dark")
                        .put("colors", JSONObject().put("background", "#1a1a1a").put("foreground", "#eeeeee"))),
            )

            fixture.root.submitSettings(settingsAt(OmiPosition(.25, .40), "Synthetic A"), animateTheme = false)
            fixture.root.submitSettings(settingsAt(appliedPosition, "Synthetic B"))
            assertNotNull("the public settings call must start a real theme transition",
                ReflectionHelpers.getField<OmarchyThemePalette?>(fixture.root, "themeTransitionTarget"))
            fixture.root.submitSettings(settingsAt(latestPosition, "Synthetic B"))
            assertEquals(latestPosition.dx,
                ReflectionHelpers.getField<LauncherSettings?>(fixture.root, "pendingThemeSettings")?.omiPos?.dx ?: -1.0,
                .001)
            assertEquals("the active transition must retain its prior visual model", .25,
                ReflectionHelpers.getField<LauncherSettings>(fixture.root, "settings").omiPos.dx, .001)

            fixture.root.submitHerdrAttention(true, 0)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertEquals("attention must consume the newest logical settings queued during theme deferral",
                OmiMotionPolicy.positionFromFraction(fixture.root.width, fixture.widget.width, latestPosition.dx).toFloat(),
                fixture.widget.x, .001f)
            assertEquals(
                OmiMotionPolicy.positionFromFraction(fixture.root.height, fixture.widget.height, latestPosition.dy).toFloat(),
                fixture.widget.y, .001f)
        } finally {
            fixture.close()
        }
    }

    @Test fun freshAttentionAfterDeferredDurableRollbackMustNotReplayTheOldModelPosition() {
        val fixture = Fixture()
        try {
            val durable = OmiPosition(.25, .40)
            val failures = mutableListOf<Throwable>()
            var request: OmiPositionCoordinator.WriteRequest? = null
            var writeCount = 0
            fun settingsAt(position: OmiPosition, themeName: String): LauncherSettings = LauncherSettings.parse(
                JSONObject(fixture.initialSettings.toJson().toString())
                    .put("omiPos", JSONObject().put("dx", position.dx).put("dy", position.dy))
                    .put("omarchyTheme", JSONObject().put("name", themeName).put("mode", "dark")
                        .put("colors", JSONObject().put("background", "#1a1a1a").put("foreground", "#eeeeee"))),
            )
            val coordinator = OmiPositionCoordinator()
            val owner = coordinator.registerOwner("root-theme-rollback", durable, { position ->
                // Mirror the native owner callback's submitSettings -> restore order.
                fixture.root.submitSettings(settingsAt(position, "Synthetic B"), animateTheme = false)
                fixture.root.restoreOmiPosition(position)
            }, failures::add)
            fixture.root.submitSettings(settingsAt(durable, "Synthetic A"), animateTheme = false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val widget = fixture.widget
            val callback: (Double, Double) -> Unit = { x, y ->
                writeCount++
                request = coordinator.beginWrite(owner, OmiPosition(x, y))
            }
            ReflectionHelpers.setField(widget, "onDragEnd", callback)
            fixture.dragBy(110f, 70f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160))
            assertNotNull("the mounted pointer drag must start the scoped write", request)
            val optimistic = checkNotNull(request).position
            fixture.root.submitSettings(settingsAt(optimistic, "Synthetic A"), animateTheme = false)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            fixture.root.submitSettings(settingsAt(optimistic, "Synthetic B"))
            assertNotNull("a real public settings submission must start the theme transition",
                ReflectionHelpers.getField<OmarchyThemePalette?>(fixture.root, "themeTransitionTarget"))
            coordinator.fail(checkNotNull(request), IllegalStateException("synthetic disk full"))
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            val durableX = OmiMotionPolicy.positionFromFraction(fixture.root.width, widget.width, durable.dx).toFloat()
            val durableY = OmiMotionPolicy.positionFromFraction(fixture.root.height, widget.height, durable.dy).toFloat()
            assertEquals("the durable callback must apply before the later refresh", durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(widget, "localPlacementPending"))
            assertNotNull("durable settings remain deferred in this real transition",
                ReflectionHelpers.getField<LauncherSettings?>(fixture.root, "pendingThemeSettings"))
            val visualSettings = ReflectionHelpers.getField<LauncherSettings>(fixture.root, "settings")
            assertTrue("the transition must still expose the pre-restore visual model", visualSettings.omiPos.dx != durable.dx)

            fixture.root.submitHerdrAttention(true, 0)
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))

            assertEquals("fresh attention must not replay a pre-restore model during theme deferral", durableX, widget.x, .001f)
            assertEquals(durableY, widget.y, .001f)
            assertEquals("rollback and cosmetic refresh must not emit another write", 1, writeCount)
            assertEquals("synthetic disk full", failures.single().message)
        } finally {
            fixture.close()
        }
    }
}
