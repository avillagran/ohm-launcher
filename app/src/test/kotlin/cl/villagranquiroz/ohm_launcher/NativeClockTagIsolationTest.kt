package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NativeClockTagIsolationTest {
    @Test fun clockRefreshPreservesTaggedHostControlsAndUpdatesOnlyActualClocks() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val launcher = NativeLauncherView(activity)
        val hosts = QuakeHostManagerView(activity, DistributionPolicy(false), QuakeHostStore(activity),
            onLink = {}, onDrafts = {}, onOpenTarget = {})
        val name = hosts.findViewWithTag<EditText>("quake-host-name")
        val port = hosts.findViewWithTag<EditText>("quake-host-port")
        val link = hosts.findViewWithTag<Button>("quake-link")
        name.setText("Synthetic fixture")
        port.setText("2222")
        val linkLabel = link.text.toString()
        val unrelated = TextView(activity).apply { tag = "HH:mm"; text = "Not a clock" }
        val clock = NativeLauncherView::class.java.getDeclaredMethod("clockView", String::class.java,
            Float::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
            .invoke(launcher, "'fixture-clock'", 18f, -1) as TextView
        clock.text = "stale"
        val container = LinearLayout(activity).apply { addView(hosts); addView(unrelated); addView(clock) }
        val refresh = NativeLauncherView::class.java.getDeclaredMethod("updateClocks", ViewGroup::class.java)
            .apply { isAccessible = true }
        repeat(2) { refresh.invoke(launcher, container) }
        assertEquals("Synthetic fixture", name.text.toString())
        assertEquals("2222", port.text.toString())
        assertEquals(linkLabel, link.text.toString())
        assertEquals("Not a clock", unrelated.text.toString())
        assertEquals("fixture-clock", clock.text.toString())
        assertEquals("quake-host-name", name.tag)
    }
}
