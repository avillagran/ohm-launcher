package cl.villagranquiroz.ohm_launcher

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuakeManagedTerminalViewTest {
    @Test fun aManagedTargetCanBeChosenWithoutStartingALocalShell() {
        val view = TermuxQuakeTerminalView(RuntimeEnvironment.getApplication())
        val select = view.javaClass.methods.firstOrNull { it.name == "selectTarget" }
        assertNotNull("Quake has no real managed-target launch path", select)
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) {
            try { view.selectTarget(QuakeSessionTarget.LocalHerdr); fail("Play admitted local Herdr") }
            catch (_: IllegalStateException) { }
            assertSame(QuakeSessionTarget.LocalShell, view.selectedTarget)
            assertFalse(view.hasSession)
            return
        }
        select!!.invoke(view, QuakeSessionTarget.LocalHerdr)
        val getter = view.javaClass.methods.first { it.name == "getSelectedTarget" }
        assertSame(QuakeSessionTarget.LocalHerdr, getter.invoke(view))
        val session = view.javaClass.getDeclaredField("session").apply { isAccessible = true }
        assertNull("Selection must not create a local or remote PTY", session.get(view))
    }

    @Test fun unavailableManagedRuntimeDoesNotFallbackOrRetryOnEnter() {
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) return
        val view = TermuxQuakeTerminalView(RuntimeEnvironment.getApplication())
        view.configure(binDirectory = java.io.File(RuntimeEnvironment.getApplication().filesDir, "missing-tools"))
        var failures = 0
        view.onLaunchFailure = { failures++ }
        view.selectTarget(QuakeSessionTarget.LocalHerdr)
        view.startSession()
        view.startSession()
        val toolbar = (view.getChildAt(1) as android.widget.HorizontalScrollView).getChildAt(0) as android.widget.LinearLayout
        (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filterIsInstance<android.widget.TextView>()
            .single { it.text.toString() == "Enter" }.performClick()
        assertEquals(1, failures)
        assertFalse(view.hasSession)
        assertSame(QuakeSessionTarget.LocalHerdr, view.selectedTarget)
    }

    @Test fun invalidManagedHomeReportsFailureWithoutRetryOrShellFallback() {
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) return
        val context = RuntimeEnvironment.getApplication()
        val fixture = java.io.File(context.filesDir, "managed-home-failure").apply { mkdirs() }
        val bin = fixture.resolve("bin").apply { mkdirs() }
        bin.resolve("herdr").writeText("fixture only; must never execute")
        val invalidHome = fixture.resolve("home-file").apply { writeText("not a directory") }
        val view = TermuxQuakeTerminalView(context)
        view.configure(binDirectory = bin, homeDirectory = invalidHome)
        var failures = 0
        view.onLaunchFailure = { failures++ }
        view.selectTarget(QuakeSessionTarget.LocalHerdr)
        try {
            view.startSession()
            view.startSession()
            val toolbar = (view.getChildAt(1) as android.widget.HorizontalScrollView).getChildAt(0) as android.widget.LinearLayout
            (0 until toolbar.childCount).map { toolbar.getChildAt(it) }.filterIsInstance<android.widget.TextView>()
                .single { it.text.toString() == "Enter" }.performClick()
            assertEquals(1, failures)
            assertFalse(view.hasSession)
            assertSame(QuakeSessionTarget.LocalHerdr, view.selectedTarget)
        } finally {
            view.release()
            fixture.deleteTreeNoFollow()
        }
    }

    @Test fun productionDistributionRejectsDirectSshInPlay() {
        val view = TermuxQuakeTerminalView(RuntimeEnvironment.getApplication())
        val host = QuakeSshHost("fixture.example", "fixture", 22, QuakeSshMode.SHELL)
        if (BuildConfig.PLAY_STORE_DISTRIBUTION) {
            try { view.selectTarget(QuakeSessionTarget.Ssh(host)); fail("Play admitted SSH") }
            catch (_: IllegalStateException) { }
            assertSame(QuakeSessionTarget.LocalShell, view.selectedTarget)
        } else {
            view.selectTarget(QuakeSessionTarget.Ssh(host))
            assertEquals(QuakeSessionTarget.Ssh(host), view.selectedTarget)
        }
        assertFalse(view.hasSession)
    }
}
