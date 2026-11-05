package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OmiSessionNavigationRegressionTest {
    private fun children(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { children(view.getChildAt(it)) } else emptyList()

    @Test fun openedAndUpdatedTerminalAlwaysSettlesAtTheActualTail() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
            setTheme(R.style.Theme_OhmLauncher)
        }
        val owner = OmiProjectsDialog(activity, { 0.96 }, { emptyList() }, {}, {})
        try {
            owner.show()
            val field = OmiProjectsDialog::class.java.getDeclaredField("dialog").apply { isAccessible = true }
            val dialog = field.get(owner) as AlertDialog
            val decor = dialog.window!!.decorView
            fun settle() {
                decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, 1080, 1920)
                decor.viewTreeObserver.dispatchOnGlobalLayout()
                shadowOf(Looper.getMainLooper()).idle()
            }
            owner.showReadOnlySession("Fixture", (1..120).joinToString("\n") { "Fixture line $it" }) {}
            settle()
            val scroll = OmiProjectsDialog::class.java.getDeclaredField("scrollView").apply { isAccessible = true }
                .get(owner) as ScrollView
            fun assertTail() {
                val maximum = (scroll.getChildAt(0).height - scroll.height + scroll.paddingTop + scroll.paddingBottom).coerceAtLeast(0)
                assertTrue("The fixture must overflow the terminal viewport", maximum > 0)
                assertEquals("Opening and updating must land at the last lines", maximum, scroll.scrollY)
            }
            assertTail()
            scroll.scrollTo(0, 0)
            owner.showReadOnlySession("Fixture", (1..150).joinToString("\n") { "Updated fixture line $it" }) {}
            settle()
            assertTail()
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test fun sessionNavigationKeepsBackInHeaderConfigurationOnlyInHomeFooterAndQuakeBoundToSelection() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
            setTheme(R.style.Theme_OhmLauncher)
        }
        var opened = 0
        lateinit var owner: OmiProjectsDialog
        owner = OmiProjectsDialog(activity, { 0.96 }, { emptyList() }, {}, {}, dismissOnSelection = false)
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val field = OmiProjectsDialog::class.java.getDeclaredField("dialog").apply { isAccessible = true }
            val dialog = field.get(owner) as AlertDialog
            val configure = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            assertEquals(activity.getString(R.string.omi_configure_herdr), configure.contentDescription)
            assertEquals("Configuration must be a single footer glyph, not a text bar", 1, configure.text.length)
            assertEquals(View.VISIBLE, configure.visibility)
            assertEquals(View.GONE, dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility)
            val method = OmiProjectsDialog::class.java.methods.singleOrNull {
                it.name == "showReadOnlySession" && it.parameterCount == 4
            }
            assertNotNull("Selected session must expose its exact Quake action", method)
            method!!.invoke(owner, "Fixture session", "Fixture terminal output", { owner.showProjects() }, { opened++ })
            shadowOf(Looper.getMainLooper()).idle()
            val back = children(dialog.window!!.decorView).single {
                it.contentDescription?.toString() == activity.getString(R.string.link_qr_back_sessions)
            }
            assertEquals(View.VISIBLE, back.visibility)
            assertFalse("Back belongs to the header, not the scrolling terminal", generateSequence(back.parent) { it.parent }.any { it is ScrollView })
            assertTrue("Back must be an icon, not a wide text bar", back is TextView && back.text.length == 1)
            assertEquals(View.GONE, configure.visibility)
            val quake = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            assertEquals(View.VISIBLE, quake.visibility)
            assertTrue(quake.isEnabled)
            quake.performClick()
            assertEquals(1, opened)
            back.performClick()
            assertEquals(View.VISIBLE, configure.visibility)
            assertEquals(View.GONE, quake.visibility)
            assertEquals(View.GONE, back.visibility)
            quake.performClick()
            assertEquals("A retained button must not reopen an old selection", 1, opened)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }
}
