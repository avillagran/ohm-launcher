package cl.villagranquiroz.ohm_launcher

import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 36], manifest = Config.NONE)
class AndroidAppWidgetHostControllerTest {
    @Test fun providerReceivesActualTileSizeAfterLayoutAndResize() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val info = AppWidgetProviderInfo().apply {
            provider = ComponentName(context.packageName, "FixtureWidget")
            ReflectionHelpers.setField(this, "providerInfo",
                ActivityInfo().apply { applicationInfo = context.applicationInfo })
        }
        shadowOf(manager).addBoundWidget(41, info)
        val host = AndroidAppWidgetHostController(context)
        val view = checkNotNull(host.createHostView(context, 41, mapOf("width" to 80, "height" to 60)))
        // Robolectric's setAppWidget shadow records getters but omits these framework fields.
        // The real updateAppWidgetSize implementation uses them directly.
        ReflectionHelpers.setField(view, "mAppWidgetId", 41)
        ReflectionHelpers.setField(view, "mInfo", info)
        val parent = FrameLayout(context)
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        parent.addView(view, params)
        fun layout(width: Int, height: Int) {
            parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            parent.layout(0, 0, width, height)
        }
        fun assertProviderSize(width: Int, height: Int) {
            val padding = AppWidgetHostView.getDefaultPaddingForWidget(context, info.provider, null)
            val density = context.resources.displayMetrics.density
            val options = manager.getAppWidgetOptions(41)
            val expectedWidth = (width / density).toInt() - ((padding.left + padding.right) / density).toInt()
            val expectedHeight = (height / density).toInt() - ((padding.top + padding.bottom) / density).toInt()
            assertEquals(expectedWidth, options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH))
            assertEquals(expectedWidth, options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH))
            assertEquals(expectedHeight, options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
            assertEquals(expectedHeight, options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
        }
        layout(300, 180)
        assertEquals(300, view.width)
        assertProviderSize(300, 180)
        layout(480, 260)
        assertProviderSize(480, 260)
        // Updating provider options must not replace the parent's match-parent layout contract.
        assertSame(params, view.layoutParams)
        assertEquals(Gravity.CENTER, (view.layoutParams as FrameLayout.LayoutParams).gravity)
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, view.layoutParams.width)
    }

    @Test fun missingProviderAndInvalidDimensionsDoNotCreateAHostView() {
        val context = RuntimeEnvironment.getApplication()
        val host = AndroidAppWidgetHostController(context)
        assertNull(host.createHostView(context, 99, mapOf("width" to 80, "height" to 60)))
        assertNull(host.createHostView(context, 99, mapOf("width" to 0, "height" to 60)))
    }
}
