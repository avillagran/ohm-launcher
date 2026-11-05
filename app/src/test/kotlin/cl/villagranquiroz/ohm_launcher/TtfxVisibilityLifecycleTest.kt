package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class TtfxVisibilityLifecycleTest {
    private class Child : Process() {
        val stopped = CountDownLatch(1)
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
        override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int { stopped.await(); return 0 }
        override fun exitValue(): Int = if (isAlive) throw IllegalThreadStateException() else 0
        override fun destroy() { stopped.countDown() }
        override fun destroyForcibly(): Process { destroy(); return this }
        override fun isAlive() = stopped.count > 0
    }

    private fun enabled(text: String = "OHM") =
        TtfxConfig.parse(JSONObject().put("enabled", true).put("text", text).put("audio", false))

    private fun flushRenderer(view: NativeTtfxView) {
        ReflectionHelpers.getField<ExecutorService>(view, "executor").submit {}.get(5, TimeUnit.SECONDS)
    }

    private fun nextChild(queue: LinkedBlockingQueue<Child>): Child =
        checkNotNull(queue.poll(5, TimeUnit.SECONDS)) { "Renderer did not start" }

    private fun showWindow(activity: Activity) {
        val root = ReflectionHelpers.callInstanceMethod<Any>(activity.window.decorView, "getViewRootImpl")
        ReflectionHelpers.callInstanceMethod<Void>(root, "handleAppVisibility", ClassParameter.from(Boolean::class.javaPrimitiveType, true))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun hiddenConfigurationAndLayoutDoNotLaunchAndVisibleViewResumes() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = controller.get()
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val starts = AtomicInteger()
        val children = LinkedBlockingQueue<Child>()
        val view = NativeTtfxView(activity, launchProcess = { _, _ ->
            starts.incrementAndGet(); Child().also(children::add)
        })
        try {
            // Layout/configuration before attachment used to start a native child.
            view.submit(enabled())
            view.layout(0, 0, 100, 100)
            flushRenderer(view)
            assertEquals(0, starts.get())
            view.visibility = View.GONE
            parent.addView(view)
            showWindow(activity)
            view.submit(enabled("EDIT WHILE HIDDEN"))
            view.layout(0, 0, 120, 120)
            flushRenderer(view)
            assertEquals(0, starts.get())
            view.visibility = View.VISIBLE
            val first = nextChild(children)
            view.visibility = View.GONE
            assertTrue(first.stopped.await(5, TimeUnit.SECONDS))
            view.submit(enabled("SECOND HIDDEN EDIT"))
            flushRenderer(view)
            assertEquals(1, starts.get())
            view.visibility = View.VISIBLE
            val second = nextChild(children)
            assertEquals(2, starts.get())
            parent.removeView(view)
            assertTrue(second.stopped.await(5, TimeUnit.SECONDS))
        } finally {
            view.release()
            controller.pause().stop().destroy()
        }
    }

    @Test fun screenOffStopsNativeChildAndScreenOnResumesWithoutRecreatingView() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val starts = AtomicInteger()
        val children = LinkedBlockingQueue<Child>()
        val view = NativeTtfxView(activity, launchProcess = { _, _ ->
            starts.incrementAndGet(); Child().also(children::add)
        })
        try {
            view.submit(enabled())
            view.layout(0, 0, 100, 100)
            view.setRenderActive(true) // Wallpaper's explicit owner; no attached window.
            val first = nextChild(children)
            activity.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(first.stopped.await(5, TimeUnit.SECONDS))
            view.submit(enabled("HIDDEN RELOAD"))
            flushRenderer(view)
            assertEquals(1, starts.get())
            activity.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()
            val second = nextChild(children)
            assertEquals(2, starts.get())
            view.setRenderActive(false)
            assertTrue(second.stopped.await(5, TimeUnit.SECONDS))
        } finally { view.release() }
    }

    @Test fun childStartingDuringVisibilityLossIsDestroyedBeforeItIsAdmitted() {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val started = CountDownLatch(1)
        val finishLaunch = CountDownLatch(1)
        val child = Child()
        val view = NativeTtfxView(activity, launchProcess = { _, _ ->
            started.countDown()
            check(finishLaunch.await(5, TimeUnit.SECONDS))
            child
        })
        try {
            view.submit(enabled())
            view.layout(0, 0, 100, 100)
            view.setRenderActive(true)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            view.setRenderActive(false)
            finishLaunch.countDown()
            assertTrue(child.stopped.await(5, TimeUnit.SECONDS))
            flushRenderer(view)
            assertNull(ReflectionHelpers.getField<Process?>(view, "process"))
        } finally {
            finishLaunch.countDown()
            view.release()
        }
    }
}
