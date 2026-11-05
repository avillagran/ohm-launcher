package cl.villagranquiroz.ohm_launcher

import android.view.View
import android.widget.EditText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuakeHostManagerViewTest {
    @Test fun playOffersLinkWithoutRuntimeOrDirectHostActions() {
        val context = RuntimeEnvironment.getApplication()
        var links = 0
        var launches = 0
        val view = QuakeHostManagerView(context, DistributionPolicy(true), QuakeHostStore(context),
            onLink = { links++ }, onDrafts = { }, onOpenTarget = { launches++ })
        assertNull(view.findViewWithTag<View>("quake-local-herdr"))
        assertNull(view.findViewWithTag<View>("quake-save-host"))
        view.findViewWithTag<View>("quake-link").performClick()
        assertEquals(1, links)
        assertEquals(0, launches)
    }

    @Test fun savingAHostDoesNotConnectAndItsClickSelectsTheExactEndpoint() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(QuakeHostStore.PREFERENCES, 0).edit().clear().commit()
        val store = QuakeHostStore(context)
        var target: QuakeSessionTarget? = null
        val view = QuakeHostManagerView(context, DistributionPolicy(false), store,
            onLink = { }, onDrafts = { }, onOpenTarget = { target = it })
        view.findViewWithTag<EditText>("quake-host-name").setText("Fixture host")
        view.findViewWithTag<EditText>("quake-host-address").setText("192.168.1.70")
        view.findViewWithTag<EditText>("quake-host-user").setText("fixture")
        view.findViewWithTag<EditText>("quake-host-port").setText("2222")
        view.findViewWithTag<View>("quake-save-host").performClick()
        assertNull(target)
        val host = store.list().single()
        view.findViewWithTag<View>("quake-host-${host.id}").performClick()
        assertEquals(QuakeSessionTarget.Ssh(host.endpoint), target)
    }
}
