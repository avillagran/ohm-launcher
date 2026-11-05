package cl.villagranquiroz.ohm_launcher

import android.app.Activity
import android.app.Notification
import android.os.Process
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class O3JobNotificationsTest {
    @After fun clear() { O3JobNotifications.replace(emptyList()) }

    private fun notice(id: Int, group: String? = "ot3-attention", tag: String = "fixture-$id",
                       pkg: String = O3JobNotifications.PACKAGE, expiry: Long? = null,
                       summary: Boolean = false): StatusBarNotification {
        val n = Notification.Builder(RuntimeEnvironment.getApplication(), "ot3-alerts")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Fixture $id").setContentText("Synthetic work notice")
            .setGroup(group).setGroupSummary(summary).build()
        expiry?.let { n.extras.putLong("ot3.expiresAt", it) }
        return StatusBarNotification(pkg, pkg, id, tag, 10000, 1, 0, n, Process.myUserHandle(), id.toLong())
    }

    @Test fun onlyO3WorkNoticesAreGroupedWithoutGuessingTheirPhaseFromText() {
        O3JobNotifications.replace(listOf(notice(1), notice(2, "ot3-finished"),
            notice(3, null, "ot3-activity"), notice(4, pkg = "example.unrelated"),
            notice(5, summary = true), notice(6, "other-group")))
        val jobs = O3JobNotifications.snapshot()
        assertEquals(3, jobs.size)
        assertEquals(setOf(O3JobNotifications.Kind.ATTENTION, O3JobNotifications.Kind.FINISHED,
            O3JobNotifications.Kind.ACTIVITY), jobs.map { it.kind }.toSet())
        assertFalse(jobs.any { it.title == "Fixture 4" || it.title == "Fixture 5" || it.title == "Fixture 6" })
    }

    @Test fun removalAndExpiryRemoveTheBadgeDataAndNeverReplayOldNotices() {
        O3JobNotifications.replace(listOf(notice(1, expiry = 1100L)), now = 1000L)
        assertEquals(1, O3JobNotifications.snapshot(1099L).size)
        assertTrue(O3JobNotifications.snapshot(1100L).isEmpty())
        assertTrue(O3JobNotifications.snapshot(1000L).isEmpty())
        O3JobNotifications.replace(listOf(notice(2)))
        O3JobNotifications.replace(emptyList())
        assertTrue(O3JobNotifications.snapshot().isEmpty())
    }

    @Test fun malformedExpiryIsDroppedAndTextIsBounded() {
        val malformed = notice(1)
        malformed.notification.extras.putString("ot3.expiresAt", "invalid")
        val valid = notice(2)
        valid.notification.extras.putCharSequence(Notification.EXTRA_TEXT, "x".repeat(2000))
        O3JobNotifications.replace(listOf(malformed, valid))
        val jobs = O3JobNotifications.snapshot()
        assertEquals(1, jobs.size)
        assertEquals(500, jobs.single().message.length)
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    @Test fun groupedRowOpensO3DirectlyAndDismissesThePopup() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
            setTheme(R.style.Theme_OhmLauncher)
        }
        O3JobNotifications.replace(listOf(notice(1), notice(2), notice(3, "ot3-finished")))
        var opened = 0
        var accessRequests = 0
        val dialog = OmiJobNotificationsDialog.create(activity, O3JobNotifications.snapshot(), 0.96,
            true, { opened++ }, { accessRequests++ })
        try {
            dialog.show()
            val nodes = views(dialog.window!!.decorView)
            assertTrue(nodes.filterIsInstance<TextView>().any {
                it.text.toString() == "${activity.getString(R.string.omi_jobs_attention)} (2)"
            })
            assertEquals(0, accessRequests)
            val row = nodes.single { it.isClickable && it.contentDescription?.toString()?.startsWith("Fixture 1.") == true }
            row.performClick()
            assertEquals(1, opened)
            assertEquals(0, accessRequests)
            assertFalse(dialog.isShowing)
        } finally { dialog.dismiss() }
    }

    @Test fun emptyPopupDoesNotAutomaticallyRequestNotificationAccess() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
            setTheme(R.style.Theme_OhmLauncher)
        }
        var opened = 0
        var accessRequests = 0
        val dialog = OmiJobNotificationsDialog.create(activity, emptyList(), 0.96, false,
            { opened++ }, { accessRequests++ })
        try {
            dialog.show()
            assertEquals(0, accessRequests)
            assertEquals(0, opened)
            assertTrue(views(dialog.window!!.decorView).filterIsInstance<TextView>()
                .any { it.text.toString() == activity.getString(R.string.omi_jobs_empty) })
            dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, accessRequests)
            assertEquals(0, opened)
        } finally { dialog.dismiss() }
    }
}
