package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

/** TEMPORARY: renders every store widget the validator accepts in real views (SDK 33 sandbox). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@LooperMode(LooperMode.Mode.PAUSED)
class OwlProbeCViewTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun texts(view: View): List<String> = all(view).filterIsInstance<TextView>().map { it.text.toString() }

    private fun host(activity: Activity, id: String): Pair<FrameLayout, OwlWidgetView> {
        val parent = FrameLayout(activity)
        val view = OwlWidgetView(activity, id, 4, 2) { 0xFF7AA2F7.toInt() }
        activity.setContentView(parent)
        parent.addView(view, FrameLayout.LayoutParams(600, 400))
        parent.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, 600, 400)
        val root = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
        runCatching { org.robolectric.util.ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true)) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        parent.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, 600, 400)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        return parent to view
    }

    @Test fun storeWidgetsRenderAndSurviveTapsAndFrames() {
        val dir = File("/var/tmp/omalauncher-upstream/store")
        assumeTrue(dir.isDirectory)
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val store = OwlWidgetStore(File(activity.filesDir, "owl/imported"), syncDirectory = {})
        val lines = mutableListOf<String>()
        var rendered = 0
        dir.listFiles()!!.sortedBy { it.name }.forEach { f ->
            val ok = runCatching { OwlWidgetProgram.compile(f.readText()) }.isSuccess
            if (!ok) return@forEach
            try {
                val entry = store.importSource(f.inputStream())
                val (parent, view) = host(activity, entry.id)
                val before = all(view).size
                all(view).filter { it.hasOnClickListeners() }.take(6).forEach { it.performClick(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                val shown = texts(view)
                if (shown.any { it == activity.getString(R.string.owl_widget_unavailable) }) lines += "UNAVAILABLE ${f.name}"
                else { rendered++; lines += "ok ${f.name} views=$before/${all(view).size}" }
                parent.removeView(view)
                File(activity.filesDir, "owl/imported/${entry.id}.owl").delete()
            } catch (e: Throwable) {
                lines += "CRASH ${f.name}: ${e.javaClass.simpleName}: ${e.message?.take(160)} @ ${e.stackTrace.take(4).joinToString(" < ")}"
            }
        }
        File("/var/tmp/owl-probe-C-views.txt").writeText("rendered=$rendered\n" + lines.joinToString("\n"))
        controller.pause().stop().destroy()
    }

    @Test fun aRebuildWaitsForTheFingerAndInPlaceUpdatesDoNot() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val store = OwlWidgetStore(File(activity.filesDir, "owl/imported"), syncDirectory = {})
        val entry = store.importSource("""
            widget "g" {
              meta { owl: 12 }
              state n = 0
              Column {
                Text { text: "n=${'$'}{n}" }
                if n > 1 { Text { text: "extra" } }
                Box { width: 100; height: 60; onPress: n = n + 1 }
              }
            }
        """.trimIndent().byteInputStream())
        val (_, view) = host(activity, entry.id)
        assertTrue("attached=${view.isAttachedToWindow} shown=${view.isShown} window=${view.windowVisibility} children=${view.childCount} entries=${store.entries().size} files=${File(activity.filesDir, "owl/imported").list()?.toList()}", view.childCount > 0)
        val firstText = all(view).filterIsInstance<TextView>().first()
        val boxes = all(view).filter { it.javaClass == FrameLayout::class.java }
        val box = boxes.last()
        val loc = IntArray(2); box.getLocationInWindow(loc)
        fun ev(action: Int) = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, loc[0] + 10f, loc[1] + 10f, 0)
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        assertEquals(listOf("n=1"), texts(view))
        assertSame(firstText, all(view).filterIsInstance<TextView>().first())
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP))
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        // n=2 inserts "extra": a structural change, deferred while the finger is down (the text still updates? no: whole render waits).
        assertEquals(listOf("n=1"), texts(view))
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        assertEquals(listOf("n=2", "extra"), texts(view))
        assertSame(firstText, all(view).filterIsInstance<TextView>().first())
        controller.pause().stop().destroy()
    }
}
