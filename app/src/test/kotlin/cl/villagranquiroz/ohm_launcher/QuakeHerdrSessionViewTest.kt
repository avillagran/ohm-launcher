package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class QuakeHerdrSessionViewTest {
    private fun children(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { children(view.getChildAt(it)) } else emptyList()

    @Test fun quakeRendersTheExactBackendSessionWithoutALocalShellOrInput() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
            setTheme(R.style.Theme_OhmLauncher)
        }
        try {
            val type = runCatching { Class.forName("cl.villagranquiroz.ohm_launcher.QuakeHerdrSessionView") }.getOrNull()
            assertNotNull("The native Quake pane for a selected Herdr session is missing", type)
            val pane = type!!.getDeclaredConstructor(Context::class.java).newInstance(activity) as View
            activity.setContentView(pane)
            val preview = LinkQrHerdrPreview("Backend fixture session", "Exact remote fixture output", false, "9007199254740993")
            type.getDeclaredMethod("submitPreview", String::class.java, LinkQrHerdrPreview::class.java)
                .invoke(pane, "Fixture source", preview)
            val views = children(pane)
            val texts = views.filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(texts.any { it.contains("Backend fixture session") })
            assertTrue(texts.any { it.contains("Fixture source") })
            assertTrue(texts.any { it == "Exact remote fixture output" })
            assertFalse("Read permission never implies an editable remote input", views.any { it is EditText })
            assertFalse("Remote Herdr must not instantiate or impersonate a local PTY", views.any {
                it.javaClass.name.startsWith("com.termux.") || it is TermuxQuakeTerminalView
            })
        } finally { activity.finish() }
    }
}
