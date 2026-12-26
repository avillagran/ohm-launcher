package cl.villagranquiroz.ohm_launcher

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "es-w407dp-h904dp-xhdpi")
class LinkQrMenuPanelTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test fun togglesStartOffAndOutsideTapsAreIgnoredDuringAStep() {
        val panel = LinkQrMenuPanel(context)
        assertEquals(View.GONE, panel.visibility)
        panel.begin("Link")
        val allowed = panel.toggle("themes")
        assertFalse(allowed())
        val row = ArrayList<View>().also { panel.findViewsWithText(it, "themes", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }.first()
        row.performClick()
        assertTrue(allowed())
        var closed = 0
        var back = 0
        panel.onBack = { back++ }
        panel.performClick()
        assertEquals(0, closed)
        panel.onOutsideTap = { closed++ }
        panel.performClick()
        panel.findViewWithTag<View>("link-back").performClick()
        assertEquals(1 to 1, closed to back)
    }

    @Test fun longStepsStayInsideTheScreen() {
        val panel = LinkQrMenuPanel(context)
        panel.begin("Omarchy Link")
        panel.note(context.getString(R.string.link_qr_review))
        panel.note(context.getString(R.string.link_qr_endpoint, "192.168.1.31", "a".repeat(64)))
        panel.toggle(context.getString(R.string.link_qr_themes))
        panel.toggle(context.getString(R.string.link_qr_herdr))
        panel.toggle(context.getString(R.string.link_qr_t3_envs_grant))
        panel.row(NerdGlyph.LINK, context.getString(R.string.link_qr_begin)) {}
        render(panel, "review")
        repeat(40) { panel.note("overflow $it") }
        render(panel, "overflow")
        val card = panel.getChildAt(0)
        assertTrue(card.top > 0 && card.bottom < panel.height)

        panel.begin("Omarchy Link")
        panel.note(context.getString(R.string.link_qr_compare))
        panel.code("0123abcd")
        render(panel, "compare")
        panel.begin("Omarchy Link")
        panel.note(context.getString(R.string.link_qr_disclosure))
        panel.row(NerdGlyph.QR, context.getString(R.string.link_qr_scan)) {}
        render(panel, "home")
    }

    /** Leaves a picture in the build directory for visual review. */
    private fun render(panel: LinkQrMenuPanel, name: String) {
        val metrics = context.resources.displayMetrics
        panel.measure(MeasureSpec.makeMeasureSpec(metrics.widthPixels, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(metrics.heightPixels, MeasureSpec.EXACTLY))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bitmap))
        val dir = java.io.File("build/reports/link-panel").apply { mkdirs() }
        dir.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
