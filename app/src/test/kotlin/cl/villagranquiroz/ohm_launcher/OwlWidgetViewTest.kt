package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.Intent
import android.os.BatteryManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class OwlWidgetViewTest {
    @Test fun importedSourceRendersAndReloadsFromItsPrivateHashId() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val directory = File(activity.filesDir, "owl/imported")
        val entry = OwlWidgetStore(directory, syncDirectory = {}).importSource(
            """widget "Imported" { size: 3x2; Text { text: "Imported OWL content" } }""".byteInputStream())
        try {
            val first = OwlWidgetView(activity, entry.id, 3, 2) { 0 }
            activity.setContentView(first)
            showWindow(activity)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Imported OWL content"), texts(first))
            val recreated = OwlWidgetView(activity, entry.id, 3, 2) { 0 }
            activity.setContentView(recreated)
            showWindow(activity)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Imported OWL content"), texts(recreated))
        } finally {
            File(directory, "${entry.id}.owl").delete()
            controller.pause().stop().destroy()
        }
    }

    private fun showWindow(activity: Activity) {
        // SDK 36's generic Activity fixture does not receive the window-manager app-visibility callback.
        // Drive that framework callback; never relax the production view's window-visibility fence.
        val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
        ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    private fun texts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun nativeClockRendersInTheRealTileAndStopsWhenDetached() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val parent = FrameLayout(activity)
        var wallClock = 1_000_000L
        val view = OwlWidgetView(activity, "clock", 10, 3, wallClockMillis = { wallClock }) { 0xFF7AA2F7.toInt() }
        activity.setContentView(parent)
        parent.addView(view, FrameLayout.LayoutParams(300, 200))
        showWindow(activity)
        view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 300, 200)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("attached=${view.isAttachedToWindow}, shown=${view.isShown}, window=${view.windowVisibility}, text=${texts(view)}",
            texts(view).any { it.matches(Regex("\\d{2}:\\d{2}:\\d{2}")) })
        assertEquals(300, view.getChildAt(0).width)
        val before = texts(view)
        // Looper uptime does not advance java.lang.System's wall clock in this backend.
        wallClock += 2000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertNotEquals(before, texts(view))
        parent.removeView(view)
        val detached = texts(view)
        wallClock += 3000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(detached, texts(view))
        controller.pause().stop().destroy()
    }

    @Test fun batteryBroadcastChangesVisibleDataAndDetachReleasesTheReceiver() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val view = OwlWidgetView(activity, "battery", 8, 2) { 0xFF9ECE6A.toInt() }
        parent.addView(view)
        showWindow(activity)
        fun battery(level: Int) {
            activity.sendBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100))
            shadowOf(Looper.getMainLooper()).idle()
        }
        battery(42)
        assertTrue(texts(view).any { it.contains("42%") })
        battery(13)
        assertTrue(texts(view).any { it.contains("13%") })
        parent.removeView(view)
        val detached = texts(view)
        battery(85)
        assertEquals(detached, texts(view))
        controller.pause().stop().destroy()
    }

    @Test fun hiddenClockPausesAndResumesWithoutAnotherWidgetInstance() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        var wallClock = 1_000_000L
        val view = OwlWidgetView(activity, "clock", 10, 3, wallClockMillis = { wallClock }) { 0xFF7AA2F7.toInt() }
        activity.setContentView(view)
        showWindow(activity)
        shadowOf(Looper.getMainLooper()).idle()
        view.visibility = View.GONE
        val hidden = texts(view)
        wallClock += 3000
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(hidden, texts(view))
        view.visibility = View.VISIBLE
        shadowOf(Looper.getMainLooper()).idle()
        assertNotEquals(hidden, texts(view))
        controller.pause().stop().destroy()
    }

    @Test fun unknownPackagedIdShowsAnErrorRatherThanLoadingAnArbitraryAsset() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val view = OwlWidgetView(activity, "../clock", 10, 3) { 0 }
        activity.setContentView(view)
        showWindow(activity)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(activity.getString(R.string.owl_widget_unavailable)), texts(view))
        controller.pause().stop().destroy()
    }
}
