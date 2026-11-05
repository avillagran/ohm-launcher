package cl.villagranquiroz.ohm_launcher

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class QuakeCommandCenterViewTest {
    @Test fun switchesRetainedChildrenAndReportsOnlyTransitions() {
        val context: Context=RuntimeEnvironment.getApplication()
        val shell=View(context); val herdr=View(context); val parent=FrameLayout(context)
        var calls=0; val host=QuakeCommandCenterView(context,shell,herdr,"Shell","Herdr")
        host.onWorkspaceSelected={calls++}; parent.addView(host)
        assertEquals(0,calls); assertEquals(QuakeWorkspace.SHELL,host.currentWorkspace)
        assertSame(host,shell.parent); assertSame(host,herdr.parent)
        host.selectWorkspace(QuakeWorkspace.HERDR)
        assertEquals(View.GONE,shell.visibility); assertEquals(View.VISIBLE,herdr.visibility); assertEquals(1,calls)
        host.selectWorkspace(QuakeWorkspace.HERDR); assertEquals(1,calls)
        host.selectWorkspace(QuakeWorkspace.SHELL)
        assertEquals(View.VISIBLE,shell.visibility); assertEquals(View.GONE,herdr.visibility)
        assertSame(shell,host.shellContent); assertSame(herdr,host.herdrContent)
        host.visibility=View.GONE
        host.selectWorkspace(QuakeWorkspace.HERDR)
        host.submitTheme()
        assertSame(shell,host.shellContent); assertSame(herdr,host.herdrContent)
        host.requestWorkspaceSelection(QuakeWorkspace.SHELL)
        assertEquals(QuakeWorkspace.SHELL,host.currentWorkspace)
        assertEquals(4,calls)
    }
    @Test fun closeDelegatesWithoutRemovingChildren() {
        val c:Context=RuntimeEnvironment.getApplication(); val a=View(c);val b=View(c)
        val host=QuakeCommandCenterView(c,a,b,"Shell","Herdr"); var closed=0;host.onClose={closed++}
        host.close(); assertEquals(1,closed);assertSame(host,a.parent);assertSame(host,b.parent)
    }
    @Test fun buttonFreeTerminalOccupiesTheEntirePane() {
        val context: Context = RuntimeEnvironment.getApplication()
        val shell = View(context)
        val herdr = View(context)
        val host = QuakeCommandCenterView(context, shell, herdr, "Phone", "Selected Herdr")
        fun layout() {
            host.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, 640, 800)
        }
        layout()
        assertEquals("Quake contains terminal surfaces only, without a tab/button row", 2, host.childCount)
        assertSame(shell, host.getChildAt(0))
        assertSame(herdr, host.getChildAt(1))
        assertEquals(640, shell.width)
        assertEquals(800, shell.height)
        host.selectWorkspace(QuakeWorkspace.HERDR)
        layout()
        assertEquals(640, herdr.width)
        assertEquals(800, herdr.height)
        assertEquals("Selected Herdr", host.contentDescription)
    }
}
