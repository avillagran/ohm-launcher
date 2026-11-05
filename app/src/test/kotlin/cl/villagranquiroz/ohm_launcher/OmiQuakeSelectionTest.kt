package cl.villagranquiroz.ohm_launcher

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OmiQuakeSelectionTest {
    private val record = LinkQrPeerRecord("127.0.0.1", 1716, 1717, "a".repeat(64), "b".repeat(64),
        "c".repeat(32), "Fixture desktop", setOf("herdr.read"))
    private val agent = LinkQrHerdrAgent("agent_fixture", "instance_fixture", "session_fixture", "Fixture session",
        "idle", false, "owner_fixture", 1, emptyList())
    private val instance = LinkQrHerdrInstance(agent.instance, "Fixture", "#66E0FF", agent.session,
        true, false, false, listOf(agent))

    private fun selection(): OmiQuakeSelection {
        val context: Context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("omi_quake_selection", Context.MODE_PRIVATE).edit().clear().commit()
        return OmiQuakeSelection(context)
    }

    @Test fun sharedTargetRequiresTheExactPeerOwnerAndCurrentCatalog() {
        val selected = selection()
        assertTrue(selected.remember(record, agent))
        assertTrue(selected.hasRemoteSelection())
        assertEquals(agent, selected.resolve(record, listOf(instance)))
        assertNull(selected.resolve(record.copy(serverPin = "d".repeat(64)), listOf(instance)))
        assertNull(selected.resolve(record.copy(clientPin = "d".repeat(64)), listOf(instance)))
        assertNull(selected.resolve(record, listOf(instance.copy(agents = listOf(agent.copy(owner = "replacement"))))))
        assertNull(selected.resolve(record, listOf(instance.copy(session = "replacement"))))
        assertNull(selected.resolve(record, listOf(instance.copy(dirty = true))))
        assertNull(selected.resolve(record, listOf(instance.copy(gap = true))))
        assertNull(selected.resolve(record, emptyList()))
        assertTrue("A stale remote selection must not silently become a local-shell choice", selected.hasRemoteSelection())
    }

    @Test fun explicitPhoneSelectionReplacesTheRemotePresentationWithoutGrantingControl() {
        val selected = selection()
        assertTrue(selected.remember(record, agent))
        assertTrue(selected.rememberPhone())
        assertFalse(selected.hasRemoteSelection())
        assertNull(selected.resolve(record, listOf(instance)))
        assertEquals(setOf("herdr.read"), record.grants)
    }
}
