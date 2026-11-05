package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NavigationAccessibilityAccessTest {
    private fun select(activity: Activity, enabled: Boolean) {
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (enabled) 1 else 0)
        Settings.Secure.putString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            if (enabled) ComponentName(activity, OmarchyNavigationService::class.java).flattenToShortString() else "")
    }

    @Test fun selectedServiceWithInactiveSystemDoesNotClaimConnectedOrAskForAuthorization() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val controller = Robolectric.buildService(OmarchyNavigationService::class.java).create()
        try {
            select(activity, true)
            ReflectionHelpers.callInstanceMethod<Void>(controller.get(), "onServiceConnected")
            Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            for (play in listOf(true, false)) {
                val state = NavigationAccessibilityAccess.read(activity, play)
                assertEquals(true, state.enabled)
                assertEquals(false, state.systemEnabled)
                assertFalse(state.connected)
                assertFalse(state.needsPermission)
            }
            activity.requestAccessibilityForOmarchyBar()
            assertNull(ShadowAlertDialog.getLatestAlertDialog())
            assertNull(shadowOf(activity).nextStartedActivity)
            assertEquals(activity.getString(R.string.navigation_service_inactive), ShadowToast.getTextOfLatestToast())
            assertTrue(NavigationAccessibilityAccess.selected(activity, OmarchyNavigationService::class.java) == true)
        } finally { controller.destroy() }
    }

    @Test fun directRemoteInputWaitsForSelectedGestureServiceWithoutRepeatingPermissionDisclosure() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        Settings.Secure.putString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(activity, OhmGestureAccessibilityService::class.java).flattenToShortString())
        Settings.Secure.putInt(activity.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        ReflectionHelpers.setField(activity, "lastRemoteControlPromptAt", -60_000L)
        ReflectionHelpers.callInstanceMethod<Void>(activity, "onRemoteInputBlocked")
        assertNull(ShadowAlertDialog.getLatestAlertDialog())
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(activity.getString(R.string.navigation_service_inactive), ShadowToast.getTextOfLatestToast())
    }

    @Test fun selectedServiceWithoutAConnectionDoesNotRequestPermissionAgain() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        select(activity, true)
        for (play in listOf(true, false)) {
            val state = NavigationAccessibilityAccess.read(activity, play)
            assertEquals(true, state.enabled)
            assertFalse(state.connected)
            assertFalse(state.needsPermission)
        }
        activity.requestAccessibilityForOmarchyBar()
        assertNull(ShadowAlertDialog.getLatestAlertDialog())
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(activity.getString(R.string.navigation_service_waiting), ShadowToast.getTextOfLatestToast())
    }

    @Test fun waitingForTheSelectedServiceKeepsTheMenuAndDoesNotShowThePermissionShortcut() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        select(activity, true)
        val root = NativeLauncherView(activity)
        val shortcut = ReflectionHelpers.getField<View>(root, "commandToggle")
        val menu = ReflectionHelpers.getField<View>(root, "commandMenu")
        root.refreshGestureServiceState()
        assertEquals(View.GONE, shortcut.visibility)
        assertEquals(View.VISIBLE, menu.visibility)
        assertTrue(menu.isEnabled)
        select(activity, false)
        root.refreshGestureServiceState()
        assertEquals(View.VISIBLE, shortcut.visibility)
        assertEquals(View.VISIBLE, menu.visibility)
    }

    @Test fun staleUnbindAndDestroyDoNotDisconnectANewerServiceInstance() {
        val oldOwner = Robolectric.buildService(OmarchyNavigationService::class.java).create()
        val newOwner = Robolectric.buildService(OmarchyNavigationService::class.java).create()
        val oldService = oldOwner.get()
        val newService = newOwner.get()
        try {
            ReflectionHelpers.callInstanceMethod<Void>(oldService, "onServiceConnected")
            ReflectionHelpers.callInstanceMethod<Void>(newService, "onServiceConnected")
            oldService.onUnbind(Intent())
            assertSame(newService, OmarchyNavigationService.instance)
            oldOwner.destroy()
            assertSame(newService, OmarchyNavigationService.instance)
        } finally {
            newOwner.destroy()
        }
        assertNull(OmarchyNavigationService.instance)
    }

    @Test fun systemRevocationTakesEffectEvenBeforeTheOldInstanceUnbinds() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val controller = Robolectric.buildService(OmarchyNavigationService::class.java).create()
        try {
            select(activity, true)
            ReflectionHelpers.callInstanceMethod<Void>(controller.get(), "onServiceConnected")
            assertTrue(NavigationAccessibilityAccess.read(activity, true).connected)
            select(activity, false)
            val revoked = NavigationAccessibilityAccess.read(activity, true)
            assertFalse(revoked.connected)
            assertTrue(revoked.needsPermission)
        } finally { controller.destroy() }
    }
}
