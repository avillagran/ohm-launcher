package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class OmiProjectsDialogClickTest {
    private fun dialogOf(owner: OmiProjectsDialog): AlertDialog {
        val field = OmiProjectsDialog::class.java.getDeclaredField("dialog").apply { isAccessible = true }
        return field.get(owner) as AlertDialog
    }

    private fun findContentDescription(root: View, description: String): View? {
        if (root.contentDescription == description) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findContentDescription(root.getChildAt(index), description)?.let { return it }
            }
        }
        return null
    }

    private fun rows(
        context: Activity,
        agentSelect: () -> Boolean,
        pendingSelect: () -> Boolean,
    ) = listOf(
        OmiHostDialogRow(
            peerKey = "peer-a",
            title = "Host A",
            connected = true,
            projects = listOf(
                OmiProjectDialogRow(
                    id = "instance-a",
                    title = "Project A",
                    color = "#66E0FF",
                    availability = OmiProjectAvailability.CURRENT,
                    agents = listOf(OmiAgentDialogRow(
                        key = "agent-a",
                        title = "Agent A",
                        status = "idle",
                        attention = false,
                        onSelect = { agentSelect() },
                    )),
                ),
            ),
            deliveries = listOf(OmiPendingDialogRow(
                delivery = OmiDeliveryRow(
                    id = "delivery-a-123456789",
                    status = "claimed",
                    agentKey = "agent-a",
                    instance = "instance-a",
                    session = "session-a",
                    ownerRef = "owner-a",
                ),
                onSelect = { pendingSelect() },
            )),
        ),
    )

    private fun newOwner(
        activity: Activity,
        hosts: () -> List<OmiHostDialogRow>,
        dismissed: () -> Unit = {},
    ) = OmiProjectsDialog(
        context = activity,
        panelOpacity = { 0.72 },
        refreshHosts = hosts,
        onConfigureHerdr = {},
        onDismiss = dismissed,
    )

    private fun describeTree(root: View): String = buildString {
        fun append(view: View, depth: Int) {
            repeat(depth) { append("  ") }
            append(view.javaClass.simpleName)
            append(" clickable=").append(view.isClickable)
            append(" contentDescription=").append(view.contentDescription)
            if (view is android.widget.TextView) append(" text=").append(view.text)
            append(10.toChar())
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) append(view.getChildAt(index), depth + 1)
            }
        }
        append(root, 0)
    }

    private fun clickTarget(owner: OmiProjectsDialog, description: String): View {
        val dialog = dialogOf(owner)
        assertTrue("dialog must be visible before row click", dialog.isShowing)
        val root = checkNotNull(dialog.window).decorView
        return findContentDescription(root, description) ?: throw IllegalStateException(
            "missing row with contentDescription=$description\\n${describeTree(root)}",
        )
    }

    private fun agentDescription(activity: Activity) = activity.getString(
        R.string.omi_agent_accessibility,
        "Agent A",
        activity.getString(R.string.omi_agent_idle),
    )

    private fun pendingDescription(activity: Activity) = activity.getString(
        R.string.omi_pending_accessibility,
        "delivery-a-123456789",
        activity.getString(R.string.omi_delivery_claimed),
    )

    private fun projectScroll(root: View): android.widget.ScrollView? {
        if (root is android.widget.ScrollView) return root
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                projectScroll(root.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun measureDialog(activity: Activity, owner: OmiProjectsDialog): android.widget.ScrollView {
        val metrics = activity.resources.displayMetrics
        val root = checkNotNull(dialogOf(owner).window).decorView
        val spec = SettingsDialogSurface.spec(activity, 0.72)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(spec.widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        return checkNotNull(projectScroll(root))
    }

    @Test
    fun unchangedRefreshKeepsTheActualAgentViewAndCurrentCallback() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var version = 0
        var clickedVersion = -1
        val owner = newOwner(activity, hosts = {
            val observedVersion = version
            rows(activity, agentSelect = { clickedVersion = observedVersion; false }, pendingSelect = { false })
        })
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val initialRow = clickTarget(owner, agentDescription(activity))
            version = 1
            owner.refresh()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("polling must update in place instead of detaching scrolling rows",
                initialRow === clickTarget(owner, agentDescription(activity)))
            initialRow.performClick()
            assertEquals("retained views must use the current validated callback", 1, clickedVersion)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun sessionTitleFollowsItsHostHeaderWithMinimalSpacing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        val owner = newOwner(activity, hosts = { rows(activity, agentSelect = { false }, pendingSelect = { false }) })
        fun textView(root: View, text: String): android.widget.TextView? {
            if (root is android.widget.TextView && root.text.toString() == text) return root
            if (root is ViewGroup) for (i in 0 until root.childCount) {
                textView(root.getChildAt(i), text)?.let { return it }
            }
            return null
        }
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            measureDialog(activity, owner)
            val root = checkNotNull(dialogOf(owner).window).decorView
            val header = checkNotNull(textView(root, "Project A"))
            val session = checkNotNull(textView(root, "Agent A"))
            val headerPosition = IntArray(2).also(header::getLocationInWindow)
            val sessionPosition = IntArray(2).also(session::getLocationInWindow)
            val gap = sessionPosition[1] - headerPosition[1] - header.height
            assertTrue("host-to-session text gap must not exceed 8dp: $gap",
                gap <= (8 * activity.resources.displayMetrics.density).toInt())
            assertFalse("unknown metadata must not occupy two placeholder lines per session",
                describeTree(root).contains(activity.getString(R.string.omi_metadata_unavailable)))
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun disconnectedHostDialogDoesNotReserveUnusedListHeight() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        val owner = newOwner(activity, hosts = {
            listOf(OmiHostDialogRow("peer-a", "Host A", false, emptyList(), emptyList()))
        })
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val scroll = measureDialog(activity, owner)
            val contentHeight = scroll.getChildAt(0).measuredHeight + scroll.paddingTop + scroll.paddingBottom
            assertTrue("the observed host must have real nonempty content", contentHeight > 0)
            assertEquals("short content must not reserve the maximum list height", contentHeight, scroll.measuredHeight)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun longHostListStaysScrollableWithConfigureIconInTheFooter() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        val owner = newOwner(activity, hosts = {
            List(24) { index -> OmiHostDialogRow("peer-$index", "Host $index", false, emptyList(), emptyList()) }
        })
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val scroll = measureDialog(activity, owner)
            val maximumHeight = (SettingsDialogSurface.spec(activity, 0.72).maxContentHeightPx -
                (76 * activity.resources.displayMetrics.density).toInt())
                .coerceAtLeast((160 * activity.resources.displayMetrics.density).toInt())
            assertTrue("long lists must retain the existing viewport bound", scroll.measuredHeight <= maximumHeight)
            assertTrue("long content must scroll rather than shrink its rows", scroll.getChildAt(0).measuredHeight > scroll.measuredHeight)
            val configure = dialogOf(owner).getButton(AlertDialog.BUTTON_NEUTRAL)
            assertEquals(activity.getString(R.string.omi_configure_herdr), configure.contentDescription)
            assertEquals("Configure must be a footer icon, not a bar", 1, configure.text.length)
            assertFalse("Configure must stay outside the scrolling list",
                generateSequence(configure.parent) { it.parent }.any { it === scroll })
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun refreshFromLongToShortHostListShrinksTheViewport() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var hosts = List(24) { index -> OmiHostDialogRow("peer-$index", "Host $index", false, emptyList(), emptyList()) }
        val owner = newOwner(activity, hosts = { hosts })
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val initialHeight = measureDialog(activity, owner).measuredHeight
            hosts = hosts.take(1)
            owner.refresh()
            shadowOf(Looper.getMainLooper()).idle()
            val scroll = measureDialog(activity, owner)
            assertTrue("refresh must remove the now-unused viewport height", scroll.measuredHeight < initialHeight)
            assertEquals(scroll.getChildAt(0).measuredHeight + scroll.paddingTop + scroll.paddingBottom, scroll.measuredHeight)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun staleAgentClickKeepsOwnedDialogVisibleAndRefreshesRows() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var validationCalls = 0
        var refreshCalls = 0
        var dismissCalls = 0
        val owner = newOwner(
            activity,
            hosts = {
                refreshCalls++
                rows(activity, agentSelect = { validationCalls++; false }, pendingSelect = { false })
            },
            dismissed = { dismissCalls++ },
        )
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = dialogOf(owner)
            clickTarget(owner, agentDescription(activity)).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, validationCalls)
            assertTrue("stale agent selection must leave the owning dialog visible", dialog.isShowing)
            assertTrue("stale agent click must refresh its visible context", refreshCalls >= 2)
            assertEquals(0, dismissCalls)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun stalePendingClickKeepsOwnedDialogVisibleAndRefreshesRows() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var validationCalls = 0
        var refreshCalls = 0
        var dismissCalls = 0
        val owner = newOwner(
            activity,
            hosts = {
                refreshCalls++
                rows(activity, agentSelect = { false }, pendingSelect = { validationCalls++; false })
            },
            dismissed = { dismissCalls++ },
        )
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = dialogOf(owner)
            clickTarget(owner, pendingDescription(activity)).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, validationCalls)
            assertTrue("stale pending selection must leave the owning dialog visible", dialog.isShowing)
            assertTrue("stale pending click must refresh its visible context", refreshCalls >= 2)
            assertEquals(0, dismissCalls)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun currentAgentSelectionRunsOnceAndClosesOnlyItsOwnedDialog() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var selections = 0
        var dismissCalls = 0
        val owner = newOwner(
            activity,
            hosts = { rows(activity, agentSelect = { selections++; true }, pendingSelect = { false }) },
            dismissed = { dismissCalls++ },
        )
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = dialogOf(owner)
            clickTarget(owner, agentDescription(activity)).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(1, selections)
            assertFalse("successful current selection closes the owning dialog", dialog.isShowing)
            assertEquals(1, dismissCalls)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun nativeSessionSelectionKeepsHostAndShowsContentInsideTheSameWindow() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var dismissCalls = 0
        lateinit var owner: OmiProjectsDialog
        owner = OmiProjectsDialog(
            context = activity,
            panelOpacity = { 0.72 },
            refreshHosts = { rows(activity, agentSelect = {
                owner.showReadOnlySession("Shared backend title", "Shared fixture preview") { owner.showProjects() }
                true
            }, pendingSelect = { false }) },
            onConfigureHerdr = {},
            onDismiss = { dismissCalls++ },
            dismissOnSelection = false,
        )
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = dialogOf(owner)
            clickTarget(owner, agentDescription(activity)).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("opening native session content must not destroy its host", dialog.isShowing)
            assertEquals(0, dismissCalls)
            assertTrue(describeTree(checkNotNull(dialog.window).decorView).contains("Shared fixture preview"))
            owner.refresh()
            assertTrue("catalog refresh must not replace the selected session", describeTree(checkNotNull(dialog.window).decorView).contains("Shared fixture preview"))
            owner.showProjects()
            assertNotNull(findContentDescription(checkNotNull(dialog.window).decorView, agentDescription(activity)))
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun retainedOldRowCannotSelectOrDismissNewerDialog() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var selections = 0
        val owner = newOwner(activity, hosts = {
            rows(activity, agentSelect = { selections++; true }, pendingSelect = { false })
        })
        try {
            owner.show()
            shadowOf(Looper.getMainLooper()).idle()
            val oldDialog = dialogOf(owner)
            val retainedRow = clickTarget(owner, agentDescription(activity))
            oldDialog.dismiss()
            owner.show()
            val newerDialog = dialogOf(owner)
            assertTrue(newerDialog.isShowing)

            retainedRow.performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("dismissed-owner callback must be fenced", 0, selections)
            assertTrue("old row must not dismiss a newer dialog", newerDialog.isShowing)
        } finally {
            owner.dismiss()
            activity.finish()
        }
    }

    @Test
    fun retainedRowAfterDismissalAndActivityDestructionCannotSelect() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.Theme_OhmLauncher)
        var selections = 0
        val owner = newOwner(activity, hosts = {
            rows(activity, agentSelect = { selections++; true }, pendingSelect = { false })
        })
        owner.show()
        shadowOf(Looper.getMainLooper()).idle()
        val retainedRow = clickTarget(owner, agentDescription(activity))

        owner.dismiss()
        controller.pause().stop().destroy()
        retainedRow.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("dismissed lifecycle owner callback must be fenced", 0, selections)
    }
}

